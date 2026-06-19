package org.example.lb;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * A single backend (origin) server the load balancer can forward to.
 *
 * <p>The {@code host} and {@code port} are immutable identity. Health is the
 * one mutable piece of state and is held in an {@link AtomicBoolean} so the
 * health-check thread and the request-handling threads can read/write it
 * without locking.
 *
 * <p>New backends start <em>healthy</em> so the load balancer is usable before
 * the first health-check cycle completes.
 */
public final class Backend {

    private final String host;
    private final int port;
    private final AtomicBoolean healthy = new AtomicBoolean(true);

    public Backend(String host, int port) {
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("Backend host must not be blank");
        }
        if (port < 1 || port > 65_535) {
            throw new IllegalArgumentException("Backend port out of range: " + port);
        }
        this.host = host;
        this.port = port;
    }

    /**
     * Parses a backend specifier such as {@code localhost:8081},
     * {@code http://localhost:8081}, or {@code example.com} (defaults to
     * port 80).
     */
    public static Backend parse(String spec) {
        String value = spec.trim();
        if (value.startsWith("http://")) {
            value = value.substring("http://".length());
        } else if (value.startsWith("https://")) {
            throw new IllegalArgumentException("https backends are not supported: " + spec);
        }
        // Drop any path/query that followed the authority.
        int slash = value.indexOf('/');
        if (slash >= 0) {
            value = value.substring(0, slash);
        }
        int colon = value.indexOf(':');
        if (colon < 0) {
            return new Backend(value, 80);
        }
        String host = value.substring(0, colon);
        int port = Integer.parseInt(value.substring(colon + 1));
        return new Backend(host, port);
    }

    public String host() {
        return host;
    }

    public int port() {
        return port;
    }

    public boolean isHealthy() {
        return healthy.get();
    }

    /**
     * Updates health state.
     *
     * @return {@code true} if the state actually changed (used to log
     *         transitions only once).
     */
    public boolean setHealthy(boolean value) {
        return healthy.getAndSet(value) != value;
    }

    @Override
    public String toString() {
        return host + ":" + port;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof Backend other)) {
            return false;
        }
        return port == other.port && host.equals(other.host);
    }

    @Override
    public int hashCode() {
        return Objects.hash(host, port);
    }
}
