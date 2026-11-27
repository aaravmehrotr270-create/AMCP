package io.github.amcp.snapshot;

import java.util.UUID;

/** A hostile entity visible to the bot. */
public record Threat(
        String type,
        UUID id,
        double distance,
        String bearing,
        boolean targetingBot,
        float health,
        boolean lineOfSight
) {
    public Threat {
        if (type == null) type = "";
        if (bearing == null) bearing = "";
    }
}
