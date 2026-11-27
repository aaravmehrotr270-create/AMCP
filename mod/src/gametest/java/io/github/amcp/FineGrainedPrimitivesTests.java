package io.github.amcp;

import dev.anvilcraft.rg.sd.entity.FakePlayer;
import com.player2.playerengine.tasks.cooking.resolver.CookingRecipeAccessImpl;
import com.player2.playerengine.tasks.crafting.CraftingTableLocator;
import com.player2.playerengine.tasks.crafting.resolver.IngredientInspectorImpl;
import com.player2.playerengine.tasks.crafting.resolver.MaterialResolver;
import com.player2.playerengine.tasks.crafting.resolver.RecipeAccess;
import com.player2.playerengine.tasks.crafting.resolver.RecipeAccessImpl;
import com.player2.playerengine.tasks.crafting.resolver.ResolverResult;
import io.github.amcp.mind.ActionTools;
import io.github.amcp.mind.ChatTools;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.Cow;
import net.minecraft.world.entity.animal.Sheep;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/**
 * Vx4 Phase 4 GameTests for fine-grained player-equivalent action primitives:
 * {@code mineBlock}, {@code digArea}, {@code eat}, {@code interactEntity}, and
 * {@code openMenu}/{@code clickMenuSlot}/{@code closeMenu} + {@code stopAll} menu cleanup.
 */
@GameTestHolder(AMCP.MODID)
@PrefixGameTestTemplate(false)
public final class FineGrainedPrimitivesTests {

    private static void resetFlatFloor(GameTestHelper helper) {
        for (int x = 1; x <= 7; x++) {
            for (int z = 1; z <= 7; z++) {
                helper.setBlock(new BlockPos(x, 2, z), Blocks.STONE);
                for (int y = 3; y <= 5; y++) {
                    helper.setBlock(new BlockPos(x, y, z), Blocks.AIR);
                }
            }
        }
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 160, batch = "amcp_prim_mine")
    public static void mineBlockBreaksTargetAndCollectsDrop(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        resetFlatFloor(helper);
        BlockPos targetAbs = helper.absolutePos(new BlockPos(4, 3, 3));
        level.setBlockAndUpdate(targetAbs, Blocks.OAK_PLANKS.defaultBlockState());

        ServerPlayer[] bot = {null};
        CharacterRuntime[] rt = {null};
        @SuppressWarnings("unchecked")
        CompletableFuture<String>[] future = new CompletableFuture[]{null};

        boolean spawned = FakePlayer.createFake(level.getServer(), "AMCPPrimMine",
                helper.absoluteVec(new Vec3(3.5, 3.0, 3.5)), Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(spawned, "bot body not created");

        helper.runAfterDelay(5, () -> {
            bot[0].getInventory().clearContent();
            bot[0].getInventory().setItem(9, new ItemStack(Items.IRON_AXE, 1));
            AMCP.REGISTRY.bind(bot[0], ServerHooks.BOT_NAME, true);
            rt[0] = AMCP.REGISTRY.primary();
            ActionTools tools = new ActionTools(rt[0]);
            future[0] = CompletableFuture.supplyAsync(() ->
                    tools.mineBlock(targetAbs.getX(), targetAbs.getY(), targetAbs.getZ()));
        });

        helper.succeedWhen(() -> {
            if (rt[0] == null || future[0] == null) {
                helper.fail("waiting for mineBlock setup");
                return;
            }
            AMCP.REGISTRY.tickServer();
            helper.assertTrue(future[0].isDone(), "waiting for mineBlock completion");
            try {
                String res = future[0].join();
                helper.assertTrue(res.startsWith("SUCCEEDED"), "mineBlock failed: " + res);
                helper.assertTrue(level.getBlockState(targetAbs).isAir(),
                        "target block still present: " + level.getBlockState(targetAbs));
                helper.assertTrue(bot[0].getInventory().countItem(Items.OAK_PLANKS) >= 1,
                        "oak_planks drop not collected into inventory");
                helper.assertTrue(rt[0].resourceLock().ownerOf(BodyResourceLock.Slot.MAINHAND) == null,
                        "MAINHAND lock leaked: " + rt[0].resourceLock().ownerOf(BodyResourceLock.Slot.MAINHAND));
            } finally {
                AMCP.REGISTRY.remove(bot[0].getUUID());
            }
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 220, batch = "amcp_prim_area")
    public static void digAreaClearsBoundedBoxTopDown(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        resetFlatFloor(helper);
        List<BlockPos> cells = new ArrayList<>();
        for (int y = 3; y <= 4; y++) {
            for (int x = 3; x <= 4; x++) {
                for (int z = 4; z <= 5; z++) {
                    BlockPos abs = helper.absolutePos(new BlockPos(x, y, z));
                    level.setBlockAndUpdate(abs, Blocks.DIRT.defaultBlockState());
                    cells.add(abs);
                }
            }
        }
        BlockPos p1 = cells.get(0);
        BlockPos p2 = cells.get(cells.size() - 1);

        ServerPlayer[] bot = {null};
        CharacterRuntime[] rt = {null};
        @SuppressWarnings("unchecked")
        CompletableFuture<String>[] future = new CompletableFuture[]{null};

        boolean spawned = FakePlayer.createFake(level.getServer(), "AMCPPrimArea",
                helper.absoluteVec(new Vec3(3.5, 3.0, 2.5)), Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(spawned, "bot body not created");

        helper.runAfterDelay(5, () -> {
            bot[0].getInventory().clearContent();
            bot[0].getInventory().setItem(0, new ItemStack(Items.DIAMOND_SHOVEL, 1));
            AMCP.REGISTRY.bind(bot[0], ServerHooks.BOT_NAME, true);
            rt[0] = AMCP.REGISTRY.primary();
            ActionTools tools = new ActionTools(rt[0]);
            future[0] = CompletableFuture.supplyAsync(() ->
                    tools.digArea(p1.getX(), p1.getY(), p1.getZ(), p2.getX(), p2.getY(), p2.getZ()));
        });

        helper.succeedWhen(() -> {
            if (rt[0] == null || future[0] == null) {
                helper.fail("waiting for digArea setup");
                return;
            }
            AMCP.REGISTRY.tickServer();
            helper.assertTrue(future[0].isDone(), "waiting for digArea completion");
            try {
                String res = future[0].join();
                helper.assertTrue(res.startsWith("SUCCEEDED"), "digArea failed: " + res);
                for (BlockPos abs : cells) {
                    helper.assertTrue(level.getBlockState(abs).isAir(),
                            "cell not cleared at " + abs.toShortString() + ": " + level.getBlockState(abs));
                }
                helper.assertTrue(rt[0].resourceLock().ownerOf(BodyResourceLock.Slot.MAINHAND) == null,
                        "MAINHAND lock leaked after digArea");
            } finally {
                AMCP.REGISTRY.remove(bot[0].getUUID());
            }
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 140, batch = "amcp_prim_eat")
    public static void eatConsumesFoodAndRestoresHunger(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        resetFlatFloor(helper);

        ServerPlayer[] bot = {null};
        CharacterRuntime[] rt = {null};
        @SuppressWarnings("unchecked")
        CompletableFuture<String>[] future = new CompletableFuture[]{null};

        boolean spawned = FakePlayer.createFake(level.getServer(), "AMCPPrimEat",
                helper.absoluteVec(new Vec3(3.5, 3.0, 3.5)), Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(spawned, "bot body not created");

        helper.runAfterDelay(5, () -> {
            bot[0].getInventory().clearContent();
            bot[0].getInventory().setItem(10, new ItemStack(Items.COOKED_BEEF, 2));
            // Use 17 (<20) so SafetyGovernor (<=16) does not preempt, proving ActionTools.eat works cleanly.
            bot[0].getFoodData().setFoodLevel(17);
            AMCP.REGISTRY.bind(bot[0], ServerHooks.BOT_NAME, true);
            rt[0] = AMCP.REGISTRY.primary();
            ActionTools tools = new ActionTools(rt[0]);
            future[0] = CompletableFuture.supplyAsync(() -> tools.eat("cooked_beef"));
        });

        helper.succeedWhen(() -> {
            if (rt[0] == null || future[0] == null) {
                helper.fail("waiting for eat setup");
                return;
            }
            AMCP.REGISTRY.tickServer();
            helper.assertTrue(future[0].isDone(), "waiting for eat completion");
            try {
                String res = future[0].join();
                helper.assertTrue(res.startsWith("SUCCEEDED"), "eat failed: " + res);
                helper.assertTrue(bot[0].getFoodData().getFoodLevel() == 20,
                        "expected food restored to 20, got " + bot[0].getFoodData().getFoodLevel());
                helper.assertTrue(bot[0].getInventory().countItem(Items.COOKED_BEEF) == 1,
                        "expected 1 cooked_beef left, got " + bot[0].getInventory().countItem(Items.COOKED_BEEF));
                helper.assertTrue(rt[0].resourceLock().ownerOf(BodyResourceLock.Slot.MAINHAND) == null,
                        "MAINHAND lock leaked after eat");
            } finally {
                AMCP.REGISTRY.remove(bot[0].getUUID());
            }
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 140, batch = "amcp_prim_entity")
    public static void interactEntityShearsSheep(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        resetFlatFloor(helper);
        Sheep sheep = EntityType.SHEEP.create(level);
        helper.assertTrue(sheep != null, "failed to create test sheep");
        Vec3 sheepPos = helper.absoluteVec(new Vec3(4.5, 3.0, 3.5));
        sheep.moveTo(sheepPos.x, sheepPos.y, sheepPos.z, 0.0f, 0.0f);
        sheep.setColor(DyeColor.WHITE);
        sheep.setSheared(false);
        sheep.setNoAi(true);
        level.addFreshEntity(sheep);

        ServerPlayer[] bot = {null};
        CharacterRuntime[] rt = {null};
        @SuppressWarnings("unchecked")
        CompletableFuture<String>[] future = new CompletableFuture[]{null};

        boolean spawned = FakePlayer.createFake(level.getServer(), "AMCPPrimEntity",
                helper.absoluteVec(new Vec3(3.5, 3.0, 3.5)), Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(spawned, "bot body not created");

        helper.runAfterDelay(5, () -> {
            bot[0].getInventory().clearContent();
            bot[0].getInventory().setItem(9, new ItemStack(Items.SHEARS, 1));
            AMCP.REGISTRY.bind(bot[0], ServerHooks.BOT_NAME, true);
            rt[0] = AMCP.REGISTRY.primary();
            ActionTools tools = new ActionTools(rt[0]);
            future[0] = CompletableFuture.supplyAsync(() ->
                    tools.interactEntity("minecraft:sheep", "minecraft:shears"));
        });

        helper.succeedWhen(() -> {
            if (rt[0] == null || future[0] == null) {
                helper.fail("waiting for interactEntity setup");
                return;
            }
            AMCP.REGISTRY.tickServer();
            helper.assertTrue(future[0].isDone(), "waiting for interactEntity completion");
            try {
                String res = future[0].join();
                helper.assertTrue(res.startsWith("SUCCEEDED"), "interactEntity failed: " + res);
                helper.assertTrue(sheep.isSheared(), "sheep was not sheared by interactEntity");
                helper.assertTrue(res.contains("white_wool+"),
                        "Expected interactEntity to report collected wool delta, got: " + res);
                helper.assertTrue(bot[0].getInventory().countItem(Items.WHITE_WOOL) >= 1,
                        "Expected sheared wool to be collected into bot inventory");
                helper.assertTrue(rt[0].resourceLock().ownerOf(BodyResourceLock.Slot.MAINHAND) == null,
                        "MAINHAND lock leaked after interactEntity");
            } finally {
                AMCP.REGISTRY.remove(bot[0].getUUID());
            }
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 180, batch = "amcp_prim_menu")
    public static void openClickCloseMenuAndStopAllCleanup(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        resetFlatFloor(helper);
        BlockPos chestAbs = helper.absolutePos(new BlockPos(4, 3, 3));
        level.setBlockAndUpdate(chestAbs, Blocks.CHEST.defaultBlockState());
        if (level.getBlockEntity(chestAbs) instanceof ChestBlockEntity chest) {
            chest.setItem(0, new ItemStack(Items.IRON_INGOT, 5));
            chest.setItem(1, new ItemStack(Items.DIAMOND, 2));
            chest.setChanged();
        }

        ServerPlayer[] bot = {null};
        CharacterRuntime[] rt = {null};
        @SuppressWarnings("unchecked")
        CompletableFuture<String>[] future = new CompletableFuture[]{null};

        boolean spawned = FakePlayer.createFake(level.getServer(), "AMCPPrimMenu",
                helper.absoluteVec(new Vec3(3.5, 3.0, 3.5)), Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(spawned, "bot body not created");

        helper.runAfterDelay(5, () -> {
            bot[0].getInventory().clearContent();
            AMCP.REGISTRY.bind(bot[0], ServerHooks.BOT_NAME, true);
            rt[0] = AMCP.REGISTRY.primary();
            ActionTools tools = new ActionTools(rt[0]);
            future[0] = CompletableFuture.supplyAsync(() -> {
                String open1 = tools.openMenu(chestAbs.getX(), chestAbs.getY(), chestAbs.getZ());
                String click1 = tools.clickMenuSlot(0, 0, "QUICK_MOVE");
                String menuOwnerWhileOpen = rt[0].resourceLock().ownerOf(BodyResourceLock.Slot.MENU);
                boolean menuOpenMid = bot[0].containerMenu != bot[0].inventoryMenu;
                String close1 = tools.closeMenu();
                String menuOwnerAfterClose = rt[0].resourceLock().ownerOf(BodyResourceLock.Slot.MENU);
                boolean menuClosedAfterClose = bot[0].containerMenu == bot[0].inventoryMenu;

                String open2 = tools.openMenu(chestAbs.getX(), chestAbs.getY(), chestAbs.getZ());
                boolean openedSecondTime = bot[0].containerMenu != bot[0].inventoryMenu;
                rt[0].stopAll();
                return open1 + "\n|" + click1 + "\n|lockMid=" + menuOwnerWhileOpen
                        + ",openMid=" + menuOpenMid
                        + ",close1=" + close1
                        + ",lockAfterClose=" + menuOwnerAfterClose
                        + ",closedAfterClose=" + menuClosedAfterClose
                        + ",open2=" + open2
                        + ",openedSecondTime=" + openedSecondTime;
            });
        });

        helper.succeedWhen(() -> {
            if (rt[0] == null || future[0] == null) {
                helper.fail("waiting for openMenu test setup");
                return;
            }
            AMCP.REGISTRY.tickServer();
            helper.assertTrue(future[0].isDone(), "waiting for menu sequence completion");
            try {
                String res = future[0].join();
                helper.assertTrue(res.contains("[0]=minecraft:iron_ingot*5"),
                        "openMenu did not list chest slot 0: " + res);
                helper.assertTrue(res.contains("lockMid=interact.menu") && res.contains("openMid=true"),
                        "persistent menu lock not held while menu open: " + res);
                helper.assertTrue(bot[0].getInventory().countItem(Items.IRON_INGOT) == 5,
                        "QUICK_MOVE click did not move iron_ingot into bot inventory: " + res);
                helper.assertTrue(res.contains("lockAfterClose=null") && res.contains("closedAfterClose=true"),
                        "closeMenu did not release MENU lock cleanly: " + res);
                helper.assertTrue(res.contains("openedSecondTime=true"),
                        "second openMenu did not open chest menu: " + res);
                helper.assertTrue(bot[0].containerMenu == bot[0].inventoryMenu,
                        "stopAll did not close persistent containerMenu");
                helper.assertTrue(rt[0].resourceLock().ownerOf(BodyResourceLock.Slot.MENU) == null,
                        "stopAll leaked MENU lock");
            } finally {
                AMCP.REGISTRY.remove(bot[0].getUUID());
            }
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 60, batch = "amcp_prim_craft_modcompat")
    public static void modpackCraftingPrefersFundedVanillaOverAltRecipe(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        ServerPlayer[] bot = {null};
        boolean spawned = FakePlayer.createFake(level.getServer(), "AMCPCraftCompat",
                helper.absoluteVec(new Vec3(3.5, 3.0, 3.5)), Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(spawned, "bot body not created");

        try {
            bot[0].getInventory().clearContent();
            bot[0].getInventory().setItem(0, new ItemStack(Items.OAK_LOG, 12));
            AMCP.REGISTRY.bind(bot[0], ServerHooks.BOT_NAME, true);
            CharacterRuntime rt = AMCP.REGISTRY.primary();
            rt.controller().getItemStorage().registerSlotAction();

            RecipeAccessImpl delegate = new RecipeAccessImpl();
            Ingredient blueIce = Ingredient.of(Items.BLUE_ICE);
            ShapelessRecipe altModTableRecipe = new ShapelessRecipe(
                    "minecraft:crafting_table", CraftingBookCategory.MISC,
                    new ItemStack(Items.CRAFTING_TABLE, 1),
                    NonNullList.of(Ingredient.EMPTY, blueIce, blueIce, blueIce, blueIce));
            Ingredient anyPlanks = Ingredient.of(ItemTags.PLANKS);
            ShapelessRecipe vanillaTableRecipe = new ShapelessRecipe(
                    "minecraft:crafting_table", CraftingBookCategory.MISC,
                    new ItemStack(Items.CRAFTING_TABLE, 1),
                    NonNullList.of(Ingredient.EMPTY, anyPlanks, anyPlanks, anyPlanks, anyPlanks));

            RecipeAccess compatStub = new RecipeAccess() {
                @Override
                public List<CraftingRecipe> getCraftingRecipes(RecipeManager mgr) {
                    return delegate.getCraftingRecipes(mgr);
                }

                @Override
                public Optional<CraftingRecipe> selectRecipeForResult(RecipeManager mgr, Item target, RegistryAccess registries) {
                    return delegate.selectRecipeForResult(mgr, target, registries);
                }

                @Override
                public List<CraftingRecipe> recipesForResult(RecipeManager mgr, Item target, RegistryAccess registries) {
                    if (target == Items.CRAFTING_TABLE) {
                        // Put unfunded mod-locked recipe first, mirroring aether:skyroot_crafting_table before vanilla.
                        return List.of(altModTableRecipe, vanillaTableRecipe);
                    }
                    return delegate.recipesForResult(mgr, target, registries);
                }

                @Override
                public int outputCountOf(CraftingRecipe recipe, RegistryAccess registries) {
                    return delegate.outputCountOf(recipe, registries);
                }

                @Override
                public NonNullList<ItemStack> getRemainingItems(CraftingRecipe recipe, List<ItemStack> slotContents,
                                                                int width, int height, RegistryAccess registries) {
                    return delegate.getRemainingItems(recipe, slotContents, width, height, registries);
                }
            };

            MaterialResolver resolver = new MaterialResolver(
                    new IngredientInspectorImpl(), compatStub, new CookingRecipeAccessImpl());
            ResolverResult fundedPlan = resolver.resolveBudget(rt.controller(),
                    List.of(new MaterialResolver.BudgetTarget(Items.CRAFTING_TABLE, 1)));
            helper.assertTrue(fundedPlan.status() == ResolverResult.Status.NEEDS_WORK,
                    "Expected NEEDS_WORK when holding oak_log=12, got " + fundedPlan.status() + " reason=" + fundedPlan.failureReason());
            helper.assertTrue(fundedPlan.externalNeeded().isEmpty(),
                    "Expected zero external materials when holding oak_log=12, got " + fundedPlan.externalNeeded());

            bot[0].getInventory().clearContent();
            rt.controller().getItemStorage().registerSlotAction();
            ResolverResult emptyPlan = resolver.resolveBudget(rt.controller(),
                    List.of(new MaterialResolver.BudgetTarget(Items.CRAFTING_TABLE, 1)));
            boolean demandsModLocked = emptyPlan.externalNeeded().stream()
                    .anyMatch(t -> t.matches(Items.BLUE_ICE));
            helper.assertTrue(!demandsModLocked,
                    "Expected empty-inventory fallback to avoid mod-locked recipe ingredient, got " + emptyPlan.externalNeeded());

            helper.assertTrue(CraftingTableLocator.matchesStationState(
                    Blocks.CRAFTING_TABLE.defaultBlockState(), Blocks.CRAFTING_TABLE),
                    "Expected vanilla crafting table block match");
            helper.assertTrue(CraftingTableLocator.matchesAnyTarget(
                    new Block[]{Blocks.CRAFTING_TABLE}, Blocks.CRAFTING_TABLE.defaultBlockState()),
                    "Expected matchesAnyTarget crafting table match");
            helper.succeed();
        } finally {
            AMCP.REGISTRY.remove(bot[0].getUUID());
        }
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 40, batch = "amcp_prim_modpack_bridges")
    public static void modpackQuestAndPlayerBridgesDegradeGracefully(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        ServerPlayer[] bot = {null};
        boolean spawned = FakePlayer.createFake(level.getServer(), "AMCPModpackBridge",
                helper.absoluteVec(new Vec3(3.5, 3.0, 3.5)), Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(spawned, "bot body not created");

        try {
            AMCP.REGISTRY.bind(bot[0], ServerHooks.BOT_NAME, true);
            CharacterRuntime rt = AMCP.REGISTRY.primary();
            String overview = rt.modpackOverview("");
            helper.assertTrue(overview != null && overview.contains("整合包模组总览"),
                    "Expected modpack overview header, got: " + overview);
            String itemSearch = rt.modpackOverview("crafting_table");
            helper.assertTrue(itemSearch != null && itemSearch.contains("minecraft:crafting_table"),
                    "Expected crafting_table in modpackOverview query, got: " + itemSearch);
            String qOverview = rt.questOverview("");
            helper.assertTrue(qOverview != null && !qOverview.isBlank(),
                    "Expected non-blank questOverview response");
            String qAct = rt.questAct("all");
            helper.assertTrue(qAct != null && !qAct.isBlank(),
                    "Expected non-blank questAct response");
            String bpInspect = rt.useBackpack("inspect", "", 0);
            helper.assertTrue(bpInspect != null && !bpInspect.isBlank(),
                    "Expected non-blank useBackpack inspect response");
            String status = rt.selfStatusReport();
            helper.assertTrue(status != null && status.contains("生命与饥饿"),
                    "Expected selfStatusReport content, got: " + status);
            helper.assertTrue("getting_started".equals(ModpackQuestBridge.stripQuestExtension("getting_started.snbt")),
                    "ModpackQuestBridge.stripQuestExtension failed");
            helper.succeed();
        } finally {
            AMCP.REGISTRY.remove(bot[0].getUUID());
        }
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 120, batch = "amcp_prim_attack_cow")
    public static void attackEntityAutoTargetsAndKillsCowWithFullSwordDamage(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        resetFlatFloor(helper);
        net.minecraft.world.entity.animal.Cow cow = EntityType.COW.create(level);
        helper.assertTrue(cow != null, "failed to create test cow");
        Vec3 cowPos = helper.absoluteVec(new Vec3(4.5, 3.0, 3.5));
        cow.moveTo(cowPos.x, cowPos.y, cowPos.z, 0.0f, 0.0f);
        cow.setNoAi(true);
        level.addFreshEntity(cow);

        ServerPlayer[] bot = {null};
        CharacterRuntime[] rt = {null};
        @SuppressWarnings("unchecked")
        CompletableFuture<String>[] future = new CompletableFuture[]{null};

        boolean spawned = FakePlayer.createFake(level.getServer(), "AMCPPrimAttackCow",
                helper.absoluteVec(new Vec3(3.5, 3.0, 3.5)), Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(spawned, "bot body not created");

        helper.runAfterDelay(5, () -> {
            bot[0].getInventory().clearContent();
            // Put stone sword in non-selected hotbar slot 5 while selected is slot 0 (empty hand).
            bot[0].getInventory().setItem(5, new ItemStack(Items.STONE_SWORD, 1));
            bot[0].getInventory().selected = 0;
            AMCP.REGISTRY.bind(bot[0], ServerHooks.BOT_NAME, true);
            rt[0] = AMCP.REGISTRY.primary();
            ActionTools tools = new ActionTools(rt[0]);
            future[0] = CompletableFuture.supplyAsync(() -> tools.attackEntity("auto", "stone_sword"));
        });

        helper.succeedWhen(() -> {
            if (rt[0] == null || future[0] == null) {
                helper.fail("waiting for attackEntity setup");
                return;
            }
            AMCP.REGISTRY.tickServer();
            helper.assertTrue(future[0].isDone(), "waiting for attackEntity cow kill completion");
            try {
                String res = future[0].join();
                helper.assertTrue(res.startsWith("SUCCEEDED") && res.contains("defeated"),
                        "Expected single attackEntity call to defeat cow, got: " + res);
                helper.assertTrue(!cow.isAlive(), "cow should be dead after attackEntity");
                helper.assertTrue(res.contains("hits=2") || res.contains("hits=1"),
                        "Expected stone sword full-damage kill in <=2 hits, got: " + res);
                helper.assertTrue(res.contains("已自动挂载=entity:minecraft:cow"),
                        "Expected attackEntity to auto-mount entity:minecraft:cow in highlight radar, got: " + res);
                helper.assertTrue(rt[0].highlightEngine().watchedCount() >= 1
                                && rt[0].highlightEngine().radarSummary().contains("entity:minecraft:cow"),
                        "Expected highlightEngine radarSummary to contain entity:minecraft:cow, got: "
                                + rt[0].highlightEngine().radarSummary());
                var cowSpec = ModpackRegistryAdapter.resolveTargetSpec("entity:minecraft:cow");
                helper.assertTrue(cowSpec.items().contains(Items.LEATHER) && cowSpec.items().contains(Items.BEEF),
                        "Expected entity:minecraft:cow TargetSpec to include leather and beef drops");
                helper.assertTrue(bot[0].getInventory().countItem(Items.BEEF) >= 1 && res.contains("beef +"),
                        "Expected cow drops to be collected immediately and returned in attackEntity summary, got: " + res);
                helper.assertTrue(bot[0].getMainHandItem().is(Items.STONE_SWORD),
                        "Expected stone sword to remain equipped in mainhand after combat");
                helper.assertTrue(rt[0].resourceLock().ownerOf(BodyResourceLock.Slot.MAINHAND) == null,
                        "MAINHAND lock leaked after attackEntity");
            } finally {
                AMCP.REGISTRY.remove(bot[0].getUUID());
            }
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 80, batch = "amcp_prim_portable_storage")
    public static void useBackpackSupportsVanillaShulkerBoxAndBundle(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        ServerPlayer[] bot = {null};
        boolean spawned = FakePlayer.createFake(level.getServer(), "AMCPPrimPortable",
                helper.absoluteVec(new Vec3(3.5, 3.0, 3.5)), Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(spawned, "bot body not created");

        try {
            AMCP.REGISTRY.bind(bot[0], ServerHooks.BOT_NAME, true);
            CharacterRuntime rt = AMCP.REGISTRY.primary();
            ActionTools tools = new ActionTools(rt);

            // 1. Shulker box (DataComponents.CONTAINER)
            bot[0].getInventory().clearContent();
            bot[0].getInventory().setItem(0, new ItemStack(Items.SHULKER_BOX, 1));
            bot[0].getInventory().setItem(1, new ItemStack(Items.RAW_IRON, 12));

            String shulkerStore = tools.useBackpack("store", "raw_iron", 5);
            helper.assertTrue(shulkerStore != null && shulkerStore.contains("raw_iron"),
                    "Expected shulker store to confirm raw_iron, got: " + shulkerStore);
            helper.assertTrue(bot[0].getInventory().countItem(Items.RAW_IRON) == 7,
                    "Expected 7 raw_iron remaining after storing 5 into shulker box, got "
                            + bot[0].getInventory().countItem(Items.RAW_IRON));

            String shulkerInspect = tools.useBackpack("inspect", "", 0);
            helper.assertTrue(shulkerInspect != null && shulkerInspect.contains("raw_iron"),
                    "Expected shulker inspect to list raw_iron, got: " + shulkerInspect);

            String shulkerItemInfo = tools.inspectItem("shulker_box");
            helper.assertTrue(shulkerItemInfo != null && shulkerItemInfo.contains("minecraft:shulker_box")
                            && shulkerItemInfo.contains("容器组件")
                            && shulkerItemInfo.contains("便携存储/背囊"),
                    "Expected inspectItem(shulker_box) to report id, container component, and portable storage, got: " + shulkerItemInfo);

            String shulkerTake = tools.useBackpack("take", "raw_iron", 3);
            helper.assertTrue(shulkerTake != null && shulkerTake.contains("raw_iron"),
                    "Expected shulker take to confirm raw_iron, got: " + shulkerTake);
            helper.assertTrue(bot[0].getInventory().countItem(Items.RAW_IRON) == 10,
                    "Expected 10 raw_iron after taking 3 back from shulker box, got "
                            + bot[0].getInventory().countItem(Items.RAW_IRON));

            // 2. Bundle (DataComponents.BUNDLE_CONTENTS)
            bot[0].getInventory().clearContent();
            bot[0].getInventory().setItem(0, new ItemStack(Items.BUNDLE, 1));
            bot[0].getInventory().setItem(1, new ItemStack(Items.GOLD_NUGGET, 8));

            String bundleStore = tools.useBackpack("store", "gold_nugget", 4);
            helper.assertTrue(bundleStore != null && bundleStore.contains("gold_nugget"),
                    "Expected bundle store to confirm gold_nugget, got: " + bundleStore);
            helper.assertTrue(bot[0].getInventory().countItem(Items.GOLD_NUGGET) == 4,
                    "Expected 4 gold_nugget remaining after storing 4 into bundle, got "
                            + bot[0].getInventory().countItem(Items.GOLD_NUGGET));

            String bundleInspect = tools.useBackpack("inspect", "", 0);
            helper.assertTrue(bundleInspect != null && bundleInspect.contains("gold_nugget"),
                    "Expected bundle inspect to list gold_nugget, got: " + bundleInspect);

            String bundleTake = tools.useBackpack("take", "gold_nugget", 2);
            helper.assertTrue(bundleTake != null && bundleTake.contains("gold_nugget"),
                    "Expected bundle take to confirm gold_nugget, got: " + bundleTake);
            helper.assertTrue(bot[0].getInventory().countItem(Items.GOLD_NUGGET) == 6,
                    "Expected 6 gold_nugget after taking 2 back from bundle, got "
                            + bot[0].getInventory().countItem(Items.GOLD_NUGGET));

            helper.succeed();
        } finally {
            AMCP.REGISTRY.remove(bot[0].getUUID());
        }
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 120, batch = "amcp_prim_use_item")
    public static void inspectItemAndUseItemTillDirtToFarmland(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        resetFlatFloor(helper);
        net.minecraft.core.BlockPos dirtPos = helper.absolutePos(new net.minecraft.core.BlockPos(4, 2, 3));
        level.setBlockAndUpdate(dirtPos, Blocks.DIRT.defaultBlockState());
        level.setBlockAndUpdate(dirtPos.above(), Blocks.AIR.defaultBlockState());

        ServerPlayer[] bot = {null};
        CharacterRuntime[] rt = {null};
        @SuppressWarnings("unchecked")
        CompletableFuture<String[]>[] future = new CompletableFuture[]{null};

        boolean spawned = FakePlayer.createFake(level.getServer(), "AMCPPrimUseItem",
                helper.absoluteVec(new Vec3(3.5, 3.0, 3.5)), Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(spawned, "bot body not created");

        helper.runAfterDelay(5, () -> {
            bot[0].getInventory().clearContent();
            bot[0].getInventory().setItem(3, new ItemStack(Items.IRON_HOE, 1));
            bot[0].getInventory().selected = 0;
            AMCP.REGISTRY.bind(bot[0], ServerHooks.BOT_NAME, true);
            rt[0] = AMCP.REGISTRY.primary();
            ActionTools tools = new ActionTools(rt[0]);
            String inspected = tools.inspectItem("iron_hoe");
            String target = dirtPos.getX() + " " + dirtPos.getY() + " " + dirtPos.getZ();
            future[0] = CompletableFuture.supplyAsync(() -> {
                String used = tools.useItem("iron_hoe", "mainhand", target, false);
                return new String[]{inspected, used};
            });
        });

        helper.succeedWhen(() -> {
            if (rt[0] == null || future[0] == null) {
                helper.fail("waiting for useItem setup");
                return;
            }
            AMCP.REGISTRY.tickServer();
            helper.assertTrue(future[0].isDone(), "waiting for useItem completion");
            try {
                String[] res = future[0].join();
                helper.assertTrue(res[0] != null && res[0].contains("minecraft:iron_hoe"),
                        "Expected inspectItem(iron_hoe) to contain id, got: " + res[0]);
                helper.assertTrue(res[1] != null && res[1].startsWith("SUCCEEDED"),
                        "Expected useItem(iron_hoe) SUCCEEDED, got: " + res[1]);
                helper.assertTrue(level.getBlockState(dirtPos).is(Blocks.FARMLAND),
                        "Expected dirt block to be tilled into farmland, got: " + level.getBlockState(dirtPos));
                helper.assertTrue(rt[0].resourceLock().ownerOf(BodyResourceLock.Slot.MAINHAND) == null,
                        "MAINHAND lock leaked after useItem");
            } finally {
                AMCP.REGISTRY.remove(bot[0].getUUID());
            }
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 140, batch = "amcp_prim_stonecutter_menu")
    public static void openMenuClickButtonAndSlotOnStonecutterCraftsStoneBricks(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        resetFlatFloor(helper);
        net.minecraft.core.BlockPos cutterPos = helper.absolutePos(new net.minecraft.core.BlockPos(5, 3, 3));
        level.setBlockAndUpdate(cutterPos, Blocks.STONECUTTER.defaultBlockState());

        ServerPlayer[] bot = {null};
        CharacterRuntime[] rt = {null};
        @SuppressWarnings("unchecked")
        CompletableFuture<String>[] future = new CompletableFuture[]{null};

        boolean spawned = FakePlayer.createFake(level.getServer(), "AMCPPrimStonecutter",
                helper.absoluteVec(new Vec3(3.5, 3.0, 3.5)), Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(spawned, "bot body not created");

        helper.runAfterDelay(5, () -> {
            bot[0].getInventory().clearContent();
            bot[0].getInventory().setItem(0, new ItemStack(Items.STONE, 4));
            AMCP.REGISTRY.bind(bot[0], ServerHooks.BOT_NAME, true);
            rt[0] = AMCP.REGISTRY.primary();
            ActionTools tools = new ActionTools(rt[0]);
            future[0] = CompletableFuture.supplyAsync(() -> {
                String openRes = tools.openMenu(cutterPos.getX(), cutterPos.getY(), cutterPos.getZ());
                java.util.regex.Matcher m = java.util.regex.Pattern
                        .compile("\\[(\\d+)\\]=minecraft:stone\\b")
                        .matcher(openRes);
                if (!m.find()) {
                    tools.closeMenu();
                    return "FAIL_NO_STONE_SLOT: " + openRes;
                }
                int stoneSlot = Integer.parseInt(m.group(1));
                String putRes = tools.clickMenuSlot(stoneSlot, 0, "QUICK_MOVE");
                String selectedRes = "";
                boolean foundStoneBricks = false;
                for (int buttonId = 0; buttonId < 12; buttonId++) {
                    selectedRes = tools.clickMenuButton(buttonId);
                    if (selectedRes.contains("[1]=minecraft:stone_bricks")) {
                        foundStoneBricks = true;
                        break;
                    }
                }
                if (!foundStoneBricks) {
                    tools.closeMenu();
                    return "FAIL_NO_STONE_BRICKS_BUTTON: put=" + putRes + " last=" + selectedRes;
                }
                String takeRes = tools.clickMenuSlot(1, 0, "QUICK_MOVE");
                String closeRes = tools.closeMenu();
                return openRes + " | " + selectedRes + " | " + takeRes + " | " + closeRes;
            });
        });

        helper.succeedWhen(() -> {
            if (rt[0] == null || future[0] == null) {
                helper.fail("waiting for stonecutter setup");
                return;
            }
            AMCP.REGISTRY.tickServer();
            helper.assertTrue(future[0].isDone(), "waiting for stonecutter menu flow");
            try {
                String res = future[0].join();
                helper.assertTrue(!res.startsWith("FAIL_"),
                        "Stonecutter menu flow failed: " + res);
                helper.assertTrue(res.contains("containerSlots="),
                        "Expected upgraded formatMenuState with containerSlots, got: " + res);
                helper.assertTrue(bot[0].getInventory().countItem(Items.STONE_BRICKS) == 4,
                        "Expected 4 minecraft:stone_bricks crafted in inventory, got "
                                + bot[0].getInventory().countItem(Items.STONE_BRICKS));
                helper.assertTrue(rt[0].resourceLock().ownerOf(BodyResourceLock.Slot.MENU) == null,
                        "MENU lock leaked after closeMenu");
            } finally {
                AMCP.REGISTRY.remove(bot[0].getUUID());
            }
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 160, batch = "amcp_prim_mine_vein_lava_guard")
    public static void mineVeinClearsConnectedIronClusterAndStopsBeforeLavaAdjacentOre(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        resetFlatFloor(helper);
        net.minecraft.core.BlockPos ore1 = helper.absolutePos(new net.minecraft.core.BlockPos(4, 3, 3));
        net.minecraft.core.BlockPos ore2 = helper.absolutePos(new net.minecraft.core.BlockPos(4, 4, 3));
        net.minecraft.core.BlockPos ore3 = helper.absolutePos(new net.minecraft.core.BlockPos(5, 4, 3));
        net.minecraft.core.BlockPos ore4LavaAdj = helper.absolutePos(new net.minecraft.core.BlockPos(5, 3, 3));
        net.minecraft.core.BlockPos lavaPos = helper.absolutePos(new net.minecraft.core.BlockPos(6, 3, 3));

        // Contain lava in a stone basin so it stays strictly adjacent to ore4 only.
        level.setBlockAndUpdate(lavaPos.east(), Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(lavaPos.north(), Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(lavaPos.south(), Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(lavaPos.above(), Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(ore1, Blocks.IRON_ORE.defaultBlockState());
        level.setBlockAndUpdate(ore2, Blocks.IRON_ORE.defaultBlockState());
        level.setBlockAndUpdate(ore3, Blocks.IRON_ORE.defaultBlockState());
        level.setBlockAndUpdate(ore4LavaAdj, Blocks.IRON_ORE.defaultBlockState());
        level.setBlockAndUpdate(lavaPos, Blocks.LAVA.defaultBlockState());

        ServerPlayer[] bot = {null};
        CharacterRuntime[] rt = {null};
        @SuppressWarnings("unchecked")
        CompletableFuture<String>[] future = new CompletableFuture[]{null};

        boolean spawned = FakePlayer.createFake(level.getServer(), "AMCPPrimMineVein",
                helper.absoluteVec(new Vec3(2.5, 3.0, 3.5)), Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(spawned, "bot body not created");

        helper.runAfterDelay(5, () -> {
            bot[0].getInventory().clearContent();
            bot[0].getInventory().setItem(0, new ItemStack(Items.IRON_PICKAXE, 1));
            AMCP.REGISTRY.bind(bot[0], ServerHooks.BOT_NAME, true);
            rt[0] = AMCP.REGISTRY.primary();
            ActionTools tools = new ActionTools(rt[0]);
            future[0] = CompletableFuture.supplyAsync(() -> tools.mineVein(
                    ore1.getX(), ore1.getY(), ore1.getZ(), 16));
        });

        helper.succeedWhen(() -> {
            if (rt[0] == null || future[0] == null) {
                helper.fail("waiting for mineVein setup");
                return;
            }
            AMCP.REGISTRY.tickServer();
            helper.assertTrue(future[0].isDone(), "waiting for mineVein completion");
            try {
                String res = future[0].join();
                helper.assertTrue(res != null && res.contains("邻近岩浆") && res.contains("dug=3"),
                        "Expected mineVein to mine 3 safe ores and skip lava-adjacent ore, got: " + res);
                helper.assertTrue(level.getBlockState(ore1).isAir()
                                && level.getBlockState(ore2).isAir()
                                && level.getBlockState(ore3).isAir(),
                        "Expected the 3 safe iron ores to be mined");
                helper.assertTrue(level.getBlockState(ore4LavaAdj).is(Blocks.IRON_ORE),
                        "Expected lava-adjacent iron ore to remain intact to keep lava sealed");
                helper.assertTrue(bot[0].getInventory().countItem(Items.RAW_IRON) >= 3,
                        "Expected >=3 raw_iron collected, got "
                                + bot[0].getInventory().countItem(Items.RAW_IRON));
            } finally {
                AMCP.REGISTRY.remove(bot[0].getUUID());
            }
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 120, batch = "amcp_prim_safety_probe")
    public static void scanAreaReportsLavaAndGoToRefusesUnsafeDropTarget(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        resetFlatFloor(helper);
        net.minecraft.core.BlockPos lavaPos = helper.absolutePos(new net.minecraft.core.BlockPos(5, 3, 5));
        level.setBlockAndUpdate(lavaPos.east(), Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(lavaPos.west(), Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(lavaPos.north(), Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(lavaPos.south(), Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(lavaPos, Blocks.LAVA.defaultBlockState());

        // Mid-air spot >= 4 blocks above floor where no safe foothold exists within search radius.
        net.minecraft.core.BlockPos unsafeAirTarget = helper.absolutePos(new net.minecraft.core.BlockPos(5, 7, 5));

        ServerPlayer[] bot = {null};
        CharacterRuntime[] rt = {null};
        String[] scanResult = {null};
        @SuppressWarnings("unchecked")
        CompletableFuture<String>[] future = new CompletableFuture[]{null};

        boolean spawned = FakePlayer.createFake(level.getServer(), "AMCPPrimSafety",
                helper.absoluteVec(new Vec3(1.5, 3.0, 1.5)), Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(spawned, "bot body not created");

        helper.runAfterDelay(5, () -> {
            AMCP.REGISTRY.bind(bot[0], ServerHooks.BOT_NAME, true);
            rt[0] = AMCP.REGISTRY.primary();
            ActionTools tools = new ActionTools(rt[0]);
            scanResult[0] = tools.scanArea(6);
            future[0] = CompletableFuture.supplyAsync(() -> tools.goTo(
                    unsafeAirTarget.getX(), unsafeAirTarget.getY(), unsafeAirTarget.getZ()));
        });

        helper.succeedWhen(() -> {
            if (rt[0] == null || future[0] == null) {
                helper.fail("waiting for safety probe setup");
                return;
            }
            AMCP.REGISTRY.tickServer();
            helper.assertTrue(future[0].isDone(), "waiting for unsafe goTo rejection");
            try {
                helper.assertTrue(scanResult[0] != null
                                && scanResult[0].contains("局部安全详查")
                                && scanResult[0].contains("岩浆="),
                        "Expected scanArea to report local summary and lava coordinates, got: " + scanResult[0]);
                String gotoUnsafe = future[0].join();
                helper.assertTrue(gotoUnsafe != null && gotoUnsafe.contains("UNSAFE_TARGET"),
                        "Expected goTo on mid-air/drop target with no safe stand to fail with UNSAFE_TARGET, got: "
                                + gotoUnsafe);
            } finally {
                AMCP.REGISTRY.remove(bot[0].getUUID());
            }
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 120, batch = "amcp_prim_chat_no_stop")
    public static void softChatCancelPreservesActiveBodyIntentWhileHardStopCancelsIt(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        resetFlatFloor(helper);
        net.minecraft.core.BlockPos obsPos = helper.absolutePos(new net.minecraft.core.BlockPos(5, 3, 3));
        level.setBlockAndUpdate(obsPos, Blocks.OBSIDIAN.defaultBlockState());

        ServerPlayer[] bot = {null};
        CharacterRuntime[] rt = {null};
        @SuppressWarnings("unchecked")
        CompletableFuture<Throwable>[] mineFuture = new CompletableFuture[]{null};
        java.util.concurrent.atomic.AtomicBoolean chatToken = new java.util.concurrent.atomic.AtomicBoolean();
        int[] stage = {0};

        boolean spawned = FakePlayer.createFake(level.getServer(), "AMCPPrimChatNoStop",
                helper.absoluteVec(new Vec3(3.5, 3.0, 3.5)), Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(spawned, "bot body not created");

        helper.runAfterDelay(5, () -> {
            bot[0].getInventory().clearContent();
            AMCP.REGISTRY.bind(bot[0], ServerHooks.BOT_NAME, true);
            rt[0] = AMCP.REGISTRY.primary();
            rt[0].mind().bindActiveCancellationToken(chatToken);
            ActionTools tools = new ActionTools(rt[0]);
            mineFuture[0] = CompletableFuture.supplyAsync(() -> {
                try {
                    tools.mineBlock(obsPos.getX(), obsPos.getY(), obsPos.getZ());
                    return null;
                } catch (Throwable t) {
                    return t;
                }
            });
            stage[0] = 1;
        });

        helper.succeedWhen(() -> {
            if (rt[0] == null || mineFuture[0] == null || stage[0] == 0) {
                helper.fail("waiting for chat-no-stop setup");
                return;
            }
            AMCP.REGISTRY.tickServer();
            if (stage[0] == 1) {
                helper.assertTrue(rt[0].arbiter().activeWork() != null
                                && rt[0].arbiter().activeWork().kind() == Intent.Kind.MINE,
                        "waiting for active MINE intent");
                // Soft cancellation simulating a normal incoming player chat line.
                rt[0].interruptSpeechGraceful();
                stage[0] = 2;
                helper.fail("triggered soft chat cancel; verifying persistence next tick");
                return;
            }
            if (stage[0] < 6) {
                stage[0]++;
                helper.assertTrue(!rt[0].mind().isExplicitStopRequested(),
                        "soft chat cancel must not set explicitStopRequested");
                helper.assertTrue(rt[0].arbiter().activeWork() != null
                                && rt[0].arbiter().activeWork().kind() == Intent.Kind.MINE,
                        "active MINE intent must keep running across soft chat cancellation (stage=" + stage[0] + ")");
                helper.fail("verifying MINE persists before hard stop (stage=" + stage[0] + ")");
                return;
            }
            try {
                helper.assertTrue(mineFuture[0].isDone(),
                        "old mind waiter should have detached after soft chat cancel");
                Throwable thrown = mineFuture[0].join();
                helper.assertTrue(thrown != null && String.valueOf(thrown.getMessage()).contains("STOPPED_BY_USER"),
                        "old mind thread should unwind cleanly via STOPPED_BY_USER, got: " + thrown);
                helper.assertTrue(rt[0].arbiter().activeWork() != null
                                && rt[0].arbiter().activeWork().kind() == Intent.Kind.MINE,
                        "body MINE intent must still be running before explicit hard stop");

                // Now trigger explicit STOP (the only thing allowed to stop the body).
                rt[0].stopAll();
                rt[0].interruptSpeech();
                helper.assertTrue(rt[0].mind().isExplicitStopRequested(),
                        "hard stop must set explicitStopRequested");
                helper.assertTrue(rt[0].arbiter().activeWork() == null,
                        "hard stop must cancel active body intent");
            } finally {
                AMCP.REGISTRY.remove(bot[0].getUUID());
            }
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 360, batch = "amcp_prim_mine_los")
    public static void mineBlockClearsOccludingWallBeforeMiningBuriedOreAndStallsCleanlyOnUnreachableCeiling(
            GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        resetFlatFloor(helper);
        for (int z = 1; z <= 7; z++) {
            level.setBlockAndUpdate(helper.absolutePos(new net.minecraft.core.BlockPos(3, 3, z)),
                    Blocks.STONE.defaultBlockState());
            level.setBlockAndUpdate(helper.absolutePos(new net.minecraft.core.BlockPos(3, 4, z)),
                    Blocks.STONE.defaultBlockState());
        }
        net.minecraft.core.BlockPos wallLow = helper.absolutePos(new net.minecraft.core.BlockPos(3, 3, 3));
        net.minecraft.core.BlockPos wallHigh = helper.absolutePos(new net.minecraft.core.BlockPos(3, 4, 3));
        net.minecraft.core.BlockPos orePos = helper.absolutePos(new net.minecraft.core.BlockPos(4, 3, 3));
        level.setBlockAndUpdate(helper.absolutePos(new net.minecraft.core.BlockPos(4, 4, 3)),
                Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(helper.absolutePos(new net.minecraft.core.BlockPos(4, 3, 2)),
                Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(helper.absolutePos(new net.minecraft.core.BlockPos(4, 3, 4)),
                Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(helper.absolutePos(new net.minecraft.core.BlockPos(5, 3, 3)),
                Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(orePos, Blocks.IRON_ORE.defaultBlockState());
        net.minecraft.core.BlockPos ceilingOre = helper.absolutePos(new net.minecraft.core.BlockPos(3, 11, 3));

        ServerPlayer[] bot = {null};
        CharacterRuntime[] rt = {null};
        @SuppressWarnings("unchecked")
        CompletableFuture<String>[] buriedFuture = new CompletableFuture[]{null};
        @SuppressWarnings("unchecked")
        CompletableFuture<String>[] ceilingFuture = new CompletableFuture[]{null};
        int[] stage = {0};

        boolean spawned = FakePlayer.createFake(level.getServer(), "AMCPPrimMineLos",
                helper.absoluteVec(new Vec3(1.5, 3.0, 3.5)), Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(spawned, "bot body not created");

        helper.runAfterDelay(5, () -> {
            bot[0].getInventory().clearContent();
            bot[0].getInventory().setItem(0, new ItemStack(Items.IRON_PICKAXE, 1));
            AMCP.REGISTRY.bind(bot[0], ServerHooks.BOT_NAME, true);
            rt[0] = AMCP.REGISTRY.primary();
            ActionTools tools = new ActionTools(rt[0]);
            buriedFuture[0] = CompletableFuture.supplyAsync(() ->
                    tools.mineBlock(orePos.getX(), orePos.getY(), orePos.getZ()));
            stage[0] = 1;
        });

        helper.succeedWhen(() -> {
            if (rt[0] == null || buriedFuture[0] == null || stage[0] == 0) {
                helper.fail("waiting for mine_los setup");
                return;
            }
            AMCP.REGISTRY.tickServer();
            if (stage[0] == 1) {
                helper.assertTrue(buriedFuture[0].isDone(), "waiting for buried ore mineBlock");
                String buriedRes = buriedFuture[0].join();
                helper.assertTrue(buriedRes != null && buriedRes.startsWith("SUCCEEDED"),
                        "Expected occluded iron_ore to be mined after clearing wall, got: " + buriedRes);
                helper.assertTrue(level.getBlockState(wallLow).isAir() || level.getBlockState(wallHigh).isAir(),
                        "Expected at least one occluding stone block in front of ore to be cleared first");
                helper.assertTrue(level.getBlockState(orePos).isAir(), "Expected buried iron_ore to be broken");
                helper.assertTrue(bot[0].getInventory().countItem(Items.RAW_IRON) >= 1,
                        "Expected >=1 raw_iron after breaking buried ore");

                level.setBlockAndUpdate(ceilingOre, Blocks.IRON_ORE.defaultBlockState());
                ActionTools tools = new ActionTools(rt[0]);
                ceilingFuture[0] = CompletableFuture.supplyAsync(() ->
                        tools.mineBlock(ceilingOre.getX(), ceilingOre.getY(), ceilingOre.getZ()));
                stage[0] = 2;
                helper.fail("started unreachable ceiling mineBlock check");
                return;
            }
            if (ceilingFuture[0] == null || !ceilingFuture[0].isDone()) {
                helper.fail("waiting for unreachable ceiling stall");
                return;
            }
            try {
                String ceilingRes = ceilingFuture[0].join();
                helper.assertTrue(ceilingRes != null && ceilingRes.contains("FAILED")
                                && ceilingRes.contains("UNREACHABLE"),
                        "Expected unreachable high ceiling block to fail cleanly with UNREACHABLE, got: "
                                + ceilingRes);
                helper.assertTrue(level.getBlockState(ceilingOre).is(Blocks.IRON_ORE),
                        "Unreachable ceiling ore must remain intact");
            } finally {
                AMCP.REGISTRY.remove(bot[0].getUUID());
            }
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 80, batch = "amcp_prim_handbook")
    public static void handbookReturnsPackProfileAndContextualExperienceHint(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        resetFlatFloor(helper);

        ServerPlayer[] bot = {null};
        boolean spawned = FakePlayer.createFake(level.getServer(), "AMCPPrimHandbook",
                helper.absoluteVec(new Vec3(2.5, 3.0, 2.5)), Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(spawned, "bot body not created");

        try {
            bot[0].getInventory().clearContent();
            bot[0].getInventory().setItem(0, new ItemStack(Items.LEATHER, 8));
            AMCP.REGISTRY.bind(bot[0], ServerHooks.BOT_NAME, true);
            CharacterRuntime rt = AMCP.REGISTRY.primary();
            ActionTools tools = new ActionTools(rt);

            String index = tools.readHandbook("");
            helper.assertTrue(index != null && index.contains("生存手册目录") && index.contains("本整合包实用生态速查"),
                    "Expected handbook index + auto pack profile, got: " + index);

            String backpackCard = tools.readHandbook("backpack");
            helper.assertTrue(backpackCard != null && backpackCard.contains("storage(\"backpack\"") && backpackCard.contains("背囊"),
                    "Expected backpack card content, got: " + backpackCard);

            String hint = rt.experienceHint("");
            helper.assertTrue(hint != null && hint.contains("lookup(\"guide\", \"backpack\")"),
                    "Expected contextual backpack hint when holding leather with no backpack, got: " + hint);

            helper.succeed();
        } finally {
            AMCP.REGISTRY.remove(bot[0].getUUID());
        }
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 140, batch = "amcp_prim_bucket_milk")
    public static void useItemBucketScoopsWaterAndInteractEntityMilksCow(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        resetFlatFloor(helper);
        BlockPos waterPos = helper.absolutePos(new BlockPos(4, 2, 3));
        level.setBlockAndUpdate(waterPos.below(), Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(waterPos, Blocks.WATER.defaultBlockState());
        level.setBlockAndUpdate(waterPos.above(), Blocks.AIR.defaultBlockState());

        Cow cow = EntityType.COW.create(level);
        helper.assertTrue(cow != null, "failed to create test cow");
        Vec3 cowPos = helper.absoluteVec(new Vec3(4.5, 3.0, 4.5));
        cow.moveTo(cowPos.x, cowPos.y, cowPos.z, 0.0f, 0.0f);
        cow.setAge(0);
        cow.setNoAi(true);
        level.addFreshEntity(cow);

        ServerPlayer[] bot = {null};
        CharacterRuntime[] rt = {null};
        @SuppressWarnings("unchecked")
        CompletableFuture<String[]>[] future = new CompletableFuture[]{null};

        boolean spawned = FakePlayer.createFake(level.getServer(), "AMCPPrimBucketMilk",
                helper.absoluteVec(new Vec3(3.5, 3.0, 3.5)), Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(spawned, "bot body not created");

        helper.runAfterDelay(5, () -> {
            bot[0].getInventory().clearContent();
            bot[0].getInventory().setItem(2, new ItemStack(Items.BUCKET, 2));
            bot[0].getInventory().selected = 0;
            AMCP.REGISTRY.bind(bot[0], ServerHooks.BOT_NAME, true);
            rt[0] = AMCP.REGISTRY.primary();
            ActionTools tools = new ActionTools(rt[0]);
            String waterTarget = waterPos.getX() + " " + waterPos.getY() + " " + waterPos.getZ();
            future[0] = CompletableFuture.supplyAsync(() -> {
                String scoopRes = tools.useItem("bucket", "mainhand", waterTarget, false);
                String milkRes = tools.interactEntity("minecraft:cow", "minecraft:bucket");
                return new String[]{scoopRes, milkRes};
            });
        });

        helper.succeedWhen(() -> {
            if (rt[0] == null || future[0] == null) {
                helper.fail("waiting for bucket/milk setup");
                return;
            }
            AMCP.REGISTRY.tickServer();
            helper.assertTrue(future[0].isDone(), "waiting for bucket/milk completion");
            try {
                String[] res = future[0].join();
                helper.assertTrue(res[0] != null && res[0].startsWith("SUCCEEDED"),
                        "Expected useItem(bucket) SUCCEEDED on water source, got: " + res[0]);
                helper.assertTrue(res[0].contains("water_bucket+1"),
                        "Expected water_bucket+1 delta on bucket scoop, got: " + res[0]);
                helper.assertTrue(level.getBlockState(waterPos).getFluidState().isEmpty(),
                        "Expected water source block to be scooped empty");
                helper.assertTrue(bot[0].getInventory().countItem(Items.WATER_BUCKET) >= 1,
                        "Expected water_bucket in inventory after scooping");
                helper.assertTrue(res[1] != null && res[1].startsWith("SUCCEEDED"),
                        "Expected interactEntity(cow, bucket) SUCCEEDED, got: " + res[1]);
                helper.assertTrue(res[1].contains("milk_bucket+1"),
                        "Expected milk_bucket+1 delta when milking cow, got: " + res[1]);
                helper.assertTrue(bot[0].getInventory().countItem(Items.MILK_BUCKET) >= 1,
                        "Expected milk_bucket in inventory after milking");
                helper.assertTrue(bot[0].getInventory().countItem(Items.BUCKET) == 0,
                        "Expected both empty buckets used");
                helper.assertTrue(rt[0].resourceLock().ownerOf(BodyResourceLock.Slot.MAINHAND) == null,
                        "MAINHAND lock leaked after bucket/milk");
            } finally {
                AMCP.REGISTRY.remove(bot[0].getUUID());
            }
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 120, batch = "amcp_prim_dual_lane")
    public static void dualLaneChatToolsReadAndDispatchWithoutInterruptingActiveMine(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        resetFlatFloor(helper);
        BlockPos obsPos = helper.absolutePos(new BlockPos(5, 3, 3));
        level.setBlockAndUpdate(obsPos, Blocks.OBSIDIAN.defaultBlockState());

        ServerPlayer[] bot = {null};
        CharacterRuntime[] rt = {null};
        @SuppressWarnings("unchecked")
        CompletableFuture<Throwable>[] mineFuture = new CompletableFuture[]{null};
        java.util.concurrent.atomic.AtomicBoolean workerToken = new java.util.concurrent.atomic.AtomicBoolean(false);
        int[] stage = {0};

        boolean spawned = FakePlayer.createFake(level.getServer(), "AMCPPrimDualLane",
                helper.absoluteVec(new Vec3(3.5, 3.0, 3.5)), Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(spawned, "bot body not created");

        helper.runAfterDelay(5, () -> {
            bot[0].getInventory().clearContent();
            AMCP.REGISTRY.bind(bot[0], ServerHooks.BOT_NAME, true);
            rt[0] = AMCP.REGISTRY.primary();
            rt[0].mind().bindActiveCancellationToken(workerToken);
            ActionTools actionTools = new ActionTools(rt[0]);
            mineFuture[0] = CompletableFuture.supplyAsync(() -> {
                try {
                    actionTools.mineBlock(obsPos.getX(), obsPos.getY(), obsPos.getZ());
                    return null;
                } catch (Throwable t) {
                    return t;
                }
            });
            stage[0] = 1;
        });

        helper.succeedWhen(() -> {
            if (rt[0] == null || mineFuture[0] == null || stage[0] == 0) {
                helper.fail("waiting for dual-lane setup");
                return;
            }
            AMCP.REGISTRY.tickServer();
            if (stage[0] == 1) {
                helper.assertTrue(rt[0].arbiter().activeWork() != null
                                && rt[0].arbiter().activeWork().kind() == Intent.Kind.MINE,
                        "waiting for active MINE intent");
                ChatTools chatTools = new ChatTools(rt[0]);
                String status = chatTools.selfStatus();
                helper.assertTrue(status != null && !status.isBlank(),
                        "ChatTools.selfStatus returned blank during active MINE");
                String inv = chatTools.inventory("obsidian");
                helper.assertTrue(inv != null && !inv.isBlank(),
                        "ChatTools.inventory returned blank during active MINE");
                String lookBusy = chatTools.look("最近", "mid");
                helper.assertTrue(lookBusy != null && lookBusy.contains("当前身体正在忙"),
                        "ChatTools.look must refuse to preempt active MINE, got: " + lookBusy);

                rt[0].interruptChatSpeechOnly();
                rt[0].mind().onChat("Tester", "你在干嘛呢？", false);
                stage[0] = 2;
                helper.fail("executed ChatTools & chat speech trim; verifying worker survival");
                return;
            }
            if (stage[0] < 5) {
                stage[0]++;
                helper.assertFalse(workerToken.get(),
                        "normal chat & ChatTools must NOT flip worker cancellation token");
                helper.assertFalse(rt[0].mind().isExplicitStopRequested(),
                        "normal chat must NOT set explicitStopRequested");
                helper.assertFalse(rt[0].mind().isTurnCanceledOrStopped(),
                        "worker cancellation state must stay false across normal chat");
                helper.assertTrue(rt[0].arbiter().activeWork() != null
                                && rt[0].arbiter().activeWork().kind() == Intent.Kind.MINE,
                        "active MINE intent must keep running during chat (stage=" + stage[0] + ")");
                helper.assertFalse(mineFuture[0].isDone(),
                        "worker action thread must NOT abort during normal chat");
                helper.fail("verifying worker persists (stage=" + stage[0] + ")");
                return;
            }
            try {
                helper.assertFalse(workerToken.get(), "worker token unexpectedly flipped before STOP");
                rt[0].interruptSpeech();
                rt[0].stopAll();
                helper.assertTrue(rt[0].mind().isExplicitStopRequested(),
                        "STOP must set explicitStopRequested");
                helper.assertTrue(workerToken.get(),
                        "STOP must flip worker cancellation token");
                helper.assertTrue(rt[0].arbiter().activeWork() == null,
                        "STOP must cancel active MINE intent");
                Throwable thrown = mineFuture[0].join();
                helper.assertTrue(thrown != null && String.valueOf(thrown.getMessage()).contains("STOPPED_BY_USER"),
                        "worker thread should unwind cleanly after STOP, got: " + thrown);
            } finally {
                AMCP.REGISTRY.remove(bot[0].getUUID());
            }
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 140, batch = "amcp_prim_machine_and_useblock")
    public static void openMenuReportsFurnaceDataSlotsAndUseBlockReportsStateAndDropDiff(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        resetFlatFloor(helper);
        BlockPos furnacePos = helper.absolutePos(new BlockPos(4, 3, 3));
        BlockPos bushSupportPos = helper.absolutePos(new BlockPos(2, 2, 3));
        BlockPos bushPos = helper.absolutePos(new BlockPos(2, 3, 3));

        level.setBlockAndUpdate(furnacePos, Blocks.FURNACE.defaultBlockState());
        var be = level.getBlockEntity(furnacePos);
        helper.assertTrue(be instanceof net.minecraft.world.level.block.entity.FurnaceBlockEntity, "furnace entity missing");
        var furnace = (net.minecraft.world.level.block.entity.FurnaceBlockEntity) be;
        furnace.setItem(0, new ItemStack(Items.RAW_IRON, 2));
        furnace.setItem(1, new ItemStack(Items.COAL, 1));
        furnace.setChanged();

        level.setBlockAndUpdate(bushSupportPos, Blocks.GRASS_BLOCK.defaultBlockState());
        level.setBlockAndUpdate(bushPos, Blocks.SWEET_BERRY_BUSH.defaultBlockState()
                .setValue(net.minecraft.world.level.block.SweetBerryBushBlock.AGE, 3));

        ServerPlayer[] bot = {null};
        CharacterRuntime[] rt = {null};
        @SuppressWarnings("unchecked")
        CompletableFuture<String>[] future = new CompletableFuture[]{null};

        boolean spawned = FakePlayer.createFake(level.getServer(), "AMCPPrimMachine",
                helper.absoluteVec(new Vec3(3.5, 3.0, 3.5)), Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(spawned, "bot body not created");

        helper.runAfterDelay(25, () -> {
            bot[0].getInventory().clearContent();
            AMCP.REGISTRY.bind(bot[0], ServerHooks.BOT_NAME, true);
            rt[0] = AMCP.REGISTRY.primary();
            ActionTools tools = new ActionTools(rt[0]);
            future[0] = CompletableFuture.supplyAsync(() -> {
                String menuOut = tools.openMenu(furnacePos.getX(), furnacePos.getY(), furnacePos.getZ());
                String closeOut = tools.closeMenu();
                String useOut = tools.useBlock(bushPos.getX(), bushPos.getY(), bushPos.getZ());
                return menuOut + "\n|" + closeOut + "\n|" + useOut;
            });
        });

        helper.succeedWhen(() -> {
            if (rt[0] == null || future[0] == null) {
                helper.fail("waiting for furnace & sweet_berry_bush setup");
                return;
            }
            AMCP.REGISTRY.tickServer();
            helper.assertTrue(future[0].isDone(), "waiting for openMenu + useBlock completion");
            try {
                String res = future[0].join();
                helper.assertTrue(res.contains("furnace={burn=") && res.contains("progress=")
                                && res.contains("dataSlots=["),
                        "openMenu on active furnace must report furnace DataSlots progress: " + res);
                helper.assertTrue(res.contains("block=minecraft:sweet_berry_bush[age=3] -> minecraft:sweet_berry_bush[age=1]"),
                        "useBlock on berry bush must report age=3 -> age=1 state diff: " + res);
                helper.assertTrue(res.contains("newDrops=") && res.contains("sweet_berries"),
                        "useBlock on berry bush must report newly spawned sweet_berries drop: " + res);
                var afterState = level.getBlockState(bushPos);
                helper.assertTrue(afterState.is(Blocks.SWEET_BERRY_BUSH)
                                && afterState.getValue(net.minecraft.world.level.block.SweetBerryBushBlock.AGE) == 1,
                        "expected sweet berry bush age=1 after harvest, got " + afterState);
            } finally {
                AMCP.REGISTRY.remove(bot[0].getUUID());
            }
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 100, batch = "amcp_prim_r64_backpack_and_recovery")
    public static void smartBulkStoreTrashSafetyAndPitPowderSnowRecoveryR64(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        resetFlatFloor(helper);
        ServerPlayer[] bot = {null};
        boolean spawned = FakePlayer.createFake(level.getServer(), "AMCPR64Test",
                helper.absoluteVec(new Vec3(3.5, 3.0, 3.5)), Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(spawned, "bot body not created");

        try {
            AMCP.REGISTRY.bind(bot[0], ServerHooks.BOT_NAME, true);
            CharacterRuntime rt = AMCP.REGISTRY.primary();
            ActionTools tools = new ActionTools(rt);

            // 1. Smart bulk store keeps best 1 tool per category + top 2 foods + kit,
            // while storing duplicate pickaxes, spare unequipped armor, raw/harmful food, and gems into bag.
            var inv = bot[0].getInventory();
            inv.clearContent();
            inv.setItem(0, new ItemStack(Items.SHULKER_BOX, 1));
            inv.setItem(1, new ItemStack(Items.DIAMOND_PICKAXE, 1));
            inv.setItem(2, new ItemStack(Items.IRON_PICKAXE, 1));
            inv.setItem(3, new ItemStack(Items.STONE_PICKAXE, 1));
            inv.setItem(4, new ItemStack(Items.IRON_BOOTS, 1));
            inv.setItem(5, new ItemStack(Items.COOKED_BEEF, 12));
            inv.setItem(6, new ItemStack(Items.BREAD, 8));
            inv.setItem(7, new ItemStack(Items.SPIDER_EYE, 2));
            inv.setItem(8, new ItemStack(Items.BEEF, 4));
            inv.setItem(9, new ItemStack(Items.WATER_BUCKET, 1));
            inv.setItem(10, new ItemStack(Items.OAK_LOG, 10));
            inv.setItem(11, new ItemStack(Items.DIAMOND, 5));

            String stored = tools.useBackpack("store", "surplus", 0);
            helper.assertTrue(stored != null && stored.startsWith("SUCCEEDED"),
                    "Expected smart surplus store into shulker box to succeed, got: " + stored);
            helper.assertTrue(inv.countItem(Items.DIAMOND_PICKAXE) == 1,
                    "Best diamond pickaxe must remain in main inventory");
            helper.assertTrue(inv.countItem(Items.IRON_PICKAXE) == 0 && inv.countItem(Items.STONE_PICKAXE) == 0,
                    "Duplicate/inferior pickaxes must move into backpack");
            helper.assertTrue(inv.countItem(Items.IRON_BOOTS) == 0,
                    "Spare unequipped boots must move into backpack");
            helper.assertTrue(inv.countItem(Items.COOKED_BEEF) == 12 && inv.countItem(Items.BREAD) == 8,
                    "Top 2 cooked food stacks must stay in main inventory");
            helper.assertTrue(inv.countItem(Items.SPIDER_EYE) == 0 && inv.countItem(Items.BEEF) == 0,
                    "Harmful/raw surplus food must move into backpack");
            helper.assertTrue(inv.countItem(Items.WATER_BUCKET) == 1 && inv.countItem(Items.OAK_LOG) == 10,
                    "Water bucket and <=16 oak_log must stay in travel kit");
            helper.assertTrue(inv.countItem(Items.DIAMOND) == 0,
                    "Unneeded diamonds must move into backpack when freeing slots");

            // 2. Trash safety guards work cleanly without crashing in vanilla test env
            String refuseAll = tools.useBackpack("trash", "all", 0);
            helper.assertTrue(refuseAll != null && !refuseAll.startsWith("SUCCEEDED"),
                    "trash must refuse wildcard 'all': " + refuseAll);
            String trashDirt = tools.useBackpack("trash", "dirt", 1);
            helper.assertTrue(trashDirt != null && !trashDirt.startsWith("SUCCEEDED"),
                    "trash should report unavailable honestly in vanilla test env: " + trashDirt);

            // 3. Powder snow escape & 2x2 vertical pit detection
            BlockPos snowPos = helper.absolutePos(new BlockPos(3, 3, 3));
            BlockPos firmRim = helper.absolutePos(new BlockPos(4, 3, 3));
            level.setBlockAndUpdate(firmRim.below(), Blocks.STONE.defaultBlockState());
            level.setBlockAndUpdate(firmRim, Blocks.AIR.defaultBlockState());
            level.setBlockAndUpdate(firmRim.above(), Blocks.AIR.defaultBlockState());
            level.setBlockAndUpdate(snowPos, Blocks.POWDER_SNOW.defaultBlockState());
            bot[0].teleportTo(snowPos.getX() + 0.5, snowPos.getY(), snowPos.getZ() + 0.5);
            helper.assertTrue(rt.driver().isInPowderSnow(),
                    "Driver must detect powder snow at feet");
            helper.assertTrue(rt.driver().findOneBlockPitRim() != null,
                    "Powder snow recovery must find firm adjacent rim");

            // Build a 1x1x3 stone vertical shaft around (2, 3..5, 2) and test isTrappedInVerticalPit
            BlockPos pitFeet = helper.absolutePos(new BlockPos(2, 3, 2));
            for (int dy = 0; dy <= 1; dy++) {
                level.setBlockAndUpdate(pitFeet.north().above(dy), Blocks.STONE.defaultBlockState());
                level.setBlockAndUpdate(pitFeet.south().above(dy), Blocks.STONE.defaultBlockState());
                level.setBlockAndUpdate(pitFeet.east().above(dy), Blocks.STONE.defaultBlockState());
                level.setBlockAndUpdate(pitFeet.west().above(dy), Blocks.STONE.defaultBlockState());
            }
            level.setBlockAndUpdate(pitFeet, Blocks.AIR.defaultBlockState());
            level.setBlockAndUpdate(pitFeet.above(), Blocks.AIR.defaultBlockState());
            level.setBlockAndUpdate(pitFeet.above(2), Blocks.AIR.defaultBlockState());
            bot[0].teleportTo(pitFeet.getX() + 0.5, pitFeet.getY(), pitFeet.getZ() + 0.5);
            helper.assertTrue(rt.driver().isTrappedInVerticalPit(pitFeet.getY() + 3),
                    "Driver must detect trapped vertical pit when goal is above shaft");

            helper.succeed();
        } finally {
            AMCP.REGISTRY.remove(bot[0].getUUID());
        }
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 160, batch = "amcp_prim_r69_crafting_and_v5_phase2")
    public static void craftWithdrawsPlanksFromShulkerAndMenuExposesSemanticSlotRolesAndCustomRecipesR69(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        resetFlatFloor(helper);
        ServerPlayer[] bot = {null};
        boolean spawned = FakePlayer.createFake(level.getServer(), "AMCPR69Test",
                helper.absoluteVec(new Vec3(3.5, 3.0, 3.5)), Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(spawned, "bot body not created");

        BlockPos furnacePos = helper.absolutePos(new BlockPos(4, 3, 3));
        level.setBlockAndUpdate(furnacePos, Blocks.FURNACE.defaultBlockState());

        // 1. Place planks + crafting_table inside a carried Shulker Box (zero planks/table in main inv).
        var inv = bot[0].getInventory();
        inv.clearContent();
        ItemStack shulker = new ItemStack(Items.SHULKER_BOX, 1);
        shulker.set(net.minecraft.core.component.DataComponents.CONTAINER,
                net.minecraft.world.item.component.ItemContainerContents.fromItems(java.util.List.of(
                        new ItemStack(Items.OAK_PLANKS, 8),
                        new ItemStack(Items.CRAFTING_TABLE, 1))));
        inv.setItem(0, shulker);

        AMCP.REGISTRY.bind(bot[0], ServerHooks.BOT_NAME, true);
        CharacterRuntime rt = AMCP.REGISTRY.primary();
        ActionTools tools = new ActionTools(rt);

        @SuppressWarnings("unchecked")
        CompletableFuture<String>[] future = new CompletableFuture[1];
        helper.runAfterDelay(5, () -> {
            rt.controller().getTaskRunner().enable();
            future[0] = CompletableFuture.supplyAsync(() -> {
                // Verify semantic slotRoles on Furnace GUI
                String furnaceUi = tools.ui("open",
                        furnacePos.getX() + " " + furnacePos.getY() + " " + furnacePos.getZ(),
                        0, 0, "");
                tools.ui("close", "", 0, 0, "");
                // Verify generic custom recipe reflection helper
                String customDesc = ModpackRegistryAdapter.describeCustomRecipeReflectively(
                        net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("testmod", "enriching"),
                        new Object() {
                            @SuppressWarnings("unused") public ItemStack getInput() { return new ItemStack(Items.RAW_IRON, 1); }
                            @SuppressWarnings("unused") public int getEnergy() { return 2000; }
                            @SuppressWarnings("unused") public int getDuration() { return 100; }
                        },
                        level.registryAccess(),
                        2,
                        "testmod:enriching/iron");
                // Craft chest using planks + crafting table pulled automatically from carried shulker
                String craftRes = tools.craft("craft", "minecraft:chest", 1, "");
                return furnaceUi + " || " + customDesc + " || " + craftRes;
            });
        });

        helper.succeedWhen(() -> {
            if (future[0] == null) {
                helper.fail("waiting for r69 crafting test start");
                return;
            }
            AMCP.REGISTRY.tickServer();
            helper.assertTrue(future[0].isDone(), "waiting for r69 crafting + ui batch completion");
            try {
                String combined = future[0].join();
                helper.assertTrue(combined.contains("slotRoles=[0:INPUT, 1:FUEL, 2:OUTPUT]"),
                        "Expected furnace slotRoles=[0:INPUT, 1:FUEL, 2:OUTPUT], got: " + combined);
                helper.assertTrue(combined.contains("items=[]") && combined.contains("playerSlots="),
                        "Expected player inventory slots excluded from container items=[] (BUG-01), got: " + combined);
                helper.assertTrue(combined.contains("[testmod:enriching x2] raw_iron x1 (2000FE, 100t)"),
                        "Expected custom reflective recipe format, got: " + combined);
                helper.assertTrue(bot[0].getInventory().countItem(Items.CHEST) >= 1,
                        "Expected craft to withdraw planks & crafting_table from shulker and produce chest: " + combined);
            } finally {
                AMCP.REGISTRY.remove(bot[0].getUUID());
            }
        });
    }
}
