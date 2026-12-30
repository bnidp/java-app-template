package service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import service.Settings.SettingsException;

class SettingsTest {

    private static final Map<String, String> COMPLETE = Map.of(
            "PORT", "8080",
            "METRICS_PORT", "9090",
            "LOG_LEVEL", "warn",
            "SHUTDOWN_DELAY_SECS", "2",
            "REQUEST_TIMEOUT_SECS", "20");

    @Test
    void complete() {
        assertThat(Settings.read(COMPLETE))
                .isEqualTo(new Settings(8080, 9090, Level.WARN, Duration.ofSeconds(2), Duration.ofSeconds(20)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"PORT", "METRICS_PORT", "LOG_LEVEL", "SHUTDOWN_DELAY_SECS", "REQUEST_TIMEOUT_SECS"})
    void everyVariableIsRequiredAndTheErrorNamesIt(String name) {
        var environment = new HashMap<>(COMPLETE);
        environment.remove(name);
        assertThatThrownBy(() -> Settings.read(environment))
                .isInstanceOf(SettingsException.class)
                .hasMessageContaining("environment variable " + name + " is not set");
    }

    @ParameterizedTest
    @CsvSource({"PORT,http", "METRICS_PORT,8080", "LOG_LEVEL,loud", "REQUEST_TIMEOUT_SECS,0"})
    void aMalformedValueIsRefused(String name, String value) {
        var environment = new HashMap<>(COMPLETE);
        environment.put(name, value);
        assertThatThrownBy(() -> Settings.read(environment))
                .isInstanceOf(SettingsException.class)
                .hasMessageContaining(name);
    }

    @Test
    void aValueCanComeFromAFile(@TempDir Path directory) throws IOException {
        var path = Files.writeString(directory.resolve("secret"), "from the file\n");
        assertThat(Settings.setting(Map.of("SECRET_FILE", path.toString()), "SECRET"))
                .isEqualTo("from the file");
        assertThatThrownBy(() -> Settings.setting(Map.of("SECRET_FILE", path.toString(), "SECRET", "x"), "SECRET"))
                .hasMessageContaining("both SECRET and SECRET_FILE");
        assertThatThrownBy(() -> Settings.setting(Map.of("SECRET_FILE", path + "-missing"), "SECRET"))
                .hasMessageContaining("SECRET_FILE");
    }
}
