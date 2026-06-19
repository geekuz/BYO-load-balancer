package org.example.lb;

import java.util.ArrayList;
import java.util.List;

/**
 * Immutable runtime configuration for the load balancer.
 *
 * <p>Parsed from command-line arguments. See {@link #parse(String[])} for the
 * accepted flags and their defaults.
 */
public final class Config {

    public static final int DEFAULT_PORT = 8080;
    public static final String DEFAULT_HEALTH_PATH = "/";
    public static final int DEFAULT_HEALTH_INTERVAL_SECONDS = 10;
    public static final int DEFAULT_CONNECT_TIMEOUT_MS = 2_000;
    public static final int DEFAULT_HEALTH_TIMEOUT_MS = 2_000;

    private final int listenPort;
    private final List<Backend> backends;
    private final String healthPath;
    private final int healthIntervalSeconds;
    private final int connectTimeoutMs;
    private final int healthTimeoutMs;

    public Config(int listenPort,
                  List<Backend> backends,
                  String healthPath,
                  int healthIntervalSeconds,
                  int connectTimeoutMs,
                  int healthTimeoutMs) {
        if (backends == null || backends.isEmpty()) {
            throw new IllegalArgumentException("At least one --backend is required");
        }
        this.listenPort = listenPort;
        this.backends = List.copyOf(backends);
        this.healthPath = healthPath;
        this.healthIntervalSeconds = healthIntervalSeconds;
        this.connectTimeoutMs = connectTimeoutMs;
        this.healthTimeoutMs = healthTimeoutMs;
    }

    /**
     * Parses CLI arguments into a {@link Config}.
     *
     * <pre>
     *   --port &lt;n&gt;                 Port to listen on (default 8080)
     *   --backends host:port,...   Comma-separated backend list
     *   --backend host:port        Repeatable single-backend flag
     *   --health-path /path        Path probed by health checks (default "/")
     *   --health-interval &lt;sec&gt;    Seconds between health checks (default 10)
     *   --connect-timeout &lt;ms&gt;     Backend connect timeout (default 2000)
     *   --health-timeout &lt;ms&gt;      Health-check timeout (default 2000)
     * </pre>
     *
     * A backend may be written as {@code host:port}, {@code host} (port 80),
     * or {@code http://host:port}. The scheme, if present, must be http.
     */
    public static Config parse(String[] args) {
        int port = DEFAULT_PORT;
        List<Backend> backends = new ArrayList<>();
        String healthPath = DEFAULT_HEALTH_PATH;
        int healthInterval = DEFAULT_HEALTH_INTERVAL_SECONDS;
        int connectTimeout = DEFAULT_CONNECT_TIMEOUT_MS;
        int healthTimeout = DEFAULT_HEALTH_TIMEOUT_MS;

        for (int i = 0; i < args.length; i++) {
            String flag = args[i];
            switch (flag) {
                case "--port" -> port = Integer.parseInt(requireValue(args, ++i, flag));
                case "--backend" -> backends.add(Backend.parse(requireValue(args, ++i, flag)));
                case "--backends" -> {
                    for (String token : requireValue(args, ++i, flag).split(",")) {
                        String trimmed = token.trim();
                        if (!trimmed.isEmpty()) {
                            backends.add(Backend.parse(trimmed));
                        }
                    }
                }
                case "--health-path" -> healthPath = requireValue(args, ++i, flag);
                case "--health-interval" -> healthInterval = Integer.parseInt(requireValue(args, ++i, flag));
                case "--connect-timeout" -> connectTimeout = Integer.parseInt(requireValue(args, ++i, flag));
                case "--health-timeout" -> healthTimeout = Integer.parseInt(requireValue(args, ++i, flag));
                default -> throw new IllegalArgumentException("Unknown argument: " + flag);
            }
        }

        return new Config(port, backends, healthPath, healthInterval, connectTimeout, healthTimeout);
    }

    private static String requireValue(String[] args, int index, String flag) {
        if (index >= args.length) {
            throw new IllegalArgumentException("Missing value for " + flag);
        }
        return args[index];
    }

    public int listenPort() {
        return listenPort;
    }

    public List<Backend> backends() {
        return backends;
    }

    public String healthPath() {
        return healthPath;
    }

    public int healthIntervalSeconds() {
        return healthIntervalSeconds;
    }

    public int connectTimeoutMs() {
        return connectTimeoutMs;
    }

    public int healthTimeoutMs() {
        return healthTimeoutMs;
    }
}
