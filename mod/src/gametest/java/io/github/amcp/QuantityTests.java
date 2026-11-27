package io.github.amcp;

import io.github.amcp.exec.MineActuator;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.Map;

/** v14 D6: "get N more" is converted once, and completion reads the real inventory. */
@GameTestHolder(AMCP.MODID)
@PrefixGameTestTemplate(false)
public final class QuantityTests {
    @GameTest(template = "empty", timeoutTicks = 20)
    public void targetCountAddsInventory(GameTestHelper helper) {
        helper.assertTrue(MineActuator.targetCount(2, 5) == 7, "2 + 5");
        helper.assertTrue(MineActuator.targetCount(0, 3) == 3, "0 + 3");
        helper.assertTrue(MineActuator.targetCount(-1, 5) == 5, "unreadable inventory falls back to N");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 20)
    public void quantityResultUsesFinalInventory(GameTestHelper helper) {
        Intent intent = Intent.autonomous(Intent.Kind.MINE, "test.quantity", Map.of(), "inventory >= target", Long.MAX_VALUE);

        IntentResult ok = MineActuator.quantityResult(intent, 7, 7);
        helper.assertTrue(ok.status() == IntentResult.Status.SUCCEEDED, ok.summary());

        IntentResult shortfall = MineActuator.quantityResult(intent, 5, 7);
        helper.assertTrue(shortfall.status() == IntentResult.Status.PARTIAL, shortfall.summary());
        helper.assertTrue(shortfall.have() == 5 && shortfall.wanted() == 7,
                "PARTIAL must carry have/wanted: " + shortfall.summary());

        IntentResult failed = MineActuator.quantityResult(intent, -1, 7);
        helper.assertTrue(failed.status() == IntentResult.Status.FAILED, failed.summary());
        helper.succeed();
    }
}
