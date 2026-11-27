package io.github.amcp.build;

import com.player2.playerengine.automaton.api.schematic.IStaticSchematic;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/** Built-in deterministic procedural templates for common survival builds. */
public final class ProceduralSource implements SchematicSource {
    private static final List<String> SHELTER_KEYWORDS = List.of(
            "hut", "house", "shelter", "小屋", "房子", "棚", "庇护");
    private static final List<String> WATCHTOWER_KEYWORDS = List.of(
            "watchtower", "tower", "瞭望塔", "哨塔");
    private static final List<String> BRIDGE_KEYWORDS = List.of(
            "bridge", "桥", "木桥");
    private static final List<String> CABIN_KEYWORDS = List.of(
            "cabin", "木屋", "原木屋", "小木屋");

    @Override
    public List<SchematicCandidate> search(String query, int limit) {
        String q = query == null ? "" : query.toLowerCase(Locale.ROOT).strip();
        List<SchematicCandidate> out = new ArrayList<>();
        if ("procedural:shelter".equals(q) || SHELTER_KEYWORDS.stream().anyMatch(q::contains)) {
            out.add(new SchematicCandidate("procedural:shelter", "procedural", null));
        }
        if ("procedural:watchtower".equals(q) || WATCHTOWER_KEYWORDS.stream().anyMatch(q::contains)) {
            out.add(new SchematicCandidate("procedural:watchtower", "procedural", null));
        }
        if ("procedural:bridge".equals(q) || BRIDGE_KEYWORDS.stream().anyMatch(q::contains)) {
            out.add(new SchematicCandidate("procedural:bridge", "procedural", null));
        }
        if ("procedural:cabin".equals(q) || CABIN_KEYWORDS.stream().anyMatch(q::contains)) {
            out.add(new SchematicCandidate("procedural:cabin", "procedural", null));
        }
        return out.size() > limit ? out.subList(0, limit) : out;
    }

    @Override
    public Optional<IStaticSchematic> load(SchematicCandidate candidate) {
        if (candidate == null) return Optional.empty();
        return switch (candidate.id()) {
            case "procedural:shelter" -> Optional.of(buildShelter());
            case "procedural:watchtower" -> Optional.of(buildWatchtower());
            case "procedural:bridge" -> Optional.of(buildBridge());
            case "procedural:cabin" -> Optional.of(buildCabin());
            default -> Optional.empty();
        };
    }

    private static IStaticSchematic buildShelter() {
        int x = 7, y = 5, z = 7;
        BlockState[][][] states = new BlockState[x][z][y];
        BlockState air = Blocks.AIR.defaultBlockState();
        BlockState planks = Blocks.OAK_PLANKS.defaultBlockState();
        for (int yy = 0; yy < y; yy++) {
            for (int zz = 0; zz < z; zz++) {
                for (int xx = 0; xx < x; xx++) {
                    boolean floor = yy == 0;
                    boolean wall = xx == 0 || xx == x - 1 || zz == 0 || zz == z - 1;
                    boolean roof = yy == y - 1;
                    states[xx][zz][yy] = (floor || wall || roof) ? planks : air;
                }
            }
        }
        states[3][0][1] = air;
        states[3][0][2] = air;
        return new SimpleSchematic(x, y, z, states);
    }

    private static IStaticSchematic buildWatchtower() {
        int x = 5, y = 9, z = 5;
        BlockState[][][] states = new BlockState[x][z][y];
        BlockState air = Blocks.AIR.defaultBlockState();
        BlockState cobble = Blocks.COBBLESTONE.defaultBlockState();
        BlockState planks = Blocks.OAK_PLANKS.defaultBlockState();
        BlockState fence = Blocks.OAK_FENCE.defaultBlockState();
        for (int yy = 0; yy < y; yy++) {
            for (int zz = 0; zz < z; zz++) {
                for (int xx = 0; xx < x; xx++) {
                    boolean corner = (xx == 0 || xx == x - 1) && (zz == 0 || zz == z - 1);
                    boolean wall = xx == 0 || xx == x - 1 || zz == 0 || zz == z - 1;
                    if (yy == 0 || yy == 7) {
                        states[xx][zz][yy] = cobble;
                    } else if (yy == 8) {
                        states[xx][zz][yy] = corner ? cobble : (wall ? fence : air);
                    } else if (yy == 4) {
                        states[xx][zz][yy] = wall ? cobble : planks;
                    } else {
                        states[xx][zz][yy] = wall ? cobble : air;
                    }
                }
            }
        }
        states[2][0][1] = air;
        states[2][0][2] = air;
        states[2][2][4] = air;
        return new SimpleSchematic(x, y, z, states);
    }

    private static IStaticSchematic buildBridge() {
        int x = 9, y = 3, z = 3;
        BlockState[][][] states = new BlockState[x][z][y];
        BlockState air = Blocks.AIR.defaultBlockState();
        BlockState planks = Blocks.OAK_PLANKS.defaultBlockState();
        BlockState fence = Blocks.OAK_FENCE.defaultBlockState();
        for (int yy = 0; yy < y; yy++) {
            for (int zz = 0; zz < z; zz++) {
                for (int xx = 0; xx < x; xx++) {
                    if (yy == 0) {
                        states[xx][zz][yy] = planks;
                    } else if (yy == 1 && (zz == 0 || zz == z - 1)) {
                        states[xx][zz][yy] = fence;
                    } else {
                        states[xx][zz][yy] = air;
                    }
                }
            }
        }
        return new SimpleSchematic(x, y, z, states);
    }

    private static IStaticSchematic buildCabin() {
        int x = 7, y = 6, z = 7;
        BlockState[][][] states = new BlockState[x][z][y];
        BlockState air = Blocks.AIR.defaultBlockState();
        BlockState log = Blocks.OAK_LOG.defaultBlockState();
        BlockState planks = Blocks.OAK_PLANKS.defaultBlockState();
        BlockState glass = Blocks.GLASS.defaultBlockState();
        for (int yy = 0; yy < y; yy++) {
            for (int zz = 0; zz < z; zz++) {
                for (int xx = 0; xx < x; xx++) {
                    boolean corner = (xx == 0 || xx == x - 1) && (zz == 0 || zz == z - 1);
                    boolean wall = xx == 0 || xx == x - 1 || zz == 0 || zz == z - 1;
                    if (yy == 0 || yy == y - 1) {
                        states[xx][zz][yy] = corner ? log : planks;
                    } else if (corner) {
                        states[xx][zz][yy] = log;
                    } else if (wall) {
                        boolean window = yy == 2 && (xx == 3 || zz == 3) && !(zz == 0 && xx == 3);
                        states[xx][zz][yy] = window ? glass : planks;
                    } else {
                        states[xx][zz][yy] = air;
                    }
                }
            }
        }
        states[3][0][1] = air;
        states[3][0][2] = air;
        states[1][1][1] = Blocks.TORCH.defaultBlockState();
        return new SimpleSchematic(x, y, z, states);
    }
}
