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

/** Same-UUID respawn must create fresh engine state and move through player input. */
@GameTestHolder(AMCP.MODID)
@PrefixGameTestTemplate(false)
public final class RespawnTests {
    @GameTest(template = "corridor", timeoutTicks = 400, batch = "amcp_respawn")
    public static void replacementBodyGetsFreshEngineAndWalks(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        Vec3 start = helper.absoluteVec(new Vec3(2.5, 2.0, 1.5));
        String name = "AMCPReborn";
        ServerPlayer[] old = {null};
        ServerPlayer[] replacement = {null};
        PuppetDriver[] oldDriver = {null};
        PuppetDriver[] driver = {null};
        Vec3[] previous = {start};
        double[] maxStep = {0.0};

        boolean accepted = FakePlayer.createFake(server, name, start, Vec2.ZERO,
                helper.getLevel(), GameType.SURVIVAL, false, fake -> {
                    old[0] = fake;
                    AMCP.REGISTRY.bind(fake, ServerHooks.BOT_NAME, true);
                    oldDriver[0] = AMCP.REGISTRY.primary().driver();
                    fake.kill();
                });
        helper.assertTrue(accepted, "SiliconeDolls createFake() did not accept initial body");

        helper.runAfterDelay(10, () -> {
            helper.assertTrue(old[0] != null && !old[0].isAlive(), "old body was not killed");
            boolean respawnAccepted = FakePlayer.createFake(server, name, start, Vec2.ZERO,
                    helper.getLevel(), GameType.SURVIVAL, false, fake -> {
                        replacement[0] = fake;
                        AMCP.REGISTRY.bind(fake, ServerHooks.BOT_NAME, true);
                        driver[0] = AMCP.REGISTRY.primary().driver();
                        helper.assertTrue(fake != old[0], "respawn reused the old entity");
                        helper.assertTrue(fake.getUUID().equals(old[0].getUUID()),
                                "respawn UUID changed");
                        helper.assertTrue(driver[0] != oldDriver[0], "respawn reused the old driver");
                        helper.assertTrue(driver[0].baritone() != oldDriver[0].baritone(),
                                "respawn reused the old Baritone instance");
                        var target = helper.absolutePos(new net.minecraft.core.BlockPos(2, 2, 25));
                        driver[0].goTo(target.getX(), target.getY(), target.getZ());
                    });
            helper.assertTrue(respawnAccepted, "SiliconeDolls did not accept replacement body");
        });

        helper.onEachTick(() -> {
            if (driver[0] == null || replacement[0] == null) return;
            driver[0].tick();
            maxStep[0] = Math.max(maxStep[0], replacement[0].position().distanceTo(previous[0]));
            previous[0] = replacement[0].position();
        });

        helper.succeedWhen(() -> {
            helper.assertTrue(replacement[0] != null, "waiting for replacement body");
            double moved = replacement[0].position().distanceTo(start);
            helper.assertTrue(moved >= 6.0, "replacement body has not walked 6 blocks: " + moved);
            helper.assertTrue(maxStep[0] < 1.0, "movement teleported instead of walking: " + maxStep[0]);
            AMCP.LOG.info("[AMCP] respawn-check walked={} maxStep={} newBody={}",
                    moved, maxStep[0], replacement[0].getId());
            AMCP.REGISTRY.remove(replacement[0].getUUID());
        });
    }
}
