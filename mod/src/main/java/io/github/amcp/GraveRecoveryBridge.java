package io.github.amcp;

import io.github.amcp.spi.ModpackCapabilityRegistry;
import io.github.amcp.spi.ModpackSpi;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NumericTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.component.LodestoneTracker;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ShulkerBoxBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.items.IItemHandler;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Capability-first death location &amp; gravestone recovery bridge across modpacks:
 * routes through {@link ModpackCapabilityRegistry#graveProviders()} (Corail Tombstone,
 * generic death keys / obituaries / lodestone compasses, vanilla {@code lastDeathLocation},
 * and external ServiceLoader providers) plus a 5-stage claim pipeline at the grave block/corpse.
 */
public final class GraveRecoveryBridge {

    private static final boolean TOMBSTONE_AVAILABLE;
    private static final Object TB_DEATH_HANDLER_INSTANCE;
    private static final Method TB_HANDLE_RESPAWN;
    private static final Method TB_GET_LAST_GRAVE;
    private static final Method TB_LOC_IS_ORIGIN;
    private static final Method TB_LOC_GET_POS;
    private static final Method TB_LOC_GET_DIM_STRING;
    private static final Class<?> TB_ITEM_GRAVE_KEY_CLASS;
    private static final Method TB_KEY_GET_TOMB_POS;
    private static final Method TB_IS_PLAYER_GRAVE;
    private static final Class<?> TB_BE_PLAYER_GRAVE_CLASS;
    private static final Method TB_BE_GIVE_INVENTORY;

    private static final Pattern LORE_COORD_PATTERN =
            Pattern.compile("(-?\\d+)\\s*[,;/\\s]\\s*(-?\\d+)\\s*[,;/\\s]\\s*(-?\\d+)");

    static {
        Object tbDeathInstance = null;
        Method tbHandleRespawn = null;
        Method tbGetLastGrave = null;
        Method tbLocIsOrigin = null;
        Method tbLocGetPos = null;
        Method tbLocGetDimString = null;
        Class<?> tbGraveKeyClass = null;
        Method tbKeyGetTombPos = null;
        Method tbIsPlayerGrave = null;
        Class<?> tbBePlayerGraveClass = null;
        Method tbBeGiveInventory = null;
        boolean tbOk = false;
        try {
            Class<?> dhClass = Class.forName("ovh.corail.tombstone.helper.DeathHandler");
            Class<?> locClass = Class.forName("ovh.corail.tombstone.helper.Location");
            tbGraveKeyClass = Class.forName("ovh.corail.tombstone.item.ItemGraveKey");
            Class<?> modBlocksClass = Class.forName("ovh.corail.tombstone.registry.ModBlocks");
            tbBePlayerGraveClass = Class.forName("ovh.corail.tombstone.block.entity.BlockEntityPlayerGrave");
            tbDeathInstance = dhClass.getField("INSTANCE").get(null);
            tbHandleRespawn = dhClass.getMethod("handleRespawn", ServerPlayer.class);
            tbGetLastGrave = dhClass.getMethod("getLastGrave", net.minecraft.server.MinecraftServer.class, ServerPlayer.class);
            tbLocIsOrigin = locClass.getMethod("isOrigin");
            tbLocGetPos = locClass.getMethod("getPos");
            tbLocGetDimString = locClass.getMethod("getDimString");
            tbKeyGetTombPos = tbGraveKeyClass.getMethod("getTombPos", ItemStack.class);
            tbIsPlayerGrave = modBlocksClass.getMethod("isPlayerGrave", Block.class);
            tbBeGiveInventory = tbBePlayerGraveClass.getMethod("giveInventory", ServerPlayer.class);
            tbOk = tbDeathInstance != null;
        } catch (ReflectiveOperationException notInstalled) {
            tbOk = false;
        }
        TOMBSTONE_AVAILABLE = tbOk;
        TB_DEATH_HANDLER_INSTANCE = tbDeathInstance;
        TB_HANDLE_RESPAWN = tbHandleRespawn;
        TB_GET_LAST_GRAVE = tbGetLastGrave;
        TB_LOC_IS_ORIGIN = tbLocIsOrigin;
        TB_LOC_GET_POS = tbLocGetPos;
        TB_LOC_GET_DIM_STRING = tbLocGetDimString;
        TB_ITEM_GRAVE_KEY_CLASS = tbGraveKeyClass;
        TB_KEY_GET_TOMB_POS = tbKeyGetTombPos;
        TB_IS_PLAYER_GRAVE = tbIsPlayerGrave;
        TB_BE_PLAYER_GRAVE_CLASS = tbBePlayerGraveClass;
        TB_BE_GIVE_INVENTORY = tbBeGiveInventory;
    }

    private GraveRecoveryBridge() {
    }

    public static boolean hasTombstoneSupport() {
        return TOMBSTONE_AVAILABLE;
    }

    /** Fallback safeguard restoring soulbound items / death keys after respawn. */
    public static void onBotRespawnedFromDeath(ServerPlayer bot) {
        if (bot == null || !TOMBSTONE_AVAILABLE || TB_DEATH_HANDLER_INSTANCE == null || TB_HANDLE_RESPAWN == null) {
            return;
        }
        CompoundTag persisted = bot.getPersistentData().getCompound(Player.PERSISTED_NBT_TAG);
        if (!persisted.getBoolean("tb_is_player_dead")) {
            return;
        }
        try {
            TB_HANDLE_RESPAWN.invoke(TB_DEATH_HANDLER_INSTANCE, bot);
        } catch (ReflectiveOperationException error) {
            AMCP.LOG.warn("[AMCP] Corail Tombstone handleRespawn failed: {}", error.toString());
        }
    }

    /**
     * Resolves the bot's active gravestone or death location by querying registered
     * {@link ModpackCapabilityRegistry#graveProviders()} in priority order.
     */
    public static Optional<ModpackPlayerBridge.GraveTarget> findLastGraveLocation(ServerPlayer bot) {
        if (bot == null) return Optional.empty();
        ModpackSpiBootstrap.ensureInitialized();
        for (ModpackSpi.GraveProvider provider : ModpackCapabilityRegistry.graveProviders()) {
            try {
                Optional<ModpackSpi.GraveLocation> found = provider.locateLastGrave(bot);
                if (found != null && found.isPresent()) {
                    ModpackSpi.GraveLocation loc = found.get();
                    return Optional.of(new ModpackPlayerBridge.GraveTarget(
                            loc.dimension(),
                            new BlockPos(loc.x(), loc.y(), loc.z()),
                            loc.source()));
                }
            } catch (RuntimeException error) {
                AMCP.LOG.warn("[AMCP] grave provider {} failed: {}", provider.id(), error.toString());
            }
        }
        return Optional.empty();
    }

    /** Queries Corail Tombstone keys and DeathHandler directly (used by {@code tombstone:corail} SPI). */
    public static Optional<ModpackPlayerBridge.GraveTarget> findCorailTombstoneGrave(ServerPlayer bot) {
        if (bot == null || !TOMBSTONE_AVAILABLE) return Optional.empty();
        try {
            if (TB_ITEM_GRAVE_KEY_CLASS != null && TB_KEY_GET_TOMB_POS != null) {
                List<ItemStack> allStacks = new ArrayList<>(bot.getInventory().items);
                allStacks.addAll(bot.getInventory().offhand);
                for (ItemStack st : allStacks) {
                    if (st != null && !st.isEmpty() && TB_ITEM_GRAVE_KEY_CLASS.isInstance(st.getItem())) {
                        Object loc = TB_KEY_GET_TOMB_POS.invoke(st.getItem(), st);
                        Optional<ModpackPlayerBridge.GraveTarget> parsed =
                                parseTombstoneLocation(loc, "tombstone:grave_key");
                        if (parsed.isPresent()) return parsed;
                    }
                }
            }
            if (bot.getServer() != null && TB_DEATH_HANDLER_INSTANCE != null && TB_GET_LAST_GRAVE != null) {
                Object loc = TB_GET_LAST_GRAVE.invoke(TB_DEATH_HANDLER_INSTANCE, bot.getServer(), bot);
                Optional<ModpackPlayerBridge.GraveTarget> parsed =
                        parseTombstoneLocation(loc, "tombstone:last_grave");
                if (parsed.isPresent()) return parsed;
            }
        } catch (ReflectiveOperationException error) {
            AMCP.LOG.warn("[AMCP] findCorailTombstoneGrave failed: {}", error.toString());
        }
        return Optional.empty();
    }

    /** Scans death keys, obituaries, lodestone trackers, and custom NBT coords (used by {@code amcp:death_item_nbt} SPI). */
    public static Optional<ModpackPlayerBridge.GraveTarget> findDeathItemGrave(ServerPlayer bot) {
        if (bot == null) return Optional.empty();
        String fallbackDim = bot.level() != null
                ? bot.level().dimension().location().toString()
                : "minecraft:overworld";
        List<ItemStack> scanStacks = new ArrayList<>(bot.getInventory().items);
        scanStacks.addAll(bot.getInventory().offhand);
        for (ItemStack st : scanStacks) {
            if (st == null || st.isEmpty()) continue;
            LodestoneTracker tracker = st.get(DataComponents.LODESTONE_TRACKER);
            if (tracker != null && tracker.target().isPresent()) {
                GlobalPos gp = tracker.target().get();
                return Optional.of(new ModpackPlayerBridge.GraveTarget(
                        gp.dimension().location().toString(), gp.pos(), "item:lodestone_tracker"));
            }
            String path = BuiltInRegistries.ITEM.getKey(st.getItem()).getPath().toLowerCase(Locale.ROOT);
            boolean graveKeyHint = path.contains("grave") || path.contains("tomb")
                    || path.contains("obituary") || path.contains("corpse")
                    || path.contains("death") || path.contains("compass");
            if (!graveKeyHint) continue;

            CustomData custom = st.get(DataComponents.CUSTOM_DATA);
            if (custom != null) {
                Optional<ModpackPlayerBridge.GraveTarget> tagPos =
                        extractGraveTargetFromTag(custom.copyTag(), fallbackDim, 0);
                if (tagPos.isPresent()) return tagPos;
            }
            ItemLore lore = st.get(DataComponents.LORE);
            if (lore != null) {
                for (Component line : lore.lines()) {
                    Matcher m = LORE_COORD_PATTERN.matcher(line.getString());
                    if (m.find()) {
                        try {
                            int x = Integer.parseInt(m.group(1));
                            int y = Integer.parseInt(m.group(2));
                            int z = Integer.parseInt(m.group(3));
                            if (y >= -128 && y <= 512) {
                                return Optional.of(new ModpackPlayerBridge.GraveTarget(
                                        fallbackDim, new BlockPos(x, y, z), "item:lore"));
                            }
                        } catch (NumberFormatException ignored) {
                            // Ignore malformed coordinate lore fragments while checking remaining lines.
                        }
                    }
                }
            }
        }
        return Optional.empty();
    }

    /** Returns true if {@code block} is a player death gravestone block (Corail Tombstone, YIGD, Gravestone, Corpse, etc.). */
    public static boolean isPlayerGraveBlock(Block block) {
        if (block == null || block == Blocks.AIR) return false;
        if (TOMBSTONE_AVAILABLE && TB_IS_PLAYER_GRAVE != null) {
            try {
                if (Boolean.TRUE.equals(TB_IS_PLAYER_GRAVE.invoke(null, block))) {
                    return true;
                }
            } catch (ReflectiveOperationException ignored) {
                // Fall back to generic gravestone naming check.
            }
        }
        ResourceLocation key = BuiltInRegistries.BLOCK.getKey(block);
        String ns = key.getNamespace().toLowerCase(Locale.ROOT);
        String path = key.getPath().toLowerCase(Locale.ROOT);
        if (path.contains("gravel") || path.contains("decorative")
                || path.contains("abandoned") || path.contains("mossy")
                || path.contains("cracked") || path.contains("broken")) {
            return false;
        }
        if ("grave".equals(path) || "gravestone".equals(path) || "player_grave".equals(path)
                || "tomb".equals(path) || "tombstone".equals(path) || "death_chest".equals(path)) {
            return true;
        }
        return (ns.contains("tomb") || ns.contains("yigd") || ns.contains("grave")
                || ns.contains("corpse") || ns.contains("death"))
                && (path.contains("grave") || path.contains("tomb") || path.contains("corpse")
                || path.contains("urn") || path.contains("chest"));
    }

    /** Universal 5-stage grave/corpse recovery pipeline at or within 3 blocks of {@code targetPos}. */
    public static String tryClaimGraveAt(ServerPlayer bot, ServerLevel level, BlockPos targetPos) {
        if (bot == null || level == null || targetPos == null) return null;

        int beforeItems = countTotalInventoryItems(bot);
        int beforeXp = bot.totalExperience;
        boolean interactedAnything = false;
        boolean clearedCorpse = false;

        List<Entity> corpses = level.getEntities(bot, new AABB(targetPos).inflate(4.0), e -> {
            if (!e.isAlive() || e instanceof Player || e instanceof ItemEntity) return false;
            ResourceLocation typeId = BuiltInRegistries.ENTITY_TYPE.getKey(e.getType());
            String ns = typeId.getNamespace().toLowerCase(Locale.ROOT);
            String path = typeId.getPath().toLowerCase(Locale.ROOT);
            return ns.contains("corpse") || path.contains("corpse") || path.contains("grave");
        });
        boolean wasSneaking = bot.isShiftKeyDown();
        try {
            bot.setShiftKeyDown(true);
            for (Entity corpse : corpses) {
                interactedAnything = true;
                bot.interactOn(corpse, InteractionHand.MAIN_HAND);
                drainActiveMenuToBot(bot);
                if (corpse instanceof Container container) {
                    drainContainerToBot(bot, container);
                }
                IItemHandler entCap = corpse.getCapability(Capabilities.ItemHandler.ENTITY, null);
                if (entCap != null) {
                    drainItemHandlerToBot(bot, entCap);
                }
                bot.interactOn(corpse, InteractionHand.MAIN_HAND);
                if (!corpse.isAlive()) {
                    clearedCorpse = true;
                }
            }

            BlockPos gravePos = findNearestGraveBlock(level, targetPos, 3, bot);
            BlockPos sweepCenter = gravePos != null ? gravePos : targetPos;

            if (gravePos != null) {
                interactedAnything = true;
                BlockState state = level.getBlockState(gravePos);
                BlockEntity be = level.getBlockEntity(gravePos);

                InteractionHand hand = !(bot.getMainHandItem().getItem() instanceof BlockItem)
                        ? InteractionHand.MAIN_HAND
                        : (!(bot.getOffhandItem().getItem() instanceof BlockItem)
                        ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND);
                BlockHitResult hit = new BlockHitResult(Vec3.atCenterOf(gravePos), Direction.UP, gravePos, false);
                bot.gameMode.useItemOn(bot, level, bot.getItemInHand(hand), hand, hit);
                drainActiveMenuToBot(bot);

                if (level.isLoaded(gravePos) && isPlayerGraveBlockOrOwned(level.getBlockState(gravePos), level.getBlockEntity(gravePos), bot)) {
                    level.getBlockState(gravePos).entityInside(level, gravePos, bot);
                }

                if (TOMBSTONE_AVAILABLE && TB_BE_PLAYER_GRAVE_CLASS != null && TB_BE_GIVE_INVENTORY != null) {
                    BlockEntity currentBe = level.getBlockEntity(gravePos);
                    if (currentBe != null && TB_BE_PLAYER_GRAVE_CLASS.isInstance(currentBe)) {
                        TB_BE_GIVE_INVENTORY.invoke(currentBe, bot);
                    }
                }

                if (level.isLoaded(gravePos)) {
                    BlockState remainState = level.getBlockState(gravePos);
                    BlockEntity remainBe = level.getBlockEntity(gravePos);
                    if (isPlayerGraveBlockOrOwned(remainState, remainBe, bot)) {
                        if (remainBe instanceof Container container) {
                            drainContainerToBot(bot, container);
                        }
                        IItemHandler blockHandler = level.getCapability(
                                Capabilities.ItemHandler.BLOCK, gravePos, remainState, remainBe, Direction.UP);
                        if (blockHandler == null) {
                            blockHandler = level.getCapability(
                                    Capabilities.ItemHandler.BLOCK, gravePos, remainState, remainBe, null);
                        }
                        if (blockHandler != null) {
                            drainItemHandlerToBot(bot, blockHandler);
                        }
                        if (isPlayerGraveBlock(level.getBlockState(gravePos).getBlock())) {
                            bot.gameMode.destroyBlock(gravePos);
                        }
                    }
                }
            }

            for (ItemEntity drop : level.getEntitiesOfClass(
                    ItemEntity.class, new AABB(sweepCenter).inflate(4.5), Entity::isAlive)) {
                drop.setNoPickUpDelay();
                drop.playerTouch(bot);
            }
            for (ExperienceOrb orb : level.getEntitiesOfClass(
                    ExperienceOrb.class, new AABB(sweepCenter).inflate(4.5), Entity::isAlive)) {
                bot.takeXpDelay = 0;
                orb.playerTouch(bot);
            }
            bot.getInventory().setChanged();
            bot.containerMenu.broadcastChanges();

            if (!interactedAnything) return null;
            int afterItems = countTotalInventoryItems(bot);
            int gained = Math.max(0, afterItems - beforeItems);
            boolean gainedXp = bot.totalExperience > beforeXp;
            boolean graveRemoved = gravePos != null
                    && (!level.isLoaded(gravePos) || !isPlayerGraveBlock(level.getBlockState(gravePos).getBlock()));
            if (graveRemoved || clearedCorpse || gained > 0 || gainedXp) {
                return "SUCCEEDED (已成功找回并领取坟墓/遗骸 @" + sweepCenter.toShortString()
                        + "，共取回 " + gained + " 件物品)";
            }
            return null;
        } catch (Exception error) {
            AMCP.LOG.warn("[AMCP] tryClaimGraveAt failed at {}: {}", targetPos, error.toString());
            return null;
        } finally {
            bot.setShiftKeyDown(wasSneaking);
            if (bot.containerMenu != bot.inventoryMenu) {
                bot.closeContainer();
            }
        }
    }

    private static Optional<ModpackPlayerBridge.GraveTarget> extractGraveTargetFromTag(
            CompoundTag tag, String fallbackDim, int depth) {
        if (tag == null || tag.isEmpty() || depth > 3) return Optional.empty();
        String dim = extractDimensionFromTag(tag, fallbackDim);

        String[] arrayKeys = {"DeathPos", "deathPos", "GravePos", "gravePos", "TombPos", "tombPos", "Pos", "pos"};
        for (String ak : arrayKeys) {
            if (tag.contains(ak, Tag.TAG_INT_ARRAY)) {
                int[] arr = tag.getIntArray(ak);
                if (arr.length == 3) {
                    return Optional.of(new ModpackPlayerBridge.GraveTarget(
                            dim, new BlockPos(arr[0], arr[1], arr[2]), "item:custom_data"));
                }
            }
        }

        Integer x = readIntTag(tag, "x", "X", "posX", "PosX", "deathX", "DeathX", "graveX", "GraveX");
        Integer y = readIntTag(tag, "y", "Y", "posY", "PosY", "deathY", "DeathY", "graveY", "GraveY");
        Integer z = readIntTag(tag, "z", "Z", "posZ", "PosZ", "deathZ", "DeathZ", "graveZ", "GraveZ");
        if (x != null && y != null && z != null) {
            return Optional.of(new ModpackPlayerBridge.GraveTarget(
                    dim, new BlockPos(x, y, z), "item:custom_data"));
        }

        for (String subKey : tag.getAllKeys()) {
            if (tag.contains(subKey, Tag.TAG_COMPOUND)) {
                Optional<ModpackPlayerBridge.GraveTarget> nested =
                        extractGraveTargetFromTag(tag.getCompound(subKey), dim, depth + 1);
                if (nested.isPresent()) return nested;
            }
        }
        return Optional.empty();
    }

    private static Integer readIntTag(CompoundTag tag, String... keys) {
        for (String k : keys) {
            Tag t = tag.get(k);
            if (t instanceof NumericTag num) {
                return num.getAsInt();
            }
        }
        return null;
    }

    private static String extractDimensionFromTag(CompoundTag tag, String fallbackDim) {
        String[] dimKeys = {"dimension", "Dimension", "dim", "Dim", "world", "World"};
        for (String k : dimKeys) {
            if (tag.contains(k, Tag.TAG_STRING)) {
                String val = tag.getString(k);
                if (val != null && !val.isBlank()) {
                    return val.contains(":") ? val : "minecraft:" + val;
                }
            }
        }
        return fallbackDim;
    }

    private static Optional<ModpackPlayerBridge.GraveTarget> parseTombstoneLocation(Object loc, String source)
            throws ReflectiveOperationException {
        if (loc == null || TB_LOC_IS_ORIGIN == null || TB_LOC_GET_POS == null || TB_LOC_GET_DIM_STRING == null) {
            return Optional.empty();
        }
        if (Boolean.TRUE.equals(TB_LOC_IS_ORIGIN.invoke(loc))) {
            return Optional.empty();
        }
        BlockPos pos = (BlockPos) TB_LOC_GET_POS.invoke(loc);
        String dim = String.valueOf(TB_LOC_GET_DIM_STRING.invoke(loc));
        if (pos == null) return Optional.empty();
        if (dim == null || dim.isBlank()) dim = "minecraft:overworld";
        return Optional.of(new ModpackPlayerBridge.GraveTarget(dim, pos.immutable(), source));
    }

    private static void drainActiveMenuToBot(ServerPlayer bot) {
        AbstractContainerMenu menu = bot.containerMenu;
        if (menu == null || menu == bot.inventoryMenu) return;
        try {
            Inventory botInv = bot.getInventory();
            for (int i = 0; i < menu.slots.size(); i++) {
                Slot slot = menu.slots.get(i);
                if (slot == null || slot.container == botInv || !slot.hasItem()) continue;
                menu.quickMoveStack(bot, i);
                if (slot.hasItem()) {
                    ItemStack st = slot.remove(slot.getItem().getCount());
                    if (!st.isEmpty() && !botInv.add(st)) {
                        bot.drop(st, false, true);
                    }
                }
            }
            menu.broadcastChanges();
        } finally {
            bot.closeContainer();
        }
    }

    private static void drainContainerToBot(ServerPlayer bot, Container container) {
        for (int i = 0; i < container.getContainerSize(); i++) {
            ItemStack st = container.removeItemNoUpdate(i);
            if (!st.isEmpty() && !bot.getInventory().add(st)) {
                bot.drop(st, false, true);
            }
        }
        container.setChanged();
    }

    private static void drainItemHandlerToBot(ServerPlayer bot, IItemHandler handler) {
        for (int i = 0; i < handler.getSlots(); i++) {
            ItemStack st = handler.getStackInSlot(i);
            if (st.isEmpty()) continue;
            ItemStack extracted = handler.extractItem(i, st.getCount(), false);
            if (!extracted.isEmpty() && !bot.getInventory().add(extracted)) {
                bot.drop(extracted, false, true);
            }
        }
    }

    private static boolean isPlayerGraveBlockOrOwned(BlockState state, BlockEntity be, ServerPlayer bot) {
        if (state == null || state.isAir()) return false;
        Block block = state.getBlock();
        if (isPlayerGraveBlock(block)) return true;
        if (be == null || bot == null) return false;
        if (block instanceof net.minecraft.world.level.block.ChestBlock
                || block instanceof net.minecraft.world.level.block.BarrelBlock
                || block instanceof ShulkerBoxBlock
                || block instanceof net.minecraft.world.level.block.AbstractFurnaceBlock
                || block instanceof net.minecraft.world.level.block.BedBlock
                || block instanceof net.minecraft.world.level.block.SignBlock
                || ModpackRegistryAdapter.workstationShortName(block) != null) {
            return false;
        }
        try {
            CompoundTag nbt = be.saveWithoutMetadata(bot.registryAccess());
            String s = nbt.toString();
            boolean ownerMatch = s.contains(bot.getStringUUID()) || s.contains(bot.getGameProfile().getName());
            if (!ownerMatch) return false;
            String blockKey = BuiltInRegistries.BLOCK.getKey(block).toString().toLowerCase(Locale.ROOT);
            String beClass = be.getClass().getName().toLowerCase(Locale.ROOT);
            String lowerNbt = s.toLowerCase(Locale.ROOT);
            String combined = blockKey + " " + beClass + " " + lowerNbt;
            return combined.contains("grave") || combined.contains("tomb")
                    || combined.contains("corpse") || combined.contains("death")
                    || combined.contains("urn") || combined.contains("yigd");
        } catch (RuntimeException error) {
            AMCP.LOG.warn("[AMCP] grave NBT inspection failed for {}: {}", block, error.toString());
            return false;
        }
    }

    private static BlockPos findNearestGraveBlock(ServerLevel level, BlockPos center, int radius, ServerPlayer bot) {
        if (level.isLoaded(center) && isPlayerGraveBlockOrOwned(
                level.getBlockState(center), level.getBlockEntity(center), bot)) {
            return center.immutable();
        }
        BlockPos best = null;
        double bestDist = Double.MAX_VALUE;
        BlockPos.MutableBlockPos cur = new BlockPos.MutableBlockPos();
        for (int dy = -radius; dy <= radius; dy++) {
            for (int dx = -radius; dx <= radius; dx++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    cur.set(center.getX() + dx, center.getY() + dy, center.getZ() + dz);
                    if (!level.isLoaded(cur)) continue;
                    BlockState bs = level.getBlockState(cur);
                    if (isPlayerGraveBlock(bs.getBlock())
                            || (Math.abs(dx) <= 1 && Math.abs(dy) <= 1 && Math.abs(dz) <= 1
                            && isPlayerGraveBlockOrOwned(bs, level.getBlockEntity(cur), bot))) {
                        double d = center.distSqr(cur);
                        if (d < bestDist) {
                            bestDist = d;
                            best = cur.immutable();
                        }
                    }
                }
            }
        }
        return best;
    }

    private static int countTotalInventoryItems(ServerPlayer bot) {
        int sum = 0;
        for (ItemStack st : bot.getInventory().items) {
            if (!st.isEmpty()) sum += st.getCount();
        }
        for (ItemStack st : bot.getInventory().armor) {
            if (!st.isEmpty()) sum += st.getCount();
        }
        for (ItemStack st : bot.getInventory().offhand) {
            if (!st.isEmpty()) sum += st.getCount();
        }
        return sum;
    }
}
