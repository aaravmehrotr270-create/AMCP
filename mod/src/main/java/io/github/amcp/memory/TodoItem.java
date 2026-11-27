package io.github.amcp.memory;

/**
 * One item in a character's hidden AI-only todo board (never broadcast to player chat).
 */
public record TodoItem(
        String id,
        int seq,
        String title,
        String status,
        int priority,
        String detail,
        String parentId,
        long createdAt,
        long updatedAt
) {
    public static final String PENDING = "PENDING";
    public static final String IN_PROGRESS = "IN_PROGRESS";
    public static final String COMPLETED = "COMPLETED";
    public static final String BLOCKED = "BLOCKED";
    public static final String CANCELLED = "CANCELLED";

    public static String normalizeStatus(String raw) {
        if (raw == null || raw.isBlank()) return PENDING;
        String upper = raw.strip().toUpperCase(java.util.Locale.ROOT)
                .replace('-', '_').replace(' ', '_');
        return switch (upper) {
            case IN_PROGRESS, "DOING", "ACTIVE", "RUNNING" -> IN_PROGRESS;
            case COMPLETED, "DONE", "FINISHED" -> COMPLETED;
            case BLOCKED, "WAITING", "STUCK" -> BLOCKED;
            case CANCELLED, "CANCELED", "SKIPPED" -> CANCELLED;
            default -> PENDING;
        };
    }
}
