package io.github.amcp;

import dev.anvilcraft.rg.sd.entity.FakePlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.ArrayList;
import java.util.List;

/**
 * Vx4 Phase 4 GameTests for the 16-second (320-tick) safe-idle autonomy trigger,
 * exponential backoff, host-chat reset, and offline/stop suppression guards.
 */
@GameTestHolder(AMCP.MODID)
@PrefixGameTestTemplate(false)
public final class IdleAutonomyTests {

    @GameTest(template = "scaffold_arena", timeoutTicks = 80, batch = "amcp_idle_autonomy")
    public static void safeIdleAutonomyFiresAt320TicksBacksOffResetsAndRespectsGuards(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        for (int x = 1; x <= 7; x++) {
            for (int z = 1; z <= 7; z++) {
                helper.setBlock(new BlockPos(x, 2, z), Blocks.STONE);
                helper.setBlock(new BlockPos(x, 3, z), Blocks.AIR);
                helper.setBlock(new BlockPos(x, 4, z), Blocks.AIR);
            }
        }
        ServerPlayer[] bot = {null};
        boolean spawned = FakePlayer.createFake(level.getServer(), "AMCPVx4IdleAuto",
                helper.absoluteVec(new Vec3(3.5, 3.0, 3.5)), Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(spawned, "bot body not created");

        helper.succeedWhen(() -> {
            if (bot[0] == null) {
                helper.fail("waiting for AMCPVx4IdleAuto spawn");
                return;
            }
            bot[0].getInventory().clearContent();
            bot[0].setHealth(20.0f);
            bot[0].getFoodData().setFoodLevel(20);
            AMCP.REGISTRY.bind(bot[0], ServerHooks.BOT_NAME, true);
            CharacterRuntime rt = AMCP.REGISTRY.primary();
            try {
                AutonomousCoordinator coord = rt.autonomous();
                List<Long> firedTicks = new ArrayList<>();
                List<Long> firedIntervals = new ArrayList<>();
                coord.setForcePlayerOnlineForTest(Boolean.TRUE);
                coord.setIdleAutonomyListenerForTest((tick, interval) -> {
                    firedTicks.add(tick);
                    firedIntervals.add(interval);
                });

                // 1. Must NOT fire before 320 ticks (16s), MUST fire at >= 320 ticks.
                for (long t = 1; t <= 320; t++) {
                    rt.tick(t);
                }
                helper.assertTrue(firedTicks.isEmpty(),
                        "idle autonomy fired too early before 320 ticks: " + firedTicks);
                rt.tick(321L);
                helper.assertTrue(firedTicks.size() == 1 && firedTicks.get(0) == 321L
                                && firedIntervals.get(0) == AutonomousCoordinator.IDLE_AUTONOMY_TICKS,
                        "expected initial 320-tick trigger at tick 321, got ticks=" + firedTicks
                                + " intervals=" + firedIntervals);
                helper.assertTrue(coord.idleAutonomyIntervalTicksForTest() == 640L,
                        "expected backoff interval doubled to 640, got "
                                + coord.idleAutonomyIntervalTicksForTest());

                // 2. Exponential backoff: does not fire again until +640 ticks (tick 961).
                for (long t = 322; t <= 960; t++) {
                    rt.tick(t);
                }
                helper.assertTrue(firedTicks.size() == 1,
                        "idle autonomy fired before 640-tick backoff elapsed: " + firedTicks);
                rt.tick(961L);
                helper.assertTrue(firedTicks.size() == 2 && firedIntervals.get(1) == 640L,
                        "expected second trigger at 640-tick backoff, got " + firedTicks
                                + " intervals=" + firedIntervals);
                helper.assertTrue(coord.idleAutonomyIntervalTicksForTest() == 1280L,
                        "expected backoff interval doubled to 1280, got "
                                + coord.idleAutonomyIntervalTicksForTest());

                // 3. Host chat resets backoff back to 320 ticks.
                rt.noteChatSpeaker("HostPlayer");
                helper.assertTrue(coord.idleAutonomyIntervalTicksForTest() == AutonomousCoordinator.IDLE_AUTONOMY_TICKS,
                        "host chat did not reset idle autonomy backoff to 320");
                for (long t = 962; t <= 1281; t++) {
                    rt.tick(t);
                }
                helper.assertTrue(firedTicks.size() == 2,
                        "idle autonomy fired early after host chat reset: " + firedTicks);
                rt.tick(1282L);
                helper.assertTrue(firedTicks.size() == 3 && firedIntervals.get(2) == 320L,
                        "expected trigger 320 ticks after host chat reset: " + firedTicks);

                // 4. Suppressed when no non-bot real player is online.
                rt.noteChatSpeaker("HostPlayer");
                coord.setForcePlayerOnlineForTest(Boolean.FALSE);
                for (long t = 1283; t <= 1700; t++) {
                    rt.tick(t);
                }
                helper.assertTrue(firedTicks.size() == 3,
                        "idle autonomy must stay suppressed when no real player is online: " + firedTicks);

                // 5. Suppressed after stopAll() (pausedByStop).
                coord.setForcePlayerOnlineForTest(Boolean.TRUE);
                rt.stopAll();
                for (long t = 1701; t <= 2200; t++) {
                    rt.tick(t);
                }
                helper.assertTrue(firedTicks.size() == 3,
                        "idle autonomy must stay suppressed after stopAll(): " + firedTicks);
            } finally {
                AMCP.REGISTRY.remove(bot[0].getUUID());
            }
        });
    }
}
