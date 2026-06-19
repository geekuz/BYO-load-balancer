package org.example.lb;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end tests: a real {@link LoadBalancer} in front of real
 * (in-process) backend HTTP servers, exercised over the network with an
 * {@link HttpClient}.
 */
class LoadBalancerIntegrationTest {

    private static final HttpClient CLIENT = HttpClient.newHttpClient();

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    /** Backend that echoes a fixed identifier so we can see which one served a request. */
    private static HttpServer startBackend(int port, String identifier) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("localhost", port), 0);
        server.createContext("/", exchange -> {
            byte[] body = identifier.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        return server;
    }

    private static LoadBalancer startLoadBalancer(Config config, int port) throws Exception {
        LoadBalancer lb = new LoadBalancer(config);
        Thread thread = new Thread(() -> {
            try {
                lb.start();
            } catch (IOException ignored) {
                // socket closed on shutdown
            }
        }, "lb-test");
        thread.setDaemon(true);
        thread.start();
        waitUntilAccepting(port);
        return lb;
    }

    private static void waitUntilAccepting(int port) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5_000;
        while (System.currentTimeMillis() < deadline) {
            try (Socket s = new Socket("localhost", port)) {
                return;
            } catch (IOException e) {
                Thread.sleep(25);
            }
        }
        throw new IllegalStateException("Load balancer never started accepting on port " + port);
    }

    private static HttpResponse<String> get(int lbPort) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + lbPort + "/"))
                .GET()
                .build();
        return CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
    }

    @Test
    @Timeout(30)
    @DisplayName("requests are distributed round-robin across healthy backends")
    void roundRobinForwarding() throws Exception {
        int portA = freePort();
        int portB = freePort();
        int lbPort = freePort();
        HttpServer a = startBackend(portA, "A");
        HttpServer b = startBackend(portB, "B");
        Config config = new Config(lbPort,
                List.of(new Backend("localhost", portA), new Backend("localhost", portB)),
                "/", 60, 1000, 1000);
        LoadBalancer lb = startLoadBalancer(config, lbPort);

        try {
            List<String> bodies = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                HttpResponse<String> response = get(lbPort);
                assertEquals(200, response.statusCode());
                bodies.add(response.body());
            }
            assertEquals(List.of("A", "B", "A", "B"), bodies);
        } finally {
            lb.stop();
            a.stop(0);
            b.stop(0);
        }
    }

    @Test
    @Timeout(30)
    @DisplayName("returns 503 once health checks have removed the only backend")
    void returns503WhenAllBackendsDown() throws Exception {
        int deadPort = freePort(); // nothing ever listens here
        int lbPort = freePort();
        Config config = new Config(lbPort,
                List.of(new Backend("localhost", deadPort)),
                "/", 1, 500, 500); // 1-second health interval
        LoadBalancer lb = startLoadBalancer(config, lbPort);

        try {
            // Poll until the background health checker has marked the backend down.
            int status = 0;
            long deadline = System.currentTimeMillis() + 8_000;
            while (System.currentTimeMillis() < deadline) {
                status = get(lbPort).statusCode();
                if (status == 503) {
                    break;
                }
                Thread.sleep(200);
            }
            assertEquals(503, status, "load balancer should report 503 when no backend is healthy");
        } finally {
            lb.stop();
        }
    }

    @Test
    @Timeout(30)
    @DisplayName("preserves the backend response body and status")
    void preservesResponse() throws Exception {
        int portA = freePort();
        int lbPort = freePort();
        HttpServer a = startBackend(portA, "hello from backend");
        Config config = new Config(lbPort,
                List.of(new Backend("localhost", portA)),
                "/", 60, 1000, 1000);
        LoadBalancer lb = startLoadBalancer(config, lbPort);

        try {
            HttpResponse<String> response = get(lbPort);
            assertEquals(200, response.statusCode());
            assertTrue(response.body().contains("hello from backend"));
        } finally {
            lb.stop();
            a.stop(0);
        }
    }
}
