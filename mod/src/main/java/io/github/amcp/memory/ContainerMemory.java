package io.github.amcp.memory;

import java.util.Map;

public record ContainerMemory(String dimension, int x, int y, int z,
                              Map<String, Integer> contents, long lastVerified) {
    public ContainerMemory {
        contents = contents == null ? Map.of() : Map.copyOf(contents);
    }
}
