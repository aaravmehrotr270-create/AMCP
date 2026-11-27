package io.github.amcp;

import io.github.amcp.exec.Actuator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.EnumMap;
import java.util.Map;
import java.util.UUID;

/**
 * The only owner switch for movement, pathing and the action pack. Actuators are
 * reachable only through here (vx1 §6): a feature that wants the body submits an
 * Intent, and the lucky actuator is started by this class.
 */
public final class IntentArbiter {
    private static final Logger LOG = LoggerFactory.getLogger("AMCP");

    /** Lifecycle hook notified whenever an active intent finishes, is canceled, or is preempted. */
    public interface Listener {
        void onIntentFinished(Intent intent, IntentResult result, Intent preemptedBy);
    }

    private final Deque<IntentResult> history = new ArrayDeque<>();
    private final Map<Intent.Kind, Actuator> actuators = new EnumMap<>(Intent.Kind.class);
    private final PerceptionEvents perception;
    private Intent active;
    private IntentResult lastResult;
    private Listener listener;

    public IntentArbiter() {
        this(null);
    }

    public IntentArbiter(PerceptionEvents perception) {
        this.perception = perception;
    }

    public synchronized void setListener(Listener listener) {
        this.listener = listener;
    }

    private void emit(io.github.amcp.snapshot.EventKind kind, String detail,
                      Map<String, Object> data) {
        if (perception != null) perception.event(kind, detail, data);
    }

    /** Actuators are wired once per character before any intent is submitted. */
    public synchronized void register(Actuator actuator) {
        if (actuator != null) actuators.put(actuator.kind(), actuator);
    }

    public synchronized Intent active() {
        return active;
    }

    public synchronized IntentResult lastResult() {
        return lastResult;
    }

    /** Returns the active non-ambient work intent, or null when idle / only in ambient motion. */
    public synchronized Intent activeWork() {
        return active != null && !active.isAmbient() ? active : null;
    }

    /** True when a non-ambient intent currently owns the body. */
    public synchronized boolean hasActiveWork() {
        return activeWork() != null;
    }

    /** Equal priority replaces, except non-ambient sticky work kinds (§6.4). */
    private static boolean sticky(Intent intent) {
        if (intent == null || intent.isAmbient()) return false;
        return intent.kind() == Intent.Kind.BUILD || intent.kind() == Intent.Kind.MOVE
                || intent.kind() == Intent.Kind.MINE || intent.kind() == Intent.Kind.CRAFT
                || intent.kind() == Intent.Kind.INTERACT;
    }

    public synchronized boolean canSubmit(Intent next) {
        if (active == null) return true;
        if (active.isAmbient() && !next.isAmbient()) return true;
        if (isMindSubmission(next) && isSupersedableByMind(active)) return true;
        if (next.priority() != active.priority()) return next.priority() > active.priority();
        return !sticky(active);
    }

    private static boolean isMindSubmission(Intent intent) {
        return intent != null && !intent.isAmbient() && intent.source().startsWith("mind.");
    }

    private static boolean isSupersedableByMind(Intent active) {
        return active.isAmbient()
                || "java.drops".equals(active.source())
                || active.kind() == Intent.Kind.MOVE
                || active.kind() == Intent.Kind.LOOK
                || "mind.drop".equals(active.source());
    }

    /**
     * Submit an intent. A losing submit is answered immediately with
     * FAILED(LOWER_PRIORITY active=...), never queued (§6.2).
     */
    public synchronized IntentResult submit(Intent next, PuppetDriver driver) {
        if (!canSubmit(next)) {
            IntentResult rejected = new IntentResult(next.id(), IntentResult.Status.FAILED,
                    "LOWER_PRIORITY active=" + active.kind(), 0, 0, "");
            remember(rejected);
            LOG.info("[AMCP] intent rejected: {} priority={} active={} priority={}",
                    next.kind(), next.priority(), active.kind(), active.priority());
            return rejected;
        }
        Actuator winner = actuators.get(next.kind());
        if (winner == null) {
            IntentResult rejected = IntentResult.failed(next, "NOT_READY");
            remember(rejected);
            LOG.warn("[AMCP] no actuator for kind={}; intent rejected", next.kind());
            return rejected;
        }
        if (active != null) {
            Intent old = active;
            Actuator losing = actuators.get(old.kind());
            if (losing != null) losing.stop("preempted by " + next.kind() + ":" + shortId(next.id()));
            stopDriver(driver);
            finish(IntentResult.preempted(old, next), old, next);
        }
        stopDriver(driver);
        active = next;
        emit(io.github.amcp.snapshot.EventKind.INTENT_STARTED,
                "INTENT_STARTED id=" + next.id() + " kind=" + next.kind(),
                Map.of("id", next.id().toString(), "kind", next.kind().name(),
                        "source", next.source(), "priority", next.priority()));
        LOG.info("[AMCP] intent started id={} kind={} source={} postcondition={}",
                shortId(next.id()), next.kind(), next.source(), next.postcondition());
        winner.start(next);
        return IntentResult.accepted(next);
    }

    /** Server-thread tick: one owner, one deadline, one evaluation (§6.5). */
    public synchronized void tick(long now, PuppetDriver driver) {
        Intent current = active;
        if (current == null) return;
        Actuator actuator = actuators.get(current.kind());
        if (actuator == null) {
            finish(IntentResult.failed(current, "NOT_READY"), current, null);
            stopDriver(driver);
            return;
        }
        if (current.deadlineTicks() != Long.MAX_VALUE && now > current.deadlineTicks()) {
            actuator.stop("deadline");
            finish(IntentResult.unknown(current, "deadline (" + current.kind() + ":" + current.source() + ")"),
                    current, null);
            stopDriver(driver);
            return;
        }
        Actuator.Status status = actuator.tick();
        if (status == Actuator.Status.FINISHED && active == current) {
            IntentResult result = actuator.evaluate(current);
            finish(result, current, null);
            stopDriver(driver);
        }
    }

    public synchronized boolean cancel(UUID by, PuppetDriver driver, String reason) {
        Intent old = active;
        if (old == null) {
            stopDriver(driver);
            return false;
        }
        Actuator actuator = actuators.get(old.kind());
        if (actuator != null) actuator.stop("cancel:" + reason);
        stopDriver(driver);
        finish(new IntentResult(old.id(), IntentResult.Status.PREEMPTED,
                "by=" + by + ":" + reason, 0, 0, ""), old, null);
        return true;
    }

    private static void stopDriver(PuppetDriver driver) {
        if (driver != null) driver.hardStop();
    }

    /** Cancel the current intent only if it is subordinate/ambient motion. */
    public synchronized boolean cancelAmbient(PuppetDriver driver, String reason) {
        Intent old = active;
        if (old == null || !old.isAmbient()) return false;
        return cancel(old.id(), driver, reason);
    }

    public synchronized boolean isActive(java.util.UUID id) {
        return active != null && active.id().equals(id);
    }

    public synchronized void reset() {
        active = null;
        lastResult = null;
        history.clear();
    }

    private void finish(IntentResult result, Intent old, Intent preemptedBy) {
        lastResult = result;
        remember(result);
        active = null;
        if (old != null) {
            emit(io.github.amcp.snapshot.EventKind.INTENT_FINISHED,
                    "INTENT_FINISHED id=" + old.id() + " kind=" + old.kind()
                            + " source=" + old.source() + " result=" + result.summary(),
                    Map.of("id", old.id().toString(),
                            "kind", old.kind().name(),
                            "source", old.source(),
                            "status", result.status().name(),
                            "reason", result.reason()));
            LOG.info("[AMCP] intent finished id={} result={}", shortId(old.id()), result.summary());
        }
        // Mind tools block on this monitor until their intent has a typed result.
        notifyAll();
        Listener l = listener;
        if (l != null && old != null) {
            l.onIntentFinished(old, result, preemptedBy);
        }
    }

    private void remember(IntentResult result) {
        history.addLast(result);
        while (history.size() > 32) history.removeFirst();
    }

    /** Result for one specific intent, even if a later intent already finished. */
    public synchronized IntentResult resultOf(UUID id) {
        if (id == null) return null;
        if (lastResult != null && id.equals(lastResult.intentId())) return lastResult;
        for (IntentResult result : history) {
            if (id.equals(result.intentId())) return result;
        }
        return null;
    }

    public synchronized String status() {
        if (active == null) return "intent=none last=" + (lastResult == null ? "none" : lastResult.summary());
        return "intent=" + active.kind() + " id=" + shortId(active.id())
                + " priority=" + active.priority() + " source=" + active.source();
    }

    private static String shortId(UUID id) {
        return id.toString().substring(0, 8);
    }
}
