package io.github.amcp;

import dev.anvilcraft.rg.sd.entity.FakePlayer;
import io.github.amcp.memory.MemoryStore;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.nio.file.Files;
import java.nio.file.Path;

/** GameTests verifying map waypoint marking, listing, priority config, and OP teleportation. */
@GameTestHolder(AMCP.MODID)
@PrefixGameTestTemplate(false)
public final class WaypointBridgeTests {

    @GameTest(template = "platform", timeoutTicks = 120, batch = "amcp_waypoint_mark_tp")
    public static void markListAndTeleportWorksByNameAndCoordinates(GameTestHelper helper) {
        var level = helper.getLevel();
        var server = level.getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(1.5, 2.0, 1.5));
        BlockPos campAbs = helper.absolutePos(new BlockPos(3, 2, 3));
        BlockPos directAbs = helper.absolutePos(new BlockPos(2, 2, 4));
        ServerPlayer[] bot = {null};
        boolean accepted = FakePlayer.createFake(server, "AMCPWaypointBot", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(accepted && bot[0] != null, "waypoint bot not created");

        helper.runAfterDelay(5, () -> {
            Path dbPath = server.getServerDirectory().resolve("amcp-waypoint-gametest.db");
            try (MemoryStore store = new MemoryStore(dbPath)) {
                server.getPlayerList().op(bot[0].getGameProfile());
                AmcpConfig.setMapPolicyForTest("journeymap,ftbchunks", false);

                String markRes = ModpackWaypointBridge.manageWaypoints(
                        bot[0], store, "", "mark", "营地",
                        campAbs.getX(), campAbs.getY(), campAbs.getZ());
                helper.assertTrue(markRes.startsWith("SUCCEEDED"), "mark failed: " + markRes);

                String listRes = ModpackWaypointBridge.manageWaypoints(
                        bot[0], store, "", "list", "", 0, 0, 0);
                helper.assertTrue(listRes.contains("营地") && listRes.contains("优先级:"),
                        "list missing waypoint or priority header: " + listRes);

                String tpByName = ModpackWaypointBridge.teleportToWaypoint(
                        bot[0], null, store, "", "营地", 0, 0, 0);
                helper.assertTrue(tpByName.startsWith("SUCCEEDED"), "tp by name failed: " + tpByName);
                helper.assertTrue(bot[0].blockPosition().distManhattan(campAbs) <= 2,
                        "bot did not land near 营地: " + bot[0].blockPosition() + " vs " + campAbs);

                String coordQuery = directAbs.getX() + ", " + directAbs.getY() + ", " + directAbs.getZ();
                String tpByCoords = ModpackWaypointBridge.teleportToWaypoint(
                        bot[0], null, store, "", coordQuery, 0, 0, 0);
                helper.assertTrue(tpByCoords.startsWith("SUCCEEDED"), "tp by coords failed: " + tpByCoords);
                helper.assertTrue(bot[0].blockPosition().distManhattan(directAbs) <= 2,
                        "bot did not land near coord query: " + bot[0].blockPosition() + " vs " + directAbs);

                helper.succeed();
            } catch (Exception err) {
                throw new RuntimeException(err);
            } finally {
                try {
                    Files.deleteIfExists(dbPath);
                } catch (Exception cleanupErr) {
                    AMCP.LOG.debug("[AMCP] cleanup failed: {}", cleanupErr.toString());
                }
            }
        });
    }
}
