package com.player2.playerengine.automaton.api.component;

import java.util.HashMap;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import net.minecraft.world.entity.LivingEntity;
import org.jetbrains.annotations.Nullable;

public class EntityComponentKey<C> {
   // UUID identifies a player, not a particular lifetime of its body. A respawn
   // must never inherit a component whose EntityContext still owns the corpse.
   private record Entry<C>(LivingEntity owner, C component) {}
   private final Map<UUID, Entry<C>> storage = new HashMap<>();
   private final Function<LivingEntity, C> factory;

   public EntityComponentKey(Function<LivingEntity, C> factory) {
      this.factory = factory;
   }

   @Nullable
   public C getNullable(Object object) {
      if (object instanceof LivingEntity provider) {
         Entry<C> entry = this.storage.get(provider.getUUID());
         return entry != null && entry.owner() == provider ? entry.component() : null;
      } else {
         return null;
      }
   }

   public final C get(Object object) {
      if (object instanceof LivingEntity provider) {
         Entry<C> entry = this.storage.get(provider.getUUID());
         if (entry == null || entry.owner() != provider) {
            C component = this.factory.apply(provider);
            entry = new Entry<>(provider, component);
            this.storage.put(provider.getUUID(), entry);
         }
         return entry.component();
      } else {
         throw new NoSuchElementException();
      }
   }

   public final Optional<C> maybeGet(@Nullable Object object) {
      return Optional.ofNullable(this.getNullable(object));
   }
}
