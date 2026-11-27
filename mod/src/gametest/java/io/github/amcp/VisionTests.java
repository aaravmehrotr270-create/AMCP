package io.github.amcp;

import dev.anvilcraft.rg.sd.entity.FakePlayer;
import io.github.amcp.vision.HeadlessSceneScan;
import io.github.amcp.vision.SceneReport;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.Map;

/**
 * vx1 §8.3/§8.5/§8.9: Tier 0 scene scan, aim-before-capture, and the honest
 * failure when a look target cannot be reached. No client, no model.
 */
@GameTestHolder(AMCP.MODID)
@PrefixGameTestTemplate(false)
public final class VisionTests {

    @GameTest(template = "platform", timeoutTicks = 80, batch = "amcp_vision_wall")
    public static void sceneScanSeesWallNotBehindIt(GameTestHelper helper) {
        BlockPos origin = helper.absolutePos(new BlockPos(1, 2, 1));
        for (int x = -1; x <= 1; x++) {
            for (int y = 0; y <= 3; y++) {
                helper.setBlock(new BlockPos(1 + x, 2 + y, 3), Blocks.STONE);
            }
        }
        helper.setBlock(new BlockPos(1, 3, 4), Blocks.DIAMOND_ORE);
        ServerPlayer[] bot = spawn(helper, "AMCPVisionWall", origin);
        helper.runAfterDelay(8, () -> {
            SceneReport report = scan(bot[0], 0f, 0f);
            helper.assertTrue(!report.hits().isEmpty(), "scan produced no hits");
            long stone = report.hits().stream()
                    .filter(hit -> hit.blockId().contains("stone")).count();
            helper.assertTrue(stone > 20, "wall not seen as stone: " + stone);
            boolean leaked = report.hits().stream()
                    .anyMatch(hit -> hit.blockId().contains("diamond_ore"));
            helper.assertTrue(!leaked, "ore behind the wall leaked into the scan");
            helper.assertTrue(report.occluderFraction() > 0.5,
                    "a wall in the face did not register as an occluder: "
                            + report.occluderFraction());
            helper.succeed();
        });
    }

    @GameTest(template = "platform", timeoutTicks = 100, batch = "amcp_vision_host")
    public static void sceneScanFindsTheHost(GameTestHelper helper) {
        BlockPos origin = helper.absolutePos(new BlockPos(1, 2, 1));
        ServerPlayer[] bot = spawn(helper, "AMCPVisionBot", origin);
        ServerPlayer[] host = spawn(helper, "AMCPVisionHost", origin.offset(0, 0, 3));
        helper.runAfterDelay(8, () -> {
            SceneReport report = scan(bot[0], 0f, 0f);
            var player = report.subjects().stream()
                    .filter(subject -> subject.kind() == SceneReport.SubjectKind.PLAYER)
                    .findFirst().orElse(null);
            helper.assertTrue(player != null, "host missing from subjects: " + report.subjects());
            helper.assertTrue(Math.abs(player.distance() - 3.0) < 0.8,
                    "host distance wrong: " + player.distance());
            helper.assertTrue("正前方".equals(player.direction()),
                    "host not straight ahead: " + player.direction());
            helper.succeed();
        });
    }

    @GameTest(template = "platform", timeoutTicks = 80, batch = "amcp_vision_skyline")
    public static void sceneScanSkylineSeesThePillar(GameTestHelper helper) {
        BlockPos origin = helper.absolutePos(new BlockPos(1, 2, 1));
        for (int y = 0; y < 3; y++) {
            helper.setBlock(new BlockPos(1, 2 + y, 3), Blocks.STONE);
        }
        ServerPlayer[] bot = spawn(helper, "AMCPVisionSky", origin);
        helper.runAfterDelay(8, () -> {
            SceneReport report = scan(bot[0], 0f, -25f);
            double maxElevation = 0;
            int tallSectors = 0;
            int lowSectors = 0;
            for (SceneReport.SkylineSector sector : report.skyline()) {
                maxElevation = Math.max(maxElevation, sector.elevationDeg());
                if (sector.elevationDeg() > 10) tallSectors++;
                else lowSectors++;
            }
            helper.assertTrue(maxElevation > 30,
                    "pillar did not raise the skyline: " + maxElevation);
            helper.assertTrue(tallSectors <= 5 && lowSectors >= 11,
                    "skyline is not concentrated: tall=" + tallSectors
                            + " low=" + lowSectors);
            helper.succeed();
        });
    }

    @GameTest(template = "platform", timeoutTicks = 80, batch = "amcp_vision_budget")
    public static void sceneScanIsBudgeted(GameTestHelper helper) {
        BlockPos origin = helper.absolutePos(new BlockPos(1, 2, 1));
        ServerPlayer[] bot = spawn(helper, "AMCPVisionBudget", origin);
        helper.runAfterDelay(8, () -> {
            HeadlessSceneScan job = new HeadlessSceneScan(bot[0],
                    bot[0].level().getGameTime(), 0f, 0f, 70f);
            long worst = 0;
            int ticks = 0;
            while (!job.done() && ticks < 32) {
                long start = System.nanoTime();
                job.advance(HeadlessSceneScan.RAY_BUDGET_PER_TICK);
                worst = Math.max(worst, System.nanoTime() - start);
                ticks++;
            }
            helper.assertTrue(job.done(), "scan did not finish within 32 slices");
            helper.assertTrue(worst < 1_000_000L, "scan slice cost " + worst + " ns");
            helper.assertTrue(ticks <= 8, "scan took " + ticks + " ticks");
            AMCP.LOG.info("[AMCP] §8.3 budget: ticks={} worst_slice={}ns", ticks, worst);
            helper.succeed();
        });
    }

    @GameTest(template = "platform", timeoutTicks = 80, batch = "amcp_vision_yaw")
    public static void sceneScanRespectsYaw(GameTestHelper helper) {
        BlockPos origin = helper.absolutePos(new BlockPos(1, 2, 1));
        for (int x = -1; x <= 1; x++) {
            for (int y = 0; y <= 3; y++) {
                helper.setBlock(new BlockPos(1 + x, 2 + y, 3), Blocks.STONE);
            }
        }
        ServerPlayer[] bot = spawn(helper, "AMCPVisionYaw", origin);
        helper.runAfterDelay(8, () -> {
            SceneReport facing = scan(bot[0], 0f, 0f);
            SceneReport away = scan(bot[0], 180f, 0f);
            long facingNear = facing.hits().stream()
                    .filter(hit -> hit.blockId().contains("stone") && hit.distance() < 2.5)
                    .count();
            long awayNear = away.hits().stream()
                    .filter(hit -> hit.blockId().contains("stone") && hit.distance() < 2.5)
                    .count();
            helper.assertTrue(facing.occluderFraction() > 0.5,
                    "facing the wall was not occluded: " + facing.occluderFraction());
            helper.assertTrue(facingNear > awayNear + 10,
                    "turning around did not open the view: facing=" + facingNear
                            + " away=" + awayNear);
            helper.succeed();
        });
    }

    @GameTest(template = "platform", timeoutTicks = 140, batch = "amcp_vision_look")
    public static void lookThenCaptureAimsFirst(GameTestHelper helper) {
        BlockPos origin = helper.absolutePos(new BlockPos(1, 2, 1));
        ServerPlayer[] bot = new ServerPlayer[1];
        helper.assertTrue(FakePlayer.createFake(helper.getLevel().getServer(), "AMCPLooker",
                        Vec3.atCenterOf(origin), Vec2.ZERO, helper.getLevel(),
                        GameType.SURVIVAL, false, fake -> {
                            bot[0] = fake;
                            fake.setNoGravity(true);
                            fake.setYRot(0);
                            fake.setXRot(0);
                            AMCP.REGISTRY.bind(fake, ServerHooks.BOT_NAME, true);
                        }),
                "looker body was not accepted");
        spawn(helper, "AMCPLookHost", origin.offset(3, 0, 0));

        helper.runAfterDelay(8, () -> {
            CharacterRuntime runtime = AMCP.REGISTRY.primary();
            helper.assertTrue(runtime != null, "runtime was not bound");
            var intent = Intent.command(Intent.Kind.LOOK, "mind.look", 60,
                    Map.of("player", "AMCPLookHost", "closeness", "mid", "capture", "true"),
                    "crosshair within 3 degrees", AMCP.REGISTRY.tick() + 60);
            var accepted = runtime.submit(intent);
            helper.assertTrue(accepted.isAccepted(), "look was not accepted: " + accepted.summary());
            IntentResult done = null;
            for (int i = 0; i < 40 && done == null; i++) {
                AMCP.REGISTRY.tickServer();
                done = runtime.arbiter().resultOf(intent.id());
            }
            helper.assertTrue(done != null, "look never finished");
            helper.assertTrue(done.status() == IntentResult.Status.SUCCEEDED,
                    "look failed: " + done.summary());
            String evidence = done.evidence();
            helper.assertTrue(evidence.contains("capture=tier0"),
                    "no tier-0 capture in evidence: " + evidence);
            int at = evidence.indexOf("aim_error=");
            helper.assertTrue(at >= 0, "evidence lost the aim error: " + evidence);
            double error = Double.parseDouble(evidence.substring(at + 10,
                    evidence.indexOf('°', at)));
            helper.assertTrue(error < 3.0, "capture was not aimed first: " + error);
            SceneReport report = runtime.vision().latest();
            helper.assertTrue(report != null, "no scene report");
            double yawError = Math.abs(wrap(report.yaw() - (-90.0)));
            helper.assertTrue(yawError < 3.5,
                    "captured view does not face the host: " + yawError);
            AMCP.REGISTRY.remove(bot[0].getUUID());
            helper.succeed();
        });
    }

    @GameTest(template = "platform", timeoutTicks = 120, batch = "amcp_vision_forward")
    public static void lookForwardCapturesWithoutATarget(GameTestHelper helper) {
        BlockPos origin = helper.absolutePos(new BlockPos(1, 2, 1));
        ServerPlayer[] bot = new ServerPlayer[1];
        helper.assertTrue(FakePlayer.createFake(helper.getLevel().getServer(), "AMCPViewer",
                        Vec3.atCenterOf(origin), Vec2.ZERO, helper.getLevel(),
                        GameType.SURVIVAL, false, fake -> {
                            bot[0] = fake;
                            fake.setNoGravity(true);
                            AMCP.REGISTRY.bind(fake, ServerHooks.BOT_NAME, true);
                        }),
                "viewer body was not accepted");
        helper.runAfterDelay(8, () -> {
            CharacterRuntime runtime = AMCP.REGISTRY.primary();
            helper.assertTrue(runtime != null, "runtime was not bound");
            var intent = Intent.command(Intent.Kind.LOOK, "mind.look", 60,
                    Map.of("view", "true", "closeness", "mid", "capture", "true"),
                    "crosshair within 3 degrees", AMCP.REGISTRY.tick() + 60);
            var accepted = runtime.submit(intent);
            helper.assertTrue(accepted.isAccepted(), "look was not accepted");
            IntentResult done = null;
            for (int i = 0; i < 30 && done == null; i++) {
                AMCP.REGISTRY.tickServer();
                done = runtime.arbiter().resultOf(intent.id());
            }
            helper.assertTrue(done != null && done.status() == IntentResult.Status.SUCCEEDED,
                    "forward look failed: " + (done == null ? "none" : done.summary()));
            helper.assertTrue(done.evidence().contains("capture=tier0"),
                    "forward look did not capture: " + done.evidence());
            AMCP.REGISTRY.remove(bot[0].getUUID());
            helper.succeed();
        });
    }

    @GameTest(template = "platform", timeoutTicks = 100, batch = "amcp_vision_unreachable")
    public static void lookFailsHonestly(GameTestHelper helper) {
        BlockPos origin = helper.absolutePos(new BlockPos(1, 2, 1));
        ServerPlayer[] bot = new ServerPlayer[1];
        helper.assertTrue(FakePlayer.createFake(helper.getLevel().getServer(), "AMCPFarLooker",
                        Vec3.atCenterOf(origin), Vec2.ZERO, helper.getLevel(),
                        GameType.SURVIVAL, false, fake -> {
                            bot[0] = fake;
                            fake.setNoGravity(true);
                            AMCP.REGISTRY.bind(fake, ServerHooks.BOT_NAME, true);
                        }),
                "far looker body was not accepted");
        spawn(helper, "AMCPFarHost", origin.offset(40, 0, 40));

        helper.runAfterDelay(8, () -> {
            CharacterRuntime runtime = AMCP.REGISTRY.primary();
            helper.assertTrue(runtime != null, "runtime was not bound");
            long capturesBefore = runtime.journal().recent(64).stream()
                    .filter(event -> io.github.amcp.snapshot.EventKind.VISION_CAPTURED
                            .equals(event.kind()))
                    .filter(event -> "look".equals(event.data().get("reason"))).count();
            var intent = Intent.command(Intent.Kind.LOOK, "mind.look", 60,
                    Map.of("player", "AMCPFarHost", "closeness", "close"),
                    "crosshair within 3 degrees", AMCP.REGISTRY.tick() + 60);
            var accepted = runtime.submit(intent);
            helper.assertTrue(accepted.isAccepted(), "look was not accepted");
            IntentResult done = null;
            for (int i = 0; i < 10 && done == null; i++) {
                AMCP.REGISTRY.tickServer();
                done = runtime.arbiter().resultOf(intent.id());
            }
            helper.assertTrue(done != null, "look never finished");
            helper.assertTrue(done.status() == IntentResult.Status.FAILED,
                    "far-away look did not fail: " + done.summary());
            helper.assertTrue("UNREACHABLE".equals(done.reason()),
                    "wrong failure reason: " + done.reason());
            long capturesAfter = runtime.journal().recent(64).stream()
                    .filter(event -> io.github.amcp.snapshot.EventKind.VISION_CAPTURED
                            .equals(event.kind()))
                    .filter(event -> "look".equals(event.data().get("reason"))).count();
            helper.assertTrue(capturesAfter == capturesBefore,
                    "an unreachable look still captured");
            AMCP.REGISTRY.remove(bot[0].getUUID());
            helper.succeed();
        });
    }

    @GameTest(template = "platform", timeoutTicks = 100, batch = "amcp_vision_shape_a")
    public static void lookOutcomeFallsBackToTier0WithoutVisionModel(GameTestHelper helper) {
        BlockPos origin = helper.absolutePos(new BlockPos(1, 2, 1));
        ServerPlayer[] bot = new ServerPlayer[1];
        helper.assertTrue(FakePlayer.createFake(helper.getLevel().getServer(), "AMCPShapeABot",
                        Vec3.atCenterOf(origin), Vec2.ZERO, helper.getLevel(),
                        GameType.SURVIVAL, false, fake -> {
                            bot[0] = fake;
                            fake.setNoGravity(true);
                            AMCP.REGISTRY.bind(fake, ServerHooks.BOT_NAME, true);
                        }),
                "shape-a body was not accepted");
        helper.runAfterDelay(8, () -> {
            CharacterRuntime runtime = AMCP.REGISTRY.primary();
            helper.assertTrue(runtime != null, "runtime was not bound");
            long beforeTick = AMCP.REGISTRY.tick();
            var intent = Intent.command(Intent.Kind.LOOK, "mind.look", 60,
                    Map.of("view", "true", "closeness", "mid", "capture", "true"),
                    "crosshair within 3 degrees", beforeTick + 60);
            var accepted = runtime.submit(intent);
            helper.assertTrue(accepted.isAccepted(), "look was not accepted");
            IntentResult done = null;
            for (int i = 0; i < 30 && done == null; i++) {
                AMCP.REGISTRY.tickServer();
                done = runtime.arbiter().resultOf(intent.id());
            }
            helper.assertTrue(done != null && done.status() == IntentResult.Status.SUCCEEDED,
                    "look failed: " + (done == null ? "none" : done.summary()));
            String outcome = runtime.describeLookOutcome(beforeTick, done);
            helper.assertTrue(outcome.contains("capture=tier0"),
                    "expected Shape A tier0 fallback summary, got: " + outcome);
            helper.assertTrue(runtime.vision().readFrameForCapture(beforeTick) == null,
                    "no client frame should exist in headless GameTest");
            AMCP.REGISTRY.remove(bot[0].getUUID());
            helper.succeed();
        });
    }

    private static SceneReport scan(ServerPlayer bot, float yaw, float pitch) {
        HeadlessSceneScan job = new HeadlessSceneScan(bot, bot.level().getGameTime(),
                yaw, pitch, 70f);
        while (!job.advance(10_000)) {
            // finish synchronously for the deterministic tests
        }
        return job.build();
    }

    private static ServerPlayer[] spawn(GameTestHelper helper, String name, BlockPos pos) {
        ServerPlayer[] body = new ServerPlayer[1];
        helper.assertTrue(FakePlayer.createFake(helper.getLevel().getServer(), name,
                        Vec3.atCenterOf(pos), Vec2.ZERO, helper.getLevel(),
                        GameType.SURVIVAL, false, fake -> {
                            body[0] = fake;
                            fake.setNoGravity(true);
                        }),
                "vision body was not accepted: " + name);
        return body;
    }

    private static double wrap(double degrees) {
        double value = degrees;
        while (value > 180) value -= 360;
        while (value < -180) value += 360;
        return value;
    }
}
