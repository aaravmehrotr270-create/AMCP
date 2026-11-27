package io.github.amcp.mind;

import dev.langchain4j.model.chat.response.StreamingHandle;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Tests isolating Chat/Worker lane cancellation and stale-handle round boundary cleanup. */
final class MindLaneTest {

    private static final class StubHandle implements StreamingHandle {
        final AtomicInteger cancelCount = new AtomicInteger();
        volatile boolean cancelled;

        @Override
        public void cancel() {
            cancelled = true;
            cancelCount.incrementAndGet();
        }

        @Override
        public boolean isCancelled() {
            return cancelled;
        }
    }

    @Test
    void cancelingChatLaneNeverInterruptsWorkerLaneAndViceVersa() {
        MindLane chatLane = new MindLane(MindLane.Kind.CHAT, "XiaoJing", () -> {});
        MindLane workerLane = new MindLane(MindLane.Kind.WORKER, "XiaoJing", () -> {});

        MindLane.TurnSlot workerSlot = workerLane.reserveTurn(true);
        assertTrue(workerLane.activateReservedTurn(workerSlot.seq(), workerSlot.canceled(), () -> true));
        MindLane.TurnSlot chatSlot = chatLane.reserveTurn(true);
        assertTrue(chatLane.activateReservedTurn(chatSlot.seq(), chatSlot.canceled(), () -> true));

        // New chat line cancels Chat Lane only.
        MindLane.TurnSlot nextChatSlot = chatLane.reserveTurn(true);
        assertTrue(chatSlot.canceled().get(), "previous chat turn must cancel on new chat");
        assertFalse(workerSlot.canceled().get(), "worker turn must survive chat preemption");
        assertTrue(chatLane.activateReservedTurn(nextChatSlot.seq(), nextChatSlot.canceled(), () -> true));

        // Replacing worker cancels Worker Lane only.
        assertTrue(workerLane.cancelActive());
        assertTrue(workerSlot.canceled().get(), "worker turn must flip when explicitly canceled");
        assertFalse(nextChatSlot.canceled().get(), "active chat turn must remain unaffected by worker cancel");
    }

    @Test
    void roundBoundaryCleanupPreventsStaleHandlePrematureFinishRace() {
        MindLane lane = new MindLane(MindLane.Kind.WORKER, "XiaoJing", () -> {});
        MindLane.TurnSlot slot = lane.reserveTurn(true);
        assertTrue(lane.activateReservedTurn(slot.seq(), slot.canceled(), () -> true));

        StubHandle round1Handle = new StubHandle();
        AtomicInteger finishCalls = new AtomicInteger();
        Runnable finishTurn = () -> {
            finishCalls.incrementAndGet();
            lane.onTurnFinished(slot.turnFuture());
        };
        TurnSpeechGate gate = new TurnSpeechGate(TurnSpeechGate.Mode.WORKER);

        lane.bindStreamHandleIfActive(slot.canceled(), round1Handle, finishTurn, gate);
        assertTrue(lane.isStreaming());

        // Round 1 ends to execute a tool; clear the HTTP handle so cancel won't fire finishTurn early.
        lane.clearActiveStreamHandleOnRoundBoundary(slot.canceled());
        assertTrue(lane.cancelActive());
        assertTrue(slot.canceled().get());
        assertEquals(0, round1Handle.cancelCount.get(),
                "stale handle from finished HTTP round must not be canceled again");
        assertEquals(0, finishCalls.get(),
                "finishTurn must wait for tool unwind/onError instead of firing early");
        assertFalse(slot.turnFuture().isDone(),
                "turnFuture must stay open until tool execution finishes unwinding");

        // Now simulate round 2 with an actually open HTTP stream handle.
        MindLane.TurnSlot slot2 = lane.reserveTurn(true);
        assertTrue(lane.activateReservedTurn(slot2.seq(), slot2.canceled(), () -> true));
        StubHandle liveHandle = new StubHandle();
        AtomicInteger finish2Calls = new AtomicInteger();
        lane.bindStreamHandleIfActive(
                slot2.canceled(),
                liveHandle,
                () -> {
                    finish2Calls.incrementAndGet();
                    lane.onTurnFinished(slot2.turnFuture());
                },
                new TurnSpeechGate(TurnSpeechGate.Mode.WORKER));

        assertTrue(lane.cancelActive());
        assertEquals(1, liveHandle.cancelCount.get(), "live HTTP stream handle must be canceled");
        assertEquals(1, finish2Calls.get(), "canceling live stream handle must complete turnFuture");
        assertTrue(slot2.turnFuture().isDone());
    }

    @Test
    void queuedSlotAfterCancelAbortsActivationCleanly() {
        MindLane lane = new MindLane(MindLane.Kind.CHAT, "XiaoJing", () -> {});
        MindLane.TurnSlot slot = lane.reserveTurn(true);
        // Simulate STOP arriving before virtual thread activates the slot.
        lane.cancelActive();
        assertFalse(lane.activateReservedTurn(slot.seq(), slot.canceled(), () -> true));
        assertTrue(slot.canceled().get());
    }

    @Test
    void bindTestTokenFlipsPriorTokenOnly() {
        MindLane lane = new MindLane(MindLane.Kind.WORKER, "XiaoJing", () -> {});
        AtomicBoolean first = new AtomicBoolean(false);
        AtomicBoolean second = new AtomicBoolean(false);
        lane.bindTestToken(first);
        lane.bindTestToken(second);
        assertTrue(first.get());
        assertFalse(second.get());
        lane.cancelActive();
        assertTrue(second.get());
    }
}
