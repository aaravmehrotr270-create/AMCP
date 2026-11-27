package com.player2.playerengine.commands;

import com.player2.playerengine.PlayerEngineController;
import com.player2.playerengine.PlayerEngineSettings;
import com.player2.playerengine.commands.base.Arg;
import com.player2.playerengine.commands.base.ArgParser;
import com.player2.playerengine.commands.base.Command;
import com.player2.playerengine.commands.base.CommandException;
import com.player2.playerengine.commands.base.ItemList;
import com.player2.playerengine.executor.RollbackPolicy;
import com.player2.playerengine.tasks.smithing.SmithDeferredParams;
import com.player2.playerengine.tasks.smithing.SmithDeferredTask;
import com.player2.playerengine.tasks.smithing.resolver.SmithingRecipeAccess;
import com.player2.playerengine.tasks.smithing.resolver.SmithingRecipeAccessImpl;
import com.player2.playerengine.util.ItemTarget;
import java.util.Optional;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;

public class SmithCommand extends Command {
   private static final SmithingRecipeAccess SMITHING_RECIPE_ACCESS = new SmithingRecipeAccessImpl();

   public SmithCommand() throws CommandException {
      super(
         "smith",
         "smith <item> [count]. Upgrade an item at a smithing table. The companion resolves the required template, base, and addition from the recipe registry, gathers all three ingredients, walks to a smithing table, and performs the upgrade — no hardcoded netherite heuristic. Works for any registered SmithingTransformRecipe, including modded upgrades. Count defaults to 1. Examples: `smith netherite_pickaxe`, `smith netherite_chestplate 1`.",
         new Arg<>(ItemList.class, "item")
      );
   }

   @Override
   protected void call(PlayerEngineController mod, ArgParser parser) throws CommandException {
      PlayerEngineSettings settings = mod.getModSettings();
      if (!settings.isEnableSmithing()) {
         mod.reportAgenticProgress(Component.translatable("message.playerengine.smith.disabled"), true);
         this.finishWithError("Smithing is disabled in the configuration.");
      } else {
         ItemList items;
         try {
            items = parser.get(ItemList.class);
         } catch (CommandException var13) {
            mod.reportAgenticProgress(var13.getMessage(), true);
            throw var13;
         }

         if (items.items != null && items.items.length == 1) {
            ItemTarget target = items.items[0];
            Item output = target.getMatches().length == 1 ? target.getMatches()[0] : null;
            if (output == null) {
               mod.reportAgenticProgress(Component.translatable("message.playerengine.smith.invalid_args_concrete"), true);
               this.finishWithError("Specify a single concrete item to upgrade, e.g. `smith netherite_pickaxe`.");
            } else {
               int requested = target.getTargetCount();
               int maxBatch = settings.getSmithMaxBatch();
               int count = Math.max(1, Math.min(maxBatch, requested));
               ServerLevel world = mod.getWorld();
               if (world != null) {
                  Optional<SmithingRecipeAccess.SmithingResolution> resolved = SMITHING_RECIPE_ACCESS.resolve(
                     world.getRecipeManager(), output, world.registryAccess()
                  );
                  if (resolved.isEmpty()) {
                     String name = displayName(output);
                     mod.reportAgenticProgress(Component.translatable("message.playerengine.smith.no_recipe_preflight", new Object[]{name}), true);
                     this.finishWithError("Can't upgrade " + name + ": nothing in the smithing registry produces it.");
                     return;
                  }
               }

               SmithDeferredParams params = new SmithDeferredParams.Builder(output, count).gatherBudget(400).pollCap(12000).build();
               SmithDeferredTask task = new SmithDeferredTask(params);
               mod.runUserTaskTracked(buildStepId(output, count), "smith_items", task, RollbackPolicy.NONE, () -> this.onSmithComplete(mod, task));
            }
         } else {
            mod.reportAgenticProgress(Component.translatable("message.playerengine.smith.invalid_args_count"), true);
            this.finishWithError("Specify exactly one item to upgrade, e.g. `smith netherite_pickaxe`.");
         }
      }
   }

   private void onSmithComplete(PlayerEngineController mod, SmithDeferredTask task) {
      SmithDeferredTask.Outcome o = task.outcome();
      if (o == null) {
         this.finish();
      } else {
         Component playerLine = playerLine(o);
         mod.reportAgenticProgress(playerLine, true);
         switch (o.kind()) {
            case CLEAN_SUCCESS:
               this.finishWithInfo("upgraded " + o.collected() + " x " + o.outputName());
               break;
            case PARTIAL:
               this.finishWithNote(
                  "partial: upgraded " + o.collected() + " of " + o.expected() + " x " + o.outputName() + "; some inputs could not be gathered"
               );
               break;
            case TAMPERED:
               this.finishWithNote(
                  "tampered: expected "
                     + o.expected()
                     + " upgrades, completed "
                     + o.collected()
                     + " x "
                     + o.outputName()
                     + " — inventory changed unexpectedly mid-run"
               );
               break;
            case NO_RECIPE:
               this.finishWithError("no recipe: nothing in the smithing registry produces " + o.outputName());
               break;
            case NO_TABLE:
               this.finishWithError("no smithing table: no reachable or placeable smithing table was found");
               break;
            case MISSING_TEMPLATE:
               this.finishWithError("missing template: " + o.reasonLabel() + " — could not gather the required template item");
               break;
            case MISSING_BASE:
               this.finishWithError("missing base: " + o.reasonLabel() + " — could not gather the required base item to upgrade");
               break;
            case MISSING_ADDITION:
               this.finishWithError("missing addition: " + o.reasonLabel() + " — could not gather the required upgrade material");
               break;
            case SETUP_FAILED:
               this.finishWithError("could not start the upgrade (" + o.reasonLabel() + ")");
         }
      }
   }

   private static Component playerLine(SmithDeferredTask.Outcome o) {
      String out = displayName(o.outputItem());

      return switch (o.kind()) {
         case CLEAN_SUCCESS -> Component.translatable("message.playerengine.smith.result.success", new Object[]{o.collected(), out});
         case PARTIAL -> Component.translatable("message.playerengine.smith.result.partial", new Object[]{o.collected(), o.expected(), out});
         case TAMPERED -> Component.translatable("message.playerengine.smith.result.tampered", new Object[]{o.collected(), o.expected(), out});
         case NO_RECIPE -> Component.translatable("message.playerengine.smith.result.no_recipe", new Object[]{out});
         case NO_TABLE -> Component.translatable("message.playerengine.smith.result.no_table", new Object[]{out});
         case MISSING_TEMPLATE -> Component.translatable("message.playerengine.smith.result.missing_template", new Object[]{out, o.reasonLabel()});
         case MISSING_BASE -> Component.translatable("message.playerengine.smith.result.missing_base", new Object[]{out, o.reasonLabel()});
         case MISSING_ADDITION -> Component.translatable("message.playerengine.smith.result.missing_addition", new Object[]{out, o.reasonLabel()});
         case SETUP_FAILED -> Component.translatable("message.playerengine.smith.result.setup_failed", new Object[]{out, o.reasonLabel()});
      };
   }

   private static String displayName(Item item) {
      return item == null ? "that item" : BuiltInRegistries.ITEM.getKey(item).getPath().replace('_', ' ');
   }

   private static String buildStepId(Item output, int count) {
      return "smith:" + BuiltInRegistries.ITEM.getKey(output).getPath() + "x" + count;
   }
}
