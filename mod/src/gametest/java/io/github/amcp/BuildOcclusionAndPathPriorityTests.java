package io.github.amcp;

import com.player2.playerengine.automaton.api.utils.BetterBlockPos;
import com.player2.playerengine.automaton.pathing.movement.CalculationContext;
import com.player2.playerengine.automaton.pathing.movement.MovementHelper;
import com.player2.playerengine.automaton.pathing.movement.movements.MovementDescend;
import com.player2.playerengine.automaton.pathing.movement.movements.MovementDownward;
import com.player2.playerengine.automaton.pathing.movement.movements.MovementFall;
import com.player2.playerengine.automaton.pathing.movement.movements.MovementPillar;
import com.player2.playerengine.automaton.process.BuilderProcess;
import com.player2.playerengine.automaton.utils.BlockStateInterface;
import com.player2.playerengine.automaton.utils.pathing.MutableMoveResult;
import dev.anvilcraft.rg.sd.entity.FakePlayer;
import io.github.amcp.build.BuildAnalyzer;
import io.github.amcp.build.BuildPlan;
import io.github.amcp.build.BuildResult;
import io.github.amcp.build.BuildSession;
import io.github.amcp.build.ScaffoldLedger;
import io.github.amcp.build.SimpleSchematic;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Regressions for under-roof occlusion handling, schematic block protection across
 * Baritone pathfinding, interior pillar-then-cleanup, and 3-tier descent priority.
 */
@GameTestHolder(AMCP.MODID)
@PrefixGameTestTemplate(false)
public final class BuildOcclusionAndPathPriorityTests {

    private static SimpleSchematic buildSampleHouseWithExteriorRamp(
            ServerLevel level, BlockPos origin, int sx, int sy, int sz) {
        BlockState floorState = Blocks.STONE.defaultBlockState();
        BlockState wallState = Blocks.CHERRY_PLANKS.defaultBlockState();
        BlockState roofState = Blocks.CHERRY_STAIRS.defaultBlockState();

        BlockState[][][] states = new BlockState[sx][sz][sy];
        for (int x = 0; x < sx; x++) {
            for (int z = 0; z < sz; z++) {
                for (int y = 0; y < sy; y++) {
                    BlockState cell = Blocks.AIR.defaultBlockState();
                    if (y == 0) {
                        cell = floorState;
                    } else if (y == sy - 1) {
                        cell = roofState;
                    } else if (x == 0 || x == sx - 1 || z == 0 || z == sz - 1) {
                        boolean doorway = (x == 2 && z == 0 && (y == 1 || y == 2));
                        cell = doorway ? Blocks.AIR.defaultBlockState() : wallState;
                    }
                    states[x][z][y] = cell;
                    level.setBlockAndUpdate(origin.offset(x, y, z), cell);
                }
            }
        }

        // Exterior walkable staircase spiralling along the west wall down to doorway (2, 0, -1).
        List<int[]> rampPath = new ArrayList<>();
        for (int rz = sz - 1; rz >= -1; rz--) {
            rampPath.add(new int[]{-1, rz});
        }
        rampPath.add(new int[]{0, -1});
        rampPath.add(new int[]{1, -1});
        rampPath.add(new int[]{2, -1});
        int roofSurfaceRelY = sy - 1;
        for (int i = 0; i < rampPath.size(); i++) {
            int[] xz = rampPath.get(i);
            int stepRelY = Math.max(0, roofSurfaceRelY - 1 - i);
            for (int y = 0; y <= stepRelY; y++) {
                level.setBlockAndUpdate(origin.offset(xz[0], y, xz[1]), Blocks.COBBLESTONE.defaultBlockState());
            }
        }
        return new SimpleSchematic(sx, sy, sz, states);
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 700, batch = "amcp_under_roof_clear")
    public static void underRoofThrowawayRejectsRoofStandAndClearsFromInsideWithPillarCleanup(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        int sx = 5, sy = 10, sz = 5;
        BlockPos origin = helper.absolutePos(new BlockPos(5, 2, 5));
        SimpleSchematic schematic = buildSampleHouseWithExteriorRamp(level, origin, sx, sy, sz);

        // Under-roof throwaway block separated from the roof top by CHERRY_STAIRS and high above the floor.
        BlockPos underRoofThrowaway = origin.offset(2, sy - 2, 2);
        BlockPos roofAboveTarget = origin.offset(2, sy - 1, 2);
        level.setBlockAndUpdate(underRoofThrowaway, Blocks.STONE.defaultBlockState());

        Vec3 roofSpawn = new Vec3(roofAboveTarget.getX() + 0.5, roofAboveTarget.getY() + 1.0, roofAboveTarget.getZ() + 0.5);
        ServerPlayer[] bot = {null};
        BuildSession[] session = {null};
        BuildResult[] done = {null};

        boolean accepted = FakePlayer.createFake(server, "AMCPUnderRoof", roofSpawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    fake.getInventory().clearContent();
                    fake.getInventory().setItem(0, new ItemStack(Items.IRON_PICKAXE));
                    fake.getInventory().setItem(1, new ItemStack(Items.DIRT, 32));
                    AMCP.REGISTRY.bind(fake, "UnderRoofBot", true);
                    CharacterRuntime rt = AMCP.REGISTRY.primary();
                    var driver = rt.driver();
                    driver.allowWork(true, true);

                    var bsi = new BlockStateInterface(level);
                    Set<BetterBlockPos> breakStands = BuilderProcess.computeUnoccludedBreakStands(
                            underRoofThrowaway, bsi, Map.of());
                    helper.assertTrue(breakStands.stream().noneMatch(p -> p.y >= roofAboveTarget.getY() + 1),
                            "roof stands must be rejected when roof blocks occlude target: " + breakStands);
                    helper.assertTrue(breakStands.stream().anyMatch(p -> p.y < roofAboveTarget.getY()),
                            "interior stands underneath the target must remain valid: " + breakStands);

                    BuildPlan plan = new BuildPlan("under-roof-clear", origin, schematic,
                            BuildAnalyzer.analyze(schematic),
                            List.of(BuildPlan.Stage.PREPARE, BuildPlan.Stage.LAYERS,
                                    BuildPlan.Stage.VERIFY, BuildPlan.Stage.TEARDOWN));
                    session[0] = new BuildSession(plan, driver.baritone().getBuilderProcess(),
                            level, fake, driver, BuildPlan.Stage.PREPARE, List.of(),
                            "under-roof-clear", "under-roof-clear");

                    var calc = new CalculationContext(driver.baritone(), true);
                    double roofCost = MovementHelper.getMiningDurationTicks(
                            calc, roofAboveTarget.getX(), roofAboveTarget.getY(), roofAboveTarget.getZ(), false);
                    double targetCost = MovementHelper.getMiningDurationTicks(
                            calc, underRoofThrowaway.getX(), underRoofThrowaway.getY(), underRoofThrowaway.getZ(), false);
                    helper.assertTrue(roofCost >= 1000000.0,
                            "active build protection must treat intact roof as COST_INF, got " + roofCost);
                    helper.assertTrue(targetCost < 100.0,
                            "under-roof wrong block must remain breakable, got " + targetCost);
                });
        helper.assertTrue(accepted, "AMCPUnderRoof fake player failed");

        helper.onEachTick(() -> {
            if (done[0] != null || session[0] == null || bot[0] == null) return;
            CharacterRuntime rt = AMCP.REGISTRY.byBody(bot[0].getUUID());
            if (rt != null) {
                rt.tick(level.getGameTime());
            }
            BuildResult res = session[0].tick();
            if (res.status() != BuildResult.Status.RUNNING) {
                done[0] = res;
                try {
                    helper.assertTrue(res.status() == BuildResult.Status.SUCCEEDED,
                            "under-roof build session should succeed cleanly, got " + res);
                    helper.assertTrue(level.getBlockState(underRoofThrowaway).isAir(),
                            "under-roof obstructing block must be cleared, got " + level.getBlockState(underRoofThrowaway));
                    for (int x = 0; x < sx; x++) {
                        for (int z = 0; z < sz; z++) {
                            BlockPos rp = origin.offset(x, sy - 1, z);
                            helper.assertTrue(level.getBlockState(rp).is(Blocks.CHERRY_STAIRS),
                                    "roof block at " + rp + " must remain intact, got " + level.getBlockState(rp));
                        }
                    }
                    for (int x = 1; x < sx - 1; x++) {
                        for (int z = 1; z < sz - 1; z++) {
                            for (int y = 1; y < sy - 1; y++) {
                                BlockPos ip = origin.offset(x, y, z);
                                helper.assertTrue(level.getBlockState(ip).isAir(),
                                        "no interior throwaway pillar blocks may remain at " + ip
                                                + ", got " + level.getBlockState(ip));
                            }
                        }
                    }
                } finally {
                    session[0].restoreSettings();
                    AMCP.REGISTRY.remove(bot[0].getUUID());
                }
                helper.succeed();
            }
        });
    }

    @GameTest(template = "platform", timeoutTicks = 120, batch = "amcp_descent_priority")
    public static void pathfindingDescentPriorityOrderShortestThenThrowawayThenMlg(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        for (int x = 0; x <= 7; x++) {
            for (int z = 0; z <= 6; z++) {
                for (int y = 2; y <= 12; y++) {
                    helper.setBlock(new BlockPos(x, y, z), Blocks.AIR);
                }
            }
        }
        BlockPos ground = helper.absolutePos(new BlockPos(3, 1, 3));
        // Tower column: y=1 stone floor, y=2..6 placed throwaway dirt pillar; y=7 feet.
        // East column (x+1): y=6 walkable step-down vs deep hole at (x-1, y=1 stone landing).
        level.setBlockAndUpdate(ground, Blocks.STONE.defaultBlockState());
        for (int dy = 1; dy <= 5; dy++) {
            level.setBlockAndUpdate(ground.above(dy), Blocks.DIRT.defaultBlockState());
        }
        level.setBlockAndUpdate(ground.east().above(4), Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(ground.west(), Blocks.STONE.defaultBlockState());
        // Adjacent non-pillar stone platform for comparing plain safe step-down vs throwaway dig vs deep MLG.
        BlockPos walkSrc = ground.east().east();
        level.setBlockAndUpdate(walkSrc, Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(walkSrc.below(), Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(walkSrc.east().below(), Blocks.STONE.defaultBlockState());

        Vec3 spawn = new Vec3(ground.getX() + 0.5, ground.getY() + 6.0, ground.getZ() + 0.5);
        ServerPlayer[] bot = {null};
        boolean accepted = FakePlayer.createFake(server, "AMCPPriority", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(accepted, "AMCPPriority fake player failed");

        helper.runAfterDelay(3, () -> {
            try {
                AMCP.REGISTRY.bind(bot[0], "PriorityBot", true);
                CharacterRuntime rt = AMCP.REGISTRY.primary();
                var driver = rt.driver();
                var settings = driver.baritone().settings();
                driver.allowWork(true, true);
                for (int dy = 1; dy <= 5; dy++) {
                    BlockPos p = ground.above(dy);
                    settings.markPlacedThrowaway(p.getX(), p.getY(), p.getZ());
                }

                // 1. Safe walkable 1-block step-down (Priority 1) < Throwaway downward dig (Priority 2)
                bot[0].getInventory().clearContent();
                bot[0].getInventory().setItem(0, new ItemStack(Items.IRON_SHOVEL));
                var calcWalkVsDig = new CalculationContext(driver.baritone(), true);
                MutableMoveResult walkDesc = new MutableMoveResult();
                MovementDescend.cost(calcWalkVsDig, walkSrc.getX(), walkSrc.getY() + 1, walkSrc.getZ(),
                        walkSrc.getX() + 1, walkSrc.getZ(), walkDesc);
                MutableMoveResult throwawayDown = new MutableMoveResult();
                MovementDownward.cost(calcWalkVsDig, ground.getX(), ground.getY() + 6, ground.getZ(), throwawayDown);
                helper.assertTrue(walkDesc.cost < throwawayDown.cost,
                        "Priority 1 walkable path (" + walkDesc.cost
                                + ") must strictly beat Priority 2 digging throwaway (" + throwawayDown.cost + ")");

                // 2. Water Bucket > Slime Block > Honey Block > Hay Block > Cobweb (including main inventory slot 12)
                bot[0].getInventory().setItem(12, new ItemStack(Items.HONEY_BLOCK));
                var calcHoneyInv = new CalculationContext(driver.baritone(), true);
                helper.assertTrue(calcHoneyInv.fallClutch == CalculationContext.FallClutchType.HONEY_BLOCK,
                        "main-inventory HONEY_BLOCK must be resolved when allowInventory=true, got " + calcHoneyInv.fallClutch);
                MutableMoveResult honeyFall = new MutableMoveResult();
                boolean honeyPlaced = MovementDescend.dynamicFallCost(calcHoneyInv, ground.getX(), ground.getY() + 6,
                        ground.getZ(), ground.getX() - 1, ground.getZ(), 0.0, Blocks.AIR.defaultBlockState(), honeyFall);

                bot[0].getInventory().setItem(1, new ItemStack(Items.SLIME_BLOCK));
                var calcSlime = new CalculationContext(driver.baritone(), true);
                helper.assertTrue(calcSlime.fallClutch == CalculationContext.FallClutchType.SLIME_BLOCK,
                        "SLIME_BLOCK must outrank HONEY_BLOCK, got " + calcSlime.fallClutch);
                MutableMoveResult slimeFall = new MutableMoveResult();
                boolean slimePlaced = MovementDescend.dynamicFallCost(calcSlime, ground.getX(), ground.getY() + 6,
                        ground.getZ(), ground.getX() - 1, ground.getZ(), 0.0, Blocks.AIR.defaultBlockState(), slimeFall);

                bot[0].getInventory().setItem(2, new ItemStack(Items.WATER_BUCKET));
                var calcWater = new CalculationContext(driver.baritone(), true);
                helper.assertTrue(calcWater.fallClutch == CalculationContext.FallClutchType.WATER_BUCKET,
                        "WATER_BUCKET must outrank SLIME_BLOCK, got " + calcWater.fallClutch);
                MutableMoveResult waterFall = new MutableMoveResult();
                boolean waterPlaced = MovementDescend.dynamicFallCost(calcWater, ground.getX(), ground.getY() + 6,
                        ground.getZ(), ground.getX() - 1, ground.getZ(), 0.0, Blocks.AIR.defaultBlockState(), waterFall);

                bot[0].getInventory().clearContent();
                bot[0].getInventory().setItem(0, new ItemStack(Items.HAY_BLOCK));
                var calcHay = new CalculationContext(driver.baritone(), true);
                MutableMoveResult hayFall = new MutableMoveResult();
                boolean hayPlaced = MovementDescend.dynamicFallCost(calcHay, ground.getX(), ground.getY() + 6,
                        ground.getZ(), ground.getX() - 1, ground.getZ(), 0.0, Blocks.AIR.defaultBlockState(), hayFall);

                bot[0].getInventory().clearContent();
                bot[0].getInventory().setItem(0, new ItemStack(Items.COBWEB));
                var calcCobweb = new CalculationContext(driver.baritone(), true);
                MutableMoveResult cobwebFall = new MutableMoveResult();
                boolean cobwebPlaced = MovementDescend.dynamicFallCost(calcCobweb, ground.getX(), ground.getY() + 6,
                        ground.getZ(), ground.getX() - 1, ground.getZ(), 0.0, Blocks.AIR.defaultBlockState(), cobwebFall);

                helper.assertTrue(waterPlaced && slimePlaced && honeyPlaced && hayPlaced && cobwebPlaced,
                        "all 5 clutch types must plan valid MLG falls on 5-block drop");
                helper.assertTrue(throwawayDown.cost < waterFall.cost,
                        "Priority 2 digging throwaway (" + throwawayDown.cost
                                + ") must strictly beat Priority 3 MLG fall (" + waterFall.cost + ")");
                helper.assertTrue(waterFall.cost < slimeFall.cost
                                && slimeFall.cost < honeyFall.cost
                                && honeyFall.cost < hayFall.cost
                                && hayFall.cost < cobwebFall.cost,
                        "MLG fall cost order must be water < slime < honey < hay < cobweb, got "
                                + waterFall.cost + ", " + slimeFall.cost + ", " + honeyFall.cost
                                + ", " + hayFall.cost + ", " + cobwebFall.cost);

                // Also verify slime MovementFall constructor / isPlannedClutchFall resolution.
                bot[0].getInventory().clearContent();
                MovementFall mfEmpty = new MovementFall(driver.baritone(),
                        new BetterBlockPos(ground.above(6)), new BetterBlockPos(ground.west().above()));
                helper.assertFalse(mfEmpty.isPlannedClutchFall(),
                        "MovementFall with no clutch item must not claim active clutch");
                bot[0].getInventory().setItem(0, new ItemStack(Items.SLIME_BLOCK));
                MovementFall mf = new MovementFall(driver.baritone(),
                        new BetterBlockPos(ground.above(6)), new BetterBlockPos(ground.west().above()));
                var diagCtx = new CalculationContext(driver.baritone());
                MutableMoveResult diagRes = new MutableMoveResult();
                boolean diagNeeds = MovementDescend.dynamicFallCost(
                        diagCtx, ground.getX(), ground.getY() + 6, ground.getZ(),
                        ground.getX() - 1, ground.getZ(), 0.0,
                        diagCtx.get(ground.getX() - 1, ground.getY() + 4, ground.getZ()), diagRes);
                helper.assertTrue(mf.isPlannedClutchFall(),
                        "MovementFall over 5-block drop with SLIME_BLOCK must recognize planned clutch"
                                + " (clutch=" + diagCtx.fallClutch
                                + " allowBreak=" + diagCtx.allowBreak
                                + " allowWaterFall=" + driver.baritone().settings().allowWaterBucketFall.get()
                                + " maxNoWater=" + diagCtx.maxFallHeightNoWater
                                + " maxBucket=" + diagCtx.maxFallHeightBucket
                                + " dest=" + level.getBlockState(ground.west().above())
                                + " below=" + diagCtx.get(ground.getX() - 1, ground.getY() + 4, ground.getZ())
                                + " onto=" + diagCtx.get(ground.getX() - 1, ground.getY(), ground.getZ())
                                + " diagNeeds=" + diagNeeds + " diagY=" + diagRes.y + " diagCost=" + diagRes.cost + ")");
                helper.assertTrue(mf.calculateCost(calcSlime) > 250.0,
                        "MovementFall slime cost must include >250 penalty, got " + mf.calculateCost(calcSlime));
                rt.stopAll();
            } finally {
                if (bot[0] != null) AMCP.REGISTRY.remove(bot[0].getUUID());
            }
            helper.succeed();
        });
    }

    @GameTest(template = "platform", timeoutTicks = 180, batch = "amcp_slime_movement_fall")
    public static void movementFallExecutesSlimeClutchWithoutSneakingAndReclaimsBlock(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        for (int dx = -1; dx <= 3; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                helper.setBlock(new BlockPos(2 + dx, 1, 2 + dz), Blocks.STONE);
                for (int y = 2; y <= 12; y++) {
                    helper.setBlock(new BlockPos(2 + dx, y, 2 + dz), Blocks.AIR);
                }
            }
        }
        BlockPos startFloor = helper.absolutePos(new BlockPos(2, 7, 2));
        BlockPos dropTarget = helper.absolutePos(new BlockPos(3, 2, 2));
        level.setBlockAndUpdate(startFloor, Blocks.STONE.defaultBlockState());

        Vec3 spawn = new Vec3(startFloor.getX() + 0.5, startFloor.getY() + 1.0, startFloor.getZ() + 0.5);
        ServerPlayer[] bot = {null};
        CharacterRuntime[] runtime = {null};
        boolean[] started = {false};
        boolean[] sawPlannedClutch = {false};
        boolean[] sawSneakWhileFalling = {false};
        boolean accepted = FakePlayer.createFake(server, "AMCPSlimeMove", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    fake.setHealth(20.0f);
                    fake.getInventory().clearContent();
                    fake.getInventory().setItem(0, new ItemStack(Items.SLIME_BLOCK, 1));
                    fake.setOnGround(true);
                    AMCP.REGISTRY.bind(fake, "SlimeMoveBot", true);
                    CharacterRuntime rt = AMCP.REGISTRY.primary();
                    runtime[0] = rt;
                    var driver = rt.driver();
                    driver.allowWork(true, false);
                    driver.baritone().settings().allowWaterBucketFall.set(true);
                    driver.baritone().settings().maxFallHeightNoWater.set(3);
                    driver.baritone().settings().maxFallHeightBucket.set(255);
                });
        helper.assertTrue(accepted, "AMCPSlimeMove fake player failed");

        helper.runAfterDelay(5, () -> {
            if (runtime[0] == null) return;
            var driver = runtime[0].driver();
            Intent moveIntent = Intent.command(Intent.Kind.MOVE, "test.slime", 80,
                    Map.of("x", dropTarget.getX(), "y", dropTarget.getY(), "z", dropTarget.getZ(), "radius", 0),
                    "at dropTarget", Long.MAX_VALUE);
            runtime[0].submit(moveIntent);
            driver.baritone().settings().allowWaterBucketFall.set(true);
            driver.baritone().settings().maxFallHeightNoWater.set(3);
            driver.baritone().settings().maxFallHeightBucket.set(255);
            started[0] = true;
        });

        helper.succeedWhen(() -> {
            if (!started[0] || bot[0] == null || runtime[0] == null) {
                helper.fail("waiting for slime clutch setup");
                return;
            }
            var driver = runtime[0].driver();
            runtime[0].tick(level.getGameTime());
            sawPlannedClutch[0] |= driver.isPlannedClutchFall();
            if (!bot[0].onGround() && bot[0].fallDistance >= 2.0f && bot[0].isShiftKeyDown()) {
                sawSneakWhileFalling[0] = true;
            }
            helper.assertTrue(bot[0].isAlive(), "bot died during slime clutch descent");
            helper.assertTrue(
                    bot[0].blockPosition().equals(dropTarget)
                            && bot[0].onGround()
                            && level.getBlockState(dropTarget).isAir()
                            && bot[0].getInventory().countItem(Items.SLIME_BLOCK) == 1,
                    "waiting for slime clutch descent & recovery pos=" + bot[0].blockPosition()
                            + " onGround=" + bot[0].onGround()
                            + " destState=" + level.getBlockState(dropTarget)
                            + " slime=" + bot[0].getInventory().countItem(Items.SLIME_BLOCK)
                            + " path=" + driver.pathingDebug());
            try {
                helper.assertTrue(sawPlannedClutch[0],
                        "expected planned slime clutch fall to activate during descent");
                helper.assertFalse(sawSneakWhileFalling[0],
                        "bot must NOT sneak while falling onto SLIME_BLOCK");
                helper.assertTrue(bot[0].getHealth() >= 19.0f,
                        "slime clutch MovementFall must prevent fall damage, hp=" + bot[0].getHealth());
            } finally {
                runtime[0].stopAll();
                AMCP.REGISTRY.remove(bot[0].getUUID());
            }
        });
    }

    @GameTest(template = "platform", timeoutTicks = 100, batch = "amcp_teardown_support_check")
    public static void teardownAllowsUnderRoofScaffoldButProtectsGravityAndAttachedBlocks(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(2.5, 2.0, 2.5));
        ServerPlayer[] bot = {null};
        boolean accepted = FakePlayer.createFake(server, "AMCPSupport", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(accepted, "AMCPSupport fake player failed");

        helper.runAfterDelay(3, () -> {
            ScaffoldLedger ledger = new ScaffoldLedger();
            BlockPos roofScaffold = helper.absolutePos(new BlockPos(2, 2, 2));
            BlockPos sandScaffold = helper.absolutePos(new BlockPos(4, 2, 2));
            BlockPos torchScaffold = helper.absolutePos(new BlockPos(2, 2, 4));
            BlockPos carpetScaffold = helper.absolutePos(new BlockPos(4, 2, 4));

            level.setBlockAndUpdate(roofScaffold.below(), Blocks.STONE.defaultBlockState());
            level.setBlockAndUpdate(roofScaffold, Blocks.DIRT.defaultBlockState());
            level.setBlockAndUpdate(roofScaffold.above(), Blocks.CHERRY_STAIRS.defaultBlockState());

            level.setBlockAndUpdate(sandScaffold.below(), Blocks.STONE.defaultBlockState());
            level.setBlockAndUpdate(sandScaffold, Blocks.DIRT.defaultBlockState());
            level.setBlockAndUpdate(sandScaffold.above(), Blocks.SAND.defaultBlockState());

            level.setBlockAndUpdate(torchScaffold.below(), Blocks.STONE.defaultBlockState());
            level.setBlockAndUpdate(torchScaffold, Blocks.DIRT.defaultBlockState());
            level.setBlockAndUpdate(torchScaffold.above(), Blocks.TORCH.defaultBlockState());

            level.setBlockAndUpdate(carpetScaffold.below(), Blocks.STONE.defaultBlockState());
            level.setBlockAndUpdate(carpetScaffold, Blocks.DIRT.defaultBlockState());
            level.setBlockAndUpdate(carpetScaffold.above(), Blocks.WHITE_CARPET.defaultBlockState());

            for (BlockPos p : List.of(roofScaffold, sandScaffold, torchScaffold, carpetScaffold)) {
                ledger.record(p, level.getGameTime());
            }

            helper.assertTrue(ledger.canRemove(level, roofScaffold, bot[0]),
                    "scaffold beneath self-supporting CHERRY_STAIRS roof must be removable");
            helper.assertFalse(ledger.canRemove(level, sandScaffold, bot[0]),
                    "scaffold supporting gravity SAND block must remain protected");
            helper.assertFalse(ledger.canRemove(level, torchScaffold, bot[0]),
                    "scaffold supporting floor TORCH must remain protected");
            helper.assertFalse(ledger.canRemove(level, carpetScaffold, bot[0]),
                    "scaffold supporting WHITE_CARPET must remain protected");
            helper.succeed();
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 400, batch = "amcp_move_unoccluded")
    public static void moveActuatorRejectsOccludedRoofArrivalAndRoutesThroughDoor(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        int sx = 5, sy = 4, sz = 5;
        BlockPos origin = helper.absolutePos(new BlockPos(5, 2, 5));
        buildSampleHouseWithExteriorRamp(level, origin, sx, sy, sz);

        // Air cell directly beneath the roof: Euclidean dist from roof spawn (y+4) is 1.5 (< 2.75),
        // but solid CHERRY_STAIRS roof (y+3) separates roof from target.
        BlockPos roofAbove = origin.offset(2, sy - 1, 2);
        BlockPos insideTarget = origin.offset(2, sy - 2, 2);
        Vec3 roofSpawn = new Vec3(roofAbove.getX() + 0.5, roofAbove.getY() + 1.0, roofAbove.getZ() + 0.5);

        ServerPlayer[] bot = {null};
        CharacterRuntime[] runtime = {null};
        IntentResult[] moveAccepted = {null};
        boolean accepted = FakePlayer.createFake(server, "AMCPMoveUnocc", roofSpawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    fake.getInventory().clearContent();
                    fake.setOnGround(true);
                    AMCP.REGISTRY.bind(fake, "MoveUnoccBot", true);
                    runtime[0] = AMCP.REGISTRY.primary();
                    runtime[0].driver().allowWork(true, false);
                });
        helper.assertTrue(accepted, "AMCPMoveUnocc fake player failed");

        helper.runAfterDelay(3, () -> {
            if (runtime[0] == null) return;
            Intent intent = Intent.command(Intent.Kind.MOVE, "mind.goto", 80,
                    Map.of("x", insideTarget.getX(), "y", insideTarget.getY(), "z", insideTarget.getZ(), "radius", 2),
                    "at " + insideTarget.toShortString(), Long.MAX_VALUE);
            moveAccepted[0] = runtime[0].submit(intent);
            helper.assertTrue(moveAccepted[0].isAccepted(), "move intent should be accepted");
        });

        helper.succeedWhen(() -> {
            if (moveAccepted[0] == null || bot[0] == null || runtime[0] == null) {
                helper.fail("waiting for setup");
                return;
            }
            runtime[0].tick(level.getGameTime());
            IntentResult finished = runtime[0].arbiter().resultOf(moveAccepted[0].intentId());
            if (finished == null) {
                helper.fail("waiting for MoveActuator to route off roof pos=" + bot[0].blockPosition()
                        + " path=" + runtime[0].driver().pathingDebug());
                return;
            }
            helper.assertTrue(finished.status() == IntentResult.Status.SUCCEEDED,
                    "MoveActuator should route through door and succeed, got " + finished);
            // Must have descended below the roof level (not stopped while still standing on roof)
            helper.assertTrue(bot[0].blockPosition().getY() < roofAbove.getY(),
                    "bot must NOT declare arrival while still on roof, ended at " + bot[0].blockPosition());
            helper.assertTrue(level.getBlockState(roofAbove).is(Blocks.CHERRY_STAIRS),
                    "roof block must remain intact");
            runtime[0].stopAll();
            AMCP.REGISTRY.remove(bot[0].getUUID());
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 1500, batch = "amcp_under_roof_ground_chest")
    public static void underRoofPrepareRestocksThrowawaysFromGroundChestAndClearsWithPillarCleanup(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        int sx = 5, sy = 10, sz = 5;
        // Elevate house floor 10 blocks above ground walkway so chest sits >20 horizontal & >10 vertical away.
        BlockPos origin = helper.absolutePos(new BlockPos(5, 12, 5));
        for (int cx = origin.getX() - 2; cx <= origin.getX() + 7; cx += 16) {
            for (int cz = origin.getZ() - 2; cz <= origin.getZ() + 28; cz += 16) {
                level.getChunk(new BlockPos(cx, origin.getY(), cz));
            }
        }
        SimpleSchematic schematic = buildSampleHouseWithExteriorRamp(level, origin, sx, sy, sz);

        // Extend stone ledge east from doorway threshold (2..5, 0, -1) and along +Z beside east wall (5..6, 0, -1..5)
        // into unused +Z space (avoiding -Z neighboring test batches).
        for (int x = 3; x <= 6; x++) {
            BlockPos ledge = origin.offset(x, 0, -1);
            level.getChunk(ledge);
            level.setBlockAndUpdate(ledge, Blocks.STONE.defaultBlockState());
            for (int cy = 1; cy <= 4; cy++) {
                level.setBlockAndUpdate(origin.offset(x, cy, -1), Blocks.AIR.defaultBlockState());
            }
        }
        for (int z = 0; z <= 5; z++) {
            for (int x = 5; x <= 6; x++) {
                BlockPos ledge = origin.offset(x, 0, z);
                level.getChunk(ledge);
                level.setBlockAndUpdate(ledge, Blocks.STONE.defaultBlockState());
                for (int cy = 1; cy <= 4; cy++) {
                    level.setBlockAndUpdate(origin.offset(x, cy, z), Blocks.AIR.defaultBlockState());
                }
            }
        }
        // Connect south of house across x=4..6, z=5 at relY=0, then descend 11 steps south (z=6..16, y=-1..-11)
        // to flat stone walkway (z=17..27, y=-11) ending at chest (5, -10, 26).
        level.setBlockAndUpdate(origin.offset(4, 0, 5), Blocks.STONE.defaultBlockState());
        for (int cy = 1; cy <= 4; cy++) {
            level.setBlockAndUpdate(origin.offset(4, cy, 5), Blocks.AIR.defaultBlockState());
        }
        for (int z = 6; z <= 27; z++) {
            int topRelY = z <= 16 ? -(z - 5) : -11;
            for (int x = 4; x <= 6; x++) {
                BlockPos floorPos = origin.offset(x, -11, z);
                level.getChunk(floorPos);
                for (int y = -11; y <= topRelY; y++) {
                    level.setBlockAndUpdate(origin.offset(x, y, z), Blocks.STONE.defaultBlockState());
                }
                for (int cy = topRelY + 1; cy <= 4; cy++) {
                    level.setBlockAndUpdate(origin.offset(x, cy, z), Blocks.AIR.defaultBlockState());
                }
            }
        }
        // Chest containing dirt 24+ blocks away along +Z and 16 blocks below roof spawn (outside old 20x6 scan box).
        BlockPos chestPos = origin.offset(5, -10, 26);
        level.setBlockAndUpdate(chestPos, Blocks.CHEST.defaultBlockState());
        helper.assertTrue(level.getBlockEntity(chestPos) instanceof ChestBlockEntity,
                "ground throwaway chest missing at " + chestPos);
        ChestBlockEntity chestBe = (ChestBlockEntity) level.getBlockEntity(chestPos);
        chestBe.setItem(0, new ItemStack(Items.DIRT, 32));

        BlockPos underRoofThrowaway = origin.offset(2, sy - 2, 2);
        BlockPos roofAboveTarget = origin.offset(2, sy - 1, 2);
        level.setBlockAndUpdate(underRoofThrowaway, Blocks.STONE.defaultBlockState());

        Vec3 roofSpawn = new Vec3(roofAboveTarget.getX() + 0.5, roofAboveTarget.getY() + 1.0, roofAboveTarget.getZ() + 0.5);
        ServerPlayer[] bot = {null};
        CharacterRuntime[] runtime = {null};
        BuildSession[] session = {null};
        BuildResult[] initialDeficit = {null};
        BuildResult[] done = {null};
        int[] elapsed = {0};

        boolean accepted = FakePlayer.createFake(server, "AMCPGroundChest", roofSpawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    fake.getInventory().clearContent();
                    fake.getInventory().setItem(0, new ItemStack(Items.IRON_PICKAXE));
                    fake.getInventory().setItem(12, new ItemStack(Items.WATER_BUCKET));
                    runtime[0] = AMCP.REGISTRY.bind(fake, "GroundChestBot", true);
                    var driver = runtime[0].driver();
                    driver.allowWork(true, true);

                    BuildPlan plan = new BuildPlan("under-roof-ground-chest", origin, schematic,
                            BuildAnalyzer.analyze(schematic),
                            List.of(BuildPlan.Stage.PREPARE, BuildPlan.Stage.LAYERS,
                                    BuildPlan.Stage.VERIFY, BuildPlan.Stage.TEARDOWN));
                    session[0] = new BuildSession(plan, driver.baritone().getBuilderProcess(),
                            level, fake, driver, BuildPlan.Stage.PREPARE, List.of(),
                            "under-roof-ground-chest", "under-roof-ground-chest");
                });
        helper.assertTrue(accepted, "AMCPGroundChest fake player failed");

        helper.onEachTick(() -> {
            if (done[0] != null || session[0] == null || bot[0] == null || runtime[0] == null) return;
            var driver = runtime[0].driver();
            bot[0].gameMode.tick();
            driver.tickMining();
            if (driver.controller() != null) {
                driver.controller().serverTick();
                driver.applyInputs();
            } else {
                driver.tick();
            }
            BuildResult res = session[0].tick();
            elapsed[0]++;
            if (initialDeficit[0] == null) {
                if (res.status() != BuildResult.Status.RUNNING || elapsed[0] >= 700) {
                    initialDeficit[0] = res;
                    helper.assertTrue(res.status() == BuildResult.Status.FAILED,
                            "under-roof PREPARE with 0 throwaways must fail cleanly without auto-raiding chest, got " + res);
                    helper.assertTrue(res.reason() != null && res.reason().contains("NO_THROWAWAY_BLOCKS"),
                            "expected NO_THROWAWAY_BLOCKS deficit reason, got " + res.reason());
                    helper.assertTrue(chestBe.getItem(0).getCount() == 32,
                            "chest dirt must remain untouched before explicit restock, got "
                                    + chestBe.getItem(0).getCount());
                    // Simulate explicit Mind restock of throwaway dirt from chest, then resume clearing.
                    chestBe.removeItem(0, 16);
                    bot[0].getInventory().setItem(2, new ItemStack(Items.DIRT, 16));
                    session[0].restoreSettings();
                    BuildPlan resumedPlan = new BuildPlan("under-roof-ground-chest", origin, schematic,
                            BuildAnalyzer.analyze(schematic),
                            List.of(BuildPlan.Stage.PREPARE, BuildPlan.Stage.LAYERS,
                                    BuildPlan.Stage.VERIFY, BuildPlan.Stage.TEARDOWN));
                    session[0] = new BuildSession(resumedPlan, driver.baritone().getBuilderProcess(),
                            level, bot[0], driver, BuildPlan.Stage.PREPARE, List.of(),
                            "under-roof-ground-chest", "under-roof-ground-chest");
                }
                return;
            }
            if (res.status() != BuildResult.Status.RUNNING || elapsed[0] >= 1450) {
                done[0] = res;
                try {
                    helper.assertTrue(res.status() == BuildResult.Status.SUCCEEDED,
                            "under-roof PREPARE with explicit throwaway dirt should succeed cleanly, got " + res
                                    + " pos=" + bot[0].blockPosition()
                                    + " stage=" + session[0].stage()
                                    + " diag=" + driver.pathingDebug());
                    helper.assertTrue(level.getBlockState(underRoofThrowaway).isAir(),
                            "under-roof stone must be cleared, got " + level.getBlockState(underRoofThrowaway));
                    for (int x = 0; x < sx; x++) {
                        for (int z = 0; z < sz; z++) {
                            BlockPos rp = origin.offset(x, sy - 1, z);
                            helper.assertTrue(level.getBlockState(rp).is(Blocks.CHERRY_STAIRS),
                                    "roof block at " + rp + " must remain intact, got " + level.getBlockState(rp));
                        }
                    }
                    for (int x = 1; x < sx - 1; x++) {
                        for (int z = 1; z < sz - 1; z++) {
                            for (int y = 1; y < sy - 1; y++) {
                                BlockPos ip = origin.offset(x, y, z);
                                helper.assertTrue(level.getBlockState(ip).isAir(),
                                        "no interior throwaway pillar blocks may remain at " + ip
                                                + ", got " + level.getBlockState(ip));
                            }
                        }
                    }
                } finally {
                    level.setBlockAndUpdate(chestPos, Blocks.AIR.defaultBlockState());
                    session[0].restoreSettings();
                    runtime[0].stopAll();
                    AMCP.REGISTRY.remove(bot[0].getUUID());
                }
                helper.succeed();
            }
        });
    }

    @GameTest(template = "platform", timeoutTicks = 450, batch = "amcp_light_restock_partial")
    public static void lightStageAutoRestocksShroomlightAndExitsCleanlyOnMissingCampfire(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        BlockPos origin = helper.absolutePos(new BlockPos(2, 2, 2));
        BlockState[][][] states = new BlockState[5][5][3];
        for (int x = 0; x < 5; x++) {
            for (int z = 0; z < 5; z++) {
                for (int y = 0; y < 3; y++) {
                    states[x][z][y] = (y == 0) ? Blocks.OAK_PLANKS.defaultBlockState() : Blocks.AIR.defaultBlockState();
                    level.setBlockAndUpdate(origin.offset(x, y, z), states[x][z][y]);
                }
            }
        }
        states[1][1][1] = Blocks.SHROOMLIGHT.defaultBlockState();
        states[3][3][1] = Blocks.CAMPFIRE.defaultBlockState();
        BlockPos shroomPos = origin.offset(1, 1, 1);
        BlockPos campfirePos = origin.offset(3, 1, 3);
        SimpleSchematic schematic = new SimpleSchematic(5, 3, 5, states);

        BlockPos chestPos = helper.absolutePos(new BlockPos(1, 2, 1));
        level.setBlockAndUpdate(chestPos, Blocks.CHEST.defaultBlockState());
        ChestBlockEntity chestBe = (ChestBlockEntity) level.getBlockEntity(chestPos);
        helper.assertTrue(chestBe != null, "chest entity missing");
        chestBe.setItem(0, new ItemStack(Items.SHROOMLIGHT, 4));

        Vec3 spawn = new Vec3(origin.getX() + 0.5, origin.getY() + 1.0, origin.getZ() + 0.5);
        ServerPlayer[] bot = {null};
        CharacterRuntime[] runtime = {null};
        BuildSession[] session = {null};
        BuildResult[] firstDeficit = {null};
        BuildResult[] done = {null};
        int[] ticks = {0};

        boolean accepted = FakePlayer.createFake(server, "AMCPLightBot", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    fake.getInventory().clearContent();
                    AMCP.REGISTRY.bind(fake, "LightBot", true);
                    runtime[0] = AMCP.REGISTRY.byBody(fake.getUUID());
                    var driver = runtime[0].driver();
                    driver.allowWork(true, true);
                    BuildPlan plan = new BuildPlan("light-partial-test", origin, schematic,
                            BuildAnalyzer.analyze(schematic),
                            List.of(BuildPlan.Stage.PREPARE, BuildPlan.Stage.LAYERS,
                                    BuildPlan.Stage.LIGHT, BuildPlan.Stage.VERIFY, BuildPlan.Stage.TEARDOWN));
                    session[0] = new BuildSession(plan, driver.baritone().getBuilderProcess(),
                            level, fake, driver, BuildPlan.Stage.LIGHT, List.of(),
                            "light-partial-test", "light-partial-test");
                });
        helper.assertTrue(accepted, "AMCPLightBot fake player failed");

        helper.onEachTick(() -> {
            if (done[0] != null || session[0] == null || bot[0] == null || runtime[0] == null) return;
            var driver = runtime[0].driver();
            bot[0].gameMode.tick();
            driver.tickMining();
            if (driver.controller() != null) {
                driver.controller().serverTick();
                driver.applyInputs();
            } else {
                driver.tick();
            }
            BuildResult res = session[0].tick();
            ticks[0]++;
            if (firstDeficit[0] == null) {
                if (res.status() != BuildResult.Status.RUNNING || ticks[0] >= 100) {
                    firstDeficit[0] = res;
                    helper.assertTrue(res.status() == BuildResult.Status.PARTIAL,
                            "missing light materials must immediately return PARTIAL without auto-raiding chest, got " + res);
                    helper.assertTrue("NEED_LIGHT_MATERIALS".equals(res.reason()),
                            "expected NEED_LIGHT_MATERIALS, got " + res.reason());
                    helper.assertTrue(res.missingMaterials().containsKey("minecraft:shroomlight")
                                    && res.missingMaterials().containsKey("minecraft:campfire"),
                            "expected both shroomlight & campfire missing, got " + res.missingMaterials());
                    helper.assertTrue(chestBe.getItem(0).getCount() == 4,
                            "chest shroomlight must stay untouched: " + chestBe.getItem(0).getCount());
                    // Simulate explicit Mind restock of shroomlight only, then resume Stage.LIGHT.
                    chestBe.removeItem(0, 1);
                    bot[0].getInventory().setItem(0, new ItemStack(Items.SHROOMLIGHT, 1));
                    session[0].restoreSettings();
                    BuildPlan plan = new BuildPlan("light-partial-test", origin, schematic,
                            BuildAnalyzer.analyze(schematic),
                            List.of(BuildPlan.Stage.PREPARE, BuildPlan.Stage.LAYERS,
                                    BuildPlan.Stage.LIGHT, BuildPlan.Stage.VERIFY, BuildPlan.Stage.TEARDOWN));
                    session[0] = new BuildSession(plan, driver.baritone().getBuilderProcess(),
                            level, bot[0], driver, BuildPlan.Stage.LIGHT, List.of(),
                            "light-partial-test", "light-partial-test");
                }
                return;
            }
            if (res.status() != BuildResult.Status.RUNNING || ticks[0] >= 420) {
                done[0] = res;
                try {
                    helper.assertTrue(res.status() == BuildResult.Status.PARTIAL,
                            "missing campfire after shroomlight supply must exit PARTIAL cleanly, got "
                                    + res + " ticks=" + ticks[0]);
                    helper.assertTrue("NEED_LIGHT_MATERIALS".equals(res.reason()),
                            "expected NEED_LIGHT_MATERIALS reason, got " + res.reason());
                    helper.assertTrue(level.getBlockState(shroomPos).is(Blocks.SHROOMLIGHT),
                            "supplied shroomlight must be placed, got "
                                    + level.getBlockState(shroomPos));
                    helper.assertTrue(level.getBlockState(campfirePos).isAir(),
                            "campfire must remain air without campfire item, got "
                                    + level.getBlockState(campfirePos));
                    helper.assertTrue(res.missingMaterials().containsKey("minecraft:campfire"),
                            "missingMaterials must include minecraft:campfire, got " + res.missingMaterials());
                    helper.assertFalse(res.missingMaterials().containsKey("minecraft:shroomlight"),
                            "placed shroomlight must not be reported missing, got " + res.missingMaterials());
                } finally {
                    level.setBlockAndUpdate(chestPos, Blocks.AIR.defaultBlockState());
                    session[0].restoreSettings();
                    runtime[0].stopAll();
                    AMCP.REGISTRY.remove(bot[0].getUUID());
                }
                helper.succeed();
            }
        });
    }

    @GameTest(template = "platform", timeoutTicks = 120, batch = "amcp_light_resume_bill")
    public static void resumeAtLightStageIgnoresStaleStructuralBillAndReportsOnlyLightDeficit(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        java.nio.file.Path dbFile = server.getServerDirectory().resolve("amcp-light-resume-bill.db");
        try {
            java.nio.file.Files.deleteIfExists(dbFile);
        } catch (Exception ignored) {
            // clean slate
        }
        io.github.amcp.memory.MemoryService.open(dbFile);
        BlockPos origin = helper.absolutePos(new BlockPos(2, 2, 2));
        BlockState[][][] states = new BlockState[3][3][2];
        for (int x = 0; x < 3; x++) {
            for (int z = 0; z < 3; z++) {
                states[x][z][0] = Blocks.OAK_PLANKS.defaultBlockState();
                states[x][z][1] = Blocks.AIR.defaultBlockState();
                level.setBlockAndUpdate(origin.offset(x, 0, z), Blocks.OAK_PLANKS.defaultBlockState());
                level.setBlockAndUpdate(origin.offset(x, 1, z), Blocks.AIR.defaultBlockState());
            }
        }
        // BuildPlanMemory resolves against a known schematic ("procedural:cabin"); use cabin with
        // all structural blocks already matching and only the torch missing so resumeStage resolves to LIGHT!
        var shelterResolved = new io.github.amcp.build.SchematicResolver(null).resolve("procedural:cabin");
        helper.assertTrue(shelterResolved.isPresent(), "procedural:cabin missing");
        var shelter = shelterResolved.get().schematic();
        BlockPos torchPos = null;
        for (int y = 0; y < shelter.heightY(); y++) {
            for (int z = 0; z < shelter.lengthZ(); z++) {
                for (int x = 0; x < shelter.widthX(); x++) {
                    BlockState want = shelter.getDirect(x, y, z);
                    BlockPos wp = origin.offset(x, y, z);
                    if (want != null && !want.isAir() && io.github.amcp.build.BuildVerifier.isLight(want)) {
                        level.setBlockAndUpdate(wp, Blocks.AIR.defaultBlockState());
                        torchPos = wp;
                    } else {
                        level.setBlockAndUpdate(wp, want != null ? want : Blocks.AIR.defaultBlockState());
                    }
                }
            }
        }
        helper.assertTrue(torchPos != null, "cabin must have a light block");
        io.github.amcp.memory.MemoryService.store().savePlan(new io.github.amcp.memory.BuildPlanMemory(
                "light-stale-bill", "procedural:cabin", "procedural:cabin",
                origin.getX(), origin.getY(), origin.getZ(),
                io.github.amcp.memory.BuildPlanMemory.serializeProgress(
                        "IN_PROGRESS", "LIGHT", 192, 193, 0,
                        Map.of("minecraft:cherry_slab", 42)),
                "[]", System.currentTimeMillis()));

        ServerPlayer[] bot = {null};
        Vec3 spawn = new Vec3(origin.getX() + 0.5, origin.getY() + 1.0, origin.getZ() + 0.5);
        boolean accepted = FakePlayer.createFake(server, "AMCPLightResume", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    fake.getInventory().clearContent();
                    AMCP.REGISTRY.bind(fake, "LightResumeBot", true);
                });
        helper.assertTrue(accepted, "AMCPLightResume fake player failed");

        helper.runAfterDelay(3, () -> {
            CharacterRuntime rt = AMCP.REGISTRY.byBody(bot[0].getUUID());
            try {
                helper.assertTrue(rt != null, "runtime missing");
                rt.resumeBuild();
                AMCP.REGISTRY.tickServer();
                String status = rt.buildStatus();
                helper.assertTrue(status.contains("NO_MATERIALS"),
                        "expected NO_MATERIALS for missing torch, got: " + status);
                helper.assertTrue(status.contains("torch"),
                        "expected torch in missing materials, got: " + status);
                helper.assertFalse(status.contains("cherry_slab"),
                        "LIGHT resume must ignore stale structural cherry_slab bill, got: " + status);
            } finally {
                if (rt != null) rt.stopAll();
                AMCP.REGISTRY.remove(bot[0].getUUID());
                io.github.amcp.memory.MemoryService.close();
                try {
                    java.nio.file.Files.deleteIfExists(dbFile);
                } catch (Exception ignored) {
                    // cleanup
                }
            }
            helper.succeed();
        });
    }

    @GameTest(template = "platform", timeoutTicks = 120, batch = "amcp_scaffold_recovery")
    public static void refreshAndResumeWithCompletedVolumeAndInteriorScaffoldsEntersTeardown(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        java.nio.file.Path dbFile = server.getServerDirectory().resolve("amcp-scaffold-recovery-test.db");
        try {
            java.nio.file.Files.deleteIfExists(dbFile);
        } catch (Exception ignored) {
            // clean slate
        }
        io.github.amcp.memory.MemoryService.open(dbFile);
        BlockPos origin = helper.absolutePos(new BlockPos(2, 2, 2));
        var cabinResolved = new io.github.amcp.build.SchematicResolver(null).resolve("procedural:cabin");
        helper.assertTrue(cabinResolved.isPresent(), "procedural:cabin missing");
        var cabin = cabinResolved.get().schematic();
        List<io.github.amcp.memory.BuildPlanMemory.Pos> scaffoldSaved = new ArrayList<>();
        for (int y = 0; y < cabin.heightY(); y++) {
            for (int z = 0; z < cabin.lengthZ(); z++) {
                for (int x = 0; x < cabin.widthX(); x++) {
                    BlockState want = cabin.getDirect(x, y, z);
                    BlockPos wp = origin.offset(x, y, z);
                    if (want == null || want.isAir()) {
                        if (scaffoldSaved.size() < 2 && x > 0 && z > 0 && y == 1) {
                            level.setBlockAndUpdate(wp, Blocks.DIRT.defaultBlockState());
                            scaffoldSaved.add(new io.github.amcp.memory.BuildPlanMemory.Pos(
                                    wp.getX(), wp.getY(), wp.getZ()));
                        } else {
                            level.setBlockAndUpdate(wp, Blocks.AIR.defaultBlockState());
                        }
                    } else {
                        level.setBlockAndUpdate(wp, want);
                    }
                }
            }
        }
        helper.assertTrue(scaffoldSaved.size() == 2, "expected 2 interior scaffolds");
        io.github.amcp.memory.MemoryService.store().savePlan(new io.github.amcp.memory.BuildPlanMemory(
                "scaffold-recover-1", "procedural:cabin", "procedural:cabin",
                origin.getX(), origin.getY(), origin.getZ(),
                io.github.amcp.memory.BuildPlanMemory.serializeProgress(
                        "COMPLETED", "LIGHT", 193, 193, 0,
                        Map.of("minecraft:oak_planks", 50)),
                io.github.amcp.memory.BuildPlanMemory.serializeScaffolds(scaffoldSaved),
                System.currentTimeMillis()));

        helper.assertTrue(io.github.amcp.memory.MemoryService.store().activePlan().isPresent(),
                "COMPLETED plan with remaining scaffolds must still appear in activePlan()");

        ServerPlayer[] bot = {null};
        Vec3 spawn = new Vec3(origin.getX() + 0.5, origin.getY() + 1.0, origin.getZ() + 0.5);
        boolean accepted = FakePlayer.createFake(server, "AMCPScaffRec", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    fake.getInventory().clearContent();
                    AMCP.REGISTRY.bind(fake, "ScaffRecBot", true);
                });
        helper.assertTrue(accepted, "AMCPScaffRec fake player failed");

        helper.runAfterDelay(3, () -> {
            CharacterRuntime rt = AMCP.REGISTRY.byBody(bot[0].getUUID());
            try {
                helper.assertTrue(rt != null, "runtime missing");
                String refreshed = rt.refreshBuildProjection();
                helper.assertTrue(refreshed.contains("stage=TEARDOWN") && refreshed.contains("scaffolds=2"),
                        "refresh must route completed volume with live scaffolds to TEARDOWN, got: " + refreshed);
                var updatedPlan = io.github.amcp.memory.MemoryService.store().activePlan();
                helper.assertTrue(updatedPlan.isPresent()
                                && "IN_PROGRESS".equals(updatedPlan.get().progress().status())
                                && "TEARDOWN".equals(updatedPlan.get().progress().stage()),
                        "saved plan must revert to IN_PROGRESS / TEARDOWN while scaffolds remain");

                String resumeReply = rt.resumeBuild();
                AMCP.REGISTRY.tickServer();
                String status = rt.buildStatus();
                helper.assertFalse(status.contains("NO_MATERIALS"),
                        "TEARDOWN resume must not require materials, got: " + status);
                helper.assertTrue(status.contains("TEARDOWN") || resumeReply.contains("TEARDOWN"),
                        "resumeBuild must enter TEARDOWN stage, got status=" + status + " reply=" + resumeReply);
            } finally {
                if (rt != null) rt.stopAll();
                AMCP.REGISTRY.remove(bot[0].getUUID());
                io.github.amcp.memory.MemoryService.close();
                try {
                    java.nio.file.Files.deleteIfExists(dbFile);
                } catch (Exception ignored) {
                    // cleanup
                }
            }
            helper.succeed();
        });
    }

    @GameTest(template = "platform", timeoutTicks = 120, batch = "amcp_light_flush_teardown")
    public static void lightStageFlushesVerifierAndTransitionsToTeardownWithoutLightFailed(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        BlockPos origin = helper.absolutePos(new BlockPos(2, 2, 2));
        BlockState[][][] states = new BlockState[3][3][2];
        for (int x = 0; x < 3; x++) {
            for (int z = 0; z < 3; z++) {
                states[x][z][0] = Blocks.OAK_PLANKS.defaultBlockState();
                states[x][z][1] = Blocks.AIR.defaultBlockState();
                level.setBlockAndUpdate(origin.offset(x, 0, z), Blocks.OAK_PLANKS.defaultBlockState());
                level.setBlockAndUpdate(origin.offset(x, 1, z), Blocks.AIR.defaultBlockState());
            }
        }
        states[1][1][1] = Blocks.TORCH.defaultBlockState();
        BlockPos torchPos = origin.offset(1, 1, 1);
        BlockPos scaffoldPos = origin.offset(0, 1, 0);
        level.setBlockAndUpdate(scaffoldPos, Blocks.DIRT.defaultBlockState());
        var sch = new SimpleSchematic(3, 2, 3, states);
        BuildPlan plan = new BuildPlan("light-flush", origin, sch, BuildAnalyzer.analyze(sch),
                List.of(BuildPlan.Stage.PREPARE, BuildPlan.Stage.SCAFFOLD,
                        BuildPlan.Stage.LAYERS, BuildPlan.Stage.LIGHT,
                        BuildPlan.Stage.VERIFY, BuildPlan.Stage.TEARDOWN));

        ServerPlayer[] bot = {null};
        Vec3 spawn = new Vec3(origin.getX() + 0.5, origin.getY() + 1.0, origin.getZ() + 0.5);
        boolean accepted = FakePlayer.createFake(server, "AMCPLightFlush", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    fake.getInventory().clearContent();
                    fake.getInventory().add(new ItemStack(Items.TORCH, 4));
                    AMCP.REGISTRY.bind(fake, "LightFlushBot", true);
                });
        helper.assertTrue(accepted, "AMCPLightFlush fake player failed");

        helper.runAfterDelay(3, () -> {
            CharacterRuntime rt = AMCP.REGISTRY.byBody(bot[0].getUUID());
            BuildSession session = null;
            try {
                helper.assertTrue(rt != null, "runtime missing");
                var builder = rt.driver().baritone().getBuilderProcess();
                session = new BuildSession(plan, builder, level, bot[0], rt.driver(),
                        BuildPlan.Stage.LIGHT, new ArrayList<>(List.of(scaffoldPos)),
                        "light-flush", "light-flush");
                // Tick once so LIGHT starts BuilderProcess.
                BuildResult r1 = session.tick();
                helper.assertTrue(r1.status() == BuildResult.Status.RUNNING,
                        "expected RUNNING on initial LIGHT tick, got " + r1);

                // Simulate Baritone placing the torch directly in world without calling verifier.markDirty(),
                // then stopping (!builder.isActive()).
                level.setBlockAndUpdate(torchPos, Blocks.TORCH.defaultBlockState());
                builder.onLostControl();

                BuildResult r2 = session.tick();
                helper.assertTrue(r2.status() != BuildResult.Status.FAILED,
                        "LIGHT must flush verifier and not exit LIGHT_FAILED, got " + r2);
                helper.assertTrue(!"LIGHT".equals(session.stage()),
                        "LIGHT must finish when torch is placed, still at " + session.stage());

                String refreshed = session.refreshProjection();
                helper.assertTrue(refreshed.contains("stage=TEARDOWN") && refreshed.contains("scaffolds=1"),
                        "refreshProjection while interior scaffold exists must stay TEARDOWN, got " + refreshed);
            } finally {
                if (session != null) session.restoreSettings();
                if (rt != null) rt.stopAll();
                AMCP.REGISTRY.remove(bot[0].getUUID());
            }
            helper.succeed();
        });
    }

    @GameTest(template = "platform", timeoutTicks = 120, batch = "amcp_global_build_protection")
    public static void completedSchematicBlocksProtectedGloballyAfterBuildEnds(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        BlockPos origin = helper.absolutePos(new BlockPos(2, 2, 2));
        var cabinResolved = new io.github.amcp.build.SchematicResolver(null).resolve("procedural:cabin");
        helper.assertTrue(cabinResolved.isPresent(), "procedural:cabin missing");
        var cabin = cabinResolved.get().schematic();
        BlockPos solidWallPos = null;
        BlockState solidWallState = null;
        BlockPos interiorAirPos = null;
        for (int y = 0; y < cabin.heightY(); y++) {
            for (int z = 0; z < cabin.lengthZ(); z++) {
                for (int x = 0; x < cabin.widthX(); x++) {
                    BlockState want = cabin.getDirect(x, y, z);
                    BlockPos wp = origin.offset(x, y, z);
                    if (want == null || want.isAir()) {
                        if (interiorAirPos == null && x > 0 && z > 0 && y == 1) {
                            interiorAirPos = wp;
                            level.setBlockAndUpdate(wp, Blocks.DIRT.defaultBlockState());
                        } else {
                            level.setBlockAndUpdate(wp, Blocks.AIR.defaultBlockState());
                        }
                    } else {
                        level.setBlockAndUpdate(wp, want);
                        if (solidWallPos == null && y == 1 && want.is(Blocks.OAK_PLANKS)) {
                            solidWallPos = wp;
                            solidWallState = want;
                        }
                    }
                }
            }
        }
        helper.assertTrue(solidWallPos != null && interiorAirPos != null, "cabin must have wall and air positions");
        var vol = BuildAnalyzer.reconcileProjectionVolume(cabin, level, origin);
        helper.assertTrue(vol.isComplete(), "cabin volume must match 100%");

        final BlockPos checkWall = solidWallPos;
        final BlockState checkWallState = solidWallState;
        final BlockPos checkDirt = interiorAirPos;
        ServerPlayer[] bot = {null};
        Vec3 spawn = new Vec3(origin.getX() - 1.5, origin.getY() + 1.0, origin.getZ() + 0.5);
        boolean accepted = FakePlayer.createFake(server, "AMCPGlobalProt", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    AMCP.REGISTRY.bind(fake, "GlobalProtBot", true);
                });
        helper.assertTrue(accepted, "AMCPGlobalProt fake player failed");

        helper.runAfterDelay(2, () -> {
            CharacterRuntime rt = AMCP.REGISTRY.byBody(bot[0].getUUID());
            try {
                helper.assertTrue(rt != null, "runtime missing");
                CalculationContext ctx = new CalculationContext(rt.driver().baritone());
                helper.assertTrue(ctx.isProtected(checkWall.getX(), checkWall.getY(), checkWall.getZ()),
                        "finished building block must remain globally protected without active BuildSession");
                helper.assertTrue(ctx.breakCostMultiplierAt(
                                checkWall.getX(), checkWall.getY(), checkWall.getZ(), checkWallState) >= 1000000.0,
                        "finished building block must carry COST_INF break penalty");
                helper.assertFalse(ctx.isProtected(checkDirt.getX(), checkDirt.getY(), checkDirt.getZ()),
                        "dirt scaffold inside AIR cell must NOT be protected");
            } finally {
                if (rt != null) rt.stopAll();
                AMCP.REGISTRY.remove(bot[0].getUUID());
            }
            helper.succeed();
        });
    }

    @GameTest(template = "platform", timeoutTicks = 40, batch = "amcp_horizontal_teardown_order")
    public static void horizontalTeardownPeelsFarthestFromFootholdFirst(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos origin = helper.absolutePos(new BlockPos(2, 2, 2));
        BlockPos b1 = origin.offset(1, 0, 0);
        BlockPos b2 = origin.offset(2, 0, 0);
        BlockPos b3 = origin.offset(3, 0, 0);
        BlockPos farWall = origin.offset(4, 0, 0);
        level.setBlockAndUpdate(origin.below(), Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(b1.below(), Blocks.AIR.defaultBlockState());
        level.setBlockAndUpdate(b2.below(), Blocks.AIR.defaultBlockState());
        level.setBlockAndUpdate(b3.below(), Blocks.AIR.defaultBlockState());
        level.setBlockAndUpdate(b1, Blocks.DIRT.defaultBlockState());
        level.setBlockAndUpdate(b2, Blocks.DIRT.defaultBlockState());
        level.setBlockAndUpdate(b3, Blocks.DIRT.defaultBlockState());
        level.setBlockAndUpdate(farWall, Blocks.OAK_PLANKS.defaultBlockState());

        ScaffoldLedger ledger = new ScaffoldLedger();
        ledger.restorePlaced(List.of(b1, b2, b3), 0L);
        BlockPos botFeet = origin.above();
        List<BlockPos> order = ledger.teardownOrderForExecution(level, origin, botFeet);
        helper.assertTrue(order.equals(List.of(b3, b2, b1)),
                "horizontal teardown must peel farthest from foothold first (b3, b2, b1), got " + order);
        helper.succeed();
    }

    @GameTest(template = "platform", timeoutTicks = 60, batch = "amcp_shared_chat_isolation")
    public static void sharedPublicChatVisibilityKeepsIsolationAndPreventsBotLoops(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        BlockPos pA = helper.absolutePos(new BlockPos(2, 2, 2));
        BlockPos pB = helper.absolutePos(new BlockPos(5, 2, 2));
        ServerPlayer[] bots = {null, null};
        FakePlayer.createFake(server, "ChatAlpha", Vec3.atBottomCenterOf(pA), Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bots[0] = fake);
        FakePlayer.createFake(server, "ChatBeta", Vec3.atBottomCenterOf(pB), Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bots[1] = fake);
        helper.assertTrue(bots[0] != null && bots[1] != null, "two chat bots failed to spawn");

        helper.runAfterDelay(5, () -> {
            CharacterRuntime rtA = AMCP.REGISTRY.bind(bots[0], "ChatAlpha", false);
            CharacterRuntime rtB = AMCP.REGISTRY.bind(bots[1], "ChatBeta", false);
            try {
                List<CharacterRuntime> one = AMCP.REGISTRY.chatAddressees("ChatAlpha 去砍树", null, false);
                helper.assertTrue(one.size() == 1 && one.get(0) == rtA,
                        "explicit addressee must resolve only ChatAlpha, got " + one);

                List<CharacterRuntime> group = AMCP.REGISTRY.chatAddressees("大家早安", null, false);
                helper.assertTrue(group.contains(rtA) && group.contains(rtB),
                        "group address must resolve both characters");

                List<CharacterRuntime> unaddressedBot = AMCP.REGISTRY.chatAddressees("今天天气不错", bots[0], true);
                helper.assertTrue(unaddressedBot.isEmpty(),
                        "unaddressed bot speech must never wake other bots");

                AmcpChat.record("HostPlayer", "ChatAlpha 帮我看下东边的箱子");
                boolean aHeard = rtA.journal().recent(8).stream()
                        .anyMatch(e -> e.detail().contains("ChatAlpha 帮我看下东边的箱子"));
                boolean bHeard = rtB.journal().recent(8).stream()
                        .anyMatch(e -> e.detail().contains("HostPlayer") && e.detail().contains("ChatAlpha"));
                helper.assertTrue(aHeard && bHeard,
                        "both characters must observe public chat lines in their own isolated journals");

                // Bot speech must allow at most 1 bot-to-bot exchange before blocking ping-pong loops.
                AmcpChat.say(bots[0], "ChatBeta 你好");
                AmcpChat.say(bots[1], "ChatAlpha 你也好");
                AmcpChat.say(bots[0], "ChatBeta 再见");
                // Reached without throwing or recursing infinitely; budget resets on host chat.
                AmcpChat.record("HostPlayer", "好了停止");
            } finally {
                AMCP.REGISTRY.remove(bots[0].getUUID());
                AMCP.REGISTRY.remove(bots[1].getUUID());
            }
            helper.succeed();
        });
    }

    @GameTest(template = "platform", timeoutTicks = 120, batch = "amcp_no_clutch_no_high_fall")
    public static void noClutchItemRefusesHighFallEvenOntoVineOrHoney(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        for (int x = 0; x <= 7; x++) {
            for (int z = 0; z <= 6; z++) {
                helper.setBlock(new BlockPos(x, 1, z), Blocks.STONE);
                for (int y = 2; y <= 14; y++) {
                    helper.setBlock(new BlockPos(x, y, z), Blocks.AIR);
                }
            }
        }
        BlockPos ground = helper.absolutePos(new BlockPos(3, 1, 3));
        level.setBlockAndUpdate(ground.above(6), Blocks.STONE.defaultBlockState());
        BlockPos holeCol = ground.west();

        Vec3 spawn = new Vec3(ground.getX() + 0.5, ground.getY() + 7.0, ground.getZ() + 0.5);
        ServerPlayer[] bot = {null};
        boolean accepted = FakePlayer.createFake(server, "AMCPNoClutchFall", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(accepted, "AMCPNoClutchFall fake player failed");

        helper.runAfterDelay(3, () -> {
            CharacterRuntime rt = AMCP.REGISTRY.bind(bot[0], "NoClutchFallBot", true);
            var driver = rt.driver();
            try {
                bot[0].getInventory().clearContent();
                bot[0].setHealth(20.0f);
                driver.allowWork(true, true);

                var calcStone = new CalculationContext(driver.baritone(), true);
                helper.assertFalse(calcStone.hasFallClutch(), "empty inventory must have NONE clutch");
                helper.assertTrue(calcStone.maxFallHeightNoWater <= 3,
                        "maxFallHeightNoWater without clutch must be <= 3, got " + calcStone.maxFallHeightNoWater);
                MutableMoveResult stoneFall = new MutableMoveResult();
                boolean plannedStone = MovementDescend.dynamicFallCost(calcStone,
                        ground.getX(), ground.getY() + 7, ground.getZ(),
                        holeCol.getX(), holeCol.getZ(), 0.0, Blocks.AIR.defaultBlockState(), stoneFall);
                helper.assertFalse(plannedStone, "6-block stone fall without clutch must return false");
                helper.assertTrue(stoneFall.cost >= 1000000.0,
                        "6-block stone fall without clutch must stay >= 1000000, got " + stoneFall.cost);

                // Hanging vine in open drop column must NOT authorize an unprotected fall > 3 blocks
                level.setBlockAndUpdate(holeCol.above(1), Blocks.VINE.defaultBlockState());
                var calcVine = new CalculationContext(driver.baritone(), true);
                MutableMoveResult vineFall = new MutableMoveResult();
                boolean plannedVine = MovementDescend.dynamicFallCost(calcVine,
                        ground.getX(), ground.getY() + 7, ground.getZ(),
                        holeCol.getX(), holeCol.getZ(), 0.0, Blocks.AIR.defaultBlockState(), vineFall);
                helper.assertFalse(plannedVine, "high fall onto vine without clutch must return false");
                helper.assertTrue(vineFall.cost >= 1000000.0,
                        "high fall onto vine without clutch must stay >= 1000000, got " + vineFall.cost);
                level.setBlockAndUpdate(holeCol.above(1), Blocks.AIR.defaultBlockState());

                // Existing world HONEY_BLOCK / HAY_BLOCK must NOT allow high falls when carrying no clutch item
                for (var block : new net.minecraft.world.level.block.Block[]{Blocks.HONEY_BLOCK, Blocks.HAY_BLOCK}) {
                    level.setBlockAndUpdate(holeCol, block.defaultBlockState());
                    var calcCushion = new CalculationContext(driver.baritone(), true);
                    MutableMoveResult cushionFall = new MutableMoveResult();
                    boolean plannedCushion = MovementDescend.dynamicFallCost(calcCushion,
                            ground.getX(), ground.getY() + 7, ground.getZ(),
                            holeCol.getX(), holeCol.getZ(), 0.0, Blocks.AIR.defaultBlockState(), cushionFall);
                    helper.assertFalse(plannedCushion, "high fall onto " + block + " without clutch must return false");
                    helper.assertTrue(cushionFall.cost >= 1000000.0,
                            "high fall onto " + block + " without clutch must stay >= 1000000, got " + cushionFall.cost);
                }
                level.setBlockAndUpdate(holeCol, Blocks.STONE.defaultBlockState());

                // Hanging cave vine in mid-air must NOT be climbed via MovementPillar
                BlockPos caveVinePos = helper.absolutePos(new BlockPos(5, 3, 3));
                level.setBlockAndUpdate(caveVinePos, Blocks.CAVE_VINES_PLANT.defaultBlockState());
                level.setBlockAndUpdate(caveVinePos.above(), Blocks.CAVE_VINES_PLANT.defaultBlockState());
                var calcCaveVine = new CalculationContext(driver.baritone(), true);
                MutableMoveResult caveVineClimb = new MutableMoveResult();
                MovementPillar.cost(calcCaveVine, caveVinePos.getX(), caveVinePos.getY(), caveVinePos.getZ(), caveVineClimb);
                helper.assertTrue(caveVineClimb.cost >= 1000000.0,
                        "hanging cave vine must refuse MovementPillar climb, got cost=" + caveVineClimb.cost);

                // Even after allowFollowFall(5), empty inventory must keep maxFallHeightNoWater <= 3
                driver.allowFollowFall(5);
                var calcFollow = new CalculationContext(driver.baritone(), true);
                helper.assertTrue(calcFollow.maxFallHeightNoWater <= 3,
                        "allowFollowFall(5) without clutch item must clamp maxFallHeightNoWater <= 3, got "
                                + calcFollow.maxFallHeightNoWater);
                MutableMoveResult followFall = new MutableMoveResult();
                boolean plannedFollow = MovementDescend.dynamicFallCost(calcFollow,
                        ground.getX(), ground.getY() + 7, ground.getZ(),
                        holeCol.getX(), holeCol.getZ(), 0.0, Blocks.AIR.defaultBlockState(), followFall);
                helper.assertFalse(plannedFollow, "follow without clutch item must still refuse 6-block drop");
                helper.assertTrue(followFall.cost >= 1000000.0,
                        "follow without clutch item must keep 6-block drop cost >= 1000000, got " + followFall.cost);
            } finally {
                driver.restoreFollowFall();
                rt.stopAll();
                AMCP.REGISTRY.remove(bot[0].getUUID());
            }
            helper.succeed();
        });
    }
}
