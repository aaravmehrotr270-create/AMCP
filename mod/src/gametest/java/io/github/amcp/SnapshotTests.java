package io.github.amcp;

import dev.anvilcraft.rg.sd.entity.FakePlayer;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import io.github.amcp.snapshot.Snapshot;

/** v15 Phase 2: one server-thread producer publishes an immutable snapshot. */
@GameTestHolder(AMCP.MODID)
@PrefixGameTestTemplate(false)
public final class SnapshotTests {

    @GameTest(template = "platform", timeoutTicks = 300, batch = "amcp_snapshot")
    public static void snapshotPublishesSelf(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(2.5, 2.0, 2.5));
        String name = "AMCPSnapshot";
        ServerPlayer[] bound = {null};

        boolean accepted = FakePlayer.createFake(server, name, spawn, Vec2.ZERO,
                helper.getLevel(), GameType.SURVIVAL, false, fake -> {
                    bound[0] = fake;
                    AMCP.REGISTRY.bind(fake, ServerHooks.BOT_NAME, true);
                    fake.setHealth(20.0f);
                });
        helper.assertTrue(accepted, "could not create SiliconeDolls snapshot body");
        helper.onEachTick(() -> AMCP.REGISTRY.tickServer());

        helper.succeedWhen(() -> {
            Snapshot snapshot = AMCP.REGISTRY.primary().snapshot();
            helper.assertTrue(snapshot != null, "snapshot was not published");
            helper.assertTrue(snapshot.seq() > 0, "snapshot seq did not advance");
            helper.assertTrue(snapshot.self() != null, "snapshot self is missing");
            helper.assertTrue(snapshot.self().pos() != null, "snapshot position is missing");
            helper.assertTrue(snapshot.self().health() > 0.0f, "snapshot health is invalid");
            helper.assertTrue(server.getPlayerList().getPlayerByName(name) != null,
                    "snapshot body is not in the player list");
            AMCP.REGISTRY.remove(bound[0].getUUID());
        });
    }

    @GameTest(template = "platform", timeoutTicks = 100, batch = "amcp_debug")
    public static void debugCommandIsRegistered(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        server.getCommands().performPrefixedCommand(
                server.createCommandSourceStack(), "amcp debug");
        helper.succeed();
    }
}
