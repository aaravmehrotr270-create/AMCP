package com.player2.playerengine.tasks.resources;

import com.player2.playerengine.PlayerEngineController;
import com.player2.playerengine.tasks.ResourceTask;
import com.player2.playerengine.tasks.base.Task;
import net.minecraft.world.item.Items;

public class CollectGoldNuggetsTask extends ResourceTask {
   private final int count;

   public CollectGoldNuggetsTask(int count) {
      super(Items.GOLD_NUGGET, count);
      this.count = count;
   }

   @Override
   protected boolean shouldAvoidPickingUp(PlayerEngineController mod) {
      return false;
   }

   @Override
   protected void onResourceStart(PlayerEngineController mod) {
   }

   @Override
   protected Task onResourceTick(PlayerEngineController mod) {
      // $VF: Couldn't be decompiled
      // Please report this to the Vineflower issue tracker, at https://github.com/Vineflower/vineflower/issues with a copy of the class file (if you have the rights to distribute it!)
      // java.lang.IndexOutOfBoundsException: Index 3 out of bounds for length 3
      //   at java.base/jdk.internal.util.Preconditions.outOfBounds(Preconditions.java:100)
      //   at java.base/jdk.internal.util.Preconditions.outOfBoundsCheckIndex(Preconditions.java:106)
      //   at java.base/jdk.internal.util.Preconditions.checkIndex(Preconditions.java:302)
      //   at java.base/java.util.Objects.checkIndex(Objects.java:385)
      //   at java.base/java.util.ArrayList.get(ArrayList.java:427)
      //   at org.jetbrains.java.decompiler.modules.decompiler.SwitchHelper.simplifyNewEnumSwitch(SwitchHelper.java:337)
      //   at org.jetbrains.java.decompiler.modules.decompiler.SwitchHelper.simplify(SwitchHelper.java:41)
      //   at org.jetbrains.java.decompiler.modules.decompiler.SwitchHelper.simplifySwitches(SwitchHelper.java:30)
      //   at org.jetbrains.java.decompiler.modules.decompiler.SwitchHelper.simplifySwitches(SwitchHelper.java:34)
      //   at org.jetbrains.java.decompiler.main.rels.MethodProcessor.codeToJava(MethodProcessor.java:376)
      //
      // Bytecode:
      // 000: aload 0
      // 001: getfield com/player2/playerengine/tasks/resources/CollectGoldNuggetsTask.controller Lcom/player2/playerengine/PlayerEngineController;
      // 004: invokestatic com/player2/playerengine/util/helpers/WorldHelper.getCurrentDimension (Lcom/player2/playerengine/PlayerEngineController;)Lcom/player2/playerengine/util/Dimension;
      // 007: invokevirtual com/player2/playerengine/util/Dimension.ordinal ()I
      // 00a: tableswitch 239 1 3 26 182 222
      // 024: aload 0
      // 025: ldc "Getting gold ingots to convert to nuggets"
      // 027: invokevirtual com/player2/playerengine/tasks/resources/CollectGoldNuggetsTask.setDebugState (Ljava/lang/String;)V
      // 02a: aload 1
      // 02b: invokevirtual com/player2/playerengine/PlayerEngineController.getItemStorage ()Lcom/player2/playerengine/trackers/storage/ItemStorageTracker;
      // 02e: bipush 1
      // 02f: anewarray 64
      // 032: dup
      // 033: bipush 0
      // 034: getstatic net/minecraft/world/item/Items.GOLD_NUGGET Lnet/minecraft/world/item/Item;
      // 037: aastore
      // 038: invokevirtual com/player2/playerengine/trackers/storage/ItemStorageTracker.getItemCount ([Lnet/minecraft/world/item/Item;)I
      // 03b: aload 1
      // 03c: invokevirtual com/player2/playerengine/PlayerEngineController.getItemStorage ()Lcom/player2/playerengine/trackers/storage/ItemStorageTracker;
      // 03f: bipush 1
      // 040: anewarray 64
      // 043: dup
      // 044: bipush 0
      // 045: getstatic net/minecraft/world/item/Items.GOLD_INGOT Lnet/minecraft/world/item/Item;
      // 048: aastore
      // 049: invokevirtual com/player2/playerengine/trackers/storage/ItemStorageTracker.getItemCount ([Lnet/minecraft/world/item/Item;)I
      // 04c: bipush 9
      // 04e: imul
      // 04f: iadd
      // 050: istore 2
      // 051: iload 2
      // 052: aload 0
      // 053: getfield com/player2/playerengine/tasks/resources/CollectGoldNuggetsTask.count I
      // 056: if_icmplt 0a8
      // 059: aload 1
      // 05a: invokevirtual com/player2/playerengine/PlayerEngineController.getItemStorage ()Lcom/player2/playerengine/trackers/storage/ItemStorageTracker;
      // 05d: bipush 1
      // 05e: anewarray 64
      // 061: dup
      // 062: bipush 0
      // 063: getstatic net/minecraft/world/item/Items.GOLD_INGOT Lnet/minecraft/world/item/Item;
      // 066: aastore
      // 067: invokevirtual com/player2/playerengine/trackers/storage/ItemStorageTracker.hasItem ([Lnet/minecraft/world/item/Item;)Z
      // 06a: ifeq 0a8
      // 06d: new com/player2/playerengine/tasks/CraftInInventoryTask
      // 070: dup
      // 071: new com/player2/playerengine/util/RecipeTarget
      // 074: dup
      // 075: getstatic net/minecraft/world/item/Items.GOLD_NUGGET Lnet/minecraft/world/item/Item;
      // 078: aload 0
      // 079: getfield com/player2/playerengine/tasks/resources/CollectGoldNuggetsTask.count I
      // 07c: ldc "golden_nuggets"
      // 07e: bipush 4
      // 07f: anewarray 85
      // 082: dup
      // 083: bipush 0
      // 084: new com/player2/playerengine/util/ItemTarget
      // 087: dup
      // 088: getstatic net/minecraft/world/item/Items.GOLD_INGOT Lnet/minecraft/world/item/Item;
      // 08b: bipush 1
      // 08c: invokespecial com/player2/playerengine/util/ItemTarget.<init> (Lnet/minecraft/world/item/Item;I)V
      // 08f: aastore
      // 090: dup
      // 091: bipush 1
      // 092: aconst_null
      // 093: aastore
      // 094: dup
      // 095: bipush 2
      // 096: aconst_null
      // 097: aastore
      // 098: dup
      // 099: bipush 3
      // 09a: aconst_null
      // 09b: aastore
      // 09c: bipush 9
      // 09e: invokestatic com/player2/playerengine/util/CraftingRecipe.newShapedRecipe (Ljava/lang/String;[Lcom/player2/playerengine/util/ItemTarget;I)Lcom/player2/playerengine/util/CraftingRecipe;
      // 0a1: invokespecial com/player2/playerengine/util/RecipeTarget.<init> (Lnet/minecraft/world/item/Item;ILcom/player2/playerengine/util/CraftingRecipe;)V
      // 0a4: invokespecial com/player2/playerengine/tasks/CraftInInventoryTask.<init> (Lcom/player2/playerengine/util/RecipeTarget;)V
      // 0a7: areturn
      // 0a8: aload 0
      // 0a9: getfield com/player2/playerengine/tasks/resources/CollectGoldNuggetsTask.count I
      // 0ac: iload 2
      // 0ad: isub
      // 0ae: istore 3
      // 0af: getstatic net/minecraft/world/item/Items.GOLD_INGOT Lnet/minecraft/world/item/Item;
      // 0b2: iload 3
      // 0b3: i2d
      // 0b4: ldc2_w 9.0
      // 0b7: ddiv
      // 0b8: invokestatic java/lang/Math.ceil (D)D
      // 0bb: d2i
      // 0bc: invokestatic com/player2/playerengine/TaskCatalogue.getItemTask (Lnet/minecraft/world/item/Item;I)Lcom/player2/playerengine/tasks/ResourceTask;
      // 0bf: areturn
      // 0c0: aload 0
      // 0c1: ldc "Mining nuggies"
      // 0c3: invokevirtual com/player2/playerengine/tasks/resources/CollectGoldNuggetsTask.setDebugState (Ljava/lang/String;)V
      // 0c6: new com/player2/playerengine/tasks/resources/MineAndCollectTask
      // 0c9: dup
      // 0ca: getstatic net/minecraft/world/item/Items.GOLD_NUGGET Lnet/minecraft/world/item/Item;
      // 0cd: aload 0
      // 0ce: getfield com/player2/playerengine/tasks/resources/CollectGoldNuggetsTask.count I
      // 0d1: bipush 2
      // 0d2: anewarray 118
      // 0d5: dup
      // 0d6: bipush 0
      // 0d7: getstatic net/minecraft/world/level/block/Blocks.NETHER_GOLD_ORE Lnet/minecraft/world/level/block/Block;
      // 0da: aastore
      // 0db: dup
      // 0dc: bipush 1
      // 0dd: getstatic net/minecraft/world/level/block/Blocks.GILDED_BLACKSTONE Lnet/minecraft/world/level/block/Block;
      // 0e0: aastore
      // 0e1: getstatic com/player2/playerengine/util/MiningRequirement.WOOD Lcom/player2/playerengine/util/MiningRequirement;
      // 0e4: invokespecial com/player2/playerengine/tasks/resources/MineAndCollectTask.<init> (Lnet/minecraft/world/item/Item;I[Lnet/minecraft/world/level/block/Block;Lcom/player2/playerengine/util/MiningRequirement;)V
      // 0e7: areturn
      // 0e8: aload 0
      // 0e9: ldc "Going to overworld"
      // 0eb: invokevirtual com/player2/playerengine/tasks/resources/CollectGoldNuggetsTask.setDebugState (Ljava/lang/String;)V
      // 0ee: new com/player2/playerengine/tasks/movement/DefaultGoToDimensionTask
      // 0f1: dup
      // 0f2: getstatic com/player2/playerengine/util/Dimension.OVERWORLD Lcom/player2/playerengine/util/Dimension;
      // 0f5: invokespecial com/player2/playerengine/tasks/movement/DefaultGoToDimensionTask.<init> (Lcom/player2/playerengine/util/Dimension;)V
      // 0f8: areturn
      // 0f9: aload 0
      // 0fa: aload 0
      // 0fb: getfield com/player2/playerengine/tasks/resources/CollectGoldNuggetsTask.controller Lcom/player2/playerengine/PlayerEngineController;
      // 0fe: invokestatic com/player2/playerengine/util/helpers/WorldHelper.getCurrentDimension (Lcom/player2/playerengine/PlayerEngineController;)Lcom/player2/playerengine/util/Dimension;
      // 101: invokestatic java/lang/String.valueOf (Ljava/lang/Object;)Ljava/lang/String;
      // 104: invokedynamic makeConcatWithConstants (Ljava/lang/String;)Ljava/lang/String; bsm=java/lang/invoke/StringConcatFactory.makeConcatWithConstants (Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;Ljava/lang/String;[Ljava/lang/Object;)Ljava/lang/invoke/CallSite; args=[ "INVALID DIMENSION??: \u0001" ]
      // 109: invokevirtual com/player2/playerengine/tasks/resources/CollectGoldNuggetsTask.setDebugState (Ljava/lang/String;)V
      // 10c: aconst_null
      // 10d: areturn
      // AMCP: 反编译把最后一个分支的 return 丢了，补一个兜底
      return null;
   }

   @Override
   protected void onResourceStop(PlayerEngineController mod, Task interruptTask) {
   }

   @Override
   protected boolean isEqualResource(ResourceTask other) {
      return other instanceof CollectGoldNuggetsTask;
   }

   @Override
   protected String toDebugStringName() {
      return "Collecting " + this.count + " nuggets";
   }
}
