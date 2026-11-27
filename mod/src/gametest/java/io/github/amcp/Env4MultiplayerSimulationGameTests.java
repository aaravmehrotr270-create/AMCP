package io.github.amcp;

import com.mojang.brigadier.CommandDispatcher;
import dev.anvilcraft.rg.sd.entity.FakePlayer;
import io.github.amcp.mind.ReflexWords;
import io.github.amcp.net.AddSkinPayload;
import io.github.amcp.net.SaveConfigPayload;
import io.github.amcp.net.VisionFramePayload;
import io.github.amcp.snapshot.EventJournal;
import io.github.amcp.snapshot.EventKind;
import io.github.amcp.vision.VisionService;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Automated Stage 2 Env 4 simulated multiplayer acceptance suite:
 * 3 simulated human players (non-OP Alice/Bob + OP Admin) interacting concurrently
 * with 2 AI companions (XiaoJing & LingLing), command/config permission gates,
 * Tier-1 vision sender validation, and shared-chest concurrent transfers.
 */
@GameTestHolder(AMCP.MODID)
@PrefixGameTestTemplate(false)
public final class Env4MultiplayerSimulationGameTests {

    @GameTest(template = "platform", timeoutTicks = 80, batch = "amcp_env4_multiplayer")
    public static void env4ThreePlayersTwoBotsChatContinuityPermissionsAndVisionSpoof(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();
        CharacterRegistry registry = new CharacterRegistry();
        ServerPlayer xiaoJing = null;
        ServerPlayer lingLing = null;
        ServerPlayer alice = null;
        ServerPlayer bob = null;
        ServerPlayer admin = null;
        try {
            xiaoJing = spawnSimPlayer(helper, level, server, "E4XiaoJing", new Vec3(2.5, 2.0, 2.5));
            lingLing = spawnSimPlayer(helper, level, server, "E4LingLing", new Vec3(8.5, 2.0, 2.5));
            // Place Alice physically closer to LingLing and Bob physically closer to XiaoJing
            // so unaddressed follow-up checks prove per-speaker 90s continuity beats nearest-bot.
            alice = spawnSimPlayer(helper, level, server, "E4Alice", new Vec3(7.5, 2.0, 3.5));
            bob = spawnSimPlayer(helper, level, server, "E4Bob", new Vec3(3.5, 2.0, 3.5));
            admin = spawnSimPlayer(helper, level, server, "E4Admin", new Vec3(5.5, 2.0, 5.5));

            registry.bind(xiaoJing, "XiaoJing", true);
            registry.bind(lingLing, "LingLing", false);

            // A. Concurrent 3-player addressing & per-speaker 90s conversation continuity
            List<CharacterRuntime> aliceInit = registry.chatAddressees("XiaoJing 你好", alice, false);
            helper.assertTrue(aliceInit.size() == 1 && "XiaoJing".equals(aliceInit.get(0).name()),
                    "Alice explicit address must target XiaoJing");
            registry.noteConversation(alice.getName().getString(), aliceInit.get(0).name());

            List<CharacterRuntime> bobInit = registry.chatAddressees("LingLing 过来", bob, false);
            helper.assertTrue(bobInit.size() == 1 && "LingLing".equals(bobInit.get(0).name()),
                    "Bob explicit address must target LingLing");
            registry.noteConversation(bob.getName().getString(), bobInit.get(0).name());

            List<CharacterRuntime> aliceFollow = registry.chatAddressees("帮我看下前面", alice, false);
            helper.assertTrue(aliceFollow.size() == 1 && "XiaoJing".equals(aliceFollow.get(0).name()),
                    "Alice unaddressed follow-up must stay locked to XiaoJing despite closer LingLing");

            List<CharacterRuntime> bobFollow = registry.chatAddressees("你在哪", bob, false);
            helper.assertTrue(bobFollow.size() == 1 && "LingLing".equals(bobFollow.get(0).name()),
                    "Bob unaddressed follow-up must stay locked to LingLing despite closer XiaoJing");

            List<CharacterRuntime> group = registry.chatAddressees("大家集合", admin, false);
            helper.assertTrue(group.size() == 2,
                    "Admin group address must target both companions, got " + group.size());

            List<CharacterRuntime> botRemark = registry.chatAddressees("挖完啦", xiaoJing, true);
            helper.assertTrue(botRemark.isEmpty(),
                    "Unaddressed bot remark must not wake another bot");

            // B. Multiplayer command OP gate & non-OP config packet rejection
            CommandDispatcher<CommandSourceStack> dispatcher = server.getCommands().getDispatcher();
            CommandSourceStack aliceNonOp = alice.createCommandSourceStack().withPermission(0);
            CommandSourceStack adminOp = admin.createCommandSourceStack().withPermission(2);

            String[] adminOnly = {
                    "amcp debug",
                    "amcp build status",
                    "amcp chat spoof",
                    "amcp character spawn Griefer",
                    "amcp character despawn XiaoJing",
                    "amcp character delete LingLing",
                    "playerengine tpto XiaoJing",
                    "playerengine relog"
            };
            for (String cmd : adminOnly) {
                helper.assertTrue(dispatcher.parse(cmd, aliceNonOp).getContext().getCommand() == null,
                        "Non-OP Alice must be denied: " + cmd);
                helper.assertTrue(dispatcher.parse(cmd, adminOp).getContext().getCommand() != null,
                        "OP Admin must be permitted: " + cmd);
            }
            helper.assertTrue(dispatcher.parse("amcp character list", aliceNonOp).getContext().getCommand() != null,
                    "Non-OP Alice must be allowed read-only /amcp character list");

            // Non-OP config & skin payloads must safely reject without throwing
            AmcpConfigService.apply(alice, new SaveConfigPayload(
                    "XiaoJing", "https://evil.invalid", "evil", "bad", "evil"));
            AmcpConfigService.addSkin(alice, new AddSkinPayload(
                    "XiaoJing", "evil.png", new byte[]{1, 2, 3}));

            // C. Tier-1 Vision multi-player sender spoofing guard
            EventJournal journal = new EventJournal();
            ServerPlayer boundXiaoJing = xiaoJing;
            VisionService vision = new VisionService(new CharacterContext() {
                @Override public String name() { return "XiaoJing"; }
                @Override public long tick() { return 1L; }
                @Override public ServerPlayer body() { return boundXiaoJing; }
                @Override public IntentArbiter arbiter() { return null; }
                @Override public SafetyGovernor safety() { return null; }
                @Override public BodyResourceLock resourceLock() { return new BodyResourceLock(); }
                @Override public EventJournal journal() { return journal; }
                @Override public PuppetDriver driver() { return null; }
                @Override public com.player2.playerengine.PlayerEngineController controller() { return null; }
                @Override public boolean building() { return false; }
                @Override public void speak(String line, int delayTicks) {}
                @Override public void interruptSpeech() {}
                @Override public VisionService vision() { return null; }
            });
            UUID reqId = UUID.randomUUID();
            setField(vision, "pendingFrameId", reqId);
            setField(vision, "pendingFrameTarget", admin.getUUID());

            vision.onFrame(bob, new VisionFramePayload(
                    reqId, "XiaoJing", true, "spoof", new byte[]{(byte) 0x89, 'P', 'N', 'G'}));

            helper.assertTrue(reqId.equals(getField(vision, "pendingFrameId")),
                    "Spoofed frame from non-target player Bob must not clear pendingFrameId");
            boolean sawUnexpected = journal.recent(5).stream()
                    .anyMatch(e -> e.kind() == EventKind.VISION_FAILED
                            && e.detail().contains("unexpected vision frame"));
            helper.assertTrue(sawUnexpected, "Spoofed vision frame must be journaled as VISION_FAILED");

            helper.succeed();
        } catch (ReflectiveOperationException e) {
            helper.fail("Reflection failure in env4 vision spoof check: " + e);
        } finally {
            registry.clear();
            for (ServerPlayer sp : new ServerPlayer[]{xiaoJing, lingLing, alice, bob, admin}) {
                if (sp != null) sp.kill();
            }
        }
    }

    @GameTest(template = "platform", timeoutTicks = 80, batch = "amcp_env4_multiplayer_chest")
    public static void env4DualBotsSharedChestConcurrencyAndReflexIsolation(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();
        // Ensure clean flat floor & clear reach around (5, 2, 5)
        for (int x = 3; x <= 7; x++) {
            for (int z = 3; z <= 7; z++) {
                helper.setBlock(new BlockPos(x, 1, z), Blocks.STONE);
                helper.setBlock(new BlockPos(x, 2, z), Blocks.AIR);
                helper.setBlock(new BlockPos(x, 3, z), Blocks.AIR);
            }
        }
        BlockPos relChest = new BlockPos(5, 2, 5);
        helper.setBlock(relChest, Blocks.CHEST);
        BlockPos chestPos = helper.absolutePos(relChest);

        ServerPlayer botA = null;
        ServerPlayer botB = null;
        try {
            botA = spawnSimPlayer(helper, level, server, "E4ChestA", new Vec3(4.5, 2.0, 5.5));
            botB = spawnSimPlayer(helper, level, server, "E4ChestB", new Vec3(6.5, 2.0, 5.5));
            botA.getInventory().clearContent();
            botB.getInventory().clearContent();

            ChestBlockEntity chest = (ChestBlockEntity) level.getBlockEntity(chestPos);
            helper.assertTrue(chest != null, "Expected shared ChestBlockEntity at " + chestPos);
            chest.setItem(0, new ItemStack(Items.OAK_PLANKS, 64));
            chest.setItem(1, new ItemStack(Items.IRON_INGOT, 16));
            botB.getInventory().add(new ItemStack(Items.COBBLESTONE, 32));

            AmcpContainer.TransferOutcome w = AmcpContainer.withdrawFrom(botA, chestPos, "minecraft:oak_planks", 16);
            helper.assertTrue(w.ok(), "Bot A withdraw from shared chest failed: " + w.message());

            AmcpContainer.TransferOutcome s = AmcpContainer.storeInto(botB, chestPos, "minecraft:cobblestone", 16);
            helper.assertTrue(s.ok(), "Bot B store into shared chest failed: " + s.message());

            AmcpContainer.ReadOutcome report = AmcpContainer.readContainerReport(botA, chestPos);
            helper.assertTrue(report.ok(), "Container report after concurrent ops failed: " + report.message());
            helper.assertFalse(report.message().contains("[机器槽位:"),
                    "Shared plain chest must not emit machine-slot breakdown noise");

            Map<String, Integer> chestMap = report.contents();
            helper.assertTrue(Integer.valueOf(48).equals(chestMap.get("minecraft:oak_planks")),
                    "Chest oak_planks expected 48, got " + chestMap.get("minecraft:oak_planks"));
            helper.assertTrue(Integer.valueOf(16).equals(chestMap.get("minecraft:iron_ingot")),
                    "Chest iron_ingot expected 16, got " + chestMap.get("minecraft:iron_ingot"));
            helper.assertTrue(Integer.valueOf(16).equals(chestMap.get("minecraft:cobblestone")),
                    "Chest cobblestone expected 16, got " + chestMap.get("minecraft:cobblestone"));

            helper.assertTrue(Integer.valueOf(16).equals(
                    AmcpContainer.inventorySummary(botA).get("minecraft:oak_planks")),
                    "Bot A inventory should hold 16 withdrawn oak_planks");
            helper.assertTrue(Integer.valueOf(16).equals(
                    AmcpContainer.inventorySummary(botB).get("minecraft:cobblestone")),
                    "Bot B inventory should retain 16 cobblestone");

            helper.assertTrue(ReflexWords.match("停下") == ReflexWords.Action.STOP,
                    "Reflex word '停下' must match STOP");
            helper.assertTrue(ReflexWords.match("stop") == ReflexWords.Action.STOP,
                    "Reflex word 'stop' must match STOP");
            helper.assertTrue(ReflexWords.match("先别停下") == null,
                    "Conversational exception '先别停下' must not false-trigger STOP");

            helper.succeed();
        } finally {
            for (ServerPlayer sp : new ServerPlayer[]{botA, botB}) {
                if (sp != null) sp.kill();
            }
        }
    }

    private static ServerPlayer spawnSimPlayer(
            GameTestHelper helper, ServerLevel level, MinecraftServer server, String name, Vec3 relPos) {
        Vec3 abs = helper.absoluteVec(relPos);
        boolean created = FakePlayer.createFake(server, name, abs, Vec2.ZERO, level, GameType.SURVIVAL, false);
        ServerPlayer sp = server.getPlayerList().getPlayerByName(name);
        helper.assertTrue(created && sp != null, "Failed to spawn simulated player " + name);
        return sp;
    }

    private static void setField(Object target, String fieldName, Object value) throws ReflectiveOperationException {
        Field f = target.getClass().getDeclaredField(fieldName);
        f.setAccessible(true);
        f.set(target, value);
    }

    private static Object getField(Object target, String fieldName) throws ReflectiveOperationException {
        Field f = target.getClass().getDeclaredField(fieldName);
        f.setAccessible(true);
        return f.get(target);
    }
}
