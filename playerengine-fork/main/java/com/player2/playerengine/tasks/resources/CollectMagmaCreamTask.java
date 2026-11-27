package com.player2.playerengine.tasks.resources;

import com.player2.playerengine.PlayerEngineController;
import com.player2.playerengine.tasks.ResourceTask;
import com.player2.playerengine.tasks.base.Task;
import net.minecraft.world.item.Items;

public class CollectMagmaCreamTask extends ResourceTask {
   private final int count;

   public CollectMagmaCreamTask(int count) {
      super(Items.MAGMA_CREAM, count);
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
      // 000: aload 1
      // 001: invokevirtual com/player2/playerengine/PlayerEngineController.getItemStorage ()Lcom/player2/playerengine/trackers/storage/ItemStorageTracker;
      // 004: bipush 1
      // 005: anewarray 43
      // 008: dup
      // 009: bipush 0
      // 00a: getstatic net/minecraft/world/item/Items.MAGMA_CREAM Lnet/minecraft/world/item/Item;
      // 00d: aastore
      // 00e: invokevirtual com/player2/playerengine/trackers/storage/ItemStorageTracker.getItemCount ([Lnet/minecraft/world/item/Item;)I
      // 011: istore 4
      // 013: aload 0
      // 014: getfield com/player2/playerengine/tasks/resources/CollectMagmaCreamTask.count I
      // 017: iload 4
      // 019: isub
      // 01a: istore 5
      // 01c: aload 0
      // 01d: getfield com/player2/playerengine/tasks/resources/CollectMagmaCreamTask.controller Lcom/player2/playerengine/PlayerEngineController;
      // 020: invokestatic com/player2/playerengine/util/helpers/WorldHelper.getCurrentDimension (Lcom/player2/playerengine/PlayerEngineController;)Lcom/player2/playerengine/util/Dimension;
      // 023: invokevirtual com/player2/playerengine/util/Dimension.ordinal ()I
      // 026: tableswitch 231 1 3 26 155 214
      // 040: aload 1
      // 041: invokevirtual com/player2/playerengine/PlayerEngineController.getEntityTracker ()Lcom/player2/playerengine/trackers/EntityTracker;
      // 044: bipush 1
      // 045: anewarray 70
      // 048: dup
      // 049: bipush 0
      // 04a: ldc net/minecraft/world/entity/monster/MagmaCube
      // 04c: aastore
      // 04d: invokevirtual com/player2/playerengine/trackers/EntityTracker.entityFound ([Ljava/lang/Class;)Z
      // 050: ifeq 074
      // 053: aload 0
      // 054: ldc "Killing Magma cube"
      // 056: invokevirtual com/player2/playerengine/tasks/resources/CollectMagmaCreamTask.setDebugState (Ljava/lang/String;)V
      // 059: new com/player2/playerengine/tasks/resources/KillAndLootTask
      // 05c: dup
      // 05d: ldc net/minecraft/world/entity/monster/MagmaCube
      // 05f: bipush 1
      // 060: anewarray 88
      // 063: dup
      // 064: bipush 0
      // 065: new com/player2/playerengine/util/ItemTarget
      // 068: dup
      // 069: getstatic net/minecraft/world/item/Items.MAGMA_CREAM Lnet/minecraft/world/item/Item;
      // 06c: invokespecial com/player2/playerengine/util/ItemTarget.<init> (Lnet/minecraft/world/item/Item;)V
      // 06f: aastore
      // 070: invokespecial com/player2/playerengine/tasks/resources/KillAndLootTask.<init> (Ljava/lang/Class;[Lcom/player2/playerengine/util/ItemTarget;)V
      // 073: areturn
      // 074: aload 1
      // 075: invokevirtual com/player2/playerengine/PlayerEngineController.getItemStorage ()Lcom/player2/playerengine/trackers/storage/ItemStorageTracker;
      // 078: bipush 1
      // 079: anewarray 43
      // 07c: dup
      // 07d: bipush 0
      // 07e: getstatic net/minecraft/world/item/Items.BLAZE_POWDER Lnet/minecraft/world/item/Item;
      // 081: aastore
      // 082: invokevirtual com/player2/playerengine/trackers/storage/ItemStorageTracker.getItemCount ([Lnet/minecraft/world/item/Item;)I
      // 085: aload 1
      // 086: invokevirtual com/player2/playerengine/PlayerEngineController.getItemStorage ()Lcom/player2/playerengine/trackers/storage/ItemStorageTracker;
      // 089: bipush 1
      // 08a: anewarray 43
      // 08d: dup
      // 08e: bipush 0
      // 08f: getstatic net/minecraft/world/item/Items.BLAZE_ROD Lnet/minecraft/world/item/Item;
      // 092: aastore
      // 093: invokevirtual com/player2/playerengine/trackers/storage/ItemStorageTracker.getItemCount ([Lnet/minecraft/world/item/Item;)I
      // 096: iadd
      // 097: istore 2
      // 098: iload 5
      // 09a: iload 2
      // 09b: if_icmple 0b0
      // 09e: aload 0
      // 09f: ldc "Getting blaze powder"
      // 0a1: invokevirtual com/player2/playerengine/tasks/resources/CollectMagmaCreamTask.setDebugState (Ljava/lang/String;)V
      // 0a4: getstatic net/minecraft/world/item/Items.BLAZE_POWDER Lnet/minecraft/world/item/Item;
      // 0a7: iload 5
      // 0a9: iload 4
      // 0ab: isub
      // 0ac: invokestatic com/player2/playerengine/TaskCatalogue.getItemTask (Lnet/minecraft/world/item/Item;I)Lcom/player2/playerengine/tasks/ResourceTask;
      // 0af: areturn
      // 0b0: aload 0
      // 0b1: ldc "Going back to overworld to kill slimes, we have enough blaze powder and no nearby magma cubes."
      // 0b3: invokevirtual com/player2/playerengine/tasks/resources/CollectMagmaCreamTask.setDebugState (Ljava/lang/String;)V
      // 0b6: new com/player2/playerengine/tasks/movement/DefaultGoToDimensionTask
      // 0b9: dup
      // 0ba: getstatic com/player2/playerengine/util/Dimension.OVERWORLD Lcom/player2/playerengine/util/Dimension;
      // 0bd: invokespecial com/player2/playerengine/tasks/movement/DefaultGoToDimensionTask.<init> (Lcom/player2/playerengine/util/Dimension;)V
      // 0c0: areturn
      // 0c1: aload 1
      // 0c2: invokevirtual com/player2/playerengine/PlayerEngineController.getItemStorage ()Lcom/player2/playerengine/trackers/storage/ItemStorageTracker;
      // 0c5: bipush 1
      // 0c6: anewarray 43
      // 0c9: dup
      // 0ca: bipush 0
      // 0cb: getstatic net/minecraft/world/item/Items.SLIME_BALL Lnet/minecraft/world/item/Item;
      // 0ce: aastore
      // 0cf: invokevirtual com/player2/playerengine/trackers/storage/ItemStorageTracker.getItemCount ([Lnet/minecraft/world/item/Item;)I
      // 0d2: istore 3
      // 0d3: iload 5
      // 0d5: iload 3
      // 0d6: if_icmple 0eb
      // 0d9: aload 0
      // 0da: ldc "Getting slime balls"
      // 0dc: invokevirtual com/player2/playerengine/tasks/resources/CollectMagmaCreamTask.setDebugState (Ljava/lang/String;)V
      // 0df: getstatic net/minecraft/world/item/Items.SLIME_BALL Lnet/minecraft/world/item/Item;
      // 0e2: iload 5
      // 0e4: iload 4
      // 0e6: isub
      // 0e7: invokestatic com/player2/playerengine/TaskCatalogue.getItemTask (Lnet/minecraft/world/item/Item;I)Lcom/player2/playerengine/tasks/ResourceTask;
      // 0ea: areturn
      // 0eb: aload 0
      // 0ec: ldc "Going to nether to get blaze powder and/or kill magma cubes"
      // 0ee: invokevirtual com/player2/playerengine/tasks/resources/CollectMagmaCreamTask.setDebugState (Ljava/lang/String;)V
      // 0f1: new com/player2/playerengine/tasks/movement/DefaultGoToDimensionTask
      // 0f4: dup
      // 0f5: getstatic com/player2/playerengine/util/Dimension.NETHER Lcom/player2/playerengine/util/Dimension;
      // 0f8: invokespecial com/player2/playerengine/tasks/movement/DefaultGoToDimensionTask.<init> (Lcom/player2/playerengine/util/Dimension;)V
      // 0fb: areturn
      // 0fc: aload 0
      // 0fd: ldc "Going to overworld, no magma cream materials exist here."
      // 0ff: invokevirtual com/player2/playerengine/tasks/resources/CollectMagmaCreamTask.setDebugState (Ljava/lang/String;)V
      // 102: new com/player2/playerengine/tasks/movement/DefaultGoToDimensionTask
      // 105: dup
      // 106: getstatic com/player2/playerengine/util/Dimension.OVERWORLD Lcom/player2/playerengine/util/Dimension;
      // 109: invokespecial com/player2/playerengine/tasks/movement/DefaultGoToDimensionTask.<init> (Lcom/player2/playerengine/util/Dimension;)V
      // 10c: areturn
      // 10d: aload 0
      // 10e: aload 0
      // 10f: getfield com/player2/playerengine/tasks/resources/CollectMagmaCreamTask.controller Lcom/player2/playerengine/PlayerEngineController;
      // 112: invokestatic com/player2/playerengine/util/helpers/WorldHelper.getCurrentDimension (Lcom/player2/playerengine/PlayerEngineController;)Lcom/player2/playerengine/util/Dimension;
      // 115: invokestatic java/lang/String.valueOf (Ljava/lang/Object;)Ljava/lang/String;
      // 118: invokedynamic makeConcatWithConstants (Ljava/lang/String;)Ljava/lang/String; bsm=java/lang/invoke/StringConcatFactory.makeConcatWithConstants (Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;Ljava/lang/String;[Ljava/lang/Object;)Ljava/lang/invoke/CallSite; args=[ "INVALID DIMENSION??: \u0001" ]
      // 11d: invokevirtual com/player2/playerengine/tasks/resources/CollectMagmaCreamTask.setDebugState (Ljava/lang/String;)V
      // 120: aconst_null
      // 121: areturn
      // AMCP: 反编译丢了最后一个分支的 return，补兜底
      return null;
   }

   @Override
   protected void onResourceStop(PlayerEngineController mod, Task interruptTask) {
   }

   @Override
   protected boolean isEqualResource(ResourceTask other) {
      return other instanceof CollectMagmaCreamTask;
   }

   @Override
   protected String toDebugStringName() {
      return "Collecting " + this.count + " Magma cream.";
   }
}
