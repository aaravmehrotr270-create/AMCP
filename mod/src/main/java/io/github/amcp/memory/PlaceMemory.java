package io.github.amcp.memory;

public record PlaceMemory(String name, String dimension, int x, int y, int z,
                          String kind, long lastSeen) {
}
