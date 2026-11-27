package io.github.amcp.snapshot;

import java.util.UUID;

/** An item entity visible to the bot. */
public record Drop(String item, int count, double distance, String bearing, UUID id) {
    public Drop {
        if (item == null) item = "";
        if (bearing == null) bearing = "";
    }
}
