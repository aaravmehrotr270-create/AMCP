package io.github.amcp.build;

import com.player2.playerengine.automaton.api.schematic.IStaticSchematic;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Finds high schematic blocks that no 4.5-block standing position can reach
 * and proposes the minimal adjacent throwaway cells. Placement is performed by
 * BuilderProcess/ScaffoldLedger; this class only plans.
 *
 * Implements Section 12.5:
 * - Finds minimal set of scaffold cells making unreachable schematic blocks reachable.
 * - Reach = stand cell with solid floor within 4.5 blocks and clear line to target face.
 * - Prefers scaffolding on/adjacent to schematic surface.
 * - Prefers cheap disposable materials (dirt, cobble, scaffolding).
 * - Enforces bounding box limit (no more than 2 blocks outside bbox unless allowOverhang).
 */
public final class ScaffoldPlanner {
    public static final double REACH_DISTANCE = 4.5;
    private static final double REACH_SQ = REACH_DISTANCE * REACH_DISTANCE;
    private static final double EYE_HEIGHT = 1.62;

    public record Options(boolean allowOverhang, Item material) {
        public static final Options DEFAULT = new Options(false, Items.DIRT);
    }

    private ScaffoldPlanner() {
    }

    public static ScaffoldPlan plan(ServerPlayer bot, IStaticSchematic schematic,
                                    BlockPos origin, ServerLevel level) {
        return plan(bot, schematic, origin, level, Options.DEFAULT);
    }

    public static ScaffoldPlan plan(ServerPlayer bot, IStaticSchematic schematic,
                                    BlockPos origin, ServerLevel level, Options options) {
        if (schematic == null || origin == null || level == null) {
            return new ScaffoldPlan(List.of());
        }

        // 1. Identify all non-air blocks in schematic
        List<BlockPos> targets = new ArrayList<>();
        for (int y = 0; y < schematic.heightY(); y++) {
            for (int z = 0; z < schematic.lengthZ(); z++) {
                for (int x = 0; x < schematic.widthX(); x++) {
                    var desired = schematic.getDirect(x, y, z);
                    if (desired != null && !desired.isAir()) {
                        targets.add(origin.offset(x, y, z).immutable());
                    }
                }
            }
        }

        // 2. Identify unreachable targets from existing ground
        Set<BlockPos> unreachable = new LinkedHashSet<>();
        for (BlockPos target : targets) {
            if (!reachableFromGround(bot, level, target, origin, schematic)) {
                unreachable.add(target);
            }
        }

        io.github.amcp.AMCP.LOG.info("[AMCP] ScaffoldPlanner: targets={} unreachable={}",
                targets.size(), unreachable.size());

        if (unreachable.isEmpty()) {
            return new ScaffoldPlan(List.of());
        }

        // 3. A floating pillar is not climbable: Baritone ascends one block at a
        // time, so the scaffold must be a face-connected stair that starts on the
        // ground. Plan one ramp on each face, rising to the highest unreachable
        // target. The top step is a stand at that level and the lower steps give
        // the engine the in-between stand levels its GoalAdjacent rules require.
        int topY = Integer.MIN_VALUE;
        for (BlockPos target : unreachable) {
            topY = Math.max(topY, target.getY());
        }
        int baseY = findGroundY(level, origin.getX(), origin.getZ(), origin.getY() - 2, origin.getY() + 3);
        if (baseY == Integer.MIN_VALUE) baseY = origin.getY() - 1;
        int steps = topY - baseY - 2;

        List<BlockPos> selectedCells = new ArrayList<>();
        Set<BlockPos> seen = new HashSet<>();
        long currentTick = level.getGameTime();
        if (steps >= 0) {
            for (int side = 0; side < 4; side++) {
                List<BlockPos> ramp = planRamp(level, origin, schematic, side, baseY, steps);
                if (ramp == null) continue;
                for (BlockPos p : ramp) {
                    if (seen.add(p)) selectedCells.add(p);
                }
            }
        }

        io.github.amcp.AMCP.LOG.info("[AMCP] ScaffoldPlanner: topY={} baseY={} steps={} rampCells={}",
                topY, baseY, steps, selectedCells.size());

        // Sort bottom-up (Y ascending) so scaffold is built from foundation up
        List<BlockPos> sorted = new ArrayList<>(selectedCells);
        sorted.sort(Comparator.comparingInt(BlockPos::getY));

        List<ScaffoldCell> out = new ArrayList<>();
        for (BlockPos p : sorted) {
            out.add(new ScaffoldCell(p, currentTick));
        }
        return new ScaffoldPlan(out);
    }

    /** Cheap, disposable, common non-falling blocks matching Baritone's throwaway allowlist. */
    private static final List<Item> DISPOSABLE = List.of(
            Items.DIRT, Items.COBBLESTONE, Items.COBBLED_DEEPSLATE,
            Items.STONE, Items.SCAFFOLDING, Items.NETHERRACK,
            Items.SANDSTONE, Items.TUFF, Items.BASALT, Items.BLACKSTONE,
            Items.GRANITE, Items.DIORITE, Items.ANDESITE, Items.SOUL_SOIL);

    /** First disposable block the body actually carries, or null. */
    public static Item findDisposableBlock(ServerPlayer bot) {
        if (bot == null) return null;
        var inv = bot.getInventory();
        for (Item item : DISPOSABLE) {
            if (inv.countItem(item) > 0) return item;
        }
        return null;
    }

    /** Total disposable throwaway blocks currently carried in inventory. */
    public static int countDisposableBlocks(ServerPlayer bot) {
        if (bot == null) return 0;
        var inv = bot.getInventory();
        int total = 0;
        for (Item item : DISPOSABLE) {
            total += inv.countItem(item);
        }
        return total;
    }

    /** Full set of disposable throwaway item IDs so restock can preserve scaffolding stock. */
    public static Set<String> disposableItemIds() {
        Set<String> out = new java.util.LinkedHashSet<>();
        for (Item item : DISPOSABLE) {
            var key = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(item);
            if (key != null) out.add(key.toString());
        }
        return out;
    }

    public static boolean placeBlockReal(ServerPlayer bot, BlockPos pos, Item item) {
        return placeBlockReal(bot, pos, item, null);
    }

    public static boolean placeBlockReal(
            ServerPlayer bot, BlockPos pos, Item item,
            net.minecraft.world.level.block.state.BlockState desiredState) {
        if (bot == null || pos == null || item == null) return false;
        ServerLevel level = (ServerLevel) bot.level();
        if (!level.getBlockState(pos).canBeReplaced() && !level.getBlockState(pos).isAir()) {
            return false;
        }

        int slot = -1;
        for (int i = 0; i < bot.getInventory().getContainerSize(); i++) {
            ItemStack stack = bot.getInventory().getItem(i);
            if (!stack.isEmpty() && stack.is(item)) {
                slot = i;
                break;
            }
        }
        if (slot == -1) return false;

        ItemStack stack = bot.getInventory().getItem(slot);
        int prevSelected = bot.getInventory().selected;
        if (slot < 9) {
            bot.getInventory().selected = slot;
        }
        net.minecraft.world.level.block.state.BlockState stateToPlace = desiredState != null
                ? desiredState
                : net.minecraft.world.level.block.Block.byItem(item).defaultBlockState();
        boolean placed = com.player2.playerengine.automaton.api.entity.LivingEntityPlacementContext
                .placeExactBlock(bot, level, pos, stack, stateToPlace);
        if (stack.isEmpty()) {
            bot.getInventory().setItem(slot, ItemStack.EMPTY);
        }
        if (slot < 9) {
            bot.getInventory().selected = prevSelected;
        }
        return placed;
    }

    private static boolean reachableFromGround(ServerPlayer bot, ServerLevel level, BlockPos target,
                                               BlockPos origin, IStaticSchematic schematic) {
        for (int dx = -4; dx <= 4; dx++) {
            for (int dz = -4; dz <= 4; dz++) {
                if (dx * dx + dz * dz > 20) continue;
                int gx = target.getX() + dx;
                int gz = target.getZ() + dz;
                if (insideFootprint(gx, gz, origin, schematic)) continue;
                int groundY = findGroundY(level, gx, gz, origin.getY() - 2, origin.getY() + 2);
                if (groundY == Integer.MIN_VALUE) continue;

                int standY = groundY + 1;
                BlockPos standPos = new BlockPos(gx, standY, gz);
                if (!isCellPassable(level, standPos) || !isCellPassable(level, standPos.above())) {
                    continue;
                }

                Vec3 eye = new Vec3(gx + 0.5, standY + EYE_HEIGHT, gz + 0.5);
                if (canReachTarget(bot, level, eye, target, origin, schematic)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean insideFootprint(int x, int z, BlockPos origin, IStaticSchematic schematic) {
        return x >= origin.getX() && x < origin.getX() + schematic.widthX()
                && z >= origin.getZ() && z < origin.getZ() + schematic.lengthZ();
    }

    private static boolean canReachTarget(ServerPlayer bot, ServerLevel level, Vec3 eye, BlockPos target,
                                          BlockPos origin, IStaticSchematic schematic) {
        Vec3 center = Vec3.atCenterOf(target);
        if (eye.distanceToSqr(center) <= REACH_SQ && hasLineOfSight(bot, level, eye, center, target, origin, schematic)) {
            return true;
        }

        for (Direction dir : Direction.values()) {
            if (schematic != null && origin != null) {
                int tx = target.getX() - origin.getX();
                int ty = target.getY() - origin.getY();
                int tz = target.getZ() - origin.getZ();
                int nx = tx + dir.getStepX();
                int ny = ty + dir.getStepY();
                int nz = tz + dir.getStepZ();
                if (nx >= 0 && nx < schematic.widthX()
                        && ny >= 0 && ny < schematic.heightY()
                        && nz >= 0 && nz < schematic.lengthZ()) {
                    var neighbor = schematic.getDirect(nx, ny, nz);
                    if (neighbor != null && !neighbor.isAir() && neighbor.isSolid()) {
                        continue;
                    }
                }
            }

            Vec3 face = center.add(dir.getStepX() * 0.49, dir.getStepY() * 0.49, dir.getStepZ() * 0.49);
            if (eye.distanceToSqr(face) <= REACH_SQ && hasLineOfSight(bot, level, eye, face, target, origin, schematic)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasLineOfSight(ServerPlayer bot, ServerLevel level, Vec3 from, Vec3 to,
                                          BlockPos target, BlockPos origin, IStaticSchematic schematic) {
        var hit = level.clip(new ClipContext(from, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, bot));
        if (hit.getType() == HitResult.Type.BLOCK && !target.equals(hit.getBlockPos())) {
            return false;
        }

        if (schematic != null && origin != null) {
            double dx = to.x - from.x;
            double dy = to.y - from.y;
            double dz = to.z - from.z;
            double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
            int steps = (int) Math.ceil(dist * 4.0);
            for (int i = 1; i < steps; i++) {
                double t = (double) i / steps;
                int bx = (int) Math.floor(from.x + dx * t);
                int by = (int) Math.floor(from.y + dy * t);
                int bz = (int) Math.floor(from.z + dz * t);
                BlockPos bpos = new BlockPos(bx, by, bz);
                if (bpos.equals(target)) break;

                int sx = bx - origin.getX();
                int sy = by - origin.getY();
                int sz = bz - origin.getZ();
                if (sx >= 0 && sx < schematic.widthX()
                        && sy >= 0 && sy < schematic.heightY()
                        && sz >= 0 && sz < schematic.lengthZ()) {
                    var state = schematic.getDirect(sx, sy, sz);
                    if (state != null && !state.isAir() && state.isSolid()) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    /**
     * One face-connected stair ramp along a single face of the footprint.
     * Column j sits one block higher than column j-1 and is filled from the
     * ground up, so every new cell touches the previous one and the top surface
     * rises by exactly one block per column. Returns null when no flat,
     * unobstructed run of the required length exists on that face.
     */
    private static List<BlockPos> planRamp(ServerLevel level, BlockPos origin, IStaticSchematic schematic,
                                           int side, int baseY, int steps) {
        int width = schematic.widthX();
        int length = schematic.lengthZ();
        int faceLength = side < 2 ? length : width;
        int columns = Math.min(steps + 1, faceLength);
        if (columns <= 0) return null;

        // Prefer a centered run, then any other start on the face.
        int centered = Math.max(0, (faceLength - columns) / 2);
        List<Integer> starts = new ArrayList<>();
        starts.add(centered);
        for (int s = 0; s <= faceLength - columns; s++) {
            if (s != centered) starts.add(s);
        }

        for (int start : starts) {
            List<BlockPos> cells = new ArrayList<>();
            boolean ok = true;
            for (int j = 0; j < columns && ok; j++) {
                int along = start + j;
                int x;
                int z;
                int rx;
                int rz;
                if (side == 0) {
                    x = origin.getX() + width;
                    z = origin.getZ() + along;
                    rx = width - 1;
                    rz = along;
                } else if (side == 1) {
                    x = origin.getX() - 1;
                    z = origin.getZ() + along;
                    rx = 0;
                    rz = along;
                } else if (side == 2) {
                    x = origin.getX() + along;
                    z = origin.getZ() + length;
                    rx = along;
                    rz = length - 1;
                } else {
                    x = origin.getX() + along;
                    z = origin.getZ() - 1;
                    rx = along;
                    rz = 0;
                }

                // A ramp in front of the doorway walls the body in; the engine
                // then breaks its own build to get through. Skip those columns.
                if (blocksDoorway(schematic, rx, rz, side >= 2)) {
                    ok = false;
                    break;
                }

                int groundY = findGroundY(level, x, z, origin.getY() - 2, origin.getY() + 3);
                // A body on a slope loses a ramp to a one-block ground delta; the
                // step still has to be face-connected, so fill from the local
                // ground up to the height this column must reach.
                if (groundY == Integer.MIN_VALUE || Math.abs(groundY - baseY) > 1) {
                    ok = false;
                    break;
                }
                int topY = baseY + 1 + j;
                int startY = groundY + 1;
                for (int y = startY; y <= topY; y++) {
                    BlockPos p = new BlockPos(x, y, z);
                    if (!isCellPassable(level, p)) {
                        ok = false;
                        break;
                    }
                    cells.add(p.immutable());
                }
            }
            if (ok && !cells.isEmpty()) return cells;
        }
        return null;
    }

    /** True when this face column is a doorway opening in an otherwise solid wall. */
    private static boolean blocksDoorway(IStaticSchematic schematic, int rx, int rz, boolean alongX) {
        if (schematic.heightY() < 2) return false;
        var base = schematic.getDirect(rx, 0, rz);
        if (base == null || base.isAir() || !base.isSolid()) return false;
        var above = schematic.getDirect(rx, 1, rz);
        if (above == null) return false;
        if (above.getBlock() instanceof net.minecraft.world.level.block.DoorBlock) return true;
        if (!above.isAir()) return false;
        // An air cell in the second layer of a wall is a doorway only when the
        // wall continues beside it; a free-standing tower has no such neighbor.
        int nx = alongX ? rx + 1 : rx;
        int nz = alongX ? rz : rz + 1;
        var neighbor = schematic.getDirect(nx, 0, nz);
        if (neighbor != null && neighbor.isSolid()) return true;
        nx = alongX ? rx - 1 : rx;
        nz = alongX ? rz : rz - 1;
        neighbor = schematic.getDirect(nx, 0, nz);
        return neighbor != null && neighbor.isSolid();
    }

    /**
     * House schematic plus its scaffold cells, one block of air padding on X/Z.
     * Handing this to BuilderProcess makes the engine place and climb the ramp
     * with its normal placement/pathing instead of server-side clicks.
     */
    public static SimpleSchematic fold(IStaticSchematic base, List<ScaffoldCell> cells,
                                       net.minecraft.core.Vec3i origin,
                                       net.minecraft.world.level.block.state.BlockState fill) {
        int w = base.widthX();
        int h = base.heightY();
        int l = base.lengthZ();
        var air = net.minecraft.world.level.block.Blocks.AIR.defaultBlockState();
        var states = new net.minecraft.world.level.block.state.BlockState[w + 2][l + 2][h];
        for (int x = 0; x < w + 2; x++) {
            for (int z = 0; z < l + 2; z++) {
                for (int y = 0; y < h; y++) {
                    states[x][z][y] = air;
                }
            }
        }
        for (int x = 0; x < w; x++) {
            for (int z = 0; z < l; z++) {
                for (int y = 0; y < h; y++) {
                    var state = base.getDirect(x, y, z);
                    states[x + 1][z + 1][y] = state == null ? air : state;
                }
            }
        }
        for (ScaffoldCell cell : cells) {
            BlockPos p = cell.pos();
            states[p.getX() - (origin.getX() - 1)][p.getZ() - (origin.getZ() - 1)][p.getY() - origin.getY()] = fill;
        }
        return new SimpleSchematic(w + 2, h, l + 2, states);
    }

    private static int findGroundY(ServerLevel level, int x, int z, int minY, int maxY) {
        for (int y = maxY; y >= minY; y--) {
            BlockPos p = new BlockPos(x, y, z);
            var state = level.getBlockState(p);
            if (!state.isAir() && state.isSolid() && level.getBlockState(p.above()).isAir()) {
                return y;
            }
        }
        return Integer.MIN_VALUE;
    }

    private static boolean isCellPassable(ServerLevel level, BlockPos pos) {
        var state = level.getBlockState(pos);
        if (state.is(net.minecraft.world.level.block.Blocks.BARRIER)) return false;
        return state.isAir() || state.canBeReplaced();
    }
}
