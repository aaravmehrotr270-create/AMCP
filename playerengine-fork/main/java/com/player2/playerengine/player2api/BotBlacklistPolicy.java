package com.player2.playerengine.player2api;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.player.Player;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.Nullable;

public final class BotBlacklistPolicy {
   private static final Logger LOGGER = LogManager.getLogger();

   private BotBlacklistPolicy() {
   }

   public static boolean isBlocked(MinecraftServer server, @Nullable String initiatorUsername, AgentConversationData target) {
      if (server != null && initiatorUsername != null && !initiatorUsername.isBlank() && target != null) {
         String initiatorTrim = initiatorUsername.trim();
         UUID initiatorUuid = Player2NpcInitiatorUuidResolve.resolve(server, initiatorTrim);
         Player2NpcOwnerSettingsReader.ListMode botMode = initiatorUuid != null
            ? Player2NpcOwnerSettingsReader.botListMode(server, initiatorUuid)
            : Player2NpcOwnerSettingsReader.ListMode.BLACKLIST;
         if (botMode == Player2NpcOwnerSettingsReader.ListMode.BLACKLIST) {
            return initiatorUuid == null ? false : blacklistFileBlocks(server, initiatorUuid, target);
         } else if (initiatorOwnsTarget(initiatorTrim, initiatorUuid, target)) {
            return false;
         } else if (initiatorUuid == null) {
            return true;
         } else {
            Path whitePath = Player2NpcPersistencePaths.botWhitelistFile(server, initiatorUuid);
            if (!Files.isRegularFile(whitePath)) {
               return true;
            } else {
               try {
                  String raw = Files.readString(whitePath, StandardCharsets.UTF_8);
                  JsonObject root = JsonParser.parseString(raw).getAsJsonObject();
                  JsonArray arr = root.getAsJsonArray("entries");
                  return arr != null && arr.size() != 0 ? !botEntriesMatchTarget(arr, target) : true;
               } catch (Exception var10) {
                  LOGGER.warn("Failed reading bot whitelist at {}", whitePath, var10);
                  return true;
               }
            }
         }
      } else {
         return false;
      }
   }

   private static boolean initiatorOwnsTarget(String initiatorTrim, @Nullable UUID initiatorUuid, AgentConversationData target) {
      Player botOwner = target.getMod().getOwner();
      if (botOwner == null) {
         return false;
      } else if (initiatorUuid != null && initiatorUuid.equals(botOwner.getUUID())) {
         return true;
      } else {
         String ownerName = botOwner.getGameProfile().getName();
         return ownerName != null && ownerName.equalsIgnoreCase(initiatorTrim);
      }
   }

   private static boolean blacklistFileBlocks(MinecraftServer server, UUID initiatorUuid, AgentConversationData target) {
      Path path = Player2NpcPersistencePaths.botBlacklistFile(server, initiatorUuid);
      if (!Files.isRegularFile(path)) {
         return false;
      } else {
         try {
            String raw = Files.readString(path, StandardCharsets.UTF_8);
            JsonObject root = JsonParser.parseString(raw).getAsJsonObject();
            JsonArray arr = root.getAsJsonArray("entries");
            return botEntriesMatchTarget(arr, target);
         } catch (Exception var7) {
            LOGGER.warn("Failed reading bot blacklist at {}", path, var7);
            return false;
         }
      }
   }

   private static boolean botEntriesMatchTarget(@Nullable JsonArray arr, AgentConversationData target) {
      if (arr == null) {
         return false;
      } else {
         Player botOwner = target.getMod().getOwner();
         if (botOwner == null) {
            return false;
         } else {
            String botOwnerName = target.getMod().getOwnerUsername();
            UUID botOwnerUuid = botOwner.getUUID();
            Character ch = target.getCharacter();
            if (ch == null) {
               return false;
            } else {
               for (int i = 0; i < arr.size(); i++) {
                  JsonObject o = arr.get(i).getAsJsonObject();
                  String tu = o.has("targetUsername") ? o.get("targetUsername").getAsString() : null;
                  if (tu != null && !tu.isBlank()) {
                     String tUuidStr = o.has("targetUuid") && !o.get("targetUuid").isJsonNull() ? o.get("targetUuid").getAsString() : null;
                     boolean allBots = o.has("allBots") && o.get("allBots").getAsBoolean();
                     String cid = o.has("characterId") && !o.get("characterId").isJsonNull() ? o.get("characterId").getAsString() : null;
                     String cname = o.has("characterName") && !o.get("characterName").isJsonNull() ? o.get("characterName").getAsString() : null;
                     if (ownerMatchesEntry(botOwnerName, botOwnerUuid, tu, tUuidStr)) {
                        if (allBots) {
                           return true;
                        }

                        if (cid != null && ch.id() != null && cid.equalsIgnoreCase(ch.id())) {
                           return true;
                        }

                        if (cname != null) {
                           if (ch.name() != null && ch.name().equalsIgnoreCase(cname)) {
                              return true;
                           }

                           if (ch.shortName() != null && ch.shortName().equalsIgnoreCase(cname)) {
                              return true;
                           }
                        }
                     }
                  }
               }

               return false;
            }
         }
      }
   }

   private static boolean ownerMatchesEntry(String botOwnerName, UUID botOwnerUuid, String entryUsername, @Nullable String entryUuidStr) {
      if (botOwnerName != null && botOwnerName.equalsIgnoreCase(entryUsername.trim())) {
         return true;
      } else if (entryUuidStr != null && !entryUuidStr.isBlank()) {
         try {
            UUID entryUuid = UUID.fromString(entryUuidStr.trim());
            return Objects.equals(botOwnerUuid, entryUuid);
         } catch (IllegalArgumentException var5) {
            return false;
         }
      } else {
         return false;
      }
   }
}
