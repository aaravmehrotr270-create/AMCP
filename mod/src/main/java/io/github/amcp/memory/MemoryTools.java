package io.github.amcp.memory;

import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import io.github.amcp.CharacterContext;
import net.minecraft.core.BlockPos;

import java.util.List;

/** Mind-facing memory surface. No Level/Entity access; all facts come from SQLite. */
public final class MemoryTools {

    /** The character this tool set speaks for; never the "default" one. */
    private final CharacterContext owner;

    public MemoryTools(CharacterContext owner) {
        this.owner = owner;
    }

    @Tool("Remember a durable episode about the host or the world.")
    public String remember(@P(name = "summary") String summary,
                           @P(name = "importance") int importance) {
        MemoryStore store = owner.memory();
        if (store == null) return "memory unavailable";
        long id = store.rememberEpisode(summary, Math.max(1, Math.min(10, importance)), "");
        return "remembered episode " + id;
    }

    @Tool("Recall episodes matching a keyword query.")
    public List<EpisodeMemory> recall(@P(name = "query") String query) {
        MemoryStore store = owner.memory();
        if (store == null) return List.of();
        return store.searchEpisodes(query, 5);
    }

    @Tool("Remember a named place.")
    public String rememberPlace(@P(name = "name") String name,
                                @P(name = "dimension") String dimension,
                                @P(name = "x") int x, @P(name = "y") int y,
                                @P(name = "z") int z, @P(name = "kind") String kind) {
        MemoryStore store = owner.memory();
        if (store == null) return "memory unavailable";
        store.rememberPlace(new PlaceMemory(name, dimension, x, y, z, kind,
                System.currentTimeMillis()));
        return "remembered place " + name;
    }

    @Tool("Recall a named place.")
    public String recallPlace(@P(name = "name") String name) {
        MemoryStore store = owner.memory();
        if (store == null) return "memory unavailable";
        return store.place(name).map(place -> place.name() + " " + place.dimension()
                        + " " + place.x() + "," + place.y() + "," + place.z())
                .orElse("unknown place " + name);
    }

    @Tool("Remember a person's nickname and preferences.")
    public String rememberPerson(@P(name = "name") String name,
                                 @P(name = "nickname") String nickname,
                                 @P(name = "preferences") String preferences) {
        MemoryStore store = owner.memory();
        if (store == null) return "memory unavailable";
        store.rememberPerson(new PersonMemory(name, nickname, preferences, ""));
        return "remembered person " + name;
    }

    @Tool("Recall the bot's home location.")
    public String recallHome() {
        MemoryStore store = owner.memory();
        if (store == null) return "memory unavailable";
        return store.place("home").or(() -> store.placeByKind("home"))
                .map(p -> "home is at " + p.dimension() + " " + p.x() + "," + p.y() + ","
                        + p.z())
                .orElse("我不记得家在哪了");
    }

    @Tool("Recall remembered container contents.")
    public String recallContainer(@P(name = "dimension") String dimension,
                                  @P(name = "x") int x, @P(name = "y") int y, @P(name = "z") int z) {
        MemoryStore store = owner.memory();
        if (store == null) return "memory unavailable";
        return store.container(dimension, x, y, z)
                .map(c -> "container at " + x + "," + y + "," + z + " contains " + c.contents())
                .orElse("我不记得这个箱子了");
    }

    @Tool("Read a container that is within reach and visible: opens it, reads the contents and closes it. Never through a wall; if it cannot be opened, say so honestly. Remembers what it saw.")
    public String readContainer(@P(name = "dimension") String dimension,
                                @P(name = "x") int x, @P(name = "y") int y,
                                @P(name = "z") int z) {
        var bot = owner.body();
        if (bot == null) return "bot unavailable";
        BlockPos pos = new BlockPos(x, y, z);
        var summary = owner.readContainer(pos);
        if (summary == null) {
            io.github.amcp.AMCP.LOG.info("[AMCP] container read refused at {} (reach/LOS)", pos);
            return "够不着或看不见这个容器，读不了";
        }
        var store = owner.memory();
        if (store != null) {
            store.rememberContainer(new ContainerMemory(dimension, x, y, z, summary,
                    System.currentTimeMillis()));
        }
        io.github.amcp.AMCP.LOG.info("[AMCP] container read at {}: {}", pos, summary);
        return "容器里有：" + io.github.amcp.AmcpContainer.render(summary);
    }

    @Tool("Verify the real container against remembered contents before using it (Truth Rule).")
    public String verifyContainer(@P(name = "dimension") String dimension,
                                  @P(name = "x") int x, @P(name = "y") int y, @P(name = "z") int z) {
        var bot = owner.body();
        if (bot == null) return "bot unavailable";
        MemoryStore store = owner.memory();
        if (store == null) return "memory unavailable";
        var remembered = store.container(dimension, x, y, z).orElse(null);
        if (remembered == null) return "no container remembered at " + x + "," + y + "," + z;
        var check = MemoryService.verifyContainer(bot, remembered, owner.journal(),
                owner.tick(), store);
        if (!check.verified()) return "verification failed: container not accessible";
        return check.matches() ? "verified: contents match " + check.actual()
                : "mismatch detected: updated memory with " + check.actual();
    }
}
