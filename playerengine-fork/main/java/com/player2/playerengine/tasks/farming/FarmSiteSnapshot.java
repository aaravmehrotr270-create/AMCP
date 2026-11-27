package com.player2.playerengine.tasks.farming;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Map.Entry;
import net.minecraft.core.BlockPos;

public final class FarmSiteSnapshot {
   private final BlockPos center;
   private final boolean explicit;
   private final FarmSiteWorldView.WorldObservation worldObservation;
   private final Map<BlockPos, FarmSiteWorldView.CellObservation> observations;
   private final String fingerprint;

   public FarmSiteSnapshot(
      BlockPos center, boolean explicit, FarmSiteWorldView.WorldObservation worldObservation, Map<BlockPos, FarmSiteWorldView.CellObservation> observations
   ) {
      this.center = Objects.requireNonNull(center, "center").immutable();
      this.explicit = explicit;
      this.worldObservation = Objects.requireNonNull(worldObservation, "worldObservation");
      Objects.requireNonNull(observations, "observations");
      LinkedHashMap<BlockPos, FarmSiteWorldView.CellObservation> copy = new LinkedHashMap<>();

      for (Entry<BlockPos, FarmSiteWorldView.CellObservation> entry : observations.entrySet()) {
         copy.put(Objects.requireNonNull(entry.getKey(), "observation position").immutable(), Objects.requireNonNull(entry.getValue(), "cell observation"));
      }

      List<BlockPos> expectedOrder = FarmPlotGeometry.scanEnvelope(this.center);
      if (copy.size() == expectedOrder.size() && new ArrayList<>(copy.keySet()).equals(expectedOrder)) {
         this.observations = Collections.unmodifiableMap(copy);
         this.fingerprint = fingerprint(this.center, explicit, worldObservation, copy);
      } else {
         throw new IllegalArgumentException("snapshot must contain the complete ordered scan envelope");
      }
   }

   public BlockPos center() {
      return this.center;
   }

   public boolean explicit() {
      return this.explicit;
   }

   public FarmSiteWorldView.WorldObservation worldObservation() {
      return this.worldObservation;
   }

   public FarmSiteWorldView.CellObservation observation(BlockPos position) {
      return this.observations.get(position);
   }

   public List<BlockPos> positions() {
      return List.copyOf(this.observations.keySet());
   }

   public Map<BlockPos, FarmSiteWorldView.CellObservation> observations() {
      return this.observations;
   }

   public String fingerprint() {
      return this.fingerprint;
   }

   public boolean sameFacts(FarmSiteSnapshot other) {
      return other != null
         && this.center.equals(other.center)
         && this.explicit == other.explicit
         && this.worldObservation.equals(other.worldObservation)
         && this.observations.equals(other.observations);
   }

   private static String fingerprint(
      BlockPos center, boolean explicit, FarmSiteWorldView.WorldObservation world, LinkedHashMap<BlockPos, FarmSiteWorldView.CellObservation> observations
   ) {
      try {
         MessageDigest digest = MessageDigest.getInstance("SHA-256");
         update(digest, center.getX() + "," + center.getY() + "," + center.getZ());
         update(digest, explicit ? "explicit" : "auto");
         update(digest, world.toString());

         for (Entry<BlockPos, FarmSiteWorldView.CellObservation> entry : observations.entrySet()) {
            BlockPos position = entry.getKey();
            FarmSiteWorldView.CellObservation facts = entry.getValue();
            update(digest, position.getX() + "," + position.getY() + "," + position.getZ());
            update(digest, facts.toString());
         }

         byte[] bytes = digest.digest();
         StringBuilder out = new StringBuilder(bytes.length * 2);

         for (byte value : bytes) {
            out.append(Character.forDigit(value >>> 4 & 15, 16));
            out.append(Character.forDigit(value & 15, 16));
         }

         return out.toString();
      } catch (NoSuchAlgorithmException var11) {
         throw new IllegalStateException("SHA-256 is unavailable", var11);
      }
   }

   private static void update(MessageDigest digest, String value) {
      digest.update(value.getBytes(StandardCharsets.UTF_8));
      digest.update((byte)0);
   }
}
