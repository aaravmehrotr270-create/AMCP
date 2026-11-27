package io.github.amcp.build;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;

/**
 * §11.10: a player does not build at night without light. One torch beside the
 * site, placed through the real placement path; it never touches the schematic's
 * bill and never uses setBlock.
 */
public final class SiteLighting {
    private SiteLighting() {
    }

    /** Returns the torch position placed for this build, or null. */
    public static BlockPos ensure(ServerPlayer bot, BuildPlan plan) {
        if (bot == null || plan == null || plan.schematic() == null || plan.origin() == null) {
            return null;
        }
        ServerLevel level = (ServerLevel) bot.level();
        long dayTime = level.getDayTime() % 24_000L;
        if (dayTime < 13_000L || dayTime > 23_000L) return null;
        if (schematicHasLight(plan)) return null;
        if (bot.getInventory().countItem(Items.TORCH) <= 0) return null;

        BlockPos origin = new BlockPos(plan.origin().getX(), plan.origin().getY(),
                plan.origin().getZ());
        for (int dx = -2; dx <= 1; dx++) {
            for (int dz = -2; dz <= 1; dz++) {
                BlockPos column = origin.offset(dx, 0, dz);
                for (int dy = 2; dy >= -3; dy--) {
                    BlockPos ground = column.offset(0, dy, 0);
                    BlockPos above = ground.above();
                    if (!level.getBlockState(ground).isSolid()) continue;
                    if (!level.getBlockState(above).canBeReplaced()) continue;
                    if (level.getBlockState(above).is(Blocks.TORCH)) return above;
                    if (ScaffoldPlanner.placeBlockReal(bot, above, Items.TORCH)) {
                        io.github.amcp.AMCP.LOG.info(
                                "[AMCP] site torch placed at {} for plan {} (night={})",
                                above, plan.schematicId(), dayTime);
                        return above;
                    }
                    return null;
                }
            }
        }
        return null;
    }

    private static boolean schematicHasLight(BuildPlan plan) {
        for (int y = 0; y < plan.schematic().heightY(); y++) {
            for (int z = 0; z < plan.schematic().lengthZ(); z++) {
                for (int x = 0; x < plan.schematic().widthX(); x++) {
                    var state = plan.schematic().getDirect(x, y, z);
                    if (state != null && BuildVerifier.isLight(state)) return true;
                }
            }
        }
        return false;
    }
}
