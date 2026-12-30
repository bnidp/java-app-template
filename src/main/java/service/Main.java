package service;

import ch.qos.logback.classic.Level;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.support.GenericApplicationContext;

/** An HTTP service for the bnidp platform. */
@SpringBootApplication
class Main {

    private static final Logger LOG = LoggerFactory.getLogger(Main.class);

    static void main(String[] arguments) {
        if (arguments.length > 0) {
            fail("unknown arguments " + List.of(arguments));
        }
        try {
            var settings = Settings.read(System.getenv());
            var context = start(settings);
            Runtime.getRuntime().addShutdownHook(new Thread(() -> stop(context, settings.shutdownDelay())));
        } catch (Settings.SettingsException exception) {
            fail(Objects.requireNonNull(exception.getMessage()));
        }
    }

    static ConfigurableApplicationContext start(Settings settings) {
        var application = new SpringApplication(Main.class);
        // Spring's own hook would leave the exit code to the JVM, see `stop`.
        application.setRegisterShutdownHook(false);
        application.addInitializers(
                context -> ((GenericApplicationContext) context).registerBean(Settings.class, () -> settings));
        // As arguments, which nothing in the environment overrides.
        var context = application.run(
                "--server.port=" + settings.port(),
                "--management.server.port=" + settings.metricsPort(),
                "--logging.level.service=" + settings.logLevel(),
                // Of libraries only the warnings: what they log can be a client's, or a secret.
                "--logging.level.root="
                        + (settings.logLevel().isGreaterOrEqual(Level.WARN) ? settings.logLevel() : Level.WARN),
                "--spring.lifecycle.timeout-per-shutdown-phase="
                        + settings.requestTimeout().toSeconds() + "s");
        LOG.atInfo()
                .addKeyValue("port", settings.port())
                .addKeyValue("metrics_port", settings.metricsPort())
                .log("listening");
        return context;
    }

    /** After SIGTERM. Spring closes the port for metrics first of all, so it is told only when the delay is over. */
    private static void stop(ConfigurableApplicationContext context, Duration delay) {
        LOG.info("shutting down: not ready, draining");
        context.getBean(Readiness.class).stop();
        sleep(delay);
        // Stops listening and finishes the open requests.
        context.close();
        LOG.info("stopped");
        // The JVM by itself exits with 143 after SIGTERM, which says that something went wrong.
        Runtime.getRuntime().halt(0);
    }

    private static void sleep(Duration delay) {
        try {
            Thread.sleep(delay);
        } catch (InterruptedException exception) {
            throw new IllegalStateException("interrupted while draining", exception);
        }
    }

    private static void fail(String message) {
        LOG.error(message);
        System.exit(1);
    }
}
