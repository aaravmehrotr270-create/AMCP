package com.player2.playerengine.agentic;

import com.player2.playerengine.PlayerEngineController;
import com.player2.playerengine.PlayerEngineSettings;
import com.player2.playerengine.executor.StopReason;
import com.player2.playerengine.player2api.AiTaskClass;
import com.player2.playerengine.player2api.ConversationHistory;
import com.player2.playerengine.player2api.Player2APIService;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.function.Consumer;
import net.minecraft.server.MinecraftServer;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

public final class AgenticPlannerService {
   private static final Logger LOGGER = LogManager.getLogger(AgenticPlannerService.class);
   private static final ExecutorService PLANNER_EXECUTOR = Executors.newSingleThreadExecutor(new ThreadFactory() {
      @Override
      public Thread newThread(Runnable r) {
         Thread t = new Thread(r, "agentic-planner");
         t.setDaemon(true);
         return t;
      }
   });

   private AgenticPlannerService() {
   }

   public static void planAsync(PlayerEngineController mod, AgenticGoalRequest request, Consumer<AgenticPlannerOutcome> onOutcome) {
      MinecraftServer server = mod.getPlayer() != null ? mod.getPlayer().getServer() : null;
      PlayerEngineSettings settings = mod.getModSettings();
      String goalText = request.goalText();
      if (goalText != null && !goalText.isBlank()) {
         AgenticToolContextBuilder.AgenticToolContext context = AgenticToolContextBuilder.build(mod, goalText, settings);
         List<String> toolIds = context.retrievedToolIds();
         if (!settings.isEnableAgenticPlanner()) {
            LOGGER.info("[Agentic] planner disabled; checking deterministic fallback");
            onOutcome.accept(tryDeterministicFallback(settings, goalText, toolIds, "planner_disabled"));
         } else {
            Player2APIService api = mod.getPlayer2APIService();
            PLANNER_EXECUTOR.submit(
               () -> {
                  AgenticPlannerOutcome outcome;
                  try {
                     outcome = planWithContext(settings, api, goalText, context, toolIds);
                  } catch (Throwable var9) {
                     LOGGER.warn(
                        "[Agentic] async planning failed unexpectedly: {}", var9.getMessage() != null ? var9.getMessage() : var9.getClass().getSimpleName()
                     );
                     outcome = tryDeterministicFallback(settings, goalText, toolIds, "planning_failed");
                  }

                  AgenticPlannerOutcome result = outcome;
                  if (server != null) {
                     server.execute(() -> onOutcome.accept(result));
                  } else {
                     onOutcome.accept(result);
                  }
               }
            );
         }
      } else {
         onOutcome.accept(
            new AgenticPlannerOutcome(AgenticPlanValidationResult.invalid(List.of("empty_goal")), "rejected", List.of(), "Goal text is required.")
         );
      }
   }

   public static AgenticPlannerOutcome plan(PlayerEngineController mod, AgenticGoalRequest request) {
      PlayerEngineSettings settings = mod.getModSettings();
      String goalText = request.goalText();
      if (goalText != null && !goalText.isBlank()) {
         AgenticToolContextBuilder.AgenticToolContext context = AgenticToolContextBuilder.build(mod, goalText, settings);
         List<String> toolIds = context.retrievedToolIds();
         if (!settings.isEnableAgenticPlanner()) {
            LOGGER.info("[Agentic] planner disabled; checking deterministic fallback");
            return tryDeterministicFallback(settings, goalText, toolIds, "planner_disabled");
         } else {
            return planWithContext(settings, mod.getPlayer2APIService(), goalText, context, toolIds);
         }
      } else {
         return new AgenticPlannerOutcome(AgenticPlanValidationResult.invalid(List.of("empty_goal")), "rejected", List.of(), "Goal text is required.");
      }
   }

   private static AgenticPlannerOutcome planWithContext(
      PlayerEngineSettings settings, Player2APIService api, String goalText, AgenticToolContextBuilder.AgenticToolContext context, List<String> toolIds
   ) {
      ConversationHistory history = new ConversationHistory(AgenticPlannerPrompt.systemPrompt(), null);
      history.addUserMessage(AgenticPlannerPrompt.userPrompt(goalText, context), api);

      try {
         String content = api.completeConversationToString(history, AiTaskClass.PLANNING);
         AgenticPlan raw = AgenticPlanParser.parseOrNull(content);
         if (raw == null) {
            LOGGER.warn("[Agentic] malformed planner JSON");
            return tryDeterministicFallback(settings, goalText, toolIds, "malformed_json");
         } else {
            AgenticPlanValidationResult validation = AgenticPlanValidator.validate(raw, settings);
            if (!validation.valid()) {
               LOGGER.warn("[Agentic] invalid plan: {}", validation.errors());
               AgenticPlannerOutcome fallback = tryDeterministicFallback(settings, goalText, toolIds, "invalid_plan");
               return fallback.hasExecutablePlan()
                  ? fallback
                  : new AgenticPlannerOutcome(validation, "model_invalid", toolIds, safePlanFailureMessage(goalText));
            } else {
               AgenticPlannerOutcome augmented = maybeAugmentWithGather(validation, context, settings, toolIds);
               if (augmented != null) {
                  return augmented;
               } else {
                  LOGGER.info("[Agentic] model plan accepted: steps={}", validation.sanitizedPlan().steps().size());
                  return new AgenticPlannerOutcome(validation, "model", toolIds, null);
               }
            }
         }
      } catch (Exception var10) {
         String msg = var10.getMessage() != null ? var10.getMessage() : var10.getClass().getSimpleName();
         LOGGER.warn("[Agentic] planning call failed: {}", msg);
         if (msg.contains(StopReason.BUDGET_HARD_LIMIT.name())) {
            AgenticPlannerOutcome fallback = tryDeterministicFallback(settings, goalText, toolIds, "budget_blocked");
            return fallback.hasExecutablePlan()
               ? fallback
               : new AgenticPlannerOutcome(
                  AgenticPlanValidationResult.invalid(List.of("budget_blocked")), "budget_blocked", toolIds, "Planning is blocked by budget limits."
               );
         } else {
            return tryDeterministicFallback(settings, goalText, toolIds, "planning_failed");
         }
      }
   }

   private static AgenticPlannerOutcome maybeAugmentWithGather(
      AgenticPlanValidationResult validation, AgenticToolContextBuilder.AgenticToolContext context, PlayerEngineSettings settings, List<String> toolIds
   ) {
      AgenticPlan plan = validation.sanitizedPlan();
      AgenticWorldSnapshot world = context != null ? context.world() : null;
      if (plan != null && world != null) {
         boolean hasDeposit = false;
         boolean hasGather = false;

         for (AgenticStepSpec step : plan.steps()) {
            if ("deposit_items".equals(step.kind())) {
               hasDeposit = true;
            } else if ("gather_loose_items".equals(step.kind())) {
               hasGather = true;
            }
         }

         if (hasDeposit && !hasGather && world.nearbyDropCount() > 0 && !world.hasDepositableItems()) {
            List<AgenticStepSpec> steps = new ArrayList<>(plan.steps().size() + 1);
            steps.add(AgenticFallbackPlans.gatherStep(settings));
            steps.addAll(plan.steps());
            AgenticPlan augmentedPlan = new AgenticPlan(plan.schemaVersion(), plan.goalSummary(), List.copyOf(steps), plan.plannerNote());
            AgenticPlanValidationResult revalidation = AgenticPlanValidator.validate(augmentedPlan, settings);
            if (!revalidation.valid()) {
               LOGGER.warn("[Agentic] gather augmentation revalidation failed ({}); keeping original model plan", revalidation.errors());
               return null;
            } else {
               LOGGER.info("[Agentic] plan augmented: prepended gather_loose_items (drops={}, has_depositable=false)", world.nearbyDropCount());
               return new AgenticPlannerOutcome(revalidation, "model_augmented_gather", toolIds, null);
            }
         } else {
            return null;
         }
      } else {
         return null;
      }
   }

   private static AgenticPlannerOutcome tryDeterministicFallback(PlayerEngineSettings settings, String goalText, List<String> toolIds, String reason) {
      if (!settings.isAgenticPlannerFallbackGather()) {
         return new AgenticPlannerOutcome(AgenticPlanValidationResult.invalid(List.of(reason)), reason, toolIds, safePlanFailureMessage(goalText));
      } else {
         boolean wantsLabel = settings.isAgenticEnableLabelChest() && AgenticStorageIntentDetector.looksLikeLabelGoal(goalText);
         AgenticPlan fallbackPlan = null;
         String source = reason;
         boolean depositGoal = AgenticStorageIntentDetector.looksLikeDepositOnlyGoal(goalText);
         if (depositGoal && AgenticGatherIntentDetector.looksLikeGatherDropGoal(goalText)) {
            fallbackPlan = AgenticFallbackPlans.gatherResolveDepositPlan(goalText, settings, wantsLabel);
            source = wantsLabel ? "fallback_gather_resolve_deposit_label" : "fallback_gather_resolve_deposit";
         } else if (depositGoal) {
            fallbackPlan = AgenticFallbackPlans.resolveThenDepositPlan(goalText, settings, wantsLabel);
            source = wantsLabel ? "fallback_resolve_deposit_label" : "fallback_resolve_deposit";
         } else if (AgenticStorageIntentDetector.looksLikeGatherAndStorageGoal(goalText)) {
            fallbackPlan = AgenticFallbackPlans.gatherThenResolvePlan(goalText, settings);
            source = "fallback_gather_and_storage";
         } else if (AgenticStorageIntentDetector.looksLikeStoragePrepGoal(goalText)) {
            fallbackPlan = AgenticFallbackPlans.resolveStorageChestPlan(goalText, settings);
            source = "fallback_storage";
         } else if (AgenticGatherIntentDetector.looksLikeGatherDropGoal(goalText)) {
            fallbackPlan = AgenticFallbackPlans.gatherLooseItemsPlan(goalText, settings);
            source = "fallback_gather";
         } else if (AgenticGatherIntentDetector.looksLikeMineOrGetGoal(goalText)) {
            return new AgenticPlannerOutcome(AgenticPlanValidationResult.invalid(List.of(reason)), reason, toolIds, mineGoalRedirectMessage());
         }

         if (fallbackPlan == null) {
            return new AgenticPlannerOutcome(AgenticPlanValidationResult.invalid(List.of(reason)), reason, toolIds, safePlanFailureMessage(goalText));
         } else {
            AgenticPlanValidationResult validation = AgenticPlanValidator.validate(fallbackPlan, settings);
            if (!validation.valid()) {
               return new AgenticPlannerOutcome(validation, "fallback_invalid", toolIds, safePlanFailureMessage(goalText));
            } else {
               LOGGER.info("[Agentic] deterministic fallback (source={})", source);
               return new AgenticPlannerOutcome(validation, source, toolIds, null);
            }
         }
      }
   }

   private static String safePlanFailureMessage(String goalText) {
      return "I could not make a safe plan for that yet (agentic planning covers drop pickup and chest storage only). To mine or collect a resource, use the 'get' command directly instead.";
   }

   private static String mineGoalRedirectMessage() {
      return "Agentic planning cannot mine or gather resources — it handles drop pickup and chest storage only. Use 'get <item> <count>' directly instead (use the drop/item name, e.g. 'get diamond 3', not the ore-block name).";
   }
}
