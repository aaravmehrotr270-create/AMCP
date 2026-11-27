package io.github.amcp;

import io.github.amcp.exec.Actuator;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Unit tests for {@link IntentArbiter} SSOT preemption, ambient work, and listener events. */
final class IntentArbiterTest {

    private static final class StubActuator implements Actuator {
        private final Intent.Kind kind;
        private Intent current;
        private Status statusToReturn = Status.RUNNING;
        int stopCount;
        String lastStopReason;

        StubActuator(Intent.Kind kind) {
            this.kind = kind;
        }

        @Override public Intent.Kind kind() { return kind; }
        @Override public void start(Intent intent) { this.current = intent; }
        @Override public Status tick() { return statusToReturn; }
        @Override public void stop(String reason) {
            stopCount++;
            lastStopReason = reason;
            current = null;
        }
        @Override public IntentResult evaluate(Intent intent) {
            return IntentResult.succeeded(intent, "done:" + intent.source());
        }
    }

    private record FinishedEvent(Intent intent, IntentResult result, Intent preemptedBy) {}

    private static IntentArbiter newArbiterWithAllKinds(List<FinishedEvent> events) {
        IntentArbiter arbiter = new IntentArbiter();
        for (Intent.Kind kind : Intent.Kind.values()) {
            arbiter.register(new StubActuator(kind));
        }
        arbiter.setListener((intent, result, preemptedBy) ->
                events.add(new FinishedEvent(intent, result, preemptedBy)));
        return arbiter;
    }

    @Test
    void ambientIntentDoesNotCountAsActiveWorkAndYieldsToLowPriorityWork() {
        List<FinishedEvent> events = new ArrayList<>();
        IntentArbiter arbiter = newArbiterWithAllKinds(events);

        Intent embodimentMove = Intent.command(Intent.Kind.MOVE, "java.embodiment", 5,
                Map.of(), "wander", 100L);
        assertTrue(embodimentMove.isAmbient());
        assertTrue(arbiter.submit(embodimentMove, null).isAccepted());
        assertFalse(arbiter.hasActiveWork());
        assertNull(arbiter.activeWork());

        Intent lowBuild = Intent.command(Intent.Kind.BUILD, "mind.build", 1, Map.of(), "built", 500L);
        assertTrue(arbiter.submit(lowBuild, null).isAccepted());
        assertTrue(arbiter.hasActiveWork());
        assertEquals(lowBuild.id(), arbiter.active().id());
        assertEquals(1, events.size());
        assertEquals(embodimentMove.id(), events.get(0).intent().id());
        assertEquals(lowBuild.id(), events.get(0).preemptedBy().id());
    }

    @Test
    void mindSubmissionsSupersedeMoveLookAndDropButNotStickyBuildOrMineOrSafety() {
        List<FinishedEvent> events = new ArrayList<>();
        IntentArbiter arbiter = newArbiterWithAllKinds(events);

        // MOVE(80) superseded by lower-priority mind.craft(40)
        Intent move = Intent.command(Intent.Kind.MOVE, "mind.goto", 80, Map.of(), "arrived", 200L);
        assertTrue(arbiter.submit(move, null).isAccepted());
        Intent craft = Intent.autonomous(Intent.Kind.CRAFT, "mind.craft", Map.of(), "crafted", 500L);
        assertTrue(arbiter.submit(craft, null).isAccepted());
        assertEquals(craft.id(), arbiter.active().id());

        // Equal-priority mind.mine cannot preempt sticky CRAFT(40)
        Intent mine = Intent.autonomous(Intent.Kind.MINE, "mind.collect", Map.of(), "mined", 500L);
        IntentResult rejectedMine = arbiter.submit(mine, null);
        assertFalse(rejectedMine.isAccepted());
        assertEquals(craft.id(), arbiter.active().id());

        // SAFETY(100) preempts CRAFT, and mind.goto(80) cannot preempt SAFETY(100)
        Intent safety = Intent.safety("hazard");
        assertTrue(arbiter.submit(safety, null).isAccepted());
        IntentResult rejectedMove = arbiter.submit(move, null);
        assertFalse(rejectedMove.isAccepted());
        assertEquals(safety.id(), arbiter.active().id());

        // mind.drop(75) superseded by mind.equip(75)
        arbiter.cancel(java.util.UUID.randomUUID(), null, "clear");
        Intent drop = Intent.command(Intent.Kind.INTERACT, "mind.drop", 75, Map.of(), "dropped", 200L);
        assertTrue(arbiter.submit(drop, null).isAccepted());
        Intent equip = Intent.command(Intent.Kind.INTERACT, "mind.equip", 75, Map.of(), "equipped", 200L);
        assertTrue(arbiter.submit(equip, null).isAccepted());
        assertEquals(equip.id(), arbiter.active().id());
    }

    @Test
    void cancelAmbientAndListenerDistinguishCancelDeadlineAndNaturalFinish() {
        List<FinishedEvent> events = new ArrayList<>();
        IntentArbiter arbiter = new IntentArbiter();
        StubActuator idleAct = new StubActuator(Intent.Kind.IDLE);
        StubActuator mineAct = new StubActuator(Intent.Kind.MINE);
        arbiter.register(idleAct);
        arbiter.register(mineAct);
        arbiter.setListener((intent, result, preemptedBy) ->
                events.add(new FinishedEvent(intent, result, preemptedBy)));

        // Ambient cancel works; cancelAmbient ignores non-ambient work
        Intent idle = Intent.command(Intent.Kind.IDLE, "java.idle", 0, Map.of(), "idle", 100L);
        arbiter.submit(idle, null);
        assertTrue(arbiter.cancelAmbient(null, "busy"));
        assertEquals(1, idleAct.stopCount);
        assertNull(events.get(0).preemptedBy());
        assertEquals(IntentResult.Status.PREEMPTED, events.get(0).result().status());

        Intent mine = Intent.autonomous(Intent.Kind.MINE, "mind.collect", Map.of(), "mined", 50L);
        arbiter.submit(mine, null);
        assertFalse(arbiter.cancelAmbient(null, "busy"));
        assertNotNull(arbiter.active());

        // Deadline expiration emits UNKNOWN with null preemptedBy
        arbiter.tick(51L, null);
        assertNull(arbiter.active());
        assertEquals(2, events.size());
        assertNull(events.get(1).preemptedBy());
        assertEquals(IntentResult.Status.UNKNOWN, events.get(1).result().status());

        // Natural finish emits SUCCEEDED with null preemptedBy
        Intent mine2 = Intent.autonomous(Intent.Kind.MINE, "mind.collect", Map.of(), "mined", 500L);
        arbiter.submit(mine2, null);
        mineAct.statusToReturn = Actuator.Status.FINISHED;
        arbiter.tick(100L, null);
        assertNull(arbiter.active());
        assertEquals(3, events.size());
        assertNull(events.get(2).preemptedBy());
        assertEquals(IntentResult.Status.SUCCEEDED, events.get(2).result().status());
    }
}
