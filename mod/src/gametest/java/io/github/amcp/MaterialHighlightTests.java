package io.github.amcp;

import dev.anvilcraft.rg.sd.entity.FakePlayer;
import io.github.amcp.mind.ActionTools;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.Sheep;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BarrelBlockEntity;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.concurrent.CompletableFuture;

/**
 * Vx4 Phase 3 GameTests for unlimited multi-material highlight radar,
 * freshness pruning, registry inspection, and search tools.
 */
@GameTestHolder(AMCP.MODID)
@PrefixGameTestTemplate(false)
public final class MaterialHighlightTests {

    @GameTest(template = "scaffold_arena", timeoutTicks = 180, batch = "amcp_highlight_multi")
    public static void unlimitedMultiMaterialHighlightEngineReturnsCoordsAndPrunesBrokenBlocks(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        BlockPos amethystPos = helper.absolutePos(new BlockPos(2, 3, 2));
        BlockPos logPos = helper.absolutePos(new BlockPos(6, 3, 2));
        BlockPos goldOrePos = helper.absolutePos(new BlockPos(2, 3, 6));
        BlockPos lanternPos = helper.absolutePos(new BlockPos(6, 3, 6));
        BlockPos benchPos = helper.absolutePos(new BlockPos(4, 3, 6));
        BlockPos dropPos = helper.absolutePos(new BlockPos(5, 3, 4));
        BlockPos sheepPos = helper.absolutePos(new BlockPos(3, 3, 5));

        for (int x = 1; x <= 7; x++) {
            for (int z = 1; z <= 7; z++) {
                helper.setBlock(new BlockPos(x, 2, z), Blocks.STONE);
                helper.setBlock(new BlockPos(x, 3, z), Blocks.AIR);
                helper.setBlock(new BlockPos(x, 4, z), Blocks.AIR);
            }
        }
        level.setBlockAndUpdate(amethystPos, Blocks.AMETHYST_CLUSTER.defaultBlockState());
        level.setBlockAndUpdate(logPos, Blocks.CHERRY_LOG.defaultBlockState());
        level.setBlockAndUpdate(goldOrePos, Blocks.GOLD_ORE.defaultBlockState());
        level.setBlockAndUpdate(lanternPos, Blocks.LANTERN.defaultBlockState());
        level.setBlockAndUpdate(benchPos, Blocks.CRAFTING_TABLE.defaultBlockState());

        Sheep sheep = EntityType.SHEEP.create(level);
        helper.assertTrue(sheep != null, "failed to create test sheep");
        sheep.moveTo(sheepPos.getX() + 0.5, sheepPos.getY(), sheepPos.getZ() + 0.5, 0.0f, 0.0f);
        level.addFreshEntity(sheep);

        ItemEntity rawGoldDrop = new ItemEntity(level, dropPos.getX() + 0.5, dropPos.getY() + 0.2, dropPos.getZ() + 0.5,
                new ItemStack(Items.RAW_GOLD, 2));
        rawGoldDrop.setPickUpDelay(32767);
        rawGoldDrop.setDeltaMovement(Vec3.ZERO);
        level.addFreshEntity(rawGoldDrop);

        Vec3 spawn = helper.absoluteVec(new Vec3(4.5, 3.0, 4.5));
        ServerPlayer[] bot = {null};
        CharacterRuntime[] runtime = {null};
        CompletableFuture<String>[] asyncWorkflow = new CompletableFuture[1];

        boolean created = FakePlayer.createFake(server, "AMCPHighlightBot", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    AMCP.REGISTRY.bind(fake, "HighlightBot", true);
                    runtime[0] = AMCP.REGISTRY.byBody(fake.getUUID());
                });
        helper.assertTrue(created && bot[0] != null && runtime[0] != null, "highlight bot failed to spawn");

        helper.runAfterDelay(5, () -> {
            var tools = new ActionTools(runtime[0]);
            asyncWorkflow[0] = CompletableFuture.supplyAsync(() -> {
                String mount6 = tools.highlightWatch(
                        "minecraft:amethyst_cluster, #minecraft:logs, minecraft:gold_ore, minecraft:lantern, entity:minecraft:sheep, minecraft:raw_gold",
                        32);
                String mount7 = tools.highlightWatch("minecraft:crafting_table", 32);
                int countAfter7 = runtime[0].highlightEngine().watchedCount();
                String radarBeforeBreak = runtime[0].highlightRadarSummary();

                // Verify server-thread block breaking is pruned on next query
                return mount6 + "\n===\n" + mount7 + "\nCOUNT=" + countAfter7 + "\nRADAR=" + radarBeforeBreak;
            });
        });

        boolean[] phase2Done = {false};
        CompletableFuture<String>[] phase2Query = new CompletableFuture[1];

        helper.succeedWhen(() -> {
            if (runtime[0] == null || asyncWorkflow[0] == null) {
                helper.fail("waiting for highlight setup");
                return;
            }
            AMCP.REGISTRY.tickServer();
            if (!asyncWorkflow[0].isDone()) {
                helper.fail("waiting for phase 1 highlight watch");
                return;
            }
            if (!phase2Done[0]) {
                String out1 = asyncWorkflow[0].join();
                helper.assertTrue(out1.contains("COUNT=7"),
                        "expected 7 simultaneous highlight targets, got: " + out1);
                helper.assertTrue(out1.contains("BLOCK@" + amethystPos.getX() + "," + amethystPos.getY() + "," + amethystPos.getZ()),
                        "missing amethyst cluster coordinate: " + out1);
                helper.assertTrue(out1.contains("BLOCK@" + logPos.getX() + "," + logPos.getY() + "," + logPos.getZ()),
                        "missing #minecraft:logs coordinate: " + out1);
                helper.assertTrue(out1.contains("BLOCK@" + goldOrePos.getX() + "," + goldOrePos.getY() + "," + goldOrePos.getZ()),
                        "missing gold_ore coordinate: " + out1);
                helper.assertTrue(out1.contains("BLOCK@" + benchPos.getX() + "," + benchPos.getY() + "," + benchPos.getZ()),
                        "missing stacked 7th target crafting_table coordinate: " + out1);
                helper.assertTrue(out1.contains("ENTITY@" + sheepPos.getX()),
                        "missing entity:minecraft:sheep coordinate: " + out1);
                helper.assertTrue(out1.contains("DROP@" + dropPos.getX()),
                        "missing raw_gold dropped item coordinate: " + out1);

                // Break amethyst cluster and validate staleness pruning & unwatch
                level.setBlockAndUpdate(amethystPos, Blocks.AIR.defaultBlockState());
                var tools = new ActionTools(runtime[0]);
                phase2Query[0] = CompletableFuture.supplyAsync(() -> {
                    String afterBreak = tools.highlightQuery("amethyst_cluster", 6);
                    String unwatch2 = tools.highlightUnwatch("minecraft:gold_ore, entity:minecraft:sheep");
                    int countAfter2 = runtime[0].highlightEngine().watchedCount();
                    String unwatchAll = tools.highlightUnwatch("all");
                    int countFinal = runtime[0].highlightEngine().watchedCount();
                    String radarFinal = runtime[0].highlightRadarSummary();
                    return afterBreak + "||" + unwatch2 + "||C2=" + countAfter2
                            + "||" + unwatchAll + "||CF=" + countFinal + "||RF=" + radarFinal;
                });
                phase2Done[0] = true;
                helper.fail("running phase 2 highlight prune/unwatch");
                return;
            }
            if (phase2Query[0] == null || !phase2Query[0].isDone()) {
                helper.fail("waiting for phase 2 highlight prune/unwatch");
                return;
            }
            try {
                String out2 = phase2Query[0].join();
                helper.assertFalse(out2.contains("BLOCK@" + amethystPos.getX() + "," + amethystPos.getY() + "," + amethystPos.getZ()),
                        "broken amethyst cluster must be pruned from highlight query: " + out2);
                helper.assertTrue(out2.contains("C2=5"), "expected 5 targets remaining after unwatch 2, got: " + out2);
                helper.assertTrue(out2.contains("CF=0"), "expected 0 targets after unwatch all, got: " + out2);
                helper.assertTrue(out2.endsWith("||RF="), "expected empty radar summary after clear, got: " + out2);
            } finally {
                sheep.discard();
                rawGoldDrop.discard();
                AMCP.REGISTRY.remove(bot[0].getUUID());
            }
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 120, batch = "amcp_inspect_registry")
    public static void inspectBlockAndSearchRegistryWorkAcrossTagsCapsAndRecipes(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        for (int x = 1; x <= 6; x++) {
            for (int z = 1; z <= 6; z++) {
                helper.setBlock(new BlockPos(x, 2, z), Blocks.STONE);
                helper.setBlock(new BlockPos(x, 3, z), Blocks.AIR);
            }
        }
        BlockPos barrelPos = helper.absolutePos(new BlockPos(4, 3, 2));
        BlockPos furnacePos = helper.absolutePos(new BlockPos(2, 3, 2));
        level.setBlockAndUpdate(barrelPos, Blocks.BARREL.defaultBlockState());
        level.setBlockAndUpdate(furnacePos, Blocks.BLAST_FURNACE.defaultBlockState());
        BarrelBlockEntity barrelBe = (BarrelBlockEntity) level.getBlockEntity(barrelPos);
        helper.assertTrue(barrelBe != null, "barrel missing");
        barrelBe.setItem(0, new ItemStack(Items.CHERRY_LOG, 3));

        Vec3 spawn = helper.absoluteVec(new Vec3(3.5, 3.0, 3.5));
        ServerPlayer[] bot = {null};
        CharacterRuntime[] runtime = {null};
        CompletableFuture<String>[] asyncInspect = new CompletableFuture[1];

        boolean created = FakePlayer.createFake(server, "AMCPInspectBot", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    AMCP.REGISTRY.bind(fake, "InspectBot", true);
                    runtime[0] = AMCP.REGISTRY.byBody(fake.getUUID());
                });
        helper.assertTrue(created && bot[0] != null && runtime[0] != null, "inspect bot failed to spawn");

        helper.runAfterDelay(5, () -> {
            var tools = new ActionTools(runtime[0]);
            asyncInspect[0] = CompletableFuture.supplyAsync(() -> {
                String b1 = tools.inspectBlock(barrelPos.getX(), barrelPos.getY(), barrelPos.getZ());
                String b2 = tools.inspectBlock(furnacePos.getX(), furnacePos.getY(), furnacePos.getZ());
                String reg1 = tools.searchRegistry("amethyst", "all", 10);
                String regTag = tools.searchRegistry("#minecraft:logs", "block", 5);
                String recipe = tools.lookupRecipe("minecraft:iron_ingot");
                var parsed = MaterialHighlightEngine.parseTargetList("create:zinc_ore, #c:ores, entity:minecraft:sheep");
                helper.assertTrue(parsed.size() == 3 && "#c:ores".equals(parsed.get(1)),
                        "target list parser failed: " + parsed);
                return b1 + "\n" + b2 + "\n" + reg1 + "\n" + regTag + "\n" + recipe;
            });
        });

        helper.succeedWhen(() -> {
            if (runtime[0] == null || asyncInspect[0] == null) {
                helper.fail("waiting for inspect setup");
                return;
            }
            AMCP.REGISTRY.tickServer();
            helper.assertTrue(asyncInspect[0].isDone(), "waiting for async inspect/search");
            try {
                String res = asyncInspect[0].join();
                helper.assertTrue(res.contains("minecraft:barrel") && res.contains("cherry_log=3"),
                        "inspectBlock missing barrel info/contents: " + res);
                helper.assertTrue(res.contains("minecraft:blast_furnace") && res.contains("pickaxe") && res.contains("Menu"),
                        "inspectBlock missing blast_furnace tool/menu caps: " + res);
                helper.assertTrue(res.contains("amethyst_shard") || res.contains("amethyst_cluster"),
                        "searchRegistry missing amethyst entries: " + res);
                helper.assertTrue(res.contains("block_tag:#minecraft:logs"),
                        "searchRegistry missing #minecraft:logs tag: " + res);
                helper.assertTrue(res.contains("iron_ingot"),
                        "recipe lookup missing iron_ingot: " + res);
            } finally {
                AMCP.REGISTRY.remove(bot[0].getUUID());
            }
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 120, batch = "amcp_highlight_automount")
    public static void ensureDefaultWatchlistMountsOresAndSurvivesAbsentModNamespace(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        for (int x = 1; x <= 6; x++) {
            for (int z = 1; z <= 6; z++) {
                helper.setBlock(new BlockPos(x, 2, z), Blocks.STONE);
                helper.setBlock(new BlockPos(x, 3, z), Blocks.AIR);
            }
        }
        BlockPos orePos = helper.absolutePos(new BlockPos(5, 3, 3));
        level.setBlockAndUpdate(orePos, Blocks.DIAMOND_ORE.defaultBlockState());

        Vec3 spawn = helper.absoluteVec(new Vec3(3.5, 3.0, 3.5));
        ServerPlayer[] bot = {null};
        CharacterRuntime[] runtime = {null};
        @SuppressWarnings("unchecked")
        CompletableFuture<String>[] queryFuture = new CompletableFuture[]{null};

        boolean created = FakePlayer.createFake(server, "AMCPAutoWatch", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    AMCP.REGISTRY.bind(fake, "AutoWatchBot", true);
                    runtime[0] = AMCP.REGISTRY.byBody(fake.getUUID());
                });
        helper.assertTrue(created && bot[0] != null && runtime[0] != null, "auto-watch bot failed to spawn");

        helper.runAfterDelay(5, () -> {
            int added = runtime[0].highlightEngine().ensureDefaultWatchlist(bot[0]);
            helper.assertTrue(added >= 1, "ensureDefaultWatchlist should mount at least #c:ores, added=" + added);
            helper.assertTrue(runtime[0].highlightEngine().ensureDefaultWatchlist(bot[0]) == 0,
                    "ensureDefaultWatchlist should be idempotent within the same dimension");
        });

        helper.succeedWhen(() -> {
            if (runtime[0] == null) {
                helper.fail("waiting for auto-watch setup");
                return;
            }
            AMCP.REGISTRY.tickServer();
            if (runtime[0].highlightEngine().watchedCount() == 0) {
                helper.fail("waiting for ensureDefaultWatchlist mount");
                return;
            }
            if (queryFuture[0] == null) {
                if (!runtime[0].highlightRadarSummary().contains("BLOCK@" + orePos.getX() + "," + orePos.getY() + "," + orePos.getZ())) {
                    helper.fail("waiting for incremental chunk scan of auto-mounted #c:ores");
                    return;
                }
                ActionTools tools = new ActionTools(runtime[0]);
                queryFuture[0] = CompletableFuture.supplyAsync(() -> tools.highlightQuery("#c:ores", 4));
                helper.fail("started highlightQuery check");
                return;
            }
            if (!queryFuture[0].isDone()) {
                helper.fail("waiting for highlightQuery result");
                return;
            }
            try {
                String res = queryFuture[0].join();
                helper.assertTrue(res.contains("#c:ores")
                                && res.contains("BLOCK@" + orePos.getX() + "," + orePos.getY() + "," + orePos.getZ()),
                        "expected auto-mounted #c:ores to detect diamond_ore at " + orePos.toShortString() + ", got: " + res);
                // Real-time invalidation on block break must drop stale cached coords before next 40t sweep.
                level.setBlockAndUpdate(orePos, Blocks.AIR.defaultBlockState());
                runtime[0].highlightEngine().invalidateBlock(level, bot[0], orePos);
                String summaryAfter = runtime[0].highlightRadarSummary();
                helper.assertFalse(summaryAfter.contains("BLOCK@" + orePos.getX() + "," + orePos.getY() + "," + orePos.getZ()),
                        "invalidateBlock did not immediately clear stale coordinate from radar summary: " + summaryAfter);
                helper.assertTrue(runtime[0].highlightEngine().nearestBlockHit(bot[0], "#c:ores") == null,
                        "nearestBlockHit still returned invalidated broken ore block");
            } finally {
                AMCP.REGISTRY.remove(bot[0].getUUID());
            }
        });
    }
}
