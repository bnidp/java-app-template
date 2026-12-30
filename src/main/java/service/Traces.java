package service;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.autoconfigure.AutoConfiguredOpenTelemetrySdk;
import io.opentelemetry.sdk.autoconfigure.spi.ConfigurationException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * Sends spans to where OTEL_EXPORTER_OTLP_ENDPOINT says, which the platform sets. Without it, as on a laptop, there are
 * none. The SDK reads the other variables OTEL_* itself. A trace is never a reason to fail: what goes wrong is logged,
 * and the app goes on without.
 */
@Component
class Traces implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(Traces.class);
    /** How long the last spans may hold up the end of the app. */
    private static final int LAST_SPANS_TIMEOUT_MILLIS = 1000;

    private final OpenTelemetry telemetry;
    private final Tracer tracer;

    Traces() {
        telemetry = System.getenv("OTEL_EXPORTER_OTLP_ENDPOINT") == null ? OpenTelemetry.noop() : started();
        tracer = telemetry.getTracer("service");
    }

    private static OpenTelemetry started() {
        try {
            return AutoConfiguredOpenTelemetrySdk.builder()
                    // Spring closes this when nothing works any more.
                    .disableShutdownHook()
                    .build()
                    .getOpenTelemetrySdk();
        } catch (ConfigurationException exception) {
            LOG.warn("no traces: a variable OTEL_* is wrong", exception);
            return OpenTelemetry.noop();
        }
    }

    @Override
    public void close() {
        if (telemetry instanceof OpenTelemetrySdk sdk
                && !sdk.shutdown()
                        .join(LAST_SPANS_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
                        .isSuccess()) {
            LOG.warn("the last spans are lost");
        }
    }

    /** The span of a request, which continues the trace of who calls. It gets its name at the end, from the route. */
    Span startRequest(HttpServletRequest request, String method) {
        return tracer.spanBuilder(method)
                .setParent(continued(request::getHeader))
                .setSpanKind(SpanKind.SERVER)
                .setAttribute("http.request.method", method)
                .startSpan();
    }

    /** The path and the query are the client's and can hold secrets: only the template is in a span. */
    static void endRequest(Span span, String method, String route, int status) {
        span.updateName(method + " " + route);
        span.setAttribute("http.route", route);
        span.setAttribute("http.response.status_code", status);
        if (status >= HttpStatus.INTERNAL_SERVER_ERROR.value()) {
            span.setStatus(StatusCode.ERROR);
        }
        span.end();
    }

    /** The trace of the app that calls. */
    private Context continued(UnaryOperator<@Nullable String> header) {
        return telemetry
                .getPropagators()
                .getTextMapPropagator()
                .extract(Context.root(), header, (from, name) -> from == null ? null : from.apply(name));
    }
}
