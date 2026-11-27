package com.player2.playerengine.tasks.crafting.resolver;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.WeakHashMap;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;

public class IngredientInspectorImpl implements IngredientInspector {
   private static final Map<Ingredient, Set<Item>> ACCEPTED_CACHE = new WeakHashMap<>();

   @Override
   public IngredientInspector.SlotKind classify(Ingredient slot) {
      if (slot != null && !slot.isEmpty()) {
         int distinct = this.acceptedItems(slot).size();
         if (distinct == 0) {
            return IngredientInspector.SlotKind.CUSTOM;
         } else {
            return distinct > 1 ? IngredientInspector.SlotKind.AGNOSTIC : IngredientInspector.SlotKind.LOCKED;
         }
      } else {
         return IngredientInspector.SlotKind.CUSTOM;
      }
   }

   @Override
   public Optional<TagKey<Item>> tagOf(Ingredient slot) {
      return Optional.empty();
   }

   @Override
   public Set<Item> acceptedItems(Ingredient slot) {
      if (slot == null) {
         return Set.of();
      }
      synchronized (ACCEPTED_CACHE) {
         Set<Item> cached = ACCEPTED_CACHE.get(slot);
         if (cached != null) {
            return cached;
         }
      }
      Set<Item> items = new LinkedHashSet<>();
      for (ItemStack stack : slot.getItems()) {
         if (stack != null && !stack.isEmpty() && stack.getItem() != Items.BARRIER) {
            items.add(stack.getItem());
         }
      }
      Set<Item> immutable = items.isEmpty() ? Set.of() : Collections.unmodifiableSet(items);
      synchronized (ACCEPTED_CACHE) {
         ACCEPTED_CACHE.put(slot, immutable);
      }
      return immutable;
   }
}
