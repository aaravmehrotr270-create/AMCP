package io.github.amcp;

import dev.anvilcraft.rg.sd.entity.FakePlayer;
import io.github.amcp.snapshot.EventKind;
import io.github.amcp.snapshot.JournalEvent;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.List;
import java.util.Map;

/**
 * vx1 §7.4/§7.6: a turn consumes the journal exactly once. Every row appears in
 * exactly one turn, and the cursor is visible for /amcp debug.
 */
@GameTestHolder(AMCP.MODID)
@PrefixGameTestTemplate(false)
public final class JournalCursorTests {

    @GameTest(template = "empty", timeoutTicks = 40, batch = "amcp_journal_cursor")
    public static void cursorConsumesEachEventExactlyOnce(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(1.5, 2.0, 1.5));
        ServerPlayer[] bound = {null};
        boolean accepted = FakePlayer.createFake(server, "AMCPJournalCursor", spawn, Vec2.ZERO,
                helper.getLevel(), GameType.SURVIVAL, false, fake -> {
                    bound[0] = fake;
                    AMCP.REGISTRY.bind(fake, ServerHooks.BOT_NAME, true);
                });
        helper.assertTrue(accepted, "journal cursor body was not accepted");

        helper.runAfterDelay(2, () -> {
            CharacterRuntime runtime = AMCP.REGISTRY.primary();
            helper.assertTrue(runtime != null, "runtime was not bound");
            runtime.journal().clear();
            runtime.perception().event(EventKind.HOST_CHAT, "one", Map.of("text", "one"));
            runtime.perception().event(EventKind.HOST_CHAT, "two", Map.of("text", "two"));

            List<JournalEvent> first = runtime.takeJournalTurn();
            helper.assertTrue(first.size() == 2, "first turn saw " + first.size() + " rows");
            helper.assertTrue(first.get(0).seq() == 1 && first.get(1).seq() == 2,
                    "first turn seqs are wrong: " + first);
            helper.assertTrue(runtime.journalCursor() == 2,
                    "cursor did not advance to 2: " + runtime.journalCursor());

            runtime.perception().event(EventKind.HOST_CHAT, "three", Map.of("text", "three"));
            List<JournalEvent> second = runtime.takeJournalTurn();
            helper.assertTrue(second.size() == 1 && second.get(0).seq() == 3,
                    "second turn saw " + second);
            helper.assertTrue(runtime.journalCursor() == 3,
                    "cursor did not advance to 3: " + runtime.journalCursor());

            List<JournalEvent> third = runtime.takeJournalTurn();
            helper.assertTrue(third.isEmpty(), "a third turn re-read rows: " + third);
            helper.assertTrue(runtime.journalCursor() == 3,
                    "idle turn moved the cursor: " + runtime.journalCursor());

            AMCP.REGISTRY.remove(bound[0].getUUID());
            helper.succeed();
        });
    }

    @GameTest(template = "empty", timeoutTicks = 40, batch = "amcp_journal_cursor_split")
    public static void chatAndWorkerLanesHaveIndependentJournalCursors(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(1.5, 2.0, 1.5));
        ServerPlayer[] bound = {null};
        boolean accepted = FakePlayer.createFake(server, "AMCPJournalSplit", spawn, Vec2.ZERO,
                helper.getLevel(), GameType.SURVIVAL, false, fake -> {
                    bound[0] = fake;
                    AMCP.REGISTRY.bind(fake, ServerHooks.BOT_NAME, true);
                });
        helper.assertTrue(accepted, "journal split body was not accepted");

        helper.runAfterDelay(2, () -> {
            CharacterRuntime runtime = AMCP.REGISTRY.primary();
            helper.assertTrue(runtime != null, "runtime was not bound");
            runtime.journal().clear();
            runtime.perception().event(EventKind.HOST_CHAT, "hi", Map.of("text", "hi"));

            List<JournalEvent> chatEvents = runtime.takeJournalTurn(true);
            helper.assertTrue(chatEvents.size() == 1, "chat lane should see 1 event, got " + chatEvents.size());
            helper.assertTrue(runtime.chatJournalCursor() == 1 && runtime.journalCursor() == 0,
                    "chat read must not advance worker cursor");

            List<JournalEvent> workerEvents = runtime.takeJournalTurn(false);
            helper.assertTrue(workerEvents.size() == 1, "worker lane must still see event independently, got " + workerEvents.size());
            helper.assertTrue(runtime.journalCursor() == 1, "worker cursor should now advance to 1");

            helper.assertTrue(runtime.takeJournalTurn(true).isEmpty(), "chat second read should be empty");
            helper.assertTrue(runtime.takeJournalTurn(false).isEmpty(), "worker second read should be empty");

            AMCP.REGISTRY.remove(bound[0].getUUID());
            helper.succeed();
        });
    }
}
