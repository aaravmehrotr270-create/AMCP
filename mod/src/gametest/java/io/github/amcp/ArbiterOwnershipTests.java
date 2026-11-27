package io.github.amcp;

import dev.anvilcraft.rg.sd.entity.FakePlayer;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * vx1 §6.6: exactly one owner, the priority ladder, the sticky build rule, and
 * one INTENT_STARTED / INTENT_FINISHED journal row per intent with matching ids.
 */
@GameTestHolder(AMCP.MODID)
@PrefixGameTestTemplate(false)
public final class ArbiterOwnershipTests {

    @GameTest(template = "empty", timeoutTicks = 60, batch = "amcp_arbiter_ownership")
    public static void oneOwnerStickyBuildAndMatchingJournalRows(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(1.5, 2.0, 1.5));
        ServerPlayer[] bound = {null};
        boolean accepted = FakePlayer.createFake(server, "AMCPArbiterOwner", spawn, Vec2.ZERO,
                helper.getLevel(), GameType.SURVIVAL, false, fake -> {
                    bound[0] = fake;
                    AMCP.REGISTRY.bind(fake, ServerHooks.BOT_NAME, true);
                });
        helper.assertTrue(accepted, "arbiter ownership body was not accepted");

        helper.runAfterDelay(2, () -> {
            CharacterRuntime runtime = AMCP.REGISTRY.primary();
            helper.assertTrue(runtime != null, "runtime was not bound");

            // SAFETY (100) owns the body.
            Intent safety = Intent.safety("test");
            IntentResult safetyResult = runtime.submit(safety);
            helper.assertTrue(safetyResult.isAccepted(), "safety was not accepted");
            helper.assertTrue(runtime.arbiter().active() != null
                    && runtime.arbiter().active().id().equals(safety.id()),
                    "safety is not the single owner");
            runtime.cancelIntent("test.cancel");

            // BUILD (40) owns the body next.
            Intent build = Intent.autonomous(Intent.Kind.BUILD, "test.build",
                    Map.of("query", "no such schematic", "x", 0, "y", 0, "z", 0),
                    "region matches schematic", Intent.deadlineFor(Intent.Kind.BUILD, 0));
            IntentResult buildResult = runtime.submit(build);
            helper.assertTrue(buildResult.isAccepted(), "build was not accepted");
            helper.assertTrue(runtime.arbiter().active() != null
                    && runtime.arbiter().active().id().equals(build.id()),
                    "build is not the single owner");

            // A collect of the same priority may not replace a sticky build.
            Intent mineWhileBuilding = Intent.autonomous(Intent.Kind.MINE, "test.collect",
                    Map.of("item", "minecraft:stone"), "inventory stone >= 1",
                    Intent.deadlineFor(Intent.Kind.MINE, 0));
            IntentResult rejected = runtime.submit(mineWhileBuilding);
            helper.assertTrue(rejected.status() == IntentResult.Status.FAILED,
                    "equal-priority collect was not rejected: " + rejected.summary());
            helper.assertTrue(rejected.reason().contains("LOWER_PRIORITY")
                    && rejected.reason().contains("BUILD"),
                    "rejection lost the active kind: " + rejected.reason());
            helper.assertTrue(runtime.arbiter().active().id().equals(build.id()),
                    "sticky build lost the body to an equal-priority submit");

            // A social MOVE (60) preempts the build and names itself in the result.
            Intent move = Intent.command(Intent.Kind.MOVE, "test.move", 60,
                    Map.of("player", "NoSuchPlayer"), "within 4 blocks",
                    Intent.deadlineFor(Intent.Kind.MOVE, 0));
            IntentResult moveResult = runtime.submit(move);
            helper.assertTrue(moveResult.isAccepted(), "move was not accepted");
            helper.assertTrue(runtime.arbiter().active().id().equals(move.id()),
                    "move is not the single owner");
            IntentResult lost = runtime.arbiter().resultOf(build.id());
            helper.assertTrue(lost != null && lost.status() == IntentResult.Status.PREEMPTED,
                    "preempted build has no PREEMPTED result: " + lost);
            helper.assertTrue(("by=" + move.id()).equals(lost.reason()),
                    "PREEMPTED result does not name the winner: " + lost.reason());

            // IDLE (10) loses to the active move.
            Intent idle = new Intent(UUID.randomUUID(), Intent.Kind.IDLE, "test.idle", 10,
                    Map.of(), "idle", Intent.deadlineFor(Intent.Kind.IDLE, 0));
            helper.assertTrue(runtime.submit(idle).status() == IntentResult.Status.FAILED,
                    "an idle intent stole the body");
            runtime.cancelIntent("test.cancel");

            // MINE owns the body once nothing else does.
            Intent mine = Intent.autonomous(Intent.Kind.MINE, "test.collect",
                    Map.of("item", "minecraft:stone"), "inventory stone >= 1",
                    Intent.deadlineFor(Intent.Kind.MINE, 0));
            IntentResult mineResult = runtime.submit(mine);
            helper.assertTrue(mineResult.isAccepted(), "collect was not accepted");
            helper.assertTrue(runtime.arbiter().active().id().equals(mine.id()),
                    "collect is not the single owner");
            runtime.cancelIntent("test.end");

            Map<String, Integer> started = countByIntent(runtime, io.github.amcp.snapshot.EventKind.INTENT_STARTED);
            Map<String, Integer> finished = countByIntent(runtime, io.github.amcp.snapshot.EventKind.INTENT_FINISHED);
            helper.assertTrue(started.keySet().equals(finished.keySet()),
                    "started/finished ids differ: started=" + started + " finished=" + finished);
            for (Map.Entry<String, Integer> entry : started.entrySet()) {
                helper.assertTrue(entry.getValue() == 1,
                        "intent " + entry.getKey() + " started " + entry.getValue() + " times");
                helper.assertTrue(finished.get(entry.getKey()) == 1,
                        "intent " + entry.getKey() + " finished " + finished.get(entry.getKey()) + " times");
            }
            helper.assertTrue(started.size() == 4,
                    "expected one start+finish pair per owning intent, got " + started.size());

            AMCP.REGISTRY.remove(bound[0].getUUID());
            helper.succeed();
        });
    }

    private static Map<String, Integer> countByIntent(CharacterRuntime runtime, io.github.amcp.snapshot.EventKind kind) {
        Map<String, Integer> counts = new HashMap<>();
        for (var event : runtime.journal().recent(64)) {
            if (kind.equals(event.kind())) {
                String detail = event.detail();
                int idAt = detail.indexOf("id=");
                if (idAt < 0) continue;
                String id = detail.substring(idAt + 3).split("[ ]")[0];
                counts.merge(id, 1, Integer::sum);
            }
        }
        return counts;
    }
}
