package io.github.amcp.exec;

import io.github.amcp.CharacterContext;
import io.github.amcp.Intent;
import io.github.amcp.IntentResult;
import io.github.amcp.SafetyGovernor;
import net.minecraft.server.level.ServerPlayer;

/**
 * Kind.SAFETY: the governor's Java reflex layer owns the body (retreat planner,
 * engine reflex chains, fall rescue). This actuator reports that ownership as an
 * intent; it never re-implements the governor.
 */
public final class SafetyActuator implements Actuator {
    private final CharacterContext owner;
    private Intent current;

    public SafetyActuator(CharacterContext owner) {
        this.owner = owner;
    }

    @Override
    public Intent.Kind kind() {
        return Intent.Kind.SAFETY;
    }

    @Override
    public void start(Intent intent) {
        current = intent;
    }

    @Override
    public Status tick() {
        Intent intent = current;
        if (intent != null && "FALL".equals(intent.args().get("reason"))) {
            ServerPlayer body = owner.body();
            boolean stillFallingOrRecovering = body != null
                    && (!body.onGround() || owner.safety().isFallRescueActive());
            return stillFallingOrRecovering ? Status.RUNNING : Status.FINISHED;
        }
        return owner.safety().state() == SafetyGovernor.State.DANGER
                ? Status.RUNNING : Status.FINISHED;
    }

    @Override
    public void stop(String reason) {
        current = null;
    }

    @Override
    public IntentResult evaluate(Intent intent) {
        if (!"FALL".equals(intent.args().get("reason"))) {
            return IntentResult.succeeded(intent,
                    "safety=" + owner.safety().state().name());
        }
        ServerPlayer body = owner.body();
        boolean landed = body == null || body.onGround();
        return landed
                ? IntentResult.succeeded(intent, "landed")
                : IntentResult.failed(intent, "UNREACHABLE");
    }
}
