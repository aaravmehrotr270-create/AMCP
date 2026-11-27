package io.github.amcp.build;

import com.player2.playerengine.automaton.api.schematic.IStaticSchematic;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.AbstractFurnaceBlock;
import net.minecraft.world.level.block.BarrelBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.EnderChestBlock;
import net.minecraft.world.level.block.LecternBlock;
import net.minecraft.world.level.block.LoomBlock;
import net.minecraft.world.level.block.StonecutterBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.Property;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Stateless block/state matching rules, dirt/grass & stripped-log equivalences,
 * transient property filtering, and natural-terrain predicates for schematic verification.
 */
final class BlockStateMatcher {
    private BlockStateMatcher() {
    }

    static Block unstrippedBlockCounterpart(Block desiredBlock) {
        if (desiredBlock == null) return null;
        ResourceLocation key = BuiltInRegistries.BLOCK.getKey(desiredBlock);
        if (key != null && key.getPath().startsWith("stripped_")) {
            ResourceLocation unstrippedKey = ResourceLocation.fromNamespaceAndPath(
                    key.getNamespace(), key.getPath().substring("stripped_".length()));
            return BuiltInRegistries.BLOCK.getOptional(unstrippedKey)
                    .filter(b -> b != Blocks.AIR)
                    .orElse(null);
        }
        return null;
    }

    static String unstrippedItemCounterpart(String itemId) {
        if (itemId == null || itemId.isBlank()) return null;
        String clean = itemId.contains(":") ? itemId : "minecraft:" + itemId;
        ResourceLocation key = ResourceLocation.tryParse(clean);
        if (key == null || !key.getPath().startsWith("stripped_")) return null;
        ResourceLocation unstrippedKey = ResourceLocation.fromNamespaceAndPath(
                key.getNamespace(), key.getPath().substring("stripped_".length()));
        return BuiltInRegistries.ITEM.getOptional(unstrippedKey)
                .filter(item -> item != Items.AIR)
                .map(item -> BuiltInRegistries.ITEM.getKey(item).toString())
                .orElse(null);
    }

    static boolean requiresAxeForStripping(IStaticSchematic schematic) {
        if (schematic == null) return false;
        for (int y = 0; y < schematic.heightY(); y++) {
            for (int z = 0; z < schematic.lengthZ(); z++) {
                for (int x = 0; x < schematic.widthX(); x++) {
                    BlockState state = schematic.getDirect(x, y, z);
                    if (isIgnoredSchematicDecoration(state)) continue;
                    if (unstrippedBlockCounterpart(state.getBlock()) != null) return true;
                }
            }
        }
        return false;
    }

    static boolean isIgnoredSchematicDecoration(BlockState state) {
        if (state == null || state.isAir()) return true;
        Block block = state.getBlock();
        if (state.is(Blocks.SHORT_GRASS) || state.is(Blocks.TALL_GRASS)
                || state.is(Blocks.FERN) || state.is(Blocks.LARGE_FERN)
                || state.is(Blocks.SEAGRASS) || state.is(Blocks.TALL_SEAGRASS)
                || state.is(Blocks.KELP) || state.is(Blocks.KELP_PLANT)
                || state.is(Blocks.WATER) || state.is(Blocks.LAVA)
                || state.is(Blocks.FIRE) || state.is(Blocks.SOUL_FIRE)
                || state.is(Blocks.BUBBLE_COLUMN)
                || state.is(Blocks.SUGAR_CANE)
                || state.is(Blocks.CACTUS)
                || state.is(Blocks.BAMBOO)
                || state.is(Blocks.BAMBOO_SAPLING)
                || state.is(Blocks.SWEET_BERRY_BUSH)
                || state.is(Blocks.NETHER_WART)
                || state.is(Blocks.LILY_PAD)
                || state.is(Blocks.VINE)
                || state.is(Blocks.COCOA)
                || state.is(Blocks.MELON_STEM)
                || state.is(Blocks.PUMPKIN_STEM)
                || state.is(Blocks.ATTACHED_MELON_STEM)
                || state.is(Blocks.ATTACHED_PUMPKIN_STEM)
                || block instanceof CropBlock) {
            return true;
        }
        return block.asItem() == Items.AIR;
    }

    static boolean requiresExactHorizontalFacing(BlockState state) {
        if (state == null || !state.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) return false;
        Block block = state.getBlock();
        return block instanceof ChestBlock
                || block instanceof EnderChestBlock
                || block instanceof BarrelBlock
                || block instanceof AbstractFurnaceBlock
                || block instanceof StonecutterBlock
                || block instanceof LoomBlock
                || block instanceof LecternBlock;
    }

    static boolean isStructuralSchematicCell(BlockState state) {
        return !isIgnoredSchematicDecoration(state) && !BuildVerifier.isLight(state);
    }

    static boolean isTransientOrNeighborProperty(Property<?> prop) {
        return prop == BlockStateProperties.WATERLOGGED
                || prop == BlockStateProperties.OPEN
                || prop == BlockStateProperties.POWERED
                || prop == BlockStateProperties.TRIGGERED
                || prop == BlockStateProperties.LIT
                || prop == BlockStateProperties.PERSISTENT
                || prop == BlockStateProperties.DISTANCE
                || prop == BlockStateProperties.SNOWY
                || prop == BlockStateProperties.OCCUPIED
                || prop == BlockStateProperties.IN_WALL
                || prop == BlockStateProperties.STAIRS_SHAPE
                || prop == BlockStateProperties.CHEST_TYPE
                || prop == BlockStateProperties.NORTH
                || prop == BlockStateProperties.EAST
                || prop == BlockStateProperties.SOUTH
                || prop == BlockStateProperties.WEST
                || prop == BlockStateProperties.UP
                || prop == BlockStateProperties.NORTH_WALL
                || prop == BlockStateProperties.EAST_WALL
                || prop == BlockStateProperties.SOUTH_WALL
                || prop == BlockStateProperties.WEST_WALL;
    }

    static boolean statesMatch(BlockState current, BlockState desired) {
        if (desired == null || isIgnoredSchematicDecoration(desired)) {
            return current == null || current.isAir();
        }
        if (current == null) return false;
        if (isDirtOrGrass(current.getBlock()) && isDirtOrGrass(desired.getBlock())) return true;
        if (current.getBlock() != desired.getBlock()) return false;
        for (Property<?> prop : desired.getProperties()) {
            if (isTransientOrNeighborProperty(prop)) continue;
            if (current.hasProperty(prop) && !Objects.equals(current.getValue(prop), desired.getValue(prop))) {
                return false;
            }
        }
        return true;
    }

    static boolean isDirtOrGrass(Block block) {
        return block == Blocks.DIRT
                || block == Blocks.GRASS_BLOCK
                || block == Blocks.FARMLAND
                || block == Blocks.DIRT_PATH;
    }

    static boolean isDirtOrGrassId(String itemId) {
        if (itemId == null || itemId.isBlank()) return false;
        String clean = itemId.contains(":") ? itemId : "minecraft:" + itemId;
        return "minecraft:dirt".equals(clean)
                || "minecraft:grass_block".equals(clean)
                || "minecraft:farmland".equals(clean)
                || "minecraft:dirt_path".equals(clean);
    }

    static List<String> dirtEquivalentsFor(String itemId) {
        String clean = itemId.contains(":") ? itemId : "minecraft:" + itemId;
        List<String> alts = new ArrayList<>(3);
        for (String candidate : List.of("minecraft:dirt", "minecraft:grass_block",
                "minecraft:farmland", "minecraft:dirt_path")) {
            if (!candidate.equals(clean)) alts.add(candidate);
        }
        return alts;
    }

    static boolean isNatural(BlockState state) {
        if (state.isAir()) return true;
        if (state.is(Blocks.WATER) || state.is(Blocks.LAVA)) return true;
        if (state.is(Blocks.GRAVEL) || state.is(Blocks.CLAY)
                || state.is(Blocks.SANDSTONE) || state.is(Blocks.RED_SANDSTONE)) {
            return true;
        }
        return state.is(BlockTags.DIRT)
                || state.is(BlockTags.BASE_STONE_OVERWORLD)
                || state.is(BlockTags.LEAVES)
                || state.is(BlockTags.SAND)
                || state.is(BlockTags.SNOW)
                || state.is(BlockTags.LOGS)
                || state.is(BlockTags.FLOWERS)
                || state.is(BlockTags.REPLACEABLE);
    }
}
