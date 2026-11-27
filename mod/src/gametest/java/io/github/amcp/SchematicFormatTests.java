package io.github.amcp;

import com.player2.playerengine.automaton.api.schematic.IStaticSchematic;
import com.player2.playerengine.automaton.utils.schematic.SchematicSystem;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.ByteArrayTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.LongArrayTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.nio.file.Files;
import java.nio.file.Path;

/** Phase 7a: synthetic fixtures for Sponge v3, litematic v7 and vanilla .nbt. */
@GameTestHolder(AMCP.MODID)
@PrefixGameTestTemplate(false)
public final class SchematicFormatTests {

    @GameTest(template = "empty", timeoutTicks = 40, batch = "amcp_schematic_sponge")
    public static void spongeV3ReadsPalette(GameTestHelper helper) throws Exception {
        CompoundTag root = new CompoundTag();
        CompoundTag schematic = new CompoundTag();
        schematic.putInt("Version", 3);
        schematic.putInt("Width", 2);
        schematic.putInt("Height", 1);
        schematic.putInt("Length", 1);
        CompoundTag blocks = new CompoundTag();
        CompoundTag palette = new CompoundTag();
        palette.putInt("minecraft:stone", 0);
        palette.putInt("minecraft:air", 1);
        blocks.put("Palette", palette);
        blocks.put("Data", new ByteArrayTag(new byte[]{0, 1}));
        schematic.put("Blocks", blocks);
        root.put("Schematic", schematic);

        IStaticSchematic parsed = parse(root, ".schem");
        helper.assertTrue(parsed.widthX() == 2 && parsed.heightY() == 1 && parsed.lengthZ() == 1,
                "sponge dimensions");
        helper.assertTrue(parsed.getDirect(0, 0, 0).getBlock() == Blocks.STONE, "sponge stone");
        helper.assertTrue(parsed.getDirect(1, 0, 0).getBlock() == Blocks.AIR, "sponge air");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 40, batch = "amcp_schematic_litematic")
    public static void litematicV7ReadsBitPackedStates(GameTestHelper helper) throws Exception {
        CompoundTag root = new CompoundTag();
        root.putInt("Version", 7);
        CompoundTag metadata = new CompoundTag();
        CompoundTag enclosing = new CompoundTag();
        enclosing.putInt("x", 2);
        enclosing.putInt("y", 1);
        enclosing.putInt("z", 1);
        metadata.put("EnclosingSize", enclosing);
        root.put("Metadata", metadata);

        CompoundTag position = new CompoundTag();
        position.putInt("x", 0);
        position.putInt("y", 0);
        position.putInt("z", 0);
        CompoundTag size = new CompoundTag();
        size.putInt("x", 2);
        size.putInt("y", 1);
        size.putInt("z", 1);
        ListTag palette = new ListTag();
        palette.add(entry("minecraft:stone"));
        palette.add(entry("minecraft:air"));
        CompoundTag region = new CompoundTag();
        region.put("Position", position);
        region.put("Size", size);
        region.put("BlockStatePalette", palette);
        region.put("BlockStates", new LongArrayTag(new long[]{4L})); // indices 0,1 packed at 2 bits
        CompoundTag regions = new CompoundTag();
        regions.put("main", region);
        root.put("Regions", regions);

        IStaticSchematic parsed = parse(root, ".litematic");
        helper.assertTrue(parsed.widthX() == 2, "litematic width");
        helper.assertTrue(parsed.getDirect(0, 0, 0).getBlock() == Blocks.STONE, "litematic stone");
        helper.assertTrue(parsed.getDirect(1, 0, 0).getBlock() == Blocks.AIR, "litematic air");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 40, batch = "amcp_schematic_vanilla")
    public static void vanillaStructureReadsPalette(GameTestHelper helper) throws Exception {
        CompoundTag root = new CompoundTag();
        root.put("size", new ListTag());
        ListTag size = (ListTag) root.get("size");
        size.add(net.minecraft.nbt.IntTag.valueOf(2));
        size.add(net.minecraft.nbt.IntTag.valueOf(1));
        size.add(net.minecraft.nbt.IntTag.valueOf(1));
        ListTag palette = new ListTag();
        palette.add(entry("minecraft:stone"));
        palette.add(entry("minecraft:air"));
        root.put("palette", palette);

        CompoundTag block = new CompoundTag();
        ListTag pos = new ListTag();
        pos.add(net.minecraft.nbt.IntTag.valueOf(0));
        pos.add(net.minecraft.nbt.IntTag.valueOf(0));
        pos.add(net.minecraft.nbt.IntTag.valueOf(0));
        block.put("pos", pos);
        block.putInt("state", 0);
        ListTag blocks = new ListTag();
        blocks.add(block);
        root.put("blocks", blocks);

        IStaticSchematic parsed = parse(root, ".nbt");
        helper.assertTrue(parsed.widthX() == 2, "vanilla width");
        helper.assertTrue(parsed.getDirect(0, 0, 0).getBlock() == Blocks.STONE, "vanilla stone");
        helper.assertTrue(parsed.getDirect(1, 0, 0).getBlock() == Blocks.AIR, "vanilla air");
        helper.succeed();
    }

    private static CompoundTag entry(String name) {
        CompoundTag tag = new CompoundTag();
        tag.putString("Name", name);
        return tag;
    }

    private static IStaticSchematic parse(CompoundTag root, String suffix) throws Exception {
        Path file = Files.createTempFile("amcp-schematic-", suffix);
        NbtIo.writeCompressed(root, file);
        try (var in = Files.newInputStream(file)) {
            var format = SchematicSystem.INSTANCE.getByFile(file.toFile()).orElseThrow();
            return format.parse(in);
        } finally {
            Files.deleteIfExists(file);
        }
    }
}
