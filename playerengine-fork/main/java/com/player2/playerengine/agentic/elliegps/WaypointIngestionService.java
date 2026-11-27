package com.player2.playerengine.agentic.elliegps;

import com.player2.playerengine.PlayerEngine;
import com.player2.playerengine.PlayerEngineController;
import com.player2.playerengine.containeraccess.ContainerSnapshot;
import com.player2.playerengine.containeraccess.ItemCount;
import com.player2.playerengine.player2api.AiConversationFeedback;
import com.player2.playerengine.player2api.AiTaskClass;
import com.player2.playerengine.player2api.ConversationHistory;
import com.player2.playerengine.player2api.Player2APIService;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;

public final class WaypointIngestionService {
   private static final ExecutorService INGESTION_EXECUTOR = Executors.newSingleThreadExecutor(new ThreadFactory() {
      @Override
      public Thread newThread(Runnable r) {
         Thread t = new Thread(r, "elliegps-ingestion");
         t.setDaemon(true);
         return t;
      }
   });
   private static final int MAX_DESC_ITEMS = 5;

   private WaypointIngestionService() {
   }

   public static WaypointRecord ingest(PlayerEngineController mod, ContainerSnapshot snapshot, String originToken, WaypointRecord existingRecord) {
      String dimensionId = snapshot.dimensionId();
      BlockPos canonical = snapshot.canonicalPos();
      BlockPos secondary = snapshot.secondaryPos();
      String kindToken = snapshot.kind().token();
      int usedSlots = snapshot.totalSlots() - snapshot.emptySlots();
      int threshold = mod.getModSettings().getEllieGpsSnapshotSlotThreshold();
      boolean snapshotOmitted = usedSlots > threshold;
      List<String> keywords = WaypointItemCategorizer.categorize(snapshot.aggregate());
      InventoryWaypointData.Snapshot snapshotPayload = null;
      if (!snapshotOmitted) {
         snapshotPayload = new InventoryWaypointData.Snapshot(
            snapshot.totalSlots(), snapshot.emptySlots(), List.copyOf(snapshot.aggregate()), snapshot.gameTime()
         );
      }

      int[] secondaryArr = null;
      if (secondary != null) {
         secondaryArr = new int[]{secondary.getX(), secondary.getY(), secondary.getZ()};
      }

      InventoryWaypointData invData = new InventoryWaypointData(secondaryArr, kindToken, snapshotPayload);
      String deterministicDesc = buildDeterministicDescription(kindToken, canonical, snapshot.aggregate(), snapshot.emptySlots(), snapshotOmitted);
      WaypointRecord record = new WaypointRecord();
      record.id = WaypointRecord.idFor(dimensionId, canonical);
      record.type = "inventory";
      record.dimension = dimensionId;
      record.pos = new int[]{canonical.getX(), canonical.getY(), canonical.getZ()};
      record.description = deterministicDesc;
      record.keywords = keywords;
      record.origin = originToken != null ? originToken : "explicit_create";
      record.stale = false;
      record.data = invData;
      long now = snapshot.gameTime();
      record.createdGameTime = existingRecord != null && existingRecord.createdGameTime > 0L ? existingRecord.createdGameTime : now;
      record.updatedGameTime = now;
      record.inheritUnknownFieldsFrom(existingRecord);
      return record;
   }

   public static boolean schedulePolishAfterCommit(PlayerEngineController mod, WaypointRecord committedRecord) {
      return mod != null && committedRecord != null && mod.getModSettings().getEllieGpsUseModelDescription() && "inventory".equals(committedRecord.type)
         ? schedulePolish(mod, committedRecord, committedRecord.keywords != null ? committedRecord.keywords : List.of())
         : false;
   }

   private static String buildDeterministicDescription(String kindToken, BlockPos canonical, List<ItemCount> aggregate, int emptySlots, boolean snapshotOmitted) {
      StringBuilder sb = new StringBuilder();
      sb.append(kindToken.replace('_', ' '));
      sb.append(" at (");
      sb.append(canonical.getX()).append(',').append(canonical.getY()).append(',').append(canonical.getZ()).append(')');
      if (!aggregate.isEmpty()) {
         sb.append(": ");
         int shown = 0;

         for (ItemCount ic : aggregate) {
            if (shown >= 5) {
               sb.append(", ...");
               break;
            }

            if (shown > 0) {
               sb.append(", ");
            }

            String displayName = displayName(ic.registryId());
            sb.append(ic.count()).append(' ').append(displayName);
            shown++;
         }
      }

      if (emptySlots > 0) {
         sb.append(aggregate.isEmpty() ? ": " : ", ");
         sb.append(emptySlots).append(" empty slot").append(emptySlots == 1 ? "" : "s");
      }

      if (snapshotOmitted) {
         sb.append(" (keyword-only; snapshot threshold exceeded)");
      }

      return sb.toString();
   }

   private static String displayName(String registryId) {
      if (registryId == null) {
         return "";
      } else {
         int colon = registryId.indexOf(58);
         String path = colon >= 0 ? registryId.substring(colon + 1) : registryId;
         return path.replace('_', ' ');
      }
   }

   private static boolean schedulePolish(PlayerEngineController mod, WaypointRecord record, List<String> keywords) {
      MinecraftServer server = resolveServer(mod);
      if (server == null) {
         PlayerEngine.LOGGER.debug("EllieGPS ingestion: skipping description polish (server not available)");
         return false;
      } else {
         Player2APIService api = mod.getPlayer2APIService();
         if (api == null) {
            PlayerEngine.LOGGER.debug("EllieGPS ingestion: skipping description polish (API service not available)");
            return false;
         } else {
            String recordId = record.id;
            String deterministicDesc = record.description;
            long capturedUpdatedTime = record.updatedGameTime;
            List<String> kwSnapshot = List.copyOf(keywords);
            INGESTION_EXECUTOR.submit(
               () -> {
                  String polished = null;

                  try {
                     ConversationHistory history = new ConversationHistory(WaypointIngestionPrompt.systemPrompt());
                     history.addUserMessage(WaypointIngestionPrompt.userPrompt(deterministicDesc, kwSnapshot), api);
                     String reply = api.completeConversationToString(history, AiTaskClass.SUMMARIZATION);
                     polished = WaypointIngestionValidator.validate(reply);
                  } catch (IllegalArgumentException var11) {
                     PlayerEngine.LOGGER.warn("EllieGPS ingestion: description polish rejected for id={}: {}", recordId, var11.getMessage());
                  } catch (Exception var12) {
                     PlayerEngine.LOGGER
                        .warn(
                           "EllieGPS ingestion: description polish failed for id={}: {}",
                           recordId,
                           var12.getMessage() != null ? var12.getMessage() : var12.getClass().getSimpleName()
                        );
                  }

                  if (polished != null) {
                     String finalPolished = polished;
                     server.execute(
                        () -> {
                           EllieGPSStore store = EllieGPSStore.get();
                           if (store == null) {
                              PlayerEngine.LOGGER.debug("EllieGPS ingestion: polish for id={} arrived after world unload, discarding", recordId);
                           } else {
                              WaypointRecord current = null;

                              for (WaypointRecord r : store.all()) {
                                 if (recordId.equals(r.id)) {
                                    current = r;
                                    break;
                                 }
                              }

                              if (current != null
                                 && "inventory".equals(current.type)
                                 && current.updatedGameTime == capturedUpdatedTime
                                 && Objects.equals(current.description, deterministicDesc)) {
                                 WaypointRecord candidate = current.copy();
                                 candidate.description = finalPolished;
                                 WaypointMutationResult mutation = store.upsert(candidate);
                                 switch (mutation.status()) {
                                    case COMMITTED:
                                    case NO_CHANGE:
                                       PlayerEngine.LOGGER.debug("EllieGPS ingestion: applied polished description to id={}", recordId);
                                       break;
                                    case COMMITTED_INDEX_DEGRADED:
                                    case NO_CHANGE_INDEX_DEGRADED:
                                       mod.reportAgenticProgress(WaypointReportFormatter.descriptionPolishIndexDegradedComponent(), false);
                                       AiConversationFeedback.enqueueInfo(mod, "EllieGPS description was saved, but its search index update failed.");
                                       break;
                                    case FAILED_JSON_COMMIT:
                                       mod.reportAgenticProgress(WaypointReportFormatter.descriptionPolishCommitFailedComponent(), false);
                                       AiConversationFeedback.enqueueInfo(
                                          mod, "EllieGPS kept the existing deterministic description because the polished description could not be saved."
                                       );
                                       break;
                                    case NOT_FOUND:
                                    case NOT_FOUND_INDEX_DEGRADED:
                                    case REJECTED_TYPE_CONFLICT:
                                    case REJECTED_TARGET_CONFLICT:
                                    case FAILED_STORE_UNAVAILABLE:
                                       PlayerEngine.LOGGER
                                          .debug("EllieGPS ingestion: discarded polished description for id={} status={}", recordId, mutation.status());
                                 }
                              } else {
                                 PlayerEngine.LOGGER.debug("EllieGPS ingestion: polish for id={} arrived after the record changed, discarding", recordId);
                              }
                           }
                        }
                     );
                  }
               }
            );
            return true;
         }
      }
   }

   private static MinecraftServer resolveServer(PlayerEngineController mod) {
      try {
         if (mod.getPlayer() != null && mod.getPlayer().getServer() != null) {
            return mod.getPlayer().getServer();
         }
      } catch (Exception var2) {
         PlayerEngine.LOGGER.debug("EllieGPS ingestion: could not resolve server: {}", var2.getMessage());
      }

      return null;
   }
}
