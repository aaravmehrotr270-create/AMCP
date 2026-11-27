package io.github.amcp.exec;

import io.github.amcp.Intent;
import io.github.amcp.IntentResult;

/**
 * The only code allowed to move the body (vx1 §6.1). One actuator per intent
 * kind; the arbiter is the only thing that may call these methods.
 */
public interface Actuator {
    enum Status { RUNNING, FINISHED }

    Intent.Kind kind();

    /** The arbiter has granted the body. Runs on the server thread. */
    void start(Intent intent);

    Status tick();

    /** Preemption or cancel; must leave the body safe and must not throw. */
    void stop(String reason);

    /** World predicate; the only definition of success. */
    IntentResult evaluate(Intent intent);
}
