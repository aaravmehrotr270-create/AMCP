package com.player2.playerengine.automaton.utils.schematic.format.defaults;

import com.player2.playerengine.PlayerEngine;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;

import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Shared palette decoding for Sponge/Litematica/vanilla structure NBT. */
final class SchematicPalette {
    private static final Pattern REGEX = Pattern.compile(
            "(?<location>(\\w+:)?\\w+)(\\[(?<properties>(\\w+=\\w+,?)+)])?");

    private SchematicPalette() {
    }

    static BlockState fromString(String value) {
        Matcher matcher = REGEX.matcher(value);
        if (!matcher.matches()) {
            throw new IllegalArgumentException("UNKNOWN_BLOCK: " + value);
        }
        Map<String, String> properties = new HashMap<>();
        String raw = matcher.group("properties");
        if (raw != null) {
            for (String pair : raw.split(",")) {
                String[] split = pair.split("=", 2);
                properties.put(split[0], split[1]);
            }
        }
        return fromNameAndProperties(matcher.group("location"), properties);
    }

    static BlockState fromNbt(CompoundTag entry) {
        String name = entry.getString("Name");
        CompoundTag propertiesTag = entry.getCompound("Properties");
        Map<String, String> properties = new HashMap<>();
        for (String key : propertiesTag.getAllKeys()) {
            properties.put(key, propertiesTag.getString(key));
        }
        return fromNameAndProperties(name, properties);
    }

    private static BlockState fromNameAndProperties(String name, Map<String, String> properties) {
        String normalized = normalizeBlockName(name);
        ResourceLocation id = ResourceLocation.tryParse(normalized.contains(":") ? normalized : "minecraft:" + normalized);
        if (id == null) {
            throw new IllegalArgumentException("UNKNOWN_BLOCK: " + name);
        }
        Block block = BuiltInRegistries.BLOCK.get(id);
        if (block == Blocks.AIR && !"minecraft:air".equals(id.toString())) {
            throw new IllegalArgumentException("UNKNOWN_BLOCK: " + name);
        }
        BlockState state = block.defaultBlockState();
        for (Map.Entry<String, String> entry : properties.entrySet()) {
            Property<?> property = block.getStateDefinition().getProperty(entry.getKey());
            if (property == null) {
                PlayerEngine.LOGGER.debug("[schematic] ignoring unknown property {} on {}", entry.getKey(), normalized);
                continue;
            }
            state = setValue(state, property, entry.getValue(), normalized);
        }
        return state;
    }

    private static String normalizeBlockName(String raw) {
        if (raw == null) return "minecraft:air";
        String id = raw.contains(":") ? raw : "minecraft:" + raw;
        return switch (id) {
            case "minecraft:grass" -> "minecraft:short_grass";
            case "minecraft:grass_path" -> "minecraft:dirt_path";
            case "minecraft:cave_air", "minecraft:void_air",
                 "minecraft:structure_void", "minecraft:light",
                 "minecraft:barrier" -> "minecraft:air";
            default -> id;
        };
    }

    private static <T extends Comparable<T>> BlockState setValue(BlockState state, Property<T> property,
                                                                 String value, String blockName) {
        return property.getValue(value)
                .map(parsed -> state.setValue(property, parsed))
                .orElseGet(() -> {
                    PlayerEngine.LOGGER.debug("[schematic] ignoring invalid property {}={} on {}",
                            property.getName(), value, blockName);
                    return state;
                });
    }
}
