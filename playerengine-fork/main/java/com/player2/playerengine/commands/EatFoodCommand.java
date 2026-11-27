package com.player2.playerengine.commands;

import com.player2.playerengine.PlayerEngineController;
import com.player2.playerengine.commands.base.ArgParser;
import com.player2.playerengine.commands.base.Command;
import com.player2.playerengine.commands.base.CommandException;
import com.player2.playerengine.multiversion.item.ItemVer;
import com.player2.playerengine.tasks.misc.EatFoodTask;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;

public class EatFoodCommand extends Command {
   public EatFoodCommand() throws CommandException {
      super("eat_food", "Eats food item from your inventory. ONLY CALL IF hunger < 20");
   }

   @Override
   protected void call(PlayerEngineController controller, ArgParser parser) throws CommandException {
      if (controller.getBaritone().getEntityContext().hungerManager().getFoodLevel() >= 20) {
         throw new CommandException("Tried to call eatFood, but hunger was too high. You may not eat if hunger is full.");
      } else if (parser.getArgUnits().length == 1) {
         String itemNameAsString = parser.getArgUnits()[0].toLowerCase();
         String resourceString = itemNameAsString.contains(":") ? itemNameAsString : "minecraft:" + itemNameAsString;
         ResourceLocation location = ResourceLocation.parse(resourceString);
         Item a = (Item)BuiltInRegistries.ITEM.get(location);
         if (ItemVer.isFood(a)) {
            controller.runUserTask(new EatFoodTask(a), () -> this.finish());
         }
      }
   }
}
