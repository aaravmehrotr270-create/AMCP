package io.github.amcp.memory;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;

import java.lang.reflect.Type;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * One SQLite writer thread per world, WAL mode, typed tables and FTS5 episode
 * retrieval. Every call goes through the writer lane.
 */
public final class MemoryStore implements AutoCloseable {
    private static final Gson GSON = new Gson();
    private static final Type MAP_TYPE = new TypeToken<Map<String, Integer>>() { }.getType();

    public record RouteMemory(String name, String dimension,
                              List<net.minecraft.core.BlockPos> waypoints, long updated) {
    }

    public record ChatMemoryEntry(String role, String content, long created) {
    }

    private final Connection connection;
    private final ExecutorService writer = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "amcp-memory-writer");
        thread.setDaemon(true);
        return thread;
    });

    public MemoryStore(Path file) throws SQLException {
        try {
            Class.forName("org.sqlite.JDBC");
        } catch (ClassNotFoundException error) {
            throw new SQLException("SQLite JDBC driver missing", error);
        }
        try {
            Path parent = file.toAbsolutePath().getParent();
            if (parent != null) Files.createDirectories(parent);
        } catch (java.io.IOException error) {
            throw new SQLException("cannot create memory directory", error);
        }
        connection = DriverManager.getConnection("jdbc:sqlite:" + file.toAbsolutePath());
        try (Statement statement = connection.createStatement()) {
            statement.execute("PRAGMA journal_mode=WAL");
            statement.execute("PRAGMA synchronous=NORMAL");
            statement.execute("PRAGMA foreign_keys=ON");
            statement.execute("CREATE TABLE IF NOT EXISTS places (" +
                    "name TEXT PRIMARY KEY, dimension TEXT, x INTEGER, y INTEGER, z INTEGER, " +
                    "kind TEXT, last_seen INTEGER)");
            statement.execute("CREATE TABLE IF NOT EXISTS containers (" +
                    "dimension TEXT, x INTEGER, y INTEGER, z INTEGER, contents TEXT, " +
                    "last_verified INTEGER, PRIMARY KEY(dimension,x,y,z))");
            statement.execute("CREATE TABLE IF NOT EXISTS people (" +
                    "name TEXT PRIMARY KEY, nickname TEXT, preferences TEXT, notes TEXT)");
            statement.execute("CREATE TABLE IF NOT EXISTS episodes (" +
                    "id INTEGER PRIMARY KEY AUTOINCREMENT, time INTEGER, summary TEXT, " +
                    "importance INTEGER, tags TEXT)");
            statement.execute("CREATE VIRTUAL TABLE IF NOT EXISTS episodes_fts " +
                    "USING fts5(summary, tags)");
            statement.execute("CREATE TABLE IF NOT EXISTS promises (" +
                    "id INTEGER PRIMARY KEY AUTOINCREMENT, text TEXT, status TEXT, " +
                    "created INTEGER, resolved INTEGER)");
            statement.execute("CREATE TABLE IF NOT EXISTS plans (" +
                    "id TEXT PRIMARY KEY, schematic_id TEXT, query TEXT, x INTEGER, y INTEGER, " +
                    "z INTEGER, progress TEXT, scaffold TEXT, updated INTEGER)");
            statement.execute("CREATE TABLE IF NOT EXISTS routes (" +
                    "name TEXT PRIMARY KEY, dimension TEXT, waypoints TEXT, updated INTEGER)");
            statement.execute("CREATE TABLE IF NOT EXISTS chat_memory (" +
                    "id INTEGER PRIMARY KEY AUTOINCREMENT, role TEXT, content TEXT, created INTEGER)");
            statement.execute("CREATE TABLE IF NOT EXISTS ai_notes (" +
                    "key TEXT PRIMARY KEY, value TEXT, updated INTEGER)");
            statement.execute("CREATE TABLE IF NOT EXISTS todos (" +
                    "id TEXT PRIMARY KEY, seq INTEGER NOT NULL, title TEXT NOT NULL, " +
                    "status TEXT NOT NULL, priority INTEGER NOT NULL, detail TEXT NOT NULL, " +
                    "parent_id TEXT, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL)");
        }
        int pruned = pruneEpisodes(Integer.getInteger("amcp.memory.episodeDays", 14), 2);
        if (pruned > 0) {
            io.github.amcp.AMCP.LOG.info("[AMCP] memory pruned {} stale low-importance episodes",
                    pruned);
        }
    }

    /**
     * §11.8 forgetting: an old, low-importance episode is not worth keeping.
     * A player does not remember every "hello".
     */
    public int pruneEpisodes(int days, int maxImportance) {
        long cutoff = System.currentTimeMillis() - Math.max(1, days) * 86_400_000L;
        return write(connection -> {
            List<Long> ids = new ArrayList<>();
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT id FROM episodes WHERE time < ? AND importance <= ?")) {
                ps.setLong(1, cutoff);
                ps.setInt(2, maxImportance);
                try (ResultSet rows = ps.executeQuery()) {
                    while (rows.next()) ids.add(rows.getLong(1));
                }
            }
            for (long id : ids) {
                try (PreparedStatement del = connection.prepareStatement(
                        "DELETE FROM episodes WHERE id=?")) {
                    del.setLong(1, id);
                    del.executeUpdate();
                }
                try (PreparedStatement fts = connection.prepareStatement(
                        "DELETE FROM episodes_fts WHERE rowid=?")) {
                    fts.setLong(1, id);
                    fts.executeUpdate();
                }
            }
            return ids.size();
        });
    }

    public void rememberPlace(PlaceMemory place) {
        write(connection -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO places(name,dimension,x,y,z,kind,last_seen) VALUES(?,?,?,?,?,?,?) " +
                            "ON CONFLICT(name) DO UPDATE SET dimension=excluded.dimension,x=excluded.x," +
                            "y=excluded.y,z=excluded.z,kind=excluded.kind,last_seen=excluded.last_seen")) {
                ps.setString(1, place.name());
                ps.setString(2, place.dimension());
                ps.setInt(3, place.x());
                ps.setInt(4, place.y());
                ps.setInt(5, place.z());
                ps.setString(6, place.kind());
                ps.setLong(7, place.lastSeen());
                ps.executeUpdate();
            }
            return null;
        });
    }

    public Optional<PlaceMemory> place(String name) {
        return read(connection -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT name,dimension,x,y,z,kind,last_seen FROM places WHERE name=?")) {
                ps.setString(1, name);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next()
                            ? Optional.of(new PlaceMemory(rs.getString(1), rs.getString(2),
                            rs.getInt(3), rs.getInt(4), rs.getInt(5), rs.getString(6), rs.getLong(7)))
                            : Optional.<PlaceMemory>empty();
                }
            }
        });
    }

    public Optional<PlaceMemory> placeByKind(String kind) {
        return read(connection -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT name,dimension,x,y,z,kind,last_seen FROM places WHERE kind=? ORDER BY last_seen DESC LIMIT 1")) {
                ps.setString(1, kind);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next()
                            ? Optional.of(new PlaceMemory(rs.getString(1), rs.getString(2),
                            rs.getInt(3), rs.getInt(4), rs.getInt(5), rs.getString(6), rs.getLong(7)))
                            : Optional.<PlaceMemory>empty();
                }
            }
        });
    }

    public List<PlaceMemory> places() {
        return read(connection -> {
            List<PlaceMemory> out = new ArrayList<>();
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT name,dimension,x,y,z,kind,last_seen FROM places ORDER BY last_seen DESC LIMIT 32")) {
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(new PlaceMemory(rs.getString(1), rs.getString(2),
                                rs.getInt(3), rs.getInt(4), rs.getInt(5), rs.getString(6), rs.getLong(7)));
                    }
                }
            }
            return out;
        });
    }

    public void forgetPlace(String name) {
        if (name == null || name.isBlank()) return;
        write(connection -> {
            try (PreparedStatement ps = connection.prepareStatement("DELETE FROM places WHERE name=?")) {
                ps.setString(1, name);
                ps.executeUpdate();
            }
            return null;
        });
    }

    public void forgetContainer(String dimension, int x, int y, int z) {
        if (dimension == null || dimension.isBlank()) return;
        write(connection -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "DELETE FROM containers WHERE dimension=? AND x=? AND y=? AND z=?")) {
                ps.setString(1, dimension);
                ps.setInt(2, x);
                ps.setInt(3, y);
                ps.setInt(4, z);
                ps.executeUpdate();
            }
            return null;
        });
    }

    public void rememberContainer(ContainerMemory container) {
        write(connection -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO containers(dimension,x,y,z,contents,last_verified) VALUES(?,?,?,?,?,?) " +
                            "ON CONFLICT(dimension,x,y,z) DO UPDATE SET contents=excluded.contents," +
                            "last_verified=excluded.last_verified")) {
                ps.setString(1, container.dimension());
                ps.setInt(2, container.x());
                ps.setInt(3, container.y());
                ps.setInt(4, container.z());
                ps.setString(5, GSON.toJson(container.contents()));
                ps.setLong(6, container.lastVerified());
                ps.executeUpdate();
            }
            return null;
        });
    }

    public Optional<ContainerMemory> container(String dimension, int x, int y, int z) {
        return read(connection -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT dimension,x,y,z,contents,last_verified FROM containers " +
                            "WHERE dimension=? AND x=? AND y=? AND z=?")) {
                ps.setString(1, dimension);
                ps.setInt(2, x);
                ps.setInt(3, y);
                ps.setInt(4, z);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) return Optional.<ContainerMemory>empty();
                    Map<String, Integer> contents = GSON.fromJson(rs.getString(5), MAP_TYPE);
                    return Optional.of(new ContainerMemory(rs.getString(1), rs.getInt(2), rs.getInt(3),
                            rs.getInt(4), contents, rs.getLong(6)));
                }
            }
        });
    }

    public List<ContainerMemory> containers() {
        return read(connection -> {
            List<ContainerMemory> out = new ArrayList<>();
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT dimension,x,y,z,contents,last_verified FROM containers ORDER BY last_verified DESC")) {
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        Map<String, Integer> contents = GSON.fromJson(rs.getString(5), MAP_TYPE);
                        out.add(new ContainerMemory(rs.getString(1), rs.getInt(2), rs.getInt(3),
                                rs.getInt(4), contents, rs.getLong(6)));
                    }
                }
            }
            return out;
        });
    }

    public void rememberPerson(PersonMemory person) {
        write(connection -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO people(name,nickname,preferences,notes) VALUES(?,?,?,?) " +
                            "ON CONFLICT(name) DO UPDATE SET nickname=excluded.nickname," +
                            "preferences=excluded.preferences,notes=excluded.notes")) {
                ps.setString(1, person.name());
                ps.setString(2, person.nickname());
                ps.setString(3, person.preferences());
                ps.setString(4, person.notes());
                ps.executeUpdate();
            }
            return null;
        });
    }

    public long rememberEpisode(String summary, int importance, String tags) {
        return write(connection -> {
            long now = System.currentTimeMillis();
            try (PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO episodes(time,summary,importance,tags) VALUES(?,?,?,?)",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setLong(1, now);
                ps.setString(2, summary);
                ps.setInt(3, importance);
                ps.setString(4, tags == null ? "" : tags);
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    long id = keys.next() ? keys.getLong(1) : -1;
                    if (id > 0) {
                        try (PreparedStatement fts = connection.prepareStatement(
                                "INSERT INTO episodes_fts(rowid,summary,tags) VALUES(?,?,?)")) {
                            fts.setLong(1, id);
                            fts.setString(2, summary);
                            fts.setString(3, tags == null ? "" : tags);
                            fts.executeUpdate();
                        }
                    }
                    return id;
                }
            }
        });
    }

    public List<EpisodeMemory> recentEpisodes(int limit) {
        return read(connection -> {
            List<EpisodeMemory> out = new ArrayList<>();
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT id,time,summary,importance,tags FROM episodes ORDER BY id DESC LIMIT ?")) {
                ps.setInt(1, Math.max(1, limit));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) out.add(episode(rs));
                }
            }
            return out;
        });
    }

    public List<EpisodeMemory> searchEpisodes(String query, int limit) {
        if (query == null || query.isBlank()) return recentEpisodes(limit);
        return read(connection -> {
            List<EpisodeMemory> out = new ArrayList<>();
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT e.id,e.time,e.summary,e.importance,e.tags FROM episodes_fts f " +
                            "JOIN episodes e ON e.id=f.rowid WHERE episodes_fts MATCH ? " +
                            "ORDER BY bm25(episodes_fts), e.importance DESC LIMIT ?")) {
                ps.setString(1, query.replaceAll("[^\\p{L}\\p{N}_ ]", " ").trim());
                ps.setInt(2, Math.max(1, limit));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) out.add(episode(rs));
                }
            }
            return out;
        });
    }

    public long addPromise(String text, long now) {
        return write(connection -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO promises(text,status,created,resolved) VALUES(?,?,?,0)",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, text);
                ps.setString(2, "open");
                ps.setLong(3, now);
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    return keys.next() ? keys.getLong(1) : -1;
                }
            }
        });
    }

    public void resolvePromise(long id, long now) {
        write(connection -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "UPDATE promises SET status='done', resolved=? WHERE id=?")) {
                ps.setLong(1, now);
                ps.setLong(2, id);
                ps.executeUpdate();
            }
            return null;
        });
    }

    public List<PromiseMemory> openPromises(int limit) {
        return read(connection -> {
            List<PromiseMemory> out = new ArrayList<>();
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT id,text,status,created,resolved FROM promises WHERE status='open' " +
                            "ORDER BY id DESC LIMIT ?")) {
                ps.setInt(1, Math.max(1, limit));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(new PromiseMemory(rs.getLong(1), rs.getString(2), rs.getString(3),
                                rs.getLong(4), rs.getLong(5)));
                    }
                }
            }
            return out;
        });
    }

    public List<PersonMemory> rememberedPeople(int limit) {
        return read(connection -> {
            List<PersonMemory> out = new ArrayList<>();
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT name,nickname,preferences,notes FROM people ORDER BY rowid DESC LIMIT ?")) {
                ps.setInt(1, Math.max(1, limit));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(new PersonMemory(rs.getString(1), rs.getString(2),
                                rs.getString(3), rs.getString(4)));
                    }
                }
            }
            return out;
        });
    }

    public void appendChatMemory(String role, String content, int maxTailKeep) {
        if (role == null || content == null || content.isBlank()) return;
        write(connection -> {
            long now = System.currentTimeMillis();
            if ("SUMMARY".equals(role)) {
                try (PreparedStatement del = connection.prepareStatement(
                        "DELETE FROM chat_memory WHERE role='SUMMARY'")) {
                    del.executeUpdate();
                }
            }
            try (PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO chat_memory(role,content,created) VALUES(?,?,?)")) {
                ps.setString(1, role);
                ps.setString(2, content);
                ps.setLong(3, now);
                ps.executeUpdate();
            }
            if (maxTailKeep > 0) {
                try (PreparedStatement trim = connection.prepareStatement(
                        "DELETE FROM chat_memory WHERE role <> 'SUMMARY' AND id NOT IN (" +
                                "SELECT id FROM chat_memory WHERE role <> 'SUMMARY' ORDER BY id DESC LIMIT ?)")) {
                    trim.setInt(1, maxTailKeep);
                    trim.executeUpdate();
                }
            }
            return null;
        });
    }

    public void replaceChatMemoryWithSummary(String summary, List<ChatMemoryEntry> keepTail) {
        write(connection -> {
            long now = System.currentTimeMillis();
            try (Statement clear = connection.createStatement()) {
                clear.execute("DELETE FROM chat_memory");
            }
            if (summary != null && !summary.isBlank()) {
                try (PreparedStatement ps = connection.prepareStatement(
                        "INSERT INTO chat_memory(role,content,created) VALUES('SUMMARY',?,?)")) {
                    ps.setString(1, summary);
                    ps.setLong(2, now);
                    ps.executeUpdate();
                }
            }
            if (keepTail != null) {
                for (ChatMemoryEntry entry : keepTail) {
                    if (entry == null || entry.content() == null || entry.content().isBlank()) continue;
                    try (PreparedStatement ps = connection.prepareStatement(
                            "INSERT INTO chat_memory(role,content,created) VALUES(?,?,?)")) {
                        ps.setString(1, entry.role());
                        ps.setString(2, entry.content());
                        ps.setLong(3, entry.created() > 0 ? entry.created() : now);
                        ps.executeUpdate();
                    }
                }
            }
            return null;
        });
    }

    public List<ChatMemoryEntry> loadChatMemory() {
        return read(connection -> {
            List<ChatMemoryEntry> out = new ArrayList<>();
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT role,content,created FROM chat_memory ORDER BY CASE WHEN role='SUMMARY' THEN 0 ELSE 1 END, id ASC")) {
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(new ChatMemoryEntry(rs.getString(1), rs.getString(2), rs.getLong(3)));
                    }
                }
            }
            return out;
        });
    }

    public void saveAiNote(String key, String value) {
        if (key == null || key.isBlank()) return;
        write(connection -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO ai_notes(key,value,updated) VALUES(?,?,?) " +
                            "ON CONFLICT(key) DO UPDATE SET value=excluded.value, updated=excluded.updated")) {
                ps.setString(1, key);
                ps.setString(2, value == null ? "" : value);
                ps.setLong(3, System.currentTimeMillis());
                ps.executeUpdate();
            }
            return null;
        });
    }

    public Optional<String> aiNote(String key) {
        if (key == null || key.isBlank()) return Optional.empty();
        return read(connection -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT value FROM ai_notes WHERE key=?")) {
                ps.setString(1, key);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.ofNullable(rs.getString(1)) : Optional.empty();
                }
            }
        });
    }

    public Map<String, String> allAiNotes(int limit) {
        int capped = Math.max(1, Math.min(limit, 50));
        return read(connection -> {
            Map<String, String> out = new LinkedHashMap<>();
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT key,value FROM ai_notes ORDER BY updated DESC LIMIT ?")) {
                ps.setInt(1, capped);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String k = rs.getString(1);
                        String v = rs.getString(2);
                        if (k != null && !k.isBlank()) {
                            out.put(k, v == null ? "" : v);
                        }
                    }
                }
            }
            return out;
        });
    }

    public void deleteAiNote(String key) {
        if (key == null || key.isBlank()) return;
        write(connection -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "DELETE FROM ai_notes WHERE key=?")) {
                ps.setString(1, key);
                ps.executeUpdate();
            }
            return null;
        });
    }

    public void savePlan(BuildPlanMemory plan) {
        write(connection -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO plans(id,schematic_id,query,x,y,z,progress,scaffold,updated) " +
                            "VALUES(?,?,?,?,?,?,?,?,?) ON CONFLICT(id) DO UPDATE SET " +
                            "schematic_id=excluded.schematic_id,query=excluded.query,x=excluded.x," +
                            "y=excluded.y,z=excluded.z,progress=excluded.progress," +
                            "scaffold=excluded.scaffold,updated=excluded.updated")) {
                ps.setString(1, plan.id());
                ps.setString(2, plan.schematicId());
                ps.setString(3, plan.query());
                ps.setInt(4, plan.x());
                ps.setInt(5, plan.y());
                ps.setInt(6, plan.z());
                ps.setString(7, plan.progressJson());
                ps.setString(8, plan.scaffoldJson());
                ps.setLong(9, plan.updated());
                ps.executeUpdate();
            }
            return null;
        });
    }

    public Optional<BuildPlanMemory> latestPlan() {
        return read(connection -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT id,schematic_id,query,x,y,z,progress,scaffold,updated FROM plans " +
                            "ORDER BY updated DESC LIMIT 1")) {
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) return Optional.<BuildPlanMemory>empty();
                    return Optional.of(new BuildPlanMemory(rs.getString(1), rs.getString(2),
                            rs.getString(3), rs.getInt(4), rs.getInt(5), rs.getInt(6),
                            rs.getString(7), rs.getString(8), rs.getLong(9)));
                }
            }
        });
    }

    public Optional<BuildPlanMemory> plan(String id) {
        return read(connection -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT id,schematic_id,query,x,y,z,progress,scaffold,updated FROM plans WHERE id=?")) {
                ps.setString(1, id);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) return Optional.<BuildPlanMemory>empty();
                    return Optional.of(new BuildPlanMemory(rs.getString(1), rs.getString(2),
                            rs.getString(3), rs.getInt(4), rs.getInt(5), rs.getInt(6),
                            rs.getString(7), rs.getString(8), rs.getLong(9)));
                }
            }
        });
    }

    public List<BuildPlanMemory> nonCancelledPlans() {
        return read(connection -> {
            List<BuildPlanMemory> out = new ArrayList<>();
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT id,schematic_id,query,x,y,z,progress,scaffold,updated FROM plans " +
                            "WHERE progress NOT LIKE '%CANCELLED%' ORDER BY updated DESC")) {
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(new BuildPlanMemory(rs.getString(1), rs.getString(2),
                                rs.getString(3), rs.getInt(4), rs.getInt(5), rs.getInt(6),
                                rs.getString(7), rs.getString(8), rs.getLong(9)));
                    }
                }
            }
            return out;
        });
    }

    public Optional<BuildPlanMemory> activePlan() {
        return read(connection -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT id,schematic_id,query,x,y,z,progress,scaffold,updated FROM plans " +
                            "WHERE (progress NOT LIKE '%COMPLETED%' OR (scaffold IS NOT NULL AND scaffold != '' AND scaffold != '[]')) " +
                            "AND progress NOT LIKE '%CANCELLED%' " +
                            "ORDER BY updated DESC LIMIT 1")) {
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) return Optional.<BuildPlanMemory>empty();
                    return Optional.of(new BuildPlanMemory(rs.getString(1), rs.getString(2),
                            rs.getString(3), rs.getInt(4), rs.getInt(5), rs.getInt(6),
                            rs.getString(7), rs.getString(8), rs.getLong(9)));
                }
            }
        });
    }

    public void rememberRoute(RouteMemory route) {
        if (route == null || route.name() == null || route.waypoints() == null) return;
        StringBuilder sb = new StringBuilder();
        for (net.minecraft.core.BlockPos pos : route.waypoints()) {
            if (!sb.isEmpty()) sb.append(';');
            sb.append(pos.getX()).append(',').append(pos.getY()).append(',').append(pos.getZ());
        }
        String encoded = sb.toString();
        write(connection -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO routes(name,dimension,waypoints,updated) VALUES(?,?,?,?) " +
                            "ON CONFLICT(name) DO UPDATE SET dimension=excluded.dimension," +
                            "waypoints=excluded.waypoints,updated=excluded.updated")) {
                ps.setString(1, route.name());
                ps.setString(2, route.dimension() == null ? "" : route.dimension());
                ps.setString(3, encoded);
                ps.setLong(4, route.updated());
                ps.executeUpdate();
            }
            return null;
        });
    }

    public Optional<RouteMemory> route(String name) {
        if (name == null || name.isBlank()) return Optional.empty();
        return read(connection -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT name,dimension,waypoints,updated FROM routes WHERE LOWER(name)=LOWER(?)")) {
                ps.setString(1, name.strip());
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) return Optional.<RouteMemory>empty();
                    return Optional.of(new RouteMemory(rs.getString(1), rs.getString(2),
                            decodeWaypoints(rs.getString(3)), rs.getLong(4)));
                }
            }
        });
    }

    public List<RouteMemory> routes() {
        return read(connection -> {
            List<RouteMemory> out = new ArrayList<>();
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT name,dimension,waypoints,updated FROM routes ORDER BY updated DESC")) {
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(new RouteMemory(rs.getString(1), rs.getString(2),
                                decodeWaypoints(rs.getString(3)), rs.getLong(4)));
                    }
                }
            }
            return out;
        });
    }

    private static List<net.minecraft.core.BlockPos> decodeWaypoints(String raw) {
        List<net.minecraft.core.BlockPos> list = new ArrayList<>();
        if (raw == null || raw.isBlank()) return list;
        for (String part : raw.split(";")) {
            String[] coords = part.split(",");
            if (coords.length != 3) continue;
            try {
                list.add(new net.minecraft.core.BlockPos(
                        Integer.parseInt(coords[0].strip()),
                        Integer.parseInt(coords[1].strip()),
                        Integer.parseInt(coords[2].strip())));
            } catch (NumberFormatException bad) {
                io.github.amcp.AMCP.LOG.warn("[AMCP] skip malformed route waypoint {}", part);
            }
        }
        return list;
    }

    public List<TodoItem> todos() {
        return read(connection -> {
            List<TodoItem> out = new ArrayList<>();
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT id,seq,title,status,priority,detail,parent_id,created_at,updated_at " +
                            "FROM todos ORDER BY seq ASC, created_at ASC")) {
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(todoRow(rs));
                    }
                }
            }
            return out;
        });
    }

    public List<TodoItem> replaceTodos(List<TodoItem> items) {
        List<TodoItem> normalized = TodoBoard.enforceSingleInProgress(items);
        return write(connection -> {
            boolean prevAuto = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                try (Statement del = connection.createStatement()) {
                    del.executeUpdate("DELETE FROM todos");
                }
                if (!normalized.isEmpty()) {
                    try (PreparedStatement ps = connection.prepareStatement(
                            "INSERT INTO todos(id,seq,title,status,priority,detail,parent_id,created_at,updated_at) " +
                                    "VALUES(?,?,?,?,?,?,?,?,?)")) {
                        for (TodoItem item : normalized) {
                            ps.setString(1, item.id());
                            ps.setInt(2, item.seq());
                            ps.setString(3, item.title());
                            ps.setString(4, item.status());
                            ps.setInt(5, item.priority());
                            ps.setString(6, item.detail());
                            ps.setString(7, item.parentId());
                            ps.setLong(8, item.createdAt());
                            ps.setLong(9, item.updatedAt());
                            ps.addBatch();
                        }
                        ps.executeBatch();
                    }
                }
                connection.commit();
                return normalized;
            } catch (Exception error) {
                connection.rollback();
                throw error;
            } finally {
                connection.setAutoCommit(prevAuto);
            }
        });
    }

    public Optional<TodoItem> updateTodo(String id, String rawStatus, String detail) {
        if (id == null || id.isBlank()) return Optional.empty();
        String targetId = id.strip();
        String nextStatus = TodoItem.normalizeStatus(rawStatus);
        long now = System.currentTimeMillis();
        return write(connection -> {
            boolean prevAuto = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                if (TodoItem.IN_PROGRESS.equals(nextStatus)) {
                    try (PreparedStatement demote = connection.prepareStatement(
                            "UPDATE todos SET status=?, updated_at=? WHERE status=? AND id<>?")) {
                        demote.setString(1, TodoItem.PENDING);
                        demote.setLong(2, now);
                        demote.setString(3, TodoItem.IN_PROGRESS);
                        demote.setString(4, targetId);
                        demote.executeUpdate();
                    }
                }
                String sql = detail == null || detail.isBlank()
                        ? "UPDATE todos SET status=?, updated_at=? WHERE id=?"
                        : "UPDATE todos SET status=?, detail=?, updated_at=? WHERE id=?";
                try (PreparedStatement upd = connection.prepareStatement(sql)) {
                    upd.setString(1, nextStatus);
                    if (detail == null || detail.isBlank()) {
                        upd.setLong(2, now);
                        upd.setString(3, targetId);
                    } else {
                        upd.setString(2, detail.strip());
                        upd.setLong(3, now);
                        upd.setString(4, targetId);
                    }
                    if (upd.executeUpdate() == 0) {
                        connection.commit();
                        return Optional.empty();
                    }
                }
                Optional<TodoItem> updated = Optional.empty();
                try (PreparedStatement sel = connection.prepareStatement(
                        "SELECT id,seq,title,status,priority,detail,parent_id,created_at,updated_at FROM todos WHERE id=?")) {
                    sel.setString(1, targetId);
                    try (ResultSet rs = sel.executeQuery()) {
                        if (rs.next()) updated = Optional.of(todoRow(rs));
                    }
                }
                connection.commit();
                return updated;
            } catch (Exception error) {
                connection.rollback();
                throw error;
            } finally {
                connection.setAutoCommit(prevAuto);
            }
        });
    }

    public int clearTodos(boolean onlyCompleted) {
        return write(connection -> {
            if (!onlyCompleted) {
                try (Statement st = connection.createStatement()) {
                    return st.executeUpdate("DELETE FROM todos");
                }
            }
            try (PreparedStatement ps = connection.prepareStatement(
                    "DELETE FROM todos WHERE status IN (?,?)")) {
                ps.setString(1, TodoItem.COMPLETED);
                ps.setString(2, TodoItem.CANCELLED);
                return ps.executeUpdate();
            }
        });
    }

    private static TodoItem todoRow(ResultSet rs) throws SQLException {
        return new TodoItem(rs.getString(1), rs.getInt(2), rs.getString(3),
                rs.getString(4), rs.getInt(5), rs.getString(6),
                rs.getString(7), rs.getLong(8), rs.getLong(9));
    }

    private static EpisodeMemory episode(ResultSet rs) throws SQLException {
        return new EpisodeMemory(rs.getLong(1), rs.getLong(2), rs.getString(3),
                rs.getInt(4), rs.getString(5));
    }

    private <T> T write(SqlCall<T> call) {
        return submit(call);
    }

    private <T> T read(SqlCall<T> call) {
        return submit(call);
    }

    private <T> T submit(SqlCall<T> call) {
        try {
            return writer.submit(() -> call.apply(connection)).get();
        } catch (Exception error) {
            throw new IllegalStateException("memory operation failed", error);
        }
    }

    @Override
    public void close() {
        try {
            writer.submit(() -> {
                try {
                    connection.close();
                } catch (SQLException error) {
                    io.github.amcp.AMCP.LOG.warn("[AMCP] memory close failed: {}", error.toString());
                }
            }).get(2, java.util.concurrent.TimeUnit.SECONDS);
        } catch (Exception error) {
            io.github.amcp.AMCP.LOG.warn("[AMCP] memory writer shutdown wait failed: {}", error.toString());
        } finally {
            writer.shutdownNow();
        }
    }

    @FunctionalInterface
    private interface SqlCall<T> {
        T apply(Connection connection) throws Exception;
    }
}
