package io.github.amcp.snapshot;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;

import java.util.List;

/** One reader for "what do I carry" (§11.2); the snapshot and the tool share it. */
public final class InventoryReport {
    private InventoryReport() {
    }

    /** Up to {@code limit} stacks by total count, "id:count", highest first. */
    public static List<String> summary(ServerPlayer player, int limit) {
        if (player == null) return List.of();
        var counts = new java.util.HashMap<String, Integer>();
        var inventory = player.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            var stack = inventory.getItem(i);
            if (stack.isEmpty()) continue;
            String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
            counts.merge(id, stack.getCount(), Integer::sum);
        }
        return counts.entrySet().stream()
                .sorted((a, b) -> Integer.compare(b.getValue(), a.getValue()))
                .limit(Math.max(1, limit))
                .map(entry -> entry.getKey() + ":" + entry.getValue())
                .toList();
    }

    /** Exact count across the whole inventory; the real stacks, never a counter. */
    public static int count(ServerPlayer player, Item item) {
        if (player == null || item == null) return 0;
        int count = 0;
        var inventory = player.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            var stack = inventory.getItem(i);
            if (!stack.isEmpty() && stack.is(item)) count += stack.getCount();
        }
        return count;
    }
}
