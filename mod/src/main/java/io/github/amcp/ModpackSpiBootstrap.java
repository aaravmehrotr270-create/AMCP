package io.github.amcp;

import io.github.amcp.spi.ModpackCapabilityRegistry;
import io.github.amcp.spi.ModpackSpi;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * Registers AMCP's soft modpack bridges into the capability-first {@link ModpackCapabilityRegistry}
 * so progression, storage, accessories, waypoints, and gravestones resolve uniformly by priority.
 */
public final class ModpackSpiBootstrap {

    private static volatile boolean initialized;

    private ModpackSpiBootstrap() {
    }

    /** Idempotently binds all built-in modpack bridge adapters into {@link ModpackCapabilityRegistry}. */
    public static void ensureInitialized() {
        if (initialized) return;
        synchronized (ModpackSpiBootstrap.class) {
            if (initialized) return;

            ModpackCapabilityRegistry.registerProgression(new ModpackSpi.ProgressionProvider() {
                @Override public String id() { return "ftbquests:quests"; }
                @Override public int priority() { return 100; }
                @Override public boolean isAvailable() { return ModpackQuestBridge.hasFtbQuestsSupport(); }
                @Override public String overview(ServerPlayer bot, String hostName, String query) {
                    return ModpackQuestBridge.questOverview(bot, hostName, query);
                }
                @Override public String inspect(ServerPlayer bot, String hostName, String query) {
                    return ModpackQuestBridge.questInspect(bot, hostName, query);
                }
                @Override public String act(ServerPlayer bot, String hostName, String query) {
                    return ModpackQuestBridge.questAct(bot, hostName, query);
                }
                @Override public String briefing(ServerPlayer bot, String hostName) {
                    return ModpackQuestBridge.briefAutonomyQuests(bot, hostName);
                }
            });

            ModpackCapabilityRegistry.registerStorage(new ModpackSpi.PortableStorageProvider() {
                @Override public String id() { return "amcp:portable_bags_bridge"; }
                @Override public int priority() { return 120; }
                @Override public boolean isAvailable() { return true; }
                @Override public int countMatching(ServerPlayer bot, Predicate<ItemStack> matcher) {
                    return ModpackPlayerBridge.countMatchingInPortableBags(bot, matcher);
                }
                @Override public int withdrawMatching(ServerPlayer bot, Predicate<ItemStack> matcher, int maxCount) {
                    return ModpackPlayerBridge.tryWithdrawMatchingFromPortableBags(bot, matcher, maxCount);
                }
            });

            ModpackCapabilityRegistry.registerAccessory(new ModpackSpi.AccessoryProvider() {
                @Override public String id() { return "curios:api"; }
                @Override public int priority() { return 100; }
                @Override public boolean isAvailable() { return ModpackPlayerBridge.hasCuriosSupport(); }
                @Override public List<ItemStack> equippedStacks(ServerPlayer bot) {
                    return ModpackPlayerBridge.equippedAccessoryStacks(bot);
                }
                @Override public String describeEquipped(ServerPlayer bot) {
                    return ModpackPlayerBridge.describePlayerSystems(bot);
                }
            });

            ModpackCapabilityRegistry.registerAccessory(new ModpackSpi.AccessoryProvider() {
                @Override public String id() { return "accessories:wispforest"; }
                @Override public int priority() { return 90; }
                @Override public boolean isAvailable() { return ModpackPlayerBridge.hasAccessoriesSupport(); }
                @Override public List<ItemStack> equippedStacks(ServerPlayer bot) {
                    return ModpackPlayerBridge.equippedAccessoryStacks(bot);
                }
                @Override public String describeEquipped(ServerPlayer bot) {
                    return ModpackPlayerBridge.describePlayerSystems(bot);
                }
            });

            ModpackCapabilityRegistry.registerWaypoint(new ModpackSpi.WaypointProvider() {
                @Override public String id() { return "journeymap:waypoints"; }
                @Override public int priority() { return 100; }
                @Override public boolean isAvailable() { return ModpackWaypointBridge.hasJourneyMapSupport(); }
                @Override public String describeCapability() { return "JourneyMap 路径点与地图同步"; }
            });

            ModpackCapabilityRegistry.registerWaypoint(new ModpackSpi.WaypointProvider() {
                @Override public String id() { return "ftbchunks:waypoints"; }
                @Override public int priority() { return 80; }
                @Override public boolean isAvailable() { return ModpackWaypointBridge.hasFtbChunksSupport(); }
                @Override public String describeCapability() { return "FTB Chunks 路标支持"; }
            });

            ModpackCapabilityRegistry.registerGrave(new ModpackSpi.GraveProvider() {
                @Override public String id() { return "tombstone:corail"; }
                @Override public int priority() { return 100; }
                @Override public boolean isAvailable() { return GraveRecoveryBridge.hasTombstoneSupport(); }
                @Override public Optional<ModpackSpi.GraveLocation> locateLastGrave(ServerPlayer bot) {
                    return GraveRecoveryBridge.findCorailTombstoneGrave(bot)
                            .map(g -> new ModpackSpi.GraveLocation(
                                    g.dimension(), g.pos().getX(), g.pos().getY(), g.pos().getZ(), g.source()));
                }
            });

            ModpackCapabilityRegistry.registerGrave(new ModpackSpi.GraveProvider() {
                @Override public String id() { return "amcp:death_item_nbt"; }
                @Override public int priority() { return 50; }
                @Override public boolean isAvailable() { return true; }
                @Override public Optional<ModpackSpi.GraveLocation> locateLastGrave(ServerPlayer bot) {
                    return GraveRecoveryBridge.findDeathItemGrave(bot)
                            .map(g -> new ModpackSpi.GraveLocation(
                                    g.dimension(), g.pos().getX(), g.pos().getY(), g.pos().getZ(), g.source()));
                }
            });

            ModpackCapabilityRegistry.registerGuidebook(new ModpackSpi.GuidebookProvider() {
                @Override public String id() { return "amcp:guidebooks"; }
                @Override public int priority() { return 100; }
                @Override public boolean isAvailable() { return true; }
                @Override public String listBooks(int maxBooks) {
                    return ModpackGuidebookBridge.listBooks(maxBooks);
                }
                @Override public String searchAndRead(String query, int maxChars) {
                    return ModpackGuidebookBridge.searchAndRead(query, maxChars);
                }
            });

            ModpackCapabilityRegistry.registerTrash(new ModpackSpi.TrashProvider() {
                @Override public String id() { return "trashslot:api"; }
                @Override public int priority() { return 100; }
                @Override public boolean isAvailable() { return TrashBridge.hasTrashSlotSupport(); }
                @Override public boolean supportsUntrash() { return true; }
                @Override public String describeCapability() { return "TrashSlot 垃圾桶销毁与撤回"; }
            });

            ModpackCapabilityRegistry.registerTrash(new ModpackSpi.TrashProvider() {
                @Override public String id() { return "sophisticated:void_upgrade"; }
                @Override public int priority() { return 80; }
                @Override public boolean isAvailable() { return ModpackPlayerBridge.hasSophisticatedSupport(); }
                @Override public boolean supportsUntrash() { return false; }
                @Override public String describeCapability() { return "SophisticatedBackpacks 虚空升级自动/手动销毁"; }
            });

            initialized = true;
        }
    }
}
