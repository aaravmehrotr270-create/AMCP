package io.github.amcp;

import io.github.amcp.build.BuildAnalyzer;
import io.github.amcp.build.BuildResult;
import io.github.amcp.build.BuildService;
import io.github.amcp.build.MaterialPlan;
import io.github.amcp.build.SchematicCandidate;
import io.github.amcp.build.SchematicResolver;
import io.github.amcp.build.SchematicSource;
import io.github.amcp.build.SimpleSchematic;
import com.player2.playerengine.automaton.api.schematic.IStaticSchematic;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/** v15 Phase 7b: material shortfall is reported before any placement. */
@GameTestHolder(AMCP.MODID)
@PrefixGameTestTemplate(false)
public final class BuildMaterialsTests {

    @GameTest(template = "empty", timeoutTicks = 40, batch = "amcp_build_materials")
    public static void insufficientMaterialsFailWithExactShortfall(GameTestHelper helper) {
        BlockState[][][] states = new BlockState[2][1][1];
        states[0][0][0] = Blocks.STONE.defaultBlockState();
        states[1][0][0] = Blocks.OAK_PLANKS.defaultBlockState();
        SimpleSchematic schematic = new SimpleSchematic(2, 1, 1, states);
        BuildService service = new BuildService(new SchematicResolver(null));

        BuildResult missing = service.checkMaterials(schematic,
                Map.of("minecraft:stone", 1));
        helper.assertTrue(missing.status() == BuildResult.Status.FAILED, missing.toString());
        helper.assertTrue("NO_MATERIALS".equals(missing.reason()), missing.toString());
        helper.assertTrue(missing.missingMaterials().getOrDefault("minecraft:oak_planks", 0) == 1,
                "exact oak_planks deficit missing: " + missing);

        BuildResult enough = service.checkMaterials(schematic,
                Map.of("minecraft:stone", 1, "minecraft:oak_planks", 1));
        helper.assertTrue(enough.status() == BuildResult.Status.PARTIAL, enough.toString());
        helper.assertTrue("BUILD_EXECUTION_NOT_IMPLEMENTED".equals(enough.reason()),
                "Phase 7b must not claim a build succeeded: " + enough);
        helper.succeed();
    }

    /**
     * v15 §12.4 Stage 3: required = histogram minus what is already placed
     * correctly in the target region. Full bill stays 2 for progress reporting.
     */
    @GameTest(template = "scaffold_arena", timeoutTicks = 40, batch = "amcp_build_analyze")
    public static void existingCorrectBlocksAreSubtractedFromTheBill(GameTestHelper helper) {
        BlockState[][][] states = new BlockState[2][1][1];
        states[0][0][0] = Blocks.STONE.defaultBlockState();
        states[1][0][0] = Blocks.OAK_PLANKS.defaultBlockState();
        SimpleSchematic schematic = new SimpleSchematic(2, 1, 1, states);
        BlockPos origin = helper.absolutePos(new BlockPos(1, 2, 1));

        helper.setBlock(new BlockPos(1, 2, 1), Blocks.STONE);

        MaterialPlan full = BuildAnalyzer.analyze(schematic);
        helper.assertTrue(full.totalBlocks() == 2, "full bill total should stay 2: " + full);
        helper.assertTrue(full.required().getOrDefault("minecraft:stone", 0) == 1,
                "world-less bill lost the stone: " + full);

        MaterialPlan reduced = BuildAnalyzer.analyze(schematic, helper.getLevel(), origin);
        helper.assertTrue(reduced.totalBlocks() == 2,
                "reduced bill must keep the full total: " + reduced);
        helper.assertTrue(reduced.required().getOrDefault("minecraft:stone", 0) == 0,
                "already correct stone is still billed: " + reduced);
        helper.assertTrue(reduced.required().getOrDefault("minecraft:oak_planks", 0) == 1,
                "missing plank was not billed: " + reduced);
        helper.succeed();
    }

    /**
     * v15 §12.4 Stage 4: a player-placed structure in the target volume is
     * refused, with the count reported, and nothing is touched.
     */
    @GameTest(template = "scaffold_arena", timeoutTicks = 40, batch = "amcp_build_site")
    public static void playerStructureInTheSiteIsRefused(GameTestHelper helper) {
        BuildService service = new BuildService(new SchematicResolver(null));
        BlockPos origin = helper.absolutePos(new BlockPos(1, 2, 1));
        BlockPos obstruction = new BlockPos(4, 3, 3);
        helper.setBlock(obstruction, Blocks.BRICKS);

        BuildService.PlanOutcome outcome = service.prepare("build me a small shelter",
                origin, helper.getLevel(), Map.of("minecraft:oak_planks", 999));

        helper.assertTrue(!outcome.ok(), "obstructed site produced a plan: " + outcome.plan());
        helper.assertTrue("SITE_OBSTRUCTED".equals(outcome.failure().reason()),
                "wrong rejection reason: " + outcome.failure());
        helper.assertTrue(outcome.failure().missingMaterials()
                        .getOrDefault("obstructing_blocks", 0) == 1,
                "obstruction count is wrong: " + outcome.failure());
        helper.assertBlockPresent(Blocks.BRICKS, obstruction);
        helper.succeed();
    }

    /**
     * v15 §12.4 Stage 1: more than one loadable match must come back as
     * PARTIAL(AMBIGUOUS) with candidate ids and sizes, never a silent pick.
     */
    @GameTest(template = "empty", timeoutTicks = 40, batch = "amcp_build_ambiguous")
    public static void ambiguousQueryReturnsCandidatesInsteadOfAPick(GameTestHelper helper) {
        BlockState[][][] states = new BlockState[1][1][1];
        states[0][0][0] = Blocks.STONE.defaultBlockState();
        SimpleSchematic tiny = new SimpleSchematic(1, 1, 1, states);
        SchematicSource stub = new SchematicSource() {
            @Override
            public List<SchematicCandidate> search(String query, int limit) {
                return List.of(new SchematicCandidate("stub:one", "stub", null),
                        new SchematicCandidate("stub:two", "stub", null));
            }

            @Override
            public Optional<IStaticSchematic> load(SchematicCandidate candidate) {
                return Optional.of(tiny);
            }
        };
        BuildService service = new BuildService(SchematicResolver.withSources(stub));
        BuildService.PlanOutcome outcome = service.prepare("house",
                helper.absolutePos(new BlockPos(1, 2, 1)), helper.getLevel(),
                Map.of("minecraft:stone", 8));

        helper.assertTrue(!outcome.ok(), "ambiguous query auto-picked a plan");
        helper.assertTrue("AMBIGUOUS".equals(outcome.failure().reason()),
                "wrong reason: " + outcome.failure());
        helper.assertTrue(outcome.failure().status() == BuildResult.Status.PARTIAL,
                "ambiguity must be PARTIAL: " + outcome.failure());
        helper.assertTrue(outcome.failure().missingMaterials().getOrDefault("stub:one", 0) == 1
                        && outcome.failure().missingMaterials().getOrDefault("stub:two", 0) == 1,
                "candidate ids/sizes are missing: " + outcome.failure());
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 40, batch = "amcp_build_procedural")
    public static void proceduralShelterHasAMaterialBill(GameTestHelper helper) {
        BuildService service = new BuildService(new SchematicResolver(null));
        BuildResult result = service.checkMaterials("build me a small shelter", Map.of());
        helper.assertTrue(result.status() == BuildResult.Status.FAILED, result.toString());
        helper.assertTrue("NO_MATERIALS".equals(result.reason()), result.toString());
        helper.assertTrue(result.missingMaterials().getOrDefault("minecraft:oak_planks", 0) > 0,
                "procedural shelter has no planks bill: " + result);
        helper.succeed();
    }
}
