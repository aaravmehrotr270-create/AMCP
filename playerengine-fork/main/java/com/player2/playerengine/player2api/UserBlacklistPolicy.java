package com.player2.playerengine.player2api;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.player.Player;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.Nullable;

public final class UserBlacklistPolicy {
   private static final Logger LOGGER = LogManager.getLogger();

   private UserBlacklistPolicy() {
   }

   public static boolean isBlocked(MinecraftServer server, @Nullable String initiatorUsername, AgentConversationData target) {
      if (server != null && initiatorUsername != null && !initiatorUsername.isBlank() && target != null) {
         Player botOwner = target.getMod().getOwner();
         if (botOwner == null) {
            return false;
         } else {
            UUID ownerUuid = botOwner.getUUID();
            Player2NpcOwnerSettingsReader.ListMode mode = Player2NpcOwnerSettingsReader.userListMode(server, ownerUuid);
            String initiator = initiatorUsername.trim();
            UUID initiatorUuid = Player2NpcInitiatorUuidResolve.resolve(server, initiator);
            if (mode == Player2NpcOwnerSettingsReader.ListMode.BLACKLIST) {
               Path path = Player2NpcPersistencePaths.userBlacklistFile(server, ownerUuid);
               return !Files.isRegularFile(path) ? false : userEntriesMatchInitiator(path, initiator, initiatorUuid);
            } else if (initiatorIsOwner(botOwner, initiator, initiatorUuid)) {
               return false;
            } else {
               Path path = Player2NpcPersistencePaths.userWhitelistFile(server, ownerUuid);
               return !Files.isRegularFile(path) ? true : !userEntriesMatchInitiator(path, initiator, initiatorUuid);
            }
         }
      } else {
         return false;
      }
   }

   private static boolean initiatorIsOwner(Player botOwner, String initiator, @Nullable UUID initiatorUuid) {
      if (initiatorUuid != null && initiatorUuid.equals(botOwner.getUUID())) {
         return true;
      } else {
         String ownerName = botOwner.getGameProfile().getName();
         return ownerName != null && ownerName.equalsIgnoreCase(initiator.trim());
      }
   }

   private static boolean userEntriesMatchInitiator(Path path, String initiator, @Nullable UUID initiatorUuid) {
      try {
         String raw = Files.readString(path, StandardCharsets.UTF_8);
         JsonObject root = JsonParser.parseString(raw).getAsJsonObject();
         JsonArray arr = root.getAsJsonArray("entries");
         if (arr == null) {
            return false;
         } else {
            for (int i = 0; i < arr.size(); i++) {
               JsonObject o = arr.get(i).getAsJsonObject();
               String tu = o.has("targetUsername") ? o.get("targetUsername").getAsString() : null;
               if (tu != null && !tu.isBlank()) {
                  String tUuidStr = o.has("targetUuid") && !o.get("targetUuid").isJsonNull() ? o.get("targetUuid").getAsString() : null;
                  if (initiator.equalsIgnoreCase(tu.trim())) {
                     return true;
                  }

                  if (initiatorUuid != null && tUuidStr != null && !tUuidStr.isBlank()) {
                     try {
                        if (initiatorUuid.equals(UUID.fromString(tUuidStr.trim()))) {
                           return true;
                        }
                     } catch (IllegalArgumentException var11) {
                     }
                  }
               }
            }

            return false;
         }
      } catch (Exception var12) {
         LOGGER.warn("Failed reading user list at {}", path, var12);
         return false;
      }
   }
}
