package org.example.lb;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Holds the set of backends and selects the next one to serve a request using
 * <strong>round-robin</strong> scheduling, skipping any backend currently
 * marked unhealthy.
 *
 * <p>The backend list itself is fixed at construction (the same servers passed
 * on the command line). Only each backend's health flag changes over time, so
 * we never mutate the list — selection just reads the live health flags.
 *
 * <p>A single {@link AtomicInteger} cursor is shared by all request threads.
 * Each call to {@link #next()} advances it once, giving a fair rotation under
 * concurrency without locks.
 */
public final class BackendPool {

    private final List<Backend> backends;
    private final AtomicInteger cursor = new AtomicInteger(0);

    public BackendPool(List<Backend> backends) {
        if (backends == null || backends.isEmpty()) {
            throw new IllegalArgumentException("BackendPool requires at least one backend");
        }
        this.backends = List.copyOf(backends);
    }

    /**
     * Returns the next healthy backend in round-robin order, or
     * {@link Optional#empty()} if every backend is currently unhealthy.
     *
     * <p>Implementation note: we round-robin over the <em>currently healthy</em>
     * subset rather than over all backends. We snapshot the healthy backends,
     * then index into that snapshot with a shared, monotonically increasing
     * cursor (modulo the snapshot size). This keeps the rotation fair while an
     * unhealthy server is out — each remaining backend still gets an equal
     * share — instead of dumping the missing server's turn onto its neighbour.
     */
    public Optional<Backend> next() {
        List<Backend> healthy = backends.stream().filter(Backend::isHealthy).toList();
        if (healthy.isEmpty()) {
            return Optional.empty();
        }
        // floorMod keeps the index in range even if the counter ever wraps
        // past Integer.MAX_VALUE into negative values.
        int index = Math.floorMod(cursor.getAndIncrement(), healthy.size());
        return Optional.of(healthy.get(index));
    }

    /** All backends, healthy or not. */
    public List<Backend> all() {
        return backends;
    }

    /** Count of backends currently marked healthy. */
    public long healthyCount() {
        return backends.stream().filter(Backend::isHealthy).count();
    }
}
