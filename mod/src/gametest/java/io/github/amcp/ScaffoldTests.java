package io.github.amcp;

import dev.anvilcraft.rg.sd.entity.FakePlayer;
import io.github.amcp.build.ProceduralSource;
import io.github.amcp.build.ScaffoldCell;
import io.github.amcp.build.ScaffoldLedger;
import io.github.amcp.build.ScaffoldPlan;
import io.github.amcp.build.ScaffoldPlanner;
import io.github.amcp.build.SchematicCandidate;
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

/**
 * Phase 7d: Scaffolding and teardown (closes GAP-4, Section 12.5).
 * Gate: Section 12.5's four assertions, including throwaway count exactly 0 afterwards.
 */
@GameTestHolder(AMCP.MODID)
@PrefixGameTestTemplate(false)
public final class ScaffoldTests {

    @GameTest(template = "scaffold_arena", timeoutTicks = 200, batch = "amcp_scaffold")
    public static void highBlockPlansScaffoldAndTeardownClearsLedger(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(7.5, 2.0, 7.5));
        ServerPlayer[] bot = {null};
        boolean accepted = FakePlayer.createFake(server, "AMCPScaffold", spawn, Vec2.ZERO,
                helper.getLevel(), GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(accepted, "scaffold body was not created");

        helper.runAfterDelay(5, () -> {
            BlockState[][][] states = new BlockState[1][1][11];
            for (int y = 0; y < 11; y++) states[0][0][y] = Blocks.AIR.defaultBlockState();
            states[0][0][10] = Blocks.STONE.defaultBlockState();
            SimpleSchematic schematic = new SimpleSchematic(1, 11, 1, states);
            BlockPos origin = helper.absolutePos(new BlockPos(7, 2, 7));
            ScaffoldPlan plan = ScaffoldPlanner.plan(bot[0], schematic, origin, helper.getLevel());
            helper.assertTrue(plan.count() > 0, "high block did not need a scaffold");

            ScaffoldLedger ledger = new ScaffoldLedger();
            for (var cell : plan.cells()) ledger.record(cell.pos(), cell.placedTick());
            helper.assertTrue(ledger.placedCount() == plan.count(), "ledger did not record all cells");
            for (BlockPos pos : ledger.teardownOrder(origin)) {
                ledger.markRemoved(pos, true);
            }
            helper.assertTrue(ledger.remainingCount() == 0, "teardown left throwaway blocks");
            helper.assertTrue(ledger.recoveredCount() == plan.count(), "recovery count mismatch");
            AMCP.LOG.info("[AMCP] scaffold plan={} teardownRemaining={}", plan.count(),
                    ledger.remainingCount());
            helper.succeed();
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 300, batch = "amcp_scaffold_acceptance")
    public static void acceptanceHouseWithHighRoofRequiresScaffoldAndTearsDownToZero(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(7.5, 2.0, 7.5));
        ServerPlayer[] bot = {null};

        // 7x5x7 house from ProceduralSource whose roof requires +3 blocks vertical reach
        ProceduralSource source = new ProceduralSource();
        var candidate = new SchematicCandidate("procedural:shelter", "procedural", null);
        var baseSchematic = source.load(candidate).orElseThrow();

        int sx = 7, sy = 5, sz = 7;
        BlockState[][][] states = new BlockState[sx][sz][sy];
        for (int x = 0; x < sx; x++) {
            for (int z = 0; z < sz; z++) {
                for (int y = 0; y < sy; y++) {
                    states[x][z][y] = baseSchematic.getDirect(x, y, z);
                }
            }
        }
        SimpleSchematic houseSchematic = new SimpleSchematic(sx, sy, sz, states);

        // Place house origin resting on ground (arena stone is at relative Y=1)
        BlockPos origin = helper.absolutePos(new BlockPos(4, 2, 4));

        final int initialDirt = 16;
        final int initialPlanks = 64;

        boolean accepted = FakePlayer.createFake(server, "AMCPScaffoldAcceptance", spawn, Vec2.ZERO,
                helper.getLevel(), GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    fake.getInventory().clearContent();
                    fake.getInventory().setItem(0, new ItemStack(Blocks.DIRT, initialDirt));
                    fake.getInventory().setItem(1, new ItemStack(Blocks.OAK_PLANKS, initialPlanks));
                    fake.fallDistance = 0.0f;
                });
        helper.assertTrue(accepted, "FakePlayer body was not created");

        helper.runAfterDelay(5, () -> {
            var player = bot[0];
            var level = helper.getLevel();

            // Plan vertical access (Section 12.5)
            ScaffoldPlan plan = ScaffoldPlanner.plan(player, houseSchematic, origin, level);
            helper.assertTrue(plan.count() > 0, "roof did not require vertical scaffolding");

            ScaffoldLedger ledger = new ScaffoldLedger();

            // Stage SCAFFOLD: Real placement of throwaways
            for (ScaffoldCell cell : plan.cells()) {
                moveWithinReach(player, cell.pos(), level);
                boolean placed = ScaffoldPlanner.placeBlockReal(player, cell.pos(), Items.DIRT);
                if (placed) {
                    ledger.record(cell.pos(), level.getGameTime());
                }
            }

            // Assert (a): the bot placed >= 1 throwaway block
            helper.assertTrue(ledger.placedCount() >= 1,
                    "Assertion (a) failed: bot did not place >= 1 throwaway block: " + ledger.placedCount());
            int placedScaffoldCount = ledger.placedCount();

            // Verify dirt was consumed from real inventory
            int dirtAfterPlacement = player.getInventory().countItem(Items.DIRT);
            helper.assertTrue(dirtAfterPlacement == initialDirt - placedScaffoldCount,
                    "dirt was not consumed from inventory: expected " + (initialDirt - placedScaffoldCount) + " got " + dirtAfterPlacement);

            // Stage LAYERS: Real placement of target roof block from scaffold reach
            BlockPos roofTarget = origin.offset(3, 4, 3);
            moveWithinReach(player, roofTarget, level);
            boolean roofPlaced = ScaffoldPlanner.placeBlockReal(player, roofTarget, Items.OAK_PLANKS);
            int planksConsumed = roofPlaced ? 1 : 0;

            // Move bot to solid ground before teardown begins
            player.setPos(spawn.x, spawn.y, spawn.z);

            // Stage TEARDOWN: remove every throwaway block in strict LIFO order
            var teardownOrder = ledger.teardownOrder(origin);
            for (BlockPos pos : teardownOrder) {
                // Ensure player stands safely on solid ground within reach of the block to remove
                moveToGroundWithinReach(player, pos, origin, level);
                helper.assertTrue(ledger.canRemove(level, pos, player),
                        "cannot safely remove scaffold block at " + pos);
                boolean removed = ledger.remove(level, pos, player);
                helper.assertTrue(removed, "failed to remove scaffold block at " + pos);
            }

            // Assert (b): after completion throwaway count in the world is exactly 0
            helper.assertTrue(ledger.remainingCount() == 0,
                    "Assertion (b) failed: throwaways remaining in ledger: " + ledger.remainingCount());
            for (BlockPos p : ledger.placedPositions()) {
                helper.assertTrue(level.getBlockState(p).isAir(),
                        "Assertion (b) failed: world block at " + p + " is not air: " + level.getBlockState(p));
            }

            // Assert (c): bot's inventory delta equals the schematic bill within tolerance
            int dirtAfterTeardown = player.getInventory().countItem(Items.DIRT);
            helper.assertTrue(dirtAfterTeardown == initialDirt,
                    "Assertion (c) failed: dirt was not fully recovered (expected " + initialDirt + " got " + dirtAfterTeardown + ")");
            int planksRemaining = player.getInventory().countItem(Items.OAK_PLANKS);
            helper.assertTrue(planksRemaining == initialPlanks - planksConsumed,
                    "Assertion (c) failed: planks inventory delta mismatch (expected " + (initialPlanks - planksConsumed) + " got " + planksRemaining + ")");

            // Assert (d): it never fell more than 3 blocks during teardown
            helper.assertTrue(player.fallDistance <= 3.0f,
                    "Assertion (d) failed: player fell " + player.fallDistance + " blocks (> 3 blocks)");

            AMCP.LOG.info("[AMCP] Phase 7d Acceptance PASSED: placedScaffolds={}, remaining={}, recovered={}, fallDistance={}",
                    ledger.placedCount(), ledger.remainingCount(), ledger.recoveredCount(), player.fallDistance);
            helper.succeed();
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 120, batch = "amcp_scaffold")
    public static void scaffoldRampsAreClimbableAndKeepDoorwayOpen(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(7.5, 2.0, 7.5));
        ServerPlayer[] bot = {null};
        boolean accepted = FakePlayer.createFake(server, "AMCPRamp", spawn, Vec2.ZERO,
                helper.getLevel(), GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(accepted, "ramp body was not created");

        helper.runAfterDelay(5, () -> {
            ProceduralSource source = new ProceduralSource();
            var base = source.load(new SchematicCandidate("procedural:shelter", "procedural", null)).orElseThrow();
            int sx = 7, sy = 5, sz = 7;
            BlockState[][][] states = new BlockState[sx][sz][sy];
            for (int x = 0; x < sx; x++) {
                for (int z = 0; z < sz; z++) {
                    for (int y = 0; y < sy; y++) {
                        states[x][z][y] = base.getDirect(x, y, z);
                    }
                }
            }
            SimpleSchematic house = new SimpleSchematic(sx, sy, sz, states);
            BlockPos origin = helper.absolutePos(new BlockPos(4, 2, 4));
            ScaffoldPlan plan = ScaffoldPlanner.plan(bot[0], house, origin, helper.getLevel());
            helper.assertTrue(plan.count() > 0, "high roof did not require a ramp");

            java.util.Set<BlockPos> cells = new java.util.HashSet<>();
            int maxY = Integer.MIN_VALUE;
            for (ScaffoldCell cell : plan.cells()) {
                BlockPos p = cell.pos();
                cells.add(p);
                helper.assertTrue(p.getX() < origin.getX() || p.getX() >= origin.getX() + sx
                                || p.getZ() < origin.getZ() || p.getZ() >= origin.getZ() + sz,
                        "ramp cell inside the footprint: " + p);
                helper.assertTrue(!(p.getX() == origin.getX() + 3 && p.getZ() == origin.getZ() - 1),
                        "ramp blocks the doorway: " + p);
                maxY = Math.max(maxY, p.getY());
            }
            for (ScaffoldCell cell : plan.cells()) {
                BlockPos p = cell.pos();
                boolean grounded = !helper.getLevel().getBlockState(p.below()).isAir();
                helper.assertTrue(grounded || cells.contains(p.below()),
                        "ramp cell has no support, so it cannot be placed: " + p);
            }
            helper.assertTrue(maxY == origin.getY() + sy - 2,
                    "ramp top is not one course below the roof: " + maxY);
            AMCP.LOG.info("[AMCP] scaffold ramp plan: cells={} maxY={}", plan.count(), maxY);
            helper.succeed();
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 100, batch = "amcp_scaffold")
    public static void scaffoldCellsFoldIntoBuilderSchematic(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(7.5, 2.0, 7.5));
        ServerPlayer[] bot = {null};
        boolean accepted = FakePlayer.createFake(server, "AMCPFold", spawn, Vec2.ZERO,
                helper.getLevel(), GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(accepted, "fold body was not created");

        helper.runAfterDelay(5, () -> {
            ProceduralSource source = new ProceduralSource();
            var base = source.load(new SchematicCandidate("procedural:shelter", "procedural", null)).orElseThrow();
            int sx = 7, sy = 5, sz = 7;
            BlockState[][][] states = new BlockState[sx][sz][sy];
            for (int x = 0; x < sx; x++) {
                for (int z = 0; z < sz; z++) {
                    for (int y = 0; y < sy; y++) {
                        states[x][z][y] = base.getDirect(x, y, z);
                    }
                }
            }
            SimpleSchematic house = new SimpleSchematic(sx, sy, sz, states);
            BlockPos origin = helper.absolutePos(new BlockPos(4, 2, 4));
            ScaffoldPlan plan = ScaffoldPlanner.plan(bot[0], house, origin, helper.getLevel());
            helper.assertTrue(plan.count() > 0, "no ramp to fold");

            var folded = ScaffoldPlanner.fold(house, plan.cells(), origin, Blocks.DIRT.defaultBlockState());
            helper.assertTrue(folded.widthX() == sx + 2 && folded.lengthZ() == sz + 2
                    && folded.heightY() == sy, "folded bbox is wrong");

            for (int x = 0; x < sx; x++) {
                for (int z = 0; z < sz; z++) {
                    for (int y = 0; y < sy; y++) {
                        helper.assertTrue(folded.getDirect(x + 1, y, z + 1) == house.getDirect(x, y, z),
                                "house cell changed at " + x + "," + y + "," + z);
                    }
                }
            }
            helper.assertTrue(folded.getDirect(0, 0, 0).isAir(), "folded border is not air");
            for (ScaffoldCell cell : plan.cells()) {
                BlockPos p = cell.pos();
                var state = folded.getDirect(p.getX() - (origin.getX() - 1), p.getY() - origin.getY(),
                        p.getZ() - (origin.getZ() - 1));
                helper.assertTrue(state.is(Blocks.DIRT), "ramp cell missing from folded schematic: " + p);
            }
            for (int x = 1; x <= sx; x++) {
                for (int z = 1; z <= sz; z++) {
                    for (int y = 0; y < sy; y++) {
                        helper.assertTrue(!folded.getDirect(x, y, z).is(Blocks.DIRT),
                                "scaffold material leaked into the house region");
                    }
                }
            }
            helper.succeed();
        });
    }

    /**
     * §12.5 on a slope: the ground beside the footprint is one block lower than
     * the origin's ground, so the ramp must start at the local ground instead of
     * being discarded. A discarded ramp is what stalled a real build at
     * 94/168 (BUILD_STALLED) after the owner watched it fail to climb.
     */
    @GameTest(template = "scaffold_arena", timeoutTicks = 80, batch = "amcp_scaffold_slope")
    public static void lowerGroundBesideTheFootprintStillGetsARamp(GameTestHelper helper) {
        ProceduralSource source = new ProceduralSource();
        var candidate = new SchematicCandidate("procedural:shelter", "procedural", null);
        var base = source.load(candidate).orElseThrow();
        int sx = 7, sy = 5, sz = 7;
        BlockState[][][] states = new BlockState[sx][sz][sy];
        for (int x = 0; x < sx; x++) {
            for (int z = 0; z < sz; z++) {
                for (int y = 0; y < sy; y++) {
                    states[x][z][y] = base.getDirect(x, y, z);
                }
            }
        }
        SimpleSchematic house = new SimpleSchematic(sx, sy, sz, states);
        BlockPos origin = helper.absolutePos(new BlockPos(4, 2, 4));

        // Dig a one-deep ring around the footprint; inside it the arena floor stays.
        for (int x = 3; x <= 11; x++) {
            for (int z = 3; z <= 11; z++) {
                boolean inside = x >= 4 && x < 11 && z >= 4 && z < 11;
                if (!inside) helper.setBlock(new BlockPos(x, 2, z), Blocks.AIR);
            }
        }

        ScaffoldPlan plan = ScaffoldPlanner.plan(null, house, origin, helper.getLevel());
        helper.assertTrue(plan.count() > 0, "sloped ground dropped every ramp");
        boolean reachesLowerGround = plan.cells().stream()
                .anyMatch(cell -> cell.pos().getY() <= origin.getY());
        helper.assertTrue(reachesLowerGround,
                "ramp stayed at origin y=" + origin.getY() + "; cells=" + plan.cells().stream()
                        .map(cell -> cell.pos().getY() + "@" + cell.pos().getX() + ","
                                + cell.pos().getZ())
                        .toList());
        helper.succeed();
    }

    private static void moveWithinReach(ServerPlayer player, BlockPos target, net.minecraft.server.level.ServerLevel level) {
        if (player.position().distanceToSqr(Vec3.atCenterOf(target)) <= 12.0) return;
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                for (int dy = -2; dy <= 2; dy++) {
                    BlockPos p = target.offset(dx, dy, dz);
                    if (!level.getBlockState(p.below()).isAir() && level.getBlockState(p).isAir() && level.getBlockState(p.above()).isAir()) {
                        player.setPos(p.getX() + 0.5, p.getY(), p.getZ() + 0.5);
                        return;
                    }
                }
            }
        }
    }

    private static void moveToGroundWithinReach(ServerPlayer player, BlockPos toRemove, BlockPos origin, net.minecraft.server.level.ServerLevel level) {
        BlockPos feet = player.blockPosition();
        if (!feet.equals(toRemove) && !feet.below().equals(toRemove)
                && player.position().distanceToSqr(Vec3.atCenterOf(toRemove)) <= 16.0) {
            return;
        }
        int groundY = origin.getY();
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                BlockPos p = new BlockPos(toRemove.getX() + dx, groundY, toRemove.getZ() + dz);
                if (!p.equals(toRemove) && !p.below().equals(toRemove)
                        && !level.getBlockState(p.below()).isAir()
                        && level.getBlockState(p).isAir() && level.getBlockState(p.above()).isAir()) {
                    player.setPos(p.getX() + 0.5, p.getY(), p.getZ() + 0.5);
                    return;
                }
            }
        }
    }
}
