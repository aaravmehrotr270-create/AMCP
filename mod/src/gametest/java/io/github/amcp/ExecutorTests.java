package io.github.amcp;

import dev.anvilcraft.rg.sd.entity.FakePlayer;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.Map;
import java.util.UUID;

/** v15 Phase 3: postcondition reads real inventory; deadline/UNKNOWN are typed. */
@GameTestHolder(AMCP.MODID)
@PrefixGameTestTemplate(false)
public final class ExecutorTests {

    @GameTest(template = "platform", timeoutTicks = 200, batch = "amcp_executor_inventory")
    public static void postconditionReadsRealInventory(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(2.5, 2.0, 2.5));
        String name = "AMCPExecutor";
        ServerPlayer[] bound = {null};

        boolean accepted = FakePlayer.createFake(server, name, spawn, Vec2.ZERO,
                helper.getLevel(), GameType.SURVIVAL, false, fake -> {
                    bound[0] = fake;
                    AMCP.REGISTRY.bind(fake, ServerHooks.BOT_NAME, true);
                    fake.getInventory().clearContent();
                    fake.getInventory().setItem(0, new ItemStack(Items.STONE, 5));
                });
        helper.assertTrue(accepted, "could not create SiliconeDolls executor body");
        helper.succeedWhen(() -> {
            helper.assertTrue(AMCP.REGISTRY.primary().mineActuator() != null, "executor is missing");
            Intent enough = Intent.command(Intent.Kind.MINE, "test.postcondition", 40,
                    Map.of("item", "stone", "target", 5), "inventory stone >= 5", Long.MAX_VALUE);
            Intent shortIntent = Intent.command(Intent.Kind.MINE, "test.postcondition", 40,
                    Map.of("item", "stone", "target", 6), "inventory stone >= 6", Long.MAX_VALUE);
            helper.assertTrue(AMCP.REGISTRY.primary().mineActuator().postcondition(enough),
                    "postcondition did not see the real inventory");
            helper.assertTrue(!AMCP.REGISTRY.primary().mineActuator().postcondition(shortIntent),
                    "postcondition accepted a short inventory");
            AMCP.REGISTRY.remove(bound[0].getUUID());
        });
    }

    @GameTest(template = "platform", timeoutTicks = 200, batch = "amcp_executor_pickup")
    public static void pickupWalksToDroppedItemAndCollectsIt(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(2.5, 2.0, 2.5));
        ServerPlayer[] bound = {null};
        boolean accepted = FakePlayer.createFake(server, "AMCPPickup", spawn, Vec2.ZERO,
                helper.getLevel(), GameType.SURVIVAL, false, fake -> {
                    bound[0] = fake;
                    AMCP.REGISTRY.bind(fake, ServerHooks.BOT_NAME, true);
                    fake.getInventory().clearContent();
                });
        helper.assertTrue(accepted, "could not create SiliconeDolls pickup body");
        helper.onEachTick(() -> AMCP.REGISTRY.tickServer());

        helper.runAfterDelay(5, () -> {
            var bot = bound[0];
            var level = helper.getLevel();
            var drop = new net.minecraft.world.entity.item.ItemEntity(level,
                    bot.getX() + 1.2, bot.getY() + 0.2, bot.getZ(), new ItemStack(Items.DIAMOND, 3));
            drop.setNoPickUpDelay();
            level.addFreshEntity(drop);

            var result = AMCP.REGISTRY.primary().pickup(8);

            helper.succeedWhen(() -> {
                int have = bot.getInventory().countItem(Items.DIAMOND);
                helper.assertTrue(have >= 3, "pickup did not collect the drop: have=" + have
                        + " result=" + result.summary());
                AMCP.REGISTRY.remove(bot.getUUID());
            });
        });
    }

    @GameTest(template = "empty", timeoutTicks = 20, batch = "amcp_executor_unknown")
    public static void deadlineAndUnknownAreTyped(GameTestHelper helper) {
        Intent noDeadline = new Intent(UUID.randomUUID(), Intent.Kind.MINE, "test", 40,
                Map.of(), "test complete");
        helper.assertTrue(noDeadline.deadlineTicks() == Long.MAX_VALUE,
                "missing deadline should mean no deadline");

        Intent deadline = new Intent(UUID.randomUUID(), Intent.Kind.MINE, "test", 40,
                Map.of(), "test complete", 123);
        helper.assertTrue(deadline.deadlineTicks() == 123, "deadline was not retained");

        IntentResult unknown = IntentResult.unknown(deadline, "after_ms=20000");
        helper.assertTrue(unknown.status() == IntentResult.Status.UNKNOWN,
                "UNKNOWN status missing: " + unknown.summary());
        helper.assertTrue(unknown.summary().contains("UNKNOWN"),
                "UNKNOWN summary is wrong: " + unknown.summary());
        helper.succeed();
    }
}
