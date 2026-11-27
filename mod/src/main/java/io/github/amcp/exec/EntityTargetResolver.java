package io.github.amcp.exec;

import io.github.amcp.SafetyGovernor;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Pure helper functions for resolving target entities from queries, checking line of sight,
 * and computing entity interaction / melee reach. Extracted from {@link InteractActuator}.
 */
final class EntityTargetResolver {
    static final double COMBAT_SEARCH_RADIUS = 64.0;

    private EntityTargetResolver() {
    }

    static boolean isCombatTargetAlive(Entity e) {
        return e != null && e.isAlive() && !e.isRemoved()
                && (!(e instanceof LivingEntity lv) || lv.deathTime == 0);
    }

    static int countRemainingMatchingEntities(ServerPlayer bot, ServerLevel level,
                                              String mountedKey, String fallbackQuery) {
        String query = (mountedKey != null && !mountedKey.isBlank()) ? mountedKey : fallbackQuery;
        if (query == null || query.isBlank()) return 0;
        String clean = query.strip();
        if (clean.startsWith("entity:")) clean = clean.substring("entity:".length()).strip();
        String lower = clean.toLowerCase(Locale.ROOT);
        String aliasKey = normalizeEntityAlias(lower);
        List<Entity> candidates = level.getEntities(bot, bot.getBoundingBox().inflate(COMBAT_SEARCH_RADIUS),
                e -> e != bot && e.isAlive() && e instanceof LivingEntity && !(e instanceof Player));
        int count = 0;
        for (Entity entity : candidates) {
            ResourceLocation typeKey = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType());
            String fullId = typeKey.toString().toLowerCase(Locale.ROOT);
            String path = typeKey.getPath().toLowerCase(Locale.ROOT);
            String customName = entity.getName().getString().toLowerCase(Locale.ROOT);
            String typeName = entity.getType().getDescription().getString().toLowerCase(Locale.ROOT);
            if (matchesEntityToken(lower, fullId, path, customName, typeName)
                    || (!aliasKey.equals(lower) && matchesEntityToken(aliasKey, fullId, path, customName, typeName))) {
                count++;
            }
        }
        return count;
    }

    static Entity resolveTargetEntity(ServerPlayer bot, ServerLevel level, String rawQuery) {
        return resolveTargetEntity(bot, level, rawQuery, Set.of());
    }

    static Entity resolveTargetEntity(ServerPlayer bot, ServerLevel level, String rawQuery,
                                      Set<Integer> excludedIds) {
        return resolveTargetEntity(bot, level, rawQuery, excludedIds, null);
    }

    static Entity resolveTargetEntity(ServerPlayer bot, ServerLevel level, String rawQuery,
                                      Set<Integer> excludedIds,
                                      java.util.function.Predicate<java.util.UUID> immunePredicate) {
        String clean = rawQuery == null ? "" : rawQuery.strip();
        if (clean.startsWith("entity:")) clean = clean.substring("entity:".length()).strip();
        if (clean.startsWith("@")) clean = clean.substring(1).strip();

        List<Entity> candidates = level.getEntities(bot, bot.getBoundingBox().inflate(COMBAT_SEARCH_RADIUS),
                e -> e != bot && isCombatTargetAlive(e)
                        && (excludedIds == null || !excludedIds.contains(e.getId()))
                        && !(e instanceof Player)
                        && !(e instanceof ArmorStand)
                        && !(e instanceof TamableAnimal tamable && tamable.isTame()));

        String lower = clean.toLowerCase(Locale.ROOT);
        if (lower.isEmpty() || "auto".equals(lower) || "nearest".equals(lower)
                || "hostile".equals(lower) || "monster".equals(lower) || "怪物".equals(lower)
                || "animal".equals(lower) || "food".equals(lower) || "hunt".equals(lower) || "猎物".equals(lower)) {
            boolean wantHostileOnly = "hostile".equals(lower) || "monster".equals(lower) || "怪物".equals(lower);
            boolean wantAnimalOnly = "animal".equals(lower) || "food".equals(lower) || "hunt".equals(lower) || "猎物".equals(lower);
            Entity bestHostile = null;
            double bestHostileScore = Double.MAX_VALUE;
            Entity bestAnimal = null;
            double bestAnimalScore = Double.MAX_VALUE;
            for (Entity entity : candidates) {
                if (!(entity instanceof LivingEntity living)) continue;
                if (entity.isInvulnerable()
                        || SafetyGovernor.isUntargetableSpiritOrGhost(entity, bot)
                        || (immunePredicate != null && immunePredicate.test(entity.getUUID()))) {
                    continue;
                }
                double dist = Math.sqrt(entity.distanceToSqr(bot));
                double dyAbs = Math.abs(entity.getY() - bot.getY());
                boolean wounded = living.getHealth() < living.getMaxHealth();
                boolean targetingBot = (entity instanceof net.minecraft.world.entity.Mob m && m.getTarget() == bot)
                        || entity == bot.getLastHurtByMob();
                boolean hasLos = dist <= 24.0 && hasCombatLineOfSight(bot, entity);
                double score = CombatMath.scoreCombatCandidate(dist, dyAbs, wounded, targetingBot, hasLos);
                if (entity instanceof Enemy) {
                    if (score < bestHostileScore && (wantHostileOnly || dist <= 18.0)) {
                        bestHostileScore = score;
                        bestHostile = entity;
                    }
                } else if (entity instanceof Animal) {
                    if (score < bestAnimalScore) {
                        bestAnimalScore = score;
                        bestAnimal = entity;
                    }
                }
            }
            if (wantHostileOnly) return bestHostile;
            if (wantAnimalOnly) return bestAnimal;
            return bestHostile != null ? bestHostile : bestAnimal;
        }

        // Coordinate query support: e.g. "-79,66,-289" or "-79 66 -289" from highlightQuery
        String[] coordParts = clean.split("[\\s,]+");
        if (coordParts.length == 3 && CombatMath.isSignedDouble(coordParts[0])
                && CombatMath.isSignedDouble(coordParts[1]) && CombatMath.isSignedDouble(coordParts[2])) {
            double cx = Double.parseDouble(coordParts[0]) + 0.5;
            double cy = Double.parseDouble(coordParts[1]) + 0.5;
            double cz = Double.parseDouble(coordParts[2]) + 0.5;
            Vec3 queryCenter = new Vec3(cx, cy, cz);
            Entity bestNearCoord = null;
            double bestCoordScore = Double.MAX_VALUE;
            for (Entity entity : candidates) {
                if (!(entity instanceof LivingEntity living)) continue;
                if (SafetyGovernor.isUntargetableSpiritOrGhost(entity, bot)) continue;
                double dCoord = entity.position().distanceTo(queryCenter);
                if (dCoord > 14.0) continue;
                boolean wounded = living.getHealth() < living.getMaxHealth();
                double score = dCoord - (wounded ? 8.0 : 0.0);
                if (score < bestCoordScore) {
                    bestCoordScore = score;
                    bestNearCoord = entity;
                }
            }
            if (bestNearCoord != null) return bestNearCoord;
        }

        if (CombatMath.isSignedInt(clean)) {
            int numericId = Integer.parseInt(clean);
            Entity byId = level.getEntity(numericId);
            if (byId != null && byId != bot && byId.isAlive()
                    && (excludedIds == null || !excludedIds.contains(byId.getId()))
                    && byId.distanceToSqr(bot) <= COMBAT_SEARCH_RADIUS * COMBAT_SEARCH_RADIUS) {
                return byId;
            }
        }

        String aliasKey = normalizeEntityAlias(lower);
        Entity best = null;
        double bestScore = Double.MAX_VALUE;
        for (Entity entity : candidates) {
            ResourceLocation typeKey = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType());
            String fullId = typeKey.toString().toLowerCase(Locale.ROOT);
            String path = typeKey.getPath().toLowerCase(Locale.ROOT);
            String customName = entity.getName().getString().toLowerCase(Locale.ROOT);
            String typeName = entity.getType().getDescription().getString().toLowerCase(Locale.ROOT);
            boolean match = matchesEntityToken(lower, fullId, path, customName, typeName)
                    || (!aliasKey.equals(lower) && matchesEntityToken(aliasKey, fullId, path, customName, typeName));
            if (!match) continue;
            double dist = Math.sqrt(entity.distanceToSqr(bot));
            double dyAbs = Math.abs(entity.getY() - bot.getY());
            boolean wounded = entity instanceof LivingEntity living && living.getHealth() < living.getMaxHealth();
            boolean targetingBot = (entity instanceof net.minecraft.world.entity.Mob m && m.getTarget() == bot)
                    || entity == bot.getLastHurtByMob();
            boolean hasLos = dist <= 24.0 && hasCombatLineOfSight(bot, entity);
            double score = CombatMath.scoreCombatCandidate(dist, dyAbs, wounded, targetingBot, hasLos);
            if (score < bestScore) {
                bestScore = score;
                best = entity;
            }
        }
        return best;
    }

    private static boolean matchesEntityToken(String query, String fullId, String path,
                                              String customName, String typeName) {
        return fullId.equals(query)
                || path.equals(query)
                || customName.equals(query)
                || typeName.equals(query)
                || path.contains(query)
                || customName.contains(query)
                || typeName.contains(query);
    }

    static String normalizeEntityAlias(String lower) {
        if (lower.contains("牛") || lower.contains("leather") || lower.contains("皮革") || lower.contains("beef")) {
            return "cow";
        }
        if (lower.contains("羊") || lower.contains("mutton") || lower.contains("wool") || lower.contains("羊毛")) {
            return "sheep";
        }
        if (lower.contains("猪") || lower.contains("pork")) {
            return "pig";
        }
        if (lower.contains("鸡") || lower.contains("feather") || lower.contains("羽毛")) {
            return "chicken";
        }
        if (lower.contains("兔") || lower.contains("rabbit")) {
            return "rabbit";
        }
        if (lower.contains("僵尸")) return "zombie";
        if (lower.contains("骷髅")) return "skeleton";
        if (lower.contains("蜘蛛")) return "spider";
        if (lower.contains("苦力怕") || lower.contains("爬行者")) return "creeper";
        if (lower.contains("末影人")) return "enderman";
        if (lower.contains("烈焰人")) return "blaze";
        if (lower.contains("女巫")) return "witch";
        if (lower.contains("史莱姆")) return "slime";
        if (lower.contains("幻翼") || lower.contains("phantom")) return "phantom";
        return lower;
    }

    static boolean canMeleeHit(ServerPlayer bot, Entity target, double maxDistSqr) {
        return withinEntityReach(bot, target, maxDistSqr) && hasCombatLineOfSight(bot, target);
    }

    static boolean hasCombatLineOfSight(ServerPlayer bot, Entity target) {
        if (bot == null || target == null) return false;
        if (bot.hasLineOfSight(target)) return true;
        Vec3 eye = bot.getEyePosition();
        AABB bb = target.getBoundingBox();
        double cx = (bb.minX + bb.maxX) * 0.5;
        double cz = (bb.minZ + bb.maxZ) * 0.5;
        double h = bb.maxY - bb.minY;
        double[] ys = {bb.minY + h * 0.5, bb.minY + h * 0.78, bb.minY + h * 0.25};
        for (double py : ys) {
            var hit = bot.level().clip(new ClipContext(
                    eye, new Vec3(cx, py, cz),
                    ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, bot));
            if (hit.getType() == HitResult.Type.MISS) {
                return true;
            }
        }
        return false;
    }

    static boolean withinEntityReach(ServerPlayer bot, Entity target, double maxDistSqr) {
        double effectiveReach = Math.sqrt(maxDistSqr);
        if (bot != null) {
            effectiveReach = Math.max(effectiveReach, bot.entityInteractionRange() + 0.25);
        }
        double effSq = effectiveReach * effectiveReach;
        Vec3 eye = bot.getEyePosition();
        AABB bb = target.getBoundingBox();
        return CombatMath.distanceToBoxSqr(eye.x, eye.y, eye.z,
                bb.minX, bb.minY, bb.minZ, bb.maxX, bb.maxY, bb.maxZ) <= effSq
                || bot.distanceToSqr(target) <= effSq
                || eye.distanceToSqr(bb.getCenter()) <= effSq;
    }
}
