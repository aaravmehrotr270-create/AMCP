package io.github.amcp;

import net.minecraft.core.BlockPos;

/** Typed retreat outcome; RUNNING is internal while the path is in flight. */
public record RetreatResult(Status status, BlockPos target, String reason) {
    public enum Status { RUNNING, ARRIVED, PATH_FAILED, STUCK }

    public static RetreatResult running(BlockPos target) {
        return new RetreatResult(Status.RUNNING, target, "");
    }

    public static RetreatResult arrived(BlockPos target) {
        return new RetreatResult(Status.ARRIVED, target, "");
    }

    public static RetreatResult failed(BlockPos target, String reason) {
        return new RetreatResult(Status.PATH_FAILED, target, reason);
    }

    public static RetreatResult stuck(BlockPos target, String reason) {
        return new RetreatResult(Status.STUCK, target, reason);
    }

    public boolean terminal() {
        return status != Status.RUNNING;
    }
}
