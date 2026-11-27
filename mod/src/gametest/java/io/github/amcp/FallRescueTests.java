package io.github.amcp;

import dev.anvilcraft.rg.sd.entity.FakePlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * High-fall self-rescue (2026-11-11 requirement 4).
 *
 * A dangerous fall is a SAFETY reflex: SafetyGovernor enables the PlayerEngine
 * task runner and takes arbiter ownership, then MLGBucketTask places the best
 * clutch item the body really carries (water bucket > slime block > hay >
 * cobweb), and the chain recovers what it placed. These tests assert world
 * facts: the body keeps its health and the placed item comes back to inventory.
 */
@GameTestHolder(AMCP.MODID)
@PrefixGameTestTemplate(false)
public final class FallRescueTests {

    /** A wide floor so the body cannot drift off the small platform while bouncing. */
    private static void buildFloor(GameTestHelper helper, int relativeY) {
        buildFloor(helper, relativeY, Blocks.STONE.defaultBlockState());
    }

    private static void buildFloor(GameTestHelper helper, int relativeY, BlockState state) {
        ServerLevel level = helper.getLevel();
        for (int x = -4; x <= 9; x++) {
            for (int z = -4; z <= 9; z++) {
                level.setBlockAndUpdate(helper.absolutePos(new BlockPos(x, relativeY, z)), state);
            }
        }
    }

    /** Clears GameTest's encasing BARRIER ceiling/walls above the drop zone. */
    private static void clearDropAirColumn(GameTestHelper helper, int minRelY, int maxRelY) {
        ServerLevel level = helper.getLevel();
        for (int x = -4; x <= 9; x++) {
            for (int z = -4; z <= 9; z++) {
                for (int y = minRelY; y <= maxRelY; y++) {
                    BlockPos pos = helper.absolutePos(new BlockPos(x, y, z));
                    if (!level.getBlockState(pos).isAir()) {
                        level.setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
                    }
                }
            }
        }
    }

    @GameTest(template = "platform", timeoutTicks = 400, batch = "amcp_fall_water")
    public static void waterBucketRescuesHighFallAndIsRecovered(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        buildFloor(helper, 1);
        Vec3 start = helper.absoluteVec(new Vec3(2.5, 2.0, 2.5));
        Vec3 drop = start.add(0.0, 20.0, 0.0);
        BlockPos landing = new BlockPos((int) Math.floor(start.x),
                (int) Math.floor(start.y) - 1, (int) Math.floor(start.z));
        ServerPlayer[] bot = {null};
        boolean[] placedWater = {false};
        int[] peakFall = {0};
        helper.assertTrue(FakePlayer.createFake(level.getServer(), "AMCPFallWater", start, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    fake.setHealth(20.0f);
                    fake.getInventory().clearContent();
                    // Three buckets: placing one leaves two water buckets, which
                    // used to block the "no water bucket" pickup condition.
                    fake.getInventory().setItem(0, new ItemStack(Items.WATER_BUCKET, 3));
                    fake.getInventory().selected = 0;
                    AMCP.REGISTRY.bind(fake, ServerHooks.BOT_NAME, true);
                }), "fall-water body was not accepted");
        helper.runAfterDelay(2, () -> {
            helper.assertTrue(bot[0] != null, "fall-water body did not spawn");
            bot[0].teleportTo(drop.x, drop.y, drop.z);
            bot[0].setDeltaMovement(0.0, 0.0, 0.0);
            bot[0].resetFallDistance();
        });
        helper.onEachTick(() -> {
            if (bot[0] == null) return;
            peakFall[0] = Math.max(peakFall[0], (int) bot[0].fallDistance);
            // Placing the water turns the water bucket into an empty bucket.
            if (!placedWater[0] && countItem(bot[0], Items.BUCKET) >= 1) placedWater[0] = true;
            AMCP.REGISTRY.tickServer();
        });
        helper.succeedWhen(() -> {
            helper.assertTrue(bot[0] != null, "waiting for fall-water body");
            helper.assertTrue(peakFall[0] >= 10, "body never fell far enough: " + peakFall[0]);
            helper.assertTrue(placedWater[0], "water was never placed (no empty bucket observed)");
            helper.assertTrue(bot[0].isAlive(), "body died in the fall");
            helper.assertTrue(bot[0].getHealth() >= 18.0f,
                    "water rescue did not prevent fall damage: hp=" + bot[0].getHealth());
            helper.assertTrue(countItem(bot[0], Items.WATER_BUCKET) == 3,
                    "water bucket was not recovered (expected 3): "
                            + countItem(bot[0], Items.WATER_BUCKET));
            helper.assertTrue(!scanRegion(level, landing, 4, Blocks.WATER),
                    "placed water was not recovered from the world");
            AMCP.LOG.info("[AMCP] fall-water-check hp={} peakFall={} placed={} bucket={} pos={}",
                    bot[0].getHealth(), peakFall[0], placedWater[0],
                    countItem(bot[0], Items.WATER_BUCKET), bot[0].blockPosition());
            AMCP.REGISTRY.remove(bot[0].getUUID());
        });
    }

    @GameTest(template = "platform", timeoutTicks = 400, batch = "amcp_fall_slime")
    public static void slimeBlockRescuesHighFall(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        buildFloor(helper, 1);
        Vec3 start = helper.absoluteVec(new Vec3(2.5, 2.0, 2.5));
        Vec3 drop = start.add(0.0, 9.0, 0.0);
        ServerPlayer[] bot = {null};
        boolean[] placedSlime = {false};
        int[] peakFall = {0};
        helper.assertTrue(FakePlayer.createFake(level.getServer(), "AMCPFallSlime", start, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    fake.setHealth(20.0f);
                    fake.getInventory().clearContent();
                    // Exactly one block: the inventory count hitting zero proves
                    // the body really placed it (the cushion is left in place).
                    fake.getInventory().setItem(0, new ItemStack(Items.SLIME_BLOCK, 1));
                    fake.getInventory().selected = 0;
                    AMCP.REGISTRY.bind(fake, ServerHooks.BOT_NAME, true);
                }), "fall-slime body was not accepted");
        helper.runAfterDelay(2, () -> {
            helper.assertTrue(bot[0] != null, "fall-slime body did not spawn");
            bot[0].teleportTo(drop.x, drop.y, drop.z);
            bot[0].setDeltaMovement(0.0, 0.0, 0.0);
            bot[0].resetFallDistance();
        });
        helper.onEachTick(() -> {
            if (bot[0] == null) return;
            peakFall[0] = Math.max(peakFall[0], (int) bot[0].fallDistance);
            if (countItem(bot[0], Items.SLIME_BLOCK) == 0) placedSlime[0] = true;
            AMCP.REGISTRY.tickServer();
        });
        helper.succeedWhen(() -> {
            helper.assertTrue(bot[0] != null, "waiting for fall-slime body");
            helper.assertTrue(peakFall[0] >= 2, "body never fell far enough: " + peakFall[0]);
            helper.assertTrue(placedSlime[0], "slime block was never placed");
            helper.assertTrue(bot[0].isAlive(), "body died in the fall");
            helper.assertTrue(bot[0].getHealth() >= 12.0f,
                    "slime fallback let the body take heavy fall damage: hp=" + bot[0].getHealth());
            AMCP.LOG.info("[AMCP] fall-slime-check hp={} peakFall={} placed={} pos={}",
                    bot[0].getHealth(), peakFall[0], placedSlime[0], bot[0].blockPosition());
            AMCP.REGISTRY.remove(bot[0].getUUID());
        });
    }

    @GameTest(template = "platform", timeoutTicks = 400, batch = "amcp_fall_bottom_slab")
    public static void waterBucketRescuesHighFallOntoBottomSlabWithCrouchAndRecovery(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        buildFloor(helper, 1, Blocks.OAK_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM));
        clearDropAirColumn(helper, 2, 26);
        Vec3 start = helper.absoluteVec(new Vec3(2.5, 2.0, 2.5));
        Vec3 drop = start.add(0.0, 18.0, 0.0);
        BlockPos landing = new BlockPos((int) Math.floor(start.x),
                (int) Math.floor(start.y) - 1, (int) Math.floor(start.z));
        ServerPlayer[] bot = {null};
        boolean[] sawCrouchWhileFalling = {false};
        boolean[] placedWater = {false};
        int[] peakFall = {0};
        helper.assertTrue(FakePlayer.createFake(level.getServer(), "AMCPFallBottomSlab", start, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    fake.setHealth(20.0f);
                    fake.getInventory().clearContent();
                    fake.getInventory().setItem(0, new ItemStack(Items.WATER_BUCKET, 2));
                    fake.getInventory().selected = 0;
                    AMCP.REGISTRY.bind(fake, ServerHooks.BOT_NAME, true);
                }), "fall-bottom-slab body was not accepted");
        helper.runAfterDelay(2, () -> {
            helper.assertTrue(bot[0] != null, "fall-bottom-slab body did not spawn");
            bot[0].teleportTo(drop.x, drop.y, drop.z);
            bot[0].setDeltaMovement(0.0, 0.0, 0.0);
            bot[0].resetFallDistance();
        });
        helper.onEachTick(() -> {
            if (bot[0] == null) return;
            peakFall[0] = Math.max(peakFall[0], (int) bot[0].fallDistance);
            if (!bot[0].onGround() && bot[0].fallDistance > 3.0f && bot[0].isShiftKeyDown()) {
                sawCrouchWhileFalling[0] = true;
            }
            if (!placedWater[0] && countItem(bot[0], Items.BUCKET) >= 1) placedWater[0] = true;
            AMCP.REGISTRY.tickServer();
        });
        helper.succeedWhen(() -> {
            helper.assertTrue(bot[0] != null, "waiting for fall-bottom-slab body");
            helper.assertTrue(peakFall[0] >= 8, "body never fell far enough: " + peakFall[0]);
            helper.assertTrue(sawCrouchWhileFalling[0], "body must crouch while falling > 3 blocks");
            helper.assertTrue(placedWater[0], "water was never placed onto bottom slab");
            helper.assertTrue(bot[0].isAlive(), "body died in bottom-slab fall");
            helper.assertTrue(bot[0].getHealth() >= 18.0f,
                    "bottom-slab water rescue did not prevent fall damage: hp=" + bot[0].getHealth());
            helper.assertTrue(countItem(bot[0], Items.WATER_BUCKET) == 2,
                    "water bucket was not recovered from waterlogged slab: "
                            + countItem(bot[0], Items.WATER_BUCKET));
            helper.assertFalse(hasWaterOrWaterlogged(level, landing, 4),
                    "waterlogged slab or placed water was not recovered");
            helper.assertTrue(bot[0].getY() < start.y + 1.5,
                    "body landed above floor (possible barrier roof): y=" + bot[0].getY());
            helper.assertFalse(bot[0].isShiftKeyDown(), "body remained crouching after safe landing");
            AMCP.REGISTRY.remove(bot[0].getUUID());
        });
    }

    @GameTest(template = "platform", timeoutTicks = 400, batch = "amcp_fall_top_slab")
    public static void topSlabFallPrefersSlimeWithoutBounceDeathOrPlacesWaterSafely(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        buildFloor(helper, 1, Blocks.OAK_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.TOP));
        clearDropAirColumn(helper, 2, 26);
        Vec3 start = helper.absoluteVec(new Vec3(2.5, 2.0, 2.5));
        Vec3 drop = start.add(0.0, 14.0, 0.0);
        BlockPos landing = new BlockPos((int) Math.floor(start.x),
                (int) Math.floor(start.y) - 1, (int) Math.floor(start.z));
        ServerPlayer[] bot = {null};
        boolean[] sawCrouchHigh = {false};
        boolean[] placedSlime = {false};
        int[] peakFall = {0};
        helper.assertTrue(FakePlayer.createFake(level.getServer(), "AMCPFallTopSlab", start, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    fake.setHealth(20.0f);
                    fake.getInventory().clearContent();
                    fake.getInventory().setItem(0, new ItemStack(Items.WATER_BUCKET, 1));
                    fake.getInventory().setItem(1, new ItemStack(Items.SLIME_BLOCK, 1));
                    fake.getInventory().selected = 0;
                    AMCP.REGISTRY.bind(fake, ServerHooks.BOT_NAME, true);
                }), "fall-top-slab body was not accepted");
        helper.runAfterDelay(2, () -> {
            helper.assertTrue(bot[0] != null, "fall-top-slab body did not spawn");
            bot[0].teleportTo(drop.x, drop.y, drop.z);
            bot[0].setDeltaMovement(0.0, 0.0, 0.0);
            bot[0].resetFallDistance();
        });
        helper.onEachTick(() -> {
            if (bot[0] == null) return;
            peakFall[0] = Math.max(peakFall[0], (int) bot[0].fallDistance);
            if (!bot[0].onGround() && bot[0].fallDistance > 3.0f && bot[0].isShiftKeyDown()) {
                sawCrouchHigh[0] = true;
            }
            if (countItem(bot[0], Items.SLIME_BLOCK) == 0) placedSlime[0] = true;
            AMCP.REGISTRY.tickServer();
        });
        helper.succeedWhen(() -> {
            helper.assertTrue(bot[0] != null, "waiting for fall-top-slab body");
            helper.assertTrue(peakFall[0] >= 5, "body never fell far enough: " + peakFall[0]);
            helper.assertTrue(sawCrouchHigh[0], "body must crouch during high fall before slime selection");
            helper.assertTrue(placedSlime[0], "top slab should prefer slime cushion over waterlogging");
            helper.assertTrue(bot[0].isAlive(), "body died on top slab fall");
            helper.assertTrue(bot[0].getY() < start.y + 4.5,
                    "body landed above floor (possible barrier roof): y=" + bot[0].getY());
            helper.assertFalse(hasWaterOrWaterlogged(level, landing, 4),
                    "water must not be used/waterlogged on top slab when slime fallback exists");
            helper.assertTrue(bot[0].getHealth() >= 16.0f,
                    "top-slab slime rescue must release sneak before bounce, hp=" + bot[0].getHealth());
            AMCP.REGISTRY.remove(bot[0].getUUID());
        });
    }

    private static boolean hasWaterOrWaterlogged(ServerLevel level, BlockPos center, int r) {
        for (BlockPos pos : BlockPos.betweenClosed(center.offset(-r, -2, -r), center.offset(r, 3, r))) {
            BlockState state = level.getBlockState(pos);
            if (state.getBlock() == Blocks.WATER) return true;
            if (state.hasProperty(BlockStateProperties.WATERLOGGED)
                    && state.getValue(BlockStateProperties.WATERLOGGED)) {
                return true;
            }
        }
        return false;
    }

    private static boolean scanRegion(ServerLevel level, BlockPos center, int r, Block block) {
        for (BlockPos pos : BlockPos.betweenClosed(center.offset(-r, -2, -r), center.offset(r, 3, r))) {
            if (level.getBlockState(pos).getBlock() == block) return true;
        }
        return false;
    }

    private static int countItem(ServerPlayer bot, Item item) {
        int n = 0;
        for (var stack : bot.getInventory().items) {
            if (!stack.isEmpty() && stack.is(item)) n += stack.getCount();
        }
        return n;
    }
}
