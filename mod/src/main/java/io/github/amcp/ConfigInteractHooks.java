package io.github.amcp;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;

/** Right-clicking an AMCP body opens its config screen (server-authoritative). */
public final class ConfigInteractHooks {
    private ConfigInteractHooks() {
    }

    @SubscribeEvent
    public static void onEntityInteract(PlayerInteractEvent.EntityInteract event) {
        if (!(event.getEntity() instanceof ServerPlayer clicker)) return;
        if (!(event.getTarget() instanceof ServerPlayer body)) return;
        if (!BodyAdapter.isAmcpBody(body)) return;
        event.setCancellationResult(InteractionResult.SUCCESS);
        event.setCanceled(true);
        AmcpConfigService.open(clicker, body);
    }
}
