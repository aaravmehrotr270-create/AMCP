package io.github.amcp.net;

import net.minecraft.server.level.ServerPlayer;

/**
 * Server-side sink for tier 1 frames. The network package only moves packets;
 * the runtime installs this and routes each frame to the named character, so
 * net never depends on the vision package (keeps the slice graph acyclic).
 */
@FunctionalInterface
public interface VisionFrameSink {
    void accept(ServerPlayer from, VisionFramePayload frame);
}
