package org.example.lb;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BackendPoolTest {

    private static Backend backend(int port) {
        return new Backend("localhost", port);
    }

    @Test
    @DisplayName("next() rotates through backends in round-robin order")
    void roundRobinRotation() {
        Backend a = backend(8081);
        Backend b = backend(8082);
        Backend c = backend(8083);
        BackendPool pool = new BackendPool(List.of(a, b, c));

        assertEquals(a, pool.next().orElseThrow());
        assertEquals(b, pool.next().orElseThrow());
        assertEquals(c, pool.next().orElseThrow());
        assertEquals(a, pool.next().orElseThrow(), "should wrap back to the first backend");
        assertEquals(b, pool.next().orElseThrow());
    }

    @Test
    @DisplayName("next() skips unhealthy backends while preserving order")
    void skipsUnhealthy() {
        Backend a = backend(8081);
        Backend b = backend(8082);
        Backend c = backend(8083);
        BackendPool pool = new BackendPool(List.of(a, b, c));

        b.setHealthy(false);

        assertEquals(a, pool.next().orElseThrow());
        assertEquals(c, pool.next().orElseThrow(), "b is skipped, so c follows a");
        assertEquals(a, pool.next().orElseThrow());
        assertEquals(c, pool.next().orElseThrow());
    }

    @Test
    @DisplayName("next() returns empty when every backend is unhealthy")
    void allUnhealthy() {
        Backend a = backend(8081);
        Backend b = backend(8082);
        BackendPool pool = new BackendPool(List.of(a, b));

        a.setHealthy(false);
        b.setHealthy(false);

        assertTrue(pool.next().isEmpty());
    }

    @Test
    @DisplayName("a recovered backend is returned to rotation automatically")
    void recoveredBackendReturns() {
        Backend a = backend(8081);
        Backend b = backend(8082);
        BackendPool pool = new BackendPool(List.of(a, b));

        b.setHealthy(false);
        assertEquals(a, pool.next().orElseThrow());
        assertEquals(a, pool.next().orElseThrow());

        b.setHealthy(true);
        // Cursor has advanced twice; next slot is index 0 (a), then b.
        assertEquals(a, pool.next().orElseThrow());
        assertEquals(b, pool.next().orElseThrow());
    }

    @Test
    @DisplayName("healthyCount reflects current health flags")
    void healthyCount() {
        Backend a = backend(8081);
        Backend b = backend(8082);
        BackendPool pool = new BackendPool(List.of(a, b));

        assertEquals(2, pool.healthyCount());
        a.setHealthy(false);
        assertEquals(1, pool.healthyCount());
    }

    @Test
    @DisplayName("constructor rejects an empty backend list")
    void rejectsEmpty() {
        assertThrows(IllegalArgumentException.class, () -> new BackendPool(List.of()));
    }
}
