package org.example.lb;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ConfigTest {

    @Test
    @DisplayName("parse applies defaults when only backends are given")
    void parse_defaults() {
        Config config = Config.parse(new String[]{"--backend", "localhost:8081"});

        assertEquals(Config.DEFAULT_PORT, config.listenPort());
        assertEquals(Config.DEFAULT_HEALTH_PATH, config.healthPath());
        assertEquals(Config.DEFAULT_HEALTH_INTERVAL_SECONDS, config.healthIntervalSeconds());
        assertEquals(1, config.backends().size());
    }

    @Test
    @DisplayName("parse reads all flags, including comma-separated backends")
    void parse_allFlags() {
        Config config = Config.parse(new String[]{
                "--port", "9090",
                "--backends", "localhost:8081,localhost:8082,localhost:8083",
                "--health-path", "/health",
                "--health-interval", "5",
                "--connect-timeout", "1000",
                "--health-timeout", "1500"
        });

        assertEquals(9090, config.listenPort());
        assertEquals(3, config.backends().size());
        assertEquals("/health", config.healthPath());
        assertEquals(5, config.healthIntervalSeconds());
        assertEquals(1000, config.connectTimeoutMs());
        assertEquals(1500, config.healthTimeoutMs());
    }

    @Test
    @DisplayName("parse fails when no backends are provided")
    void parse_requiresBackend() {
        assertThrows(IllegalArgumentException.class, () -> Config.parse(new String[]{"--port", "9090"}));
    }

    @Test
    @DisplayName("parse fails on unknown flags and missing values")
    void parse_rejectsBadInput() {
        assertThrows(IllegalArgumentException.class, () -> Config.parse(new String[]{"--nope"}));
        assertThrows(IllegalArgumentException.class, () -> Config.parse(new String[]{"--port"}));
    }
}
