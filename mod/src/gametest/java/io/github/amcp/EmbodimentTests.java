package io.github.amcp;

import dev.anvilcraft.rg.sd.entity.FakePlayer;
import io.github.amcp.embodiment.Embodiment;
import io.github.amcp.embodiment.SpeechQueue;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** Phase 10: gaze cap, chat pacing, mining gaze, crouch gesture and work subordination (§14.1, §14.2). */
@GameTestHolder(AMCP.MODID)
@PrefixGameTestTemplate(false)
public final class EmbodimentTests {

    @GameTest(template = "platform", timeoutTicks = 100, batch = "amcp_embodiment_gaze")
    public static void gazeTurnsAtMostEighteenDegreesPerTick(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(2.5, 2.0, 2.5));
        ServerPlayer[] bot = {null};
        boolean accepted = FakePlayer.createFake(server, "AMCPGaze", spawn, Vec2.ZERO,
                helper.getLevel(), GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(accepted, "gaze body was not created");

        helper.runAfterDelay(5, () -> {
            bot[0].setYRot(0.0f);
            bot[0].setXRot(0.0f);
            Vec3 target = bot[0].getEyePosition().add(10.0, 0.0, 0.0);
            Embodiment.smoothLook(bot[0], target);
            helper.assertTrue(Math.abs(bot[0].getYRot()) > 0.0f, "gaze did not turn");
            helper.assertTrue(Math.abs(bot[0].getYRot()) <= 18.01f,
                    "gaze exceeded 18 degrees: " + bot[0].getYRot());
            helper.succeed();
        });
    }

    @GameTest(template = "platform", timeoutTicks = 100, batch = "amcp_embodiment_pacing")
    public static void speechQueueDelaysAfterACharacterLine(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(2.5, 2.0, 2.5));
        ServerPlayer[] bot = {null};
        boolean accepted = FakePlayer.createFake(server, "AMCPSpeech", spawn, Vec2.ZERO,
                helper.getLevel(), GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(accepted, "speech body was not created");

        helper.runAfterDelay(5, () -> {
            SpeechQueue queue = new SpeechQueue(() -> 0L);
            queue.enqueue("你好", 0);
            long before = queue.nextAllowedTick();
            queue.tick(bot[0]);
            helper.assertTrue(queue.nextAllowedTick() > before,
                    "speech pacing did not advance the next allowed tick");
            queue.enqueue("第二句", 0);
            helper.assertTrue(queue.pendingCount() == 1, "second line was not queued");
            helper.succeed();
        });
    }

    @GameTest(template = "platform", timeoutTicks = 100, batch = "amcp_embodiment_mining")
    public static void miningGazePointsAtTargetBlock(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(2.5, 2.0, 2.5));
        ServerPlayer[] bot = {null};
        boolean accepted = FakePlayer.createFake(server, "AMCPMiningGaze", spawn, Vec2.ZERO,
                helper.getLevel(), GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(accepted, "mining body was not created");

        helper.runAfterDelay(5, () -> {
            try {
                AMCP.REGISTRY.bind(bot[0], ServerHooks.BOT_NAME, true);
                bot[0].setYRot(0.0f);
                bot[0].setXRot(0.0f);
                BlockPos targetBlock = helper.absolutePos(new BlockPos(4, 1, 2));

                var im = ServerPlayerInteractionManager.of(bot[0]);
                im.processBlockBreakingAction(targetBlock,
                        ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK, Direction.UP, 0, 0);

                helper.assertTrue(AMCP.REGISTRY.primary().driver().isMining(), "driver is not in mining state");
                helper.assertTrue(targetBlock.equals(AMCP.REGISTRY.primary().driver().currentMiningPos()),
                        "driver mining pos mismatch");

                AMCP.REGISTRY.primary().embodiment().tick(bot[0], AMCP.REGISTRY.primary().driver());

                helper.assertTrue(Math.abs(bot[0].getYRot()) > 0.0f, "mining gaze did not turn toward target block");
                helper.assertTrue(Math.abs(bot[0].getYRot()) <= 18.01f,
                        "mining gaze exceeded 18 degrees: " + bot[0].getYRot());

                im.processBlockBreakingAction(targetBlock,
                        ServerboundPlayerActionPacket.Action.ABORT_DESTROY_BLOCK, Direction.UP, 0, 0);
                helper.succeed();
            } finally {
                AMCP.REGISTRY.remove(bot[0].getUUID());
            }
        });
    }

    @GameTest(template = "platform", timeoutTicks = 100, batch = "amcp_embodiment_crouch")
    public static void crouchGreetTriggersOnHostSpokeAndRespectsSubordination(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(2.5, 2.0, 2.5));
        ServerPlayer[] bot = {null};
        boolean accepted = FakePlayer.createFake(server, "AMCPCrouch", spawn, Vec2.ZERO,
                helper.getLevel(), GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(accepted, "crouch body was not created");

        helper.runAfterDelay(5, () -> {
            try {
                AMCP.REGISTRY.bind(bot[0], ServerHooks.BOT_NAME, true);
                AMCP.REGISTRY.primary().embodiment().reset();

                // 1. A host line alone must not make the body react (§11.3):
                // the greet comes after the reply, not the moment the host types.
                AMCP.REGISTRY.primary().embodiment().onHostSpoke("Steve");
                AMCP.REGISTRY.primary().embodiment().tick(bot[0], AMCP.REGISTRY.primary().driver());
                helper.assertTrue(!Embodiment.isCrouching(bot[0]),
                        "bot reacted before it spoke");

                AMCP.REGISTRY.primary().embodiment().onReplyFinished();
                AMCP.REGISTRY.primary().embodiment().tick(bot[0], AMCP.REGISTRY.primary().driver());
                helper.assertTrue(Embodiment.isCrouching(bot[0]),
                        "bot did not crouch after its reply finished");

                // 2. Subordination: safety intent preempts embodiment immediately
                AMCP.REGISTRY.primary().arbiter().submit(Intent.safety("threat detected"), AMCP.REGISTRY.primary().driver());
                helper.assertTrue(AMCP.REGISTRY.primary().embodiment().isSubordinate(AMCP.REGISTRY.primary().driver()),
                        "safety intent was not subordinate");

                AMCP.REGISTRY.primary().embodiment().tick(bot[0], AMCP.REGISTRY.primary().driver());
                helper.assertTrue(!Embodiment.isCrouching(bot[0]),
                        "subordination failed to cancel crouch immediately");

                helper.succeed();
            } finally {
                AMCP.REGISTRY.remove(bot[0].getUUID());
            }
        });
    }

    @GameTest(template = "platform", timeoutTicks = 120, batch = "amcp_embodiment_settle")
    public static void postWorkGazeHoldsDuringSettleWindowBeforePassiveHostGaze(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        Vec3 botSpawn = helper.absoluteVec(new Vec3(2.5, 2.0, 2.5));
        Vec3 hostSpawn = helper.absoluteVec(new Vec3(6.5, 2.0, 2.5));
        ServerPlayer[] players = {null, null};
        boolean botOk = FakePlayer.createFake(server, "AMCPSettleBot", botSpawn, Vec2.ZERO,
                helper.getLevel(), GameType.SURVIVAL, false, fake -> players[0] = fake);
        boolean hostOk = FakePlayer.createFake(server, "AMCPSettleHost", hostSpawn, Vec2.ZERO,
                helper.getLevel(), GameType.SURVIVAL, false, fake -> players[1] = fake);
        helper.assertTrue(botOk && hostOk, "settle test players not created");

        helper.runAfterDelay(5, () -> {
            try {
                long[] clock = {100L};
                AMCP.REGISTRY.bind(players[0], ServerHooks.BOT_NAME, true);
                var rt = AMCP.REGISTRY.primary();
                var embodiment = new Embodiment(rt.arbiter(), rt::driver, () -> false, () -> clock[0]);
                embodiment.setHostFinder((b, r) -> players[1]);

                // 1. Busy during container/move work facing straight ahead (yaw 0, not toward host at -90).
                players[0].setYRot(0.0f);
                players[0].setXRot(0.0f);
                rt.arbiter().submit(Intent.command(Intent.Kind.MOVE, "test.work", 20,
                        java.util.Map.of("x", (int) botSpawn.x, "y", (int) botSpawn.y, "z", (int) botSpawn.z),
                        "done", Long.MAX_VALUE), rt.driver());
                embodiment.tick(players[0], rt.driver());
                helper.assertTrue(embodiment.debugState(players[0]).contains("gaze=subordinate"),
                        "expected subordinate gaze while busy");

                // 2. Finish work and verify idle gaze holds steady for settle window instead of snapping to host.
                rt.arbiter().cancel(java.util.UUID.randomUUID(), rt.driver(), "done");
                clock[0] += 1;
                embodiment.tick(players[0], rt.driver());
                helper.assertTrue(embodiment.debugState(players[0]).contains("gaze=settle"),
                        "expected settle hold right after work, got: " + embodiment.debugState(players[0]));
                helper.assertTrue(Math.abs(players[0].getYRot()) < 1.0f,
                        "yaw should stay calm during post-work settle, got: " + players[0].getYRot());

                // 3. After settle window expires, passive host gaze smoothly resumes.
                clock[0] += Embodiment.POST_WORK_GAZE_HOLD_TICKS + 1L;
                embodiment.tick(players[0], rt.driver());
                helper.assertTrue(Math.abs(players[0].getYRot()) > 1.0f,
                        "passive host gaze did not resume after settle window");
                helper.succeed();
            } finally {
                AMCP.REGISTRY.remove(players[0].getUUID());
            }
        });
    }
}
