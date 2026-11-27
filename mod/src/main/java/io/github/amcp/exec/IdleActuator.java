package io.github.amcp.exec;

import io.github.amcp.CharacterContext;
import io.github.amcp.Intent;
import io.github.amcp.IntentResult;

/**
 * Kind.IDLE: gestures and habits are driven by Embodiment, which is subordinate
 * to every real intent. This actuator exists so the priority ladder is complete;
 * it owns nothing and finishes immediately.
 */
public final class IdleActuator implements Actuator {
    private final CharacterContext owner;

    public IdleActuator(CharacterContext owner) {
        this.owner = owner;
    }

    @Override
    public Intent.Kind kind() {
        return Intent.Kind.IDLE;
    }

    @Override
    public void start(Intent intent) {
    }

    @Override
    public Status tick() {
        return Status.FINISHED;
    }

    @Override
    public void stop(String reason) {
    }

    @Override
    public IntentResult evaluate(Intent intent) {
        return IntentResult.succeeded(intent, "idle");
    }
}
