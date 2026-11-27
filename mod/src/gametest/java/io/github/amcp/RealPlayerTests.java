package io.github.amcp;

import dev.anvilcraft.rg.sd.entity.FakePlayer;
import io.github.amcp.build.BuildPlan;
import io.github.amcp.build.MaterialPlan;
import io.github.amcp.build.SimpleSchematic;
import io.github.amcp.build.SiteLighting;
import io.github.amcp.embodiment.Embodiment;
import io.github.amcp.embodiment.SpeechQueue;
import io.github.amcp.exec.Actuator;
import io.github.amcp.exec.MoveActuator;
import io.github.amcp.memory.MemoryService;
import io.github.amcp.snapshot.HostState;
import io.github.amcp.snapshot.InventoryReport;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * vx1 §11 core items: one GameTest per behaviour the owner asked for. Each test
 * asserts a world fact or a typed result, not just "no exception".
 */
@GameTestHolder(AMCP.MODID)
@PrefixGameTestTemplate(false)
public final class RealPlayerTests {

    // ---------------------------------------------------------------- §11.1

    @GameTest(template = "scaffold_arena", timeoutTicks = 80, batch = "amcp_real_host")
    public static void hostStateReadsThePerson(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        ServerPlayer[] bot = {null};
        ServerPlayer[] host = {null};
        FakePlayer.createFake(server, "P9HostBot", helper.absoluteVec(new Vec3(2.5, 3.0, 2.5)),
                Vec2.ZERO, helper.getLevel(), GameType.SURVIVAL, false, fake -> bot[0] = fake);
        FakePlayer.createFake(server, "P9Host", helper.absoluteVec(new Vec3(5.5, 3.0, 2.5)),
                Vec2.ZERO, helper.getLevel(), GameType.SURVIVAL, false, fake -> host[0] = fake);
        helper.runAfterDelay(8, () -> {
            helper.assertTrue(bot[0] != null && host[0] != null, "bodies did not spawn");
            ServerPlayer h = host[0];
            h.setYRot(90.0f);
            h.setXRot(0.0f);
            h.setYHeadRot(90.0f);
            h.setShiftKeyDown(true);
            h.getInventory().setItem(0, new ItemStack(Items.OAK_PLANKS, 12));

            TestCharacter context = new TestCharacter().body(bot[0]);
            var driver = new PuppetDriver(bot[0], context);
            var publisher = new io.github.amcp.snapshot.SnapshotPublisher(context, 1);
            publisher.tick(bot[0], driver, null);
            HostState state = publisher.latest().host().orElse(null);
            helper.assertTrue(state != null, "no host state published");
            helper.assertTrue("minecraft:oak_planks".equals(state.heldItem()),
                    "held item missing: " + state);
            helper.assertTrue(state.crouching(), "crouch flag missing: " + state);
            helper.assertTrue(state.lookingAtMe(), "aim cone did not see the bot: " + state);
            helper.assertTrue(state.nearbyTicks() >= 0, "session clock missing");
            helper.assertTrue(state.activity().contains("蹲"), "activity text: " + state);
            helper.succeed();
        });
    }

    // ---------------------------------------------------------------- §11.2

    @GameTest(template = "scaffold_arena", timeoutTicks = 60, batch = "amcp_real_inventory")
    public static void inventorySummaryComesFromTheRealStacks(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        ServerPlayer[] bot = {null};
        FakePlayer.createFake(server, "P9Inv", helper.absoluteVec(new Vec3(2.5, 3.0, 2.5)),
                Vec2.ZERO, helper.getLevel(), GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.runAfterDelay(8, () -> {
            helper.assertTrue(bot[0] != null, "body did not spawn");
            var inventory = bot[0].getInventory();
            inventory.clearContent();
            inventory.setItem(0, new ItemStack(Items.OAK_PLANKS, 10));
            inventory.setItem(1, new ItemStack(Items.STONE, 5));
            inventory.setItem(2, new ItemStack(Items.DIRT, 2));
            var summary = InventoryReport.summary(bot[0], 8);
            helper.assertTrue(!summary.isEmpty() && summary.get(0).equals(
                    "minecraft:oak_planks:10"), "summary order is wrong: " + summary);
            helper.assertTrue(InventoryReport.count(bot[0], Items.OAK_PLANKS) == 10,
                    "real count is wrong");
            TestCharacter context = new TestCharacter().body(bot[0]);
            var driver = new PuppetDriver(bot[0], context);
            var publisher = new io.github.amcp.snapshot.SnapshotPublisher(context, 1);
            publisher.tick(bot[0], driver, null);
            helper.assertTrue(publisher.latest().self().inventorySummary()
                    .contains("minecraft:oak_planks:10"),
                    "snapshot summary missing: "
                            + publisher.latest().self().inventorySummary());
            helper.succeed();
        });
    }

    // ---------------------------------------------------------------- §11.3

    @GameTest(template = "scaffold_arena", timeoutTicks = 40, batch = "amcp_real_speech")
    public static void interruptLeavesOneTailAndStopsTheRest(GameTestHelper helper) {
        long[] now = {0};
        SpeechQueue queue = new SpeechQueue(() -> now[0]);
        queue.enqueue("第一句", 0);
        queue.enqueue("第二句", 0);
        queue.interrupt(true);
        helper.assertTrue(queue.pendingTexts().equals(List.of("——你说。")),
                "graceful interrupt queue=" + queue.pendingTexts());
        queue.interrupt(false);
        helper.assertTrue(queue.pendingTexts().isEmpty(),
                "hard interrupt left speech: " + queue.pendingTexts());
        helper.assertTrue("我家在东边".equals(AmcpChat.rememberedFact("请记住我家在东边")),
                "remembered fact extraction changed");
        helper.succeed();
    }

    // ---------------------------------------------------------------- §11.4

    @GameTest(template = "scaffold_arena", timeoutTicks = 80, batch = "amcp_real_gaze")
    public static void gazeMeetsTheHostLookingAtMe(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        ServerPlayer[] bot = {null};
        ServerPlayer[] host = {null};
        FakePlayer.createFake(server, "P9GazeBot", helper.absoluteVec(new Vec3(2.5, 3.0, 2.5)),
                Vec2.ZERO, helper.getLevel(), GameType.SURVIVAL, false, fake -> bot[0] = fake);
        FakePlayer.createFake(server, "P9GazeHost", helper.absoluteVec(new Vec3(6.5, 3.0, 2.5)),
                Vec2.ZERO, helper.getLevel(), GameType.SURVIVAL, false, fake -> host[0] = fake);
        helper.runAfterDelay(8, () -> {
            helper.assertTrue(bot[0] != null && host[0] != null, "bodies did not spawn");
            host[0].setYRot(90.0f);
            host[0].setXRot(0.0f);
            host[0].setYHeadRot(90.0f);
            long[] now = {100};
            TestCharacter context = new TestCharacter().body(bot[0]);
            Embodiment embodiment = new Embodiment(context.arbiter(), () -> null,
                    () -> false, () -> now[0]);
            embodiment.setHostFinder((b, range) -> host[0]);
            embodiment.tick(bot[0], null);
            helper.assertTrue(embodiment.debugState(bot[0]).contains("gaze=host:meet"),
                    "reciprocity did not fire: " + embodiment.debugState(bot[0]));
            embodiment.onThinking(bot[0]);
            now[0] = 101;
            embodiment.tick(bot[0], null);
            helper.assertTrue(embodiment.debugState(bot[0]).contains("gaze=thinking"),
                    "thinking glance missing: " + embodiment.debugState(bot[0]));
            helper.succeed();
        });
    }

    // ---------------------------------------------------------------- §11.5

    @GameTest(template = "scaffold_arena", timeoutTicks = 80, batch = "amcp_real_space")
    public static void personalSpaceStepsAside(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        ServerPlayer[] bot = {null};
        ServerPlayer[] host = {null};
        FakePlayer.createFake(server, "P9SpaceBot", helper.absoluteVec(new Vec3(2.5, 3.0, 2.5)),
                Vec2.ZERO, helper.getLevel(), GameType.SURVIVAL, false, fake -> bot[0] = fake);
        FakePlayer.createFake(server, "P9SpaceHost", helper.absoluteVec(new Vec3(3.1, 3.0, 2.5)),
                Vec2.ZERO, helper.getLevel(), GameType.SURVIVAL, false, fake -> host[0] = fake);
        helper.runAfterDelay(8, () -> {
            helper.assertTrue(bot[0] != null && host[0] != null, "bodies did not spawn");
            long[] now = {0};
            TestCharacter context = new TestCharacter().body(bot[0]);
            Embodiment embodiment = new Embodiment(context.arbiter(), () -> null,
                    () -> false, () -> now[0]);
            embodiment.setHostFinder((b, range) -> host[0]);
            List<Vec3> steps = new ArrayList<>();
            embodiment.setStepAside(steps::add);
            embodiment.tick(bot[0], null);
            helper.assertTrue(!steps.isEmpty(), "no step aside inside personal space");
            Vec3 target = steps.get(0);
            double distance = Math.sqrt(target.distanceToSqr(host[0].position()));
            helper.assertTrue(distance >= 1.8,
                    "step target is still inside personal space: " + distance);
            boolean nodded = embodiment.nod(bot[0]);
            helper.assertTrue(nodded, "nod was refused while idle");
            now[0] = 5;
            embodiment.tick(bot[0], null);
            helper.assertTrue(embodiment.debugState(bot[0]).contains("gaze=nod")
                            || embodiment.debugState(bot[0]).contains("nodLeft="),
                    "nod gesture did not run: " + embodiment.debugState(bot[0]));
            helper.succeed();
        });
    }

    // ---------------------------------------------------------------- §11.6

    @GameTest(template = "scaffold_arena", timeoutTicks = 40, batch = "amcp_real_follow")
    public static void followBandHasHysteresis(GameTestHelper helper) {
        helper.assertTrue(MoveActuator.followBand(1.0) == MoveActuator.FollowBand.STOP,
                "close host must stop the follow");
        helper.assertTrue(MoveActuator.followBand(3.0) == MoveActuator.FollowBand.HOLD,
                "mid band must hold, not twitch");
        helper.assertTrue(MoveActuator.followBand(6.0) == MoveActuator.FollowBand.FOLLOW,
                "moving host must resume the follow");
        helper.succeed();
    }

    // ---------------------------------------------------------------- §11.3/11.5

    @GameTest(template = "scaffold_arena", timeoutTicks = 60, batch = "amcp_real_crouch_timing")
    public static void crouchGreetsAfterTheReplyNotTheMessage(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        ServerPlayer[] bot = {null};
        FakePlayer.createFake(server, "P9Crouch", helper.absoluteVec(new Vec3(2.5, 3.0, 2.5)),
                Vec2.ZERO, helper.getLevel(), GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.runAfterDelay(8, () -> {
            helper.assertTrue(bot[0] != null, "body did not spawn");
            long[] now = {0};
            TestCharacter context = new TestCharacter().body(bot[0]);
            Embodiment embodiment = new Embodiment(context.arbiter(), () -> null,
                    () -> false, () -> now[0]);
            embodiment.onHostSpoke("jiuqio");
            now[0] = 1;
            embodiment.tick(bot[0], null);
            helper.assertTrue(!bot[0].isShiftKeyDown(),
                    "the body crouched the instant the host typed");
            embodiment.onReplyFinished();
            now[0] = 2;
            embodiment.tick(bot[0], null);
            helper.assertTrue(bot[0].isShiftKeyDown(),
                    "no crouch greet after the reply finished");
            helper.succeed();
        });
    }

    // ---------------------------------------------------------------- §11.6

    @GameTest(template = "scaffold_arena", timeoutTicks = 60, batch = "amcp_real_follow_fall")
    public static void followAllowsAFourBlockDropAndRestoresIt(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        ServerPlayer[] bot = {null};
        ServerPlayer[] host = {null};
        FakePlayer.createFake(server, "P9FallBot", helper.absoluteVec(new Vec3(2.5, 3.0, 2.5)),
                Vec2.ZERO, helper.getLevel(), GameType.SURVIVAL, false, fake -> bot[0] = fake);
        FakePlayer.createFake(server, "P9FallHost", helper.absoluteVec(new Vec3(5.5, 3.0, 2.5)),
                Vec2.ZERO, helper.getLevel(), GameType.SURVIVAL, false, fake -> host[0] = fake);
        helper.runAfterDelay(8, () -> {
            helper.assertTrue(bot[0] != null && host[0] != null, "bodies did not spawn");
            bot[0].getInventory().clearContent();
            TestCharacter context = new TestCharacter().body(bot[0]);
            var driver = new PuppetDriver(bot[0], context);
            context.driver(driver);
            int initial = driver.baritone().settings().maxFallHeightNoWater.get();
            MoveActuator actuator = new MoveActuator(context);
            Intent followNoClutch = Intent.command(Intent.Kind.MOVE, "test", 40,
                    Map.of("player", host[0].getName().getString()), "following",
                    Intent.deadlineFor(Intent.Kind.MOVE, 0));
            actuator.start(followNoClutch);
            helper.assertTrue(driver.baritone().settings().maxFallHeightNoWater.get() <= 3,
                    "empty-handed follow must not allow unprotected high drop, got="
                            + driver.baritone().settings().maxFallHeightNoWater.get());
            actuator.stop("test-no-clutch");

            bot[0].getInventory().setItem(0, new ItemStack(Items.WATER_BUCKET));
            Intent followWithClutch = Intent.command(Intent.Kind.MOVE, "test", 40,
                    Map.of("player", host[0].getName().getString()), "following",
                    Intent.deadlineFor(Intent.Kind.MOVE, 0));
            actuator.start(followWithClutch);
            helper.assertTrue(driver.baritone().settings().maxFallHeightNoWater.get() >= 4,
                    "follow with water bucket should allow roof drop, got="
                            + driver.baritone().settings().maxFallHeightNoWater.get());
            actuator.stop("test");
            helper.assertTrue(driver.baritone().settings().maxFallHeightNoWater.get() == initial,
                    "fall height was not restored: "
                            + driver.baritone().settings().maxFallHeightNoWater.get());
            bot[0].getInventory().clearContent();
            helper.succeed();
        });
    }

    // ---------------------------------------------------------------- §11.7

    @GameTest(template = "scaffold_arena", timeoutTicks = 80, batch = "amcp_real_idle")
    public static void idleShiftsAndEatsWhenHungry(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        ServerPlayer[] bot = {null};
        FakePlayer.createFake(server, "P9Idle", helper.absoluteVec(new Vec3(2.5, 3.0, 2.5)),
                Vec2.ZERO, helper.getLevel(), GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.runAfterDelay(8, () -> {
            helper.assertTrue(bot[0] != null, "body did not spawn");
            long[] now = {0};
            TestCharacter context = new TestCharacter().body(bot[0]);
            Embodiment embodiment = new Embodiment(context.arbiter(), () -> null,
                    () -> false, () -> now[0]);
            List<Vec3> steps = new ArrayList<>();
            embodiment.setStepAside(steps::add);
            now[0] = 1_000;
            embodiment.tick(bot[0], null);
            now[0] = 3_000;
            embodiment.tick(bot[0], null);
            helper.assertTrue(steps.isEmpty(),
                    "alone idle body should NOT randomly step (replaced by 16s safe-idle AI autonomy): "
                            + steps.size());

            bot[0].getInventory().setItem(0, new ItemStack(Items.BREAD, 3));
            bot[0].getFoodData().setFoodLevel(10);
            context.safety().tick(bot[0], context.arbiter(), null);
            helper.assertTrue(bot[0].isUsingItem()
                            && bot[0].getUseItem().is(Items.BREAD),
                    "a hungry body did not eat: food="
                            + bot[0].getFoodData().getFoodLevel());
            helper.succeed();
        });
    }

    // ---------------------------------------------------------------- §11.8

    @GameTest(template = "scaffold_arena", timeoutTicks = 60, batch = "amcp_real_memory")
    public static void memoryIsPerCharacterAndHonestAboutEmpty(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        java.nio.file.Path dir = server.getServerDirectory().resolve("amcp-memory-p9");
        try {
            MemoryService.openFor("P9A", dir, "a");
            MemoryService.openFor("P9B", dir, "b");
            var a = MemoryService.storeFor("P9A");
            var b = MemoryService.storeFor("P9B");
            helper.assertTrue(a != null && b != null, "per-character stores did not open");
            a.rememberEpisode("from jiuqio: 我家在东边", 5, "host:jiuqio");
            helper.assertTrue(a.recentEpisodes(5).stream()
                            .anyMatch(episode -> episode.summary().contains("我家在东边")),
                    "fact was not stored");
            helper.assertTrue(b.recentEpisodes(5).isEmpty(),
                    "B remembered A's fact");
            helper.assertTrue(b.recentEpisodes(5).isEmpty(),
                    "B has episodes it was never told");
            helper.assertTrue(a.pruneEpisodes(14, 2) == 0,
                    "a fresh fact was pruned");
        } finally {
            MemoryService.closeAll();
            try {
                java.nio.file.Files.deleteIfExists(dir.resolve("a.db"));
                java.nio.file.Files.deleteIfExists(dir.resolve("b.db"));
            } catch (Exception ignored) {
            }
        }
        helper.succeed();
    }

    // ---------------------------------------------------------------- §11.9

    @GameTest(template = "scaffold_arena", timeoutTicks = 80, batch = "amcp_real_container")
    public static void containerReadsRequireReachAndLineOfSight(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        ServerPlayer[] bot = {null};
        FakePlayer.createFake(server, "P9Chest", helper.absoluteVec(new Vec3(2.5, 3.0, 2.5)),
                Vec2.ZERO, helper.getLevel(), GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.runAfterDelay(8, () -> {
            helper.assertTrue(bot[0] != null, "body did not spawn");
            BlockPos chestAbs = helper.absolutePos(new BlockPos(6, 3, 2));
            helper.getLevel().setBlockAndUpdate(chestAbs, Blocks.CHEST.defaultBlockState());
            var chest = (net.minecraft.world.level.block.entity.ChestBlockEntity)
                    helper.getLevel().getBlockEntity(chestAbs);
            chest.setItem(0, new ItemStack(Items.STONE, 3));
            BlockPos wallLow = chestAbs.offset(-2, 0, 0);
            BlockPos wallHigh = wallLow.above();
            helper.getLevel().setBlockAndUpdate(wallLow, Blocks.STONE.defaultBlockState());
            helper.getLevel().setBlockAndUpdate(wallHigh, Blocks.STONE.defaultBlockState());
            helper.assertTrue(!AmcpContainer.canReach(bot[0], chestAbs),
                    "a chest behind a wall was considered reachable");
            helper.assertTrue(AmcpContainer.containerSummary(bot[0], chestAbs) == null,
                    "a chest behind a wall was read");

            helper.getLevel().setBlockAndUpdate(wallLow, Blocks.AIR.defaultBlockState());
            helper.getLevel().setBlockAndUpdate(wallHigh, Blocks.AIR.defaultBlockState());
            var hit = bot[0].level().clip(new net.minecraft.world.level.ClipContext(
                    bot[0].getEyePosition(), Vec3.atCenterOf(chestAbs),
                    net.minecraft.world.level.ClipContext.Block.COLLIDER,
                    net.minecraft.world.level.ClipContext.Fluid.NONE, bot[0]));
            helper.assertTrue(AmcpContainer.canReach(bot[0], chestAbs),
                    "a visible chest was not reachable: bot=" + bot[0].position()
                            + " eye=" + bot[0].getEyePosition() + " chest=" + chestAbs
                            + " distance=" + Math.sqrt(bot[0].getEyePosition()
                            .distanceToSqr(Vec3.atCenterOf(chestAbs)))
                            + " clip=" + hit.getType() + " " + hit.getLocation()
                            + " block=" + hit.getBlockPos() + " state="
                            + bot[0].level().getBlockState(hit.getBlockPos())
                            + " chestState=" + bot[0].level().getBlockState(chestAbs)
                            + " west1=" + bot[0].level().getBlockState(chestAbs.offset(-1, 0, 0))
                            + " west2=" + bot[0].level().getBlockState(chestAbs.offset(-2, 0, 0))
                            + " wallLow=" + bot[0].level().getBlockState(wallLow)
                            + " wallHigh=" + bot[0].level().getBlockState(wallHigh)
                            + " ray=" + bot[0].getEyePosition() + "->"
                            + Vec3.atCenterOf(chestAbs));
            var summary = AmcpContainer.containerSummary(bot[0], chestAbs);
            helper.assertTrue(summary != null
                            && summary.getOrDefault("minecraft:stone", 0) == 3,
                    "open chest read wrong: " + summary);
            helper.assertTrue(bot[0].containerMenu == bot[0].inventoryMenu,
                    "the chest was left open");
            var tools = new io.github.amcp.memory.MemoryTools(
                    new TestCharacter().body(bot[0]));
            String read = tools.readContainer(
                    helper.getLevel().dimension().location().toString(),
                    chestAbs.getX(), chestAbs.getY(), chestAbs.getZ());
            helper.assertTrue(read.contains("stone") || read.contains("3"),
                    "readContainer tool failed: " + read);

            TestCharacter context = new TestCharacter().body(bot[0]);
            var driver = new PuppetDriver(bot[0], context);
            var publisher = new io.github.amcp.snapshot.SnapshotPublisher(context, 1);
            publisher.tick(bot[0], driver, null);
            boolean listed = publisher.latest().terrain().notableBlocks().stream()
                    .anyMatch(block -> block.block().contains("chest")
                            && block.pos().equals(chestAbs));
            helper.assertTrue(listed, "snapshot did not list the chest with coordinates: "
                    + publisher.latest().terrain().notableBlocks());
            helper.succeed();
        });
    }

    // ---------------------------------------------------------------- §11.10

    @GameTest(template = "scaffold_arena", timeoutTicks = 80, batch = "amcp_real_combat")
    public static void shieldRaisedAndMiningCanceledWhenTargeted(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        ServerPlayer[] bot = {null};
        FakePlayer.createFake(server, "P9Combat", helper.absoluteVec(new Vec3(2.5, 3.0, 2.5)),
                Vec2.ZERO, helper.getLevel(), GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.runAfterDelay(8, () -> {
            helper.assertTrue(bot[0] != null, "body did not spawn");
            bot[0].setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Items.SHIELD));
            Zombie zombie = helper.spawnWithNoFreeWill(EntityType.ZOMBIE,
                    new Vec3(4.0, 3.0, 2.5));
            zombie.setTarget(bot[0]);

            TestCharacter context = new TestCharacter().body(bot[0]);
            var driver = new PuppetDriver(bot[0], context);
            context.arbiter().register(new StubMine());
            context.arbiter().submit(Intent.command(Intent.Kind.MINE, "test", 40,
                    Map.of(), "stub", Intent.deadlineFor(Intent.Kind.MINE, 0)), driver);
            helper.assertTrue(context.arbiter().active() != null
                            && context.arbiter().active().kind() == Intent.Kind.MINE,
                    "mine intent did not start");

            context.safety().tick(bot[0], context.arbiter(), driver);
            helper.assertTrue(bot[0].isUsingItem()
                            && bot[0].getUseItem().is(Items.SHIELD),
                    "shield was not raised before the hit");
            var active = context.arbiter().active();
            helper.assertTrue(active == null || active.kind() != Intent.Kind.MINE,
                    "mining continued while a mob targeted the body");
            boolean canceled = context.journal().recent(20).stream()
                    .anyMatch(event -> event.detail().contains("MINE canceled"));
            helper.assertTrue(canceled, "mining cancel was not journaled");
            helper.succeed();
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 80, batch = "amcp_real_torch")
    public static void nightBuildPlacesASiteTorch(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        ServerPlayer[] bot = {null};
        FakePlayer.createFake(server, "P9Torch", helper.absoluteVec(new Vec3(2.5, 3.0, 2.5)),
                Vec2.ZERO, helper.getLevel(), GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.runAfterDelay(8, () -> {
            helper.assertTrue(bot[0] != null, "body did not spawn");
            bot[0].getInventory().clearContent();
            bot[0].getInventory().setItem(0, new ItemStack(Items.TORCH, 8));
            for (int x = 1; x <= 4; x++) {
                for (int z = 1; z <= 4; z++) {
                    helper.setBlock(new BlockPos(x, 3, z), Blocks.AIR);
                    helper.setBlock(new BlockPos(x, 4, z), Blocks.AIR);
                }
            }
            helper.getLevel().setDayTime(18_000L);
            try {
                BlockState[][][] states = new BlockState[1][1][1];
                states[0][0][0] = Blocks.STONE.defaultBlockState();
                SimpleSchematic schematic = new SimpleSchematic(1, 1, 1, states);
                BlockPos origin = helper.absolutePos(new BlockPos(3, 3, 3));
                BuildPlan plan = new BuildPlan("torch:test", origin, schematic,
                        new MaterialPlan(Map.of("minecraft:stone", 1), 1),
                        List.of(BuildPlan.Stage.LAYERS));
                BlockPos torchPos = SiteLighting.ensure(bot[0], plan);
                helper.assertTrue(torchPos != null, "night build did not place a torch");
                helper.assertTrue(helper.getLevel().getBlockState(torchPos).is(Blocks.TORCH),
                        "no torch block exists at the reported position " + torchPos);
            } finally {
                helper.getLevel().setDayTime(1_000L);
            }
            helper.succeed();
        });
    }

    // ---------------------------------------------------------------- §11.11

    @GameTest(template = "scaffold_arena", timeoutTicks = 60, batch = "amcp_real_respawn")
    public static void respawnFollowsVanillaBedAndWorldSpawn(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        var level = helper.getLevel();
        BlockPos deathPos = helper.absolutePos(new BlockPos(3, 3, 3));
        BlockPos bedFoot = helper.absolutePos(new BlockPos(6, 3, 6));
        BlockPos bedHead = bedFoot.south();
        helper.setBlock(new BlockPos(6, 2, 6), Blocks.STONE);
        helper.setBlock(new BlockPos(6, 2, 7), Blocks.STONE);
        helper.setBlock(new BlockPos(6, 3, 6), Blocks.RED_BED.defaultBlockState()
                .setValue(net.minecraft.world.level.block.BedBlock.FACING, net.minecraft.core.Direction.SOUTH)
                .setValue(net.minecraft.world.level.block.BedBlock.PART,
                        net.minecraft.world.level.block.state.properties.BedPart.FOOT));
        helper.setBlock(new BlockPos(6, 3, 7), Blocks.RED_BED.defaultBlockState()
                .setValue(net.minecraft.world.level.block.BedBlock.FACING, net.minecraft.core.Direction.SOUTH)
                .setValue(net.minecraft.world.level.block.BedBlock.PART,
                        net.minecraft.world.level.block.state.properties.BedPart.HEAD));
        helper.setBlock(new BlockPos(5, 2, 6), Blocks.STONE);
        helper.setBlock(new BlockPos(5, 3, 6), Blocks.AIR);
        helper.setBlock(new BlockPos(5, 4, 6), Blocks.AIR);
        helper.setBlock(new BlockPos(5, 2, 7), Blocks.STONE);
        helper.setBlock(new BlockPos(5, 3, 7), Blocks.AIR);
        helper.setBlock(new BlockPos(5, 4, 7), Blocks.AIR);

        ServerPlayer[] bot = new ServerPlayer[1];
        FakePlayer.createFake(server, "P9Respawn", Vec3.atBottomCenterOf(deathPos), Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    fake.getInventory().clearContent();
                    bot[0] = fake;
                });

        helper.runAfterDelay(15, () -> {
            helper.assertTrue(bot[0] != null, "respawn bot did not spawn");

            // 1. No respawn point -> vanilla world shared spawn on solid ground, NOT deathPos.
            var worldTransition = ServerHooks.resolveVanillaRespawn(bot[0], null, true);
            BlockPos sharedSpawn = server.overworld().getSharedSpawnPos();
            int spawnRadius = Math.max(2, server.getSpawnRadius(server.overworld())) + 1;
            helper.assertTrue(!worldTransition.missingRespawnBlock(),
                    "world-spawn fallback unexpectedly flagged missing block");
            helper.assertTrue(worldTransition.newLevel() == server.overworld(),
                    "no-bed respawn must target overworld");
            double dxShared = Math.abs(worldTransition.pos().x - (sharedSpawn.getX() + 0.5));
            double dzShared = Math.abs(worldTransition.pos().z - (sharedSpawn.getZ() + 0.5));
            helper.assertTrue(dxShared <= spawnRadius && dzShared <= spawnRadius,
                    "no-bed respawn drifted from world spawn: " + worldTransition.pos()
                            + " vs " + sharedSpawn);
            helper.assertTrue(worldTransition.pos().distanceTo(Vec3.atCenterOf(deathPos)) > 100.0,
                    "no-bed respawn stayed near deathPos instead of world spawn");

            // 2. Valid bed set -> respawn adjacent to the bed head/foot.
            var bedSpec = new ServerHooks.RespawnPoint(level.dimension(), bedHead, 0.0F, false);
            var bedTransition = ServerHooks.resolveVanillaRespawn(bot[0], bedSpec, true);
            helper.assertTrue(!bedTransition.missingRespawnBlock(),
                    "valid bed reported missingRespawnBlock");
            helper.assertTrue(bedTransition.pos().distanceToSqr(Vec3.atCenterOf(bedHead)) <= 9.0,
                    "bed respawn did not place near bed: " + bedTransition.pos()
                            + " vs " + bedHead);

            // 3. Bed broken -> missingRespawnBlock + cleared + back to world spawn.
            helper.setBlock(new BlockPos(6, 3, 6), Blocks.AIR);
            helper.setBlock(new BlockPos(6, 3, 7), Blocks.AIR);
            var brokenTransition = ServerHooks.resolveVanillaRespawn(bot[0], bedSpec, true);
            helper.assertTrue(brokenTransition.missingRespawnBlock(),
                    "broken bed did not trigger missingRespawnBlock");
            helper.assertTrue(bot[0].getRespawnPosition() == null,
                    "invalid respawn point was not cleared after broken bed");
            double dxBroken = Math.abs(brokenTransition.pos().x - (sharedSpawn.getX() + 0.5));
            double dzBroken = Math.abs(brokenTransition.pos().z - (sharedSpawn.getZ() + 0.5));
            helper.assertTrue(dxBroken <= spawnRadius && dzBroken <= spawnRadius,
                    "broken-bed fallback did not return to world spawn: " + brokenTransition.pos());

            String withPlan = ServerHooks.respawnLine("1,2,3", true);
            String withoutPlan = ServerHooks.respawnLine("1,2,3", false);
            helper.assertTrue(withPlan.contains("1,2,3") && withPlan.contains("建造计划"),
                    "respawn line lost the plan state: " + withPlan);
            helper.assertTrue(withoutPlan.contains("我回来了"), "plain respawn line wrong");
            BodyAdapter.despawn(server, bot[0]);
            helper.succeed();
        });
    }

    // --------------------------------------------------------- Phase 9 fixes

    @GameTest(template = "scaffold_arena", timeoutTicks = 100, batch = "amcp_real_container_diag")
    public static void readContainerReportAndRecallDiagnoseReachWallAndHostFacts(
            GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        BlockPos botPos = helper.absolutePos(new BlockPos(2, 3, 2));
        BlockPos farChest = helper.absolutePos(new BlockPos(7, 3, 2));
        BlockPos nearChest = helper.absolutePos(new BlockPos(4, 3, 2));
        BlockPos wallBottom = helper.absolutePos(new BlockPos(3, 3, 2));
        BlockPos wallTop = helper.absolutePos(new BlockPos(3, 4, 2));
        for (int x = 1; x <= 8; x++) {
            helper.setBlock(new BlockPos(x, 2, 2), Blocks.STONE);
            helper.setBlock(new BlockPos(x, 3, 2), Blocks.AIR);
            helper.setBlock(new BlockPos(x, 4, 2), Blocks.AIR);
        }
        helper.setBlock(new BlockPos(7, 3, 2), Blocks.CHEST);
        helper.setBlock(new BlockPos(4, 3, 2), Blocks.CHEST);
        var farEntity = (net.minecraft.world.level.block.entity.ChestBlockEntity)
                helper.getLevel().getBlockEntity(farChest);
        var nearEntity = (net.minecraft.world.level.block.entity.ChestBlockEntity)
                helper.getLevel().getBlockEntity(nearChest);
        helper.assertTrue(farEntity != null && nearEntity != null, "test chests missing");
        farEntity.setItem(0, new ItemStack(Items.BREAD, 4));
        nearEntity.setItem(0, new ItemStack(Items.BREAD, 4));

        ServerPlayer[] bot = {null};
        CharacterRuntime[] runtime = {null};
        java.util.concurrent.CompletableFuture<String>[] asyncRead = new java.util.concurrent.CompletableFuture[1];
        long[] tickCounter = {1};
        FakePlayer.createFake(server, "P9DiagBot", Vec3.atBottomCenterOf(botPos),
                Vec2.ZERO, helper.getLevel(), GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.runAfterDelay(8, () -> {
            helper.assertTrue(bot[0] != null, "diag bot did not spawn");
            var farOutcome = AmcpContainer.readContainerReport(bot[0], farChest);
            helper.assertTrue(!farOutcome.ok() && farOutcome.message().contains("够不着"),
                    "expected out-of-reach diagnosis, got: " + farOutcome.message());

            helper.getLevel().setBlock(wallBottom, Blocks.STONE.defaultBlockState(), 3);
            helper.getLevel().setBlock(wallTop, Blocks.STONE.defaultBlockState(), 3);
            var blockedOutcome = AmcpContainer.readContainerReport(bot[0], nearChest);
            helper.assertTrue(!blockedOutcome.ok() && blockedOutcome.message().contains("挡住"),
                    "expected line-of-sight diagnosis, got: " + blockedOutcome.message());

            helper.getLevel().setBlock(wallBottom, Blocks.AIR.defaultBlockState(), 3);
            helper.getLevel().setBlock(wallTop, Blocks.AIR.defaultBlockState(), 3);
            MemoryService.openFor("P9DiagBot",
                    server.getServerDirectory().resolve("amcp-memory-diag"), "diag");
            runtime[0] = new CharacterRuntime(bot[0], "P9DiagBot", "diag", false);
            asyncRead[0] = java.util.concurrent.CompletableFuture.supplyAsync(() ->
                    runtime[0].readContainerAt(nearChest.getX(), nearChest.getY(), nearChest.getZ()));
        });
        helper.succeedWhen(() -> {
            if (runtime[0] == null || asyncRead[0] == null) {
                helper.fail("waiting for setup");
                return;
            }
            runtime[0].tick(tickCounter[0]++);
            helper.assertTrue(asyncRead[0].isDone(), "waiting for async container read");
            String readText = asyncRead[0].join();
            helper.assertTrue(readText.contains("bread=4"),
                    "expected bread=4 from cross-thread container read, got: " + readText);
            runtime[0].rememberHostFact("Host", "我家在东边");
            String recalled = runtime[0].recallMemory("东边");
            helper.assertTrue(recalled.contains("我家在东边") && recalled.contains("bread=4"),
                    "recall missed host fact or container memory: " + recalled);
            runtime[0].dispose();
            MemoryService.closeAll();
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 240, batch = "amcp_real_container_transfer")
    public static void takeAndStoreContainerWorkOnDoubleChestAndAutoApproach(
            GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        var level = helper.getLevel();
        BlockPos botPos = helper.absolutePos(new BlockPos(2, 3, 2));
        BlockPos leftChestPos = helper.absolutePos(new BlockPos(4, 3, 2));
        BlockPos rightChestPos = helper.absolutePos(new BlockPos(5, 3, 2));
        BlockPos farChestPos = helper.absolutePos(new BlockPos(7, 3, 4));
        for (int x = 1; x <= 8; x++) {
            for (int z = 1; z <= 5; z++) {
                helper.setBlock(new BlockPos(x, 2, z), Blocks.STONE);
                helper.setBlock(new BlockPos(x, 3, z), Blocks.AIR);
                helper.setBlock(new BlockPos(x, 4, z), Blocks.AIR);
            }
        }
        level.setBlock(leftChestPos, Blocks.CHEST.defaultBlockState()
                .setValue(net.minecraft.world.level.block.ChestBlock.FACING, net.minecraft.core.Direction.SOUTH)
                .setValue(net.minecraft.world.level.block.ChestBlock.TYPE, net.minecraft.world.level.block.state.properties.ChestType.RIGHT), 3);
        level.setBlock(rightChestPos, Blocks.CHEST.defaultBlockState()
                .setValue(net.minecraft.world.level.block.ChestBlock.FACING, net.minecraft.core.Direction.SOUTH)
                .setValue(net.minecraft.world.level.block.ChestBlock.TYPE, net.minecraft.world.level.block.state.properties.ChestType.LEFT), 3);
        level.setBlock(farChestPos, Blocks.CHEST.defaultBlockState(), 3);

        var leftBe = (net.minecraft.world.level.block.entity.ChestBlockEntity) level.getBlockEntity(leftChestPos);
        var rightBe = (net.minecraft.world.level.block.entity.ChestBlockEntity) level.getBlockEntity(rightChestPos);
        var farBe = (net.minecraft.world.level.block.entity.ChestBlockEntity) level.getBlockEntity(farChestPos);
        helper.assertTrue(leftBe != null && rightBe != null && farBe != null, "test chests missing");
        leftBe.setItem(0, new ItemStack(Items.CHERRY_LOG, 12));
        rightBe.setItem(0, new ItemStack(Items.IRON_INGOT, 6));
        farBe.setItem(0, new ItemStack(Items.OAK_LOG, 8));

        ServerPlayer[] bot = {null};
        CharacterRuntime[] runtime = {null};
        java.util.concurrent.CompletableFuture<String>[] asyncWorkflow = new java.util.concurrent.CompletableFuture[1];
        long[] tickCounter = {1};
        FakePlayer.createFake(server, "P9TransferBot", Vec3.atBottomCenterOf(botPos),
                Vec2.ZERO, level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.runAfterDelay(8, () -> {
            helper.assertTrue(bot[0] != null, "transfer bot did not spawn");
            bot[0].getInventory().clearContent();
            MemoryService.openFor("P9TransferBot",
                    server.getServerDirectory().resolve("amcp-memory-transfer"), "transfer");
            runtime[0] = new CharacterRuntime(bot[0], "P9TransferBot", "transfer", false);
            var tools = new io.github.amcp.mind.ActionTools(runtime[0]);
            asyncWorkflow[0] = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                String takeDouble = tools.takeFromContainer(
                        leftChestPos.getX(), leftChestPos.getY(), leftChestPos.getZ(), "all", 0);
                String storeOne = tools.storeInContainer(
                        leftChestPos.getX(), leftChestPos.getY(), leftChestPos.getZ(), "iron_ingot", 2);
                String takeFar = tools.takeFromContainer(
                        farChestPos.getX(), farChestPos.getY(), farChestPos.getZ(), "oak_log", 0);
                return takeDouble + " || " + storeOne + " || " + takeFar;
            });
        });
        helper.succeedWhen(() -> {
            if (runtime[0] == null || asyncWorkflow[0] == null) {
                helper.fail("waiting for setup");
                return;
            }
            bot[0].gameMode.tick();
            runtime[0].tick(tickCounter[0]++);
            helper.assertTrue(asyncWorkflow[0].isDone(), "waiting for async container transfer");
            String report = asyncWorkflow[0].join();
            helper.assertTrue(InventoryReport.count(bot[0], Items.CHERRY_LOG) == 12,
                    "expected 12 cherry_log from double chest, got "
                            + InventoryReport.count(bot[0], Items.CHERRY_LOG) + " report=" + report);
            helper.assertTrue(InventoryReport.count(bot[0], Items.IRON_INGOT) == 4,
                    "expected 4 iron_ingot after storing 2 back, got "
                            + InventoryReport.count(bot[0], Items.IRON_INGOT) + " report=" + report);
            helper.assertTrue(InventoryReport.count(bot[0], Items.OAK_LOG) == 8,
                    "expected 8 oak_log from far chest after auto-approach, got "
                            + InventoryReport.count(bot[0], Items.OAK_LOG) + " report=" + report);
            runtime[0].dispose();
            MemoryService.closeAll();
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 120, batch = "amcp_real_chest_anim")
    public static void containerReadLeavesChestOpenBrieflyForLidAnimationThenAutoCloses(
            GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        var level = helper.getLevel();
        for (int x = 1; x <= 7; x++) {
            for (int z = 1; z <= 7; z++) {
                helper.setBlock(new BlockPos(x, 2, z), Blocks.STONE);
            }
        }
        BlockPos chestAbs = helper.absolutePos(new BlockPos(5, 3, 4));
        BlockPos botPos = helper.absolutePos(new BlockPos(3, 3, 4));
        level.setBlock(chestAbs, Blocks.CHEST.defaultBlockState(), 3);
        var chest = (net.minecraft.world.level.block.entity.ChestBlockEntity) level.getBlockEntity(chestAbs);
        helper.assertTrue(chest != null, "chest block entity missing");
        chest.setItem(0, new ItemStack(Items.CHERRY_LOG, 16));

        ServerPlayer[] bot = {null};
        CharacterRuntime[] runtime = {null};
        java.util.concurrent.CompletableFuture<String>[] asyncRead = new java.util.concurrent.CompletableFuture[1];
        int[] openTicks = {0};
        long[] tickCounter = {1};
        FakePlayer.createFake(server, "P9ChestAnim", Vec3.atBottomCenterOf(botPos),
                Vec2.ZERO, level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.runAfterDelay(8, () -> {
            helper.assertTrue(bot[0] != null, "chest anim bot did not spawn");
            MemoryService.openFor("P9ChestAnim",
                    server.getServerDirectory().resolve("amcp-memory-chest-anim"), "anim");
            runtime[0] = new CharacterRuntime(bot[0], "P9ChestAnim", "anim", false);
            var tools = new io.github.amcp.mind.ActionTools(runtime[0]);
            asyncRead[0] = java.util.concurrent.CompletableFuture.supplyAsync(() ->
                    tools.readContainer(chestAbs.getX(), chestAbs.getY(), chestAbs.getZ()));
        });
        helper.succeedWhen(() -> {
            if (runtime[0] == null || asyncRead[0] == null) {
                helper.fail("waiting for chest anim setup");
                return;
            }
            long now = tickCounter[0]++;
            bot[0].gameMode.tick();
            runtime[0].tick(now);
            if (bot[0].containerMenu != bot[0].inventoryMenu
                    && net.minecraft.world.level.block.entity.ChestBlockEntity.getOpenCount(level, chestAbs) >= 1) {
                openTicks[0]++;
            }
            helper.assertTrue(asyncRead[0].isDone(), "waiting for async container INTERACT read");
            String read = asyncRead[0].join();
            helper.assertTrue(openTicks[0] >= 6,
                    "expected chest lid to stay open briefly during INTERACT hold, openTicks=" + openTicks[0]);
            helper.assertTrue(bot[0].containerMenu == bot[0].inventoryMenu,
                    "containerMenu must be closed cleanly when INTERACT finishes");
            helper.assertTrue(net.minecraft.world.level.block.entity.ChestBlockEntity.getOpenCount(level, chestAbs) == 0,
                    "chest openCount must return to 0 after INTERACT finishes");
            helper.assertFalse(runtime[0].resourceLock().isHeldBy(BodyResourceLock.Slot.MENU, "interact.container"),
                    "MENU lock must be released after INTERACT finishes");
            helper.assertTrue(read.contains("cherry_log"),
                    "expected cherry_log in container read, got: " + read);
            runtime[0].dispose();
            MemoryService.closeAll();
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 180, batch = "amcp_real_look_close")
    public static void lookActuatorSubordinatesEmbodimentAndClosesToCloseRange(
            GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        helper.assertTrue(Intent.deadlineFor(Intent.Kind.LOOK, 0) >= 200,
                "LOOK deadline is too short for walk+aim");
        for (int x = 1; x <= 7; x++) {
            for (int z = 1; z <= 7; z++) {
                helper.setBlock(new BlockPos(x, 2, z), Blocks.STONE);
                helper.setBlock(new BlockPos(x, 3, z), Blocks.AIR);
                helper.setBlock(new BlockPos(x, 4, z), Blocks.AIR);
            }
        }
        BlockPos chest = helper.absolutePos(new BlockPos(5, 3, 4));
        helper.setBlock(new BlockPos(5, 3, 4), Blocks.CHEST);

        BlockPos botStart = helper.absolutePos(new BlockPos(2, 3, 4));
        BlockPos hostStart = helper.absolutePos(new BlockPos(2, 3, 6));
        ServerPlayer[] bot = {null};
        ServerPlayer[] host = {null};
        CharacterRuntime[] runtime = {null};
        long[] tickCounter = {1};
        FakePlayer.createFake(server, "P9LookCloseBot", Vec3.atBottomCenterOf(botStart),
                Vec2.ZERO, helper.getLevel(), GameType.SURVIVAL, false, fake -> bot[0] = fake);
        FakePlayer.createFake(server, "P9LookHost", Vec3.atBottomCenterOf(hostStart),
                Vec2.ZERO, helper.getLevel(), GameType.SURVIVAL, false, fake -> host[0] = fake);

        java.util.UUID[] submitted = {null};
        helper.runAfterDelay(8, () -> {
            helper.assertTrue(bot[0] != null && host[0] != null, "bodies missing");
            runtime[0] = new CharacterRuntime(bot[0], "P9LookCloseBot", "look", false);
            host[0].setYRot(180.0f);
            host[0].setXRot(0.0f);
            host[0].setYHeadRot(180.0f);
            var intent = Intent.command(Intent.Kind.LOOK, "mind.look", 60,
                    Map.of("x", chest.getX(), "y", chest.getY(), "z", chest.getZ(),
                            "closeness", "close"),
                    "crosshair within 3 degrees",
                    Intent.deadlineFor(Intent.Kind.LOOK, 0));
            var accepted = runtime[0].submit(intent);
            helper.assertTrue(accepted.isAccepted(), "look rejected: " + accepted.summary());
            helper.assertTrue(runtime[0].embodiment().isSubordinate(runtime[0].driver()),
                    "embodiment must be subordinate while LOOK owns the arbiter");
            submitted[0] = intent.id();
        });
        helper.succeedWhen(() -> {
            if (submitted[0] == null || runtime[0] == null) {
                helper.fail("waiting for submission");
                return;
            }
            runtime[0].tick(tickCounter[0]++);
            IntentResult result = runtime[0].arbiter().resultOf(submitted[0]);
            if (result == null) {
                helper.fail("LOOK still running");
                return;
            }
            helper.assertTrue(result.status() == IntentResult.Status.SUCCEEDED,
                    "LOOK failed instead of walking close and aiming: " + result.summary());
            runtime[0].dispose();
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 80, batch = "amcp_real_avoid_host")
    public static void hostAvoidancePenalizesHostTileAndKeepsDetourOpen(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        BlockPos botPos = helper.absolutePos(new BlockPos(2, 3, 4));
        BlockPos hostPos = helper.absolutePos(new BlockPos(4, 3, 4));
        BlockPos detourPos = helper.absolutePos(new BlockPos(4, 3, 6));
        ServerPlayer[] bot = {null};
        ServerPlayer[] host = {null};
        FakePlayer.createFake(server, "P9AvoidBot", Vec3.atBottomCenterOf(botPos),
                Vec2.ZERO, helper.getLevel(), GameType.SURVIVAL, false, fake -> bot[0] = fake);
        FakePlayer.createFake(server, "P9AvoidHost", Vec3.atBottomCenterOf(hostPos),
                Vec2.ZERO, helper.getLevel(), GameType.SURVIVAL, false, fake -> host[0] = fake);
        helper.runAfterDelay(8, () -> {
            helper.assertTrue(bot[0] != null && host[0] != null, "avoidance bodies missing");
            CharacterRuntime runtime = new CharacterRuntime(bot[0], "P9AvoidBot", "avoid", false);
            var ctx = runtime.driver().baritone().getEntityContext();
            helper.assertTrue(runtime.driver().baritone().settings().avoidance.get(),
                    "Baritone avoidance setting must be enabled");
            var areas = ctx.listAvoidedAreas();
            helper.assertTrue(!areas.isEmpty(), "expected avoidance area around nearby host");
            double hostCost = areas.stream()
                    .mapToDouble(a -> a.coefficient(hostPos.getX(), hostPos.getY(), hostPos.getZ()))
                    .max().orElse(1.0);
            double detourCost = areas.stream()
                    .mapToDouble(a -> a.coefficient(detourPos.getX(), detourPos.getY(), detourPos.getZ()))
                    .max().orElse(1.0);
            helper.assertTrue(hostCost > 1.0 && detourCost == 1.0,
                    "host tile should cost more than detour: host=" + hostCost + " detour=" + detourCost);
            runtime.dispose();
            helper.succeed();
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 80, batch = "amcp_real_shoulder")
    public static void shoulderPositioningStepsBesideWorkingHostCone(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        for (int x = 1; x <= 7; x++) {
            for (int z = 1; z <= 7; z++) {
                helper.setBlock(new BlockPos(x, 2, z), Blocks.STONE);
                helper.setBlock(new BlockPos(x, 3, z), Blocks.AIR);
                helper.setBlock(new BlockPos(x, 4, z), Blocks.AIR);
            }
        }
        ServerPlayer[] bot = {null};
        ServerPlayer[] host = {null};
        // Host at (3,3,4) facing +X (yaw -90); bot stands right in front at (5.5,3,4)
        FakePlayer.createFake(server, "P9ShoulderBot", helper.absoluteVec(new Vec3(5.5, 3.0, 4.5)),
                Vec2.ZERO, helper.getLevel(), GameType.SURVIVAL, false, fake -> bot[0] = fake);
        FakePlayer.createFake(server, "P9ShoulderHost", helper.absoluteVec(new Vec3(3.5, 3.0, 4.5)),
                Vec2.ZERO, helper.getLevel(), GameType.SURVIVAL, false, fake -> host[0] = fake);
        helper.runAfterDelay(8, () -> {
            helper.assertTrue(bot[0] != null && host[0] != null, "bodies missing");
            host[0].setYRot(-90.0f);
            host[0].setXRot(0.0f);
            host[0].setYHeadRot(-90.0f);
            host[0].swing(InteractionHand.MAIN_HAND);
            long[] now = {10};
            TestCharacter context = new TestCharacter().body(bot[0]);
            Embodiment embodiment = new Embodiment(context.arbiter(), () -> null,
                    () -> false, () -> now[0]);
            embodiment.setHostFinder((b, range) -> host[0]);
            embodiment.setHostActionSupplier(() -> "broke stone");
            List<Vec3> steps = new ArrayList<>();
            embodiment.setStepAside(steps::add);
            embodiment.tick(bot[0], null);
            helper.assertTrue(!steps.isEmpty(), "expected shoulder step aside out of host cone");
            Vec3 target = steps.get(0);
            Vec3 fwd = host[0].getViewVector(1.0f);
            Vec3 toTarget = target.subtract(host[0].position());
            double dot = (toTarget.x * fwd.x + toTarget.z * fwd.z)
                    / (Math.hypot(toTarget.x, toTarget.z) * Math.hypot(fwd.x, fwd.z));
            helper.assertTrue(dot < 0.3,
                    "shoulder target stayed in host forward aim cone: dot=" + dot);
            helper.succeed();
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 180, batch = "amcp_real_drops_8")
    public static void collectOwnDropsOutTo8BlocksAfterCombat(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        for (int x = 1; x <= 8; x++) {
            for (int z = 1; z <= 6; z++) {
                helper.setBlock(new BlockPos(x, 2, z), Blocks.STONE);
                helper.setBlock(new BlockPos(x, 3, z), Blocks.AIR);
                helper.setBlock(new BlockPos(x, 4, z), Blocks.AIR);
            }
        }
        BlockPos botStart = helper.absolutePos(new BlockPos(2, 3, 3));
        BlockPos dropPos = helper.absolutePos(new BlockPos(6, 3, 3));
        ServerPlayer[] bot = {null};
        CharacterRuntime[] runtime = {null};
        long[] tickCounter = {1};
        FakePlayer.createFake(server, "P9DropsBot", Vec3.atBottomCenterOf(botStart),
                Vec2.ZERO, helper.getLevel(), GameType.SURVIVAL, false, fake -> bot[0] = fake);
        boolean[] armed = {false};
        helper.runAfterDelay(8, () -> {
            helper.assertTrue(bot[0] != null, "drop sweep bot missing");
            runtime[0] = new CharacterRuntime(bot[0], "P9DropsBot", "drops", false);
            Zombie dummy = EntityType.ZOMBIE.create(helper.getLevel());
            helper.assertTrue(dummy != null, "zombie missing");
            dummy.setPos(Vec3.atCenterOf(botStart).add(1.0, 0.0, 0.0));
            helper.getLevel().addFreshEntity(dummy);
            bot[0].doHurtTarget(dummy);
            dummy.discard();
            var drop = new net.minecraft.world.entity.item.ItemEntity(helper.getLevel(),
                    dropPos.getX() + 0.5, dropPos.getY() + 0.5, dropPos.getZ() + 0.5,
                    new ItemStack(Items.ROTTEN_FLESH, 1));
            drop.setNoPickUpDelay();
            helper.getLevel().addFreshEntity(drop);
            armed[0] = true;
        });
        helper.succeedWhen(() -> {
            if (!armed[0] || runtime[0] == null) {
                helper.fail("waiting for combat drop setup");
                return;
            }
            runtime[0].tick(tickCounter[0]++);
            int count = InventoryReport.count(bot[0], Items.ROTTEN_FLESH);
            helper.assertTrue(count >= 1, "expected bot to collect own drop 4 blocks away, have=" + count);
            runtime[0].dispose();
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 80, batch = "amcp_real_follow_bucket")
    public static void followPreparesOwnedWaterBucketAndEnablesDownwardDescent(
            GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        BlockPos botStart = helper.absolutePos(new BlockPos(3, 3, 3));
        ServerPlayer[] bot = {null};
        FakePlayer.createFake(server, "P9BucketBot", Vec3.atBottomCenterOf(botStart),
                Vec2.ZERO, helper.getLevel(), GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.runAfterDelay(8, () -> {
            helper.assertTrue(bot[0] != null, "bucket bot missing");
            CharacterRuntime runtime = new CharacterRuntime(bot[0], "P9BucketBot", "bucket", false);
            bot[0].getInventory().setItem(12, new ItemStack(Items.WATER_BUCKET));
            runtime.driver().allowFollowFall(4);
            boolean inHotbar = false;
            for (int slot = 0; slot < 9; slot++) {
                if (bot[0].getInventory().getItem(slot).is(Items.WATER_BUCKET)) {
                    inHotbar = true;
                    break;
                }
            }
            helper.assertTrue(inHotbar, "owned water bucket was not moved to hotbar for follow descent");
            helper.assertTrue(runtime.driver().baritone().settings().allowWaterBucketFall.get(),
                    "allowWaterBucketFall should stay enabled");
            helper.assertTrue(runtime.driver().baritone().settings().allowDownward.get(),
                    "allowDownward should stay enabled");
            runtime.driver().restoreFollowFall();
            runtime.dispose();
            helper.succeed();
        });
    }

    // ---------------------------------------------------------------- §11.12

    @GameTest(template = "scaffold_arena", timeoutTicks = 80, batch = "amcp_real_habit_torch")
    public static void darkInteriorHabitPlacesExploreTorchAndConsumesItem(
            GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        for (int x = 1; x <= 6; x++) {
            for (int z = 1; z <= 6; z++) {
                boolean wall = x == 1 || x == 6 || z == 1 || z == 6;
                helper.setBlock(new BlockPos(x, 2, z), Blocks.STONE);
                helper.setBlock(new BlockPos(x, 3, z), wall ? Blocks.STONE : Blocks.AIR);
                helper.setBlock(new BlockPos(x, 4, z), wall ? Blocks.STONE : Blocks.AIR);
                helper.setBlock(new BlockPos(x, 5, z), Blocks.STONE);
            }
        }
        BlockPos botPos = helper.absolutePos(new BlockPos(3, 3, 3));
        ServerPlayer[] bot = {null};
        FakePlayer.createFake(server, "P10TorchBot", Vec3.atBottomCenterOf(botPos),
                Vec2.ZERO, helper.getLevel(), GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.runAfterDelay(8, () -> {
            helper.assertTrue(bot[0] != null, "torch habit bot missing");
            bot[0].getInventory().clearContent();
            bot[0].getInventory().setItem(12, new ItemStack(Items.TORCH, 3));
            bot[0].setOnGround(true);
            CharacterRuntime runtime = new CharacterRuntime(bot[0], "P10TorchBot", "torch", false);
            runtime.tick(100);
            helper.assertTrue(helper.getLevel().getBlockState(botPos).is(Blocks.TORCH),
                    "expected explore torch placed under dark roof at " + botPos);
            helper.assertTrue(InventoryReport.count(bot[0], Items.TORCH) == 2,
                    "expected 1 torch consumed, remaining=" + InventoryReport.count(bot[0], Items.TORCH));
            runtime.dispose();
            helper.succeed();
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 120, batch = "amcp_real_follow_resume")
    public static void followResumesAfterFallSafetyPreemption(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        for (int x = 1; x <= 6; x++) {
            for (int z = 1; z <= 6; z++) {
                helper.setBlock(new BlockPos(x, 2, z), Blocks.STONE);
                helper.setBlock(new BlockPos(x, 3, z), Blocks.AIR);
                helper.setBlock(new BlockPos(x, 4, z), Blocks.AIR);
            }
        }
        BlockPos botPos = helper.absolutePos(new BlockPos(2, 3, 3));
        BlockPos hostPos = helper.absolutePos(new BlockPos(5, 3, 3));
        ServerPlayer[] bot = {null};
        ServerPlayer[] host = {null};
        CharacterRuntime[] runtime = {null};
        long[] tickCounter = {1};
        FakePlayer.createFake(server, "P9FollowResumeBot", Vec3.atBottomCenterOf(botPos),
                Vec2.ZERO, helper.getLevel(), GameType.SURVIVAL, false, fake -> bot[0] = fake);
        FakePlayer.createFake(server, "P9FollowResumeHost", Vec3.atBottomCenterOf(hostPos),
                Vec2.ZERO, helper.getLevel(), GameType.SURVIVAL, false, fake -> host[0] = fake);
        boolean[] preemptedOnce = {false};
        helper.runAfterDelay(8, () -> {
            helper.assertTrue(bot[0] != null && host[0] != null, "follow resume bodies missing");
            runtime[0] = new CharacterRuntime(bot[0], "P9FollowResumeBot", "follow", false);
            IntentResult started = runtime[0].followPlayer("P9FollowResumeHost");
            helper.assertTrue(started.isAccepted(), "follow rejected: " + started.summary());
            Intent active = runtime[0].arbiter().active();
            helper.assertTrue(active != null && active.deadlineTicks() == Long.MAX_VALUE,
                    "follow should not expire on short deadline");
            // Simulate a steep drop during follow so SAFETY(fall) preempts temporarily
            bot[0].setOnGround(false);
            bot[0].fallDistance = 6.0f;
            bot[0].setDeltaMovement(0.0, -0.6, 0.0);
            runtime[0].tick(tickCounter[0]++);
            Intent duringFall = runtime[0].arbiter().active();
            helper.assertTrue(duringFall != null && duringFall.kind() == Intent.Kind.SAFETY,
                    "expected SAFETY fall intent to preempt follow, got=" + duringFall);
            preemptedOnce[0] = true;
            // Land on ground next
            bot[0].setOnGround(true);
            bot[0].fallDistance = 0.0f;
            bot[0].setDeltaMovement(Vec3.ZERO);
        });
        helper.succeedWhen(() -> {
            if (!preemptedOnce[0] || runtime[0] == null) {
                helper.fail("waiting for fall preemption");
                return;
            }
            runtime[0].tick(tickCounter[0]++);
            Intent afterLanding = runtime[0].arbiter().active();
            helper.assertTrue(afterLanding != null
                            && afterLanding.kind() == Intent.Kind.MOVE
                            && "mind.follow".equals(afterLanding.source()),
                    "expected mind.follow to resume automatically after landing, got=" + afterLanding);
            runtime[0].dispose();
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 120, batch = "amcp_real_pit_escape")
    public static void squeezedInOneBlockPitJumpsOutOntoRim(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        for (int x = 1; x <= 6; x++) {
            for (int z = 1; z <= 6; z++) {
                boolean pitCenter = (x == 3 && z == 3);
                helper.setBlock(new BlockPos(x, 2, z), Blocks.STONE);
                helper.setBlock(new BlockPos(x, 3, z), pitCenter ? Blocks.AIR : Blocks.STONE);
                helper.setBlock(new BlockPos(x, 4, z), Blocks.AIR);
                helper.setBlock(new BlockPos(x, 5, z), Blocks.AIR);
            }
        }
        BlockPos pitPos = helper.absolutePos(new BlockPos(3, 3, 3));
        ServerPlayer[] bot = {null};
        ServerPlayer[] host = {null};
        CharacterRuntime[] runtime = {null};
        long[] tickCounter = {1};
        FakePlayer.createFake(server, "P9PitBot", Vec3.atBottomCenterOf(pitPos),
                Vec2.ZERO, helper.getLevel(), GameType.SURVIVAL, false, fake -> bot[0] = fake);
        FakePlayer.createFake(server, "P9PitHost", Vec3.atBottomCenterOf(pitPos),
                Vec2.ZERO, helper.getLevel(), GameType.SURVIVAL, false, fake -> host[0] = fake);
        boolean[] ready = {false};
        helper.runAfterDelay(8, () -> {
            helper.assertTrue(bot[0] != null && host[0] != null, "pit escape bodies missing");
            runtime[0] = new CharacterRuntime(bot[0], "P9PitBot", "pit", false);
            runtime[0].embodiment().setHostFinder((b, range) -> host[0]);
            ready[0] = true;
        });
        helper.succeedWhen(() -> {
            if (!ready[0] || runtime[0] == null) {
                helper.fail("waiting for pit setup");
                return;
            }
            runtime[0].tick(tickCounter[0]++);
            helper.assertTrue(bot[0].getY() >= pitPos.getY() + 1.0 - 0.1,
                    "expected squeezed bot to jump out of 1x1 pit onto rim y="
                            + (pitPos.getY() + 1) + ", got y=" + bot[0].getY());
            runtime[0].dispose();
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 80, batch = "amcp_real_habit_sleep")
    public static void sleepHabitJoinsSleepingHostInAdjacentBed(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        helper.getLevel().setDayTime(14_000L);
        for (int x = 1; x <= 7; x++) {
            for (int z = 1; z <= 7; z++) {
                helper.setBlock(new BlockPos(x, 2, z), Blocks.STONE);
                helper.setBlock(new BlockPos(x, 3, z), Blocks.AIR);
                helper.setBlock(new BlockPos(x, 4, z), Blocks.AIR);
            }
        }
        placeBed(helper, new BlockPos(3, 3, 3));
        placeBed(helper, new BlockPos(5, 3, 3));
        BlockPos hostBed = helper.absolutePos(new BlockPos(3, 3, 4));
        BlockPos botStart = helper.absolutePos(new BlockPos(5, 3, 2));
        ServerPlayer[] bot = {null};
        ServerPlayer[] host = {null};
        FakePlayer.createFake(server, "P10SleepBot", Vec3.atBottomCenterOf(botStart),
                Vec2.ZERO, helper.getLevel(), GameType.SURVIVAL, false, fake -> bot[0] = fake);
        FakePlayer.createFake(server, "P10SleepHost", Vec3.atBottomCenterOf(hostBed.north()),
                Vec2.ZERO, helper.getLevel(), GameType.SURVIVAL, false, fake -> host[0] = fake);
        helper.runAfterDelay(8, () -> {
            helper.assertTrue(bot[0] != null && host[0] != null, "sleep bodies missing");
            host[0].startSleepInBed(hostBed);
            helper.assertTrue(host[0].isSleeping(), "host failed to enter bed");
            long[] now = {100};
            TestCharacter context = new TestCharacter().body(bot[0]);
            Embodiment embodiment = new Embodiment(context.arbiter(), () -> null,
                    () -> false, () -> now[0]);
            embodiment.setHostFinder((b, range) -> host[0]);
            embodiment.tick(bot[0], null);
            helper.assertTrue(bot[0].isSleeping(), "bot did not join sleeping host in adjacent bed");
            bot[0].stopSleepInBed(true, true);
            host[0].stopSleepInBed(true, true);
            helper.getLevel().setDayTime(1_000L);
            helper.succeed();
        });
    }

    private static void placeBed(GameTestHelper helper, BlockPos footRel) {
        BlockState foot = Blocks.RED_BED.defaultBlockState()
                .setValue(net.minecraft.world.level.block.BedBlock.FACING, net.minecraft.core.Direction.SOUTH)
                .setValue(net.minecraft.world.level.block.BedBlock.PART,
                        net.minecraft.world.level.block.state.properties.BedPart.FOOT);
        BlockState head = Blocks.RED_BED.defaultBlockState()
                .setValue(net.minecraft.world.level.block.BedBlock.FACING, net.minecraft.core.Direction.SOUTH)
                .setValue(net.minecraft.world.level.block.BedBlock.PART,
                        net.minecraft.world.level.block.state.properties.BedPart.HEAD);
        helper.setBlock(footRel, foot);
        helper.setBlock(footRel.south(), head);
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 80, batch = "amcp_real_habit_torch_threshold")
    public static void darkInteriorSkipsTorchWhenBrightnessAtLeastThree(
            GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        for (int x = 1; x <= 6; x++) {
            for (int z = 1; z <= 6; z++) {
                boolean wall = x == 1 || x == 6 || z == 1 || z == 6;
                helper.setBlock(new BlockPos(x, 2, z), Blocks.STONE);
                helper.setBlock(new BlockPos(x, 3, z), wall ? Blocks.STONE : Blocks.AIR);
                helper.setBlock(new BlockPos(x, 4, z), wall ? Blocks.STONE : Blocks.AIR);
                helper.setBlock(new BlockPos(x, 5, z), Blocks.STONE);
            }
        }
        helper.setBlock(new BlockPos(2, 3, 2), Blocks.REDSTONE_TORCH);
        BlockPos botPos = helper.absolutePos(new BlockPos(3, 3, 3));
        ServerPlayer[] bot = {null};
        FakePlayer.createFake(server, "P10DimBot", Vec3.atBottomCenterOf(botPos),
                Vec2.ZERO, helper.getLevel(), GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.runAfterDelay(8, () -> {
            helper.assertTrue(bot[0] != null, "dim torch bot missing");
            bot[0].getInventory().clearContent();
            bot[0].getInventory().setItem(12, new ItemStack(Items.TORCH, 3));
            bot[0].setOnGround(true);
            CharacterRuntime runtime = new CharacterRuntime(bot[0], "P10DimBot", "dim", false);
            runtime.tick(100);
            helper.assertTrue(!helper.getLevel().getBlockState(botPos).is(Blocks.TORCH),
                    "expected no torch placed at brightness >= 3 at " + botPos);
            helper.assertTrue(InventoryReport.count(bot[0], Items.TORCH) == 3,
                    "expected all 3 torches kept, have=" + InventoryReport.count(bot[0], Items.TORCH));
            runtime.dispose();
            helper.succeed();
        });
    }

    @GameTest(template = "platform", timeoutTicks = 300, batch = "amcp_real_follow_cliff_mlg")
    public static void followFromHighCliffDescendsWithWaterBucket(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        for (int x = -4; x <= 10; x++) {
            for (int z = -4; z <= 10; z++) {
                helper.setBlock(new BlockPos(x, 1, z), Blocks.STONE);
                for (int y = 2; y <= 26; y++) {
                    helper.setBlock(new BlockPos(x, y, z), Blocks.AIR);
                }
            }
        }
        for (int x = 1; x <= 3; x++) {
            for (int z = 1; z <= 3; z++) {
                helper.setBlock(new BlockPos(x, 23, z), Blocks.STONE);
            }
        }
        BlockPos botStart = helper.absolutePos(new BlockPos(2, 24, 2));
        BlockPos hostStart = helper.absolutePos(new BlockPos(7, 2, 2));
        ServerPlayer[] bot = {null};
        ServerPlayer[] host = {null};
        CharacterRuntime[] runtime = {null};
        long[] tickCounter = {1};
        int[] peakFall = {0};
        FakePlayer.createFake(server, "P9CliffBot", Vec3.atBottomCenterOf(botStart),
                Vec2.ZERO, helper.getLevel(), GameType.SURVIVAL, false, fake -> bot[0] = fake);
        FakePlayer.createFake(server, "P9CliffHost", Vec3.atBottomCenterOf(hostStart),
                Vec2.ZERO, helper.getLevel(), GameType.SURVIVAL, false, fake -> host[0] = fake);
        helper.runAfterDelay(8, () -> {
            helper.assertTrue(bot[0] != null && host[0] != null, "cliff follow bodies missing");
            bot[0].setHealth(20.0f);
            bot[0].getInventory().clearContent();
            bot[0].getInventory().setItem(12, new ItemStack(Items.WATER_BUCKET, 3));
            bot[0].setOnGround(true);
            runtime[0] = new CharacterRuntime(bot[0], "P9CliffBot", "cliff", false);
            runtime[0].followPlayer("P9CliffHost");
        });
        helper.succeedWhen(() -> {
            if (runtime[0] == null) {
                helper.fail("waiting for cliff follow setup");
                return;
            }
            peakFall[0] = Math.max(peakFall[0], (int) bot[0].fallDistance);
            runtime[0].tick(tickCounter[0]++);
            helper.assertTrue(bot[0].isAlive(), "bot died descending high cliff");
            helper.assertTrue(bot[0].onGround() && bot[0].getY() <= hostStart.getY() + 1.5,
                    "expected bot to descend cliff (y=" + bot[0].getY()
                            + ", hostY=" + hostStart.getY() + ", peakFall=" + peakFall[0] + ")");
            helper.assertTrue(bot[0].getHealth() >= 18.0f,
                    "expected water-bucket MLG to save health, hp=" + bot[0].getHealth());
            helper.assertTrue(InventoryReport.count(bot[0], Items.WATER_BUCKET) == 3,
                    "expected water bucket recovered, count="
                            + InventoryReport.count(bot[0], Items.WATER_BUCKET));
            helper.assertTrue(bot[0].distanceToSqr(host[0]) <= 36.0,
                    "expected bot near host after descent, distSq="
                            + bot[0].distanceToSqr(host[0]));
            runtime[0].dispose();
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 80, batch = "amcp_real_multi_char")
    public static void arbitraryMultiCharacterIsolationAndPersistentMemory(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        var level = helper.getLevel();
        java.nio.file.Path memDir = server.getServerDirectory().resolve("amcp-memory-multi");

        // Non-ASCII names must never collapse to the same DB filename.
        String redKey = CharacterRuntime.safeStorageKey("小红");
        String blueKey = CharacterRuntime.safeStorageKey("小蓝");
        helper.assertTrue(!redKey.equals(blueKey),
                "non-ASCII character keys collided: " + redKey);
        helper.assertTrue("XiaoJing".equals(CharacterRuntime.safeStorageKey("XiaoJing")),
                "ASCII character key changed unexpectedly");

        ServerPlayer[] bodies = new ServerPlayer[3];
        String[] names = {"P9Alice", "P9Xiao", "P9Xiao2"};
        for (int i = 0; i < names.length; i++) {
            int idx = i;
            BlockPos pos = helper.absolutePos(new BlockPos(2 + i * 2, 3, 3));
            FakePlayer.createFake(server, names[i], Vec3.atBottomCenterOf(pos), Vec2.ZERO,
                    level, GameType.SURVIVAL, false, fake -> {
                        fake.getInventory().clearContent();
                        bodies[idx] = fake;
                    });
        }

        helper.runAfterDelay(20, () -> {
            CharacterRuntime[] runtimes = new CharacterRuntime[3];
            try {
                for (int i = 0; i < names.length; i++) {
                    helper.assertTrue(bodies[i] != null, "multi-char bot missing: " + names[i]);
                    runtimes[i] = AMCP.REGISTRY.bind(bodies[i], names[i], false);
                    MemoryService.openFor(names[i], memDir,
                            CharacterRuntime.safeStorageKey(names[i]));
                }
                MemoryService.openFor("小红", memDir, redKey);
                MemoryService.openFor("小蓝", memDir, blueKey);

                // Prefix-name chat routing: P9Xiao2 must not be hijacked by P9Xiao.
                helper.assertTrue(AMCP.REGISTRY.forChat("P9Xiao2 过来", null) == runtimes[2],
                        "longer prefix name routed to shorter prefix character");
                helper.assertTrue(AMCP.REGISTRY.forChat("P9Xiao 过来", null) == runtimes[1],
                        "exact prefix name routed wrong");
                helper.assertTrue(AMCP.REGISTRY.forChat("P9Alice 停下", null) == runtimes[0],
                        "third character routed wrong");

                // Runtime subsystem isolation across arbitrary characters.
                helper.assertTrue(runtimes[0].safety() != runtimes[1].safety()
                                && runtimes[1].safety() != runtimes[2].safety(),
                        "characters shared SafetyGovernor");
                helper.assertTrue(runtimes[0].arbiter() != runtimes[1].arbiter()
                                && runtimes[1].arbiter() != runtimes[2].arbiter(),
                        "characters shared IntentArbiter");
                helper.assertTrue(runtimes[0].journal() != runtimes[1].journal()
                                && runtimes[1].journal() != runtimes[2].journal(),
                        "characters shared EventJournal");

                // Per-character memory isolation (including non-ASCII keys & persistence).
                MemoryService.storeFor("P9Alice").rememberEpisode("秘密基地在北边雪山", 7, "host:tester");
                MemoryService.storeFor("P9Xiao").rememberEpisode("仓库里有两组铁锭", 6, "host:tester");
                MemoryService.storeFor("小红").rememberEpisode("小红喜欢红石机关", 6, "host:tester");

                helper.assertTrue(MemoryService.storeFor("P9Xiao").recentEpisodes(5).stream()
                                .noneMatch(e -> e.summary().contains("雪山")),
                        "P9Xiao leaked P9Alice memory");
                helper.assertTrue(MemoryService.storeFor("P9Xiao2").recentEpisodes(5).isEmpty(),
                        "P9Xiao2 leaked another character's memory");
                helper.assertTrue(MemoryService.storeFor("小蓝").recentEpisodes(5).isEmpty(),
                        "non-ASCII character 小蓝 leaked 小红's memory");

                // Closing one character must leave others untouched, and reopen preserves disk state.
                MemoryService.closeFor("P9Alice");
                helper.assertTrue(!MemoryService.storeFor("P9Xiao").recentEpisodes(5).isEmpty(),
                        "closing P9Alice disrupted P9Xiao memory store");
                MemoryService.openFor("p9alice", memDir,
                        CharacterRuntime.safeStorageKey("P9Alice"));
                helper.assertTrue(MemoryService.storeFor("P9Alice").recentEpisodes(5).stream()
                                .anyMatch(e -> e.summary().contains("北边雪山")),
                        "P9Alice persistent memory was lost across reopen");
            } finally {
                for (int i = 0; i < bodies.length; i++) {
                    if (bodies[i] != null) {
                        AMCP.REGISTRY.remove(bodies[i].getUUID());
                        BodyAdapter.despawn(server, bodies[i]);
                    }
                }
                MemoryService.closeAll();
                try {
                    if (java.nio.file.Files.exists(memDir)) {
                        try (var walk = java.nio.file.Files.walk(memDir)) {
                            walk.sorted(java.util.Comparator.reverseOrder())
                                    .forEach(p -> {
                                        try {
                                            java.nio.file.Files.deleteIfExists(p);
                                        } catch (Exception ignored) {
                                        }
                                    });
                        }
                    }
                } catch (Exception ignored) {
                }
            }
            helper.succeed();
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 200, batch = "amcp_real_drops_thrown")
    public static void thrownDropIsCollectedWithoutDodgingAway(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        for (int x = 1; x <= 7; x++) {
            for (int z = 1; z <= 7; z++) {
                helper.setBlock(new BlockPos(x, 2, z), Blocks.STONE);
                helper.setBlock(new BlockPos(x, 3, z), Blocks.AIR);
                helper.setBlock(new BlockPos(x, 4, z), Blocks.AIR);
            }
        }
        BlockPos throwerPos = helper.absolutePos(new BlockPos(2, 3, 3));
        BlockPos botStart = helper.absolutePos(new BlockPos(3, 3, 3));
        BlockPos dropPos = helper.absolutePos(new BlockPos(5, 3, 3));
        ServerPlayer[] bot = {null};
        CharacterRuntime[] runtime = {null};
        long[] tickCounter = {1};
        ServerPlayer thrower = new ServerPlayer(
                server,
                helper.getLevel(),
                new com.mojang.authlib.GameProfile(java.util.UUID.randomUUID(), "P10MockHost"),
                net.minecraft.server.level.ClientInformation.createDefault());
        thrower.setPos(throwerPos.getX() + 0.5, throwerPos.getY(), throwerPos.getZ() + 0.5);
        FakePlayer.createFake(server, "P10DropBot", Vec3.atBottomCenterOf(botStart),
                Vec2.ZERO, helper.getLevel(), GameType.SURVIVAL, false, fake -> bot[0] = fake);
        boolean[] armed = {false};
        helper.runAfterDelay(8, () -> {
            helper.assertTrue(bot[0] != null, "thrown-drop test bot missing");

            // Drop right under the thrower's feet (farther from bot) must NOT be stolen.
            var feetDrop = new net.minecraft.world.entity.item.ItemEntity(helper.getLevel(),
                    throwerPos.getX() + 0.5, throwerPos.getY() + 0.5, throwerPos.getZ() + 0.5,
                    new ItemStack(Items.DIAMOND, 1));
            feetDrop.setThrower(thrower);
            helper.assertTrue(!CharacterRuntime.shouldCollectDrop(bot[0], feetDrop),
                    "bot should ignore item lying directly under thrower's feet");
            feetDrop.discard();

            // Drop tossed toward the bot (> 1.5 blocks from thrower) MUST be collected.
            var thrown = new net.minecraft.world.entity.item.ItemEntity(helper.getLevel(),
                    dropPos.getX() + 0.5, dropPos.getY() + 0.5, dropPos.getZ() + 0.5,
                    new ItemStack(Items.DIAMOND, 1));
            thrown.setThrower(thrower);
            thrown.setNoPickUpDelay();
            helper.getLevel().addFreshEntity(thrown);
            helper.assertTrue(CharacterRuntime.shouldCollectDrop(bot[0], thrown),
                    "bot rejected diamond thrown away from thrower toward bot");

            runtime[0] = new CharacterRuntime(bot[0], "P10DropBot", "thrown_drop", false);
            runtime[0].embodiment().setHostFinder((b, range) -> thrower);
            // Even with thrower < 1.2 blocks away, Embodiment must not step aside from a drop.
            runtime[0].embodiment().tick(bot[0], runtime[0].driver());
            helper.assertTrue(runtime[0].arbiter().active() == null,
                    "bot dodged instead of staying ready to collect thrown drop: "
                            + runtime[0].arbiter().active());
            armed[0] = true;
        });
        helper.succeedWhen(() -> {
            if (!armed[0] || runtime[0] == null) {
                helper.fail("waiting for thrown-drop setup");
                return;
            }
            runtime[0].tick(tickCounter[0]++);
            int diamonds = InventoryReport.count(bot[0], Items.DIAMOND);
            helper.assertTrue(diamonds >= 1,
                    "expected bot to pick up player-thrown diamond, have=" + diamonds);
            runtime[0].dispose();
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 260, batch = "amcp_real_habit_sleep_recover")
    public static void sleepHabitRecoversAfterBedBreakAndReplacement(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        helper.getLevel().setDayTime(14_000L);
        for (int x = 1; x <= 7; x++) {
            for (int z = 1; z <= 7; z++) {
                helper.setBlock(new BlockPos(x, 2, z), Blocks.STONE);
                helper.setBlock(new BlockPos(x, 3, z), Blocks.AIR);
                helper.setBlock(new BlockPos(x, 4, z), Blocks.AIR);
            }
        }
        placeBed(helper, new BlockPos(2, 3, 3));
        placeBed(helper, new BlockPos(3, 3, 3)); // Cycle 1 bed directly beside host
        BlockPos hostHead = helper.absolutePos(new BlockPos(2, 3, 4));
        BlockPos botStart = helper.absolutePos(new BlockPos(3, 3, 2));
        ServerPlayer[] bot = {null};
        ServerPlayer[] host = {null};
        CharacterRuntime[] runtime = {null};
        long[] tickCounter = {100};
        int[] cycle = {0};
        FakePlayer.createFake(server, "P10SleepRecBot", Vec3.atBottomCenterOf(botStart),
                Vec2.ZERO, helper.getLevel(), GameType.SURVIVAL, false, fake -> bot[0] = fake);
        FakePlayer.createFake(server, "P10SleepRecHost", Vec3.atBottomCenterOf(hostHead.north()),
                Vec2.ZERO, helper.getLevel(), GameType.SURVIVAL, false, fake -> host[0] = fake);
        boolean[] ready = {false};
        helper.runAfterDelay(8, () -> {
            helper.assertTrue(bot[0] != null && host[0] != null, "sleep-recovery bodies missing");
            host[0].startSleepInBed(hostHead);
            helper.assertTrue(host[0].isSleeping(), "host failed to start sleeping");
            runtime[0] = new CharacterRuntime(bot[0], "P10SleepRecBot", "sleep_recover", false);
            runtime[0].embodiment().setHostFinder((b, range) -> host[0]);
            ready[0] = true;
        });
        helper.succeedWhen(() -> {
            if (!ready[0] || runtime[0] == null) {
                helper.fail("waiting for sleep-recovery setup");
                return;
            }
            if (!host[0].isSleeping()) {
                host[0].startSleepInBed(hostHead);
            }
            runtime[0].tick(tickCounter[0]++);
            if (cycle[0] == 0) {
                if (!bot[0].isSleeping()) {
                    helper.fail("waiting for cycle 1 adjacent sleep");
                    return;
                }
                bot[0].stopSleepInBed(true, true);
                helper.setBlock(new BlockPos(3, 3, 3), Blocks.AIR);
                helper.setBlock(new BlockPos(3, 3, 4), Blocks.AIR);
                placeBed(helper, new BlockPos(5, 3, 3));
                cycle[0] = 1;
                helper.fail("advancing to cycle 2 bed");
                return;
            }
            if (cycle[0] == 1) {
                if (!bot[0].isSleeping()) {
                    helper.fail("waiting for cycle 2 sleep after first bed break");
                    return;
                }
                bot[0].stopSleepInBed(true, true);
                helper.setBlock(new BlockPos(5, 3, 3), Blocks.AIR);
                helper.setBlock(new BlockPos(5, 3, 4), Blocks.AIR);
                placeBed(helper, new BlockPos(4, 3, 5));
                cycle[0] = 2;
                helper.fail("advancing to cycle 3 bed");
                return;
            }
            helper.assertTrue(bot[0].isSleeping(),
                    "bot stalled instead of sleeping on replacement bed #3");
            bot[0].stopSleepInBed(true, true);
            host[0].stopSleepInBed(true, true);
            helper.getLevel().setDayTime(1_000L);
            runtime[0].dispose();
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 60, batch = "amcp_real_char_delete")
    public static void deleteCharacterCommandRemovesExtraAndPreservesPrimary(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        BlockPos pos = helper.absolutePos(new BlockPos(4, 3, 4));
        ServerPlayer[] extra = {null};
        FakePlayer.createFake(server, "P10DelChar", Vec3.atBottomCenterOf(pos),
                Vec2.ZERO, helper.getLevel(), GameType.SURVIVAL, false, fake -> extra[0] = fake);
        helper.runAfterDelay(8, () -> {
            helper.assertTrue(extra[0] != null, "extra test character did not spawn");
            AMCP.REGISTRY.bind(extra[0], "P10DelChar", false);
            CharacterStore.upsert("P10DelChar", pos.getX(), pos.getY(), pos.getZ());
            java.nio.file.Path memDir = server.getWorldPath(
                    net.minecraft.world.level.storage.LevelResource.ROOT)
                    .resolve("amcp").resolve("memory");
            String storageKey = CharacterRuntime.safeStorageKey("P10DelChar");
            MemoryService.openFor("P10DelChar", memDir, storageKey);
            MemoryService.storeFor("P10DelChar").rememberEpisode("临时测试记忆", 5, "host:tester");
            java.nio.file.Path memDb = memDir.resolve(storageKey + ".db");
            helper.assertTrue(java.nio.file.Files.exists(memDb),
                    "expected character memory DB before delete: " + memDb);

            int primaryDenied = ServerHooks.deleteCharacterCommand(
                    server.createCommandSourceStack(), ServerHooks.BOT_NAME);
            helper.assertTrue(primaryDenied == 0,
                    "primary character " + ServerHooks.BOT_NAME + " must not be deletable");

            int deleted = ServerHooks.deleteCharacterCommand(
                    server.createCommandSourceStack(), "P10DelChar");
            helper.assertTrue(deleted == 1, "expected deleteCharacterCommand to succeed for P10DelChar");
            helper.assertTrue(AMCP.REGISTRY.byName("P10DelChar") == null,
                    "deleted character still present in registry");
            helper.assertTrue(!CharacterStore.contains("P10DelChar"),
                    "deleted character still present in CharacterStore");
            helper.assertTrue(!java.nio.file.Files.exists(memDb),
                    "deleted character memory DB was not removed: " + memDb);
            helper.assertTrue(server.getPlayerList().getPlayerByName("P10DelChar") == null,
                    "deleted character FakePlayer still online");
            helper.succeed();
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 120, batch = "amcp_real_shield_parry")
    public static void shieldParryReboundsAttackerSuppressesKnockbackAndCounterattacks(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        for (int x = 1; x <= 7; x++) {
            for (int z = 1; z <= 7; z++) {
                helper.setBlock(new BlockPos(x, 2, z), Blocks.STONE);
                helper.setBlock(new BlockPos(x, 3, z), (x == 1 || z == 1) ? Blocks.STONE : Blocks.AIR);
                helper.setBlock(new BlockPos(x, 4, z), (x == 1 || z == 1) ? Blocks.STONE : Blocks.AIR);
            }
        }
        BlockPos botPos = helper.absolutePos(new BlockPos(2, 3, 2)); // cornered against walls
        ServerPlayer[] bot = {null};
        FakePlayer.createFake(server, "P11ParryBot", Vec3.atBottomCenterOf(botPos),
                Vec2.ZERO, helper.getLevel(), GameType.SURVIVAL, false, fake -> bot[0] = fake);
        CharacterRuntime[] runtime = {null};
        Zombie[] zombie = {null};
        long[] tickCounter = {1};
        boolean[] parried = {false};
        int[] warmupTicks = {0};

        helper.runAfterDelay(15, () -> {
            helper.assertTrue(bot[0] != null, "parry test bot did not spawn");
            bot[0].getInventory().clearContent();
            bot[0].getInventory().setItem(0, new ItemStack(Items.STICK, 1));
            bot[0].getInventory().selected = 0;
            bot[0].setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Items.SHIELD, 1));
            runtime[0] = AMCP.REGISTRY.bind(bot[0], "P11ParryBot", false);
            zombie[0] = helper.spawnWithNoFreeWill(EntityType.ZOMBIE, new Vec3(4.0, 3.0, 2.5));
            zombie[0].setTarget(bot[0]);
        });

        helper.succeedWhen(() -> {
            if (runtime[0] == null || zombie[0] == null) {
                helper.fail("waiting for parry combat setup");
                return;
            }
            runtime[0].tick(tickCounter[0]++);
            if (!parried[0]) {
                warmupTicks[0]++;
                if (warmupTicks[0] < 7 || !bot[0].isBlocking()) {
                    helper.fail("waiting for 5-tick shield warmup");
                    return;
                }
                boolean[] hurtSoundFired = {false};
                java.util.function.Consumer<net.neoforged.neoforge.event.PlayLevelSoundEvent.AtPosition> listener = evt -> {
                    if (evt.getSound() != null && evt.getSound().isBound()
                            && net.minecraft.sounds.SoundEvents.PLAYER_HURT.equals(evt.getSound().value())
                            && evt.getPosition().distanceToSqr(bot[0].position()) <= 2.25) {
                        hurtSoundFired[0] = true;
                    }
                };
                net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(listener);
                try {
                    bot[0].setDeltaMovement(Vec3.ZERO);
                    zombie[0].setDeltaMovement(Vec3.ZERO);
                    zombie[0].doHurtTarget(bot[0]);
                } finally {
                    net.neoforged.neoforge.common.NeoForge.EVENT_BUS.unregister(listener);
                }
                helper.assertTrue(bot[0].getHealth() == bot[0].getMaxHealth(),
                        "shield failed to block zombie hit, hp=" + bot[0].getHealth());
                helper.assertTrue(!hurtSoundFired[0],
                        "PLAYER_HURT sound was not suppressed when shield blocked");
                helper.assertTrue(bot[0].getDeltaMovement().horizontalDistanceSqr() <= 1.0E-4,
                        "blocking bot was knocked back: " + bot[0].getDeltaMovement());
                helper.assertTrue(zombie[0].getDeltaMovement().horizontalDistanceSqr() > 0.05,
                        "zombie was not knocked back off shield: " + zombie[0].getDeltaMovement());
                // Equip sword in another hotbar slot to verify selection switches and stays on sword.
                bot[0].getInventory().setItem(2, new ItemStack(Items.DIAMOND_SWORD, 1));
                parried[0] = true;
                helper.fail("parry succeeded; waiting for counterattack swing");
                return;
            }

            if (zombie[0].isAlive() && zombie[0].getHealth() >= zombie[0].getMaxHealth()) {
                helper.fail("waiting for bot to lower shield and counterattack zombie");
                return;
            }
            helper.assertTrue(!bot[0].isUsingItem(),
                    "bot kept shield raised instead of lowering to counterattack");
            helper.assertTrue(bot[0].getMainHandItem().is(Items.DIAMOND_SWORD),
                    "bot reverted main hand away from sword: " + bot[0].getMainHandItem());
            zombie[0].discard();
            runtime[0].tick(tickCounter[0]++);
            helper.assertTrue(!bot[0].isUsingItem(),
                    "bot stayed shielding after threat cleared");
            AMCP.REGISTRY.remove(bot[0].getUUID());
            runtime[0].dispose();
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 100, batch = "amcp_real_voice_sink")
    public static void voiceSinkReceivesSpeechAndInterrupt(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        ServerPlayer[] bot = {null};
        FakePlayer.createFake(server, "P10VoiceBot", Vec3.atBottomCenterOf(helper.absolutePos(new BlockPos(2, 3, 2))),
                Vec2.ZERO, helper.getLevel(), GameType.SURVIVAL, false, fake -> bot[0] = fake);
        CharacterRuntime[] runtime = {null};
        long[] tickCounter = {1};

        helper.runAfterDelay(15, () -> {
            try {
                helper.assertTrue(bot[0] != null, "voice test actor missing");
                var tempDir = java.nio.file.Files.createTempDirectory("amcp-p10-voice-");
                MemoryService.openFor("P10VoiceBot", tempDir, "P10VoiceBot");
                runtime[0] = AMCP.REGISTRY.bind(bot[0], "P10VoiceBot", false);
            } catch (Exception error) {
                helper.fail("voice setup failed: " + error.getMessage());
            }
        });

        helper.succeedWhen(() -> {
            if (runtime[0] == null) {
                helper.fail("waiting for voice sink setup");
                return;
            }
            List<String> spoken = new ArrayList<>();
            boolean[] interrupted = {false};
            SpeechQueue.VoiceSink sink = new SpeechQueue.VoiceSink() {
                @Override
                public void onSpeak(java.util.UUID speakerUuid, String speakerName, String text) {
                    if (bot[0].getUUID().equals(speakerUuid)) spoken.add(text);
                }

                @Override
                public void onInterrupt(java.util.UUID speakerUuid) {
                    if (bot[0].getUUID().equals(speakerUuid)) interrupted[0] = true;
                }
            };
            SpeechQueue.registerVoiceSink(sink);
            try {
                runtime[0].queueSpeech("出发挖矿", 0);
                runtime[0].tick(tickCounter[0]++);
                helper.assertTrue(spoken.contains("出发挖矿"),
                        "VoiceSink did not receive spoken line: " + spoken);
                runtime[0].interruptSpeech();
                helper.assertTrue(interrupted[0], "VoiceSink did not receive interrupt signal");
            } finally {
                SpeechQueue.unregisterVoiceSink(sink);
            }
            AMCP.REGISTRY.remove(bot[0].getUUID());
            runtime[0].dispose();
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 200, batch = "amcp_real_follow_bed")
    public static void followActiveBindBedFindsRealChestNotFurnace(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        for (int x = 1; x <= 8; x++) {
            for (int z = 1; z <= 8; z++) {
                helper.setBlock(new BlockPos(x, 2, z), Blocks.STONE);
                helper.setBlock(new BlockPos(x, 3, z), Blocks.AIR);
                helper.setBlock(new BlockPos(x, 4, z), Blocks.AIR);
            }
        }
        // Wall behind bed heads so bed head has no open neighbor except via foot side.
        for (int x = 1; x <= 4; x++) {
            helper.setBlock(new BlockPos(x, 3, 7), Blocks.STONE);
            helper.setBlock(new BlockPos(x, 4, 7), Blocks.STONE);
        }
        placeBed(helper, new BlockPos(1, 3, 5));
        placeBed(helper, new BlockPos(2, 3, 5));
        BlockPos targetBedHeadAbs = helper.absolutePos(new BlockPos(2, 3, 6));
        helper.setBlock(new BlockPos(3, 3, 5), Blocks.FURNACE);
        BlockPos chestRel = new BlockPos(7, 3, 2);
        BlockPos chestAbs = helper.absolutePos(chestRel);
        helper.setBlock(chestRel, Blocks.CHEST);

        ServerPlayer[] bot = {null};
        ServerPlayer[] host = {null};
        FakePlayer.createFake(server, "P10BindHost", Vec3.atBottomCenterOf(helper.absolutePos(new BlockPos(2, 3, 4))),
                Vec2.ZERO, helper.getLevel(), GameType.SURVIVAL, false, fake -> host[0] = fake);
        FakePlayer.createFake(server, "P10BindBot", Vec3.atBottomCenterOf(helper.absolutePos(new BlockPos(7, 3, 6))),
                Vec2.ZERO, helper.getLevel(), GameType.SURVIVAL, false, fake -> bot[0] = fake);
        CharacterRuntime[] runtime = {null};
        long[] tickCounter = {1};
        boolean[] bindTriggered = {false};

        helper.runAfterDelay(15, () -> {
            try {
                helper.assertTrue(bot[0] != null && host[0] != null, "follow-bed actors missing");
                var tempDir = java.nio.file.Files.createTempDirectory("amcp-p10-follow-bed-");
                MemoryService.openFor("P10BindBot", tempDir, "P10BindBot");
                bot[0].getInventory().clearContent();
                bot[0].getInventory().setItem(0, new ItemStack(Items.STICK, 1));
                bot[0].getInventory().selected = 0;
                runtime[0] = AMCP.REGISTRY.bind(bot[0], "P10BindBot", false);
                runtime[0].followPlayer("P10BindHost");
                // Aim host directly at bed 2 to verify "该床" selection among clustered beds.
                for (int i = 0; i < 10; i++) {
                    io.github.amcp.embodiment.Embodiment.smoothLook(host[0], Vec3.atCenterOf(targetBedHeadAbs));
                }
                runtime[0].requestBindBedAndHome(host[0]);
                bindTriggered[0] = true;
                var savedChest = runtime[0].memory().place("home_chest").orElse(null);
                helper.assertTrue(savedChest != null
                                && savedChest.x() == chestAbs.getX()
                                && savedChest.y() == chestAbs.getY()
                                && savedChest.z() == chestAbs.getZ(),
                        "expected home_chest at real chest " + chestAbs + " (not furnace), got " + savedChest);
                helper.assertTrue(targetBedHeadAbs.equals(bot[0].getRespawnPosition()),
                        "expected respawn at target bed head " + targetBedHeadAbs + ", got " + bot[0].getRespawnPosition());
            } catch (Exception error) {
                helper.fail("follow-bed setup failed: " + error.getMessage());
            }
        });

        helper.succeedWhen(() -> {
            if (!bindTriggered[0] || runtime[0] == null) {
                helper.fail("waiting for follow-bed setup");
                return;
            }
            runtime[0].tick(tickCounter[0]++);
            var active = runtime[0].arbiter().active();
            if (active == null || !"mind.follow".equals(active.source())) {
                helper.fail("waiting for mind.follow to remain active after bed bind: active=" + active);
                return;
            }
            AMCP.REGISTRY.remove(bot[0].getUUID());
            runtime[0].dispose();
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 200, batch = "amcp_real_chest_facing")
    public static void chestPlacementMatchesDesiredFacingAndSyncsHeadBodyYaw(GameTestHelper helper) {
        var level = helper.getLevel();
        var server = level.getServer();
        for (int dx = 2; dx <= 6; dx++) {
            for (int dz = 2; dz <= 7; dz++) {
                helper.setBlock(new BlockPos(dx, 1, dz), Blocks.STONE);
                helper.setBlock(new BlockPos(dx, 2, dz), Blocks.AIR);
                helper.setBlock(new BlockPos(dx, 3, dz), Blocks.AIR);
                helper.setBlock(new BlockPos(dx, 4, dz), Blocks.AIR);
            }
        }
        BlockPos targetPos = helper.absolutePos(new BlockPos(4, 2, 4));

        BlockState desiredChest = Blocks.CHEST.defaultBlockState()
                .setValue(net.minecraft.world.level.block.ChestBlock.FACING, net.minecraft.core.Direction.NORTH);
        BlockState wrongChest = Blocks.CHEST.defaultBlockState()
                .setValue(net.minecraft.world.level.block.ChestBlock.FACING, net.minecraft.core.Direction.SOUTH);
        helper.assertFalse(io.github.amcp.build.BuildAnalyzer.statesMatch(wrongChest, desiredChest),
                "south chest must not match north chest in schematic");
        helper.assertTrue(io.github.amcp.build.BuildAnalyzer.statesMatch(desiredChest, desiredChest),
                "matching north chests must match");

        var stalled = Map.of(new com.player2.playerengine.automaton.api.utils.BetterBlockPos(10, 64, 8), 500L);
        var northFacingGoal = new com.player2.playerengine.automaton.process.BuilderProcess.GoalPlaceFacing(
                new BlockPos(10, 64, 10), net.minecraft.core.Direction.NORTH, false, stalled);
        helper.assertTrue(northFacingGoal.isInGoal(10, 64, 9), "front cone north stand must be in GoalPlaceFacing");
        helper.assertFalse(northFacingGoal.isInGoal(10, 64, 8), "stalled front tile must be excluded");
        helper.assertFalse(northFacingGoal.isInGoal(10, 64, 11), "back south tile must be excluded");
        helper.assertFalse(northFacingGoal.isInGoal(10, 65, 10), "overhead tile must be excluded");

        // Wall-occluded front stands must be filtered out by computeUnoccludedFrontStands.
        BlockPos occTarget = helper.absolutePos(new BlockPos(4, 2, 6));
        BlockPos wallPos = occTarget.north(2);
        helper.getLevel().setBlockAndUpdate(wallPos, Blocks.STONE.defaultBlockState());
        helper.getLevel().setBlockAndUpdate(wallPos.above(), Blocks.STONE.defaultBlockState());
        var bsi = new com.player2.playerengine.automaton.utils.BlockStateInterface(helper.getLevel());
        var unoccludedStands = com.player2.playerengine.automaton.process.BuilderProcess.computeUnoccludedFrontStands(
                occTarget, net.minecraft.core.Direction.NORTH, false, bsi, Map.of());
        var occludedGoal = new com.player2.playerengine.automaton.process.BuilderProcess.GoalPlaceFacing(
                occTarget, net.minecraft.core.Direction.NORTH, false, Map.of(), unoccludedStands);
        helper.assertTrue(occludedGoal.isInGoal(occTarget.getX(), occTarget.getY(), occTarget.getZ() - 1),
                "near side unobstructed north stand must be accepted");
        helper.assertFalse(occludedGoal.isInGoal(occTarget.getX(), occTarget.getY(), occTarget.getZ() - 3),
                "stand behind stone wall must be excluded by sightline filter");
        helper.getLevel().setBlockAndUpdate(wallPos, Blocks.AIR.defaultBlockState());
        helper.getLevel().setBlockAndUpdate(wallPos.above(), Blocks.AIR.defaultBlockState());

        var adjGoal = new com.player2.playerengine.automaton.process.BuilderProcess.GoalAdjacent(
                new BlockPos(10, 64, 10), new BlockPos(10, 63, 10), false, stalled);
        helper.assertFalse(adjGoal.isInGoal(10, 65, 10), "overhead tile must not be in GoalAdjacent");
        helper.assertFalse(adjGoal.isInGoal(10, 64, 8), "stalled stand tile must not be in GoalAdjacent");
        helper.assertTrue(adjGoal.isInGoal(10, 64, 9), "valid adjacent tile must be in GoalAdjacent");

        BlockState[][][] states = new BlockState[1][1][1];
        states[0][0][0] = desiredChest;
        SimpleSchematic schematic = new SimpleSchematic(1, 1, 1, states);
        var bill = io.github.amcp.build.BuildAnalyzer.analyze(schematic);
        BuildPlan plan = new BuildPlan("chest-facing-north", targetPos, schematic, bill,
                List.of(BuildPlan.Stage.LAYERS, BuildPlan.Stage.VERIFY));

        // Start SOUTH of the target block: naive placement would face SOUTH instead of NORTH.
        Vec3 startSouth = helper.absoluteVec(new Vec3(4.5, 2.0, 6.5));
        ServerPlayer[] bot = {null};
        PuppetDriver[] driver = {null};
        io.github.amcp.build.BuildSession[] session = {null};

        boolean accepted = FakePlayer.createFake(server, "AMCPChestFacing", startSouth, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    fake.getInventory().clearContent();
                    fake.getInventory().setItem(0, new ItemStack(Items.CHEST, 4));
                    AMCP.REGISTRY.bind(fake, "AMCPChestFacing", true);
                    driver[0] = AMCP.REGISTRY.primary().driver();
                    driver[0].allowWork(true);
                    session[0] = new io.github.amcp.build.BuildSession(plan, driver[0].baritone().getBuilderProcess(),
                            level, bot[0], driver[0], null, null, "chest-facing-north", "chest-facing-north");
                });
        helper.assertTrue(accepted, "chest-facing bot not created");

        io.github.amcp.build.BuildResult[] done = {null};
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
            float neckTwist = Math.abs(net.minecraft.util.Mth.wrapDegrees(bot[0].getYHeadRot() - bot[0].yBodyRot));
            helper.assertTrue(neckTwist <= 50.5F,
                    "head twisted beyond anatomical limit: head=" + bot[0].getYHeadRot()
                            + " body=" + bot[0].yBodyRot + " twist=" + neckTwist);
            var res = session[0].tick();
            if (res != null && res.status() != io.github.amcp.build.BuildResult.Status.RUNNING) {
                done[0] = res;
            }
        });

        helper.succeedWhen(() -> {
            if (done[0] == null) {
                String dbg = driver[0] != null ? driver[0].pathingDebug() : "no-driver";
                String pos = bot[0] != null ? bot[0].blockPosition().toShortString() : "no-bot";
                helper.fail("waiting for chest placement build to finish bot=" + pos + " " + dbg);
                return;
            }
            helper.assertTrue(done[0].status() == io.github.amcp.build.BuildResult.Status.SUCCEEDED,
                    "expected chest build SUCCEEDED, got " + done[0]);
            BlockState placed = level.getBlockState(targetPos);
            helper.assertTrue(placed.is(Blocks.CHEST), "expected chest at " + targetPos + ", got " + placed);
            helper.assertTrue(
                    placed.getValue(net.minecraft.world.level.block.ChestBlock.FACING) == net.minecraft.core.Direction.NORTH,
                    "expected placed chest to face NORTH, got "
                            + placed.getValue(net.minecraft.world.level.block.ChestBlock.FACING));
            AMCP.REGISTRY.remove(bot[0].getUUID());
            MemoryService.closeAll();
        });
    }

    @GameTest(template = "platform", timeoutTicks = 100, batch = "amcp_real_inventory_policy")
    public static void inventoryPolicyPreservesToolsFoodAndRejectsFullCollection(GameTestHelper helper) {
        var level = helper.getLevel();
        var server = level.getServer();
        BlockPos chestRel = new BlockPos(3, 2, 3);
        BlockPos chestAbs = helper.absolutePos(chestRel);
        helper.setBlock(chestRel, Blocks.CHEST);

        Vec3 spawn = helper.absoluteVec(new Vec3(3.5, 2.0, 4.5));
        ServerPlayer[] bot = {null};
        CharacterRuntime[] runtime = {null};

        boolean created = FakePlayer.createFake(server, "AMCPInvPolicy", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(created, "inv policy bot not created");

        helper.runAfterDelay(5, () -> {
            helper.assertTrue(bot[0] != null, "inv policy bot missing");
            bot[0].getInventory().clearContent();
            bot[0].getInventory().setItem(0, new ItemStack(Items.IRON_PICKAXE, 1));
            bot[0].getInventory().setItem(1, new ItemStack(Items.IRON_AXE, 1));
            bot[0].getInventory().setItem(2, new ItemStack(Items.IRON_SWORD, 1));
            bot[0].getInventory().setItem(3, new ItemStack(Items.BREAD, 8));
            bot[0].getInventory().setItem(4, new ItemStack(Items.TORCH, 16));
            for (int slot = 5; slot < bot[0].getInventory().items.size(); slot++) {
                bot[0].getInventory().setItem(slot, new ItemStack(Items.COBBLESTONE, 64));
            }

            helper.assertTrue(InventoryPolicy.freeMainSlots(bot[0]) == 0,
                    "expected 0 free slots before store, got " + InventoryPolicy.freeMainSlots(bot[0]));

            // Bulk cleanup ("surplus" / "all") must keep tools, weapons, food, torches intact.
            var stored = AmcpContainer.storeInto(bot[0], chestAbs, "surplus", 0);
            helper.assertTrue(stored.ok() && stored.moved().getOrDefault("minecraft:cobblestone", 0) > 0,
                    "expected cobblestone offloaded to chest, got " + stored);
            helper.assertTrue(InventoryReport.count(bot[0], Items.IRON_PICKAXE) == 1, "pickaxe must stay in inventory");
            helper.assertTrue(InventoryReport.count(bot[0], Items.IRON_AXE) == 1, "axe must stay in inventory");
            helper.assertTrue(InventoryReport.count(bot[0], Items.IRON_SWORD) == 1, "sword must stay in inventory");
            helper.assertTrue(InventoryReport.count(bot[0], Items.BREAD) == 8, "bread must stay in inventory");
            helper.assertTrue(InventoryReport.count(bot[0], Items.TORCH) == 16, "torches must stay in inventory");
            helper.assertTrue(InventoryPolicy.freeMainSlots(bot[0]) >= 2,
                    "expected >= 2 free slots after offloading surplus, got "
                            + InventoryPolicy.freeMainSlots(bot[0]));

            // Now fill chest and backpack completely and ensure MineActuator fails cleanly on full collect.
            for (int slot = 5; slot < bot[0].getInventory().items.size(); slot++) {
                bot[0].getInventory().setItem(slot, new ItemStack(Items.DIRT, 64));
            }
            runtime[0] = new CharacterRuntime(bot[0], "AMCPInvPolicy", "inv", false);
            var collectAccepted = runtime[0].collect("minecraft:oak_log", 4);
            helper.assertTrue(collectAccepted.isAccepted(), "expected intent accepted: " + collectAccepted);
            runtime[0].tick(10L);
            var res = runtime[0].arbiter().resultOf(collectAccepted.intentId());
            helper.assertTrue(res != null && res.reason() != null && res.reason().contains("INVENTORY_FULL"),
                    "expected INVENTORY_FULL rejection on full bag, got " + res);
            helper.assertTrue(runtime[0].currentTaskSummary().contains("inv_free_slots="),
                    "expected inv_free_slots in currentTaskSummary, got " + runtime[0].currentTaskSummary());
            runtime[0].cancelIntentIfActive(java.util.UUID.randomUUID(), "noop_test");
            runtime[0].dispose();
            MemoryService.closeAll();
            helper.succeed();
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 420, batch = "amcp_real_craft_loom")
    public static void craftLoomSurfacesMissingStringAndCraftsOnceSupplied(GameTestHelper helper) {
        var level = helper.getLevel();
        var server = level.getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(5.5, 2.0, 5.5));
        ServerPlayer[] bot = {null};
        CharacterRuntime[] runtime = {null};
        java.util.UUID[] firstIntentId = {null};
        java.util.UUID[] secondIntentId = {null};
        boolean[] phaseTwoStarted = {false};
        int[] ticks = {0};

        boolean created = FakePlayer.createFake(server, "AMCPLoomCraft", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(created, "loom craft bot not created");

        helper.runAfterDelay(5, () -> {
            helper.assertTrue(bot[0] != null, "loom craft bot missing");
            bot[0].getInventory().clearContent();
            // Supply oak_planks and a crafting table, deliberately omitting string.
            bot[0].getInventory().setItem(0, new ItemStack(Items.OAK_PLANKS, 8));
            bot[0].getInventory().setItem(1, new ItemStack(Items.CRAFTING_TABLE, 1));
            runtime[0] = AMCP.REGISTRY.bind(bot[0], "AMCPLoomCraft", true);
            var first = runtime[0].craft("minecraft:loom", 1);
            helper.assertTrue(first.isAccepted(), "first craft should be accepted: " + first);
            firstIntentId[0] = first.intentId();
        });

        helper.succeedWhen(() -> {
            if (runtime[0] == null || firstIntentId[0] == null) {
                helper.fail("waiting for loom craft setup");
                return;
            }
            runtime[0].tick(ticks[0]++);
            if (!phaseTwoStarted[0]) {
                var firstRes = runtime[0].arbiter().resultOf(firstIntentId[0]);
                if (firstRes == null) {
                    helper.fail("waiting for missing-string loom failure");
                    return;
                }
                helper.assertTrue(firstRes.status() != IntentResult.Status.SUCCEEDED
                                && firstRes.summary().contains("string"),
                        "expected PARTIAL failure naming missing string, got " + firstRes.summary());
                // Now supply 2 string and verify 3x3 crafting table recipe succeeds cleanly.
                bot[0].getInventory().setItem(2, new ItemStack(Items.STRING, 4));
                var second = runtime[0].craft("minecraft:loom", 1);
                helper.assertTrue(second.isAccepted(), "second craft should be accepted: " + second);
                secondIntentId[0] = second.intentId();
                phaseTwoStarted[0] = true;
                helper.fail("started second loom craft phase");
                return;
            }
            var secondRes = runtime[0].arbiter().resultOf(secondIntentId[0]);
            if (secondRes == null) {
                helper.fail("waiting for loom craft completion");
                return;
            }
            helper.assertTrue(secondRes.status() == IntentResult.Status.SUCCEEDED,
                    "expected loom craft SUCCEEDED with table + string + planks, got " + secondRes.summary());
            helper.assertTrue(InventoryReport.count(bot[0], Items.LOOM) >= 1,
                    "expected >= 1 loom in inventory, got " + InventoryReport.count(bot[0], Items.LOOM));
            AMCP.REGISTRY.remove(bot[0].getUUID());
            runtime[0].dispose();
            MemoryService.closeAll();
        });
    }

    @GameTest(template = "platform", timeoutTicks = 100, batch = "amcp_craft_table_near_table")
    public static void craftCraftingTableSucceedsEvenWhenTablePlacedNearby(GameTestHelper helper) {
        var level = helper.getLevel();
        var server = level.getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(4.5, 2.0, 4.5));
        BlockPos placedTable = helper.absolutePos(new BlockPos(5, 2, 4));
        level.setBlockAndUpdate(placedTable, Blocks.CRAFTING_TABLE.defaultBlockState());

        ServerPlayer[] bot = {null};
        CharacterRuntime[] runtime = {null};
        java.util.UUID[] intentId = {null};
        long[] ticks = {1L};

        boolean created = FakePlayer.createFake(server, "AMCPTableNear", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                });
        helper.assertTrue(created && bot[0] != null, "fake player must be created");

        helper.runAfterDelay(2, () -> {
            bot[0].getInventory().clearContent();
            bot[0].getInventory().setItem(0, new ItemStack(Items.SPRUCE_PLANKS, 4));
            runtime[0] = AMCP.REGISTRY.bind(bot[0], "AMCPTableNear", true);
            var req = runtime[0].craft("minecraft:crafting_table", 1);
            helper.assertTrue(req.isAccepted(), "crafting_table craft should be accepted: " + req);
            intentId[0] = req.intentId();
        });

        helper.succeedWhen(() -> {
            if (runtime[0] == null || intentId[0] == null) {
                helper.fail("waiting for crafting_table setup");
                return;
            }
            runtime[0].tick(ticks[0]++);
            var res = runtime[0].arbiter().resultOf(intentId[0]);
            if (res == null) {
                helper.fail("waiting for crafting_table craft completion");
                return;
            }
            helper.assertTrue(res.status() == IntentResult.Status.SUCCEEDED,
                    "expected crafting_table SUCCEEDED even with nearby table, got " + res.summary());
            helper.assertTrue(InventoryReport.count(bot[0], Items.CRAFTING_TABLE) >= 1,
                    "expected >= 1 crafting_table in inventory, got "
                            + InventoryReport.count(bot[0], Items.CRAFTING_TABLE));
            AMCP.REGISTRY.remove(bot[0].getUUID());
            runtime[0].dispose();
            MemoryService.closeAll();
        });
    }

    @GameTest(template = "platform", timeoutTicks = 200, batch = "amcp_work_furnace_out")
    public static void furnaceExtractsPreSmeltedGlassWithoutSand(GameTestHelper helper) {
        var level = helper.getLevel();
        var server = level.getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(3.5, 2.0, 4.5));
        BlockPos furnacePos = helper.absolutePos(new BlockPos(5, 2, 4));
        level.setBlockAndUpdate(furnacePos, Blocks.FURNACE.defaultBlockState());
        if (level.getBlockEntity(furnacePos) instanceof AbstractFurnaceBlockEntity furnace) {
            furnace.setItem(2, new ItemStack(Items.GLASS, 6));
            furnace.setChanged();
        }

        ServerPlayer[] bot = {null};
        CharacterRuntime[] runtime = {null};
        java.util.UUID[] intentId = {null};
        long[] ticks = {1L};

        boolean created = FakePlayer.createFake(server, "AMCPFurnaceOut", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(created && bot[0] != null, "fake player must be created");

        helper.runAfterDelay(2, () -> {
            bot[0].getInventory().clearContent();
            runtime[0] = AMCP.REGISTRY.bind(bot[0], "AMCPFurnaceOut", true);
            var req = runtime[0].smelt("minecraft:glass", 6, "minecraft:sand");
            helper.assertTrue(req.isAccepted(), "smelt glass request must be accepted: " + req);
            intentId[0] = req.intentId();
        });

        helper.succeedWhen(() -> {
            if (runtime[0] == null || intentId[0] == null) {
                helper.fail("waiting for furnace output setup");
                return;
            }
            runtime[0].tick(ticks[0]++);
            var res = runtime[0].arbiter().resultOf(intentId[0]);
            if (res == null) {
                helper.fail("waiting for furnace output extraction");
                return;
            }
            helper.assertTrue(res.status() == IntentResult.Status.SUCCEEDED,
                    "expected furnace extraction SUCCEEDED without sand, got " + res.summary());
            helper.assertTrue(InventoryReport.count(bot[0], Items.GLASS) >= 6,
                    "expected >= 6 glass extracted, got " + InventoryReport.count(bot[0], Items.GLASS));
            if (level.getBlockEntity(furnacePos) instanceof AbstractFurnaceBlockEntity furnace) {
                helper.assertTrue(furnace.getItem(2).isEmpty(), "furnace output slot 2 should be empty");
            }
            AMCP.REGISTRY.remove(bot[0].getUUID());
            runtime[0].dispose();
            MemoryService.closeAll();
        });
    }

    @GameTest(template = "platform", timeoutTicks = 80, batch = "amcp_work_furnace_full")
    public static void furnaceWithdrawPreservesItemsWhenInventoryFull(GameTestHelper helper) {
        var level = helper.getLevel();
        var server = level.getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(4.5, 2.0, 4.5));
        BlockPos furnacePos = helper.absolutePos(new BlockPos(5, 2, 4));
        level.setBlockAndUpdate(furnacePos, Blocks.FURNACE.defaultBlockState());
        if (level.getBlockEntity(furnacePos) instanceof AbstractFurnaceBlockEntity furnace) {
            furnace.setItem(2, new ItemStack(Items.GLASS, 6));
            furnace.setChanged();
        }

        ServerPlayer[] bot = {null};
        boolean created = FakePlayer.createFake(server, "AMCPFullInvFurn", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(created && bot[0] != null, "fake player must be created");

        helper.runAfterDelay(4, () -> {
            bot[0].getInventory().clearContent();
            for (int i = 0; i < 36; i++) {
                bot[0].getInventory().setItem(i, new ItemStack(Items.COBBLESTONE, 64));
            }
            AmcpContainer.TransferOutcome outcome =
                    AmcpContainer.withdrawFrom(bot[0], furnacePos, "glass", 6);
            helper.assertTrue(!outcome.ok(),
                    "withdrawFrom on full backpack should fail safely, got: " + outcome.message());
            if (level.getBlockEntity(furnacePos) instanceof AbstractFurnaceBlockEntity furnace) {
                ItemStack slot2 = furnace.getItem(2);
                helper.assertTrue(!slot2.isEmpty() && slot2.is(Items.GLASS) && slot2.getCount() == 6,
                        "expected furnace slot 2 to still keep all 6 glass, got " + slot2);
            } else {
                helper.fail("furnace block entity missing");
            }
            bot[0].discard();
            helper.succeed();
        });
    }

    @GameTest(template = "platform", timeoutTicks = 200, batch = "amcp_work_stonecut")
    public static void stonecutConvertsStoneOneToOne(GameTestHelper helper) {
        var level = helper.getLevel();
        var server = level.getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(3.5, 2.0, 4.5));
        BlockPos cutterPos = helper.absolutePos(new BlockPos(5, 2, 4));
        level.setBlockAndUpdate(cutterPos, Blocks.STONECUTTER.defaultBlockState());

        ServerPlayer[] bot = {null};
        CharacterRuntime[] runtime = {null};
        java.util.UUID[] intentId = {null};
        long[] ticks = {1L};

        boolean created = FakePlayer.createFake(server, "AMCPStonecut", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(created && bot[0] != null, "fake player must be created");

        helper.runAfterDelay(2, () -> {
            bot[0].getInventory().clearContent();
            bot[0].getInventory().setItem(0, new ItemStack(Items.STONE, 4));
            runtime[0] = AMCP.REGISTRY.bind(bot[0], "AMCPStonecut", true);
            var req = runtime[0].stonecut("minecraft:stone_brick_stairs", 4, "minecraft:stone");
            helper.assertTrue(req.isAccepted(), "stonecut request must be accepted: " + req);
            intentId[0] = req.intentId();
        });

        helper.succeedWhen(() -> {
            if (runtime[0] == null || intentId[0] == null) {
                helper.fail("waiting for stonecut setup");
                return;
            }
            runtime[0].tick(ticks[0]++);
            var res = runtime[0].arbiter().resultOf(intentId[0]);
            if (res == null) {
                helper.fail("waiting for stonecut completion");
                return;
            }
            helper.assertTrue(res.status() == IntentResult.Status.SUCCEEDED,
                    "expected stonecut SUCCEEDED, got " + res.summary());
            helper.assertTrue(InventoryReport.count(bot[0], Items.STONE_BRICK_STAIRS) >= 4,
                    "expected >= 4 stone_brick_stairs, got "
                            + InventoryReport.count(bot[0], Items.STONE_BRICK_STAIRS));
            AMCP.REGISTRY.remove(bot[0].getUUID());
            runtime[0].dispose();
            MemoryService.closeAll();
        });
    }

    @GameTest(template = "platform", timeoutTicks = 200, batch = "amcp_work_smith")
    public static void smithingPreservesEnchantments(GameTestHelper helper) {
        var level = helper.getLevel();
        var server = level.getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(3.5, 2.0, 4.5));
        BlockPos tablePos = helper.absolutePos(new BlockPos(5, 2, 4));
        level.setBlockAndUpdate(tablePos, Blocks.SMITHING_TABLE.defaultBlockState());

        ServerPlayer[] bot = {null};
        CharacterRuntime[] runtime = {null};
        java.util.UUID[] intentId = {null};
        long[] ticks = {1L};

        boolean created = FakePlayer.createFake(server, "AMCPSmith", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(created && bot[0] != null, "fake player must be created");

        helper.runAfterDelay(2, () -> {
            bot[0].getInventory().clearContent();
            var effHolder = level.registryAccess().registryOrThrow(Registries.ENCHANTMENT)
                    .getHolderOrThrow(Enchantments.EFFICIENCY);
            ItemStack pick = new ItemStack(Items.DIAMOND_PICKAXE);
            pick.enchant(effHolder, 3);
            bot[0].getInventory().setItem(0, pick);
            bot[0].getInventory().setItem(1, new ItemStack(Items.NETHERITE_INGOT, 1));
            bot[0].getInventory().setItem(2, new ItemStack(Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE, 1));
            runtime[0] = AMCP.REGISTRY.bind(bot[0], "AMCPSmith", true);
            var req = runtime[0].smith("minecraft:netherite_pickaxe",
                    "minecraft:diamond_pickaxe",
                    "minecraft:netherite_ingot",
                    "minecraft:netherite_upgrade_smithing_template");
            helper.assertTrue(req.isAccepted(), "smith request must be accepted: " + req);
            intentId[0] = req.intentId();
        });

        helper.succeedWhen(() -> {
            if (runtime[0] == null || intentId[0] == null) {
                helper.fail("waiting for smithing setup");
                return;
            }
            runtime[0].tick(ticks[0]++);
            var res = runtime[0].arbiter().resultOf(intentId[0]);
            if (res == null) {
                helper.fail("waiting for smithing completion");
                return;
            }
            helper.assertTrue(res.status() == IntentResult.Status.SUCCEEDED,
                    "expected smithing SUCCEEDED, got " + res.summary());
            var effHolder = level.registryAccess().registryOrThrow(Registries.ENCHANTMENT)
                    .getHolderOrThrow(Enchantments.EFFICIENCY);
            int maxEff = 0;
            for (int i = 0; i < bot[0].getInventory().getContainerSize(); i++) {
                ItemStack st = bot[0].getInventory().getItem(i);
                if (st.is(Items.NETHERITE_PICKAXE)) {
                    maxEff = Math.max(maxEff, EnchantmentHelper.getItemEnchantmentLevel(effHolder, st));
                }
            }
            helper.assertTrue(maxEff >= 3,
                    "expected upgraded netherite_pickaxe to preserve Efficiency III, got " + maxEff);
            AMCP.REGISTRY.remove(bot[0].getUUID());
            runtime[0].dispose();
            MemoryService.closeAll();
        });
    }

    @GameTest(template = "platform", timeoutTicks = 200, batch = "amcp_floating_attached_build")
    public static void floatingButtonsSignsAndLanternsPlaceWithExactOrientation(GameTestHelper helper) {
        var level = helper.getLevel();
        var server = level.getServer();
        BlockPos origin = helper.absolutePos(new BlockPos(4, 3, 4));
        for (int dx = 0; dx < 3; dx++) {
            helper.setBlock(new BlockPos(4 + dx, 3, 4), Blocks.AIR);
            helper.setBlock(new BlockPos(4 + dx, 2, 4), Blocks.AIR);
            helper.setBlock(new BlockPos(4 + dx, 4, 4), Blocks.AIR);
        }

        BlockState desiredButton = Blocks.BIRCH_BUTTON.defaultBlockState()
                .setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.ATTACH_FACE,
                        net.minecraft.world.level.block.state.properties.AttachFace.WALL)
                .setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.HORIZONTAL_FACING,
                        net.minecraft.core.Direction.SOUTH);
        BlockState desiredSign = Blocks.CHERRY_WALL_SIGN.defaultBlockState()
                .setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.HORIZONTAL_FACING,
                        net.minecraft.core.Direction.EAST);
        BlockState desiredLantern = Blocks.LANTERN.defaultBlockState()
                .setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.HANGING, true);

        BlockState[][][] states = new BlockState[3][1][1];
        states[0][0][0] = desiredButton;
        states[1][0][0] = desiredSign;
        states[2][0][0] = desiredLantern;
        SimpleSchematic schematic = new SimpleSchematic(3, 1, 1, states);
        var bill = io.github.amcp.build.BuildAnalyzer.analyze(schematic);
        BuildPlan plan = new BuildPlan("floating-attached-test", origin, schematic, bill,
                List.of(BuildPlan.Stage.LAYERS, BuildPlan.Stage.LIGHT, BuildPlan.Stage.VERIFY));

        Vec3 spawn = helper.absoluteVec(new Vec3(3.5, 2.0, 6.5));
        ServerPlayer[] bot = {null};
        CharacterRuntime[] runtime = {null};
        PuppetDriver[] driver = {null};
        io.github.amcp.build.BuildSession[] session = {null};

        boolean created = FakePlayer.createFake(server, "AMCPFloatBuild", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    fake.getInventory().clearContent();
                    fake.getInventory().setItem(0, new ItemStack(Items.BIRCH_BUTTON, 1));
                    fake.getInventory().setItem(1, new ItemStack(Items.CHERRY_SIGN, 1));
                    fake.getInventory().setItem(2, new ItemStack(Items.LANTERN, 1));
                    runtime[0] = AMCP.REGISTRY.bind(fake, "AMCPFloatBuild", true);
                    driver[0] = runtime[0].driver();
                    driver[0].allowWork(true);
                    session[0] = new io.github.amcp.build.BuildSession(plan, driver[0].baritone().getBuilderProcess(),
                            level, bot[0], driver[0], null, null, "floating-attached-test", "floating-attached-test");
                });
        helper.assertTrue(created && bot[0] != null, "floating build fake player must be created");

        io.github.amcp.build.BuildResult[] done = {null};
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
            var res = session[0].tick();
            if (res != null && res.status() != io.github.amcp.build.BuildResult.Status.RUNNING) {
                done[0] = res;
            }
        });

        helper.succeedWhen(() -> {
            if (done[0] == null) {
                String dbg = driver[0] != null ? driver[0].pathingDebug() : "no-driver";
                helper.fail("waiting for floating attached build " + dbg);
                return;
            }
            helper.assertTrue(done[0].status() == io.github.amcp.build.BuildResult.Status.SUCCEEDED,
                    "expected floating attached build SUCCEEDED, got " + done[0]);
            BlockState actualButton = level.getBlockState(origin);
            BlockState actualSign = level.getBlockState(origin.east());
            BlockState actualLantern = level.getBlockState(origin.east(2));
            helper.assertTrue(actualButton.is(Blocks.BIRCH_BUTTON)
                            && actualButton.getValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.ATTACH_FACE)
                            == net.minecraft.world.level.block.state.properties.AttachFace.WALL
                            && actualButton.getValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.HORIZONTAL_FACING)
                            == net.minecraft.core.Direction.SOUTH,
                    "expected floating wall button facing SOUTH, got " + actualButton);
            helper.assertTrue(actualSign.is(Blocks.CHERRY_WALL_SIGN)
                            && actualSign.getValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.HORIZONTAL_FACING)
                            == net.minecraft.core.Direction.EAST,
                    "expected floating cherry_wall_sign facing EAST, got " + actualSign);
            helper.assertTrue(actualLantern.is(Blocks.LANTERN)
                            && actualLantern.getValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.HANGING),
                    "expected floating hanging lantern, got " + actualLantern);
            AMCP.REGISTRY.remove(bot[0].getUUID());
            runtime[0].dispose();
            MemoryService.closeAll();
        });
    }

    @GameTest(template = "platform", timeoutTicks = 240, batch = "amcp_build_auto_restock")
    public static void buildSessionAutoRestocksNextLayerFromNearbyChest(GameTestHelper helper) {
        var level = helper.getLevel();
        var server = level.getServer();
        BlockPos origin = helper.absolutePos(new BlockPos(4, 2, 4));
        helper.setBlock(new BlockPos(4, 2, 4), Blocks.AIR);
        helper.setBlock(new BlockPos(4, 3, 4), Blocks.AIR);

        BlockPos chestRel = new BlockPos(2, 2, 6);
        helper.setBlock(chestRel, Blocks.CHEST);
        BlockPos chestAbs = helper.absolutePos(chestRel);
        helper.assertTrue(level.getBlockEntity(chestAbs) instanceof net.minecraft.world.level.block.entity.ChestBlockEntity,
                "restock chest entity missing at " + chestAbs);
        var chest = (net.minecraft.world.level.block.entity.ChestBlockEntity) level.getBlockEntity(chestAbs);
        chest.setItem(0, new ItemStack(Items.COBBLESTONE, 4));

        BlockState[][][] states = new BlockState[1][1][2];
        states[0][0][0] = Blocks.OAK_PLANKS.defaultBlockState();
        states[0][0][1] = Blocks.COBBLESTONE.defaultBlockState();
        SimpleSchematic schematic = new SimpleSchematic(1, 2, 1, states);
        var bill = io.github.amcp.build.BuildAnalyzer.analyze(schematic);
        BuildPlan plan = new BuildPlan("auto-restock-test", origin, schematic, bill,
                List.of(BuildPlan.Stage.LAYERS, BuildPlan.Stage.VERIFY));

        Vec3 spawn = helper.absoluteVec(new Vec3(3.5, 2.0, 6.5));
        ServerPlayer[] bot = {null};
        CharacterRuntime[] runtime = {null};
        PuppetDriver[] driver = {null};
        io.github.amcp.build.BuildSession[] session = {null};

        boolean created = FakePlayer.createFake(server, "AMCPAutoRestock", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    fake.getInventory().clearContent();
                    fake.getInventory().setItem(0, new ItemStack(Items.OAK_PLANKS, 1));
                    runtime[0] = AMCP.REGISTRY.bind(fake, "AMCPAutoRestock", true);
                    driver[0] = runtime[0].driver();
                    driver[0].allowWork(true);
                    session[0] = new io.github.amcp.build.BuildSession(plan, driver[0].baritone().getBuilderProcess(),
                            level, bot[0], driver[0], null, null, "auto-restock-test", "auto-restock-test");
                });
        helper.assertTrue(created && bot[0] != null, "auto-restock fake player must be created");

        io.github.amcp.build.BuildResult[] pausedDeficit = {null};
        io.github.amcp.build.BuildResult[] done = {null};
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
            var res = session[0].tick();
            if (res != null && res.status() != io.github.amcp.build.BuildResult.Status.RUNNING) {
                if (pausedDeficit[0] == null) {
                    helper.assertTrue(res.status() == io.github.amcp.build.BuildResult.Status.PARTIAL,
                            "expected BuildSession to pause PARTIAL without auto-raiding nearby chest, got " + res);
                    helper.assertTrue(res.reason() != null && res.reason().startsWith("NEED_NEXT_BATCH_MATERIALS"),
                            "expected NEED_NEXT_BATCH_MATERIALS deficit, got " + res);
                    helper.assertTrue(res.missingMaterials().containsKey("minecraft:cobblestone"),
                            "missingMaterials must report cobblestone, got " + res.missingMaterials());
                    helper.assertTrue(chest.getItem(0).getCount() == 4,
                            "BuildSession must not silently raid nearby chest: count=" + chest.getItem(0).getCount());
                    helper.assertTrue(level.getBlockState(origin).is(Blocks.OAK_PLANKS),
                            "expected oak_planks placed at layer 0 before pausing, got " + level.getBlockState(origin));
                    pausedDeficit[0] = res;
                    // Simulate explicit Mind restock before resuming.
                    chest.removeItem(0, 1);
                    bot[0].getInventory().add(new ItemStack(Items.COBBLESTONE, 1));
                    session[0].restoreSettings();
                    session[0] = new io.github.amcp.build.BuildSession(plan, driver[0].baritone().getBuilderProcess(),
                            level, bot[0], driver[0], null, null, "auto-restock-test", "auto-restock-test");
                } else {
                    done[0] = res;
                }
            }
        });

        helper.succeedWhen(() -> {
            if (done[0] == null) {
                String dbg = driver[0] != null ? driver[0].pathingDebug() : "no-driver";
                helper.fail("waiting for resumed build after explicit restock " + dbg);
                return;
            }
            helper.assertTrue(pausedDeficit[0] != null, "expected initial PARTIAL deficit pause");
            helper.assertTrue(done[0].status() == io.github.amcp.build.BuildResult.Status.SUCCEEDED,
                    "expected resumed build SUCCEEDED, got " + done[0]);
            helper.assertTrue(level.getBlockState(origin).is(Blocks.OAK_PLANKS),
                    "expected oak_planks at layer 0, got " + level.getBlockState(origin));
            helper.assertTrue(level.getBlockState(origin.above()).is(Blocks.COBBLESTONE),
                    "expected cobblestone at layer 1, got " + level.getBlockState(origin.above()));
            AMCP.REGISTRY.remove(bot[0].getUUID());
            runtime[0].dispose();
            MemoryService.closeAll();
        });
    }

    @GameTest(template = "platform", timeoutTicks = 80, batch = "amcp_stonecut_no_npe")
    public static void stonecutTaskWithoutNearbyStonecutterFailsCleanlyWithoutNpe(GameTestHelper helper) {
        var level = helper.getLevel();
        var server = level.getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(3.5, 2.0, 3.5));
        ServerPlayer[] bot = {null};
        CharacterRuntime[] runtime = {null};
        PuppetDriver[] driver = {null};
        com.player2.playerengine.tasks.container.StonecutTask[] task = {null};

        boolean created = FakePlayer.createFake(server, "AMCPStonecutGuard", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    fake.getInventory().clearContent();
                    fake.getInventory().setItem(0, new ItemStack(Items.STONE_BRICKS, 4));
                    runtime[0] = AMCP.REGISTRY.bind(fake, "AMCPStonecutGuard", true);
                    driver[0] = runtime[0].driver();
                    driver[0].allowWork(true);
                    task[0] = new com.player2.playerengine.tasks.container.StonecutTask(
                            Items.STONE_BRICK_SLAB, 2);
                    driver[0].controller().getUserTaskChain().runTaskReplacing(
                            driver[0].controller(), task[0], () -> {});
                });
        helper.assertTrue(created && bot[0] != null, "stonecut guard fake player must be created");

        int[] ticks = {0};
        helper.onEachTick(() -> {
            if (driver[0] == null || bot[0] == null || task[0] == null || task[0].stopped() || task[0].isFinished()) return;
            ticks[0]++;
            bot[0].gameMode.tick();
            driver[0].tickMining();
            driver[0].controller().serverTick();
            driver[0].applyInputs();
        });

        helper.succeedWhen(() -> {
            helper.assertTrue(task[0] != null && (task[0].stopped() || task[0].isFinished()),
                    "stonecut task should finish cleanly within ticks, elapsed=" + ticks[0]);
            helper.assertTrue(ticks[0] <= 20,
                    "stonecut task took too many ticks without stonecutter: " + ticks[0]);
            String reason = task[0].getAggregatedFailureReason().orElse(null);
            helper.assertTrue(reason != null && reason.contains("no_stonecutter_available"),
                    "expected no_stonecutter_available failure reason, got " + reason);
            AMCP.REGISTRY.remove(bot[0].getUUID());
            runtime[0].dispose();
            MemoryService.closeAll();
        });
    }

    /** A MINE actuator that keeps running, so the safety cancel has something to stop. */
    private static final class StubMine implements Actuator {
        @Override
        public Intent.Kind kind() {
            return Intent.Kind.MINE;
        }

        @Override
        public void start(Intent intent) {
        }

        @Override
        public Status tick() {
            return Status.RUNNING;
        }

        @Override
        public void stop(String reason) {
        }

        @Override
        public IntentResult evaluate(Intent intent) {
            return IntentResult.unknown(intent, "stub");
        }
    }
}
