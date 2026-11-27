package io.github.amcp.spi;

import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.advancements.AdvancementProgress;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.PlayerAdvancements;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.BundleContents;
import net.minecraft.world.item.component.ItemContainerContents;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.items.IItemHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.ServiceLoader;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Predicate;

/**
 * Capability-first registry for AMCP V5 Phase 3 modpack adapters.
 * Ships built-in NeoForge Capability &amp; Vanilla Advancement/Component fallbacks
 * alongside {@link ServiceLoader} extension hooks.
 */
public final class ModpackCapabilityRegistry {

    private static final Logger LOG = LoggerFactory.getLogger("AMCP");

    private static final List<ModpackSpi.PortableStorageProvider> STORAGE_PROVIDERS = new CopyOnWriteArrayList<>();
    private static final List<ModpackSpi.AccessoryProvider> ACCESSORY_PROVIDERS = new CopyOnWriteArrayList<>();
    private static final List<ModpackSpi.ProgressionProvider> PROGRESSION_PROVIDERS = new CopyOnWriteArrayList<>();
    private static final List<ModpackSpi.WaypointProvider> WAYPOINT_PROVIDERS = new CopyOnWriteArrayList<>();
    private static final List<ModpackSpi.GraveProvider> GRAVE_PROVIDERS = new CopyOnWriteArrayList<>();
    private static final List<ModpackSpi.GuidebookProvider> GUIDEBOOK_PROVIDERS = new CopyOnWriteArrayList<>();
    private static final List<ModpackSpi.TrashProvider> TRASH_PROVIDERS = new CopyOnWriteArrayList<>();

    static {
        registerDefaults();
        discoverExternalProviders();
    }

    private ModpackCapabilityRegistry() {
    }

    public static void registerStorage(ModpackSpi.PortableStorageProvider provider) {
        registerSorted(STORAGE_PROVIDERS, provider);
    }

    public static void registerAccessory(ModpackSpi.AccessoryProvider provider) {
        registerSorted(ACCESSORY_PROVIDERS, provider);
    }

    public static void registerProgression(ModpackSpi.ProgressionProvider provider) {
        registerSorted(PROGRESSION_PROVIDERS, provider);
    }

    public static void registerWaypoint(ModpackSpi.WaypointProvider provider) {
        registerSorted(WAYPOINT_PROVIDERS, provider);
    }

    public static void registerGrave(ModpackSpi.GraveProvider provider) {
        registerSorted(GRAVE_PROVIDERS, provider);
    }

    public static void registerGuidebook(ModpackSpi.GuidebookProvider provider) {
        registerSorted(GUIDEBOOK_PROVIDERS, provider);
    }

    public static void registerTrash(ModpackSpi.TrashProvider provider) {
        registerSorted(TRASH_PROVIDERS, provider);
    }

    public static List<ModpackSpi.PortableStorageProvider> storageProviders() {
        return activeOf(STORAGE_PROVIDERS);
    }

    public static List<ModpackSpi.AccessoryProvider> accessoryProviders() {
        return activeOf(ACCESSORY_PROVIDERS);
    }

    public static List<ModpackSpi.ProgressionProvider> progressionProviders() {
        return activeOf(PROGRESSION_PROVIDERS);
    }

    public static List<ModpackSpi.WaypointProvider> waypointProviders() {
        return activeOf(WAYPOINT_PROVIDERS);
    }

    public static List<ModpackSpi.GraveProvider> graveProviders() {
        return activeOf(GRAVE_PROVIDERS);
    }

    public static List<ModpackSpi.GuidebookProvider> guidebookProviders() {
        return activeOf(GUIDEBOOK_PROVIDERS);
    }

    public static List<ModpackSpi.TrashProvider> trashProviders() {
        return activeOf(TRASH_PROVIDERS);
    }

    /** Returns the highest-priority available progression tracker (FTB Quests, or vanilla advancements). */
    public static Optional<ModpackSpi.ProgressionProvider> primaryProgression() {
        for (ModpackSpi.ProgressionProvider provider : PROGRESSION_PROVIDERS) {
            if (safeAvailable(provider)) return Optional.of(provider);
        }
        return Optional.empty();
    }

    /** Returns a human/AI-readable summary of all registered &amp; active SPI providers across domains. */
    public static String describeActiveProviders() {
        StringBuilder sb = new StringBuilder("【SPI 能力优先适配层】\n");
        appendDomainSummary(sb, "便携存储 (Storage)", STORAGE_PROVIDERS);
        appendDomainSummary(sb, "饰品槽位 (Accessories)", ACCESSORY_PROVIDERS);
        appendDomainSummary(sb, "进度任务 (Progression)", PROGRESSION_PROVIDERS);
        appendDomainSummary(sb, "地图路标 (Waypoints)", WAYPOINT_PROVIDERS);
        appendDomainSummary(sb, "坟墓找回 (Graves)", GRAVE_PROVIDERS);
        appendDomainSummary(sb, "指导书 (Guidebooks)", GUIDEBOOK_PROVIDERS);
        appendDomainSummary(sb, "杂物销毁 (Trash)", TRASH_PROVIDERS);
        return sb.toString().stripTrailing();
    }

    /** Compact one-line SPI capability status for {@code lookup("modpack", "")}. */
    public static String compactCapabilityLine() {
        return "SPI 能力栈: 存储=" + idsOf(STORAGE_PROVIDERS)
                + " | 饰品=" + idsOf(ACCESSORY_PROVIDERS)
                + " | 进度=" + idsOf(PROGRESSION_PROVIDERS)
                + " | 路标=" + idsOf(WAYPOINT_PROVIDERS)
                + " | 坟墓=" + idsOf(GRAVE_PROVIDERS)
                + " | 指导书=" + idsOf(GUIDEBOOK_PROVIDERS)
                + " | 销毁=" + idsOf(TRASH_PROVIDERS);
    }

    private static <T extends ModpackSpi.SpiProvider> void registerSorted(List<T> target, T provider) {
        if (provider == null || provider.id() == null || provider.id().isBlank()) return;
        target.removeIf(existing -> provider.id().equals(existing.id()));
        List<T> next = new ArrayList<>(target);
        next.add(provider);
        next.sort(Comparator.comparingInt(ModpackSpi.SpiProvider::priority).reversed()
                .thenComparing(ModpackSpi.SpiProvider::id));
        target.clear();
        target.addAll(next);
    }

    private static <T extends ModpackSpi.SpiProvider> List<T> activeOf(List<T> list) {
        List<T> out = new ArrayList<>();
        for (T item : list) {
            if (safeAvailable(item)) out.add(item);
        }
        return List.copyOf(out);
    }

    private static boolean safeAvailable(ModpackSpi.SpiProvider provider) {
        if (provider == null) return false;
        try {
            return provider.isAvailable();
        } catch (Throwable err) {
            LOG.warn("[AMCP] SPI availability check failed for {}: {}", provider.id(), err.toString());
            return false;
        }
    }

    private static <T extends ModpackSpi.SpiProvider> void appendDomainSummary(
            StringBuilder sb, String label, List<T> list) {
        sb.append("- ").append(label).append(": ").append(idsOf(list)).append('\n');
    }

    private static <T extends ModpackSpi.SpiProvider> String idsOf(List<T> list) {
        List<String> active = new ArrayList<>();
        for (T p : list) {
            if (safeAvailable(p)) {
                active.add(p.id() + "(p=" + p.priority() + ")");
            }
        }
        return active.isEmpty() ? "无" : String.join(" -> ", active);
    }

    private static void registerDefaults() {
        registerProgression(new VanillaAdvancementProgressionProvider());
        registerStorage(new NeoForgeItemHandlerStorageProvider());
        registerStorage(new VanillaComponentStorageProvider());
        registerGrave(new VanillaDeathLocationGraveProvider());
        registerWaypoint(new BuiltinMemoryWaypointProvider());
    }

    private static void discoverExternalProviders() {
        loadViaServiceLoader(ModpackSpi.PortableStorageProvider.class, ModpackCapabilityRegistry::registerStorage);
        loadViaServiceLoader(ModpackSpi.AccessoryProvider.class, ModpackCapabilityRegistry::registerAccessory);
        loadViaServiceLoader(ModpackSpi.ProgressionProvider.class, ModpackCapabilityRegistry::registerProgression);
        loadViaServiceLoader(ModpackSpi.WaypointProvider.class, ModpackCapabilityRegistry::registerWaypoint);
        loadViaServiceLoader(ModpackSpi.GraveProvider.class, ModpackCapabilityRegistry::registerGrave);
        loadViaServiceLoader(ModpackSpi.GuidebookProvider.class, ModpackCapabilityRegistry::registerGuidebook);
        loadViaServiceLoader(ModpackSpi.TrashProvider.class, ModpackCapabilityRegistry::registerTrash);
    }

    private static <T extends ModpackSpi.SpiProvider> void loadViaServiceLoader(
            Class<T> type, java.util.function.Consumer<T> registrar) {
        try {
            for (T p : ServiceLoader.load(type)) {
                registrar.accept(p);
            }
        } catch (Throwable err) {
            LOG.warn("[AMCP] ServiceLoader scan skipped for {}: {}", type.getSimpleName(), err.toString());
        }
    }

    /** Fallback progression tracker backed by Vanilla + Modded Server Advancements. */
    private static final class VanillaAdvancementProgressionProvider implements ModpackSpi.ProgressionProvider {
        @Override
        public String id() {
            return "vanilla:advancements";
        }

        @Override
        public int priority() {
            return 10;
        }

        @Override
        public boolean isAvailable() {
            return true;
        }

        @Override
        public String overview(ServerPlayer bot, String hostName, String query) {
            if (bot == null || bot.getServer() == null) {
                return "当前无法读取原版/模组进度（服务端或身体未就绪）。";
            }
            MinecraftServer server = bot.getServer();
            PlayerAdvancements tracker = bot.getAdvancements();
            String q = query == null ? "" : query.strip().toLowerCase(Locale.ROOT);
            boolean filterAll = q.isEmpty() || "advancements".equals(q) || "advancement".equals(q)
                    || "成就".equals(q) || "进度".equals(q);

            int total = 0;
            int done = 0;
            List<String> nextGoals = new ArrayList<>();
            for (AdvancementHolder holder : server.getAdvancements().getAllAdvancements()) {
                var adv = holder.value();
                if (adv.display().isEmpty()) continue;
                total++;
                AdvancementProgress prog = tracker.getOrStartProgress(holder);
                if (prog.isDone()) {
                    done++;
                    continue;
                }
                String title = adv.display().get().getTitle().getString();
                String desc = adv.display().get().getDescription().getString();
                String idStr = holder.id().toString();
                boolean matched = filterAll
                        || idStr.toLowerCase(Locale.ROOT).contains(q)
                        || title.toLowerCase(Locale.ROOT).contains(q)
                        || desc.toLowerCase(Locale.ROOT).contains(q);
                if (matched && nextGoals.size() < 10) {
                    nextGoals.add("- `" + idStr + "` 【" + title + "】: " + desc);
                }
            }
            StringBuilder sb = new StringBuilder("【原版与模组进度 (Advancements)】已完成 ")
                    .append(done).append('/').append(total).append("\n未完成进度推荐:\n");
            if (nextGoals.isEmpty()) {
                sb.append("  (无匹配未完成进度)");
            } else {
                sb.append(String.join("\n", nextGoals));
            }
            return sb.toString().stripTrailing();
        }

        @Override
        public String inspect(ServerPlayer bot, String hostName, String query) {
            if (bot == null || bot.getServer() == null) return "身体或服务端未就绪。";
            String q = query == null ? "" : query.strip().toLowerCase(Locale.ROOT);
            if (q.isEmpty()) return overview(bot, hostName, "");
            MinecraftServer server = bot.getServer();
            PlayerAdvancements tracker = bot.getAdvancements();
            StringBuilder sb = new StringBuilder();
            int hits = 0;
            for (AdvancementHolder holder : server.getAdvancements().getAllAdvancements()) {
                var adv = holder.value();
                if (adv.display().isEmpty()) continue;
                String title = adv.display().get().getTitle().getString();
                String desc = adv.display().get().getDescription().getString();
                String idStr = holder.id().toString();
                if (idStr.toLowerCase(Locale.ROOT).contains(q)
                        || title.toLowerCase(Locale.ROOT).contains(q)
                        || desc.toLowerCase(Locale.ROOT).contains(q)) {
                    AdvancementProgress prog = tracker.getOrStartProgress(holder);
                    sb.append("- `").append(idStr).append("` 【").append(title).append("】")
                            .append(prog.isDone() ? " [已完成]" : " [未完成]")
                            .append(": ").append(desc).append('\n');
                    if (++hits >= 6) break;
                }
            }
            return hits == 0 ? "未在原版与模组进度中找到 \"" + query + "\"。" : sb.toString().stripTrailing();
        }

        @Override
        public String act(ServerPlayer bot, String hostName, String query) {
            return "当前由原版进度系统 (vanilla:advancements) 接管：成就进度随游戏行为自动解锁，无手动领奖操作。\n"
                    + overview(bot, hostName, query);
        }

        @Override
        public String briefing(ServerPlayer bot, String hostName) {
            if (bot == null || bot.getServer() == null) return "";
            MinecraftServer server = bot.getServer();
            PlayerAdvancements tracker = bot.getAdvancements();
            int total = 0;
            int done = 0;
            for (AdvancementHolder holder : server.getAdvancements().getAllAdvancements()) {
                if (holder.value().display().isEmpty()) continue;
                total++;
                if (tracker.getOrStartProgress(holder).isDone()) done++;
            }
            return total == 0 ? "" : "原版/模组进度(Advancements): " + done + "/" + total;
        }
    }

    /** Capability-first portable storage inspector using NeoForge {@code Capabilities.ItemHandler.ITEM}. */
    private static final class NeoForgeItemHandlerStorageProvider implements ModpackSpi.PortableStorageProvider {
        @Override
        public String id() {
            return "neoforge:item_handler";
        }

        @Override
        public int priority() {
            return 100;
        }

        @Override
        public boolean isAvailable() {
            return true;
        }

        @Override
        public int countMatching(ServerPlayer bot, Predicate<ItemStack> matcher) {
            if (bot == null || matcher == null) return 0;
            int total = 0;
            Inventory inv = bot.getInventory();
            for (int i = 0; i < inv.getContainerSize(); i++) {
                ItemStack bag = inv.getItem(i);
                if (bag.isEmpty()) continue;
                IItemHandler handler = bag.getCapability(Capabilities.ItemHandler.ITEM);
                if (handler == null) continue;
                for (int s = 0; s < handler.getSlots(); s++) {
                    ItemStack st = handler.getStackInSlot(s);
                    if (!st.isEmpty() && matcher.test(st)) {
                        total += st.getCount();
                    }
                }
            }
            return total;
        }

        @Override
        public int withdrawMatching(ServerPlayer bot, Predicate<ItemStack> matcher, int maxCount) {
            if (bot == null || matcher == null || maxCount <= 0) return 0;
            int remaining = maxCount;
            int moved = 0;
            Inventory inv = bot.getInventory();
            for (int i = 0; i < inv.getContainerSize() && remaining > 0; i++) {
                ItemStack bag = inv.getItem(i);
                if (bag.isEmpty()) continue;
                IItemHandler handler = bag.getCapability(Capabilities.ItemHandler.ITEM);
                if (handler == null) continue;
                for (int s = 0; s < handler.getSlots() && remaining > 0; s++) {
                    ItemStack st = handler.getStackInSlot(s);
                    if (st.isEmpty() || !matcher.test(st)) continue;
                    ItemStack sim = handler.extractItem(s, Math.min(remaining, st.getCount()), true);
                    if (sim.isEmpty()) continue;
                    ItemStack copy = sim.copy();
                    if (inv.add(copy)) {
                        int accepted = sim.getCount() - copy.getCount();
                        if (accepted > 0) {
                            handler.extractItem(s, accepted, false);
                            moved += accepted;
                            remaining -= accepted;
                        }
                    }
                }
            }
            if (moved > 0) inv.setChanged();
            return moved;
        }
    }

    /** Vanilla {@link DataComponents#CONTAINER} and {@link DataComponents#BUNDLE_CONTENTS} fallback. */
    private static final class VanillaComponentStorageProvider implements ModpackSpi.PortableStorageProvider {
        @Override
        public String id() {
            return "vanilla:container_components";
        }

        @Override
        public int priority() {
            return 50;
        }

        @Override
        public boolean isAvailable() {
            return true;
        }

        @Override
        public int countMatching(ServerPlayer bot, Predicate<ItemStack> matcher) {
            if (bot == null || matcher == null) return 0;
            int total = 0;
            Inventory inv = bot.getInventory();
            for (int i = 0; i < inv.getContainerSize(); i++) {
                ItemStack stack = inv.getItem(i);
                if (stack.isEmpty()) continue;
                ItemContainerContents cc = stack.get(DataComponents.CONTAINER);
                if (cc != null) {
                    for (int s = 0; s < cc.getSlots(); s++) {
                        ItemStack inner = cc.getStackInSlot(s);
                        if (!inner.isEmpty() && matcher.test(inner)) total += inner.getCount();
                    }
                }
                BundleContents bc = stack.get(DataComponents.BUNDLE_CONTENTS);
                if (bc != null) {
                    for (ItemStack inner : bc.items()) {
                        if (!inner.isEmpty() && matcher.test(inner)) total += inner.getCount();
                    }
                }
            }
            return total;
        }

        @Override
        public int withdrawMatching(ServerPlayer bot, Predicate<ItemStack> matcher, int maxCount) {
            return 0;
        }
    }

    private static final class VanillaDeathLocationGraveProvider implements ModpackSpi.GraveProvider {
        @Override
        public String id() {
            return "vanilla:last_death_location";
        }

        @Override
        public int priority() {
            return 10;
        }

        @Override
        public boolean isAvailable() {
            return true;
        }

        @Override
        public Optional<ModpackSpi.GraveLocation> locateLastGrave(ServerPlayer bot) {
            if (bot == null) return Optional.empty();
            return bot.getLastDeathLocation().map(gp -> new ModpackSpi.GraveLocation(
                    gp.dimension().location().toString(),
                    gp.pos().getX(),
                    gp.pos().getY(),
                    gp.pos().getZ(),
                    "vanilla:lastDeathLocation"));
        }
    }

    private static final class BuiltinMemoryWaypointProvider implements ModpackSpi.WaypointProvider {
        @Override
        public String id() {
            return "amcp:memory_waypoints";
        }

        @Override
        public int priority() {
            return 10;
        }

        @Override
        public boolean isAvailable() {
            return true;
        }

        @Override
        public String describeCapability() {
            return "AMCP 持久地标记忆 (SQLite places + tp)";
        }
    }
}
