package io.github.amcp;

import net.minecraft.server.MinecraftServer;

import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Single server-thread bridge for synchronous mind-thread queries and read/transfer operations.
 * Replaces duplicated per-feature ConcurrentLinkedQueue request/response boilerplate.
 */
public final class ServerQueryBridge {

    private record PendingTask<T>(Supplier<T> work, CompletableFuture<T> future) {
        void run() {
            try {
                future.complete(work.get());
            } catch (RuntimeException error) {
                AMCP.LOG.warn("[AMCP] server query failed: {}", error.toString());
                future.completeExceptionally(error);
            }
        }
    }

    private final ConcurrentLinkedQueue<PendingTask<?>> queue = new ConcurrentLinkedQueue<>();

    /** Execute {@code work} on the server thread and await its result up to {@code timeoutMs}. */
    public <T> T await(MinecraftServer server, String label, Supplier<T> work, long timeoutMs, T fallback) {
        if (work == null) return fallback;
        if (server != null && server.isSameThread()) {
            try {
                return work.get();
            } catch (RuntimeException error) {
                AMCP.LOG.warn("[AMCP] server-thread query '{}' failed: {}", label, error.toString());
                return fallback;
            }
        }
        CompletableFuture<T> future = new CompletableFuture<>();
        queue.add(new PendingTask<>(work, future));
        try {
            return future.get(Math.max(100L, timeoutMs), TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            AMCP.LOG.warn("[AMCP] query '{}' interrupted", label);
            return fallback;
        } catch (CancellationException cancelled) {
            return fallback;
        } catch (Exception error) {
            AMCP.LOG.warn("[AMCP] query '{}' failed: {}", label, error.toString());
            return fallback;
        }
    }

    /** Enqueue a non-blocking action to run on the next server tick drain. */
    public void enqueue(Runnable work) {
        if (work == null) return;
        queue.add(new PendingTask<>(() -> {
            work.run();
            return Boolean.TRUE;
        }, new CompletableFuture<>()));
    }

    /** True if any queued query or deferred action is waiting to be drained. */
    public boolean hasPending() {
        return !queue.isEmpty();
    }

    /** Drain all queued tasks on the server tick thread. */
    public void drainAll() {
        PendingTask<?> task;
        while ((task = queue.poll()) != null) {
            task.run();
        }
    }

    /** Cancel any waiting futures on character disposal. */
    public void clear() {
        PendingTask<?> task;
        while ((task = queue.poll()) != null) {
            task.future().cancel(false);
        }
    }
}
