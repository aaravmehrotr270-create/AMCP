package io.github.amcp;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.portal.DimensionTransition;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.PlayLevelSoundEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.living.LivingDamageEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.living.LivingKnockBackEvent;
import net.neoforged.neoforge.event.entity.living.LivingShieldBlockEvent;
import net.neoforged.neoforge.event.entity.player.ItemEntityPickupEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/** NeoForge server event router delegating lifecycle, commands, and parry hooks. */
public final class ServerHooks {
    public static final String BOT_NAME = "XiaoJing";

    record RespawnPoint(ResourceKey<Level> dimension, BlockPos pos, float angle, boolean forced) {
    }

    record DeathRecord(String dimension, BlockPos deathPos, RespawnPoint respawn) {
    }

    private ServerHooks() {
    }

    @SubscribeEvent
    public static void onServerStarted(ServerStartedEvent event) {
        ModpackSpiBootstrap.ensureInitialized();
        CharacterLifecycleManager.onServerStarted(event);
    }

    @SubscribeEvent
    public static void onHostBroke(BlockEvent.BreakEvent event) {
        if (!(event.getPlayer() instanceof ServerPlayer player) || BodyAdapter.isAmcpBody(player)) return;
        noteHostBlockAction(player, "broke "
                + BuiltInRegistries.BLOCK.getKey(event.getState().getBlock()).getPath()
                + " at " + event.getPos().toShortString());
    }

    @SubscribeEvent
    public static void onHostPlaced(BlockEvent.EntityPlaceEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        if (BodyAdapter.isAmcpBody(player)) {
            CharacterRuntime runtime = AMCP.REGISTRY.byBody(player.getUUID());
            if (runtime != null) runtime.onBotPlacedBlock(event.getPos());
            return;
        }
        noteHostBlockAction(player, "placed "
                + BuiltInRegistries.BLOCK.getKey(event.getPlacedBlock().getBlock()).getPath()
                + " at " + event.getPos().toShortString());
    }

    private static void noteHostBlockAction(ServerPlayer player, String action) {
        for (CharacterRuntime runtime : AMCP.REGISTRY.all()) {
            ServerPlayer body = runtime.bot();
            if (body != null && body.level() == player.level() && body.distanceToSqr(player) <= 64.0) {
                runtime.noteHostBlockAction(action);
            }
        }
    }

    @SubscribeEvent
    public static void onServerStopping(ServerStoppingEvent event) {
        CharacterLifecycleManager.onServerStopping();
    }

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        AmcpCommands.register(event.getDispatcher());
    }

    @SubscribeEvent
    public static void onLogin(PlayerEvent.PlayerLoggedInEvent event) {
        CharacterLifecycleManager.onLogin(event);
    }

    @SubscribeEvent
    public static void onAmcpShieldBlock(LivingShieldBlockEvent event) {
        ShieldParryHooks.onShieldBlock(event);
    }

    @SubscribeEvent
    public static void onAmcpKnockBack(LivingKnockBackEvent event) {
        ShieldParryHooks.onKnockBack(event);
    }

    @SubscribeEvent
    public static void onAmcpLevelSoundAtPos(PlayLevelSoundEvent.AtPosition event) {
        ShieldParryHooks.onLevelSoundAtPos(event);
    }

    @SubscribeEvent
    public static void onAmcpLevelSoundAtEntity(PlayLevelSoundEvent.AtEntity event) {
        ShieldParryHooks.onLevelSoundAtEntity(event);
    }

    @SubscribeEvent
    public static void onAmcpDamaged(LivingDamageEvent.Post event) {
        ShieldParryHooks.onDamaged(event, CharacterLifecycleManager::primaryBuildStatus);
    }

    @SubscribeEvent
    public static void onAmcpDeath(LivingDeathEvent event) {
        CharacterLifecycleManager.onAmcpDeath(event);
    }

    @SubscribeEvent
    public static void onItemPickupPre(ItemEntityPickupEvent.Pre event) {
        if (event.getPlayer() instanceof ServerPlayer sp
                && BodyAdapter.isAmcpBody(sp)
                && InventoryPolicy.isDropIgnored(sp, event.getItemEntity().getUUID())) {
            event.setCanPickup(net.neoforged.neoforge.common.util.TriState.FALSE);
        }
    }

    @SubscribeEvent
    public static void onTickPre(ServerTickEvent.Pre event) {
        CharacterLifecycleManager.onTickPre(event);
    }

    @SubscribeEvent
    public static void onTick(ServerTickEvent.Post event) {
        CharacterLifecycleManager.onTick(event);
    }

    static DimensionTransition resolveVanillaRespawn(ServerPlayer player, RespawnPoint captured, boolean fromDeath) {
        return CharacterLifecycleManager.resolveVanillaRespawn(player, captured, fromDeath);
    }

    static String respawnLine(String place, boolean hasPlan) {
        return CharacterLifecycleManager.respawnLine(place, hasPlan);
    }

    static int deleteCharacterCommand(CommandSourceStack source, String rawName) {
        return AmcpCommands.deleteCharacterCommand(source, rawName);
    }
}
