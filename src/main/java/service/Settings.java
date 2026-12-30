package service;

import ch.qos.logback.classic.Level;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.function.Function;

/**
 * Settings from environment variables. Every one is required: a missing or malformed value stops the start with the
 * name of the variable, it is never replaced by a default. The values are in deploy/values.yaml for the cluster and in
 * the task `dev` of mise.toml for a laptop.
 *
 * @param shutdownDelay how long to keep serving after SIGTERM with /readyz failing, so that the endpoint is removed from
 *     the Service before connections are refused
 * @param requestTimeout upper bound of a request, and of the requests still open when the delay is over
 */
record Settings(int port, int metricsPort, Level logLevel, Duration shutdownDelay, Duration requestTimeout) {

    private static final Map<String, Level> LOG_LEVELS =
            Map.of("debug", Level.DEBUG, "info", Level.INFO, "warn", Level.WARN, "error", Level.ERROR);

    /** A setting is missing or malformed. */
    static final class SettingsException extends RuntimeException {
        SettingsException(String message) {
            super(message);
        }

        SettingsException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    static Settings read(Map<String, String> environment) {
        var settings = new Settings(
                parsed(environment, "PORT", Settings::port),
                parsed(environment, "METRICS_PORT", Settings::port),
                parsed(environment, "LOG_LEVEL", Settings::logLevel),
                parsed(environment, "SHUTDOWN_DELAY_SECS", text -> Duration.ofSeconds(integer(text, 0, 3600))),
                parsed(environment, "REQUEST_TIMEOUT_SECS", text -> Duration.ofSeconds(integer(text, 1, 3600))));
        if (settings.port == settings.metricsPort) {
            throw new SettingsException("PORT and METRICS_PORT are both %d: the two listeners need different ports"
                    .formatted(settings.port));
        }
        return settings;
    }

    /**
     * The value of a variable, or the content of the file that &lt;name>_FILE names. Use the file for secrets, and never
     * put a secret into an error.
     */
    static String setting(Map<String, String> environment, String name) {
        var value = environment.get(name);
        var path = environment.get(name + "_FILE");
        if (value != null && path != null) {
            throw new SettingsException("both %s and %s_FILE are set".formatted(name, name));
        }
        if (value != null) {
            return value;
        }
        if (path == null) {
            throw new SettingsException(
                    "environment variable %s is not set, and neither is %s_FILE".formatted(name, name));
        }
        try {
            return Files.readString(Path.of(path)).replaceAll("[\r\n]+$", "");
        } catch (IOException exception) {
            throw new SettingsException("cannot read what %s_FILE names: %s".formatted(name, exception), exception);
        }
    }

    private static <T> T parsed(Map<String, String> environment, String name, Function<String, T> parse) {
        var text = setting(environment, name);
        try {
            return parse.apply(text);
        } catch (IllegalArgumentException exception) {
            throw new SettingsException(
                    "environment variable %s='%s' is invalid: %s".formatted(name, text, exception.getMessage()),
                    exception);
        }
    }

    private static int integer(String text, int min, int max) {
        if (!text.matches("[0-9]{1,5}") || Integer.parseInt(text) < min || Integer.parseInt(text) > max) {
            throw new IllegalArgumentException("expected a number from %d to %d".formatted(min, max));
        }
        return Integer.parseInt(text);
    }

    private static int port(String text) {
        return integer(text, 1, 65_535);
    }

    private static Level logLevel(String text) {
        var level = LOG_LEVELS.get(text);
        if (level == null) {
            throw new IllegalArgumentException("expected debug, info, warn or error");
        }
        return level;
    }
}
