package io.github.amcp.snapshot;

import net.minecraft.world.phys.Vec3;

import java.util.List;

/** The bot's own state. Positions use a value type allowed by the mind rule. */
public record SelfState(
        Vec3 pos,
        String dimension,
        float health,
        int food,
        float saturation,
        int armor,
        String armorSummary,
        String heldItem,
        String offhandItem,
        List<String> effects,
        List<String> inventorySummary,
        String gameMode,
        IntentState intent
) {
    public SelfState(
            Vec3 pos,
            String dimension,
            float health,
            int food,
            float saturation,
            int armor,
            String heldItem,
            String offhandItem,
            List<String> effects,
            List<String> inventorySummary,
            String gameMode,
            IntentState intent
    ) {
        this(pos, dimension, health, food, saturation, armor, "",
                heldItem, offhandItem, effects, inventorySummary, gameMode, intent);
    }

    public SelfState {
        if (dimension == null) dimension = "";
        if (armorSummary == null) armorSummary = "";
        if (heldItem == null) heldItem = "";
        if (offhandItem == null) offhandItem = "";
        if (gameMode == null) gameMode = "";
        effects = effects == null ? List.of() : List.copyOf(effects);
        inventorySummary = inventorySummary == null ? List.of() : List.copyOf(inventorySummary);
    }
}
