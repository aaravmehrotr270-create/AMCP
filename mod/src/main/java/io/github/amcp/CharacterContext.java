package io.github.amcp;

import com.player2.playerengine.PlayerEngineController;
import io.github.amcp.snapshot.EventJournal;
import net.minecraft.server.level.ServerPlayer;

/**
 * What a per-character subsystem may ask its own runtime (Vx1 §5.2). One
 * implementation exists, {@link CharacterRuntime}; a subsystem constructed for
 * character A can therefore never reach character B.
 */
public interface CharacterContext {
    /** Server tick counter owned by the registry. */
    long tick();

    ServerPlayer body();

    IntentArbiter arbiter();

    SafetyGovernor safety();

    default BodyResourceLock resourceLock() {
        return null;
    }

    default MaterialHighlightEngine highlightEngine() {
        return null;
    }

    EventJournal journal();

    PuppetDriver driver();

    PlayerEngineController controller();

    /** True while a build owns the body (fall guard, embodiment subordination). */
    boolean building();

    /** True while this character's MineActuator is actively breaking a block in reach. */
    default boolean isActivelyMiningBlock() {
        return false;
    }

    void speak(String line, int delayTicks);

    /** Clear queued speech and drop any in-flight model stream (§10.1). */
    void interruptSpeech();

    /** Interrupt with one short tail so the stream does not cut dead (§11.3). */
    default void interruptSpeechGraceful() {
        interruptSpeech();
    }

    /** The host's last place/break near this body, or "" (§11.1). */
    default String hostBlockAction() {
        return "";
    }

    /** This character's own memory database (§11.8); null in doubles. */
    default io.github.amcp.memory.MemoryStore memory() {
        return io.github.amcp.memory.MemoryService.storeFor(name());
    }

    /** Read a container on the server thread; null when unreachable or unseen (§11.9). */
    default java.util.Map<String, Integer> readContainer(net.minecraft.core.BlockPos pos) {
        return io.github.amcp.AmcpContainer.containerSummary(body(), pos);
    }

    /** Persist updated container contents in this character's memory when available. */
    default void rememberContainer(String dimension, net.minecraft.core.BlockPos pos,
                                   java.util.Map<String, Integer> contents) {
        var store = memory();
        if (store != null && dimension != null && pos != null && contents != null) {
            store.rememberContainer(new io.github.amcp.memory.ContainerMemory(
                    dimension, pos.getX(), pos.getY(), pos.getZ(), contents,
                    System.currentTimeMillis()));
        }
    }

    /** This character's Tier-0 vision service (§8); null only in test doubles. */
    io.github.amcp.vision.VisionService vision();

    /** True only when the character is genuinely idle and social/avoidance cues may run. */
    default boolean isIdleForSocial() {
        return false;
    }

    /** Save a MINE intent interrupted by a hostile threat so it can resume afterward. */
    default void noteInterruptedMine(Intent intent) {
    }

    /** Record a block placed by the bot body (used to track/tear down temporary pillars & scaffolds). */
    default void onBotPlacedBlock(net.minecraft.core.BlockPos pos) {
    }

    /** Close any open interactive container/modpack menus and release the MENU lock. */
    default void closeOpenMenus() {
    }

    /** Active build-protected item IDs that auto-stow / bulk store must keep in main inventory. */
    default java.util.Set<String> protectedBuildItemIds() {
        return java.util.Set.of();
    }

    /** Display name, for logs and typed results. */
    String name();
}
