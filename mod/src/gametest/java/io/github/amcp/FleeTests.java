package io.github.amcp;
import java.util.Map;

import dev.anvilcraft.rg.sd.entity.FakePlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder(AMCP.MODID)
@PrefixGameTestTemplate(false)
public final class FleeTests {
    @GameTest(template = "corridor", timeoutTicks = 120, batch = "amcp_safety_hungry")
    public static void lowHealthWithoutThreatStaysCautiousAndKeepsMoving(GameTestHelper helper) {
        var level = helper.getLevel();
        Vec3 start = helper.absoluteVec(new Vec3(2.5, 2.0, 10.5));
        ServerPlayer[] bot = {null};
        PuppetDriver[] driver = {null};
        TestCharacter context = new TestCharacter();
        SafetyGovernor governor = new SafetyGovernor(context);
        IntentArbiter arbiter = new IntentArbiter();
        context.arbiter(arbiter);
        arbiter.register(new io.github.amcp.exec.SafetyActuator(context));
        CharacterRuntime[] runtime = {null};
        int[] before = {0};
        helper.assertTrue(FakePlayer.createFake(level.getServer(), "AMCPHungry", start, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    fake.getInventory().clearContent();
                    fake.setHealth(4.0f);
                    fake.getFoodData().setFoodLevel(0);
                    runtime[0] = AMCP.REGISTRY.bind(fake, ServerHooks.BOT_NAME, true);
                    before[0] = AMCP.REGISTRY.primary().pendingSpeechCount();
                    driver[0] = AMCP.REGISTRY.primary().driver();
                }), "hungry body was not accepted");
        helper.onEachTick(() -> {
            if (bot[0] == null) return;
            governor.tick(bot[0], arbiter, driver[0]);
            driver[0].tick();
        });
        helper.runAfterDelay(60, () -> {
            helper.assertTrue(bot[0] != null, "hungry body did not spawn");
            // A normal player does not freeze at low health with no threat: the
            // body stays CAUTION and keeps its body (no SAFETY hardStop). Only a
            // real threat or environmental hazard turns this into DANGER.
            helper.assertTrue(governor.state() == SafetyGovernor.State.CAUTION,
                    "low HP without a threat should stay CAUTION: " + governor.state());
            helper.assertTrue("low health/threat".equals(governor.reason()),
                    "trigger was overwritten: " + governor.reason());
            helper.assertTrue(governor.accepts(Intent.autonomous(Intent.Kind.MINE, "test", Map.of(), "work", Long.MAX_VALUE)),
                    "peaceful low-HP body must remain free to move and work");
            helper.assertTrue(governor.accepts(Intent.command(Intent.Kind.MOVE, "test", 60, Map.of("player", ""), "within 4 blocks", Long.MAX_VALUE)),
                    "cautious low-HP body rejected following");
            helper.assertTrue(bot[0].position().distanceTo(start) < 0.5,
                    "low HP without a threat walked away: " + bot[0].position());
            helper.assertTrue(!driver[0].baritone().getCustomGoalProcess().isActive(),
                    "low HP without a threat started retreating");
            helper.assertTrue(AMCP.REGISTRY.primary().pendingSpeechCount() == before[0],
                    "low HP without a threat must not freeze behind a speech line");
            driver[0].stop();
            helper.assertTrue(AMCP.REGISTRY.remove(bot[0].getUUID()), "hungry body lost runtime ownership");
            helper.assertTrue(runtime[0].pendingSpeechCount() == 0,
                    "old body's speech leaked through unbind");
            helper.succeed();
        });
    }

    @GameTest(template = "corridor", timeoutTicks = 100, batch = "amcp_safety_fire")
    public static void fireReplacesLowHealthTriggerAndStartsEnvironmentalRetreat(GameTestHelper helper) {
        var level = helper.getLevel();
        Vec3 start = helper.absoluteVec(new Vec3(2.5, 2.0, 10.5));
        ServerPlayer[] bot = {null};
        PuppetDriver[] driver = {null};
        TestCharacter context = new TestCharacter();
        SafetyGovernor governor = new SafetyGovernor(context);
        IntentArbiter arbiter = new IntentArbiter();
        context.arbiter(arbiter);
        arbiter.register(new io.github.amcp.exec.SafetyActuator(context));
        boolean[] burning = {true};
        helper.assertTrue(FakePlayer.createFake(level.getServer(), "AMCPFire", start, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    fake.setHealth(20.0f);
                    driver[0] = new PuppetDriver(fake, context);
                    fake.setRemainingFireTicks(400);
                    governor.tick(fake, arbiter, driver[0]);
                }), "fire body was not accepted");
        helper.onEachTick(() -> {
            if (bot[0] == null) return;
            // Keep the hazard active without letting damage kill the regression fixture.
            bot[0].setHealth(4.0f);
            if (burning[0]) bot[0].setRemainingFireTicks(400);
            else bot[0].clearFire();
            governor.tick(bot[0], arbiter, driver[0]);
        });
        helper.runAfterDelay(20, () -> {
            helper.assertTrue(bot[0] != null && bot[0].isOnFire(), "fire fixture is not burning");
            helper.assertTrue("FIRE".equals(governor.reason()),
                    "current environmental trigger was lost: " + governor.reason());
            helper.assertTrue(driver[0].baritone().getCustomGoalProcess().isActive(),
                    "environmental danger without a mob never started retreating");
            burning[0] = false;
            bot[0].clearFire();
            governor.tick(bot[0], arbiter, driver[0]);
            // Low HP alone is CAUTION now, so an extinguished fire debounces in
            // DANGER with its environmental trigger instead of switching to LOW_HP.
            helper.assertTrue(governor.state() == SafetyGovernor.State.DANGER
                            && "FIRE".equals(governor.reason()),
                    "extinguished hazard must debounce in DANGER with its trigger: "
                            + governor.state() + " reason=" + governor.reason());
            helper.assertTrue(!driver[0].baritone().getCustomGoalProcess().isActive(),
                    "extinguished body kept the environmental retreat");
            helper.assertTrue(driver[0].retreatStatus() == null, "stopped retreat retained a plan");
            driver[0].stop();
            // This isolated governor queued its LOW_HP line; clear it through the
            // normal body lifecycle rather than letting another test speak it.
            AMCP.REGISTRY.bind(bot[0], ServerHooks.BOT_NAME, true);
            AMCP.REGISTRY.remove(bot[0].getUUID());
            helper.succeed();
        });
    }

    @GameTest(template = "corridor", timeoutTicks = 100, batch = "amcp_safety_cave_candidate")
    public static void undergroundSafeCandidateIsNotOverriddenBySolidDigTarget(GameTestHelper helper) {
        var level = helper.getLevel();
        // A roofed corridor has usable standing cells, but the outward dig target
        // points through its stone side wall. Prefer the existing exit route.
        for (int x = 0; x < 5; x++) {
            for (int z = 0; z < 28; z++) {
                helper.setBlock(new BlockPos(x, 5, z),
                        Blocks.STONE);
            }
        }
        helper.setBlock(new BlockPos(6, 2, 10),
                Blocks.STONE);
        Vec3 start = helper.absoluteVec(new Vec3(2.5, 2.0, 10.5));
        ServerPlayer[] bot = {null};
        helper.assertTrue(FakePlayer.createFake(level.getServer(), "AMCPCavePlan", start, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake), "cave body was not accepted");
        helper.runAfterDelay(5, () -> {
            helper.assertTrue(bot[0] != null, "cave body did not spawn");
            helper.assertTrue(!level.canSeeSky(bot[0].blockPosition()), "fixture is not roofed");
            var threat = helper.spawnWithNoFreeWill(EntityType.ZOMBIE, new Vec3(0.5, 2.0, 10.5));
            TestCharacter context = new TestCharacter().body(bot[0]);
            PuppetDriver driver = new PuppetDriver(bot[0], context);
            RetreatResult result = driver.retreatFrom(threat);
            helper.assertTrue(result.status() == RetreatResult.Status.RUNNING, "no retreat candidate");
            helper.assertTrue(level.getBlockState(result.target()).isAir()
                            && level.getBlockState(result.target().above()).isAir(),
                    "a solid dig target overrode available standing cells: " + result.target());
            driver.stop();
            threat.discard();
            helper.succeed();
        });
    }

    @GameTest(template = "platform", timeoutTicks = 120, batch = "amcp_safety_loaded_boundary")
    public static void sealedRoomDigTargetCanCrossAnAlreadyLoadedChunk(GameTestHelper helper) {
        var level = helper.getLevel();
        BlockPos anchor = helper.absolutePos(new BlockPos(2, 40, 2));
        BlockPos center = new BlockPos((anchor.getX() & ~15) + 14, anchor.getY(), anchor.getZ());
        BlockPos expected = center.offset(4, 0, 0);
        // Pre-load both chunks. Being outside the body's own chunk does not mean unloaded.
        level.getChunkAt(center);
        level.getChunkAt(expected);
        // A small floating sealed room: no distant floor can masquerade as an exit.
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                for (int dy = -1; dy <= 26; dy++) {
                    // Keep the top beyond the planner's 24-block upward search;
                    // otherwise the roof itself is a legitimate standing candidate.
                    boolean shell = dy == -1 || dy >= 3 || Math.abs(dx) == 2 || Math.abs(dz) == 2;
                    level.setBlock(center.offset(dx, dy, dz),
                            (shell ? Blocks.STONE : Blocks.AIR).defaultBlockState(), 3);
                }
            }
        }
        ServerPlayer[] bot = {null};
        helper.assertTrue(FakePlayer.createFake(level.getServer(), "AMCPCrossChunk",
                Vec3.atBottomCenterOf(center), Vec2.ZERO, level, GameType.SURVIVAL, false,
                fake -> bot[0] = fake), "cross-chunk body was not accepted");
        helper.runAfterDelay(5, () -> {
            helper.assertTrue(bot[0] != null, "cross-chunk body did not spawn");
            var threat = EntityType.ZOMBIE.create(level);
            helper.assertTrue(threat != null, "zombie fixture was not created");
            threat.setPos(Vec3.atBottomCenterOf(center.offset(-1, 0, 0)));
            TestCharacter context = new TestCharacter().body(bot[0]);
            PuppetDriver driver = new PuppetDriver(bot[0], context);
            RetreatResult result = driver.retreatFrom(threat);
            helper.assertTrue(level.hasChunkAt(expected), "neighbour chunk was not loaded");
            helper.assertTrue(result.status() == RetreatResult.Status.RUNNING
                            && expected.equals(result.target()),
                    "loaded neighbouring target was clamped back inside: " + result);
            helper.assertTrue(!level.getBlockState(center.offset(2, 0, 0)).isAir(),
                    "sealed-room wall was absent");
            driver.stop();
            helper.succeed();
        });
    }

    @GameTest(template = "platform", timeoutTicks = 100, batch = "amcp_safety_food_caution")
    public static void foodAtSixRejectsAutonomousWorkBeforeLowHealth(GameTestHelper helper) {
        var level = helper.getLevel();
        ServerPlayer[] bot = {null};
        helper.assertTrue(FakePlayer.createFake(level.getServer(), "AMCPFoodCaution",
                helper.absoluteVec(new Vec3(2.5, 2.0, 2.5)), Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake), "food body was not accepted");
        helper.runAfterDelay(5, () -> {
            helper.assertTrue(bot[0] != null, "food body did not spawn");
            bot[0].setHealth(20.0f);
            bot[0].getFoodData().setFoodLevel(6);
            TestCharacter context = new TestCharacter();
            SafetyGovernor governor = new SafetyGovernor(context);
            PuppetDriver driver = new PuppetDriver(bot[0], context);
            governor.tick(bot[0], new IntentArbiter(), driver);
            helper.assertTrue(bot[0].getFoodData().getFoodLevel() == 6, "food fixture changed");
            helper.assertTrue(governor.state() == SafetyGovernor.State.CAUTION,
                    "food <=6 did not enter CAUTION");
            helper.assertTrue(governor.accepts(Intent.autonomous(Intent.Kind.MINE, "test", Map.of(), "work", Long.MAX_VALUE)), "hungry body must remain free to move/work while reminding AI");
            helper.assertTrue(governor.accepts(Intent.command(Intent.Kind.MOVE, "test", 60, Map.of("player", ""), "within 4 blocks", Long.MAX_VALUE)), "hungry bot rejected following");
            driver.stop();
            helper.succeed();
        });
    }

    @GameTest(template = "platform", timeoutTicks = 100, batch = "amcp_safety_speech_lifecycle")
    public static void replacingBodyDropsPreviousSafetySpeech(GameTestHelper helper) {
        var level = helper.getLevel();
        ServerPlayer[] first = {null};
        ServerPlayer[] second = {null};
        Vec3 start = helper.absoluteVec(new Vec3(2.5, 2.0, 2.5));
        helper.assertTrue(FakePlayer.createFake(level.getServer(), "AMCPOldSpeech", start, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> first[0] = fake), "first body not accepted");
        helper.assertTrue(FakePlayer.createFake(level.getServer(), "AMCPNewSpeech", start, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> second[0] = fake), "second body not accepted");
        helper.runAfterDelay(5, () -> {
            helper.assertTrue(first[0] != null && second[0] != null, "speech bodies did not spawn");
            AMCP.REGISTRY.bind(first[0], ServerHooks.BOT_NAME, true);
            first[0].setHealth(4.0f);
            first[0].getInventory().clearContent();
            // Low HP alone is CAUTION now, so queue a safety line directly: this
            // test is about the speech lifecycle across a body replacement.
            AMCP.REGISTRY.primary().queueSpeech("测试安全语音");
            helper.assertTrue(AMCP.REGISTRY.primary().pendingSpeechCount() == 1, "old body's line was not queued");
            AMCP.REGISTRY.bind(second[0], ServerHooks.BOT_NAME, true);
            helper.assertTrue(AMCP.REGISTRY.primary().bot() == second[0], "new body did not own runtime");
            helper.assertTrue(AMCP.REGISTRY.primary().pendingSpeechCount() == 0,
                    "new body inherited old body's queued speech");
            AMCP.REGISTRY.remove(second[0].getUUID());
            helper.succeed();
        });
    }

    @GameTest(template = "corridor", timeoutTicks = 400, batch = "amcp_safety_cave_walk")
    public static void lowHealthBodyWalksOutOfRoofedCaveWithoutTeleporting(GameTestHelper helper) {
        var level = helper.getLevel();
        // The cave has a real open exit at z=16, rather than a fixture-filled
        // destination. A stationary hostile isolates path execution from combat.
        for (int x = 0; x < 5; x++) {
            for (int z = 0; z < 16; z++) {
                helper.setBlock(new BlockPos(x, 5, z), Blocks.STONE);
            }
        }
        Vec3 start = helper.absoluteVec(new Vec3(2.5, 2.0, 10.5));
        ServerPlayer[] bot = {null};
        Mob[] zombie = {null};
        PuppetDriver[] driver = {null};
        TestCharacter context = new TestCharacter();
        SafetyGovernor governor = new SafetyGovernor(context);
        IntentArbiter arbiter = new IntentArbiter();
        context.arbiter(arbiter);
        arbiter.register(new io.github.amcp.exec.SafetyActuator(context));
        Vec3[] previous = {start};
        double[] maxStep = {0};
        helper.assertTrue(FakePlayer.createFake(level.getServer(), "AMCPCaveWalk", start, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    fake.setHealth(6.0f);
                    fake.getInventory().clearContent();
                    driver[0] = new PuppetDriver(fake, context);
                }), "cave-walk body was not accepted");
        helper.runAfterDelay(2, () -> {
            helper.assertTrue(bot[0] != null, "cave-walk body did not spawn");
            helper.assertTrue(!level.canSeeSky(bot[0].blockPosition()), "body did not start inside cave");
            zombie[0] = helper.spawnWithNoFreeWill(EntityType.ZOMBIE, new Vec3(2.5, 2.0, 6.5));
            zombie[0].setNoAi(true);
            zombie[0].setTarget(bot[0]);
            zombie[0].setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.LEATHER_HELMET));
        });
        helper.onEachTick(() -> {
            if (bot[0] == null || zombie[0] == null) return;
            governor.tick(bot[0], arbiter, driver[0]);
            bot[0].gameMode.tick();
            driver[0].tickMining();
            driver[0].tick();
            maxStep[0] = Math.max(maxStep[0], bot[0].position().distanceTo(previous[0]));
            previous[0] = bot[0].position();
        });
        helper.succeedWhen(() -> {
            helper.assertTrue(bot[0] != null && zombie[0] != null, "waiting for cave entities");
            helper.assertTrue(bot[0].isAlive(), "cave-walk body died");
            helper.assertTrue(level.canSeeSky(bot[0].blockPosition()), "body has not left roofed cave");
            helper.assertTrue(bot[0].position().distanceTo(zombie[0].position()) > 12,
                    "body has not reached safe threat distance outside");
            helper.assertTrue(maxStep[0] < 1, "cave exit teleported: " + maxStep[0]);
            AMCP.LOG.info("[AMCP] cave-walk-check outside=true moved={} gap={} maxStep={}",
                    start.distanceTo(bot[0].position()), bot[0].position().distanceTo(zombie[0].position()),
                    maxStep[0]);
            driver[0].stop();
            zombie[0].discard();
            AMCP.REGISTRY.bind(bot[0], ServerHooks.BOT_NAME, true);
            AMCP.REGISTRY.remove(bot[0].getUUID());
        });
    }

    @GameTest(template = "corridor", timeoutTicks = 180, batch = "amcp_safety_clear_hazard")
    public static void clearedHazardStopsRetreatBeforeRecoveryDebounceExpires(GameTestHelper helper) {
        var level = helper.getLevel();
        ServerPlayer[] bot = {null};
        PuppetDriver[] driver = {null};
        TestCharacter context = new TestCharacter();
        SafetyGovernor governor = new SafetyGovernor(context);
        IntentArbiter arbiter = new IntentArbiter();
        context.arbiter(arbiter);
        arbiter.register(new io.github.amcp.exec.SafetyActuator(context));
        boolean[] burning = {true};
        helper.assertTrue(FakePlayer.createFake(level.getServer(), "AMCPClearHazard",
                helper.absoluteVec(new Vec3(2.5, 2.0, 10.5)), Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    driver[0] = new PuppetDriver(fake, context);
                }), "clear-hazard body was not accepted");
        helper.onEachTick(() -> {
            if (bot[0] == null) return;
            bot[0].setHealth(20);
            if (burning[0]) bot[0].setRemainingFireTicks(400);
            else bot[0].clearFire();
            governor.tick(bot[0], arbiter, driver[0]);
        });
        helper.runAfterDelay(20, () -> {
            helper.assertTrue(bot[0] != null, "clear-hazard body did not spawn");
            helper.assertTrue(driver[0].baritone().getCustomGoalProcess().isActive(),
                    "fire never started a retreat");
            burning[0] = false;
            bot[0].clearFire();
            governor.tick(bot[0], arbiter, driver[0]);
            helper.assertTrue(governor.state() == SafetyGovernor.State.DANGER,
                    "danger debounce was bypassed");
            helper.assertTrue(!driver[0].baritone().getCustomGoalProcess().isActive(),
                    "cleared danger kept walking throughout recovery debounce");
            helper.assertTrue(driver[0].retreatStatus() == null, "cleared danger kept a retreat plan");
        });
        helper.runAfterDelay(125, () -> {
            helper.assertTrue(governor.state() == SafetyGovernor.State.NORMAL,
                    "danger never recovered after 100 clear ticks");
            arbiter.tick(0, driver[0]);
            helper.assertTrue(arbiter.active() == null, "recovered safety still owns the body");
            driver[0].stop();
            helper.succeed();
        });
    }

    @GameTest(template = "corridor", timeoutTicks = 400)
    public static void lowHealthBotActuallyEscapes(GameTestHelper helper) {
        var level = helper.getLevel();
        var server = level.getServer();
        server.setDifficulty(Difficulty.EASY, true);
        Vec3 start = helper.absoluteVec(new Vec3(2.5, 2.0, 10.5));
        String name = "AMCPFlee";
        ServerPlayer[] bot = {null};
        Mob[] zombie = {null};
        PuppetDriver[] driver = {null};
        TestCharacter context = new TestCharacter();
        SafetyGovernor governor = new SafetyGovernor(context);
        IntentArbiter arbiter = new IntentArbiter();
        context.arbiter(arbiter);
        arbiter.register(new io.github.amcp.exec.SafetyActuator(context));
        Vec3[] previous = {start};
        Vec3[] zombieStart = {null};
        double[] maxStep = {0.0};

        boolean accepted = FakePlayer.createFake(server, name, start, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    fake.getInventory().clearContent();
                    fake.setHealth(6.0f);
                    driver[0] = new PuppetDriver(fake, context);
                });
        helper.assertTrue(accepted, "SiliconeDolls did not accept flee-test body");

        helper.runAfterDelay(2, () -> {
            helper.assertTrue(bot[0] != null, "flee-test body did not spawn");
            zombie[0] = helper.spawnWithNoFreeWill(EntityType.ZOMBIE,
                    new Vec3(2.5, 2.0, 6.5));
            zombieStart[0] = zombie[0].position();
            helper.assertTrue(start.distanceTo(zombieStart[0]) < 5.0,
                    "threat was not spawned near the bot: " + zombieStart[0]);
            zombie[0].setNoAi(true);
            zombie[0].setTarget(bot[0]);
            zombie[0].setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.LEATHER_HELMET));
            governor.tick(bot[0], arbiter, driver[0]);
        });

        helper.onEachTick(() -> {
            if (bot[0] == null || driver[0] == null || zombie[0] == null) return;
            governor.tick(bot[0], arbiter, driver[0]);
            bot[0].gameMode.tick();
            driver[0].tickMining();
            driver[0].tick();
            maxStep[0] = Math.max(maxStep[0], bot[0].position().distanceTo(previous[0]));
            previous[0] = bot[0].position();
        });

        helper.succeedWhen(() -> {
            helper.assertTrue(bot[0] != null && zombie[0] != null, "waiting for test entities");
            helper.assertTrue(governor.state() == SafetyGovernor.State.DANGER,
                    "low health did not enter DANGER: " + governor.state() + " hp=" + bot[0].getHealth());
            helper.assertTrue(bot[0].position().distanceTo(start) >= 5.0,
                    "fleeing bot has not walked 5 blocks: " + bot[0].position().distanceTo(start));
            double horizontalGap = bot[0].position().distanceTo(zombie[0].position());
            double initialHorizontalGap = start.distanceTo(zombieStart[0]);
            helper.assertTrue(horizontalGap > 12.0 && horizontalGap >= initialHorizontalGap + 4.0,
                    "bot did not create safe distance from threat: initial=" + initialHorizontalGap
                            + " current=" + horizontalGap);
            helper.assertTrue(maxStep[0] < 1.0,
                    "flight teleported instead of walking: " + maxStep[0]);
            helper.assertTrue(bot[0].isAlive(), "bot died while fleeing");
            AMCP.LOG.info("[AMCP] flee-check moved={} initialThreatGap={} threatGap={} maxStep={} state={}",
                    bot[0].position().distanceTo(start), initialHorizontalGap, horizontalGap, maxStep[0],
                    governor.state());
            arbiter.reset();
            driver[0].stop();
        });
    }

    @GameTest(template = "platform", timeoutTicks = 240, batch = "amcp_water_buoyancy")
    public static void idleBotInWaterTreadsAtSurfaceWithoutDrowningLoop(GameTestHelper helper) {
        var level = helper.getLevel();
        level.setDayTime(1_000L);
        Vec3 poolCenter = helper.absoluteVec(new Vec3(5.0, 3.0, 5.0));
        for (Mob stray : level.getEntitiesOfClass(Mob.class,
                net.minecraft.world.phys.AABB.ofSize(poolCenter, 48.0, 32.0, 48.0))) {
            stray.discard();
        }
        for (int x = 1; x <= 9; x++) {
            for (int z = 1; z <= 9; z++) {
                level.setBlockAndUpdate(helper.absolutePos(new BlockPos(x, 1, z)), Blocks.STONE.defaultBlockState());
                boolean dryBank = x <= 3 || x == 9 || z == 1 || z == 9;
                for (int y = 2; y <= 5; y++) {
                    level.setBlockAndUpdate(helper.absolutePos(new BlockPos(x, y, z)),
                            (dryBank ? Blocks.STONE : Blocks.WATER).defaultBlockState());
                }
                for (int y = 6; y <= 9; y++) {
                    level.setBlockAndUpdate(helper.absolutePos(new BlockPos(x, y, z)), Blocks.AIR.defaultBlockState());
                }
            }
        }
        Vec3 underwaterStart = helper.absoluteVec(new Vec3(6.5, 3.0, 5.5));
        ServerPlayer[] bot = {null};
        CharacterRuntime[] runtime = {null};
        boolean[] sawDrowning = {false};
        boolean[] sawDryBankRetreatTarget = {false};
        int[] normalStableTicks = {0};

        helper.assertTrue(FakePlayer.createFake(level.getServer(), "AMCPWaterBuoyancy", underwaterStart, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    fake.getInventory().clearContent();
                    fake.setHealth(20.0f);
                    fake.getFoodData().setFoodLevel(20);
                    fake.getFoodData().setSaturation(20.0f);
                    fake.setAirSupply(90);
                    runtime[0] = AMCP.REGISTRY.bind(fake, ServerHooks.BOT_NAME, true);
                }), "water-buoyancy body was not accepted");

        helper.onEachTick(() -> {
            if (bot[0] == null || runtime[0] == null) return;
            AMCP.REGISTRY.tickServer();
            var safety = runtime[0].safety();
            if (safety.state() == SafetyGovernor.State.DANGER && "DROWNING".equals(safety.reason())) {
                sawDrowning[0] = true;
                RetreatResult retreat = runtime[0].driver().retreatStatus();
                if (retreat != null && retreat.target() != null && RetreatPlanner.safeStand(level, retreat.target())) {
                    sawDryBankRetreatTarget[0] = true;
                }
            }
            if (sawDrowning[0]) {
                if (safety.state() == SafetyGovernor.State.NORMAL) {
                    normalStableTicks[0]++;
                } else if (normalStableTicks[0] > 0) {
                    helper.fail("Bot left NORMAL (" + safety.state() + "/" + safety.reason() + ") after recovering from water");
                }
            }
        });

        helper.succeedWhen(() -> {
            helper.assertTrue(bot[0] != null && runtime[0] != null, "waiting for water-buoyancy body");
            helper.assertTrue(sawDrowning[0], "bot never triggered initial DROWNING rescue");
            helper.assertTrue(sawDryBankRetreatTarget[0],
                    "RetreatPlanner must pick a dry safeStand shore block when escaping DROWNING");
            helper.assertTrue(normalStableTicks[0] >= 50,
                    "waiting for 50 stable NORMAL ticks after DROWNING recovery: " + normalStableTicks[0]);
            helper.assertFalse(bot[0].isEyeInFluid(net.minecraft.tags.FluidTags.WATER),
                    "bot eyes remained submerged while floating/recovering");
            helper.assertTrue(bot[0].getAirSupply() >= 240,
                    "bot failed to hold air supply at surface: air=" + bot[0].getAirSupply());
            helper.assertTrue(bot[0].getHealth() >= 19.0f,
                    "bot took drowning damage during recovery: hp=" + bot[0].getHealth());
            AMCP.REGISTRY.remove(bot[0].getUUID());
        });
    }

    @GameTest(template = "corridor", timeoutTicks = 200, batch = "amcp_safety_retreat_hysteresis")
    public static void hostileRetreatSuppressesMobDefenseAndAvoidsOscillationThrashing(GameTestHelper helper) {
        var level = helper.getLevel();
        var server = level.getServer();
        server.setDifficulty(Difficulty.EASY, true);
        Vec3 start = helper.absoluteVec(new Vec3(2.5, 2.0, 10.5));
        ServerPlayer[] bot = {null};
        CharacterRuntime[] runtime = {null};
        Mob[] zombie = {null};
        boolean[] sawInitialRetreat = {false};
        int[] oscillationTicks = {0};

        helper.assertTrue(FakePlayer.createFake(server, "AMCPRetreatHyst", start, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    fake.getInventory().clearContent();
                    fake.setHealth(6.0f);
                    runtime[0] = AMCP.REGISTRY.bind(fake, ServerHooks.BOT_NAME, true);
                }), "retreat hysteresis body was not accepted");

        helper.runAfterDelay(2, () -> {
            helper.assertTrue(bot[0] != null && runtime[0] != null, "retreat hysteresis body missing");
            zombie[0] = helper.spawnWithNoFreeWill(EntityType.ZOMBIE, new Vec3(2.5, 2.0, 6.5));
            zombie[0].setNoAi(true);
            zombie[0].setTarget(bot[0]);
            zombie[0].setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.LEATHER_HELMET));
        });

        helper.onEachTick(() -> {
            if (bot[0] == null || runtime[0] == null || zombie[0] == null) return;
            AMCP.REGISTRY.tickServer();
            var safety = runtime[0].safety();
            if (safety.state() == SafetyGovernor.State.DANGER) {
                helper.assertTrue(runtime[0].controller().getShouldDefendFromHostiles(),
                        "MobDefenseChain must stay suppressed (shouldDefendFromHostiles=true) during DANGER retreat");
                if (runtime[0].driver().retreatStatus() != null) {
                    sawInitialRetreat[0] = true;
                }
            }
            if (sawInitialRetreat[0]) {
                oscillationTicks[0]++;
                // Oscillate threat visibility/distance briefly without clearing retreat before hysteresis expires.
                if (oscillationTicks[0] <= 8) {
                    zombie[0].setTarget(null);
                    zombie[0].setPos(bot[0].getX(), bot[0].getY(), bot[0].getZ() - 10.5);
                } else {
                    zombie[0].setPos(bot[0].getX(), bot[0].getY(), bot[0].getZ() - 4.5);
                    zombie[0].setTarget(bot[0]);
                }
            }
        });

        helper.succeedWhen(() -> {
            helper.assertTrue(bot[0] != null && runtime[0] != null && zombie[0] != null, "waiting for setup");
            helper.assertTrue(sawInitialRetreat[0], "retreat never started");
            helper.assertTrue(oscillationTicks[0] >= 25,
                    "waiting for oscillation window: " + oscillationTicks[0]);
            helper.assertTrue(runtime[0].safety().state() == SafetyGovernor.State.DANGER,
                    "body left DANGER unexpectedly: " + runtime[0].safety().state());
            helper.assertTrue(runtime[0].controller().getShouldDefendFromHostiles(),
                    "MobDefenseChain must stay suppressed during hostile DANGER");
            helper.assertTrue(runtime[0].driver().retreatStatus() != null,
                    "active retreat should survive brief <20t threat oscillation without thrashing");
            runtime[0].driver().stop();
            zombie[0].discard();
            AMCP.REGISTRY.remove(bot[0].getUUID());
        });
    }

    @GameTest(template = "corridor", timeoutTicks = 400, batch = "amcp_travel_close_combat")
    public static void travelEngagesAndKillsCloseManageableZombieThenResumesGoal(GameTestHelper helper) {
        var level = helper.getLevel();
        var server = level.getServer();
        server.setDifficulty(Difficulty.EASY, true);
        Vec3 start = helper.absoluteVec(new Vec3(2.5, 2.0, 3.5));
        BlockPos dest = helper.absolutePos(new BlockPos(2, 2, 22));
        ServerPlayer[] bot = {null};
        CharacterRuntime[] runtime = {null};
        Mob[] zombie = {null};
        boolean[] sawCombat = {false};

        helper.assertTrue(FakePlayer.createFake(server, "AMCPTravelFight", start, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    fake.getInventory().clearContent();
                    fake.setHealth(18.0f);
                    fake.getInventory().setItem(0, new ItemStack(Items.NETHERITE_SWORD));
                    fake.getInventory().selected = 0;
                    runtime[0] = AMCP.REGISTRY.bind(fake, ServerHooks.BOT_NAME, true);
                }), "travel-fight body was not accepted");

        helper.runAfterDelay(2, () -> {
            helper.assertTrue(bot[0] != null && runtime[0] != null, "travel-fight body missing");
            zombie[0] = helper.spawnWithNoFreeWill(EntityType.ZOMBIE, new Vec3(2.5, 2.0, 7.5));
            zombie[0].setHealth(6.0f);
            zombie[0].setTarget(bot[0]);
            runtime[0].submit(Intent.command(Intent.Kind.MOVE, "mind.goto", 200,
                    Map.of("x", dest.getX(), "y", dest.getY(), "z", dest.getZ(), "radius", 2),
                    "arrived at " + dest.toShortString(), Long.MAX_VALUE));
        });

        helper.onEachTick(() -> {
            if (bot[0] == null || runtime[0] == null) return;
            AMCP.REGISTRY.tickServer();
            var safety = runtime[0].safety();
            helper.assertFalse(safety.state() == SafetyGovernor.State.DANGER,
                    "close manageable zombie during travel should fight, not DANGER retreat: " + safety.reason());
            if (safety.isCombatRunnerActive() || runtime[0].driver().isControllerCombatActive()) {
                sawCombat[0] = true;
            }
        });

        helper.succeedWhen(() -> {
            helper.assertTrue(bot[0] != null && runtime[0] != null && zombie[0] != null, "waiting for setup");
            helper.assertTrue(sawCombat[0], "bot never engaged close zombie during travel");
            helper.assertFalse(zombie[0].isAlive(), "close zombie is still alive");
            double distToDest = Math.sqrt(bot[0].position().distanceToSqr(Vec3.atCenterOf(dest)));
            helper.assertTrue(distToDest <= 3.0, "waiting for resumed travel arrival, dist=" + distToDest);
            helper.assertTrue(runtime[0].arbiter().active() == null
                            || runtime[0].arbiter().active().kind() != Intent.Kind.SAFETY,
                    "safety preempted travel");
            runtime[0].driver().stop();
            AMCP.REGISTRY.remove(bot[0].getUUID());
        });
    }

    @GameTest(template = "corridor", timeoutTicks = 280, batch = "amcp_travel_far_ignore")
    public static void travelIgnoresFarHostileAndKeepsWalking(GameTestHelper helper) {
        var level = helper.getLevel();
        var server = level.getServer();
        server.setDifficulty(Difficulty.EASY, true);
        Vec3 start = helper.absoluteVec(new Vec3(2.5, 2.0, 3.5));
        BlockPos walkDest = helper.absolutePos(new BlockPos(2, 2, 13));
        ServerPlayer[] bot = {null};
        CharacterRuntime[] runtime = {null};
        Mob[] farZombie = {null};

        helper.assertTrue(FakePlayer.createFake(server, "AMCPTravelIgnore", start, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    fake.getInventory().clearContent();
                    fake.setHealth(18.0f);
                    fake.getInventory().setItem(0, new ItemStack(Items.IRON_SWORD));
                    fake.getInventory().selected = 0;
                    runtime[0] = AMCP.REGISTRY.bind(fake, ServerHooks.BOT_NAME, true);
                }), "travel-ignore body was not accepted");

        helper.runAfterDelay(2, () -> {
            helper.assertTrue(bot[0] != null && runtime[0] != null, "travel-ignore body missing");
            // Keep stationary zombie >= 12 blocks away from any walk position in z=[3..13].
            farZombie[0] = helper.spawnWithNoFreeWill(EntityType.ZOMBIE, new Vec3(2.5, 2.0, 26.5));
            farZombie[0].setNoAi(true);
            farZombie[0].setTarget(bot[0]);
            runtime[0].submit(Intent.command(Intent.Kind.MOVE, "mind.goto", 200,
                    Map.of("x", walkDest.getX(), "y", walkDest.getY(), "z", walkDest.getZ(), "radius", 1),
                    "arrived at " + walkDest.toShortString(), Long.MAX_VALUE));
        });

        helper.onEachTick(() -> {
            if (bot[0] == null || runtime[0] == null) return;
            AMCP.REGISTRY.tickServer();
            var safety = runtime[0].safety();
            helper.assertFalse(safety.isCombatRunnerActive(),
                    "far hostile (>8 blocks) must not trigger combat while traveling");
            helper.assertFalse(safety.state() == SafetyGovernor.State.DANGER,
                    "far hostile (>8 blocks) must not trigger DANGER while traveling: " + safety.reason());
        });

        helper.succeedWhen(() -> {
            helper.assertTrue(bot[0] != null && runtime[0] != null && farZombie[0] != null, "waiting for setup");
            double distToDest = Math.sqrt(bot[0].position().distanceToSqr(Vec3.atCenterOf(walkDest)));
            helper.assertTrue(distToDest <= 2.0, "waiting for travel arrival ignoring far hostile, dist=" + distToDest);
            helper.assertTrue(farZombie[0].isAlive(), "far zombie should have been ignored");
            runtime[0].driver().stop();
            farZombie[0].discard();
            AMCP.REGISTRY.remove(bot[0].getUUID());
        });
    }

    @GameTest(template = "corridor", timeoutTicks = 160, batch = "amcp_safety_enderman_no_thrash_r70")
    public static void distantAggroedEndermanAt14BlocksDoesNotThrashDangerR70(GameTestHelper helper) {
        var level = helper.getLevel();
        var server = level.getServer();
        server.setDifficulty(Difficulty.EASY, true);
        Vec3 start = helper.absoluteVec(new Vec3(2.5, 2.0, 3.5));
        ServerPlayer[] bot = {null};
        CharacterRuntime[] runtime = {null};
        Mob[] enderman = {null};
        int[] dangerEntries = {0};

        helper.assertTrue(FakePlayer.createFake(server, "AMCPEndermanNoThrash", start, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    fake.getInventory().clearContent();
                    fake.setHealth(20.0f);
                    fake.getInventory().setItem(0, new ItemStack(Items.IRON_SWORD));
                    fake.getInventory().selected = 0;
                    runtime[0] = AMCP.REGISTRY.bind(fake, ServerHooks.BOT_NAME, true);
                }), "enderman test body was not accepted");

        helper.runAfterDelay(2, () -> {
            helper.assertTrue(bot[0] != null && runtime[0] != null, "body missing");
            // Spawn aggroed Enderman ~14 blocks away (inside box16, outside 12m engageCount radius).
            enderman[0] = helper.spawnWithNoFreeWill(EntityType.ENDERMAN, new Vec3(2.5, 2.0, 17.5));
            enderman[0].setNoAi(true);
            enderman[0].setTarget(bot[0]);
        });

        helper.onEachTick(() -> {
            if (bot[0] == null || runtime[0] == null || enderman[0] == null) return;
            AMCP.REGISTRY.tickServer();
            if (runtime[0].safety().state() == SafetyGovernor.State.DANGER) {
                dangerEntries[0]++;
            }
        });

        helper.runAfterDelay(50, () -> {
            helper.assertTrue(dangerEntries[0] == 0,
                    "Healthy bot with sword must NOT enter DANGER for aggroed Enderman >12 blocks away, saw DANGER ticks="
                            + dangerEntries[0] + " reason=" + runtime[0].safety().reason());
            // Move Enderman behind a 2-block-high solid stone wall at 8 blocks: occluded target must not thrash DANGER.
            for (int y = 2; y <= 4; y++) {
                helper.setBlock(new BlockPos(1, y, 7), Blocks.STONE);
                helper.setBlock(new BlockPos(2, y, 7), Blocks.STONE);
                helper.setBlock(new BlockPos(3, y, 7), Blocks.STONE);
            }
            enderman[0].setPos(helper.absoluteVec(new Vec3(2.5, 2.0, 11.5)));
        });

        helper.runAfterDelay(90, () -> {
            helper.assertTrue(dangerEntries[0] == 0,
                    "Occluded aggroed Enderman behind stone wall must NOT enter DANGER, saw ticks="
                            + dangerEntries[0]);
            // Verify real urgent close low-HP threat STILL enters DANGER cleanly.
            bot[0].setHealth(5.0f);
            enderman[0].setPos(helper.absoluteVec(new Vec3(2.5, 2.0, 5.5)));
        });

        helper.runAfterDelay(110, () -> {
            helper.assertTrue(runtime[0].safety().state() == SafetyGovernor.State.DANGER,
                    "Urgent close low-HP threat must still enter DANGER, state=" + runtime[0].safety().state());
            runtime[0].driver().stop();
            enderman[0].discard();
            AMCP.REGISTRY.remove(bot[0].getUUID());
            helper.succeed();
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 120, batch = "amcp_spi_and_playbook_r70")
    public static void spiAdvancementFallbackAndCrossSessionPlanNoteR70(GameTestHelper helper) {
        var level = helper.getLevel();
        var server = level.getServer();
        Vec3 start = helper.absoluteVec(new Vec3(3.5, 3.0, 3.5));
        ServerPlayer[] bot = {null};
        CharacterRuntime[] runtime = {null};

        var dbFile = server.getServerDirectory().resolve("amcp-spi-playbook-r70.db");
        try {
            java.nio.file.Files.deleteIfExists(dbFile);
        } catch (Exception ignored) {
            // GameTest temp file cleanup
        }
        io.github.amcp.memory.MemoryService.open(dbFile);

        helper.assertTrue(FakePlayer.createFake(server, "AMCPSpiR70", start, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    runtime[0] = AMCP.REGISTRY.bind(fake, ServerHooks.BOT_NAME, true);
                }), "spi test body not accepted");

        @SuppressWarnings("unchecked")
        java.util.concurrent.CompletableFuture<String>[] future = new java.util.concurrent.CompletableFuture[1];
        helper.runAfterDelay(4, () -> {
            var tools = new io.github.amcp.mind.ActionTools(runtime[0]);
            future[0] = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                String advOverview = tools.quest("overview", "advancements");
                String spiReport = tools.lookup("modpack", "spi");
                String savedNote = tools.plan("note", "mekanism_tip", "", "冶金灌注机左侧放红石右侧放铁锭");
                String notesList = tools.plan("notes", "", "", "");
                String guideHit = tools.lookup("guide", "mekanism_tip");
                return advOverview + "\n===\n" + spiReport + "\n===\n" + savedNote + "\n===\n" + notesList + "\n===\n" + guideHit;
            });
        });

        helper.succeedWhen(() -> {
            if (future[0] == null) {
                helper.fail("waiting for spi test setup");
                return;
            }
            AMCP.REGISTRY.tickServer();
            helper.assertTrue(future[0].isDone(), "waiting for async spi & plan note checks");
            try {
                String res = future[0].join();
                helper.assertTrue(res.contains("原版与模组进度 (Advancements)"),
                        "Expected VanillaAdvancementProgressionProvider output, got: " + res);
                helper.assertTrue(res.contains("vanilla:advancements") && res.contains("neoforge:item_handler"),
                        "Expected SPI registry report, got: " + res);
                helper.assertTrue(res.contains("已持久化跨局模组笔记 [mekanism_tip]"),
                        "Expected plan('note') confirmation, got: " + res);
                helper.assertTrue(res.contains("冶金灌注机左侧放红石右侧放铁锭"),
                        "Expected saved note in notes list & lookup('guide'), got: " + res);
            } finally {
                AMCP.REGISTRY.remove(bot[0].getUUID());
            }
        });
    }
}
