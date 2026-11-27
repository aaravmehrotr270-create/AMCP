package io.github.amcp.snapshot;

/** Pathing/engine facts exposed to the mind. */
public record EngineState(String process, String goal, int stuckTicks, String reflex, boolean inventoryPresent) {
}
