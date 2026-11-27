package io.github.amcp;

import com.player2.playerengine.automaton.api.Settings;
import com.player2.playerengine.automaton.api.pathing.goals.GoalRunAway;
import com.player2.playerengine.automaton.api.utils.Rotation;
import com.player2.playerengine.automaton.api.utils.RotationUtils;
import com.player2.playerengine.automaton.api.utils.input.Input;
import com.player2.playerengine.automaton.behavior.LookBehavior;
import com.player2.playerengine.automaton.pathing.movement.CalculationContext;
import com.player2.playerengine.automaton.pathing.movement.MovementHelper;
import com.player2.playerengine.automaton.pathing.movement.movements.MovementAscend;
import com.player2.playerengine.automaton.pathing.movement.movements.MovementTraverse;
import com.player2.playerengine.automaton.utils.BlockStateInterface;
import com.player2.playerengine.automaton.utils.InputOverrideHandler;
import com.player2.playerengine.automaton.utils.ToolSet;
import com.player2.playerengine.automaton.utils.pathing.MutableMoveResult;
import com.player2.playerengine.util.baritone.GoalDodgeProjectiles;
import com.player2.playerengine.util.helpers.EntityHelper;
import dev.anvilcraft.rg.sd.entity.FakePlayer;
import io.github.amcp.memory.MemoryStore;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.monster.Spider;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.storage.loot.BuiltInLootTables;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.nio.file.Files;
import java.nio.file.Path;

/** GameTests for r54: Lootr/unopened loot chest detection, JEI U-key, gear tag, auto-OP teleport, and dying spider fix. */
@GameTestHolder(AMCP.MODID)
@PrefixGameTestTemplate(false)
public final class ModpackSalienceGameTests {

    @GameTest(template = "platform", timeoutTicks = 100, batch = "amcp_salience_r54")
    public static void salienceLootAutoOpAndDyingMobRegression(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(2.5, 2.0, 2.5));
        ServerPlayer[] bot = {null};
        boolean accepted = FakePlayer.createFake(server, "AMCPSalienceR54", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(accepted, "salience test fake player was not created");

        helper.runAfterDelay(5, () -> {
            if (bot[0] == null) {
                helper.fail("salience test fake player not ready");
                return;
            }
            Path tempDb = server.getServerDirectory().resolve("amcp-salience-gametest.db");
            try (MemoryStore store = new MemoryStore(tempDb)) {
                bot[0].getInventory().clearContent();

                // 1. Auto-OP check
                CharacterLifecycleManager.ensureBotOp(server, bot[0]);
                helper.assertTrue(server.getPlayerList().isOp(bot[0].getGameProfile()),
                        "ensureBotOp should grant OP to AI body");

                // 2. Unopened loot chest (anti-cheat s11.9 preservation + Tier-S + surveyArea)
                BlockPos chestRel = new BlockPos(3, 2, 3);
                helper.setBlock(chestRel, Blocks.CHEST);
                ChestBlockEntity chest = helper.getBlockEntity(chestRel);
                helper.assertTrue(chest != null, "chest entity missing");
                chest.setLootTable(BuiltInLootTables.SIMPLE_DUNGEON, 42L);
                BlockPos chestAbs = helper.absolutePos(chestRel);

                helper.assertTrue(AmcpContainer.isStorageContainer(level, chestAbs),
                        "loot chest must count as storage container");
                helper.assertTrue(AmcpContainer.isUnopenedLootContainer(level, chestAbs),
                        "loot-table chest must count as unopened loot container");
                helper.assertTrue(ModpackSalienceEngine.classifyBlock(
                                level, chestAbs, level.getBlockState(chestAbs), chest)
                        == ModpackSalienceEngine.SalienceTier.TIER_S,
                        "loot chest must classify as TIER_S");

                String survey = ModpackSalienceEngine.surveyArea(bot[0], store, 16);
                helper.assertTrue(survey.contains("[未开启箱子!]"),
                        "surveyArea should flag unopened loot chest: " + survey);
                helper.assertTrue(chest.getLootTable() != null,
                        "surveyArea must never unpack lootTable prematurely");

                // 3. Value upgrade tag & JEI U-key reverse uses
                String weaponTag = ModpackSalienceEngine.describeItemValueTag(bot[0], new ItemStack(Items.DIAMOND_SWORD));
                helper.assertTrue(weaponTag.contains("上位武器"),
                        "diamond sword should be tagged as weapon upgrade: " + weaponTag);
                String uses = ModpackSalienceEngine.formatItemUses(
                        bot[0], level.getRecipeManager(), level.registryAccess(), Items.IRON_INGOT, 5);
                helper.assertTrue(!uses.isBlank() && uses.contains("【用途(JEI U键)"),
                        "iron ingot should expose JEI U-key reverse uses: " + uses);

                // 4. Waypoint mark & OP teleport
                helper.setBlock(new BlockPos(1, 1, 1), Blocks.STONE);
                helper.setBlock(new BlockPos(1, 2, 1), Blocks.AIR);
                helper.setBlock(new BlockPos(1, 3, 1), Blocks.AIR);
                BlockPos targetAbs = helper.absolutePos(new BlockPos(1, 2, 1));
                String mark = ModpackWaypointBridge.manageWaypoints(
                        bot[0], store, null, "mark", "测试家",
                        targetAbs.getX(), targetAbs.getY(), targetAbs.getZ());
                helper.assertTrue(mark.startsWith("SUCCEEDED"), "waypoint mark failed: " + mark);
                String tp = ModpackWaypointBridge.teleportToWaypoint(
                        bot[0], null, store, null, "测试家", 0, 0, 0);
                helper.assertTrue(tp.startsWith("SUCCEEDED"), "waypoint teleport failed: " + tp);
                helper.assertTrue(bot[0].blockPosition().distSqr(targetAbs) <= 4.0,
                        "bot should arrive near teleport target " + targetAbs + ", got " + bot[0].blockPosition());

                // 5. Post-kill dying spider guard
                Spider spider = EntityType.SPIDER.create(level);
                helper.assertTrue(spider != null, "spider creation failed");
                spider.setPos(spawn.x + 2.0, spawn.y, spawn.z);
                spider.deathTime = 5;
                helper.assertFalse(EntityHelper.isProbablyHostileToPlayer(null, spider),
                        "dying spider (deathTime > 0) must not be considered hostile");

                helper.succeed();
            } catch (Exception error) {
                throw new RuntimeException(error);
            } finally {
                if (bot[0] != null) {
                    server.getPlayerList().deop(bot[0].getGameProfile());
                    AMCP.REGISTRY.remove(bot[0].getUUID());
                }
                try {
                    Files.deleteIfExists(tempDb);
                } catch (Exception cleanupErr) {
                    AMCP.LOG.warn("[AMCP] cleanup tempDb {} failed: {}", tempDb, cleanupErr.toString());
                }
            }
        });
    }

    @GameTest(template = "platform", timeoutTicks = 120, batch = "amcp_walking_r55")
    public static void smoothWalkingSprintAndHazardAvoidance(GameTestHelper helper) {
        helper.assertTrue(MovementHelper.avoidWalkingInto(Blocks.CACTUS.defaultBlockState()),
                "cactus must be avoided when walking");
        helper.assertTrue(MovementHelper.avoidWalkingInto(Blocks.SWEET_BERRY_BUSH.defaultBlockState()),
                "sweet berry bush must be avoided when walking");
        helper.assertTrue(MovementHelper.avoidWalkingInto(Blocks.WITHER_ROSE.defaultBlockState()),
                "wither rose must be avoided when walking");
        helper.assertTrue(MovementHelper.avoidWalkingInto(Blocks.CAMPFIRE.defaultBlockState()),
                "campfire must be avoided when walking");
        helper.assertFalse(MovementHelper.canWalkOn(null, 0, 0, 0, Blocks.CACTUS.defaultBlockState(), null),
                "cactus must not be considered walkable ground");
        helper.assertFalse(MovementHelper.canWalkOn(null, 0, 0, 0, Blocks.SWEET_BERRY_BUSH.defaultBlockState(), null),
                "sweet berry bush must not be considered walkable ground");

        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(2.5, 2.0, 2.5));
        ServerPlayer[] bot = {null};
        boolean accepted = FakePlayer.createFake(server, "AMCPWalkR55", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(accepted, "walking test fake player was not created");

        helper.runAfterDelay(5, () -> {
            if (bot[0] == null) {
                helper.fail("walking test fake player not ready");
                return;
            }
            try {
                TestCharacter tc = new TestCharacter().body(bot[0]);
                PuppetDriver driver = new PuppetDriver(bot[0], tc);
                helper.assertTrue(driver.baritone().settings().randomLooking.get() == 0.0,
                        "randomLooking must be 0.0 to eliminate yaw jitter");
                helper.assertTrue(driver.baritone().settings().randomLooking113.get() == 0.0,
                        "randomLooking113 must be 0.0 to eliminate yaw jitter");

                // 1. clearKeysKeepingSprint must preserve active sprinting across movement ticks.
                bot[0].setSprinting(true);
                driver.baritone().getInputOverrideHandler().clearKeysKeepingSprint();
                helper.assertTrue(bot[0].isSprinting(),
                        "clearKeysKeepingSprint must not kill active sprint every tick");

                // 2. applyInputs preserves sprint while moving forward and clears sprint when idle.
                driver.baritone().getInputOverrideHandler().setInputForceState(Input.MOVE_FORWARD, true);
                driver.baritone().getInputOverrideHandler().setInputForceState(Input.SPRINT, true);
                driver.applyInputs();
                helper.assertTrue(bot[0].isSprinting(),
                        "applyInputs must preserve sprint during forward movement");

                driver.baritone().getInputOverrideHandler().clearAllKeys();
                driver.applyInputs();
                helper.assertFalse(bot[0].isSprinting(),
                        "applyInputs must clear sprint when keys stop");

                // 3. r56: Hazardous plants must not be walkable/passable & adjacent cactus adds penalty.
                Settings baritoneSettings = driver.baritone().settings();
                helper.assertFalse(MovementHelper.canWalkThrough(null, 0, 0, 0, Blocks.CACTUS.defaultBlockState(), baritoneSettings),
                        "cactus must not be canWalkThrough");
                helper.assertFalse(MovementHelper.canWalkThrough(null, 0, 0, 0, Blocks.SWEET_BERRY_BUSH.defaultBlockState(), baritoneSettings),
                        "sweet berry bush must not be canWalkThrough");
                helper.assertFalse(MovementHelper.fullyPassable(level, BlockPos.ZERO, Blocks.CACTUS.defaultBlockState()),
                        "cactus must not be fullyPassable");
                helper.assertFalse(MovementHelper.fullyPassable(level, BlockPos.ZERO, Blocks.SWEET_BERRY_BUSH.defaultBlockState()),
                        "sweet berry bush must not be fullyPassable");

                BlockPos cactusRel = new BlockPos(4, 2, 4);
                helper.setBlock(cactusRel.below(), Blocks.SAND);
                helper.setBlock(cactusRel, Blocks.CACTUS);
                BlockPos adjAbs = helper.absolutePos(cactusRel).east();
                double adjPenalty = MovementHelper.adjacentHazardPenalty(
                        new BlockStateInterface(level), adjAbs.getX(), adjAbs.getY(), adjAbs.getZ());
                helper.assertTrue(adjPenalty > 0.0, "adjacent cactus tile must carry hazard penalty, got " + adjPenalty);

                // 4. r56: ToolSet pathing calculation includes main inventory when allowInventory=true.
                bot[0].getInventory().clearContent();
                for (int s = 0; s < 9; s++) {
                    bot[0].getInventory().setItem(s, new ItemStack(Items.STICK, 1));
                }
                bot[0].getInventory().setItem(15, new ItemStack(Items.STONE_PICKAXE, 1));
                ToolSet ts = new ToolSet(bot[0]);
                helper.assertTrue(ts.getBestSlot(Blocks.STONE, false, true) == 15,
                        "pathing ToolSet should find pickaxe in slot 15, got " + ts.getBestSlot(Blocks.STONE, false, true));

                helper.succeed();
            } catch (Exception error) {
                throw new RuntimeException(error);
            } finally {
                if (bot[0] != null) {
                    AMCP.REGISTRY.remove(bot[0].getUUID());
                }
            }
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 280, batch = "amcp_perf_r56")
    public static void r56SmoothWalkFastMineAndScanPerf(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        for (int x = 1; x <= 13; x++) {
            for (int z = 5; z <= 9; z++) {
                for (int y = 1; y <= 4; y++) {
                    helper.setBlock(new BlockPos(x, y, z), Blocks.STONE);
                }
                for (int y = 5; y <= 7; y++) {
                    helper.setBlock(new BlockPos(x, y, z), Blocks.AIR);
                }
            }
        }
        Vec3 spawn = helper.absoluteVec(new Vec3(2.5, 5.0, 7.5));
        BlockPos walkDest = helper.absolutePos(new BlockPos(11, 5, 7));
        BlockPos stoneMinePos = helper.absolutePos(new BlockPos(13, 5, 7));
        BlockPos buriedTarget = helper.absolutePos(new BlockPos(8, 3, 7));

        ServerPlayer[] bot = {null};
        boolean accepted = FakePlayer.createFake(server, "AMCPPerfR56", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(accepted, "r56 perf fake player was not created");

        TestCharacter[] tcHolder = {null};
        PuppetDriver[] driverHolder = {null};
        CharacterRuntime[] rtHolder = {null};
        Intent[] buriedIntentHolder = {null};
        int[] state = {0, 0, 0, 0, 0}; // [phase, walkTicks, sawSprint(1)/sawImpulse(2), mineTicks, buriedTicks]
        final int[] mineSetupDone = {0};

        helper.runAfterDelay(5, () -> {
            if (bot[0] == null) {
                helper.fail("r56 perf fake player not ready");
                return;
            }
            bot[0].getInventory().clearContent();
            bot[0].getInventory().setItem(15, new ItemStack(Items.STONE_PICKAXE, 1));
            tcHolder[0] = new TestCharacter().body(bot[0]);
            driverHolder[0] = new PuppetDriver(bot[0], tcHolder[0]);
            driverHolder[0].allowWork(false, false);
            driverHolder[0].goTo(walkDest.getX(), walkDest.getY(), walkDest.getZ(), 0);
        });

        helper.succeedWhen(() -> {
            if (driverHolder[0] == null || bot[0] == null) {
                helper.fail("waiting for setup");
                return;
            }
            ServerPlayer sp = bot[0];
            PuppetDriver driver = driverHolder[0];
            if (state[0] == 0) {
                driver.tick();
                state[1]++;
                if (sp.isSprinting()) {
                    state[2] |= 1;
                }
                if (sp.hasImpulse) {
                    state[2] |= 2;
                }
                double distSq = sp.position().distanceToSqr(Vec3.atBottomCenterOf(walkDest));
                if (distSq <= 1.25 && state[1] > 3) {
                    helper.assertTrue((state[2] & 1) != 0, "bot never activated sprinting over 9-block sprint");
                    helper.assertTrue((state[2] & 2) != 0, "moving bot never set hasImpulse for 20Hz sync");
                    helper.assertTrue(state[1] <= 75, "9-block sprint took too long: " + state[1] + " ticks");
                    driver.hardStop();
                    state[0] = 1;
                } else if (state[1] > 90) {
                    helper.fail("walking 9 blocks timed out after " + state[1] + " ticks, pos=" + sp.position());
                    return;
                }
                helper.fail("waiting for walk phase completion");
                return;
            }

            if (state[0] == 1) {
                // Phase 1: Stone mining with slot-15 pickaxe + 2-tick missed-trace wobble grace check.
                if (mineSetupDone[0] == 0) {
                    level.setBlockAndUpdate(stoneMinePos, Blocks.STONE.defaultBlockState());
                    sp.getInventory().setItem(0, new ItemStack(Items.STONE_PICKAXE, 1));
                    sp.getInventory().selected = 0;
                    ServerPlayerInventory.of(sp).syncSelection();
                    mineSetupDone[0] = 1;
                }
                state[3]++;
                var im = ServerPlayerInteractionManager.of(sp);
                var bbh = ((com.player2.playerengine.automaton.utils.InputOverrideHandler)
                        driver.baritone().getInputOverrideHandler()).getBlockBreakHelper();
                if (state[3] >= 4 && state[3] <= 5) {
                    // Simulate 2 ticks of crosshair bobbing off into the sky while holding left click.
                    LookBehavior.applyEntityRotation(sp, sp.getYRot(), -85.0f, 0.0f, 0.0f);
                    bbh.tick(true);
                    im.tickMining();
                    helper.assertTrue(im.isMining(),
                            "2-tick transient crosshair miss must not reset MiningTracker progress");
                    helper.fail("waiting for wobble test");
                    return;
                }
                if (!level.getBlockState(stoneMinePos).isAir()) {
                    Rotation aim = RotationUtils.calcRotationFromVec3d(
                            sp.getEyePosition(), Vec3.atCenterOf(stoneMinePos),
                            new Rotation(sp.getYRot(), sp.getXRot()));
                    LookBehavior.applyEntityRotation(sp, aim.getYaw(), aim.getPitch(), 0.0f, 0.0f);
                    bbh.tick(true);
                    im.tickMining();
                    if (state[3] > 40) {
                        helper.fail("stone mining with stone pickaxe exceeded 40 ticks: state=" + im.miningState());
                        return;
                    }
                    if (!level.getBlockState(stoneMinePos).isAir()) {
                        helper.fail("waiting for stone break, tick=" + state[3] + " state=" + im.miningState());
                        return;
                    }
                }
                bbh.stopBreakingBlock();

                // Phase 2: Fast locateResource('cow') and surveyArea(32) latency budget
                Path tempDb = server.getServerDirectory().resolve("amcp-perf-r56-gametest.db");
                try (MemoryStore store = new MemoryStore(tempDb)) {
                    long t0 = System.nanoTime();
                    String loc = WorldResourceLocator.locate(sp, level, store, "cow", "cow");
                    long locMs = (System.nanoTime() - t0) / 1_000_000L;
                    helper.assertTrue(loc != null && !loc.contains("最近村庄"),
                            "cow query must not run default village search: " + loc);
                    helper.assertTrue(locMs < 250L, "locateResource took too long: " + locMs + "ms");

                    long s0 = System.nanoTime();
                    String survey = ModpackSalienceEngine.surveyArea(sp, store, 32);
                    long surveyMs = (System.nanoTime() - s0) / 1_000_000L;
                    helper.assertTrue(survey.contains("Tier C"), "surveyArea output missing Tier C: " + survey);
                    helper.assertTrue(surveyMs < 250L, "surveyArea(32) took too long: " + surveyMs + "ms");
                } catch (java.sql.SQLException sqlErr) {
                    throw new RuntimeException(sqlErr);
                } finally {
                    try {
                        Files.deleteIfExists(tempDb);
                    } catch (java.io.IOException ioErr) {
                        AMCP.LOG.warn("[AMCP] cleanup tempDb {} failed: {}", tempDb, ioErr.toString());
                    }
                }

                // Phase 3 setup (r57): verify reactive goal timeout caps, Settings caps, and buried goto arrival.
                Settings settings = driver.baritone().settings();
                helper.assertTrue(settings.failureTimeoutMS.get() <= 1200L,
                        "failureTimeoutMS cap regression: " + settings.failureTimeoutMS.get());
                helper.assertTrue(settings.planAheadPrimaryTimeoutMS.get() <= 1000L,
                        "planAheadPrimaryTimeoutMS cap regression: " + settings.planAheadPrimaryTimeoutMS.get());
                helper.assertTrue(settings.planAheadFailureTimeoutMS.get() <= 1500L,
                        "planAheadFailureTimeoutMS cap regression: " + settings.planAheadFailureTimeoutMS.get());
                GoalRunAway runAwayGoal = new GoalRunAway(12.0, helper.absolutePos(new BlockPos(4, 5, 7)));
                helper.assertTrue(runAwayGoal.maxPrimaryTimeoutMs() <= 350L
                                && runAwayGoal.maxFailureTimeoutMs() <= 700L,
                        "GoalRunAway timeout caps regression: "
                                + runAwayGoal.maxPrimaryTimeoutMs() + "/" + runAwayGoal.maxFailureTimeoutMs());
                GoalDodgeProjectiles dodgeGoal = new GoalDodgeProjectiles(driver.controller(), 2.0, 10.0);
                helper.assertTrue(dodgeGoal.maxPrimaryTimeoutMs() <= 300L
                                && dodgeGoal.maxFailureTimeoutMs() <= 600L,
                        "GoalDodgeProjectiles timeout caps regression: "
                                + dodgeGoal.maxPrimaryTimeoutMs() + "/" + dodgeGoal.maxFailureTimeoutMs());

                AMCP.REGISTRY.bind(sp, "AMCPPerfR56", true);
                CharacterRuntime rt = AMCP.REGISTRY.byBody(sp.getUUID());
                helper.assertTrue(rt != null, "r57 runtime not bound");
                Intent intent = Intent.command(Intent.Kind.MOVE, "mind.goto", 60,
                        java.util.Map.of(
                                "x", buriedTarget.getX(),
                                "y", buriedTarget.getY(),
                                "z", buriedTarget.getZ(),
                                "radius", 2),
                        "at buried stone target",
                        AMCP.REGISTRY.tick() + 120);
                var submission = rt.submit(intent);
                helper.assertTrue(submission.isAccepted(), "buried goto intent rejected: " + submission);
                rtHolder[0] = rt;
                buriedIntentHolder[0] = intent;
                state[0] = 2;
                helper.fail("started buried goto phase");
                return;
            }

            if (state[0] == 2) {
                state[4]++;
                AMCP.REGISTRY.tickServer();
                IntentResult res = rtHolder[0].arbiter().resultOf(buriedIntentHolder[0].id());
                if (res == null) {
                    if (state[4] > 100) {
                        AMCP.REGISTRY.remove(sp.getUUID());
                        sp.kill();
                        helper.fail("buried goto stalled over 100 ticks at " + sp.position());
                        return;
                    }
                    helper.fail("waiting for buried goto result, tick=" + state[4]);
                    return;
                }
                try {
                    helper.assertTrue(res.status() == IntentResult.Status.SUCCEEDED,
                            "expected SUCCEEDED for buried goto above solid ground, got " + res);
                    helper.assertTrue(state[4] <= 100, "buried goto took too long: " + state[4] + " ticks");
                    state[0] = 3;
                } finally {
                    AMCP.REGISTRY.remove(sp.getUUID());
                    sp.kill();
                }
            }
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 220, batch = "amcp_perf_r58")
    public static void r58ContinuousSprintWithoutAttributeSpamOrStepStall(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        for (int x = 1; x <= 13; x++) {
            for (int z = 2; z <= 12; z++) {
                for (int y = 1; y <= 4; y++) {
                    helper.setBlock(new BlockPos(x, y, z), Blocks.STONE);
                }
                for (int y = 5; y <= 9; y++) {
                    helper.setBlock(new BlockPos(x, y, z), Blocks.AIR);
                }
            }
        }
        // Canyon walls along z=6 and z=8 for x=1..7 plus back wall at x=1,z=7 force bot straight through z=7 and up the step at x=5.
        for (int x = 1; x <= 7; x++) {
            for (int y = 5; y <= 7; y++) {
                helper.setBlock(new BlockPos(x, y, 6), Blocks.STONE);
                helper.setBlock(new BlockPos(x, y, 8), Blocks.STONE);
            }
        }
        for (int y = 5; y <= 7; y++) {
            helper.setBlock(new BlockPos(1, y, 7), Blocks.STONE);
        }
        // Funnel back row at z=9 for x=8..9 so bot crosses diagonal (8,6,7)->(9,6,8) beside corner wall (9,6..7,7) and steps down at x=10.
        for (int x = 8; x <= 9; x++) {
            for (int y = 5; y <= 7; y++) {
                helper.setBlock(new BlockPos(x, y, 9), Blocks.STONE);
            }
        }
        // Elevated platform (y=5 stone -> feet y=6) across x=5..8, then diagonal past corner wall into x=9,z=8, then step down to (10,5,11).
        for (int x = 5; x <= 8; x++) {
            helper.setBlock(new BlockPos(x, 5, 7), Blocks.STONE);
        }
        helper.setBlock(new BlockPos(8, 5, 8), Blocks.STONE);
        helper.setBlock(new BlockPos(9, 5, 8), Blocks.STONE);
        helper.setBlock(new BlockPos(9, 6, 7), Blocks.STONE);
        helper.setBlock(new BlockPos(9, 7, 7), Blocks.STONE);

        Vec3 spawn = helper.absoluteVec(new Vec3(2.5, 5.0, 7.5));
        BlockPos goalPos = helper.absolutePos(new BlockPos(10, 5, 11));

        ServerPlayer[] bot = {null};
        boolean accepted = FakePlayer.createFake(server, "AMCPSprintR58", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(accepted, "r58 sprint test fake player not created");

        PuppetDriver[] driverHolder = {null};
        int[] stats = {0, 0, 0, 0}; // [ticks, unchangedSprintDirtyTicks, sprintTicks, ascended(1)]
        boolean[] finished = {false};
        String[] failMessage = {null};

        helper.runAfterDelay(5, () -> {
            if (bot[0] == null) {
                helper.fail("r58 sprint fake player not ready");
                return;
            }
            bot[0].getInventory().clearContent();
            bot[0].setHealth(20.0f);
            bot[0].getFoodData().setFoodLevel(20);
            bot[0].getFoodData().setSaturation(20.0f);
            TestCharacter tc = new TestCharacter().body(bot[0]);
            PuppetDriver driver = new PuppetDriver(bot[0], tc);
            driver.allowWork(false, false);
            driver.goTo(goalPos.getX(), goalPos.getY(), goalPos.getZ(), 0);
            driverHolder[0] = driver;
        });

        helper.succeedWhen(() -> {
            if (finished[0]) {
                if (failMessage[0] != null) {
                    helper.fail(failMessage[0]);
                }
                return;
            }
            if (driverHolder[0] == null || bot[0] == null) {
                helper.fail("waiting for r58 sprint setup");
                return;
            }
            ServerPlayer sp = bot[0];
            PuppetDriver driver = driverHolder[0];
            boolean wasSprinting = sp.isSprinting();
            var speedAttr = sp.getAttribute(Attributes.MOVEMENT_SPEED);
            sp.getAttributes().getAttributesToSync().clear();

            driver.tick();
            stats[0]++;

            boolean isSprintingNow = sp.isSprinting();
            if (isSprintingNow) {
                stats[2]++;
            }
            if (sp.getBlockY() >= helper.absolutePos(new BlockPos(5, 6, 7)).getY()) {
                stats[3] = 1;
            }
            if (wasSprinting && isSprintingNow
                    && sp.getAttributes().getAttributesToSync().contains(speedAttr)) {
                stats[1]++;
            }

            if (sp.position().distanceToSqr(Vec3.atBottomCenterOf(goalPos)) <= 1.25 && stats[0] > 5) {
                finished[0] = true;
                driver.hardStop();
                AMCP.REGISTRY.remove(sp.getUUID());
                sp.kill();
                if (stats[3] != 1) {
                    failMessage[0] = "bot never climbed elevated step";
                } else if (stats[2] < 12) {
                    failMessage[0] = "expected sustained sprint ticks (>=12), got " + stats[2];
                } else if (stats[1] != 0) {
                    failMessage[0] = "MOVEMENT_SPEED attribute dirtied on unchanged sprint ticks: " + stats[1];
                } else if (stats[0] > 120) {
                    failMessage[0] = "sprint obstacle course took too long: " + stats[0] + " ticks";
                }
                if (failMessage[0] != null) {
                    helper.fail(failMessage[0]);
                }
                return;
            }
            if (stats[0] > 140) {
                finished[0] = true;
                failMessage[0] = "r58 sprint obstacle course timed out at " + sp.position();
                driver.hardStop();
                AMCP.REGISTRY.remove(sp.getUUID());
                sp.kill();
                helper.fail(failMessage[0]);
                return;
            }
            helper.fail("waiting for r58 sprint course arrival, tick=" + stats[0]);
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 260, batch = "amcp_perf_r58")
    public static void r58WaterPitBetterRouteAndLockedMiningGaze(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        for (int x = 1; x <= 13; x++) {
            for (int z = 2; z <= 12; z++) {
                for (int y = 1; y <= 4; y++) {
                    helper.setBlock(new BlockPos(x, y, z), Blocks.STONE);
                }
                for (int y = 5; y <= 9; y++) {
                    helper.setBlock(new BlockPos(x, y, z), Blocks.AIR);
                }
            }
        }
        // Build 2-deep water pit at x=5..6, z=6..7 (floor y=2, water y=3..4) with stone wall blocking direct east x=7, z=6..7
        // and open climbable dry shore to the south z=8 leading cleanly east to goal (10, 5, 6).
        for (int x = 5; x <= 6; x++) {
            for (int z = 6; z <= 7; z++) {
                helper.setBlock(new BlockPos(x, 3, z), Blocks.WATER);
                helper.setBlock(new BlockPos(x, 4, z), Blocks.WATER);
            }
        }
        for (int z = 5; z <= 8; z++) {
            helper.setBlock(new BlockPos(4, 5, z), Blocks.STONE);
            helper.setBlock(new BlockPos(4, 6, z), Blocks.STONE);
        }
        for (int x = 5; x <= 7; x++) {
            helper.setBlock(new BlockPos(x, 5, 5), Blocks.STONE);
            helper.setBlock(new BlockPos(x, 6, 5), Blocks.STONE);
        }
        BlockPos directStoneWall = helper.absolutePos(new BlockPos(7, 5, 6));
        helper.setBlock(new BlockPos(7, 5, 6), Blocks.STONE);
        helper.setBlock(new BlockPos(7, 6, 6), Blocks.STONE);
        helper.setBlock(new BlockPos(7, 5, 7), Blocks.STONE);
        helper.setBlock(new BlockPos(7, 6, 7), Blocks.STONE);

        // Phase B test cell: enclosed 2-deep water pit at (2, 3..4, 3) with dirt block at (3, 5, 3) under stone (3, 6, 3).
        helper.setBlock(new BlockPos(2, 3, 3), Blocks.WATER);
        helper.setBlock(new BlockPos(2, 4, 3), Blocks.WATER);
        BlockPos bobWallDirt = helper.absolutePos(new BlockPos(3, 5, 3));
        helper.setBlock(new BlockPos(3, 5, 3), Blocks.DIRT);
        helper.setBlock(new BlockPos(3, 6, 3), Blocks.STONE);

        BlockPos dryPos = helper.absolutePos(new BlockPos(9, 5, 10));
        BlockPos dryTargetWall = helper.absolutePos(new BlockPos(10, 5, 10));
        helper.setBlock(new BlockPos(10, 5, 10), Blocks.STONE);

        // Floating at water surface src=(5,5,6) over water=(5,4,6), mining dry-sided shoreline block (6,5,6) over solid (6,4,6).
        BlockPos waterSurfSrc = helper.absolutePos(new BlockPos(5, 5, 6));
        BlockPos waterSurfDest = helper.absolutePos(new BlockPos(6, 5, 6));
        BlockPos goalPos = helper.absolutePos(new BlockPos(10, 5, 6));
        Vec3 spawn = helper.absoluteVec(new Vec3(5.5, 4.0, 6.5));

        ServerPlayer[] bot = {null};
        boolean accepted = FakePlayer.createFake(server, "AMCPWaterR58", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(accepted, "r58 water test fake player not created");

        PuppetDriver[] driverHolder = {null};
        int[] state = {0, 0, 0}; // [phase, ticksPhaseA, ticksPhaseB]
        boolean[] finished = {false};
        String[] failMessage = {null};

        helper.runAfterDelay(5, () -> {
            if (bot[0] == null) {
                helper.fail("r58 water fake player not ready");
                return;
            }
            bot[0].getInventory().clearContent();
            bot[0].getInventory().setItem(0, new ItemStack(Items.STONE_PICKAXE, 1));
            bot[0].getInventory().setItem(1, new ItemStack(Items.STONE_SHOVEL, 1));
            TestCharacter tc = new TestCharacter().body(bot[0]);
            PuppetDriver driver = new PuppetDriver(bot[0], tc);
            driver.allowWork(true, false);

            // Phase A1: Verify A* cost math penalizes breaking stone while floating in water far more than dry land or open ascend.
            MutableMoveResult dryRes = new MutableMoveResult();
            MovementTraverse.cost(new CalculationContext(driver.baritone()), dryPos.getX(), dryPos.getY(), dryPos.getZ(),
                    dryTargetWall.getX(), dryTargetWall.getZ(), dryRes);
            helper.setBlock(new BlockPos(10, 5, 10), Blocks.AIR);

            helper.setBlock(new BlockPos(6, 4, 6), Blocks.STONE);
            helper.setBlock(new BlockPos(6, 5, 6), Blocks.STONE);
            MutableMoveResult waterStoneRes = new MutableMoveResult();
            MovementTraverse.cost(new CalculationContext(driver.baritone()), waterSurfSrc.getX(), waterSurfSrc.getY(), waterSurfSrc.getZ(),
                    waterSurfDest.getX(), waterSurfDest.getZ(), waterStoneRes);

            helper.setBlock(new BlockPos(6, 5, 6), Blocks.DIRT);
            MutableMoveResult waterDirtRes = new MutableMoveResult();
            MovementTraverse.cost(new CalculationContext(driver.baritone()), waterSurfSrc.getX(), waterSurfSrc.getY(), waterSurfSrc.getZ(),
                    waterSurfDest.getX(), waterSurfDest.getZ(), waterDirtRes);
            helper.setBlock(new BlockPos(6, 5, 6), Blocks.AIR);
            helper.setBlock(new BlockPos(6, 4, 6), Blocks.WATER);

            BlockPos oneDeepFeet = helper.absolutePos(new BlockPos(6, 4, 7));
            helper.setBlock(new BlockPos(6, 3, 7), Blocks.STONE);
            MutableMoveResult openShoreAscend = new MutableMoveResult();
            MovementAscend.cost(new CalculationContext(driver.baritone()), oneDeepFeet.getX(), oneDeepFeet.getY(), oneDeepFeet.getZ(),
                    oneDeepFeet.getX(), oneDeepFeet.getZ() + 1, openShoreAscend);
            helper.setBlock(new BlockPos(6, 3, 7), Blocks.WATER);

            if (!(waterStoneRes.cost < 1000000.0 && waterStoneRes.cost > dryRes.cost * 10.0)) {
                finished[0] = true;
                failMessage[0] = "water stone break cost must be >=10x dry cost: water=" + waterStoneRes.cost + " dry=" + dryRes.cost;
                helper.fail(failMessage[0]);
                return;
            }
            if (!(waterDirtRes.cost < 1000000.0 && waterStoneRes.cost > waterDirtRes.cost * 2.0)) {
                finished[0] = true;
                failMessage[0] = "water stone break cost must be >2x water dirt cost: stone=" + waterStoneRes.cost + " dirt=" + waterDirtRes.cost;
                helper.fail(failMessage[0]);
                return;
            }
            if (!(openShoreAscend.cost < 25.0 && openShoreAscend.cost < waterStoneRes.cost)) {
                finished[0] = true;
                failMessage[0] = "open shore ascend must be cheap (<25): " + openShoreAscend.cost;
                helper.fail(failMessage[0]);
                return;
            }

            driver.goTo(goalPos.getX(), goalPos.getY(), goalPos.getZ(), 0);
            driverHolder[0] = driver;
        });

        helper.succeedWhen(() -> {
            if (finished[0]) {
                if (bot[0] != null) {
                    AMCP.REGISTRY.remove(bot[0].getUUID());
                }
                helper.fail(failMessage[0] != null ? failMessage[0] : "r58 water test aborted");
                return;
            }
            if (driverHolder[0] == null || bot[0] == null) {
                helper.fail("waiting for r58 water setup");
                return;
            }
            ServerPlayer sp = bot[0];
            PuppetDriver driver = driverHolder[0];

            if (state[0] == 0) {
                driver.tick();
                state[1]++;
                if (sp.position().distanceToSqr(Vec3.atBottomCenterOf(goalPos)) <= 2.25 && state[1] > 5) {
                    if (!level.getBlockState(directStoneWall).is(Blocks.STONE)) {
                        finished[0] = true;
                        failMessage[0] = "bot should swim/climb via open shore instead of mining direct stone wall from water";
                        driver.hardStop();
                        AMCP.REGISTRY.remove(sp.getUUID());
                        sp.kill();
                        helper.fail(failMessage[0]);
                        return;
                    }
                    driver.hardStop();
                    Vec3 bobSpot = helper.absoluteVec(new Vec3(2.5, 4.0, 3.5));
                    sp.teleportTo(bobSpot.x, bobSpot.y, bobSpot.z);
                    level.setBlockAndUpdate(bobWallDirt, Blocks.DIRT.defaultBlockState());
                    sp.getInventory().setItem(0, new ItemStack(Items.STONE_SHOVEL, 1));
                    sp.getInventory().selected = 0;
                    ServerPlayerInventory.of(sp).syncSelection();
                    state[0] = 1;
                    helper.fail("started phase B bob-mining check");
                    return;
                }
                if (state[1] > 140) {
                    finished[0] = true;
                    failMessage[0] = "bot failed to escape water pit via shore within 140 ticks, pos=" + sp.position();
                    driver.hardStop();
                    AMCP.REGISTRY.remove(sp.getUUID());
                    sp.kill();
                    helper.fail(failMessage[0]);
                    return;
                }
                helper.fail("waiting for water pit shore escape, tick=" + state[1]);
                return;
            }

            if (state[0] == 1) {
                state[2]++;
                var im = ServerPlayerInteractionManager.of(sp);
                var io = (InputOverrideHandler) driver.baritone().getInputOverrideHandler();
                var bbh = io.getBlockBreakHelper();

                // Simulate water bobbing: perturb vertical Y & yank gaze up toward stone above bobWallDirt every other tick.
                if (state[2] % 2 == 1) {
                    Vec3 base = helper.absoluteVec(new Vec3(2.5, 4.35, 3.5));
                    sp.setPos(base.x, base.y, base.z);
                    LookBehavior.applyEntityRotation(sp, -90.0f, -35.0f, 0.0f, 0.0f);
                } else {
                    Vec3 base = helper.absoluteVec(new Vec3(2.5, 3.75, 3.5));
                    sp.setPos(base.x, base.y, base.z);
                    LookBehavior.applyEntityRotation(sp, -90.0f, 15.0f, 0.0f, 0.0f);
                }

                bbh.setLockedTarget(bobWallDirt);
                bbh.tick(true);
                im.tickMining();

                if (!level.getBlockState(bobWallDirt).isAir()) {
                    BlockPos activePos = im.currentMiningPos();
                    if (activePos != null && !bobWallDirt.equals(activePos)) {
                        finished[0] = true;
                        failMessage[0] = "locked target must never switch onto adjacent stone block while bobbing, got " + activePos;
                        bbh.stopBreakingBlock();
                        AMCP.REGISTRY.remove(sp.getUUID());
                        sp.kill();
                        helper.fail(failMessage[0]);
                        return;
                    }
                    if (state[2] > 90) {
                        finished[0] = true;
                        failMessage[0] = "bobbing water mine of dirt took >90 ticks, state=" + im.miningState();
                        bbh.stopBreakingBlock();
                        AMCP.REGISTRY.remove(sp.getUUID());
                        sp.kill();
                        helper.fail(failMessage[0]);
                        return;
                    }
                    helper.fail("waiting for bob-locked dirt break, tick=" + state[2] + " state=" + im.miningState());
                    return;
                }

                finished[0] = true;
                bbh.stopBreakingBlock();
                AMCP.REGISTRY.remove(sp.getUUID());
                sp.kill();
                if (!level.getBlockState(bobWallDirt.above()).is(Blocks.STONE)) {
                    failMessage[0] = "adjacent stone above target must remain unbroken";
                    helper.fail(failMessage[0]);
                }
            }
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 240, batch = "amcp_perf_r59")
    public static void r59DecoupledSmoothSprintConsistency(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        for (int x = 1; x <= 13; x++) {
            for (int z = 2; z <= 12; z++) {
                for (int y = 1; y <= 4; y++) {
                    helper.setBlock(new BlockPos(x, y, z), Blocks.STONE);
                }
                for (int y = 5; y <= 10; y++) {
                    helper.setBlock(new BlockPos(x, y, z), Blocks.AIR);
                }
            }
        }
        // Canyon perimeter walls forcing a ~23-block U-turn course:
        // Lane 1 (z=3, x=2..11): flat -> 3 consecutive +1Y stairs -> ridge -> 1-block valley dip -> rise -> turn (11,3..7) -> return diagonal/sprint to (2,5,9).
        for (int x = 1; x <= 12; x++) {
            for (int y = 5; y <= 10; y++) {
                helper.setBlock(new BlockPos(x, y, 2), Blocks.STONE);
                helper.setBlock(new BlockPos(x, y, 10), Blocks.STONE);
            }
        }
        for (int z = 2; z <= 10; z++) {
            for (int y = 5; y <= 10; y++) {
                helper.setBlock(new BlockPos(1, y, z), Blocks.STONE);
                helper.setBlock(new BlockPos(12, y, z), Blocks.STONE);
            }
        }
        // Center barrier along z=4..5, x=2..9 so bot must traverse stairs on z=3, turn at x=10..11, and return along z=6..9.
        for (int x = 2; x <= 9; x++) {
            for (int y = 5; y <= 10; y++) {
                helper.setBlock(new BlockPos(x, y, 4), Blocks.STONE);
                helper.setBlock(new BlockPos(x, y, 5), Blocks.STONE);
            }
        }
        // Elevation profile on Lane 1 (z=3):
        // x=4 -> feet y=6; x=5 -> feet y=7; x=6 -> feet y=8 (3 consecutive +1Y stairs);
        // x=7..8 -> feet y=8 (ridge); x=9 -> feet y=7 (valley dip); x=10..11 -> feet y=8.
        helper.setBlock(new BlockPos(4, 5, 3), Blocks.STONE);
        helper.setBlock(new BlockPos(5, 5, 3), Blocks.STONE);
        helper.setBlock(new BlockPos(5, 6, 3), Blocks.STONE);
        for (int x = 6; x <= 8; x++) {
            helper.setBlock(new BlockPos(x, 5, 3), Blocks.STONE);
            helper.setBlock(new BlockPos(x, 6, 3), Blocks.STONE);
            helper.setBlock(new BlockPos(x, 7, 3), Blocks.STONE);
        }
        helper.setBlock(new BlockPos(9, 5, 3), Blocks.STONE);
        helper.setBlock(new BlockPos(9, 6, 3), Blocks.STONE);
        for (int x = 10; x <= 11; x++) {
            helper.setBlock(new BlockPos(x, 5, 3), Blocks.STONE);
            helper.setBlock(new BlockPos(x, 6, 3), Blocks.STONE);
            helper.setBlock(new BlockPos(x, 7, 3), Blocks.STONE);
        }
        // Turn steps at x=10..11 leading down into open lower return lane z=6..9:
        for (int x = 10; x <= 11; x++) {
            helper.setBlock(new BlockPos(x, 5, 4), Blocks.STONE);
            helper.setBlock(new BlockPos(x, 6, 4), Blocks.STONE);
            helper.setBlock(new BlockPos(x, 5, 5), Blocks.STONE);
        }

        Vec3 spawn = helper.absoluteVec(new Vec3(2.5, 5.0, 3.5));
        BlockPos goalPos = helper.absolutePos(new BlockPos(2, 5, 9));

        ServerPlayer[] bot = {null};
        boolean accepted = FakePlayer.createFake(server, "AMCPPerfR59", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(accepted, "r59 perf fake player not created");

        PuppetDriver[] driverHolder = {null};
        double[] lastXZ = {Double.NaN, Double.NaN};
        double[] totalDist = {0.0};
        // [0]=totalTicks, [1]=activeTravelTicks, [2]=sawSmoothActive(1), [3]=curAirGlueTicks, [4]=maxAirGlueTicks,
        // [5]=unchangedSprintDirtyTicks, [6]=reachedTop(1), [7]=curGroundGlueTicks, [8]=maxGroundGlueTicks
        int[] stats = {0, 0, 0, 0, 0, 0, 0, 0, 0};
        // [0]=smoothTicks, [1]=sprintTicks, [2]=zeroMoveTicks, [3]=firstMoveTick
        int[] diag = {0, 0, 0, -1};
        boolean[] travelStarted = {false};
        boolean[] finished = {false};
        String[] failMessage = {null};

        helper.runAfterDelay(5, () -> {
            if (bot[0] == null) {
                helper.fail("r59 perf fake player not ready");
                return;
            }
            bot[0].getInventory().clearContent();
            bot[0].setHealth(20.0f);
            bot[0].getFoodData().setFoodLevel(20);
            bot[0].getFoodData().setSaturation(20.0f);
            TestCharacter tc = new TestCharacter().body(bot[0]);
            PuppetDriver driver = new PuppetDriver(bot[0], tc);
            driver.allowWork(false, false);
            driver.goTo(goalPos.getX(), goalPos.getY(), goalPos.getZ(), 0);
            driverHolder[0] = driver;
            lastXZ[0] = bot[0].getX();
            lastXZ[1] = bot[0].getZ();
        });

        helper.succeedWhen(() -> {
            if (finished[0]) {
                if (failMessage[0] != null) {
                    helper.fail(failMessage[0]);
                }
                return;
            }
            if (driverHolder[0] == null || bot[0] == null) {
                helper.fail("waiting for r59 perf setup");
                return;
            }
            ServerPlayer sp = bot[0];
            PuppetDriver driver = driverHolder[0];
            boolean wasSprinting = sp.isSprinting();
            var speedAttr = sp.getAttribute(Attributes.MOVEMENT_SPEED);
            sp.getAttributes().getAttributesToSync().clear();

            driver.tick();
            stats[0]++;

            if (driver.isSmoothLocomotionActive()) {
                stats[2] = 1;
            }
            if (driver.isPathing() || driver.isSmoothLocomotionActive()) {
                travelStarted[0] = true;
            }
            if (sp.getBlockY() >= helper.absolutePos(new BlockPos(6, 8, 3)).getY()) {
                stats[6] = 1;
            }
            if (wasSprinting && sp.isSprinting()
                    && sp.getAttributes().getAttributesToSync().contains(speedAttr)) {
                stats[5]++;
            }

            double dx = Double.isNaN(lastXZ[0]) ? 0.0 : sp.getX() - lastXZ[0];
            double dz = Double.isNaN(lastXZ[1]) ? 0.0 : sp.getZ() - lastXZ[1];
            double horizMove = Math.hypot(dx, dz);
            lastXZ[0] = sp.getX();
            lastXZ[1] = sp.getZ();

            if (travelStarted[0]) {
                stats[1]++;
                totalDist[0] += horizMove;
                if (driver.isSmoothLocomotionActive()) diag[0]++;
                if (sp.isSprinting()) diag[1]++;
                if (horizMove < 0.01) diag[2]++;
                if (diag[3] < 0 && horizMove >= 0.05) diag[3] = stats[1];
                if (sp.isSprinting() && !driver.isMining() && !sp.isInWater() && horizMove < 0.08) {
                    stats[3]++;
                    if (stats[3] > stats[4]) {
                        stats[4] = stats[3];
                    }
                } else {
                    stats[3] = 0;
                }
                if (sp.onGround() && sp.isSprinting() && !driver.isMining() && !sp.isInWater() && horizMove < 0.12) {
                    stats[7]++;
                    if (stats[7] > stats[8]) {
                        stats[8] = stats[7];
                    }
                } else {
                    stats[7] = 0;
                }
            }

            if (sp.position().distanceToSqr(Vec3.atBottomCenterOf(goalPos)) <= 1.25 && stats[0] > 10) {
                finished[0] = true;
                double avgSpeed = stats[1] > 0 ? totalDist[0] / (double) stats[1] : 0.0;
                driver.hardStop();
                AMCP.REGISTRY.remove(sp.getUUID());
                sp.kill();
                if (stats[2] != 1) {
                    failMessage[0] = "SmoothLocomotionController never took ownership of clean land path";
                } else if (stats[6] != 1) {
                    failMessage[0] = "bot never climbed 3-step staircase ridge";
                } else if (stats[5] != 0) {
                    failMessage[0] = "MOVEMENT_SPEED attribute dirtied during unchanged sprint: " + stats[5];
                } else if (stats[8] > 1) {
                    failMessage[0] = "detected glued on-ground slow-sprint stall: maxGroundGlueTicks=" + stats[8];
                } else if (stats[4] > 4) {
                    failMessage[0] = "detected glued slow-sprint stall: maxConsecutiveGlueTicks=" + stats[4];
                } else if (avgSpeed < 0.21) {
                    failMessage[0] = String.format(java.util.Locale.ROOT,
                            "sustained sprint speed too slow: %.3f b/tick (dist=%.1f in %d ticks, smooth=%d sprint=%d zeroMove=%d firstMove=%d food=%d)",
                            avgSpeed, totalDist[0], stats[1], diag[0], diag[1], diag[2], diag[3],
                            sp.getFoodData().getFoodLevel());
                }
                if (failMessage[0] != null) {
                    helper.fail(failMessage[0]);
                }
                return;
            }
            if (stats[0] > 170) {
                finished[0] = true;
                double avgSpeed = stats[1] > 0 ? totalDist[0] / (double) stats[1] : 0.0;
                failMessage[0] = String.format(java.util.Locale.ROOT,
                        "r59 smooth sprint course timed out at %s after %d ticks (avg=%.3f, maxGlue=%d)",
                        sp.position(), stats[1], avgSpeed, stats[4]);
                driver.hardStop();
                AMCP.REGISTRY.remove(sp.getUUID());
                sp.kill();
                helper.fail(failMessage[0]);
                return;
            }
            helper.fail("waiting for r59 smooth sprint arrival, tick=" + stats[0]
                    + " active=" + stats[1] + " smooth=" + driver.isSmoothLocomotionActive());
        });
    }

    @GameTest(template = "corridor", timeoutTicks = 60, batch = "amcp_auto_stow_backpack")
    public static void autoStowsSurplusNetherrackIntoCarriedShulkerWhenMainSlotsLow(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(3.5, 2.0, 2.5));
        ServerPlayer[] bot = {null};
        boolean accepted = FakePlayer.createFake(server, "AMCPAutoStow", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(accepted, "auto-stow fake player not created");

        helper.runAfterDelay(2, () -> {
            ServerPlayer sp = bot[0];
            if (sp == null) {
                helper.fail("auto-stow fake player missing");
                return;
            }
            var inv = sp.getInventory();
            inv.clearContent();
            inv.setItem(0, new ItemStack(Items.NETHERITE_PICKAXE, 1));
            inv.setItem(1, new ItemStack(Items.COOKED_BEEF, 16));
            inv.setItem(2, new ItemStack(Items.SHULKER_BOX, 1));
            for (int slot = 3; slot < 26; slot++) {
                inv.setItem(slot, new ItemStack(Items.NETHERRACK, 64));
            }
            for (int slot = 26; slot < 36; slot++) {
                inv.setItem(slot, new ItemStack(Items.FLINT, 1));
            }
            helper.assertTrue(InventoryPolicy.freeMainSlots(sp) == 0, "expected full inventory before auto-stow");

            String stowed = ModpackPlayerBridge.autoStowSurplusToBackpack(sp, java.util.Set.of());
            int freeAfter = InventoryPolicy.freeMainSlots(sp);
            int remainingNetherrack = inv.countItem(Items.NETHERRACK);
            AMCP.REGISTRY.remove(sp.getUUID());
            sp.kill();

            helper.assertTrue(!stowed.isEmpty(), "expected autoStowSurplusToBackpack to stow excess netherrack");
            helper.assertTrue(freeAfter >= 30, "expected freed main slots >= 30, got " + freeAfter);
            helper.assertTrue(inv.getItem(0).is(Items.NETHERITE_PICKAXE), "pickaxe must stay in main inventory");
            helper.assertTrue(inv.getItem(1).is(Items.COOKED_BEEF), "food must stay in main inventory");
            helper.assertTrue(remainingNetherrack == InventoryPolicy.BULK_KEEP_SCAFFOLD_BLOCKS,
                    "expected 32 scaffold netherrack preserved in main inventory, got " + remainingNetherrack);
            helper.succeed();
        });
    }

    @GameTest(template = "empty", timeoutTicks = 40, batch = "amcp_recipe_index_cache")
    public static void outputRecipeIndexCachesPickaxeAndSmeltingRecipes(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var idx1 = ModpackRegistryAdapter.outputIndexFor(level.getRecipeManager(), level.registryAccess());
        var idx2 = ModpackRegistryAdapter.outputIndexFor(level.getRecipeManager(), level.registryAccess());
        helper.assertTrue(idx1 == idx2, "outputIndexFor should return cached OutputRecipeIndex");
        helper.assertTrue(!idx1.crafting().getOrDefault(Items.IRON_PICKAXE, java.util.List.of()).isEmpty(),
                "expected cached crafting recipe for iron_pickaxe");
        helper.assertTrue(!idx1.smelting().getOrDefault(Items.IRON_INGOT, java.util.List.of()).isEmpty(),
                "expected cached smelting recipe for iron_ingot");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 40, batch = "amcp_proactive_stow_4")
    public static void proactiveAutoStowTriggersAtFourFreeSlots(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        Vec3 spawn = helper.absoluteVec(new Vec3(1.5, 2.0, 1.5));
        ServerPlayer[] bot = {null};
        boolean accepted = FakePlayer.createFake(level.getServer(), "AMCPProactiveStow4", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(accepted, "proactive stow fake player rejected");

        helper.runAfterDelay(2, () -> {
            ServerPlayer sp = bot[0];
            if (sp == null) {
                helper.fail("proactive stow fake player missing");
                return;
            }
            var inv = sp.getInventory();
            inv.clearContent();
            inv.setItem(0, new ItemStack(Items.DIAMOND_PICKAXE, 1));
            inv.setItem(1, new ItemStack(Items.COOKED_BEEF, 16));
            inv.setItem(2, new ItemStack(Items.SHULKER_BOX, 1));
            for (int slot = 3; slot < 32; slot++) {
                inv.setItem(slot, new ItemStack(Items.NETHERRACK, 64));
            }
            helper.assertTrue(InventoryPolicy.freeMainSlots(sp) == 4,
                    "expected exactly 4 free main slots before proactive auto-stow, got "
                            + InventoryPolicy.freeMainSlots(sp));

            String stowed = ModpackPlayerBridge.autoStowSurplusToBackpack(sp, java.util.Set.of());
            int freeAfter = InventoryPolicy.freeMainSlots(sp);
            AMCP.REGISTRY.remove(sp.getUUID());
            sp.kill();

            helper.assertTrue(!stowed.isEmpty(), "expected proactive auto-stow at 4 free slots");
            helper.assertTrue(freeAfter >= 28, "expected freed main slots >= 28, got " + freeAfter);
            helper.succeed();
        });
    }

    @GameTest(template = "empty", timeoutTicks = 40, batch = "amcp_step_warmup_recipes")
    public static void incrementalTimeSlicedRecipeWarmupMatchesCachedOutputAndUses(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var mgr = level.getRecipeManager();
        var access = level.registryAccess();

        boolean outDone = false;
        for (int i = 0; i < 500 && !outDone; i++) {
            outDone = ModpackRegistryAdapter.stepWarmup(mgr, access, 2_000_000L);
        }
        helper.assertTrue(outDone, "stepWarmup did not finish within 500 slices");

        boolean revDone = false;
        for (int i = 0; i < 500 && !revDone; i++) {
            revDone = ModpackSalienceEngine.stepReverseWarmup(mgr, access, 2_000_000L);
        }
        helper.assertTrue(revDone, "stepReverseWarmup did not finish within 500 slices");

        var idx = ModpackRegistryAdapter.outputIndexFor(mgr, access);
        helper.assertTrue(!idx.crafting().getOrDefault(Items.IRON_PICKAXE, java.util.List.of()).isEmpty(),
                "expected iron_pickaxe crafting recipe after stepWarmup");
        String uses = ModpackSalienceEngine.formatItemUses(null, mgr, access, Items.IRON_INGOT, 5);
        helper.assertTrue(uses.contains("【用途(JEI U键)"),
                "expected JEI U-key uses after stepReverseWarmup: " + uses);
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 40, batch = "amcp_spi_grave_routing")
    public static void spiGraveProviderRoutesFindLastGraveLocationForBot(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        Vec3 spawn = helper.absoluteVec(new Vec3(1.5, 2.0, 1.5));
        ServerPlayer[] bot = {null};
        boolean accepted = FakePlayer.createFake(level.getServer(), "AMCPSpiGrave", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(accepted, "spi grave fake player rejected");

        helper.runAfterDelay(2, () -> {
            ServerPlayer sp = bot[0];
            if (sp == null) {
                helper.fail("spi grave fake player missing");
                return;
            }
            java.util.UUID targetUuid = sp.getUUID();
            java.util.concurrent.atomic.AtomicBoolean enabled = new java.util.concurrent.atomic.AtomicBoolean(true);
            io.github.amcp.spi.ModpackCapabilityRegistry.registerGrave(new io.github.amcp.spi.ModpackSpi.GraveProvider() {
                @Override public String id() { return "test:spi_grave_override"; }
                @Override public int priority() { return 999; }
                @Override public boolean isAvailable() { return enabled.get(); }
                @Override public java.util.Optional<io.github.amcp.spi.ModpackSpi.GraveLocation> locateLastGrave(ServerPlayer queryBot) {
                    if (queryBot != null && targetUuid.equals(queryBot.getUUID())) {
                        return java.util.Optional.of(new io.github.amcp.spi.ModpackSpi.GraveLocation(
                                "minecraft:the_nether", 77, 64, -88, "test:spi_grave"));
                    }
                    return java.util.Optional.empty();
                }
            });
            try {
                var viaBridge = ModpackPlayerBridge.findLastGraveLocation(sp);
                var viaGraveModule = GraveRecoveryBridge.findLastGraveLocation(sp);
                helper.assertTrue(viaBridge.isPresent() && viaGraveModule.isPresent(),
                        "expected SPI grave location to resolve");
                helper.assertTrue("minecraft:the_nether".equals(viaBridge.get().dimension())
                                && viaBridge.get().pos().getX() == 77
                                && viaBridge.get().pos().getY() == 64
                                && viaBridge.get().pos().getZ() == -88
                                && "test:spi_grave".equals(viaBridge.get().source()),
                        "unexpected SPI grave result: " + viaBridge.get());
                helper.assertTrue(viaBridge.get().equals(viaGraveModule.get()),
                        "ModpackPlayerBridge and GraveRecoveryBridge diverged");
            } finally {
                enabled.set(false);
                AMCP.REGISTRY.remove(sp.getUUID());
                sp.kill();
            }
            helper.succeed();
        });
    }
}
