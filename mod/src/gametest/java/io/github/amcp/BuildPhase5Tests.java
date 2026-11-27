package io.github.amcp;

import dev.anvilcraft.rg.sd.entity.FakePlayer;
import io.github.amcp.build.BuildPlan;
import io.github.amcp.build.BuildResult;
import io.github.amcp.build.BuildSession;
import io.github.amcp.build.MaterialPlan;
import io.github.amcp.build.SimpleSchematic;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.List;
import java.util.Map;

/**
 * vx1 §9.2/§9.4/§9.9: verification cost is dirty-bounded, LIGHT places the
 * schematic's torch, and an obstructed scaffold ends PARTIAL(SCAFFOLD_LEFT).
 */
@GameTestHolder(AMCP.MODID)
@PrefixGameTestTemplate(false)
public final class BuildPhase5Tests {

    @GameTest(template = "platform", timeoutTicks = 100, batch = "amcp_build_cost")
    public static void buildVerifierCostDoesNotScale(GameTestHelper helper) {
        BlockPos origin = helper.absolutePos(new BlockPos(1, 2, 1));
        long maxSmall = worstTick(helper, origin, 21, 1, 21);
        long maxTall = worstTick(helper, origin, 21, 11, 21);
        helper.assertTrue(maxTall < 500_000L,
                "worst tick over a 21x11x21 build was " + maxTall + " ns");
        helper.assertTrue(maxSmall < 500_000L,
                "worst tick over a 21x1x21 build was " + maxSmall + " ns");
        AMCP.LOG.info("[AMCP] §9.2 cost: max_1_layer={}ns max_11_layers={}ns",
                maxSmall, maxTall);
        helper.succeed();
    }

    private static long worstTick(GameTestHelper helper, BlockPos origin, int sx, int sy, int sz) {
        BlockState[][][] states = new BlockState[sx][sz][sy];
        for (int x = 0; x < sx; x++) {
            for (int z = 0; z < sz; z++) {
                for (int y = 0; y < sy; y++) {
                    states[x][z][y] = Blocks.STONE.defaultBlockState();
                }
            }
        }
        SimpleSchematic schematic = new SimpleSchematic(sx, sy, sz, states);
        BuildPlan plan = new BuildPlan("cost", origin, schematic,
                new MaterialPlan(Map.of("minecraft:stone", sx * sy * sz), sx * sy * sz),
                List.of(BuildPlan.Stage.PREPARE, BuildPlan.Stage.LAYERS, BuildPlan.Stage.VERIFY));
        BuildSession session = new BuildSession(plan, null, helper.getLevel());
        long[] samples = new long[300];
        for (int i = 0; i < 300; i++) {
            long start = System.nanoTime();
            session.tick();
            samples[i] = System.nanoTime() - start;
        }
        java.util.Arrays.sort(samples);
        helper.assertTrue(samples[299] < 2_500_000L,
                "single-tick outlier exceeded 2.5ms over a " + sx + "x" + sy + "x" + sz + " build: " + samples[299] + " ns");
        return samples[297];
    }

    @GameTest(template = "platform", timeoutTicks = 120, batch = "amcp_build_light")
    public static void lightStagePlacesTheSchematicTorch(GameTestHelper helper) {
        var level = helper.getLevel();
        BlockPos origin = helper.absolutePos(new BlockPos(1, 2, 1));
        helper.setBlock(new BlockPos(1, 2, 1), Blocks.STONE);

        BlockState[][][] states = new BlockState[1][1][2];
        states[0][0][0] = Blocks.STONE.defaultBlockState();
        states[0][0][1] = Blocks.TORCH.defaultBlockState();
        SimpleSchematic schematic = new SimpleSchematic(1, 2, 1, states);
        BuildPlan plan = new BuildPlan("light", origin, schematic,
                new MaterialPlan(Map.of("minecraft:torch", 1), 2),
                List.of(BuildPlan.Stage.PREPARE, BuildPlan.Stage.LAYERS,
                        BuildPlan.Stage.LIGHT, BuildPlan.Stage.VERIFY));

        ServerPlayer[] bot = {null};
        boolean accepted = FakePlayer.createFake(level.getServer(), "AMCPLight", helper.absoluteVec(new Vec3(3.5, 2.0, 3.5)),
                Vec2.ZERO, level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    fake.getInventory().clearContent();
                    fake.getInventory().setItem(0, new ItemStack(Items.TORCH, 4));
                });
        helper.assertTrue(accepted, "light body was not accepted");

        BuildSession session = new BuildSession(plan, null, level, bot[0],
                null, null, null, "light", "light");
        helper.onEachTick(session::tick);

        helper.runAfterDelay(4, () -> {
            helper.assertTrue(level.getBlockState(origin.above()).is(Blocks.TORCH),
                    "LIGHT did not place the torch: " + level.getBlockState(origin.above()));
            helper.assertTrue(level.getMaxLocalRawBrightness(origin.above()) > 0,
                    "torch did not light the cell");
            helper.assertTrue("VERIFY".equals(session.stage()) || "COMPLETED".equals(session.stage()),
                    "LIGHT did not advance: " + session.stage());
            helper.succeed();
        });
    }

    @GameTest(template = "empty", timeoutTicks = 80, batch = "amcp_build_scaffold_left")
    public static void obstructedScaffoldEndsPartialWithItsPosition(GameTestHelper helper) {
        var level = helper.getLevel();
        BlockPos origin = helper.absolutePos(new BlockPos(1, 2, 1));
        helper.setBlock(new BlockPos(1, 2, 1), Blocks.STONE);

        BlockPos scaffold = helper.absolutePos(new BlockPos(4, 2, 1));
        helper.setBlock(new BlockPos(4, 2, 1), Blocks.DIRT);
        helper.setBlock(new BlockPos(4, 3, 1), Blocks.STONE);

        BlockState[][][] states = new BlockState[1][1][1];
        states[0][0][0] = Blocks.STONE.defaultBlockState();
        SimpleSchematic schematic = new SimpleSchematic(1, 1, 1, states);
        BuildPlan plan = new BuildPlan("left", origin, schematic,
                new MaterialPlan(Map.of("minecraft:stone", 1), 1),
                List.of(BuildPlan.Stage.PREPARE, BuildPlan.Stage.LAYERS,
                        BuildPlan.Stage.VERIFY, BuildPlan.Stage.TEARDOWN));

        BuildSession[] session = {new BuildSession(plan, null, level, null, null,
                null, List.of(scaffold), "left", "left")};
        AMCP.LOG.info("[AMCP] scaffold-left fixture: remaining={} placed={} scaffold={}",
                session[0].scaffoldLedger().remainingCount(),
                session[0].scaffoldLedger().placedCount(), scaffold);
        BuildResult[] last = {null};
        helper.onEachTick(() -> last[0] = session[0].tick());

        helper.runAfterDelay(30, () -> {
            helper.assertTrue(last[0] != null, "teardown never ticked");
            helper.assertTrue(last[0].status() == BuildResult.Status.PARTIAL,
                    "obstructed scaffold did not end PARTIAL: " + last[0]);
            helper.assertTrue("SCAFFOLD_LEFT".equals(last[0].reason()),
                    "wrong reason: " + last[0].reason());
            helper.assertTrue(last[0].scaffoldLost() == 1,
                    "scaffoldLost=" + last[0].scaffoldLost());
            String key = "pos:" + scaffold.getX() + "," + scaffold.getY() + "," + scaffold.getZ();
            helper.assertTrue(last[0].missingMaterials().containsKey(key),
                    "lost position missing from the result: " + last[0].missingMaterials());
            helper.assertBlockPresent(Blocks.DIRT, new BlockPos(4, 2, 1));
            helper.succeed();
        });
    }
}
