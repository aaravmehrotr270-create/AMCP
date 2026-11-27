package io.github.amcp;

import dev.anvilcraft.rg.sd.entity.FakePlayer;
import io.github.amcp.build.BuildPlan;
import io.github.amcp.build.BuildResult;
import io.github.amcp.build.BuildSession;
import io.github.amcp.build.MaterialPlan;
import io.github.amcp.build.ScaffoldPlanner;
import io.github.amcp.build.SimpleSchematic;
import io.github.amcp.memory.BuildPlanMemory;
import io.github.amcp.memory.ContainerMemory;
import io.github.amcp.memory.MemoryService;
import io.github.amcp.memory.MemoryStore;
import io.github.amcp.memory.MemoryTools;
import io.github.amcp.memory.PlaceMemory;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * Phase 9 Memory acceptance gates (v15 Section 14.3 and Section 17):
 * Gate: after restart the bot names its home and a chest's contents, then
 * verifies the chest before using it; a persisted build plan resumes after a death.
 */
@GameTestHolder(AMCP.MODID)
@PrefixGameTestTemplate(false)
public final class MemoryTests {

    @GameTest(template = "platform", timeoutTicks = 140, batch = "amcp_memory_gate")
    public static void acceptanceRestartNamesHomeAndChestAndVerifiesBeforeUse(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        Path dbFile = server.getServerDirectory().resolve("amcp-memory-phase9-gate.db");
        try {
            Files.deleteIfExists(dbFile);
        } catch (Exception error) {
            // ignore
        }

        Vec3 spawn = helper.absoluteVec(new Vec3(2.5, 2.0, 2.5));
        ServerPlayer[] bot = {null};
        boolean accepted = FakePlayer.createFake(server, "AMCPMemoryTruth", spawn, Vec2.ZERO,
                helper.getLevel(), GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(accepted, "memory bot was not created");

        helper.runAfterDelay(5, () -> {
            try {
                // Seed prior memory before restart
                BlockPos homePos = helper.absolutePos(new BlockPos(2, 2, 2));
                BlockPos chestRel = new BlockPos(3, 2, 3);
                helper.setBlock(chestRel, Blocks.CHEST);
                ChestBlockEntity chest = helper.getBlockEntity(chestRel);
                chest.setItem(0, new ItemStack(Items.STONE, 3));
                BlockPos chestAbs = helper.absolutePos(chestRel);
                String dimension = helper.getLevel().dimension().location().toString();

                try (MemoryStore initStore = new MemoryStore(dbFile)) {
                    initStore.rememberPlace(new PlaceMemory("home", dimension,
                            homePos.getX(), homePos.getY(), homePos.getZ(), "home", 100L));
                    initStore.rememberContainer(new ContainerMemory(dimension,
                            chestAbs.getX(), chestAbs.getY(), chestAbs.getZ(),
                            Map.of("minecraft:stone", 3), 100L));
                }

                // Simulate server restart: open MemoryService on persisted db
                MemoryService.open(dbFile);
                AMCP.REGISTRY.bind(bot[0], ServerHooks.BOT_NAME, true);
                // §11.8: the runtime reads its own per-character store; seed it too.
                var ownStore = AMCP.REGISTRY.primary().memory();
                ownStore.rememberPlace(new PlaceMemory("home", dimension,
                        homePos.getX(), homePos.getY(), homePos.getZ(), "home", 100L));
                ownStore.rememberContainer(new ContainerMemory(dimension,
                        chestAbs.getX(), chestAbs.getY(), chestAbs.getZ(),
                        Map.of("minecraft:stone", 3), 100L));

                MemoryTools tools = new MemoryTools(AMCP.REGISTRY.primary());

                // 1. Bot names its home
                String homeText = tools.recallHome();
                helper.assertTrue(homeText.contains("home is at") && homeText.contains(String.valueOf(homePos.getX())),
                        "bot failed to name its home: " + homeText);

                // 2. Bot names the chest's contents
                String chestText = tools.recallContainer(dimension, chestAbs.getX(), chestAbs.getY(), chestAbs.getZ());
                helper.assertTrue(chestText.contains("minecraft:stone=3"),
                        "bot failed to name chest contents: " + chestText);

                // 3. Bot verifies chest before using it (Truth Rule: initial match)
                String check1 = tools.verifyContainer(dimension, chestAbs.getX(), chestAbs.getY(), chestAbs.getZ());
                helper.assertTrue(check1.contains("verified: contents match"),
                        "initial container check failed: " + check1);

                // External world modification: chest changed behind bot's back
                chest.setItem(1, new ItemStack(Items.BREAD, 2));

                // Bot verifies chest again before using: mismatch detected, memory updated, journal appended
                String check2 = tools.verifyContainer(dimension, chestAbs.getX(), chestAbs.getY(), chestAbs.getZ());
                helper.assertTrue(check2.contains("mismatch detected") && check2.contains("minecraft:bread=2"),
                        "mismatch was not detected: " + check2);

                boolean journalHasMismatch = AMCP.REGISTRY.primary().journal().recent(20).stream()
                        .anyMatch(event -> io.github.amcp.snapshot.EventKind.MEMORY_MISMATCH.equals(event.kind()));
                helper.assertTrue(journalHasMismatch, "EventJournal does not contain MEMORY_MISMATCH");

                AMCP.LOG.info("[AMCP] Phase 9 Gate Part 1 PASSED: home='{}', chest='{}', verify='{}'",
                        homeText, chestText, check2);
                helper.succeed();
            } catch (Exception error) {
                throw new RuntimeException(error);
            } finally {
                AMCP.REGISTRY.remove(bot[0].getUUID());
                MemoryService.close();
                try {
                    Files.deleteIfExists(dbFile);
                } catch (Exception error) {
                    // cleanup
                }
            }
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 350, batch = "amcp_memory_build_resume")
    public static void acceptancePersistedBuildPlanResumesAfterDeath(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        var level = helper.getLevel();
        Path dbFile = server.getServerDirectory().resolve("amcp-memory-build-gate.db");
        try {
            Files.deleteIfExists(dbFile);
        } catch (Exception error) {
            // ignore
        }

        Vec3 spawn = helper.absoluteVec(new Vec3(7.5, 2.0, 7.5));
        String botName = "AMCPRebornBuilder";
        ServerPlayer[] bot = {null};
        PuppetDriver[] driver = {null};

        MemoryService.open(dbFile);

        boolean accepted = FakePlayer.createFake(server, botName, spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    AMCP.REGISTRY.bind(fake, ServerHooks.BOT_NAME, true);
                    driver[0] = AMCP.REGISTRY.primary().driver();
                });
        helper.assertTrue(accepted, "failed to spawn initial builder bot");

        helper.runAfterDelay(10, () -> {
            try {
                ServerPlayer player = bot[0];
                player.getInventory().clearContent();
                player.getInventory().setItem(0, new ItemStack(Blocks.DIRT, 16));
                player.getInventory().setItem(1, new ItemStack(Blocks.OAK_PLANKS, 32));

                // 7x5x7 high-roof structure requiring scaffold
                var baseCandidate = new io.github.amcp.build.ProceduralSource().search("shelter", 1).get(0);
                var baseSchematic = new io.github.amcp.build.ProceduralSource().load(baseCandidate).orElseThrow();
                int sx = baseSchematic.widthX();
                int sy = baseSchematic.heightY();
                int sz = baseSchematic.lengthZ();
                BlockState[][][] states = new BlockState[sx][sz][sy];
                for (int x = 0; x < sx; x++) {
                    for (int z = 0; z < sz; z++) {
                        for (int y = 0; y < sy; y++) {
                            states[x][z][y] = baseSchematic.getDirect(x, y, z);
                        }
                    }
                }
                SimpleSchematic houseSchematic = new SimpleSchematic(sx, sy, sz, states);
                BlockPos origin = helper.absolutePos(new BlockPos(4, 2, 4));
                MaterialPlan materials = new MaterialPlan(Map.of("minecraft:oak_planks", 37), 37);
                BuildPlan plan = new BuildPlan("shelter-roof", origin, houseSchematic, materials,
                        List.of(BuildPlan.Stage.PREPARE, BuildPlan.Stage.SCAFFOLD,
                                BuildPlan.Stage.LAYERS, BuildPlan.Stage.VERIFY,
                                BuildPlan.Stage.TEARDOWN));

                // Start build session; plan must be persisted BEFORE stage 1
                BuildSession session = new BuildSession(plan, driver[0].baritone().getBuilderProcess(),
                        level, player, driver[0], null, null, "plan-1", "shelter");

                var activePlanOpt = MemoryService.store().activePlan();
                helper.assertTrue(activePlanOpt.isPresent(), "plan was not persisted before stage 1");
                helper.assertTrue(activePlanOpt.get().isActive(), "persisted plan is not active");

                // Execute stage SCAFFOLD: plan vertical access and place scaffold block
                var scaffoldPlan = ScaffoldPlanner.plan(player, houseSchematic, origin, level);
                helper.assertTrue(scaffoldPlan.count() > 0, "roof did not require vertical scaffolding");
                BlockPos scaffoldPos = scaffoldPlan.cells().get(0).pos();
                moveWithinReach(player, scaffoldPos, level);
                boolean placedScaffold = ScaffoldPlanner.placeBlockReal(player, scaffoldPos, Items.DIRT);
                helper.assertTrue(placedScaffold, "failed to place scaffold block");
                session.scaffoldLedger().record(scaffoldPos, level.getGameTime());
                session.persistPlan("IN_PROGRESS");

                var planWithScaffold = MemoryService.store().activePlan().orElseThrow();
                helper.assertTrue(planWithScaffold.scaffoldPositions().size() >= 1,
                        "scaffold was not persisted in memory: " + planWithScaffold.scaffoldJson());

                // Simulate bot DEATH mid-build!
                player.kill();

                helper.runAfterDelay(10, () -> {
                    try {
                        helper.assertTrue(!player.isAlive(), "player was not killed");
                        AMCP.REGISTRY.remove(player.getUUID());

                        // Assert: plan survives death in SQLite
                        var planAfterDeath = MemoryService.store().activePlan();
                        helper.assertTrue(planAfterDeath.isPresent(), "persisted plan did not survive bot death");
                        helper.assertTrue(planAfterDeath.get().isActive(), "plan marked inactive prematurely");
                        helper.assertTrue(planAfterDeath.get().scaffoldPositions().size() >= 1,
                                "persisted scaffold lost after death");

                        // Simulate RESPAWN: new replacement body with same UUID
                        ServerPlayer[] replacement = {null};
                        boolean respawnAccepted = FakePlayer.createFake(server, botName, spawn, Vec2.ZERO,
                                level, GameType.SURVIVAL, false, fake -> {
                                    replacement[0] = fake;
                                    AMCP.REGISTRY.bind(fake, ServerHooks.BOT_NAME, true);
                                });
                        helper.assertTrue(respawnAccepted, "failed to spawn replacement bot on respawn");

                        helper.runAfterDelay(5, () -> {
                            try {
                                ServerPlayer newBot = replacement[0];
                                newBot.getInventory().clearContent();
                                newBot.getInventory().setItem(0, new ItemStack(Blocks.DIRT, 16));
                                newBot.getInventory().setItem(1, new ItemStack(Blocks.OAK_PLANKS, 64));

                                // Assert: on respawn, the bot detected interrupted plan and offered to resume
                                helper.assertTrue(AMCP.REGISTRY.primary().resumablePlan() != null,
                                        "CharacterRegistry did not detect resumable plan on bind");
                                helper.assertTrue(AMCP.REGISTRY.primary().pendingSpeechCount() > 0,
                                        "bot did not offer to resume via speech on respawn");

                                // Resume build plan from memory (queued, then started
                                // as a BUILD intent on the next server tick)
                                String ack = AMCP.REGISTRY.primary().resumeBuild();
                                helper.assertTrue(ack.contains("queued"),
                                        "resume was not queued: " + ack);
                                AMCP.REGISTRY.tickServer();
                                BuildSession resumedSession = AMCP.REGISTRY.primary().activeBuild();
                                helper.assertTrue(resumedSession != null, "failed to resume build from memory");
                                helper.assertTrue(resumedSession.scaffoldLedger().placedCount() >= 1,
                                        "resumed session did not restore persisted scaffolds: " + resumedSession.scaffoldLedger().placedCount());

                                // Complete teardown stage of the restored scaffold
                                BlockPos targetScaffold = resumedSession.scaffoldLedger().remainingPositions().get(0);
                                moveToGroundWithinReach(newBot, targetScaffold, origin, level);
                                helper.assertTrue(resumedSession.scaffoldLedger().canRemove(level, targetScaffold, newBot),
                                        "cannot remove restored scaffold");
                                boolean removed = resumedSession.scaffoldLedger().remove(level, targetScaffold, newBot);
                                helper.assertTrue(removed, "failed to teardown restored scaffold");

                                helper.assertTrue(resumedSession.scaffoldLedger().remainingCount() == 0,
                                        "scaffolds remained after teardown: " + resumedSession.scaffoldLedger().remainingCount());
                                helper.assertTrue(level.getBlockState(targetScaffold).isAir(),
                                        "scaffold block in world was not reverted to air");

                                // Mark completed and verify SQLite memory reflects COMPLETED status
                                resumedSession.persistPlan("COMPLETED");
                                helper.assertTrue(MemoryService.store().activePlan().isEmpty(),
                                        "plan in memory should no longer be active after completion");

                                AMCP.LOG.info("[AMCP] Phase 9 Gate Part 2 PASSED: build plan persisted across death, resumed, scaffolds torn down to zero");
                                helper.succeed();
                            } catch (Exception error) {
                                throw new RuntimeException(error);
                            } finally {
                                AMCP.REGISTRY.remove(replacement[0].getUUID());
                                MemoryService.close();
                                try {
                                    Files.deleteIfExists(dbFile);
                                } catch (Exception error) {
                                    // cleanup
                                }
                            }
                        });
                    } catch (Exception error) {
                        throw new RuntimeException(error);
                    }
                });
            } catch (Exception error) {
                throw new RuntimeException(error);
            }
        });
    }

    @GameTest(template = "platform", timeoutTicks = 100, batch = "amcp_hidden_todo")
    public static void hiddenTodoPersistsAndNeverLeaksToSpeech(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(2.5, 2.0, 2.5));
        ServerPlayer[] bot = {null};
        boolean accepted = FakePlayer.createFake(server, "AMCPTodoBot", spawn, Vec2.ZERO,
                helper.getLevel(), GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(accepted, "todo bot was not created");

        helper.runAfterDelay(5, () -> {
            List<String> spoken = new java.util.ArrayList<>();
            io.github.amcp.embodiment.SpeechQueue.VoiceSink sink = new io.github.amcp.embodiment.SpeechQueue.VoiceSink() {
                @Override
                public void onSpeak(java.util.UUID speakerUuid, String speakerName, String text) {
                    if (bot[0] != null && bot[0].getUUID().equals(speakerUuid)) spoken.add(text);
                }

                @Override
                public void onInterrupt(java.util.UUID speakerUuid) {
                }
            };
            io.github.amcp.embodiment.SpeechQueue.registerVoiceSink(sink);
            try {
                var tempDir = Files.createTempDirectory("amcp-hidden-todo-");
                MemoryService.openFor("AMCPTodoBot", tempDir, "AMCPTodoBot");
                CharacterRuntime rt = AMCP.REGISTRY.bind(bot[0], "AMCPTodoBot", false);
                var tools = new io.github.amcp.mind.ActionTools(rt);
                String wrote = tools.todoWrite(
                        "1. [IN_PROGRESS] 取铁镐与食物 | 箱子\n2. [PENDING] 挖铁矿 16 个\n3. [PENDING] 熔炉烧铁锭");
                helper.assertTrue(wrote.contains("取铁镐与食物") && wrote.contains("[IN_PROGRESS]"),
                        "unexpected todoWrite response: " + wrote);

                String updated = tools.todoUpdate("t1", "COMPLETED", "已从箱子取好");
                helper.assertTrue(updated.contains("[COMPLETED] #t1"),
                        "todoUpdate did not mark #t1 COMPLETED: " + updated);
                helper.assertTrue(rt.hiddenTodoBriefing().contains("#t2"),
                        "hiddenTodoBriefing missing #t2: " + rt.hiddenTodoBriefing());

                rt.tick(1L);
                helper.assertTrue(spoken.isEmpty() && rt.pendingSpeechCount() == 0,
                        "hidden todo mutations must NEVER leak to SpeechQueue/chat, saw: " + spoken);

                rt.stopAll();
                helper.assertTrue(rt.mind().isPausedByStop(),
                        "stopAll must pause autonomous todo loop");
                helper.assertTrue(rt.hiddenTodoBriefing().contains("挖铁矿 16 个"),
                        "stopAll must preserve todo items in SQLite");

                tools.todoClear(true);
                helper.assertFalse(rt.todoList().contains("#t1"),
                        "todoClear(true) should remove completed item #t1");

                AMCP.REGISTRY.remove(bot[0].getUUID());
                rt.dispose();
                helper.succeed();
            } catch (Exception error) {
                helper.fail("hidden todo test failed: " + error.getMessage());
            } finally {
                io.github.amcp.embodiment.SpeechQueue.unregisterVoiceSink(sink);
            }
        });
    }

    private static void moveWithinReach(ServerPlayer player, BlockPos target, net.minecraft.server.level.ServerLevel level) {
        if (player.position().distanceToSqr(Vec3.atCenterOf(target)) <= 12.0) return;
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                for (int dy = -2; dy <= 2; dy++) {
                    BlockPos p = target.offset(dx, dy, dz);
                    if (!level.getBlockState(p.below()).isAir() && level.getBlockState(p).isAir() && level.getBlockState(p.above()).isAir()) {
                        player.setPos(p.getX() + 0.5, p.getY(), p.getZ() + 0.5);
                        return;
                    }
                }
            }
        }
    }

    private static void moveToGroundWithinReach(ServerPlayer player, BlockPos toRemove, BlockPos origin, net.minecraft.server.level.ServerLevel level) {
        BlockPos feet = player.blockPosition();
        if (!feet.equals(toRemove) && !feet.below().equals(toRemove)
                && player.position().distanceToSqr(Vec3.atCenterOf(toRemove)) <= 16.0) {
            return;
        }
        int groundY = origin.getY();
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                BlockPos p = new BlockPos(toRemove.getX() + dx, groundY, toRemove.getZ() + dz);
                if (!p.equals(toRemove) && !p.below().equals(toRemove)
                        && !level.getBlockState(p.below()).isAir()
                        && level.getBlockState(p).isAir() && level.getBlockState(p.above()).isAir()) {
                    player.setPos(p.getX() + 0.5, p.getY(), p.getZ() + 0.5);
                    return;
                }
            }
        }
    }
}
