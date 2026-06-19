package org.example.lb;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BackendTest {

    @Test
    @DisplayName("parse reads host and port from host:port")
    void parse_hostAndPort() {
        Backend backend = Backend.parse("localhost:8081");

        assertEquals("localhost", backend.host());
        assertEquals(8081, backend.port());
    }

    @Test
    @DisplayName("parse strips http:// scheme and any trailing path")
    void parse_withSchemeAndPath() {
        Backend backend = Backend.parse("http://example.com:9000/health");

        assertEquals("example.com", backend.host());
        assertEquals(9000, backend.port());
    }

    @Test
    @DisplayName("parse defaults to port 80 when omitted")
    void parse_defaultsToPort80() {
        Backend backend = Backend.parse("example.com");

        assertEquals(80, backend.port());
    }

    @Test
    @DisplayName("parse rejects https backends")
    void parse_rejectsHttps() {
        assertThrows(IllegalArgumentException.class, () -> Backend.parse("https://example.com:443"));
    }

    @Test
    @DisplayName("constructor rejects out-of-range ports")
    void constructor_rejectsBadPort() {
        assertThrows(IllegalArgumentException.class, () -> new Backend("h", 0));
        assertThrows(IllegalArgumentException.class, () -> new Backend("h", 70_000));
    }

    @Test
    @DisplayName("backends start healthy and setHealthy reports transitions")
    void healthTransitions() {
        Backend backend = new Backend("localhost", 8081);
        assertTrue(backend.isHealthy());

        assertTrue(backend.setHealthy(false), "first change should be reported");
        assertFalse(backend.isHealthy());
        assertFalse(backend.setHealthy(false), "no-op change should not be reported");
        assertTrue(backend.setHealthy(true), "change back should be reported");
    }
}
