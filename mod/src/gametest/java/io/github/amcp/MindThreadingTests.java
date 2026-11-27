package io.github.amcp;

import dev.anvilcraft.rg.sd.entity.FakePlayer;
import io.github.amcp.mind.MindExecutor;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** v15 Phase 2 gate: a blocked mind call must not stall the server thread. */
@GameTestHolder(AMCP.MODID)
@PrefixGameTestTemplate(false)
public final class MindThreadingTests {

    @GameTest(template = "platform", timeoutTicks = 300, batch = "amcp_mind_blocked")
    public static void blockedToolDoesNotStallServer(GameTestHelper helper) {
        MindExecutor mind = new MindExecutor();
        AtomicBoolean started = new AtomicBoolean();
        AtomicInteger ticks = new AtomicInteger();

        // Test-only fake tool: the sleep is the blocking work under test.
        CompletableFuture<String> blocked = mind.submit(() -> {
            started.set(true);
            Thread.sleep(30_000);
            return "done";
        });
        helper.onEachTick(ticks::incrementAndGet);

        helper.succeedWhen(() -> {
            helper.assertTrue(started.get(), "blocked tool did not start");
            helper.assertTrue(ticks.get() > 40, "server tick loop did not advance");
            helper.assertTrue(!blocked.isDone(), "blocked tool finished unexpectedly");
            blocked.cancel(true);
            mind.close();
        });
    }

    @GameTest(template = "platform", timeoutTicks = 400, batch = "amcp_mind_safety")
    public static void blockedToolDoesNotStopSafetyGovernor(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(2.5, 2.0, 2.5));
        String name = "AMCPMindSafety";
        ServerPlayer[] bound = {null};
        MindExecutor mind = new MindExecutor();
        AtomicBoolean started = new AtomicBoolean();
        AtomicInteger ticks = new AtomicInteger();

        boolean accepted = FakePlayer.createFake(server, name, spawn, Vec2.ZERO,
                helper.getLevel(), GameType.SURVIVAL, false, fake -> {
                    bound[0] = fake;
                    AMCP.REGISTRY.bind(fake, ServerHooks.BOT_NAME, true);
                    fake.setHealth(4.0f);
                });
        helper.assertTrue(accepted, "could not create SiliconeDolls mind-safety body");
        // Low HP alone is CAUTION now; a nearby hostile is what makes it DANGER.
        helper.runAfterDelay(2, () -> helper.spawnWithNoFreeWill(EntityType.ZOMBIE,
                new Vec3(2.5, 2.0, 3.5)));

        CompletableFuture<String> blocked = mind.submit(() -> {
            started.set(true);
            Thread.sleep(30_000);
            return "done";
        });
        helper.onEachTick(() -> {
            ticks.incrementAndGet();
            AMCP.REGISTRY.tickServer();
        });

        helper.succeedWhen(() -> {
            helper.assertTrue(started.get(), "blocked tool did not start");
            helper.assertTrue(ticks.get() > 20, "server tick loop did not advance");
            helper.assertTrue(AMCP.REGISTRY.primary().snapshot() != null, "snapshot missing while tool blocked");
            helper.assertTrue(AMCP.REGISTRY.primary().safety().state() == SafetyGovernor.State.DANGER,
                    "safety did not act while tool blocked: " + AMCP.REGISTRY.primary().safety().state());
            blocked.cancel(true);
            mind.close();
            AMCP.REGISTRY.remove(bound[0].getUUID());
        });
    }
}
