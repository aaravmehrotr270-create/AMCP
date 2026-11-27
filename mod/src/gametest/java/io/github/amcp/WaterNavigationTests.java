package io.github.amcp;

import dev.anvilcraft.rg.sd.entity.FakePlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.Map;

/**
 * Comprehensive integration GameTests for AMCP r66 water pathfinding and 3D swimming:
 * diving + Pose.SWIMMING through 1-block submerged tunnels, flowing streams,
 * walled water pit escapes (mining/pillaring), and underwater goal arrivals.
 */
@GameTestHolder(AMCP.MODID)
@PrefixGameTestTemplate(false)
public final class WaterNavigationTests {

    private static void buildStoneShell(GameTestHelper helper) {
        for (int x = 1; x <= 13; x++) {
            for (int z = 2; z <= 12; z++) {
                helper.setBlock(new BlockPos(x, 1, z), Blocks.STONE);
                for (int y = 2; y <= 9; y++) {
                    helper.setBlock(new BlockPos(x, y, z), Blocks.AIR);
                }
            }
        }
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 320, batch = "amcp_water_dive_tunnel")
    public static void divesAndSprintSwimsThroughSubmergedOneBlockOverhangTunnel(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        buildStoneShell(helper);

        // West pool (x=2..4, z=5..7, water y=2..4), East pool (x=8..10, z=5..7, water y=2..4),
        // connected ONLY by a 1-block submerged tunnel at (x=5..7, y=3, z=6) under stone ceiling (y=4..7).
        for (int x = 1; x <= 11; x++) {
            for (int z = 4; z <= 8; z++) {
                boolean border = z == 4 || z == 8 || x == 1;
                if (border) {
                    for (int y = 2; y <= 7; y++) {
                        helper.setBlock(new BlockPos(x, y, z), Blocks.STONE);
                    }
                    continue;
                }
                if (x >= 2 && x <= 4 || x >= 8 && x <= 10) {
                    for (int y = 2; y <= 4; y++) {
                        helper.setBlock(new BlockPos(x, y, z), Blocks.WATER);
                    }
                } else if (x >= 5 && x <= 7) {
                    if (z == 6) {
                        helper.setBlock(new BlockPos(x, 2, z), Blocks.STONE);
                        helper.setBlock(new BlockPos(x, 3, z), Blocks.WATER);
                        for (int y = 4; y <= 7; y++) {
                            helper.setBlock(new BlockPos(x, y, z), Blocks.STONE);
                        }
                    } else {
                        for (int y = 2; y <= 7; y++) {
                            helper.setBlock(new BlockPos(x, y, z), Blocks.STONE);
                        }
                    }
                } else if (x == 11) {
                    // Dry shoreline landing deck at y=5 (solid blocks y=2..4).
                    for (int y = 2; y <= 4; y++) {
                        helper.setBlock(new BlockPos(x, y, z), Blocks.STONE);
                    }
                }
            }
        }

        BlockPos tunnelCeiling = helper.absolutePos(new BlockPos(6, 4, 6));
        BlockPos goalPos = helper.absolutePos(new BlockPos(11, 5, 6));
        Vec3 start = helper.absoluteVec(new Vec3(3.5, 4.0, 6.5));
        ServerPlayer[] bot = {null};
        CharacterRuntime[] runtime = {null};
        boolean[] sawSwimOrSubmerge = {false};
        boolean[] finished = {false};
        String[] failMsg = {null};

        helper.assertTrue(FakePlayer.createFake(server, "AMCPDiveTunnel", start, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    fake.getInventory().clearContent();
                    fake.setHealth(20.0f);
                    fake.getFoodData().setFoodLevel(20);
                    runtime[0] = AMCP.REGISTRY.bind(fake, ServerHooks.BOT_NAME, true);
                }), "dive-tunnel body rejected");

        helper.runAfterDelay(3, () -> {
            if (runtime[0] == null) return;
            runtime[0].driver().allowWork(false, false);
            runtime[0].submit(Intent.command(Intent.Kind.MOVE, "mind.goto", 200,
                    Map.of("x", goalPos.getX(), "y", goalPos.getY(), "z", goalPos.getZ(), "radius", 1),
                    "arrived at " + goalPos.toShortString(), Long.MAX_VALUE));
        });

        helper.onEachTick(() -> {
            if (bot[0] == null || runtime[0] == null || finished[0]) return;
            AMCP.REGISTRY.tickServer();
            BlockPos tunnelMin = helper.absolutePos(new BlockPos(5, 3, 6));
            BlockPos tunnelMax = helper.absolutePos(new BlockPos(7, 3, 6));
            if ((bot[0].isSwimming() || bot[0].isUnderWater())
                    && bot[0].getBlockX() >= tunnelMin.getX()
                    && bot[0].getBlockX() <= tunnelMax.getX()) {
                sawSwimOrSubmerge[0] = true;
            }
            IntentResult last = runtime[0].lastIntentResult();
            if (last != null && "mind.goto".equals(last.summary()) || (last != null && last.status() == IntentResult.Status.FAILED)) {
                if (last.status() == IntentResult.Status.FAILED) {
                    finished[0] = true;
                    failMsg[0] = "dive-tunnel move failed: " + last.summary() + " pos=" + bot[0].position();
                }
            }
        });

        helper.succeedWhen(() -> {
            if (finished[0] && failMsg[0] != null) {
                if (bot[0] != null) AMCP.REGISTRY.remove(bot[0].getUUID());
                helper.fail(failMsg[0]);
                return;
            }
            helper.assertTrue(bot[0] != null && runtime[0] != null, "waiting for dive-tunnel body");
            double dist = Math.sqrt(bot[0].position().distanceToSqr(Vec3.atBottomCenterOf(goalPos)));
            helper.assertTrue(dist <= 1.8 && bot[0].onGround(),
                    "waiting for shore arrival past 1-block tunnel, pos=" + bot[0].position() + " dist=" + dist);
            helper.assertTrue(sawSwimOrSubmerge[0],
                    "bot never swam/submerged through 1-block submerged tunnel");
            helper.assertTrue(level.getBlockState(tunnelCeiling).is(Blocks.STONE),
                    "tunnel ceiling must remain intact (swam underneath, not mined)");
            AMCP.REGISTRY.remove(bot[0].getUUID());
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 260, batch = "amcp_water_flowing_stream")
    public static void traversesFlowingWaterStreamAndReachesGoal(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        buildStoneShell(helper);

        // Flowing water stream trench at z=6 between stone banks (z=5, z=7), source at x=2 flowing east to x=9.
        for (int x = 1; x <= 12; x++) {
            for (int z = 5; z <= 7; z++) {
                helper.setBlock(new BlockPos(x, 2, z), Blocks.STONE);
                if (z == 5 || z == 7 || x == 1) {
                    helper.setBlock(new BlockPos(x, 3, z), Blocks.STONE);
                    helper.setBlock(new BlockPos(x, 4, z), Blocks.STONE);
                } else if (x >= 10) {
                    helper.setBlock(new BlockPos(x, 3, z), Blocks.STONE);
                }
            }
        }
        helper.setBlock(new BlockPos(2, 3, 6), Blocks.WATER);

        BlockPos goalPos = helper.absolutePos(new BlockPos(11, 4, 6));
        Vec3 start = helper.absoluteVec(new Vec3(3.5, 3.0, 6.5));
        ServerPlayer[] bot = {null};
        CharacterRuntime[] runtime = {null};

        helper.assertTrue(FakePlayer.createFake(server, "AMCPFlowStream", start, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    fake.getInventory().clearContent();
                    fake.setHealth(20.0f);
                    runtime[0] = AMCP.REGISTRY.bind(fake, ServerHooks.BOT_NAME, true);
                }), "flowing-stream body rejected");

        helper.runAfterDelay(6, () -> {
            if (runtime[0] == null) return;
            runtime[0].submit(Intent.command(Intent.Kind.MOVE, "mind.goto", 200,
                    Map.of("x", goalPos.getX(), "y", goalPos.getY(), "z", goalPos.getZ(), "radius", 1),
                    "arrived at " + goalPos.toShortString(), Long.MAX_VALUE));
        });

        helper.onEachTick(() -> {
            if (bot[0] == null || runtime[0] == null) return;
            AMCP.REGISTRY.tickServer();
        });

        helper.succeedWhen(() -> {
            helper.assertTrue(bot[0] != null && runtime[0] != null, "waiting for flowing stream body");
            double dist = Math.sqrt(bot[0].position().distanceToSqr(Vec3.atBottomCenterOf(goalPos)));
            helper.assertTrue(dist <= 1.8 && bot[0].onGround(),
                    "waiting for flowing water traversal arrival, pos=" + bot[0].position() + " dist=" + dist);
            AMCP.REGISTRY.remove(bot[0].getUUID());
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 320, batch = "amcp_water_walled_escape")
    public static void escapesWalledWaterPitByMiningOrPillaringOut(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        buildStoneShell(helper);

        // Dry exit deck at x=8..11, z=5..8, y=5 (solid y=2..4).
        for (int x = 1; x <= 11; x++) {
            for (int z = 4; z <= 9; z++) {
                for (int y = 2; y <= 4; y++) {
                    helper.setBlock(new BlockPos(x, y, z), Blocks.STONE);
                }
            }
        }
        // Enclosed 2-deep water pit at x=4..5, z=6..7, y=3..4.
        for (int x = 4; x <= 5; x++) {
            for (int z = 6; z <= 7; z++) {
                helper.setBlock(new BlockPos(x, 3, z), Blocks.WATER);
                helper.setBlock(new BlockPos(x, 4, z), Blocks.WATER);
            }
        }
        // Surround ALL 4 sides of water pit with 2-high barrier (stone N/S/W, diggable dirt wall E at x=6).
        for (int x = 3; x <= 6; x++) {
            for (int z = 5; z <= 8; z++) {
                boolean pitCell = x >= 4 && x <= 5 && z >= 6 && z <= 7;
                if (pitCell) continue;
                var wallBlock = (x == 6 && z >= 6 && z <= 7) ? Blocks.DIRT : Blocks.STONE;
                helper.setBlock(new BlockPos(x, 5, z), wallBlock);
                helper.setBlock(new BlockPos(x, 6, z), wallBlock);
            }
        }

        BlockPos goalPos = helper.absolutePos(new BlockPos(9, 5, 6));
        Vec3 start = helper.absoluteVec(new Vec3(4.5, 4.0, 6.5));
        ServerPlayer[] bot = {null};
        CharacterRuntime[] runtime = {null};

        helper.assertTrue(FakePlayer.createFake(server, "AMCPWaterWallEscape", start, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    fake.getInventory().clearContent();
                    fake.setHealth(20.0f);
                    fake.getInventory().setItem(0, new ItemStack(Items.IRON_SHOVEL, 1));
                    fake.getInventory().setItem(1, new ItemStack(Items.COBBLESTONE, 16));
                    runtime[0] = AMCP.REGISTRY.bind(fake, ServerHooks.BOT_NAME, true);
                }), "walled water pit body rejected");

        helper.runAfterDelay(4, () -> {
            if (runtime[0] == null) return;
            runtime[0].submit(Intent.command(Intent.Kind.MOVE, "mind.goto", 200,
                    Map.of("x", goalPos.getX(), "y", goalPos.getY(), "z", goalPos.getZ(), "radius", 1),
                    "arrived at " + goalPos.toShortString(), Long.MAX_VALUE));
        });

        helper.onEachTick(() -> {
            if (bot[0] == null || runtime[0] == null) return;
            AMCP.REGISTRY.tickServer();
        });

        helper.succeedWhen(() -> {
            helper.assertTrue(bot[0] != null && runtime[0] != null, "waiting for walled water pit body");
            double dist = Math.sqrt(bot[0].position().distanceToSqr(Vec3.atBottomCenterOf(goalPos)));
            helper.assertTrue(dist <= 2.0 && bot[0].onGround(),
                    "waiting for walled water pit escape arrival, pos=" + bot[0].position() + " dist=" + dist);
            AMCP.REGISTRY.remove(bot[0].getUUID());
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 240, batch = "amcp_water_dive_goal")
    public static void swimsDownToUnderwaterGoalAndArrivesWithoutOnGroundHang(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        buildStoneShell(helper);

        // Deep 5-block walled water pool x=3..9, z=4..8 (stone walls on outer ring x=2/10, z=3/9), floor y=1, water y=2..6.
        for (int x = 2; x <= 10; x++) {
            for (int z = 3; z <= 9; z++) {
                helper.setBlock(new BlockPos(x, 1, z), Blocks.STONE);
                boolean wall = x == 2 || x == 10 || z == 3 || z == 9;
                for (int y = 2; y <= 6; y++) {
                    helper.setBlock(new BlockPos(x, y, z), wall ? Blocks.STONE : Blocks.WATER);
                }
            }
        }

        BlockPos underwaterGoal = helper.absolutePos(new BlockPos(7, 2, 6));
        Vec3 start = helper.absoluteVec(new Vec3(4.5, 6.0, 6.5));
        ServerPlayer[] bot = {null};
        CharacterRuntime[] runtime = {null};
        boolean[] sawDiveResult = {false};

        helper.assertTrue(FakePlayer.createFake(server, "AMCPWaterDiveGoal", start, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    fake.getInventory().clearContent();
                    fake.setHealth(20.0f);
                    runtime[0] = AMCP.REGISTRY.bind(fake, ServerHooks.BOT_NAME, true);
                }), "underwater goal body rejected");

        helper.runAfterDelay(4, () -> {
            if (runtime[0] == null) return;
            runtime[0].submit(Intent.command(Intent.Kind.MOVE, "mind.goto", 200,
                    Map.of("x", underwaterGoal.getX(), "y", underwaterGoal.getY(), "z", underwaterGoal.getZ(), "radius", 1),
                    "arrived at " + underwaterGoal.toShortString(), Long.MAX_VALUE));
        });

        helper.onEachTick(() -> {
            if (bot[0] == null || runtime[0] == null) return;
            AMCP.REGISTRY.tickServer();
            IntentResult last = runtime[0].lastIntentResult();
            if (last != null && last.status() == IntentResult.Status.SUCCEEDED
                    && last.summary().contains("arrived at")) {
                sawDiveResult[0] = true;
            }
        });

        helper.succeedWhen(() -> {
            helper.assertTrue(bot[0] != null && runtime[0] != null, "waiting for underwater dive body");
            helper.assertTrue(sawDiveResult[0],
                    "waiting for underwater MoveActuator SUCCEEDED arrival, pos=" + bot[0].position()
                            + " active=" + runtime[0].arbiter().active());
            AMCP.REGISTRY.remove(bot[0].getUUID());
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 260, batch = "amcp_water_cave_mine_shallow")
    public static void minesDeepslateFromShallowCaveWaterWithoutBobbingStall(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        buildStoneShell(helper);

        // Shallow 2-deep water pool (floor y=1, water y=2..3) enclosed by stone walls (y=2..6),
        // with deepslate target on the east cave wall at surface level (x=8, y=4, z=6) and overhanging stone at y=5..6.
        for (int x = 2; x <= 8; x++) {
            for (int z = 3; z <= 9; z++) {
                boolean wall = x == 2 || x == 8 || z == 3 || z == 9;
                if (wall) {
                    for (int y = 2; y <= 6; y++) {
                        helper.setBlock(new BlockPos(x, y, z), Blocks.STONE);
                    }
                } else {
                    helper.setBlock(new BlockPos(x, 2, z), Blocks.WATER);
                    helper.setBlock(new BlockPos(x, 3, z), Blocks.WATER);
                }
            }
        }
        for (int x = 6; x <= 8; x++) {
            for (int z = 5; z <= 7; z++) {
                helper.setBlock(new BlockPos(x, 5, z), Blocks.STONE);
                helper.setBlock(new BlockPos(x, 6, z), Blocks.STONE);
            }
        }
        BlockPos localTarget = new BlockPos(8, 4, 6);
        helper.setBlock(localTarget, Blocks.DEEPSLATE);
        BlockPos absTarget = helper.absolutePos(localTarget);

        Vec3 start = helper.absoluteVec(new Vec3(5.5, 3.2, 6.5));
        ServerPlayer[] bot = {null};
        CharacterRuntime[] runtime = {null};
        boolean[] sawSucceeded = {false};

        helper.assertTrue(FakePlayer.createFake(server, "AMCPWaterShallowMine", start, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    fake.getInventory().clearContent();
                    fake.setHealth(20.0f);
                    fake.getInventory().setItem(0, new ItemStack(Items.IRON_PICKAXE, 1));
                    runtime[0] = AMCP.REGISTRY.bind(fake, ServerHooks.BOT_NAME, true);
                }), "shallow water cave mine body rejected");

        helper.runAfterDelay(4, () -> {
            if (runtime[0] == null) return;
            runtime[0].submit(Intent.command(Intent.Kind.MINE, "mind.mine_block", 200,
                    Map.of("op", "mine_block",
                            "x", absTarget.getX(),
                            "y", absTarget.getY(),
                            "z", absTarget.getZ()),
                    "broken " + absTarget.toShortString(), Long.MAX_VALUE));
        });

        helper.onEachTick(() -> {
            if (bot[0] == null || runtime[0] == null) return;
            AMCP.REGISTRY.tickServer();
            IntentResult last = runtime[0].lastIntentResult();
            if (last != null && last.status() == IntentResult.Status.SUCCEEDED
                    && last.summary() != null && last.summary().contains(absTarget.toShortString())) {
                sawSucceeded[0] = true;
            }
        });

        helper.succeedWhen(() -> {
            helper.assertTrue(bot[0] != null && runtime[0] != null, "waiting for shallow water mine body");
            helper.assertTrue(level.getBlockState(absTarget).isAir() && sawSucceeded[0],
                    "expected deepslate mined from shallow cave water without bobbing stall, state="
                            + level.getBlockState(absTarget) + " onGround=" + bot[0].onGround()
                            + " pos=" + bot[0].position() + " lastResult=" + runtime[0].lastIntentResult());
            AMCP.REGISTRY.remove(bot[0].getUUID());
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 280, batch = "amcp_water_cave_mine_deep")
    public static void minesDeepslateFromDeepCaveWaterWithoutDrowningOrStall(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        buildStoneShell(helper);

        // Deep 4-deep water pool (floor y=1, water y=2..5) enclosed by stone walls (y=2..7),
        // with deepslate target at surface height (x=8, y=6, z=6) and cave overhang at y=7.
        for (int x = 2; x <= 8; x++) {
            for (int z = 3; z <= 9; z++) {
                boolean wall = x == 2 || x == 8 || z == 3 || z == 9;
                if (wall) {
                    for (int y = 2; y <= 7; y++) {
                        helper.setBlock(new BlockPos(x, y, z), Blocks.STONE);
                    }
                } else {
                    for (int y = 2; y <= 5; y++) {
                        helper.setBlock(new BlockPos(x, y, z), Blocks.WATER);
                    }
                }
            }
        }
        for (int x = 6; x <= 8; x++) {
            for (int z = 5; z <= 7; z++) {
                helper.setBlock(new BlockPos(x, 7, z), Blocks.STONE);
            }
        }
        BlockPos localTarget = new BlockPos(8, 6, 6);
        helper.setBlock(localTarget, Blocks.DEEPSLATE);
        BlockPos absTarget = helper.absolutePos(localTarget);

        Vec3 start = helper.absoluteVec(new Vec3(5.5, 5.2, 6.5));
        ServerPlayer[] bot = {null};
        CharacterRuntime[] runtime = {null};
        boolean[] sawSucceeded = {false};

        helper.assertTrue(FakePlayer.createFake(server, "AMCPWaterDeepMine", start, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    fake.getInventory().clearContent();
                    fake.setHealth(20.0f);
                    fake.getInventory().setItem(0, new ItemStack(Items.IRON_PICKAXE, 1));
                    runtime[0] = AMCP.REGISTRY.bind(fake, ServerHooks.BOT_NAME, true);
                }), "deep water cave mine body rejected");

        helper.runAfterDelay(4, () -> {
            if (runtime[0] == null) return;
            runtime[0].submit(Intent.command(Intent.Kind.MINE, "mind.mine_block", 200,
                    Map.of("op", "mine_block",
                            "x", absTarget.getX(),
                            "y", absTarget.getY(),
                            "z", absTarget.getZ()),
                    "broken " + absTarget.toShortString(), Long.MAX_VALUE));
        });

        helper.onEachTick(() -> {
            if (bot[0] == null || runtime[0] == null) return;
            AMCP.REGISTRY.tickServer();
            IntentResult last = runtime[0].lastIntentResult();
            if (last != null && last.status() == IntentResult.Status.SUCCEEDED
                    && last.summary() != null && last.summary().contains(absTarget.toShortString())) {
                sawSucceeded[0] = true;
            }
        });

        helper.succeedWhen(() -> {
            helper.assertTrue(bot[0] != null && runtime[0] != null, "waiting for deep water mine body");
            helper.assertTrue(level.getBlockState(absTarget).isAir()
                            && sawSucceeded[0]
                            && bot[0].isAlive()
                            && bot[0].getAirSupply() > 0,
                    "expected deepslate mined from deep cave water cleanly, state="
                            + level.getBlockState(absTarget) + " air=" + bot[0].getAirSupply()
                            + " pos=" + bot[0].position() + " lastResult=" + runtime[0].lastIntentResult());
            AMCP.REGISTRY.remove(bot[0].getUUID());
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 220, batch = "amcp_water_bucket_reach")
    public static void scoopsFluidSourceWithBucketFromThreeBlocksAway(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        buildStoneShell(helper);

        // Dry ledge x=2..5, z=5..7 (top y=4 -> stand at y=5), lava barrier at x=6 (y=2..4),
        // stone-rimmed water basin at x=7..9, z=5..7 with water source at (8, 4, 6),
        // and side guard walls along z=4 and z=8 (x=2..9, y=2..6) so the corridor is enclosed.
        for (int x = 2; x <= 9; x++) {
            for (int y = 2; y <= 6; y++) {
                helper.setBlock(new BlockPos(x, y, 4), Blocks.STONE);
                helper.setBlock(new BlockPos(x, y, 8), Blocks.STONE);
            }
        }
        for (int x = 2; x <= 5; x++) {
            for (int z = 5; z <= 7; z++) {
                for (int y = 2; y <= 4; y++) {
                    helper.setBlock(new BlockPos(x, y, z), Blocks.STONE);
                }
            }
        }
        for (int z = 5; z <= 7; z++) {
            helper.setBlock(new BlockPos(6, 2, z), Blocks.STONE);
            helper.setBlock(new BlockPos(6, 3, z), Blocks.LAVA);
            helper.setBlock(new BlockPos(6, 4, z), Blocks.LAVA);
        }
        for (int x = 7; x <= 9; x++) {
            for (int z = 5; z <= 7; z++) {
                for (int y = 2; y <= 4; y++) {
                    helper.setBlock(new BlockPos(x, y, z), Blocks.STONE);
                }
            }
        }
        BlockPos localWater = new BlockPos(8, 4, 6);
        helper.setBlock(localWater, Blocks.WATER);
        BlockPos absWater = helper.absolutePos(localWater);

        Vec3 start = helper.absoluteVec(new Vec3(2.5, 5.0, 6.5));
        ServerPlayer[] bot = {null};
        CharacterRuntime[] runtime = {null};
        boolean[] sawSucceeded = {false};

        helper.assertTrue(FakePlayer.createFake(server, "AMCPBucketReach", start, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    fake.getInventory().clearContent();
                    fake.setHealth(20.0f);
                    fake.getInventory().setItem(0, new ItemStack(Items.BUCKET, 1));
                    runtime[0] = AMCP.REGISTRY.bind(fake, ServerHooks.BOT_NAME, true);
                }), "bucket reach body rejected");

        helper.runAfterDelay(4, () -> {
            if (runtime[0] == null) return;
            runtime[0].submit(Intent.command(Intent.Kind.INTERACT, "mind.use_item", 200,
                    Map.of("op", "use_item",
                            "item", "minecraft:bucket",
                            "x", absWater.getX(),
                            "y", absWater.getY(),
                            "z", absWater.getZ()),
                    "used bucket on water source", Long.MAX_VALUE));
        });

        helper.onEachTick(() -> {
            if (bot[0] == null || runtime[0] == null) return;
            AMCP.REGISTRY.tickServer();
            IntentResult last = runtime[0].lastIntentResult();
            if (last != null && last.status() == IntentResult.Status.SUCCEEDED) {
                sawSucceeded[0] = true;
            }
        });

        helper.succeedWhen(() -> {
            helper.assertTrue(bot[0] != null && runtime[0] != null, "waiting for bucket reach body");
            int waterBuckets = bot[0].getInventory().countItem(Items.WATER_BUCKET);
            helper.assertTrue(sawSucceeded[0] && waterBuckets >= 1,
                    "expected bucket scoop from 3 blocks across lava barrier, waterBuckets=" + waterBuckets
                            + " pos=" + bot[0].position() + " lastResult=" + runtime[0].lastIntentResult());
            AMCP.REGISTRY.remove(bot[0].getUUID());
        });
    }
}
