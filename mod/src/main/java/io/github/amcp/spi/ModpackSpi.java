package io.github.amcp.spi;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * Capability-first Service Provider Interfaces (V5 Phase 3) decoupled from concrete mod implementations.
 * Providers advertise availability and priority (higher wins), with vanilla / NeoForge capability
 * fallbacks always available so new modpacks work out of the box.
 */
public final class ModpackSpi {

    private ModpackSpi() {
    }

    public interface SpiProvider {
        String id();

        int priority();

        boolean isAvailable();
    }

    /** Portable backpack / pouch / container item storage access. */
    public interface PortableStorageProvider extends SpiProvider {
        int countMatching(ServerPlayer bot, Predicate<ItemStack> matcher);

        int withdrawMatching(ServerPlayer bot, Predicate<ItemStack> matcher, int maxCount);
    }

    /** Equipped curio / trinket / accessory slot inspection. */
    public interface AccessoryProvider extends SpiProvider {
        List<ItemStack> equippedStacks(ServerPlayer bot);

        String describeEquipped(ServerPlayer bot);
    }

    /** Quest book / progression tracker (FTB Quests, Heracles, or vanilla advancements fallback). */
    public interface ProgressionProvider extends SpiProvider {
        String overview(ServerPlayer bot, String hostName, String query);

        String inspect(ServerPlayer bot, String hostName, String query);

        String act(ServerPlayer bot, String hostName, String query);

        String briefing(ServerPlayer bot, String hostName);
    }

    /** Minimap / waypoint system capability descriptor (JourneyMap, FTB Chunks, or built-in memory). */
    public interface WaypointProvider extends SpiProvider {
        String describeCapability();
    }

    public record GraveLocation(String dimension, int x, int y, int z, String source) {
    }

    /** Death chest / gravestone locator (Corail Tombstone, YIGD, or vanilla lastDeathLocation). */
    public interface GraveProvider extends SpiProvider {
        Optional<GraveLocation> locateLastGrave(ServerPlayer bot);
    }

    /** Server-side modpack guidebook &amp; Patchouli/GuideME/Modonomicon knowledge reader. */
    public interface GuidebookProvider extends SpiProvider {
        String listBooks(int maxBooks);

        String searchAndRead(String query, int maxChars);
    }

    /** Portable trash / voiding capability (TrashSlot, Void Upgrade, etc.). */
    public interface TrashProvider extends SpiProvider {
        boolean supportsUntrash();

        String describeCapability();
    }
}
