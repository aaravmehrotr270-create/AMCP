package io.github.amcp;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.entity.LivingEntity;
import net.neoforged.neoforge.event.PlayLevelSoundEvent;
import net.neoforged.neoforge.event.entity.living.LivingDamageEvent;
import net.neoforged.neoforge.event.entity.living.LivingKnockBackEvent;
import net.neoforged.neoforge.event.entity.living.LivingShieldBlockEvent;

import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Shield-parry knockback/hurt-sound suppression and damage logging for AMCP bodies.
 */
final class ShieldParryHooks {
    private record ShieldParry(long gameTime, double x, double y, double z) {
    }

    private static final Map<UUID, ShieldParry> SHIELD_PARRIES = new ConcurrentHashMap<>();

    private ShieldParryHooks() {
    }

    static void clear(UUID uuid) {
        if (uuid != null) {
            SHIELD_PARRIES.remove(uuid);
        }
    }

    static void onShieldBlock(LivingShieldBlockEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer bot)) return;
        if (!BodyAdapter.isAmcpBody(bot) || !event.getBlocked()) return;
        long now = bot.level().getGameTime();
        if (SHIELD_PARRIES.size() > 16) {
            SHIELD_PARRIES.entrySet().removeIf(entry -> now - entry.getValue().gameTime() > 5L);
        }
        SHIELD_PARRIES.put(bot.getUUID(), new ShieldParry(now, bot.getX(), bot.getY(), bot.getZ()));

        var source = event.getDamageSource();
        if (!source.is(DamageTypeTags.IS_PROJECTILE)
                && source.getDirectEntity() instanceof LivingEntity attacker
                && attacker != bot && attacker.isAlive()) {
            attacker.knockback(0.55D, bot.getX() - attacker.getX(), bot.getZ() - attacker.getZ());
            CharacterRuntime runtime = AMCP.REGISTRY.byBody(bot.getUUID());
            if (runtime != null) {
                runtime.safety().onShieldBlocked(bot, attacker);
            }
        }
    }

    static void onKnockBack(LivingKnockBackEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer bot)) return;
        if (!BodyAdapter.isAmcpBody(bot)) return;
        ShieldParry parry = SHIELD_PARRIES.get(bot.getUUID());
        if (parry != null && parry.gameTime() == bot.level().getGameTime()) {
            event.setCanceled(true);
        }
    }

    static void onLevelSoundAtPos(PlayLevelSoundEvent.AtPosition event) {
        if (event.getSound() == null || !event.getSound().isBound()) return;
        if (!SoundEvents.PLAYER_HURT.equals(event.getSound().value())) return;
        long now = event.getLevel().getGameTime();
        var pos = event.getPosition();
        for (ShieldParry parry : SHIELD_PARRIES.values()) {
            if (parry.gameTime() != now) continue;
            double dx = pos.x - parry.x();
            double dy = pos.y - parry.y();
            double dz = pos.z - parry.z();
            if (dx * dx + dy * dy + dz * dz <= 2.25) {
                event.setCanceled(true);
                return;
            }
        }
    }

    static void onLevelSoundAtEntity(PlayLevelSoundEvent.AtEntity event) {
        if (!(event.getEntity() instanceof ServerPlayer bot)) return;
        if (!BodyAdapter.isAmcpBody(bot)) return;
        if (event.getSound() == null || !event.getSound().isBound()) return;
        if (!SoundEvents.PLAYER_HURT.equals(event.getSound().value())) return;
        ShieldParry parry = SHIELD_PARRIES.get(bot.getUUID());
        if (parry != null && parry.gameTime() == bot.level().getGameTime()) {
            event.setCanceled(true);
        }
    }

    static void onDamaged(LivingDamageEvent.Post event, Supplier<String> primaryBuildStatus) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        if (!BodyAdapter.isAmcpBody(player)) return;
        if (event.getNewDamage() > 0.0F) {
            SHIELD_PARRIES.remove(player.getUUID());
        }
        AMCP.LOG.info("[AMCP] damage amount={} source={} hp={} pos={} fall={} build={}",
                String.format(Locale.ROOT, "%.2f", event.getNewDamage()),
                event.getSource().getMsgId(), player.getHealth(),
                player.blockPosition(), player.fallDistance, primaryBuildStatus.get());
    }
}
