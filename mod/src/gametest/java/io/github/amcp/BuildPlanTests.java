package io.github.amcp;

import com.player2.playerengine.automaton.api.utils.input.Input;
import dev.anvilcraft.rg.sd.entity.FakePlayer;
import io.github.amcp.build.BuildPlan;
import io.github.amcp.build.BuildService;
import io.github.amcp.build.BuildSession;
import io.github.amcp.build.MaterialPlan;
import io.github.amcp.build.SchematicResolver;
import io.github.amcp.build.SimpleSchematic;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.List;
import java.util.Map;

/** Phase 7c: plan stages and world-fact region verification. */
@GameTestHolder(AMCP.MODID)
@PrefixGameTestTemplate(false)
public final class BuildPlanTests {

    @GameTest(template = "platform", timeoutTicks = 200, batch = "amcp_build_place")
    public static void builderProcessPlacesMultiBlockCube(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        Vec3 start = helper.absoluteVec(new Vec3(3.5, 2.0, 3.5));
        ServerPlayer[] bot = {null};
        PuppetDriver[] driver = {null};
        BuildSession[] session = {null};
        BlockPos targetPos = helper.absolutePos(new BlockPos(1, 2, 1));

        int sx = 2, sy = 2, sz = 2;
        BlockState[][][] states = new BlockState[sx][sz][sy];
        for (int x = 0; x < sx; x++) {
            for (int z = 0; z < sz; z++) {
                for (int y = 0; y < sy; y++) {
                    states[x][z][y] = Blocks.OAK_PLANKS.defaultBlockState();
                }
            }
        }
        SimpleSchematic schematic = new SimpleSchematic(sx, sy, sz, states);
        BuildPlan plan = new BuildPlan("cube", targetPos, schematic,
                new MaterialPlan(Map.of("minecraft:oak_planks", 8), 8),
                List.of(BuildPlan.Stage.PREPARE, BuildPlan.Stage.LAYERS, BuildPlan.Stage.VERIFY));

        boolean accepted = FakePlayer.createFake(server, "AMCPBuilder", start, Vec2.ZERO,
                helper.getLevel(), GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    fake.getInventory().clearContent();
                    fake.getInventory().setItem(0, new ItemStack(Blocks.OAK_PLANKS, 64));
                    AMCP.REGISTRY.bind(fake, ServerHooks.BOT_NAME, true);
                    driver[0] = AMCP.REGISTRY.primary().driver();
                    // Direct BuildSession fixture: this test proves the engine
                    // places real blocks; the arbiter path is covered by
                    // BuildIsAnIntentTests.
                    var builder = driver[0].baritone().getBuilderProcess();
                    builder.build("cube", schematic, targetPos);
                    session[0] = new BuildSession(plan, builder, helper.getLevel(),
                            bot[0], driver[0], null, null, "cube", "cube");
                });
        helper.assertTrue(accepted, "FakePlayer was not created");

        int[] ticks = {0};
        helper.onEachTick(() -> {
            if (driver[0] == null || bot[0] == null) return;
            driver[0].tick();
            session[0].tick();
            ticks[0]++;
            int placed = 0;
            for (int x = 0; x < sx; x++) {
                for (int z = 0; z < sz; z++) {
                    for (int y = 0; y < sy; y++) {
                        if (helper.getBlockState(new BlockPos(1 + x, 2 + y, 1 + z)).is(Blocks.OAK_PLANKS)) {
                            placed++;
                        }
                    }
                }
            }
            if (placed == 8) {
                // Assert real survival placement facts:
                // 1. Inventory was consumed (64 - 8 = 56).
                helper.assertTrue(bot[0].getInventory().getItem(0).getCount() == 56,
                        "inventory was not consumed: " + bot[0].getInventory().getItem(0).getCount());
                // 2. Region verification in BuildSession matches 0 mismatches.
                helper.assertTrue(session[0] == null || session[0].mismatched() == 0,
                        "session has mismatches: " + (session[0] != null ? session[0].mismatched() : -1));
                AMCP.LOG.info("[AMCP] Phase 7c builder placement PASSED: placed=8/8 inventoryCount={}",
                        bot[0].getInventory().getItem(0).getCount());
                AMCP.REGISTRY.remove(bot[0].getUUID());
                helper.succeed();
            }
        });

        helper.runAfterDelay(190, () -> {
            int placed = 0;
            for (int x = 0; x < sx; x++) {
                for (int z = 0; z < sz; z++) {
                    for (int y = 0; y < sy; y++) {
                        if (helper.getBlockState(new BlockPos(1 + x, 2 + y, 1 + z)).is(Blocks.OAK_PLANKS)) {
                            placed++;
                        }
                    }
                }
            }
            helper.assertTrue(placed == 8,
                    "cube was not placed after 190 ticks, placed: " + placed + "/8");
            AMCP.REGISTRY.remove(bot[0].getUUID());
            helper.succeed();
        });
    }

    @GameTest(template = "platform", timeoutTicks = 80, batch = "amcp_build_verify")
    public static void regionVerificationCountsWorldMismatches(GameTestHelper helper) {
        BlockState[][][] states = new BlockState[1][1][1];
        states[0][0][0] = Blocks.STONE.defaultBlockState();
        SimpleSchematic schematic = new SimpleSchematic(1, 1, 1, states);
        BlockPos origin = helper.absolutePos(new BlockPos(1, 2, 1));
        helper.setBlock(new BlockPos(1, 2, 1), Blocks.STONE);

        BuildPlan matching = new BuildPlan("verify", origin, schematic,
                new MaterialPlan(Map.of("minecraft:stone", 1), 1),
                List.of(BuildPlan.Stage.PREPARE, BuildPlan.Stage.LAYERS, BuildPlan.Stage.VERIFY));
        BuildSession session = new BuildSession(matching, null, helper.getLevel());
        helper.assertTrue(session.mismatched() == 0,
                "matching region counted as mismatch: " + session.mismatched());
        io.github.amcp.build.BuildResult first = session.tick();
        for (int i = 0; i < 5 && first.status() == io.github.amcp.build.BuildResult.Status.RUNNING; i++) {
            first = session.tick();
        }
        helper.assertTrue(first.status() == io.github.amcp.build.BuildResult.Status.SUCCEEDED,
                "matching region did not verify: " + first);

        helper.setBlock(new BlockPos(1, 2, 1), Blocks.OAK_PLANKS);
        session.markDirty(origin);
        session.tick();
        helper.assertTrue(session.mismatched() == 1,
                "changed block was not counted: " + session.mismatched());
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 40, batch = "amcp_build_plan")
    public static void proceduralPlanHasStagesAndSevenByFiveBySevenBill(GameTestHelper helper) {
        BuildService service = new BuildService(new SchematicResolver(null));
        BuildPlan plan = service.plan("build me a small shelter", BlockPos.ZERO,
                Map.of("minecraft:oak_planks", 999));
        helper.assertTrue(plan != null, "procedural plan was not resolved");
        helper.assertTrue(plan.schematic().widthX() == 7
                        && plan.schematic().heightY() == 5
                        && plan.schematic().lengthZ() == 7,
                "procedural plan is not 7x5x7");
        helper.assertTrue(plan.stages().contains(BuildPlan.Stage.LAYERS), "LAYERS stage missing");
        helper.assertTrue(plan.materials().totalBlocks() > 0, "material bill is empty");
        helper.succeed();
    }
}
