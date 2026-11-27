package io.github.amcp;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class SmoothLocomotionControllerTest {

    @Test
    void stepYawWrapsCleanlyAcross180Boundary() {
        float next = LocomotionMath.stepYaw(175.0f, -175.0f, 30.0f);
        assertEquals(-175.0f, next, 0.01f);

        float clamped = LocomotionMath.stepYaw(-170.0f, 150.0f, 20.0f);
        // Shortest path from -170 to +150 is -40 deg -> clamped step is -20 -> -190 == +170.
        assertEquals(170.0f, clamped, 0.01f);

        assertEquals(-90.0f, LocomotionMath.computeTargetYaw(1.0, 0.0), 0.01f);
        assertEquals(0.0f, LocomotionMath.computeTargetYaw(0.0, 1.0), 0.01f);
        assertEquals(90.0f, LocomotionMath.computeTargetYaw(-1.0, 0.0), 0.01f);
    }

    @Test
    void edgeTriggeredJumpNeverEmitsTwoTicksInARowOrWhileAirborne() {
        assertTrue(LocomotionMath.shouldEmitJumpPulse(true, false, true, true));
        assertFalse(LocomotionMath.shouldEmitJumpPulse(true, true, true, true),
                "consecutive jump hold triggers vanilla noJumpDelay=10 lockout");
        assertFalse(LocomotionMath.shouldEmitJumpPulse(false, false, true, true),
                "must never jump while airborne");
        assertFalse(LocomotionMath.shouldEmitJumpPulse(true, false, true, false),
                "must not jump without headroom clearance");
        assertFalse(LocomotionMath.shouldEmitJumpPulse(true, false, false, true));
    }

    @Test
    void sprintMaintenanceRespectsBrakingHeadingFoodAndSpecialistHandoff() {
        assertTrue(LocomotionMath.shouldMaintainSprint(
                true, 20, false, false, false, 15.0f, 6.0, false));
        assertFalse(LocomotionMath.shouldMaintainSprint(
                true, 6, false, false, false, 0.0f, 6.0, false));
        assertFalse(LocomotionMath.shouldMaintainSprint(
                true, 20, true, false, false, 0.0f, 6.0, false));
        assertFalse(LocomotionMath.shouldMaintainSprint(
                true, 20, false, false, false, 60.0f, 6.0, false));
        assertFalse(LocomotionMath.shouldMaintainSprint(
                true, 20, false, false, false, 0.0f, 1.1, false));
        assertFalse(LocomotionMath.shouldMaintainSprint(
                true, 20, false, false, false, 0.0f, 6.0, true));
    }

    @Test
    void distanceToStepEdgeMatchesCardinalAndDiagonalGeometry() {
        assertEquals(0.5, LocomotionMath.distanceToStepEdge(0.5, 0.5, 0, 0, 1, 0), 1.0e-4);
        assertEquals(0.3, LocomotionMath.distanceToStepEdge(0.7, 0.5, 0, 0, 1, 0), 1.0e-4);

        double expectedCenterEdge = 0.5 * Math.hypot(1.0, 1.0);
        assertEquals(expectedCenterEdge,
                LocomotionMath.distanceToStepEdge(0.5, 0.5, 0, 0, 1, 1), 1.0e-4);
        assertEquals(0.0, LocomotionMath.distanceToStepEdge(1.0, 1.0, 0, 0, 1, 1), 1.0e-4);
    }

    @Test
    void hasPassedWaypointAdvancesSmoothlyWithoutStopping() {
        assertFalse(LocomotionMath.hasPassedWaypoint(0.5, 0.5, 0, 0, 1, 0));
        assertTrue(LocomotionMath.hasPassedWaypoint(1.15, 0.5, 0, 0, 1, 0));
        assertTrue(LocomotionMath.hasPassedWaypoint(1.4, 0.9, 0, 0, 1, 0));
        assertFalse(LocomotionMath.hasPassedWaypoint(1.4, 1.8, 0, 0, 1, 0));
    }

    @Test
    void steeringYawHoldsHeadingInsideDeadzone() {
        float held = LocomotionMath.computeSteeringYaw(42.0f, 0.12, -0.15, 0.0f, 32.0f, 12.0f);
        assertEquals(42.0f, held, 0.01f);
    }

    @Test
    void steeringYawAllowsCleanCornerTurnAndDampsLeftRightReversals() {
        // Moderate non-reversing turn (70 deg) stays bounded by maxStepDeg (55 deg)
        float stepped = LocomotionMath.computeSteeringYaw(0.0f, -1.0, 0.36, 0.0f, 55.0f, 12.0f);
        assertEquals(55.0f, stepped, 0.05f);

        // Deliberate sharp (>85 deg) corner in non-reversing state aligns crisply for sprint entry
        float corner = LocomotionMath.computeSteeringYaw(0.0f, -0.1, -2.0, 0.0f, 55.0f, 12.0f);
        assertTrue(Math.abs(LocomotionMath.wrapDegrees(corner)) > 170.0f);

        // Immediate sign reversal (prevStep=+25, delta=-65) is damped to reversalCapDeg (12 deg)
        float reversed = LocomotionMath.computeSteeringYaw(20.0f, 2.0, 2.0, 25.0f, 55.0f, 12.0f);
        assertEquals(8.0f, reversed, 0.05f);
    }

    @Test
    void waterSwimPitchWaypointAndSprintSwimMathRespectsBounds() {
        // Diving straight down (+39..+78 deg positive pitch in Minecraft)
        float divePitch = LocomotionMath.computeSwimPitch(0.5, -2.5, 0.0, 15.0f, 78.0f);
        assertTrue(divePitch > 60.0f && divePitch <= 78.0f, "expected steep dive pitch: " + divePitch);

        // Surfacing upward (negative pitch)
        float surfacePitch = LocomotionMath.computeSwimPitch(0.5, 2.5, 0.0, -65.0f, -15.0f);
        assertTrue(surfacePitch < -50.0f && surfacePitch >= -65.0f, "expected steep surface pitch: " + surfacePitch);

        // Clamped level cruise
        float levelPitch = LocomotionMath.computeSwimPitch(2.0, 0.0, 0.0, -30.0f, 30.0f);
        assertEquals(0.0f, levelPitch, 0.01f);

        // 3D waypoint check requires both XZ proximity and Y proximity
        assertTrue(LocomotionMath.hasPassedWaypoint3D(5.4, 10.2, 5.4, 5, 10, 5));
        assertFalse(LocomotionMath.hasPassedWaypoint3D(5.4, 12.0, 5.4, 5, 10, 5));
        assertFalse(LocomotionMath.hasPassedWaypoint3D(6.5, 10.2, 5.4, 5, 10, 5));

        // Sprint-swim engages when underwater with valid food & heading, yields on shore exit / straight vertical
        assertTrue(LocomotionMath.shouldSprintSwim(true, 20, false, false, true, false, false, 10.0f));
        assertFalse(LocomotionMath.shouldSprintSwim(true, 20, false, false, false, false, false, 0.0f));
        assertFalse(LocomotionMath.shouldSprintSwim(true, 20, false, false, true, true, false, 0.0f));
        assertFalse(LocomotionMath.shouldSprintSwim(true, 20, false, false, true, false, true, 0.0f));
    }
}
