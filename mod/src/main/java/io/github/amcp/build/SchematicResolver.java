package io.github.amcp.build;

import com.player2.playerengine.automaton.api.schematic.IStaticSchematic;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** Source chain: local library, cached/explicit online schematics, then procedural templates. */
public final class SchematicResolver {
    public record Resolved(SchematicCandidate candidate, IStaticSchematic schematic) {
    }

    private final List<SchematicSource> sources = new ArrayList<>();
    private final OnlineSchematicSource onlineSource;

    public SchematicResolver(Path localLibrary) {
        this.onlineSource = localLibrary != null ? new OnlineSchematicSource(localLibrary.resolve("online")) : null;
        if (this.onlineSource != null) sources.add(this.onlineSource);
        if (localLibrary != null) sources.add(new LocalLibrarySource(localLibrary));
        sources.add(new ProceduralSource());
    }

    private SchematicResolver(List<SchematicSource> chain) {
        sources.addAll(chain);
        OnlineSchematicSource found = null;
        for (SchematicSource source : chain) {
            if (source instanceof OnlineSchematicSource o) {
                found = o;
                break;
            }
        }
        this.onlineSource = found;
    }

    /** Explicit source chain; used by tests and by future pluggable sources. */
    public static SchematicResolver withSources(SchematicSource... chain) {
        return new SchematicResolver(List.of(chain));
    }

    /**
     * All loadable matches, in source order, deduplicated by candidate id.
     * v15 §12.4 Stage 1 needs more than one to refuse a silent auto-pick.
     */
    public List<Resolved> candidates(String query, int limit) {
        List<Resolved> out = new ArrayList<>();
        if (limit <= 0) return out;
        Set<String> seen = new HashSet<>();
        for (SchematicSource source : sources) {
            for (SchematicCandidate candidate : source.search(query, limit)) {
                if (out.size() >= limit) return out;
                if (!seen.add(candidate.id())) continue;
                source.load(candidate).ifPresent(schematic ->
                        out.add(new Resolved(candidate, schematic)));
            }
        }
        return out;
    }

    /** Interactive discovery prioritizing live online schematic repositories before local/procedural fallbacks. */
    public List<Resolved> candidatesIncludingOnline(String query, int limit) {
        List<Resolved> out = new ArrayList<>();
        if (limit <= 0) return out;
        Set<String> seen = new HashSet<>();
        String lower = query == null ? "" : query.toLowerCase(java.util.Locale.ROOT).strip();
        boolean localOrProceduralOnly = lower.startsWith("procedural:") || lower.startsWith("local:");
        if (onlineSource != null && !localOrProceduralOnly) {
            for (SchematicCandidate candidate : onlineSource.searchOnline(query, limit)) {
                if (out.size() >= limit) return out;
                if (!seen.add(candidate.id())) continue;
                onlineSource.load(candidate).ifPresent(schematic ->
                        out.add(new Resolved(candidate, schematic)));
            }
        }
        for (Resolved r : candidates(query, limit)) {
            if (out.size() >= limit) return out;
            if (seen.add(r.candidate().id())) out.add(r);
        }
        return out;
    }

    public Optional<Resolved> resolve(String query) {
        List<Resolved> all = candidates(query, 1);
        return all.isEmpty() ? Optional.empty() : Optional.of(all.get(0));
    }
}
