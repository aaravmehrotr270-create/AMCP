package io.github.amcp;

import dev.anvilcraft.rg.sd.entity.FakePlayer;
import io.github.amcp.build.BuildAnalyzer;
import io.github.amcp.build.BuildService;
import io.github.amcp.build.MaterialPlan;
import io.github.amcp.build.SchematicResolver;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.List;
import java.util.Map;

/**
 * vx1 §6.4/§6.6: a build is an intent. A stray collect cannot take the body, and
 * SAFETY preemption stops the build with a typed PREEMPTED result.
 */
@GameTestHolder(AMCP.MODID)
@PrefixGameTestTemplate(false)
public final class BuildIsAnIntentTests {

    @GameTest(template = "scaffold_arena", timeoutTicks = 120, batch = "amcp_build_intent")
    public static void buildOwnsTheBodyUntilSafetyPreemptsIt(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        var level = helper.getLevel();
        Vec3 spawn = helper.absoluteVec(new Vec3(1.5, 2.0, 1.5));
        BlockPos origin = helper.absolutePos(new BlockPos(1, 2, 1));
        ServerPlayer[] bound = {null};

        BuildService service = new BuildService(new SchematicResolver(null));
        var resolved = service.resolve("build me a small shelter");
        helper.assertTrue(resolved.isPresent(), "procedural shelter did not resolve");
        MaterialPlan bill = BuildAnalyzer.analyze(resolved.get().schematic(), level, origin);

        boolean accepted = FakePlayer.createFake(server, "AMCPBuildIntent", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bound[0] = fake;
                    AMCP.REGISTRY.bind(fake, ServerHooks.BOT_NAME, true);
                    fillInventory(fake, bill);
                });
        helper.assertTrue(accepted, "build intent body was not accepted");
        helper.onEachTick(() -> AMCP.REGISTRY.tickServer());

        helper.runAfterDelay(3, () -> {
            CharacterRuntime runtime = AMCP.REGISTRY.primary();
            helper.assertTrue(runtime != null, "runtime was not bound");
            Intent buildIntent = Intent.autonomous(Intent.Kind.BUILD, "mind.build",
                    Map.of("query", "build me a small shelter",
                            "x", origin.getX(), "y", origin.getY(), "z", origin.getZ()),
                    "region matches schematic", Intent.deadlineFor(Intent.Kind.BUILD, 0));
            IntentResult build = runtime.submit(buildIntent);
            helper.assertTrue(build.isAccepted(), "build was not accepted: " + build.summary());
            helper.assertTrue(runtime.arbiter().status().contains("intent=BUILD"),
                    "debug status does not show the build: " + runtime.arbiter().status());
            helper.assertTrue(runtime.arbiter().active() != null
                    && runtime.arbiter().active().id().equals(buildIntent.id()),
                    "build is not the owner");

            Intent pickup = Intent.autonomous(Intent.Kind.MINE, "mind.pickup",
                    Map.of("radius", 8), "no dropped items", Intent.deadlineFor(Intent.Kind.MINE, 0));
            IntentResult pickupResult = runtime.submit(pickup);
            helper.assertTrue(pickupResult.status() == IntentResult.Status.FAILED,
                    "pickup stole a running build: " + pickupResult.summary());
            helper.assertTrue(pickupResult.reason().contains("BUILD"),
                    "pickup rejection lost the active kind: " + pickupResult.reason());
            helper.assertTrue(runtime.arbiter().active().id().equals(buildIntent.id()),
                    "build lost the body to a pickup");

            bound[0].setHealth(4.0f);
            var zombie = helper.spawnWithNoFreeWill(EntityType.ZOMBIE,
                    new Vec3(1.0, 2.0, 2.5));
            zombie.setNoAi(true);
            zombie.setTarget(bound[0]);

            helper.succeedWhen(() -> {
                IntentResult finished = runtime.arbiter().resultOf(buildIntent.id());
                helper.assertTrue(finished != null
                                && finished.status() == IntentResult.Status.PREEMPTED,
                        "build did not end PREEMPTED: " + finished);
                helper.assertTrue(finished.reason().startsWith("by="),
                        "PREEMPTED result does not name the winner: " + finished.reason());
                helper.assertTrue(runtime.arbiter().active() != null
                                && runtime.arbiter().active().kind() == Intent.Kind.SAFETY,
                        "safety does not own the body after preemption");
                boolean interrupted = runtime.journal().recent(64).stream()
                        .anyMatch(event -> io.github.amcp.snapshot.EventKind.BUILD_RESULT.equals(event.kind())
                        && "interrupted".equals(event.data().get("status")));
                helper.assertTrue(interrupted,
                        "build interruption was not journaled (plan persistence evidence)");
                helper.assertTrue(!runtime.driver().baritone().getBuilderProcess().isActive(),
                        "BuilderProcess remained active after SAFETY preemption");
                AMCP.REGISTRY.remove(bound[0].getUUID());
            });
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 120, batch = "amcp_build_intent")
    public static void buildToolReportsMissingMaterialsAndZombieIsolatesCompanion(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        var level = helper.getLevel();
        Vec3 spawnA = helper.absoluteVec(new Vec3(1.5, 2.0, 1.5));
        Vec3 spawnB = helper.absoluteVec(new Vec3(35.5, 2.0, 1.5));
        BlockPos origin = helper.absolutePos(new BlockPos(1, 2, 1));
        ServerPlayer[] bodies = {null, null};

        BuildService service = new BuildService(new SchematicResolver(null));
        var resolved = service.resolve("棚子");
        helper.assertTrue(resolved.isPresent(), "procedural shelter did not resolve for 棚子");
        MaterialPlan bill = BuildAnalyzer.analyze(resolved.get().schematic(), level, origin);

        boolean acceptedA = FakePlayer.createFake(server, "AMCPBuildIsoA", spawnA, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bodies[0] = fake);
        boolean acceptedB = FakePlayer.createFake(server, "AMCPBuildIsoB", spawnB, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bodies[1] = fake);
        helper.assertTrue(acceptedA && acceptedB, "failed to create A/B test bodies");

        CharacterRuntime runtimeA = new CharacterRuntime(bodies[0], "AMCPBuildIsoA", "A", false);
        CharacterRuntime runtimeB = new CharacterRuntime(bodies[1], "AMCPBuildIsoB", "B", false);
        bodies[0].getInventory().clearContent();
        bodies[1].getInventory().clearContent();

        var missingReply = java.util.concurrent.CompletableFuture.supplyAsync(
                () -> runtimeA.startBuildFromTool("棚子", origin.getX(), origin.getY(), origin.getZ()));

        helper.runAfterDelay(2, () -> {
            runtimeA.tick(1);
            runtimeB.tick(1);
            String missingText = missingReply.join();
            helper.assertTrue(missingText.contains("NO_MATERIALS"),
                    "missing materials did not surface from tool: " + missingText);
            helper.assertTrue(missingText.contains("oak_planks"),
                    "missing item id absent from tool result: " + missingText);
            helper.assertTrue(runtimeA.activeBuild() == null,
                    "failed NO_MATERIALS build opened a session");

            fillInventory(bodies[0], bill);
            var startReply = java.util.concurrent.CompletableFuture.supplyAsync(
                    () -> runtimeA.startBuildFromTool("棚子", origin.getX(), origin.getY(), origin.getZ()));

            helper.runAfterDelay(2, () -> {
                runtimeA.tick(2);
                runtimeB.tick(2);
                String startText = startReply.join();
                helper.assertTrue(startText.startsWith("build started:"),
                        "valid build did not report started: " + startText);
                helper.assertTrue(runtimeA.activeBuild() != null, "build session did not start");

                bodies[0].setHealth(4.0f);
                var zombie = helper.spawnWithNoFreeWill(EntityType.ZOMBIE, new Vec3(1.0, 2.0, 2.5));
                zombie.setNoAi(true);
                zombie.setTarget(bodies[0]);
                runtimeA.tick(3);
                runtimeB.tick(3);

                helper.assertTrue(runtimeA.arbiter().active() != null
                                && runtimeA.arbiter().active().kind() == Intent.Kind.SAFETY,
                        "A did not enter SAFETY when zombie arrived");
                helper.assertTrue(!runtimeA.driver().baritone().getBuilderProcess().isActive(),
                        "A BuilderProcess stayed active during SAFETY");
                helper.assertTrue(runtimeB.safety().state() == SafetyGovernor.State.NORMAL,
                        "B safety affected by A's zombie: " + runtimeB.safety().state());
                helper.assertTrue(runtimeB.arbiter().active() == null,
                        "B arbiter affected by A's build/zombie: " + runtimeB.arbiter().active());
                helper.assertTrue(runtimeB.pendingSpeechCount() == 0,
                        "B queued speech from A's build/zombie");

                runtimeA.dispose();
                runtimeB.dispose();
                helper.succeed();
            });
        });
    }

    /** Fill the real inventory so the material gate of the procedural plan passes. */
    private static void fillInventory(ServerPlayer bot, MaterialPlan bill) {
        bot.getInventory().clearContent();
        int slot = 0;
        for (Map.Entry<String, Integer> entry : bill.required().entrySet()) {
            var item = BuiltInRegistries.ITEM.get(ResourceLocation.parse(entry.getKey()));
            if (item == null) return;
            int remaining = entry.getValue();
            while (remaining > 0 && slot < 36) {
                int stack = Math.min(64, remaining);
                bot.getInventory().setItem(slot++, new ItemStack(item, stack));
                remaining -= stack;
            }
        }
    }
}
