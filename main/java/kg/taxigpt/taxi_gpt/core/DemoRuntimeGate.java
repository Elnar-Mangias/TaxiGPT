package kg.taxigpt.taxi_gpt.core;

import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Supplier;

/** In-memory fail-closed gate for DEMO-only background work. */
@Component
public class DemoRuntimeGate {

    public final class Fence implements AutoCloseable {
        private boolean closed;

        private Fence() {}

        @Override
        public void close() {
            if (!closed) {
                closed = true;
                lifecycle.writeLock().unlock();
            }
        }
    }

    private final ReentrantReadWriteLock lifecycle = new ReentrantReadWriteLock();
    private volatile boolean enabled;

    public boolean isEnabled() {
        return enabled;
    }

    public void enable() {
        lifecycle.writeLock().lock();
        try {
            enabled = true;
        } finally {
            lifecycle.writeLock().unlock();
        }
    }

    public void disable() {
        try (Fence ignored = fenceOff()) {
            // Acquiring the write lock waits for any active DEMO operation to finish.
        }
    }

    /** Blocks new DEMO work and waits for any in-flight guarded operation to finish. */
    public Fence fenceOff() {
        lifecycle.writeLock().lock();
        enabled = false;
        return new Fence();
    }

    /** Runs one complete DEMO operation only while ON; the fence serializes shutdown with it. */
    public boolean runIfEnabled(Runnable operation) {
        return computeIfEnabled(() -> {
            operation.run();
            return Boolean.TRUE;
        }).isPresent();
    }

    public <T> Optional<T> computeIfEnabled(Supplier<T> operation) {
        lifecycle.readLock().lock();
        try {
            if (!enabled) return Optional.empty();
            return Optional.ofNullable(operation.get());
        } finally {
            lifecycle.readLock().unlock();
        }
    }
}
