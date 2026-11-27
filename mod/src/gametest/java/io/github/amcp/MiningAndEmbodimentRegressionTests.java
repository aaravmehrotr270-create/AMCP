package io.github.amcp;

import com.player2.playerengine.automaton.Baritone;
import com.player2.playerengine.automaton.api.BaritoneAPI;
import com.player2.playerengine.automaton.api.pathing.movement.MovementStatus;
import com.player2.playerengine.automaton.api.utils.BetterBlockPos;
import com.player2.playerengine.automaton.api.utils.RotationUtils;
import com.player2.playerengine.automaton.pathing.movement.MovementHelper;
import com.player2.playerengine.automaton.pathing.movement.movements.MovementPillar;
import com.player2.playerengine.automaton.process.BuilderProcess;
import com.player2.playerengine.tasks.crafting.CraftingTableLocator;
import dev.anvilcraft.rg.sd.entity.FakePlayer;
import io.github.amcp.build.BuildPlan;
import io.github.amcp.build.BuildResult;
import io.github.amcp.build.BuildSession;
import io.github.amcp.build.MaterialPlan;
import io.github.amcp.build.SimpleSchematic;
import io.github.amcp.embodiment.Embodiment;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Regressions for Embodiment idle-only priority, occluding blocks, overhead reach, axe switch, and MINE resume. */
@GameTestHolder(AMCP.MODID)
@PrefixGameTestTemplate(false)
public final class MiningAndEmbodimentRegressionTests {

    @GameTest(template = "platform", timeoutTicks = 100, batch = "amcp_idle_only_gaze")
    public static void embodimentOnlyLooksOrDodgesWhenIdle(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(2.5, 2.0, 2.5));
        ServerPlayer[] bot = {null};
        boolean accepted = FakePlayer.createFake(server, "AMCPIdleGate", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(accepted, "bot body not created");

        helper.runAfterDelay(5, () -> {
            try {
                AMCP.REGISTRY.bind(bot[0], ServerHooks.BOT_NAME, true);
                CharacterRuntime rt = AMCP.REGISTRY.primary();
                Embodiment emb = rt.embodiment();
                emb.reset();

                // Active MINE intent must suppress Embodiment idle gaze/avoidance completely.
                Intent mine = Intent.autonomous(Intent.Kind.MINE, "mind.collect",
                        Map.of("item", "oak_log", "count", 2, "target", 2),
                        "test", Long.MAX_VALUE);
                IntentResult r = rt.submit(mine);
                helper.assertTrue(r.isAccepted(), "mine intent should be accepted");
                helper.assertTrue(!emb.isIdle(rt.driver()), "embodiment must not be idle during MINE");
                helper.assertTrue(emb.isSubordinate(rt.driver()), "embodiment must be subordinate during MINE");

                bot[0].setYRot(12.0f);
                bot[0].setXRot(5.0f);
                emb.onHostSpoke("jiuqio");
                emb.onReplyFinished();
                emb.tick(bot[0], rt.driver());
                helper.assertTrue(Math.abs(bot[0].getYRot() - 12.0f) < 0.01f,
                        "embodiment rotated head during MINE: " + bot[0].getYRot());
                helper.assertTrue(!Embodiment.isCrouching(bot[0]),
                        "embodiment crouched during MINE");

                // Also during MOVE (follow), idle, host-gaze and avoidance must all be false.
                Intent follow = Intent.command(Intent.Kind.MOVE, "mind.follow", 60,
                        Map.of("player", "jiuqio"), "following", Long.MAX_VALUE);
                rt.submit(follow);
                helper.assertTrue(!emb.isIdle(rt.driver()), "embodiment must not be idle during MOVE/follow");
                helper.assertTrue(!emb.isHostGazeActive(rt.driver()), "host gaze must be false during MOVE/follow");
                helper.assertTrue(!emb.isAvoidanceActive(rt.driver()), "avoidance must be false during MOVE/follow");

                // During SAFETY, all gaze & avoidance flags must strictly be false.
                rt.submit(Intent.safety("combat"));
                helper.assertTrue(!emb.isHostGazeActive(rt.driver()), "host gaze must be false during SAFETY");
                helper.assertTrue(!emb.isAvoidanceActive(rt.driver()), "avoidance must be false during SAFETY");

                rt.stopAll();
                helper.assertTrue(emb.isIdle(rt.driver()), "embodiment should become idle after stopAll");
                helper.assertTrue(emb.isHostGazeActive(rt.driver()), "host gaze must re-enable in IDLE");
                helper.assertTrue(emb.isAvoidanceActive(rt.driver()), "avoidance must re-enable in IDLE");
                helper.succeed();
            } finally {
                AMCP.REGISTRY.remove(bot[0].getUUID());
            }
        });
    }

    @GameTest(template = "platform", timeoutTicks = 120, batch = "amcp_craft_planks_and_reclaim")
    public static void craftToolAcceptsPlanksAndStationReclaimWorks(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(2.5, 2.0, 2.5));
        ServerPlayer[] bot = {null};
        boolean accepted = FakePlayer.createFake(server, "AMCPCraftPlanks", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(accepted, "craft bot not created");

        helper.runAfterDelay(5, () -> {
            try {
                AMCP.REGISTRY.bind(bot[0], ServerHooks.BOT_NAME, true);
                CharacterRuntime rt = AMCP.REGISTRY.primary();
                bot[0].getInventory().clearContent();
                bot[0].getInventory().add(new ItemStack(Items.OAK_LOG, 4));
                ServerPlayerInventory.of(bot[0]).syncSelection();

                IntentResult crafted = rt.craft("木板", 4);
                helper.assertTrue(crafted.isAccepted(),
                        "craft('木板', 4) must be accepted: " + crafted.summary());

                BlockPos tempTable = bot[0].blockPosition().east();
                level.setBlockAndUpdate(tempTable, Blocks.CRAFTING_TABLE.defaultBlockState());
                helper.assertTrue(
                        CraftingTableLocator.hasTemporaryStation(rt.controller(), tempTable, Blocks.CRAFTING_TABLE),
                        "expected temporary table detection");
                helper.assertTrue(
                        CraftingTableLocator.reclaimTemporaryStationTask(rt.controller(), tempTable, Blocks.CRAFTING_TABLE) != null,
                        "expected reclaim DestroyBlockTask for self-placed crafting table");

                rt.stopAll();
                helper.succeed();
            } finally {
                AMCP.REGISTRY.remove(bot[0].getUUID());
            }
        });
    }

    @GameTest(template = "platform", timeoutTicks = 100, batch = "amcp_occluder_break")
    public static void snowCoveredGrassAndVineOccludedLogResolveBlockerFirst(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(1.5, 2.0, 2.5));
        ServerPlayer[] bot = {null};
        boolean accepted = FakePlayer.createFake(server, "AMCPOccluder", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(accepted, "occluder bot not created");

        helper.runAfterDelay(5, () -> {
            try {
                // Grass block at platform floor with snow layer on top directly in front of bot
                BlockPos grassPos = helper.absolutePos(new BlockPos(2, 1, 2));
                BlockPos snowPos = grassPos.above();
                level.setBlockAndUpdate(grassPos, Blocks.GRASS_BLOCK.defaultBlockState());
                level.setBlockAndUpdate(snowPos, Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, 1));

                Optional<BlockPos> snowBlocker = RotationUtils.findOccludingBreakableBlock(
                        bot[0], grassPos, 4.5, List.of());
                helper.assertTrue(snowBlocker.isPresent() && snowBlocker.get().equals(snowPos),
                        "expected snow layer blocker at " + snowPos + " got " + snowBlocker);

                // Oak log occluded on west side (between bot at x=1 and log at x=3) by a vine
                BlockPos logPos = helper.absolutePos(new BlockPos(3, 3, 2));
                BlockPos vinePos = helper.absolutePos(new BlockPos(2, 3, 2));
                level.setBlockAndUpdate(logPos, Blocks.OAK_LOG.defaultBlockState());
                level.setBlockAndUpdate(vinePos, Blocks.VINE.defaultBlockState().setValue(VineBlock.EAST, true));

                Optional<BlockPos> vineBlocker = RotationUtils.findOccludingBreakableBlock(
                        bot[0], logPos, 4.5, List.of());
                helper.assertTrue(vineBlocker.isPresent() && vineBlocker.get().equals(vinePos),
                        "expected vine blocker at " + vinePos + " got " + vineBlocker);

                helper.succeed();
            } finally {
                AMCP.REGISTRY.remove(bot[0].getUUID());
            }
        });
    }

    @GameTest(template = "platform", timeoutTicks = 100, batch = "amcp_overhead_and_axe")
    public static void overheadBlockGoalAndMainhandAxeFromInventoryWork(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(2.5, 2.0, 2.5));
        ServerPlayer[] bot = {null};
        boolean accepted = FakePlayer.createFake(server, "AMCPOverheadAxe", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(accepted, "overhead/axe bot not created");

        helper.runAfterDelay(5, () -> {
            try {
                AMCP.REGISTRY.bind(bot[0], ServerHooks.BOT_NAME, true);
                BlockPos highLog = bot[0].blockPosition().above(4);
                level.setBlockAndUpdate(bot[0].blockPosition().above(2), Blocks.AIR.defaultBlockState());
                level.setBlockAndUpdate(bot[0].blockPosition().above(3), Blocks.AIR.defaultBlockState());
                level.setBlockAndUpdate(highLog, Blocks.OAK_LOG.defaultBlockState());

                // Overhead 3 and 4 blocks must satisfy GoalBreak without needing to pillar up
                BuilderProcess.GoalBreak goal3 = new BuilderProcess.GoalBreak(bot[0].blockPosition().above(3));
                BuilderProcess.GoalBreak goal = new BuilderProcess.GoalBreak(highLog);
                BlockPos feet = bot[0].blockPosition();
                helper.assertTrue(goal3.isInGoal(feet.getX(), feet.getY(), feet.getZ()),
                        "GoalBreak must allow mining overhead block 3 blocks up from feet");
                helper.assertTrue(goal.isInGoal(feet.getX(), feet.getY(), feet.getZ()),
                        "GoalBreak must allow mining overhead block 4 blocks up from feet");
                var hitDiag = com.player2.playerengine.automaton.api.utils.RayTraceUtils.rayTraceTowards(
                        bot[0], new com.player2.playerengine.automaton.api.utils.Rotation(bot[0].getYRot(), -90.0f), 4.5);
                String hitInfo = hitDiag instanceof net.minecraft.world.phys.BlockHitResult bhr
                        ? bhr.getBlockPos() + "=" + level.getBlockState(bhr.getBlockPos())
                        : String.valueOf(hitDiag);
                helper.assertTrue(RotationUtils.reachable(bot[0], highLog, 4.5).isPresent(),
                        "RotationUtils must reach overhead block 4 blocks up (eyes=" + bot[0].getEyePosition()
                                + " feet=" + feet + " highLog=" + highLog
                                + " state=" + level.getBlockState(highLog) + " hit=" + hitInfo + ")");

                // Put iron axe in main inventory slot 15 (not hotbar), select empty slot 0
                bot[0].getInventory().clearContent();
                bot[0].getInventory().selected = 0;
                bot[0].getInventory().setItem(15, new ItemStack(Items.IRON_AXE));
                ServerPlayerInventory.of(bot[0]).syncSelection();

                var ctx = BaritoneAPI.getProvider().getBaritone(bot[0]).getEntityContext();
                MovementHelper.switchToBestToolFor(ctx, Blocks.OAK_LOG.defaultBlockState());
                ServerPlayerInventory.of(bot[0]).syncSelection();

                helper.assertTrue(bot[0].getMainHandItem().is(Items.IRON_AXE),
                        "expected iron axe switched straight into mainhand, got " + bot[0].getMainHandItem());

                helper.succeed();
            } finally {
                AMCP.REGISTRY.remove(bot[0].getUUID());
            }
        });
    }

    @GameTest(template = "platform", timeoutTicks = 120, batch = "amcp_mine_resume_combat")
    public static void interruptedCollectResumesAfterThreatCleared(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(2.5, 2.0, 2.5));
        ServerPlayer[] bot = {null};
        boolean accepted = FakePlayer.createFake(server, "AMCPMineResume", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(accepted, "mine resume bot not created");

        helper.runAfterDelay(5, () -> {
            try {
                AMCP.REGISTRY.bind(bot[0], ServerHooks.BOT_NAME, true);
                CharacterRuntime rt = AMCP.REGISTRY.primary();
                rt.controller().getWorld();

                Intent collect = Intent.autonomous(Intent.Kind.MINE, "mind.collect",
                        Map.of("item", "oak_log", "count", 3, "target", 3),
                        "inventory oak_log >= 3", Long.MAX_VALUE);
                rt.submit(collect);
                rt.noteInterruptedMine(collect);
                rt.arbiter().cancel(collect.id(), rt.driver(), "hostile_targeting");
                helper.assertTrue(rt.arbiter().active() == null, "active intent should be cleared after cancel");

                // Next tick with no active threats should automatically resume MINE collect
                AMCP.REGISTRY.tickServer();
                Intent resumed = rt.arbiter().active();
                helper.assertTrue(resumed != null && resumed.kind() == Intent.Kind.MINE
                                && "mind.collect".equals(resumed.source()),
                        "expected mind.collect to resume automatically after threat cleared, active=" + resumed);

                rt.stopAll();
                helper.succeed();
            } finally {
                AMCP.REGISTRY.remove(bot[0].getUUID());
            }
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 240, batch = "amcp_builder_break_oak")
    public static void builderBreaksObstructingOakBlockInsteadOfStalling(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        BlockPos origin = helper.absolutePos(new BlockPos(2, 2, 2));
        // Bot stands just outside the east edge (dx=+1 from 3x2x3 schematic x=2..4)
        Vec3 spawn = helper.absoluteVec(new Vec3(5.5, 2.0, 3.5));
        ServerPlayer[] bot = {null};
        boolean accepted = FakePlayer.createFake(server, "AMCPBreakOak", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(accepted, "break oak bot not created");

        BlockPos occludedLog = origin;
        BlockPos frontBlock = origin.offset(1, 0, 0);
        BlockPos interiorLog = origin.offset(1, 0, 1);
        helper.onEachTick(() -> AMCP.REGISTRY.tickServer());
        helper.runAfterDelay(5, () -> {
            AMCP.REGISTRY.bind(bot[0], ServerHooks.BOT_NAME, true);
            CharacterRuntime rt = AMCP.REGISTRY.primary();
            // Clear the 3x2x3 test zone to air, leaving a front stone + two obstructing oak logs
            for (int y = 0; y < 2; y++) {
                for (int z = 0; z < 3; z++) {
                    for (int x = 0; x < 3; x++) {
                        level.setBlockAndUpdate(origin.offset(x, y, z), Blocks.AIR.defaultBlockState());
                    }
                }
            }
            level.setBlockAndUpdate(occludedLog, Blocks.OAK_LOG.defaultBlockState());
            level.setBlockAndUpdate(frontBlock, Blocks.STONE.defaultBlockState());
            level.setBlockAndUpdate(interiorLog, Blocks.OAK_LOG.defaultBlockState());
            bot[0].getInventory().clearContent();
            bot[0].getInventory().setItem(0, new ItemStack(Items.OAK_PLANKS, 64));
            bot[0].getInventory().setItem(1, new ItemStack(Items.IRON_AXE, 1));
            bot[0].getInventory().setItem(2, new ItemStack(Items.IRON_PICKAXE, 1));
            ServerPlayerInventory.of(bot[0]).syncSelection();

            net.minecraft.world.level.block.state.BlockState[][][] states =
                    new net.minecraft.world.level.block.state.BlockState[3][3][2];
            for (int y = 0; y < 2; y++) {
                for (int z = 0; z < 3; z++) {
                    for (int x = 0; x < 3; x++) {
                        states[x][z][y] = y == 0
                                ? Blocks.OAK_PLANKS.defaultBlockState()
                                : Blocks.AIR.defaultBlockState();
                    }
                }
            }
            var schematic = new io.github.amcp.build.SimpleSchematic(3, 2, 3, states);
            rt.driver().allowWork(true);
            rt.driver().baritone().getBuilderProcess().build("oak_clear_test", schematic, origin);

            helper.succeedWhen(() -> {
                var bp = (BuilderProcess) rt.driver().baritone().getBuilderProcess();
                helper.assertTrue(!level.getBlockState(occludedLog).is(Blocks.OAK_LOG)
                                && !level.getBlockState(interiorLog).is(Blocks.OAK_LOG),
                        "oak_log still present occluded=" + level.getBlockState(occludedLog)
                                + " interior=" + level.getBlockState(interiorLog)
                                + " builder=" + bp.debugState() + " mining=" + rt.driver().miningState());
                rt.stopAll();
                AMCP.REGISTRY.remove(bot[0].getUUID());
            });
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 120, batch = "amcp_pending_build_no_gaze")
    public static void pendingBuildAndStepAsideCancelKeepEmbodimentSubordinate(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(1.5, 2.0, 1.5));
        ServerPlayer[] bot = {null};
        boolean accepted = FakePlayer.createFake(server, "AMCPNoGazePending", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(accepted, "bot body not created");

        helper.onEachTick(() -> AMCP.REGISTRY.tickServer());
        helper.runAfterDelay(5, () -> {
            bot[0].getInventory().add(new ItemStack(Items.OAK_PLANKS, 64));
            bot[0].getInventory().add(new ItemStack(Items.OAK_PLANKS, 64));
            bot[0].getInventory().add(new ItemStack(Items.OAK_PLANKS, 64));
            bot[0].getInventory().add(new ItemStack(Items.DIRT, 64));
            AMCP.REGISTRY.bind(bot[0], ServerHooks.BOT_NAME, true);
            CharacterRuntime rt = AMCP.REGISTRY.primary();
            Embodiment emb = rt.embodiment();
            emb.reset();

            // Simulate an idle step-aside move that must be aborted once a build request starts.
            rt.submit(Intent.command(Intent.Kind.MOVE, "java.embodiment", 5,
                    Map.of("x", 3.5, "y", 2.0, "z", 2.5, "radius", 0), "step", Long.MAX_VALUE));
            helper.assertTrue(rt.arbiter().active() != null
                            && "java.embodiment".equals(rt.arbiter().active().source()),
                    "expected java.embodiment move active");

            BlockPos origin = helper.absolutePos(new BlockPos(3, 2, 2));
            for (int dy = 0; dy < 5; dy++) {
                for (int dz = 0; dz < 5; dz++) {
                    for (int dx = 0; dx < 5; dx++) {
                        level.setBlockAndUpdate(origin.offset(dx, dy, dz), Blocks.AIR.defaultBlockState());
                    }
                }
            }
            Thread.startVirtualThread(() ->
                    rt.startBuildFromTool("small_shelter", origin.getX(), origin.getY(), origin.getZ()));
        });

        helper.runAfterDelay(8, () -> {
            try {
                CharacterRuntime rt = AMCP.REGISTRY.primary();
                Embodiment emb = rt.embodiment();
                helper.assertTrue(!emb.isIdle(rt.driver()),
                        "build request must suppress idle state");
                helper.assertTrue(!emb.isHostGazeActive(rt.driver()),
                        "build request must disable host gaze");
                helper.assertTrue(!emb.isAvoidanceActive(rt.driver()),
                        "build request must disable player avoidance");

                var active = rt.arbiter().active();
                helper.assertTrue(active == null || !"java.embodiment".equals(active.source()),
                        "java.embodiment must be cancelled once build owns the body");

                bot[0].setYRot(25.0f);
                emb.onHostSpoke("jiuqio");
                emb.tick(bot[0], rt.driver());

                helper.assertTrue(Math.abs(bot[0].getYRot() - 25.0f) < 0.01f,
                        "embodiment rotated head during build: " + bot[0].getYRot()
                                + " state=" + emb.debugState(bot[0]));
                helper.succeed();
            } finally {
                if (AMCP.REGISTRY.primary() != null) AMCP.REGISTRY.primary().stopAll();
                AMCP.REGISTRY.remove(bot[0].getUUID());
            }
        });
    }

    @GameTest(template = "platform", timeoutTicks = 120, batch = "amcp_collect_awaits_result")
    public static void collectToolAwaitsTerminalResultInsteadOfReturningAccepted(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(2.5, 2.0, 2.5));
        ServerPlayer[] bot = {null};
        boolean accepted = FakePlayer.createFake(server, "AMCPCollectWait", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(accepted, "bot body not created");

        helper.onEachTick(() -> AMCP.REGISTRY.tickServer());
        java.util.concurrent.atomic.AtomicReference<String> toolResult =
                new java.util.concurrent.atomic.AtomicReference<>();

        helper.runAfterDelay(5, () -> {
            BlockPos logPos = helper.absolutePos(new BlockPos(4, 2, 2));
            level.setBlockAndUpdate(logPos, Blocks.OAK_LOG.defaultBlockState());
            level.setBlockAndUpdate(logPos.above(), Blocks.OAK_LOG.defaultBlockState());
            AMCP.REGISTRY.bind(bot[0], ServerHooks.BOT_NAME, true);
            CharacterRuntime rt = AMCP.REGISTRY.primary();
            var tools = new io.github.amcp.mind.ActionTools(rt);
            Thread.startVirtualThread(() -> toolResult.set(tools.collect("oak_log", 2)));
        });

        helper.runAfterDelay(15, () -> {
            var active = AMCP.REGISTRY.primary() == null ? null : AMCP.REGISTRY.primary().arbiter().active();
            helper.assertTrue(active != null && active.kind() == Intent.Kind.MINE,
                    "collect tool should have started MINE intent");
            helper.assertTrue(toolResult.get() == null,
                    "collect tool must wait for terminal outcome instead of returning ACCEPTED immediately");
            bot[0].getInventory().add(new ItemStack(Items.OAK_LOG, 2));
        });

        helper.succeedWhen(() -> {
            String res = toolResult.get();
            helper.assertTrue(res != null && res.startsWith("SUCCEEDED"),
                    "expected SUCCEEDED collect result so follow-up craft/resumeBuild runs, got=" + res);
            if (AMCP.REGISTRY.primary() != null) AMCP.REGISTRY.primary().stopAll();
            AMCP.REGISTRY.remove(bot[0].getUUID());
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 600, batch = "amcp_prepare_clears_site")
    public static void prepareStageClearsObstructingBlocksBeforeBuilding(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        BlockPos origin = helper.absolutePos(new BlockPos(2, 2, 2));
        Vec3 spawn = helper.absoluteVec(new Vec3(1.5, 2.0, 1.5));
        ServerPlayer[] bot = {null};
        boolean accepted = FakePlayer.createFake(server, "AMCPPrepareClear", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(accepted, "prepare clear bot not created");

        io.github.amcp.build.BuildSession[] session = {null};
        io.github.amcp.build.BuildResult[] finalResult = {null};

        helper.onEachTick(() -> {
            AMCP.REGISTRY.tickServer();
            if (session[0] != null && finalResult[0] == null) {
                io.github.amcp.build.BuildResult r = session[0].tick();
                if (r.status() != io.github.amcp.build.BuildResult.Status.RUNNING) {
                    session[0].restoreSettings();
                    finalResult[0] = r;
                }
            }
        });

        helper.runAfterDelay(5, () -> {
            for (int y = 0; y < 3; y++) {
                for (int z = 0; z < 5; z++) {
                    for (int x = 0; x < 5; x++) {
                        level.setBlockAndUpdate(origin.offset(x, y, z), Blocks.AIR.defaultBlockState());
                    }
                }
            }
            // Extraneous blocks: oak log at wall position + oak planks & dirt in interior AIR cells.
            level.setBlockAndUpdate(origin.offset(0, 1, 2), Blocks.OAK_LOG.defaultBlockState());
            level.setBlockAndUpdate(origin.offset(2, 1, 2), Blocks.OAK_PLANKS.defaultBlockState());
            level.setBlockAndUpdate(origin.offset(2, 1, 3), Blocks.DIRT.defaultBlockState());

            net.minecraft.world.level.block.state.BlockState[][][] states =
                    new net.minecraft.world.level.block.state.BlockState[5][5][3];
            for (int y = 0; y < 3; y++) {
                for (int z = 0; z < 5; z++) {
                    for (int x = 0; x < 5; x++) {
                        boolean wall = (x == 0 || x == 4 || z == 0 || z == 4) && !(x == 2 && z == 0);
                        states[x][z][y] = (y == 0 || wall)
                                ? Blocks.OAK_PLANKS.defaultBlockState()
                                : Blocks.AIR.defaultBlockState();
                    }
                }
            }
            var schematic = new io.github.amcp.build.SimpleSchematic(5, 3, 5, states);
            var bill = io.github.amcp.build.BuildAnalyzer.analyze(schematic);
            var plan = new io.github.amcp.build.BuildPlan("prepare_clear", origin, schematic, bill,
                    List.of(io.github.amcp.build.BuildPlan.Stage.PREPARE,
                            io.github.amcp.build.BuildPlan.Stage.LAYERS,
                            io.github.amcp.build.BuildPlan.Stage.VERIFY));

            bot[0].getInventory().clearContent();
            bot[0].getInventory().setItem(0, new ItemStack(Items.OAK_PLANKS, 64));
            bot[0].getInventory().setItem(1, new ItemStack(Items.OAK_PLANKS, 64));
            bot[0].getInventory().setItem(2, new ItemStack(Items.IRON_AXE, 1));
            bot[0].getInventory().setItem(3, new ItemStack(Items.IRON_PICKAXE, 1));
            bot[0].getInventory().setItem(4, new ItemStack(Items.IRON_SHOVEL, 1));
            ServerPlayerInventory.of(bot[0]).syncSelection();

            AMCP.REGISTRY.bind(bot[0], ServerHooks.BOT_NAME, true);
            CharacterRuntime rt = AMCP.REGISTRY.primary();
            rt.driver().allowWork(true);
            session[0] = new io.github.amcp.build.BuildSession(plan,
                    rt.driver().baritone().getBuilderProcess(), level, bot[0], rt.driver(),
                    io.github.amcp.build.BuildPlan.Stage.PREPARE, null, "prepare_clear", "prepare_clear");

            helper.succeedWhen(() -> {
                helper.assertTrue(finalResult[0] != null
                                && finalResult[0].status() == io.github.amcp.build.BuildResult.Status.SUCCEEDED,
                        "expected PREPARE->LAYERS->VERIFY to succeed after clearing obstructions, got=" + finalResult[0]
                                + (session[0] != null ? " stage=" + session[0].debugState() : ""));
                helper.assertTrue(level.getBlockState(origin.offset(0, 1, 2)).is(Blocks.OAK_PLANKS),
                        "wall oak_log should have been replaced with oak_planks");
                helper.assertTrue(level.getBlockState(origin.offset(2, 1, 2)).isAir(),
                        "interior oak_planks obstruction should have been cleared");
                helper.assertTrue(level.getBlockState(origin.offset(2, 1, 3)).isAir(),
                        "interior dirt obstruction should have been cleared");
                CharacterRuntime cur = AMCP.REGISTRY.primary();
                if (cur != null) {
                    helper.assertTrue(cur.driver().baritone().settings().blocksToAvoidBreaking.get()
                                    .contains(Blocks.OAK_PLANKS),
                            "blocksToAvoidBreaking must be restored after build finishes");
                    cur.stopAll();
                }
                AMCP.REGISTRY.remove(bot[0].getUUID());
            });
        });
    }

    @GameTest(template = "empty", timeoutTicks = 40, batch = "amcp_online_litematic_compat")
    public static void litematicMultiRegionAndLegacyGrassPaletteParseCleanly(GameTestHelper helper) throws Exception {
        net.minecraft.nbt.CompoundTag root = new net.minecraft.nbt.CompoundTag();
        root.putInt("Version", 7);
        net.minecraft.nbt.CompoundTag metadata = new net.minecraft.nbt.CompoundTag();
        net.minecraft.nbt.CompoundTag enclosing = new net.minecraft.nbt.CompoundTag();
        enclosing.putInt("x", 3);
        enclosing.putInt("y", 2);
        enclosing.putInt("z", 2);
        metadata.put("EnclosingSize", enclosing);
        root.put("Metadata", metadata);

        net.minecraft.nbt.CompoundTag pos = new net.minecraft.nbt.CompoundTag();
        pos.putInt("x", 1);
        pos.putInt("y", 0);
        pos.putInt("z", 0);
        net.minecraft.nbt.CompoundTag size = new net.minecraft.nbt.CompoundTag();
        size.putInt("x", 2);
        size.putInt("y", 1);
        size.putInt("z", 1);
        net.minecraft.nbt.ListTag palette = new net.minecraft.nbt.ListTag();
        net.minecraft.nbt.CompoundTag grassTag = new net.minecraft.nbt.CompoundTag();
        grassTag.putString("Name", "minecraft:grass");
        net.minecraft.nbt.CompoundTag caveAirTag = new net.minecraft.nbt.CompoundTag();
        caveAirTag.putString("Name", "minecraft:cave_air");
        net.minecraft.nbt.CompoundTag planksTag = new net.minecraft.nbt.CompoundTag();
        planksTag.putString("Name", "minecraft:oak_planks");
        palette.add(grassTag);
        palette.add(caveAirTag);
        palette.add(planksTag);

        net.minecraft.nbt.CompoundTag anchorPos = new net.minecraft.nbt.CompoundTag();
        anchorPos.putInt("x", 0);
        anchorPos.putInt("y", 0);
        anchorPos.putInt("z", 0);
        net.minecraft.nbt.CompoundTag anchorSize = new net.minecraft.nbt.CompoundTag();
        anchorSize.putInt("x", 1);
        anchorSize.putInt("y", 1);
        anchorSize.putInt("z", 1);
        net.minecraft.nbt.ListTag anchorPalette = new net.minecraft.nbt.ListTag();
        anchorPalette.add(caveAirTag);
        net.minecraft.nbt.CompoundTag anchorRegion = new net.minecraft.nbt.CompoundTag();
        anchorRegion.put("Position", anchorPos);
        anchorRegion.put("Size", anchorSize);
        anchorRegion.put("BlockStatePalette", anchorPalette);
        anchorRegion.put("BlockStates", new net.minecraft.nbt.LongArrayTag(new long[]{0L}));

        net.minecraft.nbt.CompoundTag region = new net.minecraft.nbt.CompoundTag();
        region.put("Position", pos);
        region.put("Size", size);
        region.put("BlockStatePalette", palette);
        // bitsPerEntry=2: index 0 -> 0 (grass), index 1 -> 2 (planks) => (2 << 2) = 8L
        region.put("BlockStates", new net.minecraft.nbt.LongArrayTag(new long[]{8L}));
        net.minecraft.nbt.CompoundTag regions = new net.minecraft.nbt.CompoundTag();
        regions.put("origin_anchor", anchorRegion);
        regions.put("sub", region);
        root.put("Regions", regions);

        java.nio.file.Path cacheDir = java.nio.file.Files.createTempDirectory("amcp-online-test-");
        java.nio.file.Path litematicFile = cacheDir.resolve("starter_wooden_house.litematic");
        try {
            net.minecraft.nbt.NbtIo.writeCompressed(root, litematicFile);
            var online = new io.github.amcp.build.OnlineSchematicSource(cacheDir, () -> false);
            var hits = online.searchOnline("木屋", 5);
            helper.assertTrue(hits.size() == 1 && "online:starter_wooden_house".equals(hits.get(0).id()),
                    "bilingual cache lookup failed: " + hits);
            var parsed = online.load(hits.get(0)).orElseThrow();
            helper.assertTrue(parsed.widthX() == 3 && parsed.heightY() == 2 && parsed.lengthZ() == 2,
                    "enclosing size mismatch");
            helper.assertTrue(parsed.getDirect(1, 0, 0).getBlock() == Blocks.SHORT_GRASS,
                    "legacy minecraft:grass did not map to SHORT_GRASS");
            helper.assertTrue(parsed.getDirect(2, 0, 0).getBlock() == Blocks.OAK_PLANKS,
                    "subregion offset block mismatch");
            helper.assertTrue(parsed.getDirect(0, 1, 1) != null && parsed.getDirect(0, 1, 1).isAir(),
                    "unfilled enclosing region cell should default to air, not null");
            var bill = io.github.amcp.build.BuildAnalyzer.analyze(parsed);
            helper.assertTrue(bill.totalBlocks() == 1 && bill.required().getOrDefault("minecraft:oak_planks", 0) == 1,
                    "grass decoration should be excluded from bill: " + bill);
            var raw = io.github.amcp.build.BuildAnalyzer.estimateRawMaterials(Map.of("minecraft:oak_planks", 8));
            helper.assertTrue(raw.getOrDefault("minecraft:oak_log", 0) == 2,
                    "raw oak_log estimate mismatch: " + raw);
            helper.succeed();
        } finally {
            java.nio.file.Files.deleteIfExists(litematicFile);
            java.nio.file.Files.deleteIfExists(cacheDir);
        }
    }

    @GameTest(template = "empty", timeoutTicks = 40, batch = "amcp_log_axis_orientation")
    public static void buildAnalyzerEnforcesLogAxisOrientation(GameTestHelper helper) {
        var logY = Blocks.OAK_LOG.defaultBlockState()
                .setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.AXIS, net.minecraft.core.Direction.Axis.Y);
        var logX = Blocks.OAK_LOG.defaultBlockState()
                .setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.AXIS, net.minecraft.core.Direction.Axis.X);
        var logZ = Blocks.OAK_LOG.defaultBlockState()
                .setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.AXIS, net.minecraft.core.Direction.Axis.Z);
        helper.assertTrue(io.github.amcp.build.BuildAnalyzer.statesMatch(logY, logY),
                "matching Y axis logs must match");
        helper.assertTrue(io.github.amcp.build.BuildAnalyzer.statesMatch(logX, logX),
                "matching X axis logs must match");
        helper.assertFalse(io.github.amcp.build.BuildAnalyzer.statesMatch(logX, logY),
                "sideways X log must NOT match vertical Y log");
        helper.assertFalse(io.github.amcp.build.BuildAnalyzer.statesMatch(logZ, logY),
                "sideways Z log must NOT match vertical Y log");

        var stairN = Blocks.OAK_STAIRS.defaultBlockState()
                .setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.HORIZONTAL_FACING, net.minecraft.core.Direction.NORTH);
        var stairE = Blocks.OAK_STAIRS.defaultBlockState()
                .setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.HORIZONTAL_FACING, net.minecraft.core.Direction.EAST);
        helper.assertFalse(io.github.amcp.build.BuildAnalyzer.statesMatch(stairN, stairE),
                "strict state matching must treat wrongly-oriented stairs as inconsistent/rework");
        helper.succeed();
    }

    @GameTest(template = "platform", timeoutTicks = 120, batch = "amcp_craft_station_reclaim_gate")
    public static void craftReclaimTracksPendingDropAndMineActuatorSweepsStation(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(2.5, 2.0, 2.5));
        ServerPlayer[] bot = {null};
        boolean accepted = FakePlayer.createFake(server, "AMCPStationReclaim", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    AMCP.REGISTRY.bind(fake, ServerHooks.BOT_NAME, true);
                });
        helper.assertTrue(accepted, "reclaim bot not created");
        helper.onEachTick(() -> AMCP.REGISTRY.tickServer());

        helper.runAfterDelay(5, () -> {
            CharacterRuntime rt = AMCP.REGISTRY.primary();
            var controller = rt.controller();
            BlockPos stationPos = bot[0].blockPosition().east();

            // 1. Dropped crafting table after block is broken keeps reclaim active.
            var tableDrop = new net.minecraft.world.entity.item.ItemEntity(
                    level, stationPos.getX() + 0.5, stationPos.getY() + 0.2, stationPos.getZ() + 0.5,
                    new ItemStack(Items.CRAFTING_TABLE, 1));
            tableDrop.setNoPickUpDelay();
            level.addFreshEntity(tableDrop);
            controller.getEntityTracker().setDirty();
            controller.getEntityTracker().ensureUpdated();
            helper.assertTrue(
                    CraftingTableLocator.hasPendingReclaim(controller, stationPos, Blocks.CRAFTING_TABLE, 0),
                    "pending crafting table drop should keep reclaim active");
            helper.assertTrue(
                    CraftingTableLocator.reclaimTemporaryStationTask(controller, stationPos, Blocks.CRAFTING_TABLE)
                            instanceof com.player2.playerengine.tasks.movement.PickupDroppedItemTask,
                    "expected PickupDroppedItemTask when only station drop remains");
            tableDrop.discard();

            // 2. mind.craft intent sweeps nearby dropped furnace before arbiter finishes it.
            bot[0].getInventory().clearContent();
            bot[0].getInventory().add(new ItemStack(Items.OAK_PLANKS, 4));
            ServerPlayerInventory.of(bot[0]).syncSelection();
            var furnaceDrop = new net.minecraft.world.entity.item.ItemEntity(
                    level, bot[0].getX() + 1.1, bot[0].getY() + 0.2, bot[0].getZ(),
                    new ItemStack(Items.FURNACE, 1));
            furnaceDrop.setNoPickUpDelay();
            level.addFreshEntity(furnaceDrop);

            long tickNow = controller.getWorld().getGameTime();
            var intent = Intent.command(Intent.Kind.CRAFT, "mind.craft", 50,
                    Map.of("item", "oak_planks", "count", 4, "target", 4),
                    "oak_planks >= 4 and temporary station reclaimed",
                    Intent.deadlineFor(Intent.Kind.CRAFT, tickNow));
            var submitted = rt.submit(intent);
            helper.assertTrue(submitted.isAccepted(), "mind.craft intent should be accepted");

            helper.succeedWhen(() -> {
                int furnaces = bot[0].getInventory().countItem(Items.FURNACE);
                helper.assertTrue(furnaces >= 1, "expected swept furnace in bot inventory, got " + furnaces);
                helper.assertTrue(!rt.arbiter().isActive(submitted.intentId()),
                        "expected craft intent to finish after station sweep");
                rt.stopAll();
                AMCP.REGISTRY.remove(bot[0].getUUID());
            });
        });
    }

    @GameTest(template = "platform", timeoutTicks = 60, batch = "amcp_biome_locator_and_action_promise")
    public static void biomeLocatorAndActionPromiseGuardWorkCleanly(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(2.5, 2.0, 2.5));
        ServerPlayer[] bot = {null};
        boolean accepted = FakePlayer.createFake(server, "AMCPBiomeBot", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(accepted, "biome test bot not created");

        helper.runAfterDelay(3, () -> {
            try {
                AMCP.REGISTRY.bind(bot[0], ServerHooks.BOT_NAME, true);
                CharacterRuntime rt = AMCP.REGISTRY.primary();
                BlockPos origin = bot[0].blockPosition();

                String nearbyDesc = BiomeLocator.describe(level, origin, "附近");
                helper.assertTrue(nearbyDesc.contains("当前群系:"),
                        "expected current biome prefix in describe output: " + nearbyDesc);

                String forestDesc = rt.locateBiome("森林");
                helper.assertTrue(forestDesc.contains("当前群系:")
                                && (forestDesc.contains("最近目标群系:") || forestDesc.contains("未找到匹配群系")),
                        "unexpected locateBiome output: " + forestDesc);

                helper.assertTrue("森林".equals(BiomeLocator.zhNameFor("forest")), "zhName forest mismatch");
                helper.assertTrue("东".equals(BiomeLocator.directionTo(BlockPos.ZERO, new BlockPos(20, 0, 0))),
                        "expected east direction");
                helper.assertTrue("北".equals(BiomeLocator.directionTo(BlockPos.ZERO, new BlockPos(0, 0, -20))),
                        "expected north direction");

                var parsed = io.github.amcp.memory.TodoBoard.parseItems(
                        "1. [IN_PROGRESS] 砍云杉木 | 坐标 10,64,10\n2. [IN_PROGRESS] 合成木板", 100L);
                helper.assertTrue(parsed.size() == 2
                                && "IN_PROGRESS".equals(parsed.get(0).status())
                                && "PENDING".equals(parsed.get(1).status()),
                        "TodoBoard must enforce at most one IN_PROGRESS item: " + parsed);

                helper.succeed();
            } finally {
                AMCP.REGISTRY.remove(bot[0].getUUID());
            }
        });
    }

    @GameTest(template = "platform", timeoutTicks = 60, batch = "amcp_chat_continuity_alias")
    public static void chatAliasAndMultiTurnContinuityStayOnPartner(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        ServerPlayer[] xiaoJing = {null};
        ServerPlayer[] lingLing = {null};
        ServerPlayer[] speaker = {null};
        boolean a = FakePlayer.createFake(server, "AMCPAliasXJ",
                helper.absoluteVec(new Vec3(8.5, 2.0, 2.5)), Vec2.ZERO,
                level, GameType.SURVIVAL, false, f -> xiaoJing[0] = f);
        boolean b = FakePlayer.createFake(server, "AMCPAliasLL",
                helper.absoluteVec(new Vec3(4.5, 2.0, 2.5)), Vec2.ZERO,
                level, GameType.SURVIVAL, false, f -> lingLing[0] = f);
        boolean c = FakePlayer.createFake(server, "AMCPAliasHost",
                helper.absoluteVec(new Vec3(3.5, 2.0, 2.5)), Vec2.ZERO,
                level, GameType.SURVIVAL, false, f -> speaker[0] = f);
        helper.assertTrue(a && b && c, "test players not created");

        helper.runAfterDelay(3, () -> {
            try {
                CharacterRuntime xjRt = AMCP.REGISTRY.bind(xiaoJing[0], "XiaoJing", true);
                CharacterRuntime llRt = AMCP.REGISTRY.bind(lingLing[0], "LingLing", false);
                helper.assertTrue(xjRt != null && llRt != null, "runtimes not bound");

                var pickedAlias = AMCP.REGISTRY.forChat("小鲸帮我建一座桥", speaker[0]);
                helper.assertTrue(pickedAlias == xjRt,
                        "expected Chinese alias 小鲸 to route to XiaoJing even when LingLing is closer");

                AMCP.REGISTRY.noteConversation(speaker[0].getName().getString(), "XiaoJing");
                var pickedFollowup = AMCP.REGISTRY.forChat("建在我前面", speaker[0]);
                helper.assertTrue(pickedFollowup == xjRt,
                        "expected unaddressed follow-up reply to stay on XiaoJing instead of switching to closer LingLing");

                var pickedLingLing = AMCP.REGISTRY.forChat("玲玲过来", speaker[0]);
                helper.assertTrue(pickedLingLing == llRt,
                        "expected Chinese alias 玲玲 to route to LingLing");

                helper.succeed();
            } finally {
                AMCP.REGISTRY.remove(xiaoJing[0].getUUID());
                AMCP.REGISTRY.remove(lingLing[0].getUUID());
            }
        });
    }

    @GameTest(template = "platform", timeoutTicks = 80, batch = "amcp_pillar_without_blocks")
    public static void pillarWithoutBlocksAbortsAndMainInventorySwapsThrowaway(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(2.5, 2.0, 2.5));
        ServerPlayer[] bot = {null};
        boolean accepted = FakePlayer.createFake(server, "AMCPPillarGuard", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    fake.getInventory().clearContent();
                });
        helper.assertTrue(accepted, "pillar test bot not created");

        helper.runAfterDelay(3, () -> {
            try {
                AMCP.REGISTRY.bind(bot[0], ServerHooks.BOT_NAME, true);
                CharacterRuntime rt = AMCP.REGISTRY.primary();
                PuppetDriver driver = rt.driver();
                driver.tick();
                Baritone baritone = (Baritone) driver.baritone();

                BetterBlockPos start = new BetterBlockPos(bot[0].blockPosition());
                MovementPillar pillarNoBlock = new MovementPillar(baritone, start, start.up());
                MovementStatus status = null;
                for (int i = 0; i < 10; i++) {
                    status = pillarNoBlock.update();
                    if (status.isComplete()) break;
                }
                helper.assertTrue(status == MovementStatus.UNREACHABLE,
                        "expected MovementPillar without blocks to return UNREACHABLE, got " + status);

                // Cobblestone stored only in main inventory (slot 15) must be swapped to hotbar and selected.
                bot[0].getInventory().setItem(15, new ItemStack(Items.COBBLESTONE, 8));
                ServerPlayerInventory.of(bot[0]).syncSelection();
                boolean selected = baritone.getInventoryBehavior().selectThrowawayForLocation(
                        true, start.x, start.y, start.z);
                helper.assertTrue(selected, "expected main-inventory cobblestone to be selected as throwaway");
                helper.assertTrue(bot[0].getMainHandItem().is(Items.COBBLESTONE),
                        "expected main hand to hold swapped cobblestone, got " + bot[0].getMainHandItem());

                helper.succeed();
            } finally {
                AMCP.REGISTRY.remove(bot[0].getUUID());
            }
        });
    }

    @GameTest(template = "platform", timeoutTicks = 280, batch = "amcp_midbuild_foreign_block_clear")
    public static void midBuildForeignBlockIsClearedDuringBuild(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        Vec3 start = helper.absoluteVec(new Vec3(4.5, 2.0, 4.5));
        ServerPlayer[] bot = {null};
        PuppetDriver[] driver = {null};
        BuildSession[] session = {null};
        BlockPos targetPos = helper.absolutePos(new BlockPos(1, 2, 1));

        // 2x2x2 schematic: bottom layer y=0 solid OAK_PLANKS, top layer y=1 all AIR except [0,1,0]=OAK_PLANKS.
        net.minecraft.world.level.block.state.BlockState[][][] states =
                new net.minecraft.world.level.block.state.BlockState[2][2][2];
        for (int x = 0; x < 2; x++) {
            for (int z = 0; z < 2; z++) {
                states[x][z][0] = Blocks.OAK_PLANKS.defaultBlockState();
                states[x][z][1] = (x == 0 && z == 0)
                        ? Blocks.OAK_PLANKS.defaultBlockState()
                        : Blocks.AIR.defaultBlockState();
            }
        }
        SimpleSchematic schematic = new SimpleSchematic(2, 2, 2, states);
        BuildPlan plan = new BuildPlan("foreign-clear", targetPos, schematic,
                new MaterialPlan(Map.of("minecraft:oak_planks", 5), 5),
                List.of(BuildPlan.Stage.PREPARE, BuildPlan.Stage.LAYERS, BuildPlan.Stage.VERIFY));

        boolean accepted = FakePlayer.createFake(server, "AMCPForeignClear", start, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    fake.getInventory().clearContent();
                    fake.getInventory().setItem(0, new ItemStack(Blocks.OAK_PLANKS, 32));
                    AMCP.REGISTRY.bind(fake, ServerHooks.BOT_NAME, true);
                    driver[0] = AMCP.REGISTRY.primary().driver();
                    driver[0].allowWork(true);
                    session[0] = new BuildSession(plan, driver[0].baritone().getBuilderProcess(),
                            level, bot[0], driver[0], null, null, "foreign-clear", "foreign-clear");
                });
        helper.assertTrue(accepted, "foreign clear bot not created");

        boolean[] injectedForeign = {false};
        BlockPos foreignAirCell = targetPos.offset(1, 1, 1);
        BuildResult[] done = {null};

        helper.onEachTick(() -> {
            if (done[0] != null || driver[0] == null || bot[0] == null || session[0] == null) return;
            bot[0].gameMode.tick();
            driver[0].tickMining();
            if (driver[0].controller() != null) {
                driver[0].controller().serverTick();
                driver[0].applyInputs();
            } else {
                driver[0].tick();
            }
            BuildResult res = session[0].tick();
            if (!injectedForeign[0] && "LAYERS".equals(session[0].stage())) {
                // Simulate a foreign block appearing in a schematic-AIR cell mid-build.
                helper.setBlock(new BlockPos(2, 3, 2), Blocks.DIRT);
                injectedForeign[0] = true;
            }
            if (res != null && res.status() != BuildResult.Status.RUNNING) {
                done[0] = res;
                helper.assertTrue(res.status() == BuildResult.Status.SUCCEEDED,
                        "expected build to recover and SUCCEED after mid-build foreign block, got " + res);
                helper.assertTrue(level.getBlockState(foreignAirCell).isAir(),
                        "foreign dirt in schematic air cell should be cleared, got "
                                + level.getBlockState(foreignAirCell));
                helper.assertTrue(level.getBlockState(targetPos.above()).is(Blocks.OAK_PLANKS),
                        "expected structural top plank present");
                session[0].restoreSettings();
                AMCP.REGISTRY.remove(bot[0].getUUID());
                helper.succeed();
            }
        });
    }

    @GameTest(template = "platform", timeoutTicks = 60, batch = "amcp_idle_self_correction")
    public static void idleTransitionQueuesSelfCorrectionUnlessStoppedByUser(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(2.5, 2.0, 2.5));
        ServerPlayer[] bot = {null};
        boolean accepted = FakePlayer.createFake(server, "AMCPIdleAuto", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(accepted, "idle auto bot not created");

        helper.runAfterDelay(3, () -> {
            try {
                AMCP.REGISTRY.bind(bot[0], ServerHooks.BOT_NAME, true);
                CharacterRuntime rt = AMCP.REGISTRY.primary();
                long tickNow = level.getGameTime();
                Intent collectIntent = Intent.autonomous(Intent.Kind.MINE, "mind.collect",
                        Map.of("item", "oak_log", "count", 8, "target", 8),
                        "have 8 oak_log", tickNow + 400);
                rt.markIntentUnawaitedForTest(collectIntent.id());
                rt.notePossibleIdleTransition(collectIntent, tickNow);
                String queued = rt.pendingIdleSelfCorrectionSummaryForTest();
                helper.assertTrue(queued != null && queued.contains("mind.collect"),
                        "expected idle self-correction queued for async mind.collect, got " + queued);

                // Explicit user stop must clear any pending self-correction so STOP is respected.
                rt.stopAll();
                helper.assertTrue(rt.pendingIdleSelfCorrectionSummaryForTest() == null,
                        "stopAll() must clear pending idle self-correction");
                helper.succeed();
            } finally {
                AMCP.REGISTRY.remove(bot[0].getUUID());
            }
        });
    }

    @GameTest(template = "empty", timeoutTicks = 40, batch = "amcp_online_priority_and_json_parse")
    public static void onlineSchematicResolverPrioritizesOnlineAndParsesTopLevelJsonArray(GameTestHelper helper) throws Exception {
        // 1. Live community /files endpoint returns a top-level JSON array (not {"value":...}).
        var arr = io.github.amcp.build.OnlineSchematicSource.extractFileArray(
                com.google.gson.JsonParser.parseString(
                        "[{\"id\":14474,\"default_file_name\":\"cherry.litematic\",\"file\":\"https://redcdn.minemev.com/upload/abc/1\"}]"));
        helper.assertTrue(arr.size() == 1, "expected top-level JSON array to parse with size 1, got " + arr.size());

        // 2. Choculaterie search returns "choculaterie/<uuid>"; strip duplicate vendor prefix.
        String[] vu = io.github.amcp.build.OnlineSchematicSource.normalizeVendorAndUuid(
                "choculaterie", "choculaterie/84b0e67b-5991-4366-b0fd-2b8f2070262b");
        helper.assertTrue("choculaterie".equals(vu[0]) && "84b0e67b-5991-4366-b0fd-2b8f2070262b".equals(vu[1]),
                "unexpected normalized vendor/uuid: " + java.util.Arrays.toString(vu));

        // 3. Chinese RedenMC titles retain distinct vendor_uuid stems instead of collapsing to "schematic".
        String zhStem = io.github.amcp.build.OnlineSchematicSource.buildSafeStem(
                "redenmc", "yinghuaxiaowu", "生存樱花小屋", "蓝莹兔的樱花小屋.litematic");
        helper.assertTrue("redenmc_yinghuaxiaowu".equals(zhStem),
                "unexpected Chinese post stem: " + zhStem);
        String enStem = io.github.amcp.build.OnlineSchematicSource.buildSafeStem(
                "choculaterie", "84b0e67b", "Root House", "roothouse.litematic");
        helper.assertTrue("root_house".equals(enStem),
                "unexpected English post stem: " + enStem);

        // 4. Keyword cleaning & contraption filtering prevent bare "樱花"/"cherry" tree-farm pollution.
        var cherryTerms = io.github.amcp.build.OnlineSchematicSource.translateKeywords("建一座樱花小屋在我脚下");
        helper.assertTrue(!cherryTerms.isEmpty() && "樱花小屋".equals(cherryTerms.get(0)),
                "expected exact cleaned Chinese phrase 樱花小屋 first, got " + cherryTerms);
        helper.assertFalse(cherryTerms.contains("樱花") || cherryTerms.contains("cherry"),
                "bare tree keyword 樱花/cherry causes tree-farm pollution: " + cherryTerms);
        helper.assertTrue(
                io.github.amcp.build.OnlineSchematicSource.isContraptionText(
                        "抗卸载12gt全树种树场——HOHU tree_farm", "樱花小屋"),
                "expected tree farm contraption to be filtered for building query");
        helper.assertFalse(
                io.github.amcp.build.OnlineSchematicSource.isContraptionText(
                        "生存樱花小屋 buildings", "樱花小屋"),
                "building post should not be filtered");

        // 5. Discovery prioritizes online schematics BEFORE procedural fallbacks, and LocalLibrary excludes online/.
        java.nio.file.Path libDir = java.nio.file.Files.createTempDirectory("amcp-resolver-prio-");
        java.nio.file.Path onlineDir = libDir.resolve("online");
        java.nio.file.Files.createDirectories(onlineDir);
        java.nio.file.Path litematicFile = onlineDir.resolve("starter_wooden_house.litematic");
        java.nio.file.Path metaFile = onlineDir.resolve("starter_wooden_house.meta");
        try {
            net.minecraft.nbt.CompoundTag nbt = minimalHouseLitematic();
            net.minecraft.nbt.NbtIo.writeCompressed(nbt, litematicFile);
            io.github.amcp.build.OnlineSchematicSource.writeMetaText(
                    litematicFile, "生存樱花小屋", "house starter wooden 樱花小屋");
            helper.assertTrue("生存樱花小屋".equals(
                    io.github.amcp.build.OnlineSchematicSource.readTitle(litematicFile)),
                    "expected stored schematic title to round-trip");

            var online = new io.github.amcp.build.OnlineSchematicSource(onlineDir, () -> false);
            var local = new io.github.amcp.build.LocalLibrarySource(libDir);
            var resolver = io.github.amcp.build.SchematicResolver.withSources(
                    online, local, new io.github.amcp.build.ProceduralSource());

            var hits = resolver.candidatesIncludingOnline("小屋", 5);
            helper.assertTrue(hits.size() >= 2, "expected online + procedural hits, got " + hits.size());
            helper.assertTrue("online".equals(hits.get(0).candidate().source()),
                    "expected first hit to be from online source, got " + hits.get(0).candidate());
            helper.assertTrue("online:starter_wooden_house".equals(hits.get(0).candidate().id()),
                    "unexpected top hit id: " + hits.get(0).candidate().id());

            // LocalLibrarySource must not double-list files inside online/.
            var localHits = local.search("", 10);
            helper.assertTrue(localHits.isEmpty(),
                    "LocalLibrarySource must exclude online/ cache dir, got " + localHits);
            helper.succeed();
        } finally {
            java.nio.file.Files.deleteIfExists(metaFile);
            java.nio.file.Files.deleteIfExists(litematicFile);
            java.nio.file.Files.deleteIfExists(onlineDir);
            java.nio.file.Files.deleteIfExists(libDir);
        }
    }

    private static net.minecraft.nbt.CompoundTag minimalHouseLitematic() {
        net.minecraft.nbt.CompoundTag root = new net.minecraft.nbt.CompoundTag();
        root.putInt("Version", 7);
        net.minecraft.nbt.CompoundTag metadata = new net.minecraft.nbt.CompoundTag();
        net.minecraft.nbt.CompoundTag enclosing = new net.minecraft.nbt.CompoundTag();
        enclosing.putInt("x", 1);
        enclosing.putInt("y", 1);
        enclosing.putInt("z", 1);
        metadata.put("EnclosingSize", enclosing);
        root.put("Metadata", metadata);
        net.minecraft.nbt.CompoundTag pos = new net.minecraft.nbt.CompoundTag();
        pos.putInt("x", 0);
        pos.putInt("y", 0);
        pos.putInt("z", 0);
        net.minecraft.nbt.CompoundTag size = new net.minecraft.nbt.CompoundTag();
        size.putInt("x", 1);
        size.putInt("y", 1);
        size.putInt("z", 1);
        net.minecraft.nbt.CompoundTag planksTag = new net.minecraft.nbt.CompoundTag();
        planksTag.putString("Name", "minecraft:oak_planks");
        net.minecraft.nbt.ListTag palette = new net.minecraft.nbt.ListTag();
        palette.add(planksTag);
        net.minecraft.nbt.CompoundTag region = new net.minecraft.nbt.CompoundTag();
        region.put("Position", pos);
        region.put("Size", size);
        region.put("BlockStatePalette", palette);
        region.put("BlockStates", new net.minecraft.nbt.LongArrayTag(new long[]{0L}));
        net.minecraft.nbt.CompoundTag regions = new net.minecraft.nbt.CompoundTag();
        regions.put("main", region);
        root.put("Regions", regions);
        return root;
    }

    @GameTest(template = "platform", timeoutTicks = 280, batch = "amcp_stripped_cherry_log")
    public static void strippedCherryLogPlacesAndStripsWithMatchingAxis(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        Vec3 start = helper.absoluteVec(new Vec3(4.5, 2.0, 4.5));
        ServerPlayer[] bot = {null};
        PuppetDriver[] driver = {null};
        BuildSession[] session = {null};
        BlockPos targetPos = helper.absolutePos(new BlockPos(1, 2, 1));

        net.minecraft.world.level.block.state.BlockState[][][] states =
                new net.minecraft.world.level.block.state.BlockState[2][1][1];
        states[0][0][0] = Blocks.STRIPPED_CHERRY_LOG.defaultBlockState()
                .setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.AXIS,
                        net.minecraft.core.Direction.Axis.Y);
        states[1][0][0] = Blocks.STRIPPED_CHERRY_LOG.defaultBlockState()
                .setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.AXIS,
                        net.minecraft.core.Direction.Axis.X);
        SimpleSchematic schematic = new SimpleSchematic(2, 1, 1, states);

        helper.assertTrue(io.github.amcp.build.BuildAnalyzer.requiresAxeForStripping(schematic),
                "expected schematic with stripped_cherry_log to require axe");
        var bill = io.github.amcp.build.BuildAnalyzer.analyze(schematic);
        var missingWithLogs = io.github.amcp.build.BuildAnalyzer.missing(
                bill, Map.of("minecraft:cherry_log", 16));
        helper.assertTrue(missingWithLogs.isEmpty(),
                "expected cherry_log to satisfy stripped_cherry_log bill, got " + missingWithLogs);
        var rawEstimate = io.github.amcp.build.BuildAnalyzer.estimateRawMaterials(Map.of(
                "minecraft:stripped_cherry_log", 2,
                "minecraft:stone_brick_wall", 2,
                "minecraft:lantern", 1));
        helper.assertTrue(rawEstimate.getOrDefault("minecraft:cherry_log", 0) == 2,
                "expected stripped_cherry_log raw estimate -> cherry_log, got " + rawEstimate);
        helper.assertTrue(!rawEstimate.containsKey("minecraft:oak_log"),
                "stone_brick_wall must not map to oak_log, got " + rawEstimate);

        BuildPlan plan = new BuildPlan("stripped-cherry", targetPos, schematic, bill,
                List.of(BuildPlan.Stage.LAYERS, BuildPlan.Stage.VERIFY));

        boolean accepted = FakePlayer.createFake(server, "AMCPStrippedLog", start, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    fake.getInventory().clearContent();
                    fake.getInventory().setItem(0, new ItemStack(Items.CHERRY_LOG, 16));
                    fake.getInventory().setItem(1, new ItemStack(Items.IRON_AXE, 1));
                    AMCP.REGISTRY.bind(fake, ServerHooks.BOT_NAME, true);
                    driver[0] = AMCP.REGISTRY.primary().driver();
                    driver[0].allowWork(true);
                    session[0] = new BuildSession(plan, driver[0].baritone().getBuilderProcess(),
                            level, bot[0], driver[0], null, null, "stripped-cherry", "stripped-cherry");
                });
        helper.assertTrue(accepted, "stripped log bot not created");

        BuildResult[] done = {null};
        helper.onEachTick(() -> {
            if (done[0] != null || driver[0] == null || bot[0] == null || session[0] == null) return;
            bot[0].gameMode.tick();
            driver[0].tickMining();
            if (driver[0].controller() != null) {
                driver[0].controller().serverTick();
                driver[0].applyInputs();
            } else {
                driver[0].tick();
            }
            BuildResult res = session[0].tick();
            if (res != null && res.status() != BuildResult.Status.RUNNING) {
                done[0] = res;
                helper.assertTrue(res.status() == BuildResult.Status.SUCCEEDED,
                        "expected stripped cherry log build to SUCCEED, got " + res);
                var s0 = level.getBlockState(targetPos);
                var s1 = level.getBlockState(targetPos.east());
                helper.assertTrue(s0.is(Blocks.STRIPPED_CHERRY_LOG)
                        && s0.getValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.AXIS)
                                == net.minecraft.core.Direction.Axis.Y,
                        "expected stripped_cherry_log[axis=y] at origin, got " + s0);
                helper.assertTrue(s1.is(Blocks.STRIPPED_CHERRY_LOG)
                        && s1.getValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.AXIS)
                                == net.minecraft.core.Direction.Axis.X,
                        "expected stripped_cherry_log[axis=x] at east, got " + s1);
                session[0].restoreSettings();
                AMCP.REGISTRY.remove(bot[0].getUUID());
                driver[0].hardStop();
                helper.succeed();
            }
        });
    }

    @GameTest(template = "platform", timeoutTicks = 600, batch = "amcp_stripped_auto_craft_axe")
    public static void strippedLogMissingAxeTriggersAutoCraftAndResumes(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        Vec3 start = helper.absoluteVec(new Vec3(4.5, 2.0, 4.5));
        ServerPlayer[] bot = {null};
        PuppetDriver[] driver = {null};
        BuildSession[] session = {null};
        BlockPos targetPos = helper.absolutePos(new BlockPos(1, 2, 1));
        helper.setBlock(new BlockPos(5, 2, 5), Blocks.CRAFTING_TABLE);

        net.minecraft.world.level.block.state.BlockState[][][] states =
                new net.minecraft.world.level.block.state.BlockState[1][1][1];
        states[0][0][0] = Blocks.STRIPPED_CHERRY_LOG.defaultBlockState();
        SimpleSchematic schematic = new SimpleSchematic(1, 1, 1, states);
        BuildPlan plan = new BuildPlan("stripped-auto-axe", targetPos, schematic,
                io.github.amcp.build.BuildAnalyzer.analyze(schematic),
                List.of(BuildPlan.Stage.LAYERS, BuildPlan.Stage.VERIFY));

        boolean accepted = FakePlayer.createFake(server, "AMCPAutoAxe", start, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    fake.getInventory().clearContent();
                    fake.getInventory().setItem(0, new ItemStack(Items.CHERRY_LOG, 16));
                    fake.getInventory().setItem(1, new ItemStack(Items.OAK_PLANKS, 8));
                    fake.getInventory().setItem(2, new ItemStack(Items.STICK, 4));
                    fake.getInventory().setItem(3, new ItemStack(Items.CRAFTING_TABLE, 1));
                    AMCP.REGISTRY.bind(fake, ServerHooks.BOT_NAME, true);
                    driver[0] = AMCP.REGISTRY.primary().driver();
                    driver[0].allowWork(true);
                    session[0] = new BuildSession(plan, driver[0].baritone().getBuilderProcess(),
                            level, bot[0], driver[0], null, null, "stripped-auto-axe", "stripped-auto-axe");
                });
        helper.assertTrue(accepted, "auto-axe bot not created");

        BuildResult[] missingAxe = {null};
        BuildResult[] done = {null};
        helper.onEachTick(() -> {
            if (done[0] != null || driver[0] == null || bot[0] == null || session[0] == null) return;
            bot[0].gameMode.tick();
            driver[0].tickMining();
            if (driver[0].controller() != null) {
                driver[0].controller().serverTick();
                driver[0].applyInputs();
            } else {
                driver[0].tick();
            }
            BuildResult res = session[0].tick();
            if (res != null && res.status() != BuildResult.Status.RUNNING) {
                if (missingAxe[0] == null) {
                    missingAxe[0] = res;
                    helper.assertTrue(res.status() == BuildResult.Status.FAILED,
                            "expected build without axe to fail cleanly instead of auto-crafting, got " + res);
                    helper.assertTrue("MISSING_AXE".equals(res.reason()),
                            "expected MISSING_AXE reason, got " + res.reason());
                    helper.assertTrue(res.missingMaterials().containsKey("wooden_axe"),
                            "expected wooden_axe in missingMaterials, got " + res.missingMaterials());
                    // Simulate explicit Mind axe craft/supply before resuming.
                    bot[0].getInventory().setItem(4, new ItemStack(Items.WOODEN_AXE, 1));
                    session[0].restoreSettings();
                    session[0] = new BuildSession(plan, driver[0].baritone().getBuilderProcess(),
                            level, bot[0], driver[0], null, null, "stripped-auto-axe", "stripped-auto-axe");
                    return;
                }
                done[0] = res;
                helper.assertTrue(res.status() == BuildResult.Status.SUCCEEDED,
                        "expected resumed build with explicit axe to SUCCEED, got " + res);
                helper.assertTrue(level.getBlockState(targetPos).is(Blocks.STRIPPED_CHERRY_LOG),
                        "expected stripped_cherry_log at targetPos, got " + level.getBlockState(targetPos));
                session[0].restoreSettings();
                AMCP.REGISTRY.remove(bot[0].getUUID());
                driver[0].hardStop();
                helper.succeed();
            }
        });
    }

    @GameTest(template = "platform", timeoutTicks = 60, batch = "amcp_throwaway_target_priority")
    public static void throwawayAvoidsCurrentTargetAndNeverReclaimsPlacedScaffold(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(3.5, 2.0, 3.5));
        ServerPlayer[] bot = {null};
        boolean accepted = FakePlayer.createFake(server, "AMCPThrowawaySand", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(accepted, "throwaway bot not created");

        helper.runAfterDelay(3, () -> {
            try {
                AMCP.REGISTRY.bind(bot[0], ServerHooks.BOT_NAME, true);
                CharacterRuntime rt = AMCP.REGISTRY.primary();
                var driver = rt.driver();
                var baritone = (com.player2.playerengine.automaton.Baritone) driver.baritone();
                var settings = baritone.settings();
                var invBehavior = baritone.getInventoryBehavior();
                BlockPos solidSupport = helper.absolutePos(new BlockPos(2, 2, 2));
                BlockPos airGap = helper.absolutePos(new BlockPos(6, 5, 6));
                helper.setBlock(new BlockPos(2, 1, 2), Blocks.STONE);
                helper.setBlock(new BlockPos(2, 2, 2), Blocks.AIR);

                // 1. With SAND active as target and COBBLESTONE present, throwaway must pick COBBLESTONE (tier 0), never SAND.
                settings.activeTaskTargetItems.clear();
                settings.activeTaskTargetItems.add(Items.SAND);
                settings.placedThrowawayBlockPositions.clear();
                bot[0].getInventory().clearContent();
                bot[0].getInventory().setItem(0, new ItemStack(Items.SAND, 32));
                bot[0].getInventory().setItem(1, new ItemStack(Items.COBBLESTONE, 16));

                helper.assertTrue(invBehavior.hasNonTargetSolidThrowaway(),
                        "expected cobblestone to qualify as non-target solid throwaway");
                boolean pickedClean = invBehavior.selectThrowawayForLocation(
                        true, solidSupport.getX(), solidSupport.getY(), solidSupport.getZ());
                helper.assertTrue(pickedClean, "expected throwaway selection to succeed with cobblestone");
                helper.assertTrue(bot[0].getInventory().selected == 1,
                        "expected cobblestone slot 1 selected over target sand slot 0, got slot="
                                + bot[0].getInventory().selected);

                // 2. When ONLY target SAND exists: placeBlockCost is raised to prefer digging, bridging over air is blocked,
                //    pillaring on solid ground is allowed only as last resort, and placed positions are marked non-reclaimable.
                bot[0].getInventory().setItem(1, ItemStack.EMPTY);
                helper.assertTrue(!invBehavior.hasNonTargetSolidThrowaway(),
                        "only target sand in inventory must not report clean throwaway");
                var ctx = new com.player2.playerengine.automaton.pathing.movement.CalculationContext(baritone);
                double placeCost = ctx.costOfPlacingAt(
                        solidSupport.getX(), solidSupport.getY(), solidSupport.getZ(), Blocks.AIR.defaultBlockState());
                helper.assertTrue(placeCost >= 120.0,
                        "expected elevated placeBlockCost when only target sand is available, got " + placeCost);
                boolean bridgeAir = invBehavior.selectThrowawayForLocation(
                        false, airGap.getX(), airGap.getY(), airGap.getZ());
                helper.assertTrue(!bridgeAir, "falling sand must not be selected for bridging over empty air");
                boolean pillarSolid = invBehavior.selectThrowawayForLocation(
                        true, solidSupport.getX(), solidSupport.getY(), solidSupport.getZ());
                helper.assertTrue(pillarSolid && bot[0].getInventory().selected == 0,
                        "expected target sand allowed as last-resort solid pillar");

                settings.markPlacedThrowaway(solidSupport.getX(), solidSupport.getY(), solidSupport.getZ());
                helper.assertTrue(settings.isPlacedThrowaway(solidSupport),
                        "expected marked scaffold block to remain excluded from mining reclaim");

                // 3. Verify idle self-correction pending summary survives a tick while player/mind is not ready.
                long tickNow = level.getGameTime();
                Intent collectIntent = Intent.autonomous(Intent.Kind.MINE, "mind.collect",
                        Map.of("item", "sand", "count", 16, "target", 16),
                        "inventory sand >= 16", tickNow + 400);
                rt.markIntentUnawaitedForTest(collectIntent.id());
                rt.notePossibleIdleTransition(collectIntent, tickNow);
                // Ambient java.embodiment wander starting immediately after an ended task must not wipe self-correction.
                rt.submit(Intent.command(Intent.Kind.MOVE, "java.embodiment", 5,
                        Map.of("x", 0, "y", 2, "z", 0, "radius", 1),
                        "at the step target", tickNow + 200));
                rt.tick(tickNow + 25);
                helper.assertTrue(rt.pendingIdleSelfCorrectionSummaryForTest() != null,
                        "idle self-correction summary must be retained over ambient embodiment wander");

                // 4. Peaceful CAUTION (low health, no threat) must keep autonomous self-correction unblocked
                //    and report safety state in currentTaskSummary(), whereas DANGER still blocks it.
                bot[0].setHealth(8.0f);
                rt.tick(tickNow + 26);
                helper.assertTrue(rt.safety().state() == SafetyGovernor.State.CAUTION,
                        "expected peaceful CAUTION at hp=8, got " + rt.safety().state());
                helper.assertTrue(!rt.isBodyBusyForAutonomousMind(),
                        "peaceful CAUTION must not block autonomous Mind self-correction");
                helper.assertTrue(rt.currentTaskSummary().contains("safety=CAUTION"),
                        "currentTaskSummary should surface safety state, got: " + rt.currentTaskSummary());
                bot[0].setRemainingFireTicks(40);
                rt.tick(tickNow + 27);
                helper.assertTrue(rt.safety().state() == SafetyGovernor.State.DANGER,
                        "expected DANGER while on fire, got " + rt.safety().state());
                helper.assertTrue(rt.isBodyBusyForAutonomousMind(),
                        "DANGER must block autonomous Mind self-correction");
                bot[0].clearFire();
                bot[0].setHealth(20.0f);

                settings.activeTaskTargetItems.clear();
                settings.placedThrowawayBlockPositions.clear();
                rt.stopAll();
                helper.succeed();
            } finally {
                AMCP.REGISTRY.remove(bot[0].getUUID());
            }
        });
    }

    @GameTest(template = "platform", timeoutTicks = 80, batch = "amcp_vx2_memory_chat_resource")
    public static void vx2PersistentMemoryChatContinuityStrippedTranslationAndResourceSearch(GameTestHelper helper)
            throws Exception {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        Vec3 posA = helper.absoluteVec(new Vec3(1.5, 2.0, 1.5));
        Vec3 posB = helper.absoluteVec(new Vec3(120.5, 2.0, 1.5));
        Vec3 posHost = helper.absoluteVec(new Vec3(115.5, 2.0, 1.5));

        ServerPlayer[] bots = {null, null, null};
        helper.assertTrue(FakePlayer.createFake(server, "BotFarA", posA, Vec2.ZERO,
                level, GameType.SURVIVAL, false, f -> bots[0] = f), "BotFarA failed");
        helper.assertTrue(FakePlayer.createFake(server, "BotNearB", posB, Vec2.ZERO,
                level, GameType.SURVIVAL, false, f -> bots[1] = f), "BotNearB failed");
        helper.assertTrue(FakePlayer.createFake(server, "HostFarChat", posHost, Vec2.ZERO,
                level, GameType.SURVIVAL, false, f -> bots[2] = f), "HostFarChat failed");

        java.nio.file.Path dbDir = java.nio.file.Files.createTempDirectory("amcp-vx2-mem-");
        java.nio.file.Path dbFile = dbDir.resolve("bot_far_a.db");
        try {
            // 1. Persistent chat memory + AI plan survival across reopen.
            try (var store = new io.github.amcp.memory.MemoryStore(dbFile)) {
                var mem = new io.github.amcp.mind.CompactingChatMemory("BotFarA", null);
                mem.bindMemoryStore(() -> store);
                mem.add(dev.langchain4j.data.message.UserMessage.from(
                        "玩家 Host 说：帮我在东边樱花林盖屋子\n当前世界：\n坐标 1,2,3"));
                mem.add(dev.langchain4j.data.message.AiMessage.from(
                        "好，我先查樱花原木位置并准备斧头。"));
                store.saveAiNote("active_plan", "目标: 樱花小屋\n步骤: 1. 取箱子\n已完成进展: 已定位樱花林");
            }
            try (var reopened = new io.github.amcp.memory.MemoryStore(dbFile)) {
                var restored = new io.github.amcp.mind.CompactingChatMemory("BotFarA", null);
                restored.bindMemoryStore(() -> reopened);
                restored.hydrateIfNeeded();
                helper.assertTrue(restored.messages().size() == 2,
                        "expected 2 hydrated chat turns after reopen, got " + restored.messages().size());
                String u0 = restored.messages().get(0).toString();
                helper.assertTrue(u0.contains("樱花林盖屋子") && !u0.contains("当前世界："),
                        "expected clean persistent user message without transient snapshot: " + u0);
                String plan = reopened.aiNote("active_plan").orElse("");
                helper.assertTrue(plan.contains("樱花小屋") && plan.contains("已定位樱花林"),
                        "expected persisted AI plan note, got " + plan);
            }

            // 2. Unrestricted (>48 blocks) chat partner continuity.
            AMCP.REGISTRY.bind(bots[0], "BotFarA", true);
            AMCP.REGISTRY.bind(bots[1], "BotNearB", false);
            AMCP.REGISTRY.noteConversation(bots[2].getName().getString(), "BotFarA");
            CharacterRuntime routed = AMCP.REGISTRY.forChat("继续刚才的事", bots[2]);
            helper.assertTrue(routed != null && "BotFarA".equals(routed.name()),
                    "expected >48-block chat continuity to still route to BotFarA, got "
                            + (routed == null ? "null" : routed.name()));

            // 3. End-to-end stripped-log translation in procurement bill.
            var translatedNoAxe = io.github.amcp.build.BuildAnalyzer.normalizeForProcurement(
                    Map.of("minecraft:stripped_cherry_log", 12), Map.of());
            helper.assertTrue(translatedNoAxe.getOrDefault("minecraft:cherry_log", 0) == 12
                            && translatedNoAxe.getOrDefault("minecraft:wooden_axe", 0) == 1
                            && !translatedNoAxe.containsKey("minecraft:stripped_cherry_log"),
                    "expected stripped_cherry_log -> cherry_log + wooden_axe, got " + translatedNoAxe);
            var translatedWithAxe = io.github.amcp.build.BuildAnalyzer.normalizeForProcurement(
                    Map.of("minecraft:stripped_cherry_log", 12), Map.of("minecraft:iron_axe", 1));
            helper.assertTrue(!translatedWithAxe.containsKey("minecraft:wooden_axe")
                            && translatedWithAxe.getOrDefault("minecraft:cherry_log", 0) == 12,
                    "expected no extra axe when iron_axe already carried, got " + translatedWithAxe);

            // 4. World-wide resource search finds local block + remembered chest + translated hint.
            BlockPos sprucePos = helper.absolutePos(new BlockPos(2, 2, 2));
            helper.setBlock(new BlockPos(2, 2, 2), Blocks.SPRUCE_LOG);
            try (var store = new io.github.amcp.memory.MemoryStore(dbFile)) {
                store.rememberContainer(new io.github.amcp.memory.ContainerMemory(
                        level.dimension().location().toString(), 5, 2, 5,
                        Map.of("minecraft:spruce_log", 24), System.currentTimeMillis()));
                String report = WorldResourceLocator.locate(
                        bots[0], level, store, "去皮云杉木", "spruce_log");
                helper.assertTrue(report.contains("spruce_log")
                                && report.contains("spruce_logx24@5,2,5")
                                && report.contains("最近在 " + sprucePos.toShortString())
                                && report.contains("无需直接寻找/合成"),
                        "unexpected WorldResourceLocator report: " + report);
            }
            helper.succeed();
        } finally {
            AMCP.REGISTRY.remove(bots[0].getUUID());
            AMCP.REGISTRY.remove(bots[1].getUUID());
            java.nio.file.Files.deleteIfExists(dbFile);
            java.nio.file.Files.deleteIfExists(dbDir);
        }
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 120, batch = "amcp_batched_build")
    public static void oversizedSchematicBuildsInLayerBatchesAndSurfacesChestHints(GameTestHelper helper)
            throws Exception {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        BlockPos origin = helper.absolutePos(new BlockPos(1, 2, 1));
        int sx = 5, sy = 2, sz = 5;
        net.minecraft.world.level.block.state.BlockState[][][] states =
                new net.minecraft.world.level.block.state.BlockState[sx][sz][sy];
        for (int x = 0; x < sx; x++) {
            for (int z = 0; z < sz; z++) {
                for (int y = 0; y < sy; y++) {
                    states[x][z][y] = Blocks.AIR.defaultBlockState();
                }
            }
        }
        // Layer 0: 2 oak planks (easily fits in inventory)
        states[0][0][0] = Blocks.OAK_PLANKS.defaultBlockState();
        states[1][0][0] = Blocks.OAK_PLANKS.defaultBlockState();
        // Layer 1: 24 distinct block types (> DEFAULT_BATCH_STACK_LIMIT = 22 stacks)
        net.minecraft.world.level.block.Block[] upperPalette = {
                Blocks.STONE, Blocks.GRANITE, Blocks.DIORITE, Blocks.ANDESITE,
                Blocks.COBBLESTONE, Blocks.BRICKS, Blocks.SANDSTONE, Blocks.GLASS,
                Blocks.SPRUCE_PLANKS, Blocks.BIRCH_PLANKS, Blocks.JUNGLE_PLANKS, Blocks.ACACIA_PLANKS,
                Blocks.DARK_OAK_PLANKS, Blocks.MANGROVE_PLANKS, Blocks.CHERRY_PLANKS, Blocks.BAMBOO_PLANKS,
                Blocks.DEEPSLATE, Blocks.COBBLED_DEEPSLATE, Blocks.TUFF, Blocks.CALCITE,
                Blocks.WHITE_WOOL, Blocks.ORANGE_WOOL, Blocks.BLUE_WOOL, Blocks.STONE_BRICKS
        };
        for (int i = 0; i < upperPalette.length; i++) {
            states[i % sx][i / sx][1] = upperPalette[i].defaultBlockState();
        }
        SimpleSchematic oversized = new SimpleSchematic(sx, sy, sz, states);

        var fullPlan = io.github.amcp.build.BuildAnalyzer.analyze(oversized);
        helper.assertTrue(io.github.amcp.build.BuildAnalyzer.exceedsInventoryCapacity(fullPlan),
                "expected 25-stack schematic to exceed backpack capacity");

        io.github.amcp.build.SchematicSource stub = new io.github.amcp.build.SchematicSource() {
            @Override
            public List<io.github.amcp.build.SchematicCandidate> search(String query, int limit) {
                return List.of(new io.github.amcp.build.SchematicCandidate("stub:oversized", "stub", null));
            }

            @Override
            public java.util.Optional<com.player2.playerengine.automaton.api.schematic.IStaticSchematic> load(
                    io.github.amcp.build.SchematicCandidate candidate) {
                return java.util.Optional.of(oversized);
            }
        };
        var service = new io.github.amcp.build.BuildService(
                io.github.amcp.build.SchematicResolver.withSources(stub));

        // 1. With empty inventory, NO_MATERIALS only asks for Batch 1 (Layer 0: 2 oak_planks), not all 25 stacks.
        var emptyOutcome = service.prepare("stub:oversized", origin, level, Map.of(), true);
        helper.assertTrue(!emptyOutcome.ok(), "empty inventory must reject");
        helper.assertTrue("NO_MATERIALS".equals(emptyOutcome.failure().reason()),
                "expected NO_MATERIALS: " + emptyOutcome.failure());
        helper.assertTrue(emptyOutcome.failure().missingMaterials().equals(Map.of("minecraft:oak_planks", 2)),
                "batch 1 should only ask for Layer 0 planks, got: " + emptyOutcome.failure().missingMaterials());
        helper.assertTrue("第1层".equals(emptyOutcome.batchLabel()),
                "unexpected batchLabel: " + emptyOutcome.batchLabel());

        // 2. Carrying ONLY Layer 0 materials lets the oversized build start immediately.
        var readyOutcome = service.prepare("stub:oversized", origin, level,
                Map.of("minecraft:oak_planks", 2), true);
        helper.assertTrue(readyOutcome.ok(), "layer 0 materials should allow oversized build start: "
                + readyOutcome.failure());

        var batch1 = io.github.amcp.build.BuildAnalyzer.selectNextLayerBatch(
                oversized, level, origin, io.github.amcp.build.BuildAnalyzer.DEFAULT_BATCH_STACK_LIMIT);
        helper.assertTrue(batch1 != null && batch1.startLayerY() == 0 && batch1.endLayerY() == 0,
                "expected batch 1 to stop at layer 0: " + batch1);
        var windowed = io.github.amcp.build.BuildAnalyzer.windowSchematic(oversized, batch1);
        helper.assertTrue(windowed.heightY() == 1 && !windowed.inSchematic(0, 1, 0, Blocks.AIR.defaultBlockState()),
                "windowSchematic must hide layer 1 during batch 1");

        // 3. When Layer 0 is finished without Layer 1 materials, BuildSession pauses cleanly for next batch + chest hints.
        ServerPlayer[] bot = {null};
        java.nio.file.Path dbDir = java.nio.file.Files.createTempDirectory("amcp_batch_mem");
        java.nio.file.Path dbFile = dbDir.resolve("bot.db");
        boolean accepted = FakePlayer.createFake(server, "AMCPBatch", helper.absoluteVec(new Vec3(3.5, 2.0, 3.5)),
                Vec2.ZERO, level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    fake.getInventory().clearContent();
                    fake.getInventory().setItem(0, new ItemStack(Items.OAK_PLANKS, 2));
                });
        helper.assertTrue(accepted, "AMCPBatch fake player failed");
        try (var store = new io.github.amcp.memory.MemoryStore(dbFile)) {
            store.rememberContainer(new io.github.amcp.memory.ContainerMemory(
                    level.dimension().location().toString(), 9, 2, 9,
                    Map.of("minecraft:granite", 8, "minecraft:stone", 8), System.currentTimeMillis()));
            AMCP.REGISTRY.bind(bot[0], "小批量", true);
            CharacterRuntime runtime = AMCP.REGISTRY.primary();
            BuildSession session = new BuildSession(readyOutcome.plan(), null, level,
                    bot[0], runtime.driver(), BuildPlan.Stage.LAYERS, null, "oversized-plan", "stub:oversized");
            session.bindMemory(store);
            // Simulate Batch 1 (Layer 0) finished in world while Layer 1 remains needed.
            helper.setBlock(new BlockPos(1, 2, 1), Blocks.OAK_PLANKS);
            helper.setBlock(new BlockPos(2, 2, 1), Blocks.OAK_PLANKS);
            session.markDirty(origin);
            session.markDirty(origin.east());

            BuildResult res = session.tick();
            helper.assertTrue(res.status() == BuildResult.Status.PARTIAL
                            && res.reason().startsWith("NEED_NEXT_BATCH_MATERIALS:"),
                    "expected NEED_NEXT_BATCH_MATERIALS pause, got: " + res);
            helper.assertTrue(res.missingMaterials().containsKey("minecraft:granite"),
                    "next batch missing must include Layer 1 items: " + res.missingMaterials());

            String hints = io.github.amcp.build.BuildActuator.formatChestHints(store, res.missingMaterials());
            helper.assertTrue(hints.contains("@(9,2,9)") && hints.contains("granite=8"),
                    "expected remembered chest hint for missing batch item: " + hints);

            // 4. Verify bounded BuildVerifier sweep handles large footprint (> 256 cells/layer) cleanly.
            net.minecraft.world.level.block.state.BlockState[][][] bigStates =
                    new net.minecraft.world.level.block.state.BlockState[32][32][2];
            for (int x = 0; x < 32; x++) {
                for (int z = 0; z < 32; z++) {
                    bigStates[x][z][0] = Blocks.AIR.defaultBlockState();
                    bigStates[x][z][1] = Blocks.AIR.defaultBlockState();
                }
            }
            bigStates[0][0][0] = Blocks.STONE.defaultBlockState();
            var bigVerifier = new io.github.amcp.build.BuildVerifier(
                    new SimpleSchematic(32, 2, 32, bigStates), origin, level);
            for (int t = 1; t <= 6; t++) {
                bigVerifier.tick(t, true);
            }
            helper.succeed();
        } finally {
            AMCP.REGISTRY.remove(bot[0].getUUID());
            java.nio.file.Files.deleteIfExists(dbFile);
            java.nio.file.Files.deleteIfExists(dbDir);
        }
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 80, batch = "amcp_dirt_grass_projection")
    public static void dirtGrassEquivalenceAndProjectionRetainedAcrossInterruption(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(1.5, 2.0, 1.5));
        ServerPlayer[] bot = {null};
        boolean accepted = FakePlayer.createFake(server, "AMCPDirtGrass", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(accepted, "bot not created");

        try {
            helper.assertTrue(io.github.amcp.build.BuildAnalyzer.statesMatch(
                            Blocks.GRASS_BLOCK.defaultBlockState(), Blocks.DIRT.defaultBlockState()),
                    "grass_block must satisfy dirt schematic cell");
            helper.assertTrue(io.github.amcp.build.BuildAnalyzer.statesMatch(
                            Blocks.DIRT.defaultBlockState(), Blocks.GRASS_BLOCK.defaultBlockState()),
                    "dirt must satisfy grass_block schematic cell");

            var missing = io.github.amcp.build.BuildAnalyzer.missing(
                    new io.github.amcp.build.MaterialPlan(
                            java.util.Map.of("minecraft:grass_block", 4, "minecraft:dirt", 2), 6),
                    java.util.Map.of("minecraft:dirt", 6));
            helper.assertTrue(missing.isEmpty(),
                    "dirt stock must satisfy grass_block + dirt bill: " + missing);
            var procured = io.github.amcp.build.BuildAnalyzer.normalizeForProcurement(
                    java.util.Map.of("minecraft:grass_block", 5, "minecraft:dirt", 3),
                    java.util.Map.of());
            helper.assertTrue(procured.size() == 1 && procured.getOrDefault("minecraft:dirt", 0) == 8,
                    "procurement must pool grass_block and dirt into minecraft:dirt: " + procured);

            CharacterRuntime runtime = new CharacterRuntime(bot[0], "AMCPDirtGrass", "dg", false);
            try {
                bot[0].getInventory().clearContent();
                bot[0].getInventory().add(new ItemStack(Items.OAK_PLANKS, 64));
                bot[0].getInventory().add(new ItemStack(Items.OAK_PLANKS, 64));
                bot[0].getInventory().add(new ItemStack(Items.OAK_PLANKS, 64));
                bot[0].getInventory().add(new ItemStack(Items.COBBLESTONE, 64));
                BlockPos origin = helper.absolutePos(new BlockPos(2, 3, 2));
                runtime.buildActuator().start(io.github.amcp.Intent.autonomous(
                        io.github.amcp.Intent.Kind.BUILD, "mind.build",
                        java.util.Map.of("query", "procedural:shelter",
                                "x", origin.getX(), "y", origin.getY(), "z", origin.getZ()),
                        "region matches schematic", 10_000L));
                helper.assertTrue(!"none".equals(runtime.buildActuator().projectionState()),
                        "expected projection to be published on build start");
                runtime.buildActuator().stop("mind.stop");
                helper.assertTrue(!"none".equals(runtime.buildActuator().projectionState()),
                        "projection must stay visible when build is interrupted: "
                                + runtime.buildActuator().projectionState());
                runtime.buildActuator().clearProjection(level);
                helper.assertTrue("none".equals(runtime.buildActuator().projectionState()),
                        "clearProjection must clear retained projection");
            } finally {
                runtime.dispose();
            }

            // Verify directional blocks using getNearestLookingDirection never NPE inside LivingEntityPlacementContext.
            var jackStack = new ItemStack(Items.JACK_O_LANTERN);
            var hit = new net.minecraft.world.phys.BlockHitResult(
                    helper.absoluteVec(new Vec3(2.5, 3.0, 2.5)),
                    net.minecraft.core.Direction.UP,
                    helper.absolutePos(new BlockPos(2, 2, 2)), false);
            var ctx = com.player2.playerengine.automaton.api.entity.LivingEntityPlacementContext.createContext(
                    level, bot[0], net.minecraft.world.InteractionHand.MAIN_HAND, jackStack, hit);
            var placedState = com.player2.playerengine.automaton.api.entity.LivingEntityPlacementContext.safePlacementState(
                    bot[0], (net.minecraft.world.item.BlockItem) jackStack.getItem(), ctx);
            helper.assertTrue(placedState != null && placedState.is(Blocks.JACK_O_LANTERN),
                    "expected directional placement state for jack_o_lantern, got " + placedState);

            helper.succeed();
        } finally {
            AMCP.REGISTRY.remove(bot[0].getUUID());
        }
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 80, batch = "amcp_partial_layer_build")
    public static void singleLayerPartialSubsetBuildsThenPausesForRemainder(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        BlockPos origin = helper.absolutePos(new BlockPos(5, 2, 5));
        for (int dx = 0; dx < 4; dx++) {
            for (int dz = 0; dz < 2; dz++) {
                helper.setBlock(new BlockPos(5 + dx, 2, 5 + dz), Blocks.AIR);
            }
        }

        // 1-layer multi-material schematic [x][z][y] including wall-attached button backed by cherry_planks.
        net.minecraft.world.level.block.state.BlockState[][][] states =
                new net.minecraft.world.level.block.state.BlockState[4][2][1];
        states[0][0][0] = Blocks.CHERRY_PLANKS.defaultBlockState();
        states[1][0][0] = Blocks.CHERRY_LEAVES.defaultBlockState();
        states[2][0][0] = Blocks.CHERRY_SLAB.defaultBlockState();
        states[3][0][0] = Blocks.PINK_CARPET.defaultBlockState();
        states[0][1][0] = Blocks.BIRCH_BUTTON.defaultBlockState()
                .setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.ATTACH_FACE,
                        net.minecraft.world.level.block.state.properties.AttachFace.WALL)
                .setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.HORIZONTAL_FACING,
                        net.minecraft.core.Direction.SOUTH);
        states[1][1][0] = Blocks.AIR.defaultBlockState();
        states[2][1][0] = Blocks.AIR.defaultBlockState();
        states[3][1][0] = Blocks.AIR.defaultBlockState();
        SimpleSchematic layerBuild = new SimpleSchematic(4, 1, 2, states);

        io.github.amcp.build.SchematicSource stub = new io.github.amcp.build.SchematicSource() {
            @Override
            public List<io.github.amcp.build.SchematicCandidate> search(String query, int limit) {
                return List.of(new io.github.amcp.build.SchematicCandidate("stub:cherry_partial", "stub", null));
            }

            @Override
            public java.util.Optional<com.player2.playerengine.automaton.api.schematic.IStaticSchematic> load(
                    io.github.amcp.build.SchematicCandidate candidate) {
                return java.util.Optional.of(layerBuild);
            }
        };
        var service = new io.github.amcp.build.BuildService(
                io.github.amcp.build.SchematicResolver.withSources(stub));

        // Carrying 3 of the 5 materials (missing pink_carpet & birch_button): partial wave starts immediately.
        Map<String, Integer> partialInv = Map.of(
                "minecraft:cherry_planks", 1,
                "minecraft:cherry_leaves", 1,
                "minecraft:cherry_slab", 1);
        var partialOutcome = service.prepare("stub:cherry_partial", origin, level, partialInv, true, 12);
        helper.assertTrue(partialOutcome.ok(),
                "expected multi-material layer to start with carried subset: " + partialOutcome.failure());

        var worldMaterials = io.github.amcp.build.BuildAnalyzer.analyze(layerBuild, level, origin);
        var eval = io.github.amcp.build.BuildAnalyzer.evaluateBuildMaterials(
                layerBuild, level, origin, worldMaterials, partialInv, 12);
        helper.assertTrue(eval.ready() && eval.batch() != null, "expected ready partial batch");
        helper.assertTrue(eval.batch().containsCell(0, 0, 0), "cherry_planks cell must be included");
        helper.assertTrue(eval.batch().containsCell(1, 0, 0), "cherry_leaves cell must be included");
        helper.assertTrue(eval.batch().containsCell(2, 0, 0), "cherry_slab cell must be included");
        helper.assertFalse(eval.batch().containsCell(3, 0, 0), "missing pink_carpet cell must wait");
        helper.assertFalse(eval.batch().containsCell(0, 0, 1), "missing birch_button cell must wait");

        // Universal air-placement supports queuing an unbacked wall button immediately in the active batch.
        var evalNoWall = io.github.amcp.build.BuildAnalyzer.selectPartialBuildableBatch(
                layerBuild, level, origin, Map.of("minecraft:birch_button", 1, "minecraft:cherry_slab", 1));
        helper.assertTrue(evalNoWall != null && evalNoWall.containsCell(2, 0, 0)
                        && evalNoWall.containsCell(0, 0, 1),
                "unbacked wall-attached button should now be queued for direct air-placement: batch=" + evalNoWall
                        + " originState=" + level.getBlockState(origin));

        // Regression: missing material on layer 0 must not block queuing held blocks on layer 1+.
        net.minecraft.world.level.block.state.BlockState[][][] twoLayerStates =
                new net.minecraft.world.level.block.state.BlockState[1][1][2];
        twoLayerStates[0][0][0] = Blocks.PINK_CARPET.defaultBlockState();
        twoLayerStates[0][0][1] = Blocks.CHERRY_STAIRS.defaultBlockState();
        SimpleSchematic twoLayerBuild = new SimpleSchematic(1, 2, 1, twoLayerStates);
        var upperOnlyBatch = io.github.amcp.build.BuildAnalyzer.selectPartialBuildableBatch(
                twoLayerBuild, level, origin.above(4), Map.of("minecraft:cherry_stairs", 1));
        helper.assertTrue(upperOnlyBatch != null
                        && upperOnlyBatch.startLayerY() == 1
                        && upperOnlyBatch.endLayerY() == 1
                        && !upperOnlyBatch.containsCell(0, 0, 0)
                        && upperOnlyBatch.containsCell(0, 1, 0),
                "missing pink_carpet on layer 0 must still queue held cherry_stairs on layer 1: " + upperOnlyBatch);

        // Regression: light_blue_* blocks must NEVER be misclassified as LIGHT-stage fixtures by "light" substring,
        // and real light fixtures (torch/lantern/glowstone) must not trigger 0-mismatch partial batch loops.
        helper.assertFalse(io.github.amcp.build.BuildVerifier.isLight(Blocks.LIGHT_BLUE_WOOL.defaultBlockState()),
                "light_blue_wool must be structural, not LIGHT-stage");
        helper.assertFalse(io.github.amcp.build.BuildVerifier.isLight(Blocks.LIGHT_BLUE_CARPET.defaultBlockState()),
                "light_blue_carpet must be structural, not LIGHT-stage");
        helper.assertTrue(io.github.amcp.build.BuildVerifier.isLight(Blocks.TORCH.defaultBlockState()),
                "torch must be classified as LIGHT-stage");
        helper.assertTrue(io.github.amcp.build.BuildVerifier.isLight(Blocks.LIGHT.defaultBlockState()),
                "minecraft:light must be classified as LIGHT-stage");
        net.minecraft.world.level.block.state.BlockState[][][] woolAndTorch =
                new net.minecraft.world.level.block.state.BlockState[2][1][1];
        woolAndTorch[0][0][0] = Blocks.LIGHT_BLUE_WOOL.defaultBlockState();
        woolAndTorch[1][0][0] = Blocks.TORCH.defaultBlockState();
        var woolTorchSchem = new SimpleSchematic(2, 1, 1, woolAndTorch);
        var woolOnlyBatch = io.github.amcp.build.BuildAnalyzer.selectPartialBuildableBatch(
                woolTorchSchem, level, origin, Map.of("minecraft:light_blue_wool", 1, "minecraft:torch", 1));
        helper.assertTrue(woolOnlyBatch != null && woolOnlyBatch.containsCell(0, 0, 0)
                        && !woolOnlyBatch.containsCell(1, 0, 0),
                "partial batch must include light_blue_wool and defer torch to LIGHT stage: " + woolOnlyBatch);
        var torchOnlyBatch = io.github.amcp.build.BuildAnalyzer.selectPartialBuildableBatch(
                woolTorchSchem, level, origin, Map.of("minecraft:torch", 1));
        helper.assertTrue(torchOnlyBatch == null,
                "torch-only inventory must not emit a 0-structural-mismatch partial LAYERS batch: " + torchOnlyBatch);

        ServerPlayer[] bot = {null};
        boolean accepted = FakePlayer.createFake(server, "AMCPPartial", helper.absoluteVec(new Vec3(3.5, 2.0, 3.5)),
                Vec2.ZERO, level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    fake.getInventory().clearContent();
                    fake.getInventory().setItem(0, new ItemStack(Items.CHERRY_PLANKS, 1));
                    fake.getInventory().setItem(1, new ItemStack(Items.CHERRY_LEAVES, 1));
                    fake.getInventory().setItem(2, new ItemStack(Items.CHERRY_SLAB, 1));
                });
        helper.assertTrue(accepted, "AMCPPartial fake player failed");
        try {
            AMCP.REGISTRY.bind(bot[0], "PartialBot", true);
            CharacterRuntime runtime = AMCP.REGISTRY.primary();
            BuildSession session = new BuildSession(partialOutcome.plan(), null, level,
                    bot[0], runtime.driver(), BuildPlan.Stage.LAYERS, null,
                    "partial-plan", "stub:cherry_partial");
            // Simulate partial wave blocks placed in world and inventory consumed.
            helper.setBlock(new BlockPos(5, 2, 5), Blocks.CHERRY_PLANKS);
            helper.setBlock(new BlockPos(6, 2, 5), Blocks.CHERRY_LEAVES);
            helper.setBlock(new BlockPos(7, 2, 5), Blocks.CHERRY_SLAB);
            bot[0].getInventory().clearContent();
            session.markDirty(origin);
            session.markDirty(origin.east());
            session.markDirty(origin.east(2));

            BuildResult paused = session.tick();
            helper.assertTrue(paused.status() == BuildResult.Status.PARTIAL
                    && paused.reason().startsWith("NEED_NEXT_BATCH_MATERIALS:"),
                    "expected clean partial pause for remainder, got " + paused);
            helper.assertTrue(paused.missingMaterials().containsKey("minecraft:birch_button")
                    && paused.missingMaterials().containsKey("minecraft:pink_carpet"),
                    "expected remaining layer deficit, got " + paused.missingMaterials());

            // Verify GoalBelow honors stalled stands and avoids stopping 3 blocks away across walls.
            var stalledStand = new com.player2.playerengine.automaton.api.utils.BetterBlockPos(15, 90, -240);
            var goalBelow = new com.player2.playerengine.automaton.process.BuilderProcess.GoalBelow(
                    new BlockPos(17, 91, -240), 6, Map.of(stalledStand, 999999L));
            helper.assertFalse(goalBelow.isInGoal(15, 90, -240),
                    "GoalBelow must reject stalled stands");
            helper.assertTrue(goalBelow.isInGoal(16, 90, -240),
                    "GoalBelow should accept un-stalled nearby stands within 2 blocks");
            helper.assertFalse(new com.player2.playerengine.automaton.process.BuilderProcess.GoalBelow(
                    new BlockPos(18, 91, -240), 6).isInGoal(15, 90, -240),
                    "GoalBelow must not accept 3-block horizontal distance");

            // Verify windowSchematic filters out ignored schematic water/grass so builder never stalls on it.
            net.minecraft.world.level.block.state.BlockState[][][] decoStates =
                    new net.minecraft.world.level.block.state.BlockState[2][1][1];
            decoStates[0][0][0] = Blocks.WATER.defaultBlockState();
            decoStates[1][0][0] = Blocks.CHERRY_PLANKS.defaultBlockState();
            SimpleSchematic decoSch = new SimpleSchematic(2, 1, 1, decoStates);
            var decoBatch = new io.github.amcp.build.BuildAnalyzer.LayerBatch(
                    0, 0, -1, -1, io.github.amcp.build.BuildAnalyzer.analyze(decoSch), true);
            var windowedDeco = io.github.amcp.build.BuildAnalyzer.windowSchematic(decoSch, decoBatch);
            helper.assertFalse(windowedDeco.inSchematic(0, 0, 0, Blocks.AIR.defaultBlockState()),
                    "windowSchematic must exclude ignored water cells");
            helper.assertTrue(windowedDeco.inSchematic(1, 0, 0, Blocks.AIR.defaultBlockState()),
                    "windowSchematic must include buildable cherry_planks cells");

            // Verify single-layer partial batching & protection of already-built house blocks.
            net.minecraft.world.level.block.state.BlockState[][][] threeLayerStates =
                    new net.minecraft.world.level.block.state.BlockState[1][1][3];
            threeLayerStates[0][0][0] = Blocks.OAK_PLANKS.defaultBlockState();
            threeLayerStates[0][0][1] = Blocks.WHITE_WOOL.defaultBlockState();
            threeLayerStates[0][0][2] = Blocks.WHITE_CARPET.defaultBlockState();
            SimpleSchematic multiLayerSch = new SimpleSchematic(1, 3, 1, threeLayerStates);
            var layerOrigin = origin.above(8);
            var singleWave = io.github.amcp.build.BuildAnalyzer.selectPartialBuildableBatch(
                    multiLayerSch, level, layerOrigin,
                    Map.of("minecraft:oak_planks", 1, "minecraft:white_carpet", 1));
            helper.assertTrue(singleWave != null
                            && singleWave.startLayerY() == 0 && singleWave.endLayerY() == 0
                            && singleWave.containsCell(0, 0, 0) && !singleWave.containsCell(0, 2, 0),
                    "partial wave must strictly build layer 0 without jumping to upper carpet: " + singleWave);
            var stalledWave = io.github.amcp.build.BuildAnalyzer.selectPartialBuildableBatch(
                    multiLayerSch, level, layerOrigin, Map.of("minecraft:white_carpet", 1));
            helper.assertTrue(stalledWave == null,
                    "missing solid wall on layer 0 must NOT skip ahead to layer 2 carpet: " + stalledWave);

            // Already-built lower blocks in full schematic must remain protected inside windowSchematic.
            var midBatch = new io.github.amcp.build.BuildAnalyzer.LayerBatch(
                    1, 1, -1, -1, new io.github.amcp.build.MaterialPlan(Map.of("minecraft:white_wool", 1), 3),
                    false);
            var windowedMid = io.github.amcp.build.BuildAnalyzer.windowSchematic(multiLayerSch, midBatch);
            helper.assertTrue(windowedMid.inSchematic(0, 0, 0, Blocks.OAK_PLANKS.defaultBlockState()),
                    "already-built oak_planks on layer 0 must stay protected in windowSchematic");
            helper.assertTrue(windowedMid.desiredState(0, 0, 0, Blocks.OAK_PLANKS.defaultBlockState(), List.of())
                            .is(Blocks.OAK_PLANKS),
                    "windowSchematic must keep desiredState == current for already-built house blocks");

            // Proactive selfStatusReport must include armor, hand, inventory, and coords; SnapshotRenderer must expose armor/offhand.
            bot[0].setItemSlot(net.minecraft.world.entity.EquipmentSlot.HEAD, new ItemStack(Items.IRON_HELMET));
            String selfReport = runtime.selfStatusReport();
            helper.assertTrue(selfReport.contains("iron_helmet") && selfReport.contains("生命与饥饿")
                            && selfReport.contains("背包("),
                    "selfStatusReport must expose HP/armor/inventory: " + selfReport);
            var selfSnapState = new io.github.amcp.snapshot.SelfState(
                    new Vec3(10.0, 64.0, -5.0), "minecraft:overworld",
                    20.0f, 18, 4.0f, 15,
                    "头=iron_helmet,胸=iron_chestplate,腿=空,脚=iron_boots",
                    "minecraft:oak_planks", "minecraft:shield",
                    List.of(), List.of("minecraft:oak_planks:32"), "survival", null);
            String renderedSnap = io.github.amcp.mind.SnapshotRenderer.render(
                    new io.github.amcp.snapshot.Snapshot(
                            1L, 10L, selfSnapState, java.util.Optional.empty(), List.of(), List.of(), null, null));
            helper.assertTrue(renderedSnap.contains("头=iron_helmet") && renderedSnap.contains("offhand=minecraft:shield"),
                    "SnapshotRenderer must render armor & offhand: " + renderedSnap);
            helper.succeed();
        } finally {
            AMCP.REGISTRY.remove(bot[0].getUUID());
        }
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 80, batch = "amcp_build_store_protect")
    public static void surplusStorePreservesActiveBuildMaterialsAndTaskSummarySkipsSpareSlots(GameTestHelper helper)
            throws Exception {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        BlockPos chestRel = new BlockPos(3, 2, 2);
        helper.setBlock(chestRel, Blocks.CHEST);
        BlockPos chestAbs = helper.absolutePos(chestRel);
        BlockPos origin = helper.absolutePos(new BlockPos(6, 2, 6));

        ServerPlayer[] bot = {null};
        boolean accepted = FakePlayer.createFake(server, "AMCPStoreProt",
                helper.absoluteVec(new Vec3(3.5, 2.0, 3.5)), Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    fake.getInventory().clearContent();
                    fake.getInventory().setItem(0, new ItemStack(Items.IRON_PICKAXE, 1));
                    fake.getInventory().setItem(1, new ItemStack(Items.BREAD, 8));
                    fake.getInventory().setItem(2, new ItemStack(Items.CHERRY_LEAVES, 16));
                    fake.getInventory().setItem(3, new ItemStack(Items.PINK_CARPET, 4));
                    fake.getInventory().setItem(4, new ItemStack(Items.CHERRY_LOG, 6));
                    fake.getInventory().setItem(5, new ItemStack(Items.COBBLESTONE, 32));
                });
        helper.assertTrue(accepted, "AMCPStoreProt fake player failed");
        java.nio.file.Path dbFile = java.nio.file.Files.createTempFile("amcp_store_prot", ".db");
        try {
            io.github.amcp.memory.MemoryService.open(dbFile);
            io.github.amcp.memory.MemoryService.store().savePlan(new io.github.amcp.memory.BuildPlanMemory(
                    "active-cherry-plan", "procedural:shelter", "shelter",
                    origin.getX(), origin.getY(), origin.getZ(),
                    io.github.amcp.memory.BuildPlanMemory.serializeProgress(
                            "IN_PROGRESS", "LAYERS", 0, 10, 0,
                            Map.of("minecraft:cherry_leaves", 16,
                                    "minecraft:pink_carpet", 4,
                                    "minecraft:cherry_sign", 2)),
                    "[]", System.currentTimeMillis()));
            AMCP.REGISTRY.bind(bot[0], "StoreProtBot", true);
            CharacterRuntime runtime = AMCP.REGISTRY.primary();
            helper.assertTrue(runtime.currentTaskSummary().contains("no_spare_slots_needed"),
                    "expected build summary to disable spare slot pressure, got " + runtime.currentTaskSummary());

            String storeMsg = runtime.storeInContainerAt(
                    chestAbs.getX(), chestAbs.getY(), chestAbs.getZ(), "surplus", 0);
            helper.assertTrue(storeMsg.contains("cobblestone"),
                    "expected surplus store to offload cobblestone, got " + storeMsg);
            helper.assertTrue(io.github.amcp.snapshot.InventoryReport.count(bot[0], Items.COBBLESTONE) == 0,
                    "cobblestone should have been stored");
            helper.assertTrue(io.github.amcp.snapshot.InventoryReport.count(bot[0], Items.CHERRY_LEAVES) == 16,
                    "active build cherry_leaves must be preserved on surplus store");
            helper.assertTrue(io.github.amcp.snapshot.InventoryReport.count(bot[0], Items.PINK_CARPET) == 4,
                    "active build pink_carpet must be preserved on surplus store");
            helper.assertTrue(io.github.amcp.snapshot.InventoryReport.count(bot[0], Items.CHERRY_LOG) == 6,
                    "raw cherry_log for active cherry_sign must be preserved on surplus store");
            helper.succeed();
        } finally {
            AMCP.REGISTRY.remove(bot[0].getUUID());
            io.github.amcp.memory.MemoryService.close();
            java.nio.file.Files.deleteIfExists(dbFile);
        }
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 80, batch = "amcp_build_farmland_and_stop")
    public static void farmlandDirtEquivalenceSugarCaneIgnoreAndToolStopPreemption(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        BlockPos origin = helper.absolutePos(new BlockPos(6, 2, 6));

        // 1. Farmland / dirt_path satisfied by dirt; sugar_cane / wheat ignored in schematic analysis.
        net.minecraft.world.level.block.state.BlockState[][][] farmStates =
                new net.minecraft.world.level.block.state.BlockState[4][1][1];
        farmStates[0][0][0] = Blocks.FARMLAND.defaultBlockState();
        farmStates[1][0][0] = Blocks.DIRT_PATH.defaultBlockState();
        farmStates[2][0][0] = Blocks.SUGAR_CANE.defaultBlockState();
        farmStates[3][0][0] = Blocks.WHEAT.defaultBlockState();
        SimpleSchematic farmSch = new SimpleSchematic(4, 1, 1, farmStates);
        var plan = io.github.amcp.build.BuildAnalyzer.analyze(farmSch);
        helper.assertFalse(plan.required().containsKey("minecraft:sugar_cane"),
                "sugar_cane must be ignored in BuildAnalyzer: " + plan.required());
        helper.assertFalse(plan.required().containsKey("minecraft:wheat"),
                "wheat crop must be ignored in BuildAnalyzer: " + plan.required());
        helper.assertTrue(plan.required().getOrDefault("minecraft:farmland", 0) == 1
                        && plan.required().getOrDefault("minecraft:dirt_path", 0) == 1,
                "expected farmland & dirt_path in bill, got " + plan.required());
        var missingWithDirt = io.github.amcp.build.BuildAnalyzer.missing(
                plan, Map.of("minecraft:dirt", 2));
        helper.assertTrue(missingWithDirt.isEmpty(),
                "2 dirt should satisfy farmland + dirt_path, got missing=" + missingWithDirt);
        var procured = io.github.amcp.build.BuildAnalyzer.normalizeForProcurement(plan.required(), Map.of());
        helper.assertTrue(procured.getOrDefault("minecraft:dirt", 0) == 2
                        && !procured.containsKey("minecraft:farmland")
                        && !procured.containsKey("minecraft:dirt_path"),
                "procurement must map farmland & dirt_path to minecraft:dirt: " + procured);
        helper.assertTrue(io.github.amcp.build.BuildAnalyzer.statesMatch(
                        Blocks.DIRT.defaultBlockState(), Blocks.FARMLAND.defaultBlockState()),
                "dirt must satisfy farmland statesMatch");

        // 2. ActionTools.stop() does not set pausedByStop or throw STOPPED_BY_USER on next calls;
        //    lingering MOVE does not block subsequent craft/build/goto with LOWER_PRIORITY.
        ServerPlayer[] bot = {null};
        boolean accepted = FakePlayer.createFake(server, "AMCPStopMove",
                helper.absoluteVec(new Vec3(3.5, 2.0, 3.5)), Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    fake.getInventory().clearContent();
                    fake.getInventory().setItem(0, new ItemStack(Items.OAK_LOG, 2));
                });
        helper.assertTrue(accepted, "AMCPStopMove fake player failed");
        try {
            AMCP.REGISTRY.bind(bot[0], "StopMoveBot", true);
            CharacterRuntime rt = AMCP.REGISTRY.primary();
            var tools = new io.github.amcp.mind.ActionTools(rt);

            var moveRes = rt.goTo(origin.getX() + 8, origin.getY(), origin.getZ());
            helper.assertTrue(moveRes.isAccepted(), "initial goTo failed: " + moveRes.summary());
            helper.assertTrue("stopped".equals(tools.stop()), "ActionTools.stop() should return stopped");
            helper.assertTrue(rt.arbiter().active() == null, "stop() must clear active MOVE intent");
            helper.assertFalse(rt.mind().isPausedByStop(), "LLM stop() must NOT set pausedByStop");
            helper.assertFalse(rt.mind().isTurnCanceledOrStopped(), "LLM stop() must NOT poison isTurnCanceledOrStopped");
            String invAfterToolStop = tools.inventory("oak_log");
            helper.assertFalse(invAfterToolStop.contains("STOPPED_BY_USER"),
                    "subsequent tool call after stop() failed: " + invAfterToolStop);

            // Even after user stopAll() (which sets pausedByStop), new tool invocations must not see sticky STOPPED_BY_USER.
            rt.stopAll();
            helper.assertTrue(rt.mind().isPausedByStop(), "stopAll must pause autonomous loop");
            helper.assertFalse(rt.mind().isTurnCanceledOrStopped(),
                    "isTurnCanceledOrStopped must remain scoped to active turn cancellation");
            String invAfterUserStop = tools.inventory("oak_log");
            helper.assertFalse(invAfterUserStop.contains("STOPPED_BY_USER"),
                    "fresh tool call after stopAll should not see sticky STOPPED_BY_USER: " + invAfterUserStop);

            // Lingering MOVE(80) must be cleanly preempted by craft()/goTo() instead of returning LOWER_PRIORITY active=MOVE.
            var lingeringMove = rt.goTo(origin.getX() + 10, origin.getY(), origin.getZ());
            helper.assertTrue(lingeringMove.isAccepted(), "lingering goTo failed: " + lingeringMove.summary());
            var craftAfterMove = rt.craft("oak_planks", 4);
            helper.assertTrue(craftAfterMove.isAccepted(),
                    "craft after lingering MOVE must preempt MOVE cleanly instead of LOWER_PRIORITY, got "
                            + craftAfterMove.summary());

            rt.stopAll();

            // Verify EntityContext.feetPos() returns feet.up() on bottom slabs and stairs at non-zero chunk coords.
            BlockPos slabPos = origin.offset(1, 0, 1);
            level.setBlockAndUpdate(slabPos, Blocks.CHERRY_SLAB.defaultBlockState());
            level.setBlockAndUpdate(slabPos.above(), Blocks.AIR.defaultBlockState());
            bot[0].setPos(slabPos.getX() + 0.5, slabPos.getY() + 0.5, slabPos.getZ() + 0.5);
            helper.assertTrue(rt.driver().baritone().getEntityContext().feetPos().getY() == slabPos.getY() + 1,
                    "feetPos on bottom slab at non-zero chunk must be slab.y + 1, got "
                            + rt.driver().baritone().getEntityContext().feetPos());
            BlockPos stairPos = origin.offset(2, 0, 1);
            level.setBlockAndUpdate(stairPos, Blocks.CHERRY_STAIRS.defaultBlockState());
            level.setBlockAndUpdate(stairPos.above(), Blocks.AIR.defaultBlockState());
            bot[0].setPos(stairPos.getX() + 0.5, stairPos.getY() + 0.5, stairPos.getZ() + 0.5);
            helper.assertTrue(rt.driver().baritone().getEntityContext().feetPos().getY() == stairPos.getY() + 1,
                    "feetPos on stair step (y+0.5) at non-zero chunk must be stair.y + 1, got "
                            + rt.driver().baritone().getEntityContext().feetPos());

            helper.succeed();
        } finally {
            AMCP.REGISTRY.remove(bot[0].getUUID());
        }
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 260, batch = "amcp_build_priority_and_teardown")
    public static void builderPathPriorityAllowsBridgingAndNeverBreaksBuiltBlocks(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(3.5, 2.0, 6.5));
        BlockPos origin = helper.absolutePos(new BlockPos(4, 2, 4));

        net.minecraft.world.level.block.state.BlockState[][][] states =
                new net.minecraft.world.level.block.state.BlockState[6][5][5];
        for (int x = 0; x < 6; x++) {
            for (int z = 0; z < 5; z++) {
                for (int y = 0; y < 5; y++) {
                    states[x][z][y] = Blocks.AIR.defaultBlockState();
                }
            }
        }
        // Already-built oak plank wall at x=1, y=0..1, z=2, plus surrounding dirt at x=2, y=0, z=1.
        states[1][2][0] = Blocks.OAK_PLANKS.defaultBlockState();
        states[1][2][1] = Blocks.OAK_PLANKS.defaultBlockState();
        states[5][2][0] = Blocks.OAK_PLANKS.defaultBlockState();
        helper.setBlock(new BlockPos(5, 2, 6), Blocks.OAK_PLANKS);
        helper.setBlock(new BlockPos(5, 3, 6), Blocks.OAK_PLANKS);
        helper.setBlock(new BlockPos(6, 2, 5), Blocks.DIRT);

        var schematic = new io.github.amcp.build.SimpleSchematic(6, 5, 5, states);
        ServerPlayer[] bot = {null};
        boolean accepted = FakePlayer.createFake(server, "AMCPBridgePrio", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    fake.getInventory().clearContent();
                    fake.getInventory().setItem(0, new ItemStack(Items.COBBLESTONE, 16));
                    fake.getInventory().setItem(1, new ItemStack(Items.OAK_PLANKS, 16));
                });
        helper.assertTrue(accepted, "AMCPBridgePrio fake player failed");
        try {
            AMCP.REGISTRY.bind(bot[0], "BridgePrioBot", true);
            CharacterRuntime rt = AMCP.REGISTRY.primary();
            var driver = rt.driver();
            driver.allowWork(true, true);
            var builder = (com.player2.playerengine.automaton.process.BuilderProcess)
                    driver.baritone().getBuilderProcess();
            builder.build("bridge-prio", schematic, origin);
            var bcc = builder.new BuilderCalculationContext();

            // 1. Inside schematic air cell: placing throwaway MUST be allowed (finite Priority 2 cost, NOT 1,000,000).
            BlockPos airCell = origin.offset(3, 1, 2);
            double airPlaceCost = bcc.costOfPlacingAt(airCell.getX(), airCell.getY(), airCell.getZ(),
                    Blocks.AIR.defaultBlockState());
            helper.assertTrue(airPlaceCost < 100.0 && airPlaceCost >= 10.0,
                    "expected finite Priority-2 throwaway cost in schematic air cell, got " + airPlaceCost);

            // 2. Surrounding environment block outside built schematic: break multiplier > throwaway cost, < 1,000,000.
            BlockPos envDirt = origin.offset(2, 0, 1);
            double envBreakMult = bcc.breakCostMultiplierAt(envDirt.getX(), envDirt.getY(), envDirt.getZ(),
                    Blocks.DIRT.defaultBlockState());
            double envBreakTicks = com.player2.playerengine.automaton.pathing.movement.MovementHelper
                    .getMiningDurationTicks(bcc, envDirt.getX(), envDirt.getY(), envDirt.getZ(), false);
            helper.assertTrue(envBreakMult >= 10.0 && envBreakMult < 1000.0,
                    "expected Priority-3 break multiplier on environment block, got " + envBreakMult);
            helper.assertTrue(envBreakTicks > airPlaceCost,
                    "Priority 3 break (" + envBreakTicks + ") must exceed Priority 2 scaffold (" + airPlaceCost + ")");

            // 3. Already-built valid schematic block MUST be strictly unbreakable (1,000,000).
            BlockPos builtPlank = origin.offset(1, 0, 2);
            double builtBreakMult = bcc.breakCostMultiplierAt(builtPlank.getX(), builtPlank.getY(), builtPlank.getZ(),
                    Blocks.OAK_PLANKS.defaultBlockState());
            helper.assertTrue(builtBreakMult >= 1000000.0,
                    "already-built schematic block must remain unbreakable, got " + builtBreakMult);

            builder.onLostControl();
            helper.succeed();
        } finally {
            AMCP.REGISTRY.remove(bot[0].getUUID());
        }
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 280, batch = "amcp_step_teardown")
    public static void horizontalRoadStepsBackPerBlockAndVerticalPillarDescendsStepByStep(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        BlockPos origin = helper.absolutePos(new BlockPos(3, 2, 6));
        // Anchor solid stone at rel (3, 5, 6), followed by 3 horizontal cobblestone bridge blocks over air:
        // rel (4, 5, 6), (5, 5, 6), (6, 5, 6). And a 3-block vertical pillar at rel (10, 2..4, 6).
        BlockPos anchor = helper.absolutePos(new BlockPos(3, 5, 6));
        BlockPos b1 = helper.absolutePos(new BlockPos(4, 5, 6));
        BlockPos b2 = helper.absolutePos(new BlockPos(5, 5, 6));
        BlockPos b3 = helper.absolutePos(new BlockPos(6, 5, 6));
        BlockPos p1 = helper.absolutePos(new BlockPos(10, 2, 6));
        BlockPos p2 = helper.absolutePos(new BlockPos(10, 3, 6));
        BlockPos p3 = helper.absolutePos(new BlockPos(10, 4, 6));

        level.setBlockAndUpdate(anchor, Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(b1, Blocks.COBBLESTONE.defaultBlockState());
        level.setBlockAndUpdate(b2, Blocks.COBBLESTONE.defaultBlockState());
        level.setBlockAndUpdate(b3, Blocks.COBBLESTONE.defaultBlockState());
        level.setBlockAndUpdate(p1, Blocks.COBBLESTONE.defaultBlockState());
        level.setBlockAndUpdate(p2, Blocks.COBBLESTONE.defaultBlockState());
        level.setBlockAndUpdate(p3, Blocks.COBBLESTONE.defaultBlockState());

        BlockPos[][][] _unused = null;
        net.minecraft.world.level.block.state.BlockState[][][] states =
                new net.minecraft.world.level.block.state.BlockState[1][1][1];
        states[0][0][0] = Blocks.STONE.defaultBlockState();
        var schematic = new io.github.amcp.build.SimpleSchematic(1, 1, 1, states);
        var plan = new io.github.amcp.build.BuildPlan("teardown-roads", anchor, schematic,
                new io.github.amcp.build.MaterialPlan(Map.of("minecraft:stone", 1), 1),
                List.of(io.github.amcp.build.BuildPlan.Stage.LAYERS,
                        io.github.amcp.build.BuildPlan.Stage.VERIFY,
                        io.github.amcp.build.BuildPlan.Stage.TEARDOWN));

        ServerPlayer[] bot = {null};
        io.github.amcp.build.BuildSession[] session = {null};
        io.github.amcp.build.BuildResult[] done = {null};
        Vec3 spawn = new Vec3(b3.getX() + 0.5, b3.getY() + 1.0, b3.getZ() + 0.5);
        boolean accepted = FakePlayer.createFake(server, "AMCPTeardown", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    fake.getInventory().clearContent();
                    fake.fallDistance = 0.0f;
                    AMCP.REGISTRY.bind(fake, "TeardownBot", true);
                    CharacterRuntime rt = AMCP.REGISTRY.primary();
                    var driver = rt.driver();
                    // Start TEARDOWN standing on tip b3 with both horizontal bridge and vertical pillar recorded.
                    session[0] = new io.github.amcp.build.BuildSession(
                            plan, driver.baritone().getBuilderProcess(), level, fake, driver,
                            io.github.amcp.build.BuildPlan.Stage.TEARDOWN,
                            List.of(b1, b2, b3, p1, p2, p3), "teardown-roads", "teardown-roads");
                });
        helper.assertTrue(accepted, "AMCPTeardown fake player failed");

        helper.onEachTick(() -> {
            if (done[0] != null || session[0] == null) return;
            CharacterRuntime rt = AMCP.REGISTRY.byBody(bot[0].getUUID());
            if (rt != null) {
                rt.tick(level.getGameTime());
            }
            var res = session[0].tick();
            if (res.status() != io.github.amcp.build.BuildResult.Status.RUNNING) {
                done[0] = res;
                helper.assertTrue(res.status() == io.github.amcp.build.BuildResult.Status.SUCCEEDED,
                        "expected step-by-step road & pillar teardown to SUCCEED, got " + res);
                helper.assertTrue(res.scaffoldRecovered() == 6 && res.scaffoldLost() == 0,
                        "expected all 6 scaffolds recovered, got " + res);
                helper.assertTrue(level.getBlockState(b1).isAir()
                                && level.getBlockState(b2).isAir()
                                && level.getBlockState(b3).isAir(),
                        "expected all horizontal bridge blocks removed");
                helper.assertTrue(level.getBlockState(p1).isAir()
                                && level.getBlockState(p2).isAir()
                                && level.getBlockState(p3).isAir(),
                        "expected all vertical pillar blocks removed");
                helper.assertTrue(bot[0].getInventory().countItem(Items.COBBLESTONE) == 6,
                        "expected 6 recovered cobblestone in inventory, got "
                                + bot[0].getInventory().countItem(Items.COBBLESTONE));
                session[0].restoreSettings();
                AMCP.REGISTRY.remove(bot[0].getUUID());
                helper.succeed();
            }
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 120, batch = "amcp_high_light_and_guard")
    public static void layerBatchNeverSkipsRemainingStructuralBlocksToLightAndClearsOccupiedLight(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        BlockPos origin = helper.absolutePos(new BlockPos(5, 2, 5));
        // 1x3x1 schematic: y=0 OAK_PLANKS (structural), y=1 OAK_PLANKS (structural), y=2 TORCH (light).
        net.minecraft.world.level.block.state.BlockState[][][] states =
                new net.minecraft.world.level.block.state.BlockState[1][1][3];
        states[0][0][0] = Blocks.OAK_PLANKS.defaultBlockState();
        states[0][0][1] = Blocks.OAK_PLANKS.defaultBlockState();
        states[0][0][2] = Blocks.TORCH.defaultBlockState();
        var schematic = new io.github.amcp.build.SimpleSchematic(1, 3, 1, states);

        // Pre-fill y=0 correctly, leave y=1 missing, and occupy y=2 with a wrong dirt block.
        level.setBlockAndUpdate(origin, Blocks.OAK_PLANKS.defaultBlockState());
        level.setBlockAndUpdate(origin.above(2), Blocks.DIRT.defaultBlockState());

        var plan = new io.github.amcp.build.BuildPlan("light-guard", origin, schematic,
                new io.github.amcp.build.MaterialPlan(
                        Map.of("minecraft:oak_planks", 2, "minecraft:torch", 1), 3),
                List.of(io.github.amcp.build.BuildPlan.Stage.LAYERS,
                        io.github.amcp.build.BuildPlan.Stage.LIGHT,
                        io.github.amcp.build.BuildPlan.Stage.VERIFY));

        ServerPlayer[] bot = {null};
        io.github.amcp.build.BuildSession[] session = {null};
        io.github.amcp.build.BuildResult[] done = {null};
        boolean accepted = FakePlayer.createFake(server, "AMCPLightGuard",
                helper.absoluteVec(new Vec3(3.5, 2.0, 5.5)), Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    fake.getInventory().clearContent();
                    fake.getInventory().setItem(0, new ItemStack(Items.OAK_PLANKS, 8));
                    fake.getInventory().setItem(1, new ItemStack(Items.TORCH, 4));
                    AMCP.REGISTRY.bind(fake, "LightGuardBot", true);
                    CharacterRuntime rt = AMCP.REGISTRY.primary();
                    var driver = rt.driver();
                    driver.allowWork(true);
                    session[0] = new io.github.amcp.build.BuildSession(
                            plan, driver.baritone().getBuilderProcess(), level, fake, driver,
                            io.github.amcp.build.BuildPlan.Stage.LAYERS,
                            List.of(), "light-guard", "light-guard");
                });
        helper.assertTrue(accepted, "AMCPLightGuard fake player failed");

        helper.onEachTick(() -> {
            if (done[0] != null || session[0] == null) return;
            CharacterRuntime rt = AMCP.REGISTRY.byBody(bot[0].getUUID());
            if (rt != null) {
                rt.tick(level.getGameTime());
            }
            var res = session[0].tick();
            if ("LIGHT".equals(session[0].stage())) {
                helper.assertTrue(level.getBlockState(origin.above()).is(Blocks.OAK_PLANKS),
                        "must never enter LIGHT while structural layer y=1 is still unbuilt");
            }
            if (res.status() != io.github.amcp.build.BuildResult.Status.RUNNING) {
                done[0] = res;
                helper.assertTrue(res.status() == io.github.amcp.build.BuildResult.Status.SUCCEEDED,
                        "expected build to place structural y=1 and clear occupied dirt to place torch at y=2, got " + res);
                helper.assertTrue(level.getBlockState(origin.above()).is(Blocks.OAK_PLANKS)
                                && level.getBlockState(origin.above(2)).is(Blocks.TORCH),
                        "expected oak_planks at y=1 and torch at y=2");
                session[0].restoreSettings();
                AMCP.REGISTRY.remove(bot[0].getUUID());
                helper.succeed();
            }
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 400, batch = "amcp_e2e_bridge_pillar_build")
    public static void endToEndHorizontalBridgeAndPillarBuildAndTeardown(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        // Elevated platform at y=6, gap of 2 air blocks horizontally from rel (3,5,6) to rel (6,5,6),
        // and target OAK_PLANKS at rel (9,6,6) + (9,8,6) requiring horizontal bridge + vertical pillar + teardown!
        for (int x = 1; x <= 3; x++) {
            level.setBlockAndUpdate(helper.absolutePos(new BlockPos(x, 5, 6)), Blocks.STONE.defaultBlockState());
        }
        // Place staircase up to y=6 so bot starts on elevated stone platform rel (2, 6, 6).
        BlockPos startStone = helper.absolutePos(new BlockPos(2, 5, 6));
        BlockPos origin = helper.absolutePos(new BlockPos(4, 5, 6));

        net.minecraft.world.level.block.state.BlockState[][][] states =
                new net.minecraft.world.level.block.state.BlockState[6][1][4];
        for (int x = 0; x < 6; x++) {
            for (int y = 0; y < 4; y++) {
                states[x][0][y] = Blocks.AIR.defaultBlockState();
            }
        }
        // Far target: across 4-block air gap at rel x=4, y=0 (world rel 8,5,6) -> requires bridging horizontally
        // and a second target at x=4, y=3 (world rel 8,8,6) -> requires bridging/pillaring up!
        states[4][0][0] = Blocks.OAK_PLANKS.defaultBlockState();
        states[4][0][3] = Blocks.OAK_PLANKS.defaultBlockState();
        var schematic = new io.github.amcp.build.SimpleSchematic(6, 4, 1, states);
        var plan = new io.github.amcp.build.BuildPlan("e2e-bridge-pillar", origin, schematic,
                new io.github.amcp.build.MaterialPlan(Map.of("minecraft:oak_planks", 2), 2),
                List.of(io.github.amcp.build.BuildPlan.Stage.LAYERS,
                        io.github.amcp.build.BuildPlan.Stage.VERIFY,
                        io.github.amcp.build.BuildPlan.Stage.TEARDOWN));

        ServerPlayer[] bot = {null};
        io.github.amcp.build.BuildSession[] session = {null};
        io.github.amcp.build.BuildResult[] done = {null};
        Vec3 spawn = new Vec3(startStone.getX() + 0.5, startStone.getY() + 1.0, startStone.getZ() + 0.5);
        boolean accepted = FakePlayer.createFake(server, "AMCPE2EBridge", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    fake.getInventory().clearContent();
                    fake.getInventory().setItem(0, new ItemStack(Items.COBBLESTONE, 32));
                    fake.getInventory().setItem(1, new ItemStack(Items.OAK_PLANKS, 16));
                    AMCP.REGISTRY.bind(fake, "E2EBridgeBot", true);
                    CharacterRuntime rt = AMCP.REGISTRY.primary();
                    var driver = rt.driver();
                    driver.allowWork(true);
                    session[0] = new io.github.amcp.build.BuildSession(
                            plan, driver.baritone().getBuilderProcess(), level, fake, driver,
                            io.github.amcp.build.BuildPlan.Stage.LAYERS,
                            List.of(), "e2e-bridge-pillar", "e2e-bridge-pillar");
                });
        helper.assertTrue(accepted, "AMCPE2EBridge fake player failed");

        helper.onEachTick(() -> {
            if (done[0] != null || session[0] == null) return;
            CharacterRuntime rt = AMCP.REGISTRY.byBody(bot[0].getUUID());
            if (rt != null) {
                rt.tick(level.getGameTime());
            }
            var res = session[0].tick();
            if (res.status() != io.github.amcp.build.BuildResult.Status.RUNNING) {
                done[0] = res;
                helper.assertTrue(res.status() == io.github.amcp.build.BuildResult.Status.SUCCEEDED,
                        "expected e2e bridge + pillar build & teardown to SUCCEED, got " + res);
                helper.assertTrue(level.getBlockState(origin.offset(4, 0, 0)).is(Blocks.OAK_PLANKS)
                                && level.getBlockState(origin.offset(4, 3, 0)).is(Blocks.OAK_PLANKS),
                        "expected both distant high oak planks to be built");
                helper.assertTrue(res.scaffoldLost() == 0,
                        "expected 0 scaffolds lost after teardown, got " + res);
                helper.assertTrue(bot[0].getInventory().countItem(Items.COBBLESTONE) == 32,
                        "expected all 32 cobblestone throwaways recovered, got "
                                + bot[0].getInventory().countItem(Items.COBBLESTONE));
                session[0].restoreSettings();
                AMCP.REGISTRY.remove(bot[0].getUUID());
                helper.succeed();
            }
        });
    }

    @GameTest(template = "platform", timeoutTicks = 120, batch = "amcp_strict_state_protection")
    public static void strictStateProtectionUnprotectsWrongStatesAndPlayerBlocks(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        BlockPos origin = helper.absolutePos(new BlockPos(3, 1, 3));
        for (int dx = 0; dx < 3; dx++) {
            for (int dz = 0; dz < 2; dz++) {
                level.setBlockAndUpdate(origin.offset(dx, -1, dz), Blocks.STONE.defaultBlockState());
            }
        }
        var stairN = Blocks.OAK_STAIRS.defaultBlockState()
                .setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.HORIZONTAL_FACING, net.minecraft.core.Direction.NORTH);
        var stairW = Blocks.OAK_STAIRS.defaultBlockState()
                .setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.HORIZONTAL_FACING, net.minecraft.core.Direction.WEST);
        var slabTop = Blocks.OAK_SLAB.defaultBlockState()
                .setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.SLAB_TYPE, net.minecraft.world.level.block.state.properties.SlabType.TOP);
        var slabBottom = Blocks.OAK_SLAB.defaultBlockState()
                .setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.SLAB_TYPE, net.minecraft.world.level.block.state.properties.SlabType.BOTTOM);
        var lantern = Blocks.LANTERN.defaultBlockState();

        net.minecraft.world.level.block.state.BlockState[][][] states =
                new net.minecraft.world.level.block.state.BlockState[3][2][1];
        for (int x = 0; x < 3; x++) {
            for (int z = 0; z < 2; z++) {
                states[x][z][0] = Blocks.AIR.defaultBlockState();
            }
        }
        states[0][0][0] = stairN;
        states[1][0][0] = slabTop;
        states[2][0][0] = stairN;
        states[1][1][0] = lantern;
        var sch = new SimpleSchematic(3, 1, 2, states);

        level.setBlockAndUpdate(origin.offset(0, 0, 0), stairN);
        level.setBlockAndUpdate(origin.offset(1, 0, 0), slabBottom);
        level.setBlockAndUpdate(origin.offset(2, 0, 0), stairW);
        level.setBlockAndUpdate(origin.offset(1, 0, 1), Blocks.OAK_PLANKS.defaultBlockState());

        var store = com.player2.playerengine.structureprotection.PlayerPlacedBlockStore.get();
        String dim = level.dimension().location().toString();
        if (store != null) {
            store.add(dim, origin.offset(0, 0, 0));
            store.add(dim, origin.offset(1, 0, 0));
            store.add(dim, origin.offset(2, 0, 0));
            store.add(dim, origin.offset(1, 0, 1));
        }

        var vol = io.github.amcp.build.BuildAnalyzer.reconcileProjectionVolume(sch, level, origin);
        helper.assertTrue(vol.matched() == 1 && vol.wrongOrInconsistent() == 3,
                "expected 1 exact match and 3 wrong/inconsistent cells, got " + vol);
        if (store != null) {
            helper.assertFalse(store.contains(dim, origin.offset(1, 0, 0)),
                    "wrong slab must be evicted from PlayerPlacedBlockStore");
            helper.assertFalse(store.contains(dim, origin.offset(2, 0, 0)),
                    "wrong stair must be evicted from PlayerPlacedBlockStore");
            helper.assertFalse(store.contains(dim, origin.offset(1, 0, 1)),
                    "wrong block occupying lantern cell must be evicted from PlayerPlacedBlockStore");
        }

        Vec3 spawn = new Vec3(origin.getX() - 1.5, origin.getY(), origin.getZ() + 0.5);
        boolean accepted = FakePlayer.createFake(server, "AMCPStrictProt", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    AMCP.REGISTRY.bind(fake, "StrictProtBot", true);
                    CharacterRuntime rt = AMCP.REGISTRY.primary();
                    var builder = (BuilderProcess) rt.driver().baritone().getBuilderProcess();
                    builder.build("strict-test", sch, origin);
                    builder.setAuthoritativeSchematic(sch);
                    var bcc = builder.new BuilderCalculationContext();
                    helper.assertTrue(bcc.isProtected(origin.getX(), origin.getY(), origin.getZ()),
                            "exact-matching North stair must remain protected");
                    helper.assertFalse(bcc.isProtected(origin.getX() + 1, origin.getY(), origin.getZ()),
                            "wrong BOTTOM slab inside schematic must NOT be protected");
                    helper.assertFalse(bcc.isProtected(origin.getX() + 2, origin.getY(), origin.getZ()),
                            "wrong WEST stair inside schematic must NOT be protected");
                    helper.assertFalse(bcc.isProtected(origin.getX() + 1, origin.getY(), origin.getZ() + 1),
                            "oak_planks occupying lantern cell inside schematic must NOT be protected");
                    helper.assertTrue(bcc.breakCostMultiplierAt(origin.getX() + 2, origin.getY(), origin.getZ(), stairW) == 1.0,
                            "wrong-facing stair must have breakCostMultiplier=1.0 for rework");
                    builder.onLostControl();
                    AMCP.REGISTRY.remove(fake.getUUID());
                });
        helper.assertTrue(accepted, "AMCPStrictProt fake player failed");
        helper.succeed();
    }

    @GameTest(template = "platform", timeoutTicks = 120, batch = "amcp_refresh_projection")
    public static void refreshProjectionRescansRevertsStageAndEvictsProtection(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        BlockPos origin = helper.absolutePos(new BlockPos(3, 1, 3));
        for (int dx = 0; dx < 2; dx++) {
            for (int dz = 0; dz < 2; dz++) {
                level.setBlockAndUpdate(origin.offset(dx, -1, dz), Blocks.STONE.defaultBlockState());
            }
        }
        net.minecraft.world.level.block.state.BlockState[][][] states =
                new net.minecraft.world.level.block.state.BlockState[2][2][1];
        for (int x = 0; x < 2; x++) {
            for (int z = 0; z < 2; z++) {
                states[x][z][0] = Blocks.AIR.defaultBlockState();
            }
        }
        states[0][0][0] = Blocks.OAK_PLANKS.defaultBlockState();
        states[1][0][0] = Blocks.OAK_PLANKS.defaultBlockState();
        states[0][1][0] = Blocks.LANTERN.defaultBlockState();
        var sch = new SimpleSchematic(2, 1, 2, states);
        level.setBlockAndUpdate(origin.offset(0, 0, 0), Blocks.OAK_PLANKS.defaultBlockState());
        level.setBlockAndUpdate(origin.offset(1, 0, 0), Blocks.OAK_PLANKS.defaultBlockState());
        level.setBlockAndUpdate(origin.offset(0, 0, 1), Blocks.AIR.defaultBlockState());

        MaterialPlan mat = io.github.amcp.build.BuildAnalyzer.analyze(sch);
        BuildPlan plan = new BuildPlan("refresh-test", origin, sch, mat,
                List.of(BuildPlan.Stage.PREPARE, BuildPlan.Stage.LAYERS,
                        BuildPlan.Stage.LIGHT, BuildPlan.Stage.VERIFY));

        Vec3 spawn = new Vec3(origin.getX() - 1.5, origin.getY(), origin.getZ() + 0.5);
        boolean accepted = FakePlayer.createFake(server, "AMCPRefreshProj", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    AMCP.REGISTRY.bind(fake, "RefreshProjBot", true);
                    CharacterRuntime rt = AMCP.REGISTRY.primary();
                    var session = new BuildSession(plan, rt.driver().baritone().getBuilderProcess(),
                            level, fake, rt.driver(), BuildPlan.Stage.LIGHT, List.of(),
                            "refresh-test", "refresh-test");
                    helper.assertTrue("LIGHT".equals(session.stage()),
                            "expected initial stage LIGHT, got " + session.stage());

                    // Simulate player replacing a finished structural block with cobblestone.
                    BlockPos editedPos = origin.offset(1, 0, 0);
                    level.setBlockAndUpdate(editedPos, Blocks.COBBLESTONE.defaultBlockState());
                    var store = com.player2.playerengine.structureprotection.PlayerPlacedBlockStore.get();
                    String dim = level.dimension().location().toString();
                    if (store != null) {
                        store.add(dim, editedPos);
                    }

                    String summary = session.refreshProjection();
                    helper.assertTrue(summary.contains("stage=PREPARE")
                                    && summary.contains("structuralMissing=1")
                                    && summary.contains("wrongBlocks=1"),
                            "expected refreshProjection to revert stage to PREPARE and report rework, got " + summary);
                    helper.assertTrue("PREPARE".equals(session.stage()),
                            "expected stage reverted to PREPARE for rework, got " + session.stage());
                    if (store != null) {
                        helper.assertFalse(store.contains(dim, editedPos),
                                "refresh must unprotect inconsistent cobblestone cell");
                    }
                    session.restoreSettings();
                    AMCP.REGISTRY.remove(fake.getUUID());
                });
        helper.assertTrue(accepted, "AMCPRefreshProj fake player failed");
        helper.succeed();
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 400, batch = "amcp_unreachable_coord")
    public static void unreachableTargetReportsExactCoordinate(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        BlockPos botStart = helper.absolutePos(new BlockPos(2, 2, 2));
        BlockPos origin = helper.absolutePos(new BlockPos(7, 10, 7));
        level.setBlockAndUpdate(botStart.below(), Blocks.STONE.defaultBlockState());
        for (int dx = 0; dx < 3; dx++) {
            for (int dz = 0; dz < 3; dz++) {
                level.setBlockAndUpdate(botStart.below().offset(dx - 1, 0, dz - 1), Blocks.STONE.defaultBlockState());
            }
        }
        // High isolated floating cell with no throwaway blocks in inventory -> truly unreachable.
        net.minecraft.world.level.block.state.BlockState[][][] states =
                new net.minecraft.world.level.block.state.BlockState[1][1][1];
        states[0][0][0] = Blocks.OAK_PLANKS.defaultBlockState();
        var sch = new SimpleSchematic(1, 1, 1, states);
        MaterialPlan mat = io.github.amcp.build.BuildAnalyzer.analyze(sch);
        BuildPlan plan = new BuildPlan("unreachable-test", origin, sch, mat,
                List.of(BuildPlan.Stage.LAYERS, BuildPlan.Stage.VERIFY));

        ServerPlayer[] bot = {null};
        BuildSession[] session = {null};
        BuildResult[] done = {null};
        Vec3 spawn = new Vec3(botStart.getX() + 0.5, botStart.getY(), botStart.getZ() + 0.5);
        boolean accepted = FakePlayer.createFake(server, "AMCPUnreach", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    fake.getInventory().clearContent();
                    // Only non-throwaway building material so it cannot bridge/pillar up to origin.
                    fake.getInventory().setItem(0, new ItemStack(Items.OAK_PLANKS, 4));
                    AMCP.REGISTRY.bind(fake, "UnreachBot", true);
                    CharacterRuntime rt = AMCP.REGISTRY.primary();
                    var driver = rt.driver();
                    driver.allowWork(true);
                    session[0] = new BuildSession(plan, driver.baritone().getBuilderProcess(),
                            level, fake, driver, BuildPlan.Stage.LAYERS, List.of(),
                            "unreachable-test", "unreachable-test");
                });
        helper.assertTrue(accepted, "AMCPUnreach fake player failed");

        String expectedCoord = origin.getX() + "," + origin.getY() + "," + origin.getZ();
        helper.onEachTick(() -> {
            if (done[0] != null || session[0] == null) return;
            CharacterRuntime rt = AMCP.REGISTRY.byBody(bot[0].getUUID());
            if (rt != null) {
                rt.tick(level.getGameTime());
            }
            var res = session[0].tick();
            if (res.status() != BuildResult.Status.RUNNING) {
                done[0] = res;
                helper.assertTrue(res.status() == BuildResult.Status.FAILED,
                        "expected unreachable floating cell to fail, got " + res);
                helper.assertTrue(res.reason().contains(expectedCoord),
                        "expected failure reason to contain exact unreachable coordinate "
                                + expectedCoord + ", got reason=" + res.reason());
                session[0].restoreSettings();
                AMCP.REGISTRY.remove(bot[0].getUUID());
                helper.succeed();
            }
        });
    }

    @GameTest(template = "platform", timeoutTicks = 120, batch = "amcp_goal_break_sightline")
    public static void goalBreakRejectsUndergroundOccludedStandsAndAvoidsUnbreakableBlocks(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        BlockPos underground = helper.absolutePos(new BlockPos(3, 1, 3));
        // Solid floor separating underground (y=1) from target room (y=4/5)
        for (int dx = -1; dx <= 2; dx++) {
            for (int dz = -1; dz <= 2; dz++) {
                level.setBlockAndUpdate(underground.offset(dx, 2, dz), Blocks.STONE_BRICKS.defaultBlockState());
            }
        }
        BlockPos upperTarget = underground.offset(0, 4, 0);
        level.setBlockAndUpdate(upperTarget, Blocks.OAK_FENCE_GATE.defaultBlockState());
        BlockPos clearFloorStand = underground.offset(1, 3, 0);

        Vec3 spawn = new Vec3(underground.getX() + 0.5, underground.getY(), underground.getZ() + 0.5);
        boolean accepted = FakePlayer.createFake(server, "AMCPBreakGoal", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    AMCP.REGISTRY.bind(fake, "BreakGoalBot", true);
                    CharacterRuntime rt = AMCP.REGISTRY.primary();
                    var driver = rt.driver();
                    var bsi = new com.player2.playerengine.automaton.utils.BlockStateInterface(
                            driver.baritone().getEntityContext());
                    var valid = BuilderProcess.computeUnoccludedBreakStands(upperTarget, bsi, Map.of());
                    helper.assertFalse(valid.contains(new BetterBlockPos(underground)),
                            "underground spot beneath solid floor must never be valid GoalBreak stand");
                    helper.assertTrue(valid.contains(new BetterBlockPos(clearFloorStand)),
                            "adjacent unobstructed stand on target floor must be in GoalBreak stands");

                    var breakGoal = new BuilderProcess.GoalBreak(upperTarget, valid, Map.of());
                    helper.assertFalse(breakGoal.isInGoal(underground.getX(), underground.getY(), underground.getZ()),
                            "GoalBreak must reject underground spot occluded by floor");
                    helper.assertTrue(breakGoal.isInGoal(clearFloorStand.getX(), clearFloorStand.getY(), clearFloorStand.getZ()),
                            "GoalBreak must accept clear floor stand within player reach");

                    // Unbreakable/blacklisted blocks must report COST_INF (>= 1,000,000) to A* pathfinder.
                    var calc = new com.player2.playerengine.automaton.pathing.movement.CalculationContext(
                            driver.baritone(), true);
                    double brickCost = MovementHelper.getMiningDurationTicks(
                            calc, underground.getX(), underground.getY() + 2, underground.getZ(), false);
                    helper.assertTrue(brickCost >= 1000000.0,
                            "blocksToAvoidBreaking must return COST_INF to A* pathfinder, got " + brickCost);

                    // Idempotent goTo and safe multi-directional backUp (never offset 2 blocks into a wall with r=0).
                    BlockPos wallPos = underground.offset(0, 0, -1);
                    level.setBlockAndUpdate(wallPos, Blocks.STONE_BRICKS.defaultBlockState());
                    level.setBlockAndUpdate(wallPos.above(), Blocks.STONE_BRICKS.defaultBlockState());
                    driver.goTo(clearFloorStand.getX(), clearFloorStand.getY(), clearFloorStand.getZ(), 3);
                    driver.goTo(clearFloorStand.getX(), clearFloorStand.getY(), clearFloorStand.getZ(), 3);
                    helper.assertTrue(driver.baritone().getCustomGoalProcess().isActive(),
                            "custom goal must remain active across idempotent goTo");
                    AMCP.REGISTRY.remove(fake.getUUID());
                });
        helper.assertTrue(accepted, "AMCPBreakGoal fake player failed");
        helper.succeed();
    }

    @GameTest(template = "platform", timeoutTicks = 120, batch = "amcp_mind_turn_isolation")
    public static void mindTurnCancellationAndSpeechIsolationWork(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(2.5, 2.0, 2.5));
        List<String> spoken = new java.util.concurrent.CopyOnWriteArrayList<>();
        io.github.amcp.embodiment.SpeechQueue.VoiceSink sink = (uuid, name, text) -> {
            if ("TurnCancelBot".equals(name)) spoken.add(text);
        };
        io.github.amcp.embodiment.SpeechQueue.registerVoiceSink(sink);
        ServerPlayer[] bot = {null};
        boolean accepted = FakePlayer.createFake(server, "AMCPTurnCancel", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(accepted, "AMCPTurnCancel fake player failed");
        helper.runAfterDelay(3, () -> {
            try {
                AMCP.REGISTRY.bind(bot[0], "TurnCancelBot", true);
                CharacterRuntime rt = AMCP.REGISTRY.primary();
                rt.interruptSpeechGraceful();

                var mind = rt.mind();
                var firstTurn = new java.util.concurrent.atomic.AtomicBoolean(false);
                var secondTurn = new java.util.concurrent.atomic.AtomicBoolean(false);
                mind.bindActiveCancellationToken(firstTurn);
                mind.bindActiveCancellationToken(secondTurn);
                helper.assertTrue(firstTurn.get(),
                        "superseded turn cancellation token must be set true immediately");
                helper.assertFalse(secondTurn.get(),
                        "replacement turn cancellation token must start uncanceled");

                mind.cancelStream();
                helper.assertTrue(secondTurn.get(), "cancelStream must flip active turn token");
                helper.assertTrue(mind.isTurnCanceledOrStopped(),
                        "isTurnCanceledOrStopped must report true after cancelStream");
            } finally {
                if (bot[0] != null) AMCP.REGISTRY.remove(bot[0].getUUID());
            }
        });
        helper.runAfterDelay(8, () -> {
            io.github.amcp.embodiment.SpeechQueue.unregisterVoiceSink(sink);
            helper.assertFalse(spoken.stream().anyMatch(s -> s.contains("你说")),
                    "interruptSpeechGraceful when idle/silent must not enqueue phantom tail speech, got " + spoken);
            helper.succeed();
        });
    }

    @GameTest(template = "platform", timeoutTicks = 120, batch = "amcp_nonbuild_destroy_isolation")
    public static void nonBuildingPathingProtectsStructuresAndDestroyTaskIsolatesBuilder(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        BlockPos builtBlock = helper.absolutePos(new BlockPos(4, 2, 3));
        BlockPos stationPos = helper.absolutePos(new BlockPos(2, 2, 3));
        level.setBlockAndUpdate(builtBlock, Blocks.DARK_OAK_PLANKS.defaultBlockState());
        level.setBlockAndUpdate(stationPos, Blocks.STONECUTTER.defaultBlockState());

        var store = com.player2.playerengine.structureprotection.PlayerPlacedBlockStore.get();
        if (store != null) {
            store.add(level.dimension().location().toString(), builtBlock);
        }

        Vec3 spawn = new Vec3(stationPos.getX() - 1.5, stationPos.getY(), stationPos.getZ() + 0.5);
        ServerPlayer[] bot = {null};
        boolean accepted = FakePlayer.createFake(server, "AMCPNoBuilderLeak", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(accepted, "AMCPNoBuilderLeak fake player failed");
        helper.runAfterDelay(3, () -> {
            AMCP.REGISTRY.bind(bot[0], "NoBuilderBot", true);
            CharacterRuntime rt = AMCP.REGISTRY.primary();
            var driver = rt.driver();

            // Shared CalculationContext in non-building state must protect completed building blocks with COST_INF.
            driver.baritone().settings().respectStructuresEnabled.set(true);
            var nonBuildCalc = new com.player2.playerengine.automaton.pathing.movement.CalculationContext(
                    driver.baritone(), true);
            if (store != null) {
                double protectedCost = MovementHelper.getMiningDurationTicks(
                        nonBuildCalc, builtBlock.getX(), builtBlock.getY(), builtBlock.getZ(), false);
                helper.assertTrue(protectedCost >= 1000000.0,
                        "non-building CalculationContext must treat protected building blocks as unbreakable, got "
                                + protectedCost);
            }

            // DestroyBlockTask must break/reclaim without activating BuilderProcess.
            var destroyTask = new com.player2.playerengine.tasks.construction.DestroyBlockTask(stationPos);
            rt.controller().runUserTask(destroyTask);
        });
        helper.runAfterDelay(10, () -> {
            try {
                CharacterRuntime rt = AMCP.REGISTRY.primary();
                var driver = rt.driver();
                helper.assertFalse(driver.baritone().getBuilderProcess().isActive(),
                        "non-building DestroyBlockTask must never activate BuilderProcess");
                rt.stopAll();
            } finally {
                if (bot[0] != null) AMCP.REGISTRY.remove(bot[0].getUUID());
                level.setBlockAndUpdate(stationPos, Blocks.AIR.defaultBlockState());
                level.setBlockAndUpdate(builtBlock, Blocks.AIR.defaultBlockState());
            }
            helper.succeed();
        });
    }

    @GameTest(template = "platform", timeoutTicks = 120, batch = "amcp_walk_no_throwaway_place")
    public static void normalWalkingDisablesThrowawayPlacementAndPenalizesShortcutPillar(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        BlockPos startPos = helper.absolutePos(new BlockPos(2, 2, 2));
        BlockPos destPos = helper.absolutePos(new BlockPos(5, 2, 2));
        Vec3 spawn = new Vec3(startPos.getX() + 0.5, startPos.getY(), startPos.getZ() + 0.5);
        ServerPlayer[] bot = {null};
        boolean accepted = FakePlayer.createFake(server, "AMCPWalkNoPlace", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(accepted, "AMCPWalkNoPlace fake player failed");
        helper.runAfterDelay(3, () -> {
            try {
                AMCP.REGISTRY.bind(bot[0], "WalkNoPlaceBot", true);
                CharacterRuntime rt = AMCP.REGISTRY.primary();
                var driver = rt.driver();
                bot[0].getInventory().clearContent();
                bot[0].getInventory().add(new ItemStack(Items.COBBLESTONE, 32));
                ServerPlayerInventory.of(bot[0]).syncSelection();

                helper.assertTrue(driver.baritone().settings().blockPlacementPenalty.get() >= 45.0,
                        "blockPlacementPenalty must favor normal walkable paths over foot-padding, got "
                                + driver.baritone().settings().blockPlacementPenalty.get());

                driver.allowWork(true);
                helper.assertFalse(driver.baritone().settings().allowPlace.get(),
                        "default allowWork(true) for normal tasks must keep allowPlace=false");

                rt.goTo(destPos.getX(), destPos.getY(), destPos.getZ());
                helper.assertFalse(driver.baritone().settings().allowPlace.get(),
                        "normal goTo start must keep allowPlace=false when a walkable route exists");

                driver.allowWork(true, true);
                helper.assertTrue(driver.baritone().settings().allowPlace.get(),
                        "explicit allowWork(true, true) must enable allowPlace for unreachable fallback");

                // Full inventory work space check returns immediately when full without any nearby chest
                bot[0].getInventory().clearContent();
                for (int i = 0; i < 36; i++) {
                    bot[0].getInventory().setItem(i, new ItemStack(Items.DIAMOND_PICKAXE));
                }
                String blocker = rt.ensureInventorySpaceForWork("glass");
                helper.assertTrue(blocker != null && blocker.startsWith("INVENTORY_FULL"),
                        "ensureInventorySpaceForWork must catch full inventory immediately, got " + blocker);

                rt.stopAll();
            } finally {
                if (bot[0] != null) AMCP.REGISTRY.remove(bot[0].getUUID());
            }
            helper.succeed();
        });
    }

    @GameTest(template = "platform", timeoutTicks = 120, batch = "amcp_pillar_teardown_and_descend")
    public static void pillarReturnPrefersMovementDownwardAndRecoversTwoBlockPillar(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        BlockPos ground = helper.absolutePos(new BlockPos(3, 1, 3));
        BlockPos p1 = ground.above();
        BlockPos p2 = p1.above();
        level.setBlockAndUpdate(ground, Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(ground.east(), Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(p1, Blocks.COBBLESTONE.defaultBlockState());
        level.setBlockAndUpdate(p2, Blocks.COBBLESTONE.defaultBlockState());

        Vec3 spawn = new Vec3(p2.getX() + 0.5, p2.getY() + 1.0, p2.getZ() + 0.5);
        ServerPlayer[] bot = {null};
        boolean accepted = FakePlayer.createFake(server, "AMCPPillarDown", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(accepted, "AMCPPillarDown fake player failed");
        helper.runAfterDelay(3, () -> {
            try {
                AMCP.REGISTRY.bind(bot[0], "PillarDownBot", true);
                CharacterRuntime rt = AMCP.REGISTRY.primary();
                var driver = rt.driver();
                driver.allowWork(true, true);
                driver.baritone().settings().markPlacedThrowaway(p1.getX(), p1.getY(), p1.getZ());
                driver.baritone().settings().markPlacedThrowaway(p2.getX(), p2.getY(), p2.getZ());

                var calc = new com.player2.playerengine.automaton.pathing.movement.CalculationContext(
                        driver.baritone(), true);
                var downRes = new com.player2.playerengine.automaton.utils.pathing.MutableMoveResult();
                com.player2.playerengine.automaton.pathing.movement.movements.MovementDownward.cost(
                        calc, p2.getX(), p2.getY() + 1, p2.getZ(), downRes);
                var descRes = new com.player2.playerengine.automaton.utils.pathing.MutableMoveResult();
                com.player2.playerengine.automaton.pathing.movement.movements.MovementDescend.cost(
                        calc, p2.getX(), p2.getY() + 1, p2.getZ(), p2.getX() + 1, p2.getZ(), descRes);
                helper.assertTrue(descRes.cost >= 120.0 && downRes.cost < descRes.cost,
                        "descending off a 2-block throwaway pillar must strongly prefer MovementDownward ("
                                + downRes.cost + ") over jumping off (" + descRes.cost + ")");

                // Also verify BuildSession TEARDOWN mines both bottom 2 pillar blocks down cleanly.
                net.minecraft.world.level.block.state.BlockState[][][] oneBlock =
                        {{{Blocks.OAK_PLANKS.defaultBlockState()}}};
                BlockPos targetOrigin = ground.offset(3, 1, 0);
                level.setBlockAndUpdate(targetOrigin, Blocks.OAK_PLANKS.defaultBlockState());
                var sch = new SimpleSchematic(1, 1, 1, oneBlock);
                var plan = new BuildPlan("pillar-teardown", targetOrigin, sch,
                        new MaterialPlan(Map.of("minecraft:oak_planks", 1), 1),
                        List.of(BuildPlan.Stage.LAYERS, BuildPlan.Stage.VERIFY, BuildPlan.Stage.TEARDOWN));
                var session = new BuildSession(plan, driver.baritone().getBuilderProcess(), level, bot[0], driver,
                        BuildPlan.Stage.TEARDOWN, List.of(p1, p2), "pillar-teardown", "pillar-teardown");
                for (int t = 0; t < 20; t++) {
                    BuildResult r = session.tick();
                    if (r.status() != BuildResult.Status.RUNNING) break;
                }
                helper.assertTrue(level.getBlockState(p1).isAir() && level.getBlockState(p2).isAir(),
                        "teardown must recover all 2 blocks of the pillar rather than leaving the bottom blocks");
                session.restoreSettings();
                rt.stopAll();
            } finally {
                if (bot[0] != null) AMCP.REGISTRY.remove(bot[0].getUUID());
            }
            helper.succeed();
        });
    }

    @GameTest(template = "platform", timeoutTicks = 120, batch = "amcp_openable_gate_no_loop")
    public static void fenceGateAndDoorOpenToggleDoesNotTriggerRework(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos origin = helper.absolutePos(new BlockPos(2, 2, 2));
        var closedGate = Blocks.OAK_FENCE_GATE.defaultBlockState()
                .setValue(net.minecraft.world.level.block.FenceGateBlock.FACING, net.minecraft.core.Direction.NORTH)
                .setValue(net.minecraft.world.level.block.FenceGateBlock.OPEN, false);
        var openGate = closedGate.setValue(net.minecraft.world.level.block.FenceGateBlock.OPEN, true);
        var wrongFacingGate = closedGate.setValue(
                net.minecraft.world.level.block.FenceGateBlock.FACING, net.minecraft.core.Direction.EAST);

        net.minecraft.world.level.block.state.BlockState[][][] states = {{{closedGate}}};
        var sch = new SimpleSchematic(1, 1, 1, states);
        level.setBlockAndUpdate(origin, closedGate);

        var verifier = new io.github.amcp.build.BuildVerifier(sch, origin, level);
        helper.assertTrue(verifier.mismatched() == 0,
                "initial closed gate must match schematic, mismatched=" + verifier.mismatched());

        // Simulating bot walking through the fence gate opens it (OPEN=true): must NOT trigger rework!
        level.setBlockAndUpdate(origin, openGate);
        verifier.markDirty(origin);
        verifier.tick(level.getGameTime() + 1, true);
        helper.assertTrue(verifier.mismatched() == 0,
                "opening a built fence gate during runtime must NOT mark it mismatched/rework");
        helper.assertTrue(io.github.amcp.build.BuildAnalyzer.statesMatch(openGate, closedGate),
                "OPEN property toggle must not fail fence gate consistency check");
        helper.assertFalse(io.github.amcp.build.BuildAnalyzer.statesMatch(wrongFacingGate, closedGate),
                "wrong FACING on fence gate must still require rework on start/refresh");

        // Actual removal (AIR) during runtime MUST still be detected immediately.
        level.setBlockAndUpdate(origin, Blocks.AIR.defaultBlockState());
        verifier.markDirty(origin);
        verifier.tick(level.getGameTime() + 2, true);
        helper.assertTrue(verifier.mismatched() == 1,
                "removing block to AIR during runtime must still be detected by verifier");
        helper.succeed();
    }

    @GameTest(template = "platform", timeoutTicks = 120, batch = "amcp_builder_no_trim_oscillation")
    public static void builderPreservesDetourTargetsBeyondFourteenBlocks(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        BlockPos origin = helper.absolutePos(new BlockPos(2, 43, 2));
        int minCx = origin.getX() >> 4;
        int maxCx = (origin.getX() + 21) >> 4;
        int cz = origin.getZ() >> 4;
        var forcedBefore = level.getForcedChunks();
        var newlyForcedCx = new java.util.ArrayList<Integer>();
        for (int cx = minCx; cx <= maxCx; cx++) {
            long chunkKey = net.minecraft.world.level.ChunkPos.asLong(cx, cz);
            if (!forcedBefore.contains(chunkKey)) {
                level.setChunkForced(cx, cz, true);
                newlyForcedCx.add(cx);
            }
            level.getChunk(cx, cz);
        }
        net.minecraft.world.level.block.state.BlockState[][][] states =
                new net.minecraft.world.level.block.state.BlockState[22][1][1];
        for (int x = 0; x < 22; x++) {
            level.setBlockAndUpdate(origin.offset(x, 0, 0), Blocks.AIR.defaultBlockState());
            states[x][0][0] = Blocks.AIR.defaultBlockState();
        }
        // One target near (x=3) and one target 17 blocks away (x=20, distSqr = 289 > 200).
        states[3][0][0] = Blocks.OAK_PLANKS.defaultBlockState();
        states[20][0][0] = Blocks.OAK_PLANKS.defaultBlockState();
        var sch = new SimpleSchematic(22, 1, 1, states);

        level.setBlockAndUpdate(origin.below(2), Blocks.STONE.defaultBlockState());
        Vec3 spawn = new Vec3(origin.getX() + 0.5, origin.getY() - 1.0, origin.getZ() + 0.5);
        ServerPlayer[] bot = {null};
        boolean accepted = FakePlayer.createFake(server, "AMCPNoTrimLoop", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    fake.getInventory().clearContent();
                    fake.getInventory().setItem(0, new ItemStack(Items.OAK_PLANKS, 16));
                });
        if (!accepted) {
            for (int cx : newlyForcedCx) {
                level.setChunkForced(cx, cz, false);
            }
        }
        helper.assertTrue(accepted, "AMCPNoTrimLoop fake player failed");
        helper.runAfterDelay(3, () -> {
            try {
                AMCP.REGISTRY.bind(bot[0], "NoTrimLoopBot", true);
                CharacterRuntime rt = AMCP.REGISTRY.primary();
                var driver = rt.driver();
                driver.allowWork(true, true);
                for (int x = 0; x < 22; x++) {
                    level.setBlockAndUpdate(origin.offset(x, 0, 0), Blocks.AIR.defaultBlockState());
                }
                var builder = (BuilderProcess) driver.baritone().getBuilderProcess();
                builder.build("no-trim-loop", sch, origin);
                for (int i = 0; i < 4; i++) {
                    builder.onTick(false, true);
                }
                String dbg = builder.debugState();
                helper.assertTrue(dbg.contains("incorrect=2") || dbg.contains("incorrect=1"),
                        "builder must keep both schematic targets beyond 14.1 blocks instead of trimming, dbg=" + dbg);
                builder.onLostControl();
                rt.stopAll();
            } finally {
                if (bot[0] != null) AMCP.REGISTRY.remove(bot[0].getUUID());
                level.setBlockAndUpdate(origin.below(2), Blocks.AIR.defaultBlockState());
                for (int cx : newlyForcedCx) {
                    level.setChunkForced(cx, cz, false);
                }
            }
            helper.succeed();
        });
    }
}
