package io.github.amcp;

/**
 * Pure-Java locomotion math and invariants shared by {@link SmoothLocomotionController}
 * and unit-tested cleanly on the JVM classpath without Minecraft bootstrap.
 */
final class LocomotionMath {
    private static final double ADVANCE_DIST_MAX = 0.48;
    private static final double ADVANCE_PASS_T = 0.85;
    private static final double ADVANCE_PERP_MAX = 1.10;
    static final double MIN_YAW_UPDATE_DIST_SQ = 0.09;
    static final float DEFAULT_REVERSAL_CAP_DEG = 12.0f;
    private static final float SPRINT_MAX_YAW_ERROR_DEG = 55.0f;
    private static final double SPRINT_BRAKE_FINAL_DIST = 1.35;

    private LocomotionMath() {
    }

    static float wrapDegrees(float value) {
        float f = value % 360.0f;
        if (f >= 180.0f) {
            f -= 360.0f;
        }
        if (f < -180.0f) {
            f += 360.0f;
        }
        return f;
    }

    static float computeTargetYaw(double dx, double dz) {
        if (dx * dx + dz * dz < 1.0e-8) {
            return 0.0f;
        }
        return wrapDegrees((float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0));
    }

    static float stepYaw(float currentYaw, float targetYaw, float maxStepDeg) {
        float cur = wrapDegrees(currentYaw);
        float tgt = wrapDegrees(targetYaw);
        if (maxStepDeg <= 0.0f) {
            return tgt;
        }
        float delta = wrapDegrees(tgt - cur);
        float clampedDelta = Math.max(-maxStepDeg, Math.min(maxStepDeg, delta));
        return wrapDegrees(cur + clampedDelta);
    }

    /**
     * Rate-limited steering yaw with a horizontal arrival deadzone and reversal
     * oscillation damping, eliminating left-right head twitching near chests/corners.
     */
    static float computeSteeringYaw(float currentYaw, double dx, double dz,
                                    float prevYawStep, float maxStepDeg, float reversalCapDeg) {
        float cur = wrapDegrees(currentYaw);
        if (dx * dx + dz * dz < MIN_YAW_UPDATE_DIST_SQ) {
            return cur;
        }
        float targetYaw = computeTargetYaw(dx, dz);
        float delta = wrapDegrees(targetYaw - cur);
        float limit = maxStepDeg > 0.0f ? maxStepDeg : 360.0f;
        boolean reversing = prevYawStep != 0.0f
                && Math.signum(delta) != Math.signum(prevYawStep)
                && Math.abs(prevYawStep) >= 10.0f
                && Math.abs(delta) >= reversalCapDeg;
        if (reversing) {
            limit = Math.min(limit, reversalCapDeg);
        } else if (Math.abs(delta) > 85.0f) {
            return targetYaw;
        }
        float clampedDelta = Math.max(-limit, Math.min(limit, delta));
        return wrapDegrees(cur + clampedDelta);
    }

    /**
     * Single-tick edge-triggered jump invariant: never emit true on consecutive ticks,
     * and never emit while airborne, so LivingEntity.noJumpDelay clears to 0 immediately.
     */
    static boolean shouldEmitJumpPulse(boolean onGround,
                                         boolean jumpedLastTick,
                                         boolean stepTrigger,
                                         boolean headroomClear) {
        return onGround && !jumpedLastTick && stepTrigger && headroomClear;
    }

    static boolean shouldMaintainSprint(boolean allowSprint,
                                          int foodLevel,
                                          boolean sneaking,
                                          boolean usingItem,
                                          boolean blind,
                                          float yawErrorDeg,
                                          double distToFinal,
                                          boolean specialistAhead) {
        if (!allowSprint || sneaking || usingItem || blind || foodLevel <= 6) {
            return false;
        }
        if (Math.abs(yawErrorDeg) > SPRINT_MAX_YAW_ERROR_DEG) {
            return false;
        }
        if (distToFinal <= SPRINT_BRAKE_FINAL_DIST || specialistAhead) {
            return false;
        }
        return true;
    }

    static double distanceToStepEdge(double playerX, double playerZ,
                                       int srcX, int srcZ, int destX, int destZ) {
        double vx = destX - srcX;
        double vz = destZ - srcZ;
        double len = Math.hypot(vx, vz);
        if (len < 1.0e-6) {
            return 0.0;
        }
        double ux = vx / len;
        double uz = vz / len;
        double proj = (playerX - (srcX + 0.5)) * ux + (playerZ - (srcZ + 0.5)) * uz;
        return 0.5 * len - proj;
    }

    static boolean hasPassedWaypoint(double px, double pz,
                                     int srcBlockX, int srcBlockZ,
                                     int destBlockX, int destBlockZ) {
        double destX = destBlockX + 0.5;
        double destZ = destBlockZ + 0.5;
        double ddx = destX - px;
        double ddz = destZ - pz;
        if (ddx * ddx + ddz * ddz <= ADVANCE_DIST_MAX * ADVANCE_DIST_MAX) {
            return true;
        }
        double srcX = srcBlockX + 0.5;
        double srcZ = srcBlockZ + 0.5;
        double segX = destX - srcX;
        double segZ = destZ - srcZ;
        double segLenSq = segX * segX + segZ * segZ;
        if (segLenSq < 1.0e-4) {
            return true;
        }
        double t = ((px - srcX) * segX + (pz - srcZ) * segZ) / segLenSq;
        if (t < ADVANCE_PASS_T) {
            return false;
        }
        double perpX = px - (srcX + t * segX);
        double perpZ = pz - (srcZ + t * segZ);
        return perpX * perpX + perpZ * perpZ <= ADVANCE_PERP_MAX * ADVANCE_PERP_MAX;
    }

    /** Computes Minecraft pitch angle (-90 up to +90 down) toward a 3D swimming delta. */
    static float computeSwimPitch(double dx, double dy, double dz, float minPitchDeg, float maxPitchDeg) {
        double horiz = Math.hypot(dx, dz);
        float raw = (float) -Math.toDegrees(Math.atan2(dy, Math.max(1.0e-4, horiz)));
        return Math.max(minPitchDeg, Math.min(maxPitchDeg, raw));
    }

    /** 3D waypoint check for swimming where the body moves freely through water columns. */
    static boolean hasPassedWaypoint3D(double px, double py, double pz,
                                       int destBlockX, int destBlockY, int destBlockZ) {
        double dx = (destBlockX + 0.5) - px;
        double dz = (destBlockZ + 0.5) - pz;
        return dx * dx + dz * dz <= 0.65 * 0.65 && Math.abs(py - destBlockY) <= 0.75;
    }

    /** Sprint-swimming rule: engages Pose.SWIMMING when submerged and cruising/diving, but yields on shore exits. */
    static boolean shouldSprintSwim(boolean allowSprint,
                                    int foodLevel,
                                    boolean usingItem,
                                    boolean blind,
                                    boolean underwater,
                                    boolean exitingToShore,
                                    boolean straightVertical,
                                    float yawErrorDeg) {
        if (!allowSprint || foodLevel <= 6 || usingItem || blind || !underwater || exitingToShore || straightVertical) {
            return false;
        }
        return Math.abs(yawErrorDeg) <= 65.0f;
    }
}
