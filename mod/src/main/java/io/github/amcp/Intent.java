package io.github.amcp;

import java.util.Map;
import java.util.UUID;

/** One request that may own the bot body; exactly one intent kind maps to one actuator. */
public record Intent(
        UUID id,
        Kind kind,
        String source,
        int priority,
        Map<String, Object> args,
        String postcondition,
        long deadlineTicks
) {
    /** Compatibility constructor for existing call sites: no deadline. */
    public Intent(UUID id, Kind kind, String source, int priority,
                  Map<String, Object> args, String postcondition) {
        this(id, kind, source, priority, args, postcondition, Long.MAX_VALUE);
    }

    /** One kind per actuator (vx1 §6.1). LOOK is reserved for the vision phase. */
    public enum Kind {
        SAFETY,
        BUILD,
        CRAFT,
        MINE,
        MOVE,
        INTERACT,
        LOOK,
        IDLE,
        TALK
    }

    public Intent {
        if (id == null) id = UUID.randomUUID();
        if (kind == null) kind = Kind.IDLE;
        if (source == null || source.isBlank()) source = "unknown";
        if (args == null) args = Map.of();
        if (postcondition == null) postcondition = "none";
    }

    public static Intent safety(String reason) {
        return new Intent(UUID.randomUUID(), Kind.SAFETY, "java.safety", 100,
                Map.of("reason", reason), "hazard gone", Long.MAX_VALUE);
    }

    /** A player-facing command; priority comes from the caller's ladder (§6.2). */
    public static Intent command(Kind kind, String source, int priority,
                                 Map<String, Object> args, String postcondition,
                                 long deadlineTicks) {
        return new Intent(UUID.randomUUID(), kind, source, priority, args, postcondition, deadlineTicks);
    }

    /** Work the mind starts on its own (BUILD, MINE, pickup). */
    public static Intent autonomous(Kind kind, String source,
                                   Map<String, Object> args, String postcondition,
                                   long deadlineTicks) {
        return new Intent(UUID.randomUUID(), kind, source, 40, args, postcondition, deadlineTicks);
    }

    /** True for subordinate ambient/idle motions that must never block or outrank real tasks. */
    public boolean isAmbient() {
        return kind == Kind.IDLE || "java.embodiment".equals(source);
    }

    /** Default tick budget per kind (§6.5); SAFETY ends when the hazard does. */
    public static long deadlineFor(Kind kind, long now) {
        return switch (kind) {
            case SAFETY, TALK -> Long.MAX_VALUE;
            case MOVE -> now + 20 * 130;
            case MINE -> now + 20 * 120;
            case BUILD -> now + 20 * 600;
            case CRAFT -> now + 20 * 600;
            case INTERACT -> now + 20 * 60;
            case LOOK -> now + 20 * 10;
            case IDLE -> now + 20 * 10;
        };
    }
}
