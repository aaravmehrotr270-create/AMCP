package io.github.amcp.build;

import com.player2.playerengine.automaton.api.schematic.IStaticSchematic;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;

import java.util.HashSet;
import java.util.Set;

/**
 * Incremental schematic verifier (vx1 §9.2). One full scan establishes the
 * baseline; after that a tick costs O(dirty positions plus at most one
 * horizontal layer), never O(volume). `mismatched()` is a cached field.
 */
public final class BuildVerifier {
    private final IStaticSchematic schematic;
    private final Vec3i origin;
    private final ServerLevel level;
    private final int width;
    private final int height;
    private final int length;
    private final BlockState[] desired;
    private final boolean[] solid;
    private final boolean[] verifiedInSession;
    private final long[] mismatchBits;
    private final Set<BlockPos> dirty = new HashSet<>();
    private final int sweepTicks;
    private final int fastSweepTicks;

    private static final int MAX_BG_SWEEP_CELLS_PER_TICK = 256;

    private int total;
    private int mismatched;
    private int lightMismatched;
    private int sweepLayer;
    private int bgCursorZ;
    private long lastSweepTick;
    /** Chunk lookup dominates a sweep; cache the (few) chunks the bbox touches. */
    private final java.util.Map<Long, net.minecraft.world.level.chunk.LevelChunk> chunkCache =
            new java.util.HashMap<>();
    private int lastChunkX = Integer.MIN_VALUE;
    private int lastChunkZ = Integer.MIN_VALUE;
    private net.minecraft.world.level.chunk.LevelChunk lastChunk;
    private final BlockPos.MutableBlockPos probe = new BlockPos.MutableBlockPos();

    public BuildVerifier(IStaticSchematic schematic, Vec3i origin, ServerLevel level) {
        this.schematic = schematic;
        this.origin = origin;
        this.level = level;
        this.width = schematic.widthX();
        this.height = schematic.heightY();
        this.length = schematic.lengthZ();
        this.desired = new BlockState[width * height * length];
        this.solid = new boolean[width * height * length];
        this.verifiedInSession = new boolean[width * height * length];
        this.mismatchBits = new long[(desired.length + 63) / 64];
        this.sweepTicks = Math.max(1, Integer.getInteger("amcp.build.sweepTicks", 100));
        // Only run background block-presence sweeps every ~1s; full property consistency
        // runs on start/rescanFull so runtime door/gate interaction toggles do not loop.
        this.fastSweepTicks = 20;
        fullScan();
    }

    private int index(int x, int y, int z) {
        return x + width * (z + length * y);
    }

    public int total() {
        return total;
    }

    public int height() {
        return height;
    }

    public int width() {
        return width;
    }

    public int length() {
        return length;
    }

    /** True when the schematic wants a non-air block at this bbox index. */
    public boolean solidAt(int i) {
        return i >= 0 && i < solid.length && solid[i];
    }

    /** What should be at this bbox index (null for out-of-range). */
    public BlockState desiredAt(int i) {
        return i >= 0 && i < desired.length ? desired[i] : null;
    }

    /**
     * Snapshot of the remaining set (§9.5a): the projection derives from this
     * bitset, so the ghost and the verifier cannot drift.
     */
    public long[] copyMismatchBits() {
        return mismatchBits.clone();
    }

    /** Force the next horizontal layer to be re-read (VERIFY keeps this honest). */
    public void sweepOneLayerNow() {
        sweepFullLayer(level.getGameTime());
    }

    /** Synchronously refreshes a vertical range of layers (used at batch boundaries). */
    public void sweepLayerRange(int minY, int maxY) {
        int lo = Math.max(0, minY);
        int hi = Math.min(height - 1, maxY);
        for (int y = lo; y <= hi; y++) {
            sweepSpecificLayer(y);
        }
    }

    /** Counts cached non-light mismatches belonging to {@code batch}. */
    public int batchStructuralMismatched(BuildAnalyzer.LayerBatch batch) {
        if (batch == null) return Math.max(0, mismatched - lightMismatched);
        int count = 0;
        int lo = Math.max(0, batch.startLayerY());
        int hi = Math.min(height - 1, batch.endLayerY());
        for (int y = lo; y <= hi; y++) {
            for (int z = 0; z < length; z++) {
                for (int x = 0; x < width; x++) {
                    if (!batch.containsCell(x, y, z)) continue;
                    int i = index(x, y, z);
                    if (solid[i] && bit(i) && !isLight(desired[i])) {
                        count++;
                    }
                }
            }
        }
        return count;
    }

    public int mismatched() {
        return mismatched;
    }

    /** Light-source blocks still missing; cached, not a scan (§9.2/§9.3 stage 7). */
    public int lightMismatched() {
        return lightMismatched;
    }

    public int placed() {
        return Math.max(0, total - mismatched);
    }

    /** The builder or an actuator changed this position; re-read only it. */
    public void markDirty(BlockPos pos) {
        if (pos != null) dirty.add(pos.immutable());
    }

    /**
     * Evaluate this tick. While the builder is active, sweeps up to one layer
     * (capped at 256 cells/tick for large footprints) to avoid server lag.
     */
    public void tick(long now, boolean builderActive) {
        evaluateDirty();
        long interval = builderActive ? fastSweepTicks : sweepTicks;
        if (now - lastSweepTick >= interval) {
            sweepIncremental(now);
        }
    }

    /** World-state read with a bounded chunk cache (per call, no Level lookup). */
    private BlockState stateAt(int wx, int wy, int wz) {
        int cx = wx >> 4;
        int cz = wz >> 4;
        var chunk = (cx == lastChunkX && cz == lastChunkZ && lastChunk != null)
                ? lastChunk : lookupChunk(cx, cz);
        probe.set(wx, wy, wz);
        return chunk.getBlockState(probe);
    }

    private net.minecraft.world.level.chunk.LevelChunk lookupChunk(int cx, int cz) {
        long key = (((long) cx) << 32) ^ (cz & 0xffffffffL);
        var chunk = chunkCache.get(key);
        if (chunk == null) {
            if (chunkCache.size() > 128) chunkCache.clear();
            chunk = level.getChunk(cx, cz);
            chunkCache.put(key, chunk);
        }
        lastChunkX = cx;
        lastChunkZ = cz;
        lastChunk = chunk;
        return chunk;
    }

    /** Immediately clears cached bitsets and re-scans every cell in the bounding box against the live world. */
    public void rescanFull() {
        dirty.clear();
        chunkCache.clear();
        lastChunk = null;
        lastChunkX = Integer.MIN_VALUE;
        lastChunkZ = Integer.MIN_VALUE;
        sweepLayer = 0;
        bgCursorZ = 0;
        fullScan();
    }

    private void fullScan() {
        this.lastSweepTick = this.level.getGameTime();
        mismatched = 0;
        lightMismatched = 0;
        total = 0;
        java.util.Arrays.fill(solid, false);
        java.util.Arrays.fill(verifiedInSession, false);
        java.util.Arrays.fill(mismatchBits, 0L);
        for (int y = 0; y < height; y++) {
            for (int z = 0; z < length; z++) {
                for (int x = 0; x < width; x++) {
                    int i = index(x, y, z);
                    BlockState want = schematic.getDirect(x, y, z);
                    desired[i] = want;
                    if (want == null || BuildAnalyzer.isIgnoredSchematicDecoration(want)) continue;
                    solid[i] = true;
                    total++;
                    BlockState current = stateAt(origin.getX() + x, origin.getY() + y, origin.getZ() + z);
                    boolean bad = isCellBad(i, current);
                    syncStructureStore(x, y, z, bad, current);
                    apply(i, bad);
                }
            }
        }
    }

    private boolean isCellBad(int i, BlockState current) {
        BlockState want = desired[i];
        if (verifiedInSession[i]) {
            if (current != null && !current.isAir()
                    && (current.getBlock() == want.getBlock()
                        || (BuildAnalyzer.isDirtOrGrass(current.getBlock())
                            && BuildAnalyzer.isDirtOrGrass(want.getBlock())))) {
                return false;
            }
            verifiedInSession[i] = false;
            return true;
        }
        if (BuildAnalyzer.statesMatch(current, want)) {
            verifiedInSession[i] = true;
            return false;
        }
        return true;
    }

    void evaluateDirtyNow() {
        evaluateDirty();
    }

    private void evaluateDirty() {
        for (BlockPos pos : dirty) {
            int x = pos.getX() - origin.getX();
            int y = pos.getY() - origin.getY();
            int z = pos.getZ() - origin.getZ();
            if (x < 0 || y < 0 || z < 0 || x >= width || y >= height || z >= length) continue;
            int i = index(x, y, z);
            if (!solid[i]) continue;
            apply(i, isCellBad(i, stateAt(pos.getX(), pos.getY(), pos.getZ())));
        }
        dirty.clear();
    }

    private void sweepFullLayer(long now) {
        lastSweepTick = now;
        int y = Math.floorMod(sweepLayer, height);
        sweepLayer = (y + 1) % height;
        bgCursorZ = 0;
        sweepSpecificLayer(y);
    }

    private void sweepIncremental(long now) {
        lastSweepTick = now;
        if (width <= 0 || length <= 0 || height <= 0) return;
        int totalCells = width * length * height;
        if (totalCells <= MAX_BG_SWEEP_CELLS_PER_TICK) {
            for (int y = 0; y < height; y++) {
                sweepSpecificLayer(y);
            }
            bgCursorZ = 0;
            sweepLayer = 0;
            return;
        }
        if (width * length <= MAX_BG_SWEEP_CELLS_PER_TICK) {
            sweepFullLayer(now);
            return;
        }
        int y = Math.floorMod(sweepLayer, height);
        int swept = 0;
        while (bgCursorZ < length && swept < MAX_BG_SWEEP_CELLS_PER_TICK) {
            int z = bgCursorZ++;
            for (int x = 0; x < width; x++) {
                int i = index(x, y, z);
                if (!solid[i]) continue;
                apply(i, isCellBad(i, stateAt(origin.getX() + x, origin.getY() + y, origin.getZ() + z)));
            }
            swept += width;
        }
        if (bgCursorZ >= length) {
            bgCursorZ = 0;
            sweepLayer = (y + 1) % height;
        }
    }

    private void sweepSpecificLayer(int y) {
        if (y < 0 || y >= height) return;
        for (int z = 0; z < length; z++) {
            for (int x = 0; x < width; x++) {
                int i = index(x, y, z);
                if (!solid[i]) continue;
                apply(i, isCellBad(i, stateAt(origin.getX() + x, origin.getY() + y, origin.getZ() + z)));
            }
        }
    }

    /** Single place that keeps the cached counters, bitset, and global structure protection in sync. */
    private void apply(int i, boolean bad) {
        boolean was = bit(i);
        if (bad == was) return;
        setMismatch(i, bad);
        mismatched += bad ? 1 : -1;
        if (isLight(desired[i])) lightMismatched += bad ? 1 : -1;
        int xyLen = width * length;
        if (xyLen > 0) {
            int y = i / xyLen;
            int rem = i % xyLen;
            int z = rem / width;
            int x = rem % width;
            BlockState state = bad ? null : stateAt(origin.getX() + x, origin.getY() + y, origin.getZ() + z);
            syncStructureStore(x, y, z, bad, state);
        }
    }

    private void syncStructureStore(int x, int y, int z, boolean bad, BlockState current) {
        var store = com.player2.playerengine.structureprotection.PlayerPlacedBlockStore.get();
        if (store == null || level == null) return;
        probe.set(origin.getX() + x, origin.getY() + y, origin.getZ() + z);
        String dim = level.dimension().location().toString();
        if (bad) {
            store.remove(dim, probe);
        } else if (current != null && !current.isAir()) {
            store.add(dim, probe);
        }
    }

    public static boolean isLight(BlockState state) {
        if (state == null) return false;
        String id = net.minecraft.core.registries.BuiltInRegistries.BLOCK
                .getKey(state.getBlock()).getPath();
        return id.contains("torch") || id.contains("lantern") || id.contains("candle")
                || id.contains("glowstone") || id.contains("shroomlight")
                || id.contains("sea_lantern") || id.contains("end_rod")
                || id.contains("campfire") || "light".equals(id);
    }

    private boolean bit(int i) {
        return (mismatchBits[i >>> 6] & (1L << (i & 63))) != 0;
    }

    private void setMismatch(int i, boolean bad) {
        if (bad) mismatchBits[i >>> 6] |= 1L << (i & 63);
        else mismatchBits[i >>> 6] &= ~(1L << (i & 63));
    }
}
