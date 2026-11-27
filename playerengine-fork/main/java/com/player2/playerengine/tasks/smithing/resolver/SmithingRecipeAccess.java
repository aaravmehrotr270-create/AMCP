package com.player2.playerengine.tasks.smithing.resolver;

import java.util.List;
import java.util.Optional;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeManager;

public interface SmithingRecipeAccess {
   Optional<SmithingRecipeAccess.SmithingResolution> resolve(RecipeManager var1, Item var2, RegistryAccess var3);

   public static record SmithingResolution(ItemStack output, List<Item> template, List<Item> base, List<Item> addition) {
   }
}
