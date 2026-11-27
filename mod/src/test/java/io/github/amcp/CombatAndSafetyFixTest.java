package io.github.amcp;

import io.github.amcp.exec.Actuator;
import io.github.amcp.exec.CombatMath;
import io.github.amcp.exec.CombatMath.ThreatAssessment;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Pure-JVM unit tests for r71 BodyResourceLock mainhand handoff and IntentArbiter failure reporting. */
final class CombatAndSafetyFixTest {

    @Test
    void resourceLockReleaseAllowsIntentToAcquireMainhandImmediately() {
        BodyResourceLock lock = new BodyResourceLock();
        assertTrue(lock.tryAcquire(BodyResourceLock.Slot.MAINHAND, "safety.combat", BodyResourceLock.PRIORITY_REFLEX));
        assertFalse(lock.tryAcquire(BodyResourceLock.Slot.MAINHAND, "interact.attack", BodyResourceLock.PRIORITY_INTENT));
        assertFalse(lock.tryAcquire(BodyResourceLock.Slot.MAINHAND, "interact.eat", BodyResourceLock.PRIORITY_INTENT));
        assertEquals("safety.combat", lock.ownerOf(BodyResourceLock.Slot.MAINHAND));

        lock.release(BodyResourceLock.Slot.MAINHAND, "safety.combat");
        assertNull(lock.ownerOf(BodyResourceLock.Slot.MAINHAND));
        assertTrue(lock.tryAcquire(BodyResourceLock.Slot.MAINHAND, "interact.attack", BodyResourceLock.PRIORITY_INTENT));
        lock.release(BodyResourceLock.Slot.MAINHAND, "interact.attack");
        assertTrue(lock.tryAcquire(BodyResourceLock.Slot.MAINHAND, "interact.eat", BodyResourceLock.PRIORITY_INTENT));
    }

    @Test
    void intentArbiterReportsFailureReasonToListenerAndResultHistory() {
        List<IntentResult> finishedResults = new ArrayList<>();
        IntentArbiter arbiter = new IntentArbiter();
        arbiter.setListener((intent, result, preemptedBy) -> finishedResults.add(result));
        arbiter.register(new Actuator() {
            @Override public Intent.Kind kind() { return Intent.Kind.INTERACT; }
            @Override public void start(Intent intent) {}
            @Override public Status tick() { return Status.FINISHED; }
            @Override public void stop(String reason) {}
            @Override public IntentResult evaluate(Intent intent) {
                return IntentResult.failed(intent, "MAINHAND_BUSY:safety.combat");
            }
        });

        Intent attack = Intent.command(Intent.Kind.INTERACT, "mind.attack", 75, Map.of(), "attacked", 200L);
        assertTrue(arbiter.submit(attack, null).isAccepted());
        arbiter.tick(1L, null);

        assertEquals(1, finishedResults.size());
        assertTrue(finishedResults.get(0).summary().contains("FAILED (MAINHAND_BUSY:safety.combat)"));
        assertTrue(arbiter.resultOf(attack.id()).summary().contains("MAINHAND_BUSY:safety.combat"));
    }

    @Test
    void aabbSurfaceDistanceMatchesTallEndermanAndWideSpiderReach() {
        // Eye at (0, 2.62, 0), Enderman 2.9m tall standing 1.5m lower at x=2.1..2.7, y=-1.5..1.4, z=-0.3..0.3:
        // Center-to-center (2.4, -0.05, 0) is 2.4^2 + 2.67^2 = 12.89 (> 10.5625), which previously triggered
        // false OUT_OF_REACH, while nearest AABB surface is only 2.1^2 + 1.22^2 = 5.90 (< 10.5625).
        double closeSurfaceSq = io.github.amcp.exec.CombatMath.distanceToBoxSqr(
                0.0, 2.62, 0.0,
                2.1, -1.5, -0.3,
                2.7, 1.4, 0.3);
        assertTrue(closeSurfaceSq < 10.5625,
                "tall Enderman AABB surface should be inside 3.25m melee reach, got sq=" + closeSurfaceSq);

        double farSurfaceSq = io.github.amcp.exec.CombatMath.distanceToBoxSqr(
                0.0, 2.62, 0.0,
                4.5, 0.0, -0.3,
                5.1, 2.9, 0.3);
        assertTrue(farSurfaceSq > 10.5625,
                "truly distant target must stay outside 3.25m reach, got sq=" + farSurfaceSq);
    }

    @Test
    void combatCandidateScoringPrefersSameLevelVisibleAndHostileTargeting() {
        double sameLevelAggro = io.github.amcp.exec.CombatMath.scoreCombatCandidate(
                6.0, 0.5, false, true, true);
        double elevatedCaveMob = io.github.amcp.exec.CombatMath.scoreCombatCandidate(
                5.0, 11.0, false, false, false);
        assertTrue(sameLevelAggro < elevatedCaveMob,
                "same-level aggroed visible target must outrank elevated cave mob: "
                        + sameLevelAggro + " vs " + elevatedCaveMob);
    }

    @Test
    void intentArbiterPreemptionIncludesPreemptingKindAndSource() {
        IntentArbiter arbiter = new IntentArbiter();
        Actuator noopInteract = new Actuator() {
            @Override public Intent.Kind kind() { return Intent.Kind.INTERACT; }
            @Override public void start(Intent intent) {}
            @Override public Status tick() { return Status.RUNNING; }
            @Override public void stop(String reason) {}
            @Override public IntentResult evaluate(Intent intent) { return IntentResult.failed(intent, "NONE"); }
        };
        Actuator noopSafety = new Actuator() {
            @Override public Intent.Kind kind() { return Intent.Kind.SAFETY; }
            @Override public void start(Intent intent) {}
            @Override public Status tick() { return Status.RUNNING; }
            @Override public void stop(String reason) {}
            @Override public IntentResult evaluate(Intent intent) { return IntentResult.succeeded(intent, "safe"); }
        };
        arbiter.register(noopInteract);
        arbiter.register(noopSafety);

        Intent interact = Intent.command(Intent.Kind.INTERACT, "mind.attack", 80, Map.of(), "attack", 200L);
        assertTrue(arbiter.submit(interact, null).isAccepted());
        Intent safety = Intent.safety("hazard");
        assertTrue(arbiter.submit(safety, null).isAccepted());

        IntentResult lost = arbiter.resultOf(interact.id());
        assertEquals(IntentResult.Status.PREEMPTED, lost.status());
        assertEquals("by=" + safety.id(), lost.reason());
        assertTrue(lost.summary().contains("SAFETY:java.safety"),
                "PREEMPTED summary must expose preempting kind:source, got " + lost.summary());
    }

    @Test
    void assessThreatOvermatchFleesWardenPiglinBruteAndBossesButFightsZombies() {
        // Warden stats vs full iron armor (15 armor, 0 toughness) + iron sword (6 dmg): Warden dominates.
        ThreatAssessment vsWarden = CombatMath.assessThreatOvermatch(
                20.0f, 15.0, 0.0, 6.0,
                500.0f, 500.0f, 0.0, 0.0, 30.0, 1);
        assertTrue(vsWarden.overpowered(), "Warden vs iron gear must be classified overpowered: " + vsWarden);

        // Unarmored / lightly geared player with stone sword (5 dmg, armor 0) vs Piglin Brute (50 HP, 10 dmg)
        ThreatAssessment bruteVsStarter = CombatMath.assessThreatOvermatch(
                20.0f, 0.0, 0.0, 5.0,
                50.0f, 50.0f, 0.0, 0.0, 10.0, 1);
        assertTrue(bruteVsStarter.overpowered(),
                "Piglin Brute vs unarmored starter must be overpowered (2 hits to die): " + bruteVsStarter);

        // Late-game heavily geared player (netherite armor 20, toughness 12, sharp sword 12 dmg) vs regular Zombie (20 HP, 3 dmg)
        ThreatAssessment zombieVsGeared = CombatMath.assessThreatOvermatch(
                20.0f, 20.0, 12.0, 12.0,
                20.0f, 20.0f, 2.0, 0.0, 3.0, 1);
        assertFalse(zombieVsGeared.overpowered(), "Single zombie vs diamond/netherite gear is fightable: " + zombieVsGeared);

        // Early iron-sword player (20 HP, 6 armor, 6 dmg) vs single zombie (20 HP, 2 armor, 3 dmg)
        ThreatAssessment zombieVsEarly = CombatMath.assessThreatOvermatch(
                20.0f, 6.0, 0.0, 6.0,
                20.0f, 20.0f, 2.0, 0.0, 3.0, 1);
        assertFalse(zombieVsEarly.overpowered(), "Single zombie vs early sword player must be fightable: " + zombieVsEarly);

        // Single Enderman (40 HP, 7 dmg) vs iron sword (6 dmg, armor 0) stays fightable when alone,
        // while Piglin Brute / Warden / modded boss / grouped Endermen are overpowered.
        ThreatAssessment soloEnderman = CombatMath.assessThreatOvermatch(
                20.0f, 0.0, 0.0, 6.0,
                40.0f, 40.0f, 0.0, 0.0, 7.0, 1);
        assertFalse(soloEnderman.overpowered(), "Single Enderman with iron sword should not panic-flee: " + soloEnderman);

        ThreatAssessment twinEndermen = CombatMath.assessThreatOvermatch(
                20.0f, 0.0, 0.0, 6.0,
                40.0f, 40.0f, 0.0, 0.0, 7.0, 2);
        assertTrue(twinEndermen.overpowered(), "Swarm of Endermen without armor must flee: " + twinEndermen);

        // Modded boss (120 HP, 12 armor, 4 toughness, 14 dmg) vs iron-geared player (20 HP, 12 armor, 0 toughness, 6 dmg)
        ThreatAssessment moddedBoss = CombatMath.assessThreatOvermatch(
                20.0f, 12.0, 0.0, 6.0,
                120.0f, 120.0f, 12.0, 4.0, 14.0, 1);
        assertTrue(moddedBoss.overpowered(), "High-stat modded boss must be classified overpowered: " + moddedBoss);
    }
}
