package io.github.amcp.snapshot;

/** Typed journal event kinds (vx1 §7.3). One kind, one debounce window, one salience. */
public enum EventKind {
    DAMAGED,
    HOSTILE_APPROACHING,
    HOSTILE_LOST,
    ITEM_DROPPED_NEARBY,
    PICKED_UP,
    HOST_SPOKE,
    HOST_NEAR,
    HOST_FAR,
    HOST_CHAT,
    SAFETY_STATE_CHANGED,
    PATH_STUCK,
    INTENT_STARTED,
    INTENT_FINISHED,
    BUILD_STAGE,
    BUILD_RESULT,
    DIED,
    RESPAWNED,
    MIND_ERROR,
    TIME_OF_DAY,
    WEATHER,
    VISION_CAPTURED,
    VISION_FAILED,
    PROMISE_DUE,
    MEMORY_MISMATCH,
    PLAN_RESUMABLE
}
