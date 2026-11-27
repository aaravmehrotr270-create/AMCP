package io.github.amcp;

import com.player2.playerengine.tasks.movement.IdleTask;
import dev.anvilcraft.rg.sd.entity.FakePlayer;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.Map;

/** P1 contract tests: one owner, explicit preemption, Java-owned danger takeover. */
@GameTestHolder(AMCP.MODID)
@PrefixGameTestTemplate(false)
public final class IntentSafetyTests {
    @GameTest(template = "platform", timeoutTicks = 100, batch = "amcp_engine_single_tick")
    public static void runtimeAdvancesBodyEngineExactlyOnce(GameTestHelper helper) {
        var level = helper.getLevel();
        ServerPlayer[] body = {null};
        helper.assertTrue(FakePlayer.createFake(level.getServer(), "AMCPSingleTick",
                helper.absoluteVec(new Vec3(2.5, 2.0, 2.5)), Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> body[0] = fake), "single-tick body not accepted");
        helper.runAfterDelay(5, () -> {
            helper.assertTrue(body[0] != null && body[0].isAlive(), "single-tick body did not spawn");
            AMCP.REGISTRY.bind(body[0], ServerHooks.BOT_NAME, true);
            helper.assertTrue(AMCP.REGISTRY.primary().controller() != null, "production controller is absent");
            int[] engineTicks = {0};
            AMCP.REGISTRY.primary().driver().baritone().getGameEventHandler().registerEventListener(
                    new com.player2.playerengine.automaton.api.event.listener.AbstractGameEventListener() {
                        @Override
                        public void onTickServer() {
                            engineTicks[0]++;
                        }
                    });
            AMCP.REGISTRY.tickServer();
            helper.assertTrue(engineTicks[0] == 1,
                    "one runtime tick advanced the engine " + engineTicks[0] + " times");
            helper.assertTrue(AMCP.REGISTRY.primary().bot() == body[0] && body[0].isAlive(),
                    "runtime lost its real body");
            boolean[] failedTask = {false};
            var controller = AMCP.REGISTRY.primary().controller();
            controller.getTaskRunner().enable();
            controller.getUserTaskChain().runTaskReplacing(controller, new IdleTask() {
                @Override
                protected com.player2.playerengine.tasks.base.Task onTick() {
                    failedTask[0] = true;
                    throw new IllegalStateException("single-tick regression fixture");
                }
            }, () -> { });
            engineTicks[0] = 0;
            AMCP.REGISTRY.tickServer();
            helper.assertTrue(failedTask[0], "failing task fixture did not execute");
            helper.assertTrue(engineTicks[0] == 1,
                    "failed controller task left engine ticks=" + engineTicks[0]);
            AMCP.REGISTRY.remove(body[0].getUUID());
            helper.succeed();
        });
    }

    @GameTest(template = "platform", timeoutTicks = 240, batch = "amcp_intent_priority")
    public static void arbiterEnforcesPriorityAndPreemption(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(2.5, 2.0, 2.5));
        String name = "AMCPArbiter";
        ServerPlayer[] bound = {null};
        boolean accepted = FakePlayer.createFake(server, name, spawn, Vec2.ZERO,
                helper.getLevel(), GameType.SURVIVAL, false, fake -> {
                    bound[0] = fake;
                    AMCP.REGISTRY.bind(fake, ServerHooks.BOT_NAME, true);
                    Intent autonomous = Intent.autonomous(Intent.Kind.MINE, "test.autonomous", Map.of(), "test complete", Long.MAX_VALUE);
                    Intent player = Intent.command(Intent.Kind.MOVE, "test.player", 80,
                            Map.of(), "test complete", Long.MAX_VALUE);
                    IntentResult first = AMCP.REGISTRY.primary().submit(autonomous);
                    helper.assertTrue(first.status() == IntentResult.Status.ACCEPTED,
                            "autonomous intent should be accepted: " + first.summary());
                    IntentResult rejected = AMCP.REGISTRY.primary().submit(
                            new Intent(null, Intent.Kind.IDLE, "test.idle", 0, Map.of(), "test complete"));
                    helper.assertTrue(rejected.status() == IntentResult.Status.FAILED,
                            "lower-priority intent stole the body: " + rejected.summary());
                    IntentResult second = AMCP.REGISTRY.primary().submit(player);
                    helper.assertTrue(second.status() == IntentResult.Status.ACCEPTED,
                            "player command should preempt autonomous work: " + second.summary());
                    helper.assertTrue(AMCP.REGISTRY.primary().arbiter().isActive(player.id()),
                            "player command is not the active owner");
                    helper.assertTrue(AMCP.REGISTRY.primary().lastIntentResult() != null
                                    && AMCP.REGISTRY.primary().lastIntentResult().status() == IntentResult.Status.PREEMPTED,
                            "preempted intent result was not recorded");
                });
        helper.assertTrue(accepted, "could not create SiliconeDolls body");
        helper.succeedWhen(() -> {
            ServerPlayer player = server.getPlayerList().getPlayerByName(name);
            helper.assertTrue(player != null, "arbiter body did not join");
            helper.assertTrue(AMCP.REGISTRY.primary().arbiter().active() != null,
                    "arbiter lost its active owner");
            AMCP.REGISTRY.remove(bound[0].getUUID());
        });
    }

    @GameTest(template = "platform", timeoutTicks = 240, batch = "amcp_intent_danger")
    public static void dangerStateTakesOverBody(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(2.5, 2.0, 2.5));
        String name = "AMCPDanger";
        ServerPlayer[] bound = {null};
        boolean accepted = FakePlayer.createFake(server, name, spawn, Vec2.ZERO,
                helper.getLevel(), GameType.SURVIVAL, false, fake -> {
                    bound[0] = fake;
                    AMCP.REGISTRY.bind(fake, ServerHooks.BOT_NAME, true);
                    fake.setHealth(4.0f);
                    Intent work = Intent.autonomous(Intent.Kind.MINE, "test.work", Map.of(), "test complete", Long.MAX_VALUE);
                    IntentResult result = AMCP.REGISTRY.primary().submit(work);
                    helper.assertTrue(result.status() == IntentResult.Status.ACCEPTED,
                            "work intent should be accepted before danger is observed: " + result.summary());
                });
        helper.assertTrue(accepted, "could not create SiliconeDolls danger body");
        // A real threat is what makes low HP dangerous; low HP alone is CAUTION.
        helper.runAfterDelay(2, () -> helper.spawnWithNoFreeWill(EntityType.ZOMBIE,
                new Vec3(2.5, 2.0, 3.5)));
        helper.succeedWhen(() -> {
            ServerPlayer player = server.getPlayerList().getPlayerByName(name);
            helper.assertTrue(player != null, "danger body did not join");
            AMCP.REGISTRY.tickServer();
            helper.assertTrue(AMCP.REGISTRY.primary().safety().state() == SafetyGovernor.State.DANGER,
                    "low health did not enter DANGER: " + AMCP.REGISTRY.primary().safety().state());
            helper.assertTrue(AMCP.REGISTRY.primary().arbiter().active() != null
                            && AMCP.REGISTRY.primary().arbiter().active().kind() == Intent.Kind.SAFETY,
                    "safety intent did not take ownership");
            IntentResult rejected = AMCP.REGISTRY.primary().submit(
                    Intent.autonomous(Intent.Kind.MINE, "test.after-danger", Map.of(), "must be rejected", Long.MAX_VALUE));
            helper.assertTrue(rejected.status() == IntentResult.Status.FAILED,
                    "autonomous work accepted while in DANGER: " + rejected.summary());
            AMCP.REGISTRY.remove(bound[0].getUUID());
        });
    }

    /** Full production path: safety preempts work, then PlayerEngine reflexes act. */
    @GameTest(template = "corridor", timeoutTicks = 400, batch = "amcp_safety_runtime")
    public static void runtimeSafetyPreemptsWorkAndRunsReflexes(GameTestHelper helper) {
        var level = helper.getLevel();
        var server = level.getServer();
        server.setDifficulty(Difficulty.EASY, true);
        Vec3 start = helper.absoluteVec(new Vec3(2.5, 2.0, 10.5));
        String name = "AMCPSafety";
        ServerPlayer[] bound = {null};
        Zombie[] zombie = {null};
        Intent[] work = {null};
        Vec3[] zombieStart = {null};
        boolean[] preempted = {false};
        boolean[] safetyOwned = {false};
        boolean[] reflexActed = {false};

        boolean accepted = FakePlayer.createFake(server, name, start, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bound[0] = fake;
                    fake.getInventory().clearContent();
                    fake.getInventory().setItem(0, new ItemStack(Items.IRON_SWORD));
                    fake.getInventory().selected = 0;
                    // Wounded body (10 < ENGAGE_HP 14): the fight-when-able policy
                    // must still flee, so this stays a DANGER preemption test.
                    fake.setHealth(10.0f);
                    AMCP.REGISTRY.bind(fake, ServerHooks.BOT_NAME, true);
                    work[0] = Intent.command(Intent.Kind.MOVE, "test.runtime.work", 40,
                            Map.of("x", start.x + 40, "y", start.y, "z", start.z + 40, "radius", 0),
                            "at 40 blocks away", Long.MAX_VALUE);
                    IntentResult result = AMCP.REGISTRY.primary().submit(work[0]);
                    helper.assertTrue(result.status() == IntentResult.Status.ACCEPTED,
                            "work intent should be accepted: " + result.summary());
                });
        helper.assertTrue(accepted, "could not create safety runtime body");

        helper.runAfterDelay(2, () -> {
            helper.assertTrue(bound[0] != null, "safety body did not spawn");
            zombie[0] = helper.spawnWithNoFreeWill(EntityType.ZOMBIE,
                    new Vec3(2.5, 2.0, 6.5));
            zombieStart[0] = zombie[0].position();
            zombie[0].setNoAi(true);
            zombie[0].setTarget(bound[0]);
            zombie[0].setAggressive(true);
            zombie[0].setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.LEATHER_HELMET));
            helper.assertTrue(start.distanceTo(zombieStart[0]) < 6.0,
                    "threat was not spawned within danger range: " + zombieStart[0]);
        });

        helper.onEachTick(() -> {
            if (bound[0] == null) return;
            AMCP.REGISTRY.tickServer();
            IntentResult last = AMCP.REGISTRY.primary().lastIntentResult();
            if (work[0] != null && last != null && last.intentId().equals(work[0].id())
                    && last.status() == IntentResult.Status.PREEMPTED) {
                preempted[0] = true;
            }
            Intent active = AMCP.REGISTRY.primary().arbiter().active();
            if (AMCP.REGISTRY.primary().safety().state() == SafetyGovernor.State.DANGER
                    && active != null && active.kind() == Intent.Kind.SAFETY) {
                safetyOwned[0] = true;
            }
            if (zombie[0] != null) {
                boolean damaged = zombie[0].getHealth() < 20.0f;
                boolean separated = bound[0].position().distanceTo(zombie[0].position())
                        > start.distanceTo(zombieStart[0]) + 2.0;
                if (damaged || separated) reflexActed[0] = true;
            }
        });

        helper.succeedWhen(() -> {
            helper.assertTrue(bound[0] != null && zombie[0] != null, "waiting for runtime entities");
            helper.assertTrue(preempted[0], "autonomous work was not preempted by safety");
            helper.assertTrue(safetyOwned[0], "safety intent never owned the body");
            helper.assertTrue(AMCP.REGISTRY.primary().controller() != null
                            && AMCP.REGISTRY.primary().controller().getTaskRunner().isActive(),
                    "reflex task runner was not enabled during danger");
            helper.assertTrue(reflexActed[0],
                    "neither reflex damage nor retreat distance was observed");
            AMCP.LOG.info("[AMCP] safety-runtime-check preempted={} safetyOwned={} reflexActed={}"
                            + " hp={} zombieHp={} gap={}",
                    preempted[0], safetyOwned[0], reflexActed[0], bound[0].getHealth(),
                    zombie[0].getHealth(), bound[0].position().distanceTo(zombie[0].position()));
            AMCP.REGISTRY.remove(bound[0].getUUID());
        });
    }

    /** v14 D5: starting an intent runs one hardStop that clears every executor. */
    @GameTest(template = "platform", timeoutTicks = 200, batch = "amcp_stop_cleanup")
    public static void submittingIntentClearsTaskAndPathing(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(2.5, 2.0, 2.5));
        String name = "AMCPStop";
        ServerPlayer[] bound = {null};
        boolean accepted = FakePlayer.createFake(server, name, spawn, Vec2.ZERO,
                helper.getLevel(), GameType.SURVIVAL, false, fake -> {
                    bound[0] = fake;
                    AMCP.REGISTRY.bind(fake, ServerHooks.BOT_NAME, true);
                    var c = AMCP.REGISTRY.primary().controller();
                    c.getTaskRunner().enable();
                    c.getUserTaskChain().runTaskReplacing(c, new IdleTask(), () -> { });
                    helper.assertTrue(c.getUserTaskChain().hasActiveNonIdleUserTask(),
                            "test task was not installed");
                    IntentResult result = AMCP.REGISTRY.primary().submit(Intent.command(
                            Intent.Kind.MOVE, "test.stop-cleanup", 80, Map.of(), "test",
                            Long.MAX_VALUE));
                    helper.assertTrue(result.isAccepted(), "intent not accepted: " + result.summary());
                    helper.assertTrue(!c.getUserTaskChain().hasActiveNonIdleUserTask(),
                            "hardStop did not clear the user task chain");
                    helper.assertTrue(!AMCP.REGISTRY.primary().driver().baritone().getPathingBehavior().isPathing(),
                            "hardStop did not clear pathing");
                });
        helper.assertTrue(accepted, "could not create stop-cleanup body");
        helper.succeedWhen(() -> {
            helper.assertTrue(bound[0] != null, "stop-cleanup body did not spawn");
            AMCP.LOG.info("[AMCP] stop-cleanup-check task=false pathing=false");
            AMCP.REGISTRY.remove(bound[0].getUUID());
        });
    }

    /**
     * Fight-when-able policy: a healthy armed body does not flee from a single
     * zombie (CAUTION, reflex chain fights), but flees once it is swarmed.
     */
    @GameTest(template = "corridor", timeoutTicks = 100, batch = "amcp_safety_engage")
    public static void healthyArmedBodyEngagesInsteadOfFleeing(GameTestHelper helper) {
        var level = helper.getLevel();
        var server = level.getServer();
        server.setDifficulty(Difficulty.EASY, true);
        Vec3 start = helper.absoluteVec(new Vec3(2.5, 2.0, 10.5));
        ServerPlayer[] bot = {null};
        PuppetDriver[] driver = {null};
        TestCharacter context = new TestCharacter();
        SafetyGovernor governor = new SafetyGovernor(context);
        IntentArbiter arbiter = new IntentArbiter();
        context.arbiter(arbiter);

        boolean accepted = FakePlayer.createFake(server, "AMCPEngage", start, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    driver[0] = new PuppetDriver(fake, context);
                    fake.getInventory().clearContent();
                    fake.getInventory().setItem(0, new ItemStack(Items.IRON_SWORD));
                    fake.getInventory().selected = 0;
                    fake.setHealth(20.0f);
                });
        helper.assertTrue(accepted, "could not create engage body");

        helper.runAfterDelay(2, () -> {
            helper.assertTrue(bot[0] != null, "engage body did not spawn");
            Zombie zombie = helper.spawnWithNoFreeWill(EntityType.ZOMBIE, new Vec3(2.5, 2.0, 7.0));
            zombie.setNoAi(true);
            zombie.setTarget(bot[0]);

            governor.tick(bot[0], arbiter, driver[0]);
            helper.assertTrue(governor.state() != SafetyGovernor.State.DANGER,
                    "healthy armed body fled from one zombie: " + governor.state());
            helper.assertTrue(governor.state() == SafetyGovernor.State.CAUTION,
                    "threat at full HP should be CAUTION: " + governor.state()
                            + " reason=" + governor.reason());
            helper.assertTrue(arbiter.active() == null,
                    "engage policy must not submit a SAFETY intent: " + arbiter.status());

            helper.spawnWithNoFreeWill(EntityType.ZOMBIE, new Vec3(2.5, 2.0, 5.5));
            helper.spawnWithNoFreeWill(EntityType.ZOMBIE, new Vec3(2.5, 2.0, 4.5));
            governor.tick(bot[0], arbiter, driver[0]);
            helper.assertTrue(governor.state() == SafetyGovernor.State.DANGER,
                    "swarmed body did not flee: " + governor.state());
            helper.succeed();
        });
    }
}
