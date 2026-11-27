package io.github.amcp;

import dev.anvilcraft.rg.sd.entity.FakePlayer;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * vx1 §5.3: per-character reflex systems may not observe each other. Two
 * runtimes are built directly over two bodies, A is pushed into DANGER, and B
 * must stay NORMAL with its own arbiter, speech queue and snapshot.
 */
@GameTestHolder(AMCP.MODID)
@PrefixGameTestTemplate(false)
public final class CharacterIsolationTests {

    @GameTest(template = "empty", timeoutTicks = 120, batch = "amcp_isolation")
    public static void dangerInOneCharacterLeavesTheOtherUntouched(GameTestHelper helper) {
        var level = helper.getLevel();
        var server = level.getServer();
        ServerPlayer[] a = {null};
        ServerPlayer[] b = {null};
        Vec3 aStart = helper.absoluteVec(new Vec3(1.5, 2.0, 1.5));
        Vec3 bStart = helper.absoluteVec(new Vec3(4.5, 2.0, 1.5));

        helper.assertTrue(FakePlayer.createFake(server, "AMCPIsoA", aStart, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> a[0] = fake),
                "body A was not accepted");
        helper.assertTrue(FakePlayer.createFake(server, "AMCPIsoB", bStart, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> b[0] = fake),
                "body B was not accepted");

        helper.runAfterDelay(3, () -> {
            helper.assertTrue(a[0] != null && b[0] != null, "bodies did not spawn");
            CharacterRuntime runtimeA = new CharacterRuntime(a[0], "AMCPIsoA", "A", false);
            CharacterRuntime runtimeB = new CharacterRuntime(b[0], "AMCPIsoB", "B", false);

            a[0].getInventory().clearContent();
            a[0].setHealth(4.0f);
            a[0].getFoodData().setFoodLevel(0);
            b[0].setHealth(20.0f);

            var zombie = helper.spawnWithNoFreeWill(EntityType.ZOMBIE, new Vec3(3.0, 2.0, 1.0));
            zombie.setNoAi(true);
            zombie.setTarget(a[0]);

            runtimeA.tick(1);
            helper.assertTrue(runtimeA.safety().state() == SafetyGovernor.State.DANGER,
                    "A did not enter DANGER: " + runtimeA.safety().state());
            helper.assertTrue(runtimeA.arbiter().active() != null
                            && runtimeA.arbiter().active().kind() == Intent.Kind.SAFETY,
                    "A's arbiter does not own the SAFETY intent");
            helper.assertTrue("我饿了，身上没吃的".equals(AmcpChat.lastSaid()),
                    "A did not speak the hungry line: " + AmcpChat.lastSaid());

            // The hazard is gone before B is ticked: B must see none of it.
            zombie.discard();
            runtimeB.tick(1);
            helper.assertTrue(runtimeB.safety().state() == SafetyGovernor.State.NORMAL,
                    "B inherited A's danger: " + runtimeB.safety().state());
            helper.assertTrue(runtimeB.arbiter().active() == null,
                    "B inherited A's intent: " + runtimeB.arbiter().active());
            helper.assertTrue(runtimeB.pendingSpeechCount() == 0,
                    "A's line entered B's speech queue");

            for (long tick = 2; tick <= 9; tick++) {
                runtimeA.tick(tick);
                runtimeB.tick(tick);
            }
            helper.assertTrue(runtimeB.snapshot() != null, "B published no snapshot");
            helper.assertTrue(runtimeA.snapshot() != null, "A published no snapshot");
            helper.assertTrue("NORMAL".equals(runtimeB.snapshot().engine().reflex()),
                    "B's snapshot reports A's safety: " + runtimeB.snapshot().engine().reflex());
            helper.assertTrue("DANGER".equals(runtimeA.snapshot().engine().reflex()),
                    "A's snapshot lost its own safety state");

            long seqBefore = runtimeB.snapshot().seq();
            runtimeA.dispose();
            for (long tick = 10; tick <= 17; tick++) {
                runtimeB.tick(tick);
            }
            helper.assertTrue(runtimeB.ready(), "B stopped being ready after A was disposed");
            helper.assertTrue(runtimeB.snapshot().seq() > seqBefore,
                    "B's snapshot stopped advancing after A was disposed");

            runtimeB.dispose();
            helper.succeed();
        });
    }
}
