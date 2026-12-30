package service;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Meter.MeterProvider;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import io.micrometer.core.instrument.Timer;
import io.opentelemetry.api.trace.Span;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.DoubleStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.slf4j.event.Level;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerMapping;

/**
 * Around everything else: limits a request, and counts, measures and logs its answer, also a timeout, an error and an
 * unknown path.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
class Observe extends OncePerRequestFilter {

    private static final Logger LOG = LoggerFactory.getLogger(Observe.class);
    private static final Set<String> METHODS = Set.of("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE", "OPTIONS");
    private static final Set<String> PROBES = Set.of("/healthz", "/readyz");
    private static final Pattern FIT_FOR_LOG = Pattern.compile("[!-~]{1,64}");
    private static final Duration[] BUCKETS = DoubleStream.of(0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1, 2.5, 5, 10)
            .mapToObj(seconds -> Duration.ofMillis((long) (seconds * 1000)))
            .toArray(Duration[]::new);

    private final Settings settings;
    private final Readiness readiness;
    private final Traces traces;
    private final MeterProvider<Counter> requests;
    private final MeterProvider<Timer> duration;

    Observe(Settings settings, Readiness readiness, Traces traces, MeterRegistry registry) {
        this.settings = settings;
        this.readiness = readiness;
        this.traces = traces;
        // Prometheus gets them as http_requests_total and http_request_duration_seconds.
        requests = Counter.builder("http.requests")
                .description("Answered requests.")
                .withRegistry(registry);
        duration = Timer.builder("http.request.duration")
                .description("Time to answer a request.")
                .serviceLevelObjectives(BUCKETS)
                .withRegistry(registry);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        var start = System.nanoTime();
        MDC.put("request_id", requestId(request));
        // A probe has none. Which route it is, is not known yet.
        var span = PROBES.contains(request.getRequestURI())
                ? Span.getInvalid()
                : traces.startRequest(request, methodOf(request));
        if (span.getSpanContext().isValid()) {
            MDC.put("trace_id", span.getSpanContext().getTraceId());
        }
        if (!readiness.isReady()) {
            // The connection ends with its answer, so that clients that keep theirs, like the gateway, are gone before
            // the listener is.
            response.setHeader("Connection", "close");
        }
        // What Tomcat answers when an exception comes this far.
        var status = HttpStatus.INTERNAL_SERVER_ERROR.value();
        try (var _ = span.makeCurrent();
                var deadline = new Deadline(settings.requestTimeout())) {
            request.setAttribute(Deadline.ATTRIBUTE, deadline);
            chain.doFilter(new LimitedBody(request), response);
            status = response.getStatus();
        } finally {
            observe(request, status, Duration.ofNanos(System.nanoTime() - start));
            Traces.endRequest(span, methodOf(request), routeOf(request), status);
            MDC.clear();
        }
    }

    private void observe(HttpServletRequest request, int status, Duration taken) {
        var method = methodOf(request);
        var route = routeOf(request);
        var tags = Tags.of("method", method, "route", route, "status", Integer.toString(status));
        requests.withTags(tags).increment();
        duration.withTags(tags).record(taken);
        // The path and the query are the client's and can hold secrets: only the template is logged.
        LOG.atLevel(levelOf(route, status))
                .addKeyValue("method", method)
                .addKeyValue("route", route)
                .addKeyValue("status", status)
                .addKeyValue("seconds", taken.toNanos() / 1e9)
                .log("request");
    }

    /** HTTP allows any word as a method. */
    private static String methodOf(HttpServletRequest request) {
        return METHODS.contains(request.getMethod()) ? request.getMethod() : "other";
    }

    /** The template, like /v1/notes/{id}, never the path: a client must not be able to make up label values. */
    private static String routeOf(HttpServletRequest request) {
        return request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE) instanceof String pattern
                ? pattern
                : "unmatched";
    }

    private static Level levelOf(String route, int status) {
        if (PROBES.contains(route)) {
            return Level.DEBUG;
        }
        return status >= 500 ? Level.ERROR : Level.INFO;
    }

    /** The ID the gateway gave the request, or a new one when there is none fit for a log. */
    private static String requestId(HttpServletRequest request) {
        var id = request.getHeader("x-request-id");
        return id != null && FIT_FOR_LOG.matcher(id).matches()
                ? id
                : UUID.randomUUID().toString();
    }
}
