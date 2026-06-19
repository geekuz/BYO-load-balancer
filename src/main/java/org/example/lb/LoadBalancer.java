package org.example.lb;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The load balancer server. Owns the listening socket, the backend pool, the
 * worker thread pool, and the background health checker, and wires them
 * together.
 *
 * <p>Concurrency model: the main thread does nothing but {@code accept()} new
 * connections and hand each one to a worker thread (a cached thread pool). This
 * keeps the accept loop tight so it can absorb bursts of clients, while each
 * worker independently does the (blocking) forward-and-stream work.
 */
public final class LoadBalancer {

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final Config config;
    private final BackendPool pool;
    private final ExecutorService workers;
    private final HealthChecker healthChecker;
    private volatile boolean running;

    public LoadBalancer(Config config) {
        this.config = config;
        this.pool = new BackendPool(config.backends());
        this.workers = Executors.newCachedThreadPool();
        this.healthChecker = new HealthChecker(
                config.backends(),
                config.healthPath(),
                config.healthIntervalSeconds(),
                config.connectTimeoutMs(),
                config.healthTimeoutMs());
    }

    /**
     * Binds the listening socket and serves connections until the process is
     * interrupted. Blocks the calling thread on the accept loop.
     */
    public void start() throws IOException {
        healthChecker.start();
        running = true;

        // Stop background resources cleanly on Ctrl-C.
        Runtime.getRuntime().addShutdownHook(new Thread(this::stop, "lb-shutdown"));

        try (ServerSocket server = new ServerSocket(config.listenPort())) {
            log("Load balancer listening on port " + config.listenPort());
            log("Backends: " + config.backends());
            log("Health checks: GET " + config.healthPath()
                    + " every " + config.healthIntervalSeconds() + "s");

            while (running) {
                Socket client = server.accept();
                workers.submit(new ConnectionHandler(client, pool, config.connectTimeoutMs()));
            }
        } catch (IOException e) {
            if (running) {
                throw e; // unexpected failure, not a clean shutdown
            }
        } finally {
            stop();
        }
    }

    /** Signals the accept loop to stop and tears down background resources. */
    public void stop() {
        running = false;
        healthChecker.stop();
        workers.shutdown();
    }

    private static void log(String message) {
        System.out.println("[" + LocalDateTime.now().format(TS) + "] " + message);
    }
}
