package io.github.amcp;

import java.util.UUID;

public record IntentResult(UUID intentId, Status status, String reason,
                           int have, int wanted, String evidence) {
    public enum Status { ACCEPTED, SUCCEEDED, PARTIAL, FAILED, PREEMPTED, UNKNOWN }

    /** The arbiter took ownership. This is not a completion result. */
    public static IntentResult accepted(Intent intent) {
        return new IntentResult(intent.id(), Status.ACCEPTED, "ACCEPTED", 0, 0, "");
    }

    public static IntentResult succeeded(Intent intent, String evidence) {
        return new IntentResult(intent.id(), Status.SUCCEEDED, "", 0, 0, evidence);
    }

    public static IntentResult partial(Intent intent, int have, int wanted, String reason) {
        return new IntentResult(intent.id(), Status.PARTIAL, reason, have, wanted, "inventory");
    }

    public static IntentResult failed(Intent intent, String reason) {
        return new IntentResult(intent.id(), Status.FAILED, reason, 0, 0, "");
    }

    public static IntentResult preempted(Intent intent, UUID by) {
        return new IntentResult(intent.id(), Status.PREEMPTED, "by=" + by, 0, 0, "");
    }

    /** Preemption result preserving {@code by=} UUID reason while attaching preempting kind/source evidence. */
    public static IntentResult preempted(Intent intent, Intent byIntent) {
        if (byIntent == null) return preempted(intent, (UUID) null);
        return new IntentResult(intent.id(), Status.PREEMPTED,
                "by=" + byIntent.id(), 0, 0, byIntent.kind() + ":" + byIntent.source());
    }

    public static IntentResult unknown(Intent intent, String reason) {
        return new IntentResult(intent.id(), Status.UNKNOWN, reason, 0, 0, "");
    }

    public boolean isAccepted() {
        return status == Status.ACCEPTED;
    }

    public String summary() {
        return switch (status) {
            case ACCEPTED -> "ACCEPTED";
            case SUCCEEDED -> "SUCCEEDED" + (evidence.isBlank() ? "" : " (" + evidence + ")");
            case PARTIAL -> "PARTIAL (have=" + have + ", wanted=" + wanted + ", reason=" + reason + ")";
            case FAILED -> "FAILED (" + reason + ")";
            case PREEMPTED -> "PREEMPTED (" + reason + (evidence.isBlank() ? "" : ", " + evidence) + ")";
            case UNKNOWN -> "UNKNOWN (" + reason + ")";
        };
    }
}
