package com.player2.playerengine.automaton.utils.schematic.format;

import com.player2.playerengine.automaton.api.schematic.IStaticSchematic;
import com.player2.playerengine.automaton.api.schematic.format.ISchematicFormat;
import com.player2.playerengine.automaton.utils.schematic.format.defaults.LitematicaSchematic;
import com.player2.playerengine.automaton.utils.schematic.format.defaults.MCEditSchematic;
import com.player2.playerengine.automaton.utils.schematic.format.defaults.SpongeSchematic;
import com.player2.playerengine.automaton.utils.schematic.format.defaults.SpongeSchematicV3;
import com.player2.playerengine.automaton.utils.schematic.format.defaults.VanillaStructureSchematic;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import org.apache.commons.io.FilenameUtils;

public enum DefaultSchematicFormats implements ISchematicFormat {
   MCEDIT("schematic") {
      @Override
      public IStaticSchematic parse(InputStream input) throws IOException {
         return new MCEditSchematic(NbtIo.readCompressed(input, NbtAccounter.unlimitedHeap()));
      }
   },
   SPONGE("schem") {
      @Override
      public IStaticSchematic parse(InputStream input) throws IOException {
         CompoundTag nbt = NbtIo.readCompressed(input, NbtAccounter.unlimitedHeap());
         int version = nbt.getCompound("Schematic").contains("Version")
                 ? nbt.getCompound("Schematic").getInt("Version")
                 : nbt.getInt("Version");
         switch (version) {
            case 1:
            case 2:
               return new SpongeSchematic(nbt);
            case 3:
               return new SpongeSchematicV3(nbt);
            default:
               throw new UnsupportedOperationException("Unsupported Version of a Sponge Schematic");
         }
      }
   },
   LITEMATIC("litematic") {
      @Override
      public IStaticSchematic parse(InputStream input) throws IOException {
         return new LitematicaSchematic(NbtIo.readCompressed(input, NbtAccounter.unlimitedHeap()));
      }
   },
   VANILLA("nbt") {
      @Override
      public IStaticSchematic parse(InputStream input) throws IOException {
         return new VanillaStructureSchematic(NbtIo.readCompressed(input, NbtAccounter.unlimitedHeap()));
      }
   };

   private final String extension;

   private DefaultSchematicFormats(String extension) {
      this.extension = extension;
   }

   @Override
   public boolean isFileType(File file) {
      return this.extension.equalsIgnoreCase(FilenameUtils.getExtension(file.getAbsolutePath()));
   }
}
