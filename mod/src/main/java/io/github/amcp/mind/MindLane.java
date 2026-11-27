package io.github.amcp.mind;

import dev.langchain4j.model.chat.response.StreamingHandle;
import io.github.amcp.AMCP;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

/**
 * Serialized execution lane for one cognitive channel ({@link Kind#CHAT} or {@link Kind#WORKER}).
 * Owns its own turn sequence, streaming handle, cancellation token, and {@link TurnSpeechGate}
 * so chat turns never cancel or block background body work and stale HTTP handles never trigger
 * premature completion races.
 */
public final class MindLane {
    enum Kind {
        CHAT,
        WORKER
    }

    record TurnSlot(
            long seq,
            CompletableFuture<Void> prevFuture,
            CompletableFuture<Void> turnFuture,
            AtomicBoolean canceled
    ) {
    }

    private final Kind kind;
    private final String ownerName;
    private final Runnable onCancelWakeup;
    private final Object lock = new Object();
    private final AtomicLong latestTurnSeq = new AtomicLong();
    private final AtomicInteger activeTurns = new AtomicInteger();

    private CompletableFuture<Void> currentTurnFuture = CompletableFuture.completedFuture(null);
    private long canceledFloorSeq;
    private volatile AtomicBoolean activeCanceled;
    private StreamingHandle activeStreamHandle;
    private Runnable activeFinishTurn;
    private TurnSpeechGate activeSpeechGate;
    private volatile boolean streaming;
    private volatile long cancelRequestedMillis;

    MindLane(Kind kind, String ownerName, Runnable onCancelWakeup) {
        this.kind = Objects.requireNonNull(kind, "kind");
        this.ownerName = ownerName == null ? "" : ownerName;
        this.onCancelWakeup = onCancelWakeup;
    }

    Kind kind() {
        return kind;
    }

    boolean isStreaming() {
        return streaming;
    }

    boolean isActive() {
        return streaming || activeTurns.get() > 0;
    }

    long latestSeq() {
        return latestTurnSeq.get();
    }

    long cancelRequestedMillis() {
        return cancelRequestedMillis;
    }

    TurnSpeechGate activeSpeechGate() {
        synchronized (lock) {
            return activeSpeechGate;
        }
    }

    /** Reserves the next serialized slot on this lane, optionally canceling the active turn. */
    TurnSlot reserveTurn(boolean cancelExisting) {
        StreamingHandle handleToCancel = null;
        Runnable finishToRun = null;
        CompletableFuture<Void> prevFuture;
        CompletableFuture<Void> turnFuture = new CompletableFuture<>();
        AtomicBoolean turnCanceled = new AtomicBoolean(false);
        long seq;
        synchronized (lock) {
            if (cancelExisting) {
                PendingCancel pending = prepareCancelLocked(false);
                handleToCancel = pending.handle();
                finishToRun = pending.finish();
            }
            seq = latestTurnSeq.incrementAndGet();
            prevFuture = currentTurnFuture;
            currentTurnFuture = turnFuture;
            activeTurns.incrementAndGet();
        }
        finishCancelOutsideLock(handleToCancel, finishToRun, cancelExisting);
        return new TurnSlot(seq, prevFuture, turnFuture, turnCanceled);
    }

    /** Reserves a turn only if this lane has no queued or streaming work; returns null otherwise. */
    TurnSlot reserveTurnIfIdle() {
        CompletableFuture<Void> prevFuture;
        CompletableFuture<Void> turnFuture = new CompletableFuture<>();
        AtomicBoolean turnCanceled = new AtomicBoolean(false);
        long seq;
        synchronized (lock) {
            if (activeTurns.get() > 0 || streaming || !currentTurnFuture.isDone()) {
                return null;
            }
            seq = latestTurnSeq.incrementAndGet();
            prevFuture = currentTurnFuture;
            currentTurnFuture = turnFuture;
            activeCanceled = turnCanceled;
            activeStreamHandle = null;
            activeFinishTurn = null;
            activeSpeechGate = null;
            cancelRequestedMillis = 0L;
            activeTurns.incrementAndGet();
        }
        return new TurnSlot(seq, prevFuture, turnFuture, turnCanceled);
    }

    /** Activates a previously reserved slot once its predecessor completes, unless superseded or stopped. */
    boolean activateReservedTurn(long seq, AtomicBoolean canceled, BooleanSupplier stillAllowed) {
        synchronized (lock) {
            if (canceled.get()
                    || seq != latestTurnSeq.get()
                    || seq <= canceledFloorSeq
                    || (stillAllowed != null && !stillAllowed.getAsBoolean())) {
                canceled.set(true);
                return false;
            }
            activeCanceled = canceled;
            activeStreamHandle = null;
            activeFinishTurn = null;
            activeSpeechGate = null;
            cancelRequestedMillis = 0L;
            return true;
        }
    }

    void onTurnFinished(CompletableFuture<Void> turnFuture) {
        activeTurns.updateAndGet(v -> Math.max(0, v - 1));
        if (turnFuture != null) {
            turnFuture.complete(null);
        }
    }

    void bindStreamHandleIfActive(AtomicBoolean canceled, StreamingHandle handle,
                                  Runnable finishTurn, TurnSpeechGate gate) {
        boolean shouldCancelNow = false;
        synchronized (lock) {
            if (canceled.get() || activeCanceled != canceled) {
                shouldCancelNow = true;
            } else {
                if (handle != null) {
                    activeStreamHandle = handle;
                }
                activeFinishTurn = finishTurn;
                activeSpeechGate = gate;
                streaming = true;
            }
        }
        if (shouldCancelNow) {
            cancelHandleSafely(handle);
            if (finishTurn != null) {
                finishTurn.run();
            }
        }
    }

    /**
     * Clears the HTTP StreamingHandle when an intermediate tool-calling round ends so a subsequent
     * cancel never mistakes a finished round handle for a live stream and fires {@code finishTurn} early.
     */
    void clearActiveStreamHandleOnRoundBoundary(AtomicBoolean canceled) {
        synchronized (lock) {
            if (activeCanceled == canceled) {
                activeStreamHandle = null;
            }
        }
    }

    void clearActiveStreamIfOwned(AtomicBoolean canceled) {
        synchronized (lock) {
            if (activeCanceled == canceled) {
                streaming = false;
                activeStreamHandle = null;
                activeFinishTurn = null;
                activeSpeechGate = null;
            }
        }
    }

    /** Cancels only this lane's active turn/stream; returns true if an uncanceled turn was flipped. */
    boolean cancelActive() {
        PendingCancel pending;
        synchronized (lock) {
            pending = prepareCancelLocked(true);
        }
        finishCancelOutsideLock(pending.handle(), pending.finish(), true);
        return pending.flippedUncanceled();
    }

    /** Stops and resets all pending turns on this lane (used during character shutdown/dispose). */
    void stopAll() {
        latestTurnSeq.incrementAndGet();
        activeTurns.set(0);
        cancelActive();
        synchronized (lock) {
            activeCanceled = null;
        }
    }

    /** Test hook replacing active cancellation token cleanly while flipping any prior active token. */
    void bindTestToken(AtomicBoolean token) {
        cancelActive();
        synchronized (lock) {
            activeCanceled = token;
            activeStreamHandle = null;
            activeFinishTurn = null;
            activeSpeechGate = null;
            cancelRequestedMillis = 0L;
        }
    }

    boolean isCurrentToken(AtomicBoolean token) {
        return token != null && activeCanceled == token;
    }

    boolean isCanceledOrSuperseded(AtomicBoolean token) {
        return token != null && (token.get() || activeCanceled != token);
    }

    boolean isCurrentCanceled() {
        AtomicBoolean current = activeCanceled;
        return current != null && current.get();
    }

    private record PendingCancel(StreamingHandle handle, Runnable finish, boolean flippedUncanceled) {
    }

    private PendingCancel prepareCancelLocked(boolean advanceFloor) {
        AtomicBoolean prev = activeCanceled;
        StreamingHandle handle = activeStreamHandle;
        Runnable finish = activeFinishTurn;
        activeStreamHandle = null;
        activeFinishTurn = null;
        activeSpeechGate = null;
        streaming = false;
        if (advanceFloor) {
            canceledFloorSeq = Math.max(canceledFloorSeq, latestTurnSeq.get());
        }
        boolean flipped = false;
        if (prev != null && !prev.get()) {
            prev.set(true);
            cancelRequestedMillis = System.currentTimeMillis();
            flipped = true;
        }
        return new PendingCancel(handle, finish, flipped);
    }

    private void finishCancelOutsideLock(StreamingHandle handle, Runnable finish, boolean notifyWakeup) {
        if (handle != null) {
            cancelHandleSafely(handle);
            if (finish != null) {
                finish.run();
            }
        }
        if (notifyWakeup && onCancelWakeup != null) {
            onCancelWakeup.run();
        }
    }

    private void cancelHandleSafely(StreamingHandle handle) {
        if (handle == null) return;
        try {
            handle.cancel();
        } catch (RuntimeException error) {
            AMCP.LOG.warn("[AMCP] {} stream handle cancel error[{}]: {}",
                    kind, ownerName, error.toString());
        }
    }
}
