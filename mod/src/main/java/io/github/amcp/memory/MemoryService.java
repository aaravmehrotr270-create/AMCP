package io.github.amcp.memory;

import io.github.amcp.AmcpContainer;
import io.github.amcp.snapshot.EventJournal;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;

import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;

/** Runtime facade: one store per character and the truth rule for containers. */
public final class MemoryService {
    public record ContainerCheck(boolean verified, boolean matches,
                                 Map<String, Integer> actual) {
    }

    /** Fallback store for tests and tools without a character (§11.8 is per character). */
    private static volatile MemoryStore store;
    /** One database per character, so A never recalls what B was told. */
    private static final java.util.Map<String, MemoryStore> BY_CHARACTER =
            new java.util.concurrent.ConcurrentHashMap<>();

    private MemoryService() {
    }

    public static void open(Path file) {
        close();
        try {
            store = new MemoryStore(file);
        } catch (Exception error) {
            store = null;
            io.github.amcp.AMCP.LOG.error("[AMCP] memory open failed: {}", file, error);
        }
    }

    /** Normalize character keys so fake-player case differences share one store. */
    private static String key(String character) {
        return character == null ? "" : character.strip().toLowerCase(java.util.Locale.ROOT);
    }

    /** Open (or replace) this character's own database (§11.8). */
    public static void openFor(String character, Path dir, String fileName) {
        String key = key(character);
        MemoryStore previous = BY_CHARACTER.remove(key);
        if (previous != null) previous.close();
        try {
            java.nio.file.Files.createDirectories(dir);
            BY_CHARACTER.put(key, new MemoryStore(dir.resolve(fileName + ".db")));
            io.github.amcp.AMCP.LOG.info("[AMCP] memory[{}] opened {}.db", key, fileName);
        } catch (Exception error) {
            io.github.amcp.AMCP.LOG.error("[AMCP] memory open failed for {}: {}", key,
                    error.toString());
        }
    }

    /** This character's store; the fallback keeps tests and mind-less callers working. */
    public static MemoryStore storeFor(String character) {
        MemoryStore own = character == null ? null : BY_CHARACTER.get(key(character));
        return own != null ? own : store;
    }

    /** Close only this character's database without disturbing any peer character. */
    public static void closeFor(String character) {
        if (character == null || character.isBlank()) return;
        MemoryStore own = BY_CHARACTER.remove(key(character));
        if (own != null) own.close();
    }

    public static void close() {
        MemoryStore current = store;
        store = null;
        if (current != null) current.close();
    }

    public static void closeAll() {
        close();
        for (MemoryStore own : BY_CHARACTER.values()) {
            if (own != null) own.close();
        }
        BY_CHARACTER.clear();
    }

    public static MemoryStore store() {
        return store;
    }

    /**
     * Remembered contents are hints. Read the real container before acting and
     * update the memory on mismatch; never trust the stored map blindly.
     */
    public static ContainerCheck verifyContainer(ServerPlayer bot, ContainerMemory remembered,
                                                 EventJournal journal, long tick) {
        return verifyContainer(bot, remembered, journal, tick, store);
    }

    /** The same truth rule against one character's store (§11.8). */
    public static ContainerCheck verifyContainer(ServerPlayer bot, ContainerMemory remembered,
                                                 EventJournal journal, long tick,
                                                 MemoryStore memory) {
        if (bot == null || remembered == null || memory == null) {
            return new ContainerCheck(false, false, Map.of());
        }
        BlockPos pos = new BlockPos(remembered.x(), remembered.y(), remembered.z());
        Map<String, Integer> actual = AmcpContainer.containerSummary(bot, pos);
        if (actual == null) {
            return new ContainerCheck(false, false, Map.of());
        }
        boolean matches = Objects.equals(actual, remembered.contents());
        memory.rememberContainer(new ContainerMemory(remembered.dimension(),
                remembered.x(), remembered.y(), remembered.z(), actual,
                System.currentTimeMillis()));
        if (!matches) {
            journal.append(tick, io.github.amcp.snapshot.EventKind.MEMORY_MISMATCH,
                    "container " + pos + " expected=" + remembered.contents() + " actual=" + actual,
                    Map.of("pos", pos.toString(), "expected", remembered.contents().toString(),
                            "actual", actual.toString()));
        }
        return new ContainerCheck(true, matches, actual);
    }
}
