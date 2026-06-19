package org.example.lb;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Periodically probes every backend and updates its health flag. Runs as a
 * background task (a single-threaded {@link ScheduledExecutorService}) so it is
 * concurrent with — and independent of — request handling.
 *
 * <p>A backend is considered healthy when an HTTP GET to its configured health
 * path returns a 2xx/3xx status within the timeout. Anything else — connection
 * refused, timeout, 4xx, 5xx — marks it unhealthy and it is dropped from the
 * round-robin rotation until a later probe succeeds, at which point it is
 * automatically returned to rotation.
 */
public final class HealthChecker {

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final List<Backend> backends;
    private final String healthPath;
    private final int intervalSeconds;
    private final HttpClient client;
    private final Duration requestTimeout;
    private final ScheduledExecutorService scheduler =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "health-checker");
                t.setDaemon(true);
                return t;
            });

    public HealthChecker(List<Backend> backends, String healthPath, int intervalSeconds,
                         int connectTimeoutMs, int requestTimeoutMs) {
        this.backends = List.copyOf(backends);
        this.healthPath = healthPath.startsWith("/") ? healthPath : "/" + healthPath;
        this.intervalSeconds = intervalSeconds;
        this.requestTimeout = Duration.ofMillis(requestTimeoutMs);
        this.client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(connectTimeoutMs))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    /** Starts periodic checks. The first cycle runs immediately. */
    public void start() {
        scheduler.scheduleWithFixedDelay(this::checkAll, 0, intervalSeconds, TimeUnit.SECONDS);
    }

    public void stop() {
        scheduler.shutdownNow();
    }

    /** Probes every backend once. Exposed so a single cycle can be tested. */
    public void checkAll() {
        for (Backend backend : backends) {
            boolean healthy = probe(backend);
            boolean changed = backend.setHealthy(healthy);
            if (changed) {
                log("Backend " + backend + " is now " + (healthy ? "HEALTHY" : "UNHEALTHY"));
            }
        }
    }

    private boolean probe(Backend backend) {
        URI uri = URI.create("http://" + backend.host() + ":" + backend.port() + healthPath);
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(requestTimeout)
                .GET()
                .build();
        try {
            HttpResponse<Void> response = client.send(request, HttpResponse.BodyHandlers.discarding());
            int code = response.statusCode();
            return code >= 200 && code < 400;
        } catch (Exception e) {
            // Connection refused, timeout, etc. — treat as unhealthy.
            return false;
        }
    }

    private static void log(String message) {
        System.out.println("[" + LocalDateTime.now().format(TS) + "] [health] " + message);
    }
}
