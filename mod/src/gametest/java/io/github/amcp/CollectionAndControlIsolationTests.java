package io.github.amcp;

import com.player2.playerengine.automaton.api.BaritoneAPI;
import com.player2.playerengine.automaton.api.utils.BetterBlockPos;
import com.player2.playerengine.automaton.pathing.movement.MovementHelper;
import com.player2.playerengine.eventbus.EventBus;
import com.player2.playerengine.eventbus.events.EntitySwungEvent;
import com.player2.playerengine.eventbus.events.PlayerDamageEvent;
import com.player2.playerengine.tasks.movement.IdleTask;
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

/**
 * Regressions for single-owner TaskRunner isolation, Baritone/Retreat powder-snow
 * avoidance, fail-fast MineActuator watchdogs, read-only space precheck, and
 * clean timeout cancellation without zombie MINE intents.
 */
@GameTestHolder(AMCP.MODID)
@PrefixGameTestTemplate(false)
public final class CollectionAndControlIsolationTests {

    @GameTest(template = "platform", timeoutTicks = 120, batch = "amcp_ctrl_chain_isolation")
    public static void amcpControllerIsolatesChainsAndStaticCombatState(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        ServerPlayer[] a = {null};
        ServerPlayer[] b = {null};
        Vec3 spawnA = helper.absoluteVec(new Vec3(1.5, 2.0, 2.5));
        Vec3 spawnB = helper.absoluteVec(new Vec3(3.5, 2.0, 2.5));

        helper.assertTrue(FakePlayer.createFake(server, "AMCPIsoChainA", spawnA, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> a[0] = fake), "bot A not created");
        helper.assertTrue(FakePlayer.createFake(server, "AMCPIsoChainB", spawnB, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> b[0] = fake), "bot B not created");

        helper.runAfterDelay(4, () -> {
            CharacterRuntime rtA = new CharacterRuntime(a[0], "AMCPIsoChainA", "A", false);
            CharacterRuntime rtB = new CharacterRuntime(b[0], "AMCPIsoChainB", "B", false);
            try {
                var ctrlA = rtA.controller();
                var ctrlB = rtB.controller();
                helper.assertTrue(ctrlA != null && ctrlB != null, "controllers missing");
                helper.assertTrue(ctrlA.isAmcpManaged() && ctrlB.isAmcpManaged(),
                        "expected amcpManaged flag on AMCP controllers");

                a[0].getInventory().clearContent();
                a[0].getInventory().add(new ItemStack(Items.BREAD, 4));
                b[0].getInventory().clearContent();
                a[0].setHealth(20.0f);
                b[0].setHealth(20.0f);

                rtA.tick(1L);
                rtB.tick(1L);

                helper.assertTrue(ctrlA.getShouldDefendFromHostiles(),
                        "MobDefenseChain must be suppressed (shouldDefendFromHostiles=true) in NORMAL");
                helper.assertTrue(ctrlB.getShouldDefendFromHostiles(),
                        "MobDefenseChain must be suppressed for B in NORMAL");
                helper.assertFalse(ctrlA.getFoodChain().isActive(),
                        "legacy FoodChain must be inactive on AMCP controller A");
                helper.assertFalse(ctrlB.getFoodChain().isActive(),
                        "legacy FoodChain must be inactive on AMCP controller B");
                helper.assertFalse(ctrlA.getFoodChain().needsToEat(),
                        "legacy FoodChain.needsToEat() must be false on AMCP controller");
                helper.assertTrue(ctrlA.getFoodChain().getPriority() == Float.NEGATIVE_INFINITY,
                        "FoodChain priority must stay -Infinity on AMCP controller");

                // Freeze damage without an attacking entity near another swinging player must NOT
                // trigger legacy PlayerDefenseChain or steal UserTaskChain ownership.
                ctrlA.getUserTaskChain().runTaskReplacing(ctrlA, new IdleTask(), () -> { });
                ctrlA.getTaskRunner().enable();
                rtA.tick(2L);

                EventBus.publish(new EntitySwungEvent(b[0]));
                EventBus.publish(new PlayerDamageEvent(a[0], level.damageSources().freeze(), 1.0f));
                rtA.tick(3L);

                var currentChain = ctrlA.getTaskRunner().getCurrentTaskChain();
                helper.assertTrue(currentChain == null || "User Tasks".equals(currentChain.getName()),
                        "freeze damage must not switch to Player Defense or Unstuck Chain, got "
                                + (currentChain == null ? "null" : currentChain.getName()));
                helper.succeed();
            } finally {
                rtA.dispose();
                rtB.dispose();
            }
        });
    }

    @GameTest(template = "platform", timeoutTicks = 120, batch = "amcp_powder_snow_safety")
    public static void powderSnowAvoidedByPathingAndTriggersFreezingSafetyEscape(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(1.5, 2.0, 2.5));
        BlockPos snowRel = new BlockPos(3, 2, 2);
        BlockPos snowPos = helper.absolutePos(snowRel);
        helper.setBlock(new BlockPos(3, 1, 2), Blocks.STONE);
        helper.setBlock(snowRel, Blocks.POWDER_SNOW);
        helper.setBlock(snowRel.above(), Blocks.AIR);

        ServerPlayer[] bot = {null};
        helper.assertTrue(FakePlayer.createFake(server, "AMCPPowderSafety", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake), "powder bot not created");

        helper.runAfterDelay(4, () -> {
            AMCP.REGISTRY.bind(bot[0], ServerHooks.BOT_NAME, true);
            try {
                CharacterRuntime rt = AMCP.REGISTRY.primary();
                var ctx = BaritoneAPI.getProvider().getBaritone(bot[0]).getEntityContext();
                helper.assertTrue(MovementHelper.avoidWalkingInto(Blocks.POWDER_SNOW.defaultBlockState()),
                        "MovementHelper.avoidWalkingInto must reject POWDER_SNOW");
                helper.assertFalse(MovementHelper.canWalkThrough(ctx, BetterBlockPos.from(snowPos)),
                        "MovementHelper.canWalkThrough must block walking through POWDER_SNOW");
                helper.assertFalse(MovementHelper.canWalkOn(ctx, snowPos),
                        "MovementHelper.canWalkOn must reject standing on POWDER_SNOW");
                helper.assertFalse(RetreatPlanner.safeStand(level, snowPos.above()),
                        "RetreatPlanner.safeStand must reject cells supported by POWDER_SNOW");

                // Simulate freezing inside powder snow and verify SafetyGovernor transitions to FREEZING.
                bot[0].teleportTo(snowPos.getX() + 0.5, snowPos.getY(), snowPos.getZ() + 0.5);
                bot[0].setDeltaMovement(Vec3.ZERO);
                bot[0].setIsInPowderSnow(true);
                bot[0].setTicksFrozen(80);
                rt.tick(1L);

                helper.assertTrue(rt.safety().state() == SafetyGovernor.State.DANGER,
                        "freezing in powder snow must enter DANGER, got " + rt.safety().state());
                helper.assertTrue("FREEZING".equals(rt.safety().reason()),
                        "expected danger reason FREEZING, got " + rt.safety().reason());
                rt.stopAll();
                helper.succeed();
            } finally {
                AMCP.REGISTRY.remove(bot[0].getUUID());
            }
        });
    }

    @GameTest(template = "platform", timeoutTicks = 220, batch = "amcp_mine_fail_fast_and_ro_space")
    public static void mineActuatorFailsFastInPowderSnowAndContainerPrecheckIsPureReadOnly(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(1.5, 2.0, 2.5));
        BlockPos botFeet = helper.absolutePos(new BlockPos(1, 2, 2));
        BlockPos chestPos = helper.absolutePos(new BlockPos(7, 2, 2));
        BlockPos logPos = helper.absolutePos(new BlockPos(4, 2, 4));

        for (int x = 0; x <= 8; x++) {
            for (int z = 0; z <= 5; z++) {
                helper.setBlock(new BlockPos(x, 1, z), Blocks.STONE);
                helper.setBlock(new BlockPos(x, 2, z), Blocks.AIR);
                helper.setBlock(new BlockPos(x, 3, z), Blocks.AIR);
            }
        }
        level.setBlockAndUpdate(chestPos, Blocks.CHEST.defaultBlockState());
        level.setBlockAndUpdate(logPos, Blocks.OAK_LOG.defaultBlockState());
        level.setBlockAndUpdate(logPos.above(), Blocks.OAK_LOG.defaultBlockState());

        ServerPlayer[] bot = {null};
        helper.assertTrue(FakePlayer.createFake(server, "AMCPMineWatchdog", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake), "watchdog bot not created");

        boolean[] startedCollect = {false};
        boolean[] finishedVerified = {false};
        int[] tickCounter = {0};

        helper.runAfterDelay(4, () -> {
            AMCP.REGISTRY.bind(bot[0], ServerHooks.BOT_NAME, true);
            CharacterRuntime rt = AMCP.REGISTRY.primary();

            // 1. Pure read-only inventory space precheck: full bag near a distant chest must NOT move or mutate.
            bot[0].getInventory().clearContent();
            for (int s = 0; s < bot[0].getInventory().items.size(); s++) {
                bot[0].getInventory().setItem(s, new ItemStack(Items.DIRT, 64));
            }
            Vec3 beforePos = bot[0].position();
            String blocker = rt.ensureInventorySpaceForCollection("oak_log");
            helper.assertTrue(blocker != null && blocker.startsWith("INVENTORY_FULL"),
                    "full inventory precheck must return INVENTORY_FULL immediately, got " + blocker);
            helper.assertTrue(rt.arbiter().active() == null,
                    "read-only precheck must NEVER submit a background MOVE intent");
            helper.assertTrue(bot[0].position().distanceToSqr(beforePos) < 1.0e-4,
                    "read-only precheck must NOT move the bot");

            // 2. Trap bot inside powder snow while collecting oak_log and assert fast abort (~80 ticks).
            bot[0].getInventory().clearContent();
            level.setBlockAndUpdate(botFeet, Blocks.POWDER_SNOW.defaultBlockState());
            bot[0].teleportTo(botFeet.getX() + 0.5, botFeet.getY(), botFeet.getZ() + 0.5);
            bot[0].setIsInPowderSnow(true);
            bot[0].setTicksFrozen(0);
            var accepted = rt.collect("oak_log", 4);
            helper.assertTrue(accepted.isAccepted(), "collect should be accepted: " + accepted);
            startedCollect[0] = true;
        });

        helper.onEachTick(() -> {
            if (!startedCollect[0] || finishedVerified[0] || bot[0] == null) return;
            CharacterRuntime rt = AMCP.REGISTRY.primary();
            if (rt == null) return;
            // Hold ticksFrozen at 0 so SafetyGovernor stays NORMAL while MineActuator detects powder snow.
            bot[0].teleportTo(botFeet.getX() + 0.5, botFeet.getY(), botFeet.getZ() + 0.5);
            bot[0].setDeltaMovement(Vec3.ZERO);
            bot[0].setIsInPowderSnow(true);
            bot[0].setTicksFrozen(0);
            AMCP.REGISTRY.tickServer();
            tickCounter[0]++;
        });

        helper.succeedWhen(() -> {
            if (!startedCollect[0]) {
                helper.fail("waiting for collect start");
                return;
            }
            CharacterRuntime rt = AMCP.REGISTRY.primary();
            if (rt == null) {
                helper.fail("runtime missing");
                return;
            }
            IntentResult last = rt.lastIntentResult();
            boolean done = rt.arbiter().active() == null && last != null
                    && last.status() == IntentResult.Status.PARTIAL
                    && last.reason() != null
                    && last.reason().contains("STUCK_IN_POWDER_SNOW");
            helper.assertTrue(done,
                    "expected fail-fast STUCK_IN_POWDER_SNOW PARTIAL within ~90 ticks (ticks="
                            + tickCounter[0] + ", active=" + rt.arbiter().active() + ", last=" + last + ")");
            helper.assertFalse(rt.controller().getTaskRunner().isActive(),
                    "TaskRunner must be disabled once MineActuator terminates cleanly");
            finishedVerified[0] = true;
            rt.stopAll();
            AMCP.REGISTRY.remove(bot[0].getUUID());
        });
    }

    @GameTest(template = "platform", timeoutTicks = 120, batch = "amcp_no_zombie_collect")
    public static void collectTimeoutCancelsIntentCleanlyWithoutZombieLeak(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(2.5, 2.0, 2.5));
        BlockPos logPos = helper.absolutePos(new BlockPos(4, 2, 2));
        level.setBlockAndUpdate(logPos, Blocks.OAK_LOG.defaultBlockState());

        ServerPlayer[] bot = {null};
        helper.assertTrue(FakePlayer.createFake(server, "AMCPNoZombieCollect", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake), "zombie test bot not created");

        helper.runAfterDelay(4, () -> {
            AMCP.REGISTRY.bind(bot[0], ServerHooks.BOT_NAME, true);
            CharacterRuntime rt = AMCP.REGISTRY.primary();
            try {
                var collectAccepted = rt.collect("oak_log", 8);
                helper.assertTrue(collectAccepted.isAccepted(), "collect intent must be accepted");
                rt.tick(1L);
                helper.assertTrue(rt.arbiter().isActive(collectAccepted.intentId()),
                        "collect intent must be active before timeout cancellation");

                // Simulate timeout cancellation path from ActionTools.collect
                rt.cancelIntentIfActive(collectAccepted.intentId(), "collect_timeout");
                helper.assertTrue(rt.arbiter().active() == null,
                        "canceled collect must clear arbiter active intent");
                helper.assertFalse(rt.controller().getTaskRunner().isActive(),
                        "canceled collect must disable TaskRunner");
                helper.assertFalse(rt.controller().getUserTaskChain().hasActiveNonIdleUserTask(),
                        "canceled collect must leave no active user task");

                var moveNext = rt.goTo(logPos.getX(), logPos.getY(), logPos.getZ());
                helper.assertTrue(moveNext.isAccepted(),
                        "subsequent goto must be accepted without zombie LOWER_PRIORITY active=MINE, got "
                                + moveNext);

                rt.stopAll();
                helper.succeed();
            } finally {
                AMCP.REGISTRY.remove(bot[0].getUUID());
            }
        });
    }

    @GameTest(template = "platform", timeoutTicks = 120, batch = "amcp_strict_priority_hierarchy")
    public static void strictSurvivalPriorityHierarchyAndStatusReminder(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(2.5, 2.0, 2.5));
        BlockPos botFeet = BlockPos.containing(spawn);
        ServerPlayer[] bot = {null};
        helper.assertTrue(FakePlayer.createFake(server, "AMCPPriorityBot", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake), "priority bot not created");

        helper.runAfterDelay(4, () -> {
            AMCP.REGISTRY.bind(bot[0], ServerHooks.BOT_NAME, true);
            CharacterRuntime rt = AMCP.REGISTRY.primary();
            try {
                // 1. P4 without food: keeps movement/work allowed AND emits LOW_STATUS reminder with HP + food.
                bot[0].getInventory().clearContent();
                bot[0].setHealth(8.0f);
                bot[0].getFoodData().setFoodLevel(6);
                rt.tick(1L);
                helper.assertTrue(rt.safety().accepts(Intent.autonomous(
                                Intent.Kind.MINE, "mind.collect", java.util.Map.of("item", "oak_log"), "test", Long.MAX_VALUE)),
                        "low HP/food without hazard must NOT block movement or work");
                boolean reminded = rt.journal().recent(16).stream()
                        .anyMatch(e -> e.detail().contains("LOW_STATUS") && e.detail().contains("hp=8.0") && e.detail().contains("food=6"));
                helper.assertTrue(reminded, "expected LOW_STATUS journal reminder with exact HP & food when no food held");

                // 2. P4 with food in backpack: starts eating immediately.
                bot[0].getInventory().setItem(0, new ItemStack(Items.BREAD, 4));
                rt.tick(2L);
                helper.assertTrue(bot[0].isUsingItem() && bot[0].getUseItem().is(Items.BREAD),
                        "expected bot to eat backpack food when hurt/hungry without threats");
                bot[0].stopUsingItem();

                // 3. P2 Low oxygen (< 4 bubbles = airSupply < 120) preempts P3 hostiles & eating -> DROWNING.
                bot[0].setHealth(20.0f);
                bot[0].getFoodData().setFoodLevel(20);
                level.setBlockAndUpdate(botFeet, Blocks.WATER.defaultBlockState());
                level.setBlockAndUpdate(botFeet.above(), Blocks.WATER.defaultBlockState());
                bot[0].teleportTo(botFeet.getX() + 0.5, botFeet.getY(), botFeet.getZ() + 0.5);
                bot[0].setAirSupply(90);
                helper.spawnWithNoFreeWill(net.minecraft.world.entity.EntityType.ZOMBIE, new Vec3(4.0, 2.0, 2.5));
                rt.tick(3L);
                helper.assertTrue(rt.safety().state() == SafetyGovernor.State.DANGER
                                && "DROWNING".equals(rt.safety().reason()),
                        "low oxygen (<4 bubbles) must trigger DANGER(DROWNING) over hostiles/eating, got "
                                + rt.safety().state() + "/" + rt.safety().reason());

                // 4. P1 2nd-block powder snow burial outranks P2 DROWNING -> FREEZING.
                level.setBlockAndUpdate(botFeet, Blocks.AIR.defaultBlockState());
                level.setBlockAndUpdate(botFeet.above(), Blocks.POWDER_SNOW.defaultBlockState());
                bot[0].setTicksFrozen(0);
                rt.tick(4L);
                helper.assertTrue("FREEZING".equals(rt.safety().reason()),
                        "2nd/head-block POWDER_SNOW burial must outrank DROWNING, got " + rt.safety().reason());

                // 5. P1 2nd-block sand burial outranks P2 DROWNING -> SUFFOCATING.
                level.setBlockAndUpdate(botFeet.above(), Blocks.SAND.defaultBlockState());
                rt.tick(5L);
                helper.assertTrue("SUFFOCATING".equals(rt.safety().reason()),
                        "2nd/head-block SAND burial must outrank DROWNING, got " + rt.safety().reason());

                level.setBlockAndUpdate(botFeet.above(), Blocks.AIR.defaultBlockState());
                bot[0].setAirSupply(bot[0].getMaxAirSupply());
                rt.stopAll();
                helper.succeed();
            } finally {
                AMCP.REGISTRY.remove(bot[0].getUUID());
            }
        });
    }

    @GameTest(template = "platform", timeoutTicks = 120, batch = "amcp_drop_loop_and_tree_score")
    public static void dropItemIgnoredAndTallTreePrefersReachableTrunk(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(2.5, 2.0, 2.5));
        BlockPos botFeet = BlockPos.containing(spawn);
        BlockPos canopyLog = botFeet.above(6);
        BlockPos groundTrunk = botFeet.offset(3, 1, 0);
        level.setBlockAndUpdate(canopyLog, Blocks.SPRUCE_LOG.defaultBlockState());
        level.setBlockAndUpdate(groundTrunk, Blocks.SPRUCE_LOG.defaultBlockState());

        ServerPlayer[] bot = {null};
        helper.assertTrue(FakePlayer.createFake(server, "AMCPDropTreeBot", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake), "drop/tree bot not created");

        helper.runAfterDelay(4, () -> {
            AMCP.REGISTRY.bind(bot[0], ServerHooks.BOT_NAME, true);
            CharacterRuntime rt = AMCP.REGISTRY.primary();
            try {
                // 1. Intentional drop must not be immediately re-targeted by ambient drop sweep.
                bot[0].getInventory().clearContent();
                bot[0].getInventory().setItem(0, new ItemStack(Items.DIRT, 8));
                var droppedRes = rt.dropItems("dirt", 4);
                helper.assertTrue(droppedRes.isAccepted(), "dropItems must execute cleanly");
                rt.tick(1L);
                var nearbyDrops = level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class,
                        bot[0].getBoundingBox().inflate(6.0));
                helper.assertFalse(nearbyDrops.isEmpty(), "dropped item entity must spawn in world");
                for (var dropEntity : nearbyDrops) {
                    helper.assertFalse(InventoryPolicy.shouldCollectDrop(bot[0], dropEntity),
                            "shouldCollectDrop must skip bot's own dropped dirt");
                }

                // 2. mind.collect supersedes java.drops without LOWER_PRIORITY rejection.
                var ambient = rt.submit(Intent.command(Intent.Kind.MINE, "java.drops", 15,
                        java.util.Map.of("radius", 8), "drops within 8 blocks collected", Long.MAX_VALUE));
                helper.assertTrue(ambient.isAccepted(), "ambient java.drops should be accepted when idle");
                var collect = rt.collect("spruce_log", 4);
                helper.assertTrue(collect.isAccepted(),
                        "mind.collect must supersede java.drops cleanly, got " + collect);

                // 3. Tree scanner prefers ground-reachable trunk (dy=+1, distSq=10) over sky canopy (dy=+6, distSq=36 or closer).
                rt.controller().getBlockScanner().addBlock(Blocks.SPRUCE_LOG, canopyLog);
                rt.controller().getBlockScanner().addBlock(Blocks.SPRUCE_LOG, groundTrunk);
                var chosen = com.player2.playerengine.tasks.resources.MineAndCollectTask.MineOrCollectTask
                        .getClosestBlock(rt.controller(), bot[0].position(), Blocks.SPRUCE_LOG);
                helper.assertTrue(chosen.getB().isPresent() && groundTrunk.equals(chosen.getB().get()),
                        "expected reachable trunk log " + groundTrunk + ", got " + chosen.getB());

                // 4. Knee-high snow drifts (layers=4) are walkable without digging walls.
                BlockPos snowPos = botFeet.offset(1, 0, 0);
                level.setBlockAndUpdate(snowPos, Blocks.SNOW.defaultBlockState()
                        .setValue(net.minecraft.world.level.block.SnowLayerBlock.LAYERS, 4));
                var bsi = new com.player2.playerengine.automaton.utils.BlockStateInterface(level);
                helper.assertTrue(MovementHelper.canWalkThrough(bsi, snowPos.getX(), snowPos.getY(), snowPos.getZ(),
                                BaritoneAPI.getProvider().getBaritone(bot[0]).settings()),
                        "4-layer snow drift should remain walkable step-height without wall treatment");

                rt.stopAll();
                helper.succeed();
            } finally {
                AMCP.REGISTRY.remove(bot[0].getUUID());
            }
        });
    }
}
