package org.example.lb;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HealthCheckerTest {

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    private static HttpServer startServer(int port, int status) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("localhost", port), 0);
        server.createContext("/", exchange -> {
            byte[] body = "ok".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        return server;
    }

    @Test
    @DisplayName("a backend returning 200 is marked healthy")
    void healthyBackend() throws IOException {
        int port = freePort();
        HttpServer server = startServer(port, 200);
        try {
            Backend backend = new Backend("localhost", port);
            backend.setHealthy(false); // start unhealthy to prove the check flips it
            HealthChecker checker = new HealthChecker(List.of(backend), "/", 60, 500, 500);

            checker.checkAll();

            assertTrue(backend.isHealthy());
        } finally {
            server.stop(0);
        }
    }

    @Test
    @DisplayName("a backend returning 500 is marked unhealthy")
    void unhealthyOnServerError() throws IOException {
        int port = freePort();
        HttpServer server = startServer(port, 500);
        try {
            Backend backend = new Backend("localhost", port);
            HealthChecker checker = new HealthChecker(List.of(backend), "/", 60, 500, 500);

            checker.checkAll();

            assertFalse(backend.isHealthy());
        } finally {
            server.stop(0);
        }
    }

    @Test
    @DisplayName("an unreachable backend is marked unhealthy and recovers when it returns")
    void downThenUpAgain() throws IOException {
        int port = freePort(); // nothing is listening here yet
        Backend backend = new Backend("localhost", port);
        HealthChecker checker = new HealthChecker(List.of(backend), "/", 60, 500, 500);

        checker.checkAll();
        assertFalse(backend.isHealthy(), "connection refused should mark it unhealthy");

        HttpServer server = startServer(port, 200);
        try {
            checker.checkAll();
            assertTrue(backend.isHealthy(), "a now-reachable backend should recover");
        } finally {
            server.stop(0);
        }
    }
}
