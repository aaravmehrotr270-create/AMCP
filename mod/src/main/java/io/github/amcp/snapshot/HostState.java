package io.github.amcp.snapshot;

import net.minecraft.world.phys.Vec3;

/**
 * The host player as a person, not a position (vx1 §11.1). Fields ride the
 * existing sampler; lookingAtMe is one aim-cone check plus a line-of-sight clip.
 */
public record HostState(
        String name,
        Vec3 pos,
        double distance,
        String bearing,
        String motion,
        float health,
        String crosshairBlock,
        String heldItem,
        boolean crouching,
        boolean eating,
        boolean blocking,
        boolean swinging,
        boolean lookingAtMe,
        int nearbyTicks,
        String recentBlockAction
) {
    public HostState {
        if (name == null) name = "";
        if (bearing == null) bearing = "";
        if (motion == null) motion = "";
        if (crosshairBlock == null) crosshairBlock = "";
        if (heldItem == null) heldItem = "";
        if (recentBlockAction == null) recentBlockAction = "";
    }

    /** One short clause for the mind's prompt; empty activity is "idle". */
    public String activity() {
        StringBuilder out = new StringBuilder();
        if (eating) out.append("吃东西");
        if (blocking) out.append(out.isEmpty() ? "" : "/").append("举盾");
        if (swinging) out.append(out.isEmpty() ? "" : "/").append("挥动");
        if (crouching) out.append(out.isEmpty() ? "" : "/").append("蹲着");
        return out.isEmpty() ? "站着手空" : out.toString();
    }
}
