package io.github.amcp;

import dev.anvilcraft.rg.sd.entity.FakePlayer;
import io.github.amcp.memory.BuildPlanMemory;
import io.github.amcp.memory.MemoryService;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * vx1 §9.3 stage 2 / B6: a resume checks the bill the plan was accepted with,
 * reports item:count, and places nothing when the inventory is short.
 */
@GameTestHolder(AMCP.MODID)
@PrefixGameTestTemplate(false)
public final class BuildResumeDeficitTests {

    @GameTest(template = "empty", timeoutTicks = 80, batch = "amcp_build_resume_deficit")
    public static void resumeWithHalfTheInventoryFailsBeforePlacing(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        Path dbFile = server.getServerDirectory().resolve("amcp-resume-deficit.db");
        try {
            Files.deleteIfExists(dbFile);
        } catch (Exception ignored) {
            // clean slate
        }
        MemoryService.open(dbFile);
        BlockPos origin = helper.absolutePos(new BlockPos(1, 2, 1));
        MemoryService.store().savePlan(new BuildPlanMemory(
                "deficit-plan", "procedural:shelter", "shelter",
                origin.getX(), origin.getY(), origin.getZ(),
                BuildPlanMemory.serializeProgress("IN_PROGRESS", "LAYERS", 20, 168, 0,
                        Map.of("minecraft:oak_planks", 148)),
                "[]", System.currentTimeMillis()));

        ServerPlayer[] bot = {null};
        boolean accepted = FakePlayer.createFake(server, "AMCPDeficit", helper.absoluteVec(new Vec3(3.5, 2.0, 3.5)),
                Vec2.ZERO, helper.getLevel(), GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    AMCP.REGISTRY.bind(fake, ServerHooks.BOT_NAME, true);
                    fake.getInventory().clearContent();
                    fake.getInventory().setItem(0, new ItemStack(Items.OAK_PLANKS, 64));
                });
        helper.assertTrue(accepted, "deficit body was not accepted");

        helper.runAfterDelay(3, () -> {
            CharacterRuntime runtime = AMCP.REGISTRY.primary();
            helper.assertTrue(runtime != null, "runtime was not bound");
            String ack = runtime.resumeBuild();
            helper.assertTrue(ack.contains("queued"), "resume was not queued: " + ack);
            AMCP.REGISTRY.tickServer();

            String status = runtime.buildStatus();
            helper.assertTrue(status.contains("NO_MATERIALS"),
                    "resume did not report the deficit: " + status);
            helper.assertTrue(status.contains("oak_planks"),
                    "deficit lacks the item: " + status);
            helper.assertTrue(runtime.activeBuild() == null,
                    "a failing resume started a session");
            // Nothing placed by the failed resume: no oak planks appeared.
            for (int x = 0; x < 7; x++) {
                for (int y = 0; y < 5; y++) {
                    for (int z = 0; z < 7; z++) {
                        helper.assertTrue(!helper.getLevel().getBlockState(
                                        origin.offset(x, y, z)).is(net.minecraft.world.level.block.Blocks.OAK_PLANKS),
                                "resume placed a plank at " + origin.offset(x, y, z));
                    }
                }
            }
            AMCP.REGISTRY.remove(bot[0].getUUID());
            MemoryService.close();
            try {
                Files.deleteIfExists(dbFile);
            } catch (Exception ignored) {
                // cleanup
            }
            helper.succeed();
        });
    }
}
