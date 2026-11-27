package io.github.amcp;

import dev.anvilcraft.rg.sd.entity.FakePlayer;
import io.github.amcp.memory.ContainerMemory;
import io.github.amcp.memory.MemoryService;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.nio.file.Files;
import java.util.Map;

/** Phase 9 truth rule: verify a remembered chest against its real contents. */
@GameTestHolder(AMCP.MODID)
@PrefixGameTestTemplate(false)
public final class MemoryChestTests {

    @GameTest(template = "platform", timeoutTicks = 140, batch = "amcp_memory_chest")
    public static void rememberedChestIsVerifiedAndUpdated(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(2.5, 2.0, 2.5));
        ServerPlayer[] bot = {null};
        boolean accepted = FakePlayer.createFake(server, "AMCPMemoryChest", spawn, Vec2.ZERO,
                helper.getLevel(), GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(accepted, "memory body was not created");

        helper.runAfterDelay(5, () -> {
            try {
                BlockPos chestRel = new BlockPos(3, 2, 3);
                helper.setBlock(chestRel, Blocks.CHEST);
                ChestBlockEntity chest = helper.getBlockEntity(chestRel);
                chest.setItem(0, new ItemStack(Items.STONE, 3));
                BlockPos chestAbs = helper.absolutePos(chestRel);
                String dimension = helper.getLevel().dimension().location().toString();
                ContainerMemory remembered = new ContainerMemory(dimension,
                        chestAbs.getX(), chestAbs.getY(), chestAbs.getZ(),
                        Map.of("minecraft:stone", 3), 0);
                MemoryService.open(server.getServerDirectory().resolve("amcp-memory-test.db"));

                var check = MemoryService.verifyContainer(bot[0], remembered, new io.github.amcp.snapshot.EventJournal(), 0);
                helper.assertTrue(check.verified(), "container could not be verified");
                helper.assertTrue(check.matches(), "contents should match: " + check.actual());
                chest.setItem(1, new ItemStack(Items.BREAD, 2));
                var changed = MemoryService.verifyContainer(bot[0], remembered, new io.github.amcp.snapshot.EventJournal(), 0);
                helper.assertTrue(changed.verified() && !changed.matches(),
                        "changed chest was not detected: " + changed);
                helper.assertTrue(changed.actual().getOrDefault("minecraft:bread", 0) == 2,
                        "actual contents missing: " + changed.actual());
                helper.succeed();
            } catch (Exception error) {
                throw new RuntimeException(error);
            } finally {
                MemoryService.close();
                try {
                    Files.deleteIfExists(server.getServerDirectory().resolve("amcp-memory-test.db"));
                } catch (Exception ignored) {
                }
            }
        });
    }

    @GameTest(template = "platform", timeoutTicks = 140, batch = "amcp_take_interact_preempt")
    public static void takeFromContainerUsesInteractActuatorMenuLockAndClosesOnStop(GameTestHelper helper) {
        var level = helper.getLevel();
        var server = level.getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(2.5, 2.0, 2.5));
        BlockPos chestRel = new BlockPos(3, 2, 3);
        helper.setBlock(chestRel, Blocks.CHEST);
        ChestBlockEntity chest = helper.getBlockEntity(chestRel);
        helper.assertTrue(chest != null, "chest entity missing");
        chest.setItem(0, new ItemStack(Items.OAK_PLANKS, 16));
        BlockPos chestAbs = helper.absolutePos(chestRel);

        ServerPlayer[] bot = {null};
        CharacterRuntime[] runtime = {null};
        java.util.concurrent.CompletableFuture<String>[] asyncTake = new java.util.concurrent.CompletableFuture[1];
        boolean[] preemptedDuringHold = {false};

        boolean accepted = FakePlayer.createFake(server, "AMCPTakePreempt", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    fake.getInventory().clearContent();
                    AMCP.REGISTRY.bind(fake, "TakePreemptBot", true);
                    runtime[0] = AMCP.REGISTRY.byBody(fake.getUUID());
                    var tools = new io.github.amcp.mind.ActionTools(runtime[0]);
                    asyncTake[0] = java.util.concurrent.CompletableFuture.supplyAsync(() ->
                            tools.takeFromContainer(chestAbs.getX(), chestAbs.getY(), chestAbs.getZ(), "oak_planks", 8));
                });
        helper.assertTrue(accepted && bot[0] != null && runtime[0] != null, "preempt test bot failed");

        helper.succeedWhen(() -> {
            if (bot[0] == null || runtime[0] == null || asyncTake[0] == null) {
                helper.fail("waiting for setup");
                return;
            }
            bot[0].gameMode.tick();
            AMCP.REGISTRY.tickServer();
            if (!preemptedDuringHold[0]) {
                Intent active = runtime[0].arbiter().active();
                if (active != null && active.kind() == Intent.Kind.INTERACT
                        && bot[0].containerMenu != bot[0].inventoryMenu
                        && runtime[0].resourceLock().isHeldBy(BodyResourceLock.Slot.MENU, "interact.container")) {
                    helper.assertTrue(ChestBlockEntity.getOpenCount(level, chestAbs) >= 1,
                            "chest openCount must be >= 1 while INTERACT holds MENU lock");
                    runtime[0].stopAll();
                    preemptedDuringHold[0] = true;
                } else {
                    helper.fail("waiting for takeFromContainer INTERACT menu hold");
                    return;
                }
            }
            helper.assertTrue(preemptedDuringHold[0], "never preempted during INTERACT menu hold");
            helper.assertTrue(bot[0].containerMenu == bot[0].inventoryMenu,
                    "containerMenu must close immediately on stop preemption");
            helper.assertTrue(ChestBlockEntity.getOpenCount(level, chestAbs) == 0,
                    "chest openCount must be 0 immediately after stop preemption");
            helper.assertFalse(runtime[0].resourceLock().isHeldBy(BodyResourceLock.Slot.MENU, "interact.container"),
                    "MENU lock must be released immediately on stop preemption");
            helper.assertTrue(runtime[0].arbiter().active() == null,
                    "arbiter must be clear after stopAll");
            AMCP.REGISTRY.remove(bot[0].getUUID());
        });
    }

    @GameTest(template = "platform", timeoutTicks = 120, batch = "amcp_expedition_kit_store")
    public static void bulkStorePreservesExpeditionKitAndAllowsExplicitStore(GameTestHelper helper) {
        var level = helper.getLevel();
        var server = level.getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(2.5, 2.0, 2.5));
        BlockPos chestRel = new BlockPos(3, 2, 3);
        helper.setBlock(chestRel, Blocks.CHEST);
        ChestBlockEntity chest = helper.getBlockEntity(chestRel);
        helper.assertTrue(chest != null, "chest entity missing");
        BlockPos chestAbs = helper.absolutePos(chestRel);

        ServerPlayer[] bot = {null};
        boolean accepted = FakePlayer.createFake(server, "AMCPKitStoreBot", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    var inv = fake.getInventory();
                    inv.clearContent();
                    inv.add(new ItemStack(Items.WATER_BUCKET, 1));
                    inv.add(new ItemStack(Items.OAK_LOG, 24));
                    inv.add(new ItemStack(Items.COBBLESTONE, 48));
                    inv.add(new ItemStack(Items.TERRACOTTA, 10));
                });
        helper.assertTrue(accepted && bot[0] != null, "kit store bot failed");

        helper.runAfterDelay(5, () -> {
            var inv = bot[0].getInventory();
            var bulkOutcome = AmcpContainer.storeInto(bot[0], chestAbs, "surplus", 0, false);
            helper.assertTrue(bulkOutcome.ok(), "bulk store failed: " + bulkOutcome.message());
            helper.assertTrue(inv.countItem(Items.WATER_BUCKET) == 1,
                    "water bucket must stay in expedition kit, got=" + inv.countItem(Items.WATER_BUCKET));
            helper.assertTrue(inv.countItem(Items.OAK_LOG) == InventoryPolicy.BULK_KEEP_LOGS,
                    "must preserve 16 logs during bulk store, got=" + inv.countItem(Items.OAK_LOG));
            helper.assertTrue(inv.countItem(Items.COBBLESTONE) == InventoryPolicy.BULK_KEEP_SCAFFOLD_BLOCKS,
                    "must preserve 32 cobblestone during bulk store, got=" + inv.countItem(Items.COBBLESTONE));
            helper.assertTrue(inv.countItem(Items.TERRACOTTA) == 0,
                    "surplus terracotta should be stored, got=" + inv.countItem(Items.TERRACOTTA));

            // Explicit item store must still allow dumping logs when intentionally requested.
            var explicitOutcome = AmcpContainer.storeInto(bot[0], chestAbs, "oak_log", 0, false);
            helper.assertTrue(explicitOutcome.ok(), "explicit log store failed: " + explicitOutcome.message());
            helper.assertTrue(inv.countItem(Items.OAK_LOG) == 0,
                    "explicit store should deposit remaining logs, got=" + inv.countItem(Items.OAK_LOG));

            // Storing an item absent from main inventory (0 moved) must return ok=false (UX-01).
            var emptyStore = AmcpContainer.storeInto(bot[0], chestAbs, "diamond", 0, false);
            helper.assertTrue(!emptyStore.ok() && emptyStore.moved().isEmpty(),
                    "0-item store must return ok=false instead of SUCCEEDED: " + emptyStore);
            helper.succeed();
        });
    }

    @GameTest(template = "platform", timeoutTicks = 120, batch = "amcp_container_face_los")
    public static void containerCanReachSucceedsThroughExposedSideFaceAndBlocksSolidWall(GameTestHelper helper) {
        var level = helper.getLevel();
        var server = level.getServer();
        // Stand slightly higher so the edge oak_log at (3,3,2) blocks center LOS while the chest top face remains exposed.
        Vec3 spawn = helper.absoluteVec(new Vec3(2.5, 3.0, 2.5));
        BlockPos chestRel = new BlockPos(4, 3, 2);
        BlockPos frameRel = new BlockPos(3, 3, 2);
        helper.setBlock(new BlockPos(2, 2, 2), Blocks.STONE);
        helper.setBlock(chestRel, Blocks.CHEST);
        helper.setBlock(frameRel, Blocks.OAK_LOG);
        ChestBlockEntity chest = helper.getBlockEntity(chestRel);
        helper.assertTrue(chest != null, "chest entity missing");
        chest.setItem(0, new ItemStack(Items.APPLE, 4));
        BlockPos chestAbs = helper.absolutePos(chestRel);

        ServerPlayer[] bot = {null};
        boolean accepted = FakePlayer.createFake(server, "AMCPFaceLosBot", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(accepted && bot[0] != null, "face LOS bot failed");

        helper.runAfterDelay(5, () -> {
            helper.assertTrue(AmcpContainer.canReach(bot[0], chestAbs),
                    "chest with exposed top/side face should be reachable despite single edge frame");

            // Now build a solid wall sealing every face ray in front of the chest -> blocked!
            for (int dy = -1; dy <= 2; dy++) {
                for (int dz = -1; dz <= 1; dz++) {
                    helper.setBlock(frameRel.offset(0, dy, dz), Blocks.STONE);
                }
            }
            helper.assertFalse(AmcpContainer.canReach(bot[0], chestAbs),
                    "chest completely behind solid stone wall must fail reach check");
            helper.succeed();
        });
    }

    @GameTest(template = "platform", timeoutTicks = 120, batch = "amcp_drop_ignore_pickup")
    public static void droppedItemIsBlockedFromBotRePickupAndUpdatesFreeSlots(GameTestHelper helper) {
        var level = helper.getLevel();
        var server = level.getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(2.5, 2.0, 2.5));
        ServerPlayer[] bot = {null};
        CharacterRuntime[] runtime = {null};

        boolean accepted = FakePlayer.createFake(server, "AMCPDropIgnoreBot", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    var inv = fake.getInventory();
                    for (int i = 0; i < 36; i++) {
                        inv.setItem(i, new ItemStack(Items.DIRT, 1));
                    }
                    AMCP.REGISTRY.bind(fake, "DropIgnoreBot", true);
                    runtime[0] = AMCP.REGISTRY.byBody(fake.getUUID());
                });
        helper.assertTrue(accepted && bot[0] != null && runtime[0] != null, "drop bot failed");

        helper.runAfterDelay(5, () -> {
            var inv = bot[0].getInventory();
            helper.assertTrue(InventoryPolicy.freeMainSlots(bot[0]) == 0, "expected full inventory");
            // Simulate dropping one stack directly like InteractActuator.executeDrop
            ItemStack pulled = inv.removeItem(0, 1);
            var dropEntity = bot[0].drop(pulled, false, true);
            helper.assertTrue(dropEntity != null, "drop entity missing");
            InventoryPolicy.markIgnoredDrop(bot[0], dropEntity.getUUID(), level.getGameTime() + 1200L);
            if (runtime[0].controller() != null) {
                runtime[0].controller().getItemStorage().registerSlotAction();
            }

            helper.assertTrue(InventoryPolicy.freeMainSlots(bot[0]) == 1,
                    "freeMainSlots must immediately reflect dropped slot");
            helper.assertTrue(InventoryPolicy.isDropIgnored(bot[0], dropEntity.getUUID()),
                    "dropped item must be marked ignored for bot");

            // Attempt pickup touch: Forge ItemEntityPickupEvent.Pre hook blocks bot from re-picking it up.
            dropEntity.setNoPickUpDelay();
            dropEntity.playerTouch(bot[0]);
            helper.assertTrue(dropEntity.isAlive(),
                    "bot must not re-pick up its own dropped item while ignored");
            helper.assertTrue(InventoryPolicy.freeMainSlots(bot[0]) == 1,
                    "inventory free slot must remain 1 after ignored drop touch");
            AMCP.REGISTRY.remove(bot[0].getUUID());
            helper.succeed();
        });
    }

    @GameTest(template = "platform", timeoutTicks = 120, batch = "amcp_safety_hysteresis_burial")
    public static void safetyCautionHysteresisAndSolidSuffocationBreakCheck(GameTestHelper helper) {
        var level = helper.getLevel();
        var server = level.getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(2.5, 2.0, 2.5));
        BlockPos stoneRel = new BlockPos(3, 3, 2);
        helper.setBlock(stoneRel, Blocks.STONE);
        BlockPos stoneAbs = helper.absolutePos(stoneRel);

        ServerPlayer[] bot = {null};
        CharacterRuntime[] runtime = {null};
        boolean accepted = FakePlayer.createFake(server, "AMCPSafetyHystBot", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    fake.setHealth(10.0f);
                    AMCP.REGISTRY.bind(fake, "SafetyHystBot", true);
                    runtime[0] = AMCP.REGISTRY.byBody(fake.getUUID());
                });
        helper.assertTrue(accepted && bot[0] != null && runtime[0] != null, "safety bot failed");

        helper.runAfterDelay(3, () -> {
            SafetyGovernor gov = runtime[0].safety();
            gov.tick(bot[0], runtime[0].arbiter(), runtime[0].driver());
            helper.assertTrue(gov.state() == SafetyGovernor.State.CAUTION,
                    "low HP should enter CAUTION, got " + gov.state());

            // Recover HP to full: hysteresis must keep CAUTION for a few ticks rather than flickering immediately.
            bot[0].setHealth(20.0f);
            gov.tick(bot[0], runtime[0].arbiter(), runtime[0].driver());
            helper.assertTrue(gov.state() == SafetyGovernor.State.CAUTION,
                    "caution should hold briefly with hysteresis before returning to NORMAL, got " + gov.state());

            // Solid suffocating stone is only breakable when allowSolidSuffocation=true (in wall).
            helper.assertFalse(SafetyGovernor.isBreakableBurial(level, stoneAbs, false),
                    "ordinary stone should not break when not suffocating");
            helper.assertTrue(SafetyGovernor.isBreakableBurial(level, stoneAbs, true),
                    "suffocating solid stone should be breakable during IN_WALL recovery");

            AMCP.REGISTRY.remove(bot[0].getUUID());
            helper.succeed();
        });
    }

    @GameTest(template = "platform", timeoutTicks = 80, batch = "amcp_read_special_components")
    public static void readContainerReportSurfacesEnchantsAffixComponentsAndNestedLoot(GameTestHelper helper) {
        var level = helper.getLevel();
        var server = level.getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(2.5, 2.0, 2.5));
        BlockPos chestRel = new BlockPos(3, 2, 3);
        helper.setBlock(chestRel, Blocks.CHEST);
        ChestBlockEntity chest = helper.getBlockEntity(chestRel);
        BlockPos chestAbs = helper.absolutePos(chestRel);

        ItemStack enchantedBoots = new ItemStack(Items.GOLDEN_BOOTS);
        var prot = level.registryAccess()
                .registryOrThrow(net.minecraft.core.registries.Registries.ENCHANTMENT)
                .getHolderOrThrow(net.minecraft.world.item.enchantment.Enchantments.PROTECTION);
        enchantedBoots.enchant(prot, 2);

        ItemStack nestedChest = new ItemStack(Items.CHEST);
        nestedChest.set(net.minecraft.core.component.DataComponents.CONTAINER,
                net.minecraft.world.item.component.ItemContainerContents.fromItems(java.util.List.of(
                        new ItemStack(Items.GOLD_INGOT, 3),
                        new ItemStack(Items.IRON_BLOCK, 1))));

        ItemStack namedTome = new ItemStack(Items.BOOK);
        namedTome.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME,
                net.minecraft.network.chat.Component.literal("Ancient Reliquary Guide"));
        namedTome.set(net.minecraft.core.component.DataComponents.RARITY,
                net.minecraft.world.item.Rarity.RARE);

        chest.setItem(0, enchantedBoots);
        chest.setItem(1, nestedChest);
        chest.setItem(2, namedTome);
        chest.setChanged();

        ServerPlayer[] bot = {null};
        boolean accepted = FakePlayer.createFake(server, "AMCPSpecialLootBot", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(accepted && bot[0] != null, "special loot bot failed");

        helper.runAfterDelay(4, () -> {
            AmcpContainer.ReadOutcome outcome = AmcpContainer.readContainerReport(bot[0], chestAbs, false);
            helper.assertTrue(outcome.ok(), "readContainerReport must succeed: " + outcome.message());
            String msg = outcome.message();
            helper.assertTrue(msg.contains("附魔:protection"),
                    "container report must surface item enchantments, got: " + msg);
            helper.assertTrue(msg.contains("内含物:") && msg.contains("gold_ingotx3") && msg.contains("iron_blockx1"),
                    "container report must surface nested container contents, got: " + msg);
            helper.assertTrue(msg.contains("Ancient Reliquary Guide") && msg.contains("稀有:rare"),
                    "container report must surface custom-named rare items, got: " + msg);

            // Also verify inventory opportunity summary exposes the same rich component details.
            bot[0].getInventory().setItem(0, nestedChest.copy());
            String opp = ModpackSalienceEngine.summarizeInventoryOpportunities(bot[0]);
            helper.assertTrue(opp.contains("内含物:gold_ingotx3"),
                    "inventory opportunities must expose nested chest loot, got: " + opp);

            bot[0].discard();
            helper.succeed();
        });
    }

    @GameTest(template = "platform", timeoutTicks = 80, batch = "amcp_unequip_safe_and_special_recipe")
    public static void equipUnequipWorksAndSpecialUpgradeRecipesAreSupported(GameTestHelper helper) {
        var level = helper.getLevel();
        var server = level.getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(2.5, 2.0, 2.5));
        ServerPlayer[] bot = {null};
        CharacterRuntime[] runtime = {null};

        boolean accepted = FakePlayer.createFake(server, "AMCPUnequipBot", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    fake.getInventory().clearContent();
                    fake.setItemSlot(net.minecraft.world.entity.EquipmentSlot.CHEST, new ItemStack(Items.IRON_CHESTPLATE));
                    AMCP.REGISTRY.bind(fake, "UnequipBot", true);
                    runtime[0] = AMCP.REGISTRY.byBody(fake.getUUID());
                });
        helper.assertTrue(accepted && bot[0] != null && runtime[0] != null, "unequip bot failed");

        helper.runAfterDelay(3, () -> {
            // 1. Concrete ShapedRecipe subclass overriding isSpecial() == true (like BackpackUpgradeRecipe) must be accepted.
            var pattern = net.minecraft.world.item.crafting.ShapedRecipePattern.of(
                    Map.of('#', net.minecraft.world.item.crafting.Ingredient.of(Items.IRON_INGOT),
                           'C', net.minecraft.world.item.crafting.Ingredient.of(Items.CHEST)),
                    java.util.List.of("###", "#C#", "###"));
            var upgradeRecipe = new net.minecraft.world.item.crafting.ShapedRecipe(
                    "test_upgrade", net.minecraft.world.item.crafting.CraftingBookCategory.MISC,
                    pattern, new ItemStack(Items.IRON_BLOCK)) {
                @Override
                public boolean isSpecial() {
                    return true;
                }
            };
            helper.assertTrue(com.player2.playerengine.tasks.crafting.resolver.RecipeAccessImpl
                            .isSupportedCraftingRecipe(upgradeRecipe),
                    "concrete ShapedRecipe with isSpecial()==true must be accepted for upgrade crafting");
            var dynamicRecipe = new net.minecraft.world.item.crafting.RepairItemRecipe(
                    net.minecraft.world.item.crafting.CraftingBookCategory.EQUIPMENT);
            helper.assertFalse(com.player2.playerengine.tasks.crafting.resolver.RecipeAccessImpl
                            .isSupportedCraftingRecipe(dynamicRecipe),
                    "dynamic CustomRecipe must remain excluded");

            // 2. equip(item, "unequip") refuses when main inventory is full (free=0/36), preserving worn gear.
            for (int i = 0; i < 36; i++) {
                bot[0].getInventory().setItem(i, new ItemStack(Items.COBBLESTONE, 64));
            }
            var fullRes = runtime[0].equipItem("iron_chestplate", "unequip");
            helper.assertTrue(fullRes.isAccepted(), "full unequip intent must be accepted");
            runtime[0].tick(1L);
            var fullDone = runtime[0].arbiter().resultOf(fullRes.intentId());
            helper.assertTrue(fullDone != null && fullDone.status() == IntentResult.Status.FAILED,
                    "unequip on full backpack must fail safely without dropping worn item: " + fullDone);
            helper.assertTrue(bot[0].getItemBySlot(net.minecraft.world.entity.EquipmentSlot.CHEST).is(Items.IRON_CHESTPLATE),
                    "chestplate must stay worn when inventory full");

            // 3. With 1 free slot, equip(item, "unequip") moves chestplate safely back into main inventory.
            bot[0].getInventory().setItem(0, ItemStack.EMPTY);
            var okRes = runtime[0].equipItem("iron_chestplate", "unequip");
            helper.assertTrue(okRes.isAccepted(), "unequip intent must be accepted");
            runtime[0].tick(2L);
            var okDone = runtime[0].arbiter().resultOf(okRes.intentId());
            helper.assertTrue(okDone != null && okDone.status() == IntentResult.Status.SUCCEEDED,
                    "unequip with free slot must succeed, got: " + okDone);
            helper.assertTrue(bot[0].getItemBySlot(net.minecraft.world.entity.EquipmentSlot.CHEST).isEmpty(),
                    "chest slot must be empty after unequip");
            helper.assertTrue(bot[0].getInventory().countItem(Items.IRON_CHESTPLATE) == 1,
                    "chestplate must now be in main inventory");

            AMCP.REGISTRY.remove(bot[0].getUUID());
            helper.succeed();
        });
    }
}
