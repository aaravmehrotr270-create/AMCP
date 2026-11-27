package io.github.amcp.build;

import com.player2.playerengine.automaton.api.process.IBuilderProcess;
import com.player2.playerengine.automaton.api.schematic.ISchematic;
import io.github.amcp.AMCP;
import io.github.amcp.PuppetDriver;
import io.github.amcp.ServerPlayerInteractionManager;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;

/**
 * Owns Stage.LIGHT execution: collects schematic torches/lanterns/light fixtures,
 * places via Baritone or reach-radius fallback, and recovers unreachable light spots.
 */
final class BuildLightingStage {
    private record LightTarget(BlockPos pos, Item item, BlockState desired) {
    }

    private List<LightTarget> lightTargets;
    private boolean lightBuilderStarted;
    private int lightStallTicks;
    private int lightBuilderRestarts;
    private double bestLightDistSq = Double.MAX_VALUE;

    void resetForRefresh() {
        lightBuilderStarted = false;
        lightBuilderRestarts = 0;
        lightTargets = null;
    }

    void resetStarted() {
        lightBuilderStarted = false;
        lightStallTicks = 0;
        lightBuilderRestarts = 0;
    }

    BuildResult tickLight(BuildPlan plan, ServerLevel level, ServerPlayer bot, PuppetDriver driver,
                          IBuilderProcess builder, BuildVerifier verifier,
                          BuildUnreachableNavigator unreachableNav,
                          java.util.function.Function<Map<String, Integer>, BuildResult> onNeedLightMaterials,
                          IntSupplier lightMismatchedSupplier,
                          IntSupplier lastMismatchedGetter, IntConsumer lastMismatchedSetter,
                          Runnable unlockVolumeBreaking, Consumer<String> persistPlan,
                          java.util.function.Supplier<BuildResult> onForeignDetected,
                          Runnable onStageFinished,
                          int placed, int total, int mismatched) {
        if (lightTargets == null) {
            lightTargets = collectLightTargets(plan);
            bestLightDistSq = Double.MAX_VALUE;
            lightStallTicks = 0;
            lightBuilderRestarts = 0;
            lightBuilderStarted = false;
            if (verifier != null) {
                for (LightTarget target : lightTargets) verifier.markDirty(target.pos());
            }
        }
        if (lightTargets.isEmpty() || lightMismatchedSupplier.getAsInt() == 0) {
            return finishLightStage(plan, builder, onForeignDetected, onStageFinished, placed, total, mismatched);
        }
        if (driver != null && builder != null && bot != null) {
            if (unreachableNav.isActive()) {
                BuildResult retryRes = unreachableNav.tick(BuildPlan.Stage.LIGHT, plan, level, bot, driver,
                        placed, total, mismatched, lightMismatchedSupplier.getAsInt(), 0,
                        "LIGHT_FAILED", () -> lightBuilderStarted = false, () -> persistPlan.accept("FAILED"));
                if (retryRes != null) return retryRes;
            }
            unlockVolumeBreaking.run();
            if (!lightBuilderStarted || (builder.isActive() && builder.isPaused() && builder.isPausedForMissingMaterials())) {
                BuildResult missingOutcome = checkLightMaterialGate(
                        plan, level, bot, driver, builder, verifier,
                        onNeedLightMaterials,
                        placed, total, mismatched,
                        builder.isActive() && builder.isPaused() && builder.isPausedForMissingMaterials());
                if (missingOutcome != null) return missingOutcome;
            }
            if (!lightBuilderStarted) {
                var settings = driver.baritone().settings();
                settings.buildInLayers.set(true);
                settings.layerOrder.set(false);
                settings.startAtLayer.set(0);
                settings.skipFailedLayers.set(true);
                settings.allowPlace.set(true);
                builder.build("light:" + plan.schematicId(), new LightOnlySchematic(plan), plan.origin());
                builder.setAuthoritativeSchematic(plan.schematic());
                lightBuilderStarted = true;
                if (lastMismatchedGetter.getAsInt() < 0) {
                    lastMismatchedSetter.accept(lightMismatchedSupplier.getAsInt());
                }
                return BuildResult.running(plan.schematicId(), placed, total, mismatched);
            }
            if (!builder.isActive() || builder.isPaused()) {
                refreshLightTargetsInVerifier(verifier);
            }
            int lightRem = lightMismatchedSupplier.getAsInt();
            if (lightRem == 0) {
                return finishLightStage(plan, builder, onForeignDetected, onStageFinished, placed, total, mismatched);
            }
            int prevLast = lastMismatchedGetter.getAsInt();
            if (prevLast < 0 || lightRem < prevLast || driver.isMining()) {
                if (prevLast >= 0 && lightRem < prevLast) {
                    unreachableNav.onProgressMade();
                }
                lastMismatchedSetter.accept(lightRem);
                lightStallTicks = 0;
                lightBuilderRestarts = 0;
            } else {
                lightStallTicks++;
            }
            if (!builder.isActive()) {
                if (tryPlaceReachableLightFallback(level, bot, verifier)) {
                    lightStallTicks = 0;
                    lightBuilderRestarts = 0;
                    unreachableNav.onProgressMade();
                    return BuildResult.running(plan.schematicId(), placed, total, mismatched);
                }
                if (lightStallTicks <= 200 && lightBuilderRestarts < 5) {
                    lightBuilderRestarts++;
                    lightBuilderStarted = false;
                    return BuildResult.running(plan.schematicId(), placed, total, mismatched);
                }
                refreshLightTargetsInVerifier(verifier);
                lightRem = lightMismatchedSupplier.getAsInt();
                if (lightRem == 0) {
                    return finishLightStage(plan, builder, onForeignDetected, onStageFinished, placed, total, mismatched);
                }
                return failLight(plan, level, builder, persistPlan, lightRem, builder.unreachableTargetPos(),
                        placed, total, mismatched);
            } else if (builder.isPaused()) {
                if (tryPlaceReachableLightFallback(level, bot, verifier)) {
                    lightStallTicks = 0;
                    lightBuilderRestarts = 0;
                    unreachableNav.onProgressMade();
                    builder.resume();
                    return BuildResult.running(plan.schematicId(), placed, total, mismatched);
                }
                BlockPos unreach = builder.unreachableTargetPos();
                if (unreach != null) {
                    if (unreachableNav.canRetry(unreach)) {
                        AMCP.LOG.info("[AMCP] LIGHT retrying unreachable coordinate ({},{},{}) via goTo+bridging",
                                unreach.getX(), unreach.getY(), unreach.getZ());
                        lightBuilderStarted = false;
                        unreachableNav.beginRetry(unreach, level, bot, driver, builder);
                        return BuildResult.running(plan.schematicId(), placed, total, mismatched);
                    }
                    return failLight(plan, level, builder, persistPlan, lightRem, unreach, placed, total, mismatched);
                }
                builder.resume();
            }
            if (lightStallTicks > 300) {
                refreshLightTargetsInVerifier(verifier);
                lightRem = lightMismatchedSupplier.getAsInt();
                if (lightRem == 0) {
                    return finishLightStage(plan, builder, onForeignDetected, onStageFinished, placed, total, mismatched);
                }
                return failLight(plan, level, builder, persistPlan, lightRem, builder.unreachableTargetPos(),
                        placed, total, mismatched);
            }
            return BuildResult.running(plan.schematicId(), placed, total, mismatched);
        }

        boolean missingFound = false;
        boolean walkingToLight = false;
        LightTarget chosen = null;
        double bestTargetDist = Double.MAX_VALUE;
        for (LightTarget target : lightTargets) {
            if (BuildAnalyzer.statesMatch(level.getBlockState(target.pos()), target.desired())) continue;
            missingFound = true;
            if (bot == null) {
                chosen = target;
                break;
            }
            double d = bot.getEyePosition().distanceToSqr(Vec3.atCenterOf(target.pos()));
            if (d < bestTargetDist) {
                bestTargetDist = d;
                chosen = target;
            }
        }
        if (!missingFound || chosen == null) {
            if (verifier != null) {
                for (LightTarget target : lightTargets) verifier.markDirty(target.pos());
            }
            return BuildResult.running(plan.schematicId(), placed, total, mismatched);
        }
        double distSq = bot != null ? bot.getEyePosition().distanceToSqr(Vec3.atCenterOf(chosen.pos())) : 0.0;
        if (bot != null && driver != null && distSq > 20.25) {
            walkingToLight = true;
            driver.allowWork(true);
            driver.goTo(chosen.pos().getX(), chosen.pos().getY(), chosen.pos().getZ(), 3);
            if (distSq + 1.0 < bestLightDistSq) {
                bestLightDistSq = distSq;
                lightStallTicks = 0;
            } else {
                lightStallTicks++;
            }
        } else {
            var currentAtTarget = level.getBlockState(chosen.pos());
            if (!currentAtTarget.isAir() && !currentAtTarget.canBeReplaced()
                    && !BuildVerifier.isLight(currentAtTarget)
                    && currentAtTarget.getDestroySpeed(level, chosen.pos()) >= 0.0f
                    && bot != null) {
                if (bot.gameMode.destroyBlock(chosen.pos())) {
                    ServerPlayerInteractionManager.collectDropsAt(level, chosen.pos(), bot);
                }
            }
            if (ScaffoldPlanner.placeBlockReal(bot, chosen.pos(), chosen.item(), chosen.desired())) {
                if (verifier != null) verifier.markDirty(chosen.pos());
                bestLightDistSq = Double.MAX_VALUE;
                lightStallTicks = 0;
            } else {
                lightStallTicks++;
            }
        }
        int lightTimeout = walkingToLight ? 300 : 60;
        if (lightStallTicks > lightTimeout) {
            persistPlan.accept("FAILED");
            String suffix = " unreachable=" + chosen.pos().getX() + "," + chosen.pos().getY() + "," + chosen.pos().getZ();
            return new BuildResult(BuildResult.Status.FAILED, plan.schematicId(),
                    placed, total, mismatched,
                    Map.of("light_blocks", lightMismatchedSupplier.getAsInt(),
                            "pos:" + chosen.pos().getX() + "," + chosen.pos().getY() + "," + chosen.pos().getZ(), 1),
                    "LIGHT_FAILED" + suffix);
        }
        return BuildResult.running(plan.schematicId(), placed, total, mismatched);
    }

    private BuildResult checkLightMaterialGate(BuildPlan plan, ServerLevel level, ServerPlayer bot,
                                               PuppetDriver driver, IBuilderProcess builder, BuildVerifier verifier,
                                               java.util.function.Function<Map<String, Integer>, BuildResult> onNeedLightMaterials,
                                               int placed, int total, int mismatched, boolean pausedForMissing) {
        if (plan == null || plan.schematic() == null || level == null) return null;
        MaterialPlan remainingLights = BuildAnalyzer.analyzeLights(plan.schematic(), level, plan.origin());
        if (remainingLights.required().isEmpty()) return null;
        Map<String, Integer> missingLights = BuildAnalyzer.missing(remainingLights, driver.inventoryCounts());
        if (missingLights.isEmpty()) return null;
        boolean nothingWorkableHeld = pausedForMissing
                || (missingLights.size() >= remainingLights.required().size() && !hasNonAirLightMismatch(level));
        if (!nothingWorkableHeld) return null;
        if (tryPlaceReachableLightFallback(level, bot, verifier)) {
            lightStallTicks = 0;
            lightBuilderRestarts = 0;
            if (pausedForMissing) builder.resume();
            return BuildResult.running(plan.schematicId(), placed, total, mismatched);
        }
        if (builder.isActive()) builder.onLostControl();
        lightBuilderStarted = false;
        return onNeedLightMaterials.apply(missingLights);
    }

    private boolean hasNonAirLightMismatch(ServerLevel level) {
        if (level == null || lightTargets == null) return false;
        for (LightTarget target : lightTargets) {
            BlockState curr = level.getBlockState(target.pos());
            if (!BuildAnalyzer.statesMatch(curr, target.desired()) && !curr.isAir()) {
                return true;
            }
        }
        return false;
    }

    private void refreshLightTargetsInVerifier(BuildVerifier verifier) {
        if (verifier == null || lightTargets == null) return;
        for (LightTarget target : lightTargets) {
            verifier.markDirty(target.pos());
        }
        verifier.evaluateDirtyNow();
    }

    private BuildResult finishLightStage(BuildPlan plan, IBuilderProcess builder,
                                         java.util.function.Supplier<BuildResult> onForeignDetected,
                                         Runnable onStageFinished, int placed, int total, int mismatched) {
        if (builder != null && builder.isActive()) builder.onLostControl();
        lightBuilderStarted = false;
        BuildResult reroute = onForeignDetected.get();
        if (reroute != null) return reroute;
        bestLightDistSq = Double.MAX_VALUE;
        lightStallTicks = 0;
        lightBuilderRestarts = 0;
        onStageFinished.run();
        return BuildResult.running(plan.schematicId(), placed, total, mismatched);
    }

    private BuildResult failLight(BuildPlan plan, ServerLevel level, IBuilderProcess builder, Consumer<String> persistPlan,
                                  int lightRem, BlockPos unreachPos, int placed, int total, int mismatched) {
        BlockPos unreach = unreachPos;
        if (unreach == null && level != null && lightTargets != null) {
            for (LightTarget lt : lightTargets) {
                if (!BuildAnalyzer.statesMatch(level.getBlockState(lt.pos()), lt.desired())) {
                    unreach = lt.pos();
                    break;
                }
            }
        }
        if (builder != null && builder.isActive()) builder.onLostControl();
        lightBuilderStarted = false;
        persistPlan.accept("FAILED");
        String suffix = unreach == null ? ""
                : " unreachable=" + unreach.getX() + "," + unreach.getY() + "," + unreach.getZ();
        Map<String, Integer> detail = new LinkedHashMap<>();
        detail.put("light_blocks", lightRem);
        if (unreach != null) detail.put("pos:" + unreach.getX() + "," + unreach.getY() + "," + unreach.getZ(), 1);
        return new BuildResult(BuildResult.Status.FAILED, plan.schematicId(),
                placed, total, mismatched, detail, "LIGHT_FAILED" + suffix);
    }

    private static List<LightTarget> collectLightTargets(BuildPlan plan) {
        List<LightTarget> out = new ArrayList<>();
        Vec3i origin = plan.origin();
        for (int y = 0; y < plan.schematic().heightY(); y++) {
            for (int z = 0; z < plan.schematic().lengthZ(); z++) {
                for (int x = 0; x < plan.schematic().widthX(); x++) {
                    var desired = plan.schematic().getDirect(x, y, z);
                    if (desired == null || desired.isAir() || !BuildVerifier.isLight(desired)) continue;
                    var item = desired.getBlock().asItem();
                    if (item == Items.AIR) continue;
                    out.add(new LightTarget(new BlockPos(origin.getX() + x, origin.getY() + y, origin.getZ() + z),
                            item, desired));
                }
            }
        }
        AMCP.LOG.info("[AMCP] LIGHT stage targets={} schematic={}", out.size(), plan.schematicId());
        return out;
    }

    private boolean tryPlaceReachableLightFallback(ServerLevel level, ServerPlayer bot, BuildVerifier verifier) {
        if (bot == null || level == null || lightTargets == null) return false;
        boolean anyProgress = false;
        for (LightTarget target : lightTargets) {
            if (BuildAnalyzer.statesMatch(level.getBlockState(target.pos()), target.desired())) continue;
            double distSq = bot.getEyePosition().distanceToSqr(Vec3.atCenterOf(target.pos()));
            if (distSq > 20.25) continue;
            var currentAtTarget = level.getBlockState(target.pos());
            if (!currentAtTarget.isAir() && !currentAtTarget.canBeReplaced()
                    && !BuildVerifier.isLight(currentAtTarget)
                    && currentAtTarget.getDestroySpeed(level, target.pos()) >= 0.0f) {
                if (bot.gameMode.destroyBlock(target.pos())) {
                    ServerPlayerInteractionManager.collectDropsAt(level, target.pos(), bot);
                }
            }
            if (ScaffoldPlanner.placeBlockReal(bot, target.pos(), target.item(), target.desired())) {
                if (verifier != null) verifier.markDirty(target.pos());
                anyProgress = true;
            }
        }
        return anyProgress;
    }

    private record LightOnlySchematic(BuildPlan plan) implements ISchematic {
        @Override
        public BlockState desiredState(int x, int y, int z, BlockState current, List<BlockState> approxPlaceable) {
            var want = plan.schematic().getDirect(x, y, z);
            if (want != null && BuildVerifier.isLight(want)) return want;
            return current != null ? current : Blocks.AIR.defaultBlockState();
        }

        @Override
        public boolean inSchematic(int x, int y, int z, BlockState currentState) {
            if (!ISchematic.super.inSchematic(x, y, z, currentState)) return false;
            var want = plan.schematic().getDirect(x, y, z);
            return want != null && !want.isAir() && BuildVerifier.isLight(want);
        }

        @Override public int widthX() { return plan.schematic().widthX(); }
        @Override public int heightY() { return plan.schematic().heightY(); }
        @Override public int lengthZ() { return plan.schematic().lengthZ(); }
    }
}
