package io.github.amcp.snapshot;

import java.util.UUID;

/** The active intent as seen by the mind. */
public record IntentState(UUID id, String kind, long elapsedTicks) {
}
