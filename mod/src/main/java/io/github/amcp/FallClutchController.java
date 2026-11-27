package io.github.amcp;

import com.player2.playerengine.PlayerEngineController;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;

import java.util.Map;
import java.util.UUID;

/**
 * Unified fall-clutch reflex coordinator (Vx4): single trigger threshold (>3.0 blocks),
 * crouched descent during water/cushion placement to avoid interactive/waterloggable traps,
 * mandatory sneak release before SlimeBlock touchdown (MC 1.21.1 SlimeBlock.fallOn suppresses
 * bounce and deals lethal fall damage while sneaking), and full post-landing water recovery
 * before releasing SAFETY ownership.
 */
public final class FallClutchController {
    public static final double FALL_RESCUE_DISTANCE = 3.0;
    private static final int POST_LAND_RECOVERY_TICKS = 120;
    private static final String SNEAK_OWNER = "safety.fall";

    private final CharacterContext owner;
    private boolean fallRescueActive;
    private int postFallTicks;
    private boolean crouchActive;
    private boolean slimeTouchdownSuppressed;

    public FallClutchController(CharacterContext owner) {
        this.owner = owner;
    }

    public void reset() {
        releaseSneakLease(owner.body());
        fallRescueActive = false;
        postFallTicks = 0;
        crouchActive = false;
        slimeTouchdownSuppressed = false;
    }

    public boolean isFallRescueActive() {
        return fallRescueActive || postFallTicks > 0;
    }

    public boolean isActivelyFalling() {
        return fallRescueActive;
    }

    public boolean requiresFallClutchSneak() {
        ServerPlayer bot = owner.body();
        if (bot != null && shouldSuppressSneakForSlime(bot)) {
            return false;
        }
        return crouchActive && !slimeTouchdownSuppressed;
    }

    public static boolean hasAnyClutchItem(ServerPlayer bot) {
        if (bot == null) return false;
        boolean ultraWarm = bot.level() != null && bot.level().dimensionType().ultraWarm();
        return (!ultraWarm && hasInventoryItem(bot, Items.WATER_BUCKET))
                || hasInventoryItem(bot, Items.SLIME_BLOCK)
                || hasInventoryItem(bot, Items.HONEY_BLOCK)
                || hasInventoryItem(bot, Items.HAY_BLOCK)
                || hasInventoryItem(bot, Items.COBWEB);
    }

    public boolean dangerousFall(ServerPlayer bot) {
        if (bot == null) return false;
        return bot.fallDistance > FALL_RESCUE_DISTANCE
                && bot.getDeltaMovement().y < -0.35
                && !bot.onGround()
                && !bot.onClimbable()
                && !bot.isInWater()
                && !bot.isInLava()
                && !bot.isFallFlying();
    }

    public void beginFallRescue(ServerPlayer bot, IntentArbiter arbiter, PuppetDriver driver) {
        fallRescueActive = true;
        postFallTicks = 0;
        PlayerEngineController controller = owner.controller();
        if (controller != null && hasAnyClutchItem(bot)) {
            controller.getTaskRunner().enable();
        }
        updateCrouchState(bot);
        Intent active = arbiter.active();
        if (active == null || active.kind() != Intent.Kind.SAFETY) {
            Intent fall = new Intent(UUID.randomUUID(), Intent.Kind.SAFETY, SNEAK_OWNER, 100,
                    Map.of("reason", "FALL"), "on ground and alive", Long.MAX_VALUE);
            arbiter.submit(fall, driver);
            AMCP.LOG.info("[AMCP] fall rescue started fallDistance={} y={} crouch={}",
                    bot == null ? -1 : bot.fallDistance,
                    bot == null ? "?" : bot.getY(),
                    requiresFallClutchSneak());
        }
    }

    public void endFallRescueIfNeeded(ServerPlayer bot, Runnable idleTaskRunnerDisabler) {
        if (fallRescueActive) {
            fallRescueActive = false;
            postFallTicks = POST_LAND_RECOVERY_TICKS;
            updateCrouchState(bot);
            AMCP.LOG.info("[AMCP] fall rescue landed; awaiting clutch recovery");
        }
        if (postFallTicks > 0) {
            postFallTicks--;
            updateCrouchState(bot);
            PlayerEngineController controller = owner.controller();
            boolean hasClutch = hasAnyClutchItem(bot);
            boolean recovered = !hasClutch || controller == null || controller.getMLGBucketChain().doneMLG();
            boolean safeFallDistance = bot == null || bot.fallDistance <= FALL_RESCUE_DISTANCE;
            boolean landedOrInWater = bot == null || bot.onGround() || bot.isInWater();
            boolean doneNoClutch = !hasClutch && safeFallDistance && landedOrInWater;
            if (postFallTicks <= 0
                    || doneNoClutch
                    || (recovered && safeFallDistance && landedOrInWater && postFallTicks <= POST_LAND_RECOVERY_TICKS - 18)) {
                postFallTicks = 0;
                slimeTouchdownSuppressed = false;
                releaseSneakLease(bot);
                if (idleTaskRunnerDisabler != null) {
                    idleTaskRunnerDisabler.run();
                }
            }
        }
    }

    private void updateCrouchState(ServerPlayer bot) {
        if (bot == null) {
            crouchActive = false;
            return;
        }
        boolean slimeRisk = shouldSuppressSneakForSlime(bot);
        slimeTouchdownSuppressed = slimeRisk;
        boolean stillHighFall = hasAnyClutchItem(bot)
                && bot.fallDistance > FALL_RESCUE_DISTANCE
                && !bot.onGround() && !bot.isInWater() && !bot.isInLava();
        if (stillHighFall && !slimeRisk) {
            BodyResourceLock lock = owner.resourceLock();
            if (lock == null || lock.tryAcquire(BodyResourceLock.Slot.SNEAK, SNEAK_OWNER, BodyResourceLock.PRIORITY_REFLEX)) {
                crouchActive = true;
                bot.setShiftKeyDown(true);
            }
        } else {
            releaseSneakLease(bot);
        }
    }

    private void releaseSneakLease(ServerPlayer bot) {
        crouchActive = false;
        BodyResourceLock lock = owner.resourceLock();
        if (lock != null) {
            lock.release(BodyResourceLock.Slot.SNEAK, SNEAK_OWNER);
        }
        if (bot != null && bot.isShiftKeyDown()) {
            bot.setShiftKeyDown(false);
        }
    }

    private static boolean shouldSuppressSneakForSlime(ServerPlayer bot) {
        if (bot == null) return false;
        if (bot.getMainHandItem().is(Items.SLIME_BLOCK) || bot.getOffhandItem().is(Items.SLIME_BLOCK)) {
            return true;
        }
        BlockPos feet = bot.blockPosition();
        if (bot.level() != null) {
            for (int dy = 0; dy <= 3; dy++) {
                if (bot.level().getBlockState(feet.below(dy)).is(Blocks.SLIME_BLOCK)) {
                    return true;
                }
            }
        }
        boolean hasWaterBucket = !bot.level().dimensionType().ultraWarm() && hasInventoryItem(bot, Items.WATER_BUCKET);
        boolean hasSlimeBlock = hasInventoryItem(bot, Items.SLIME_BLOCK);
        return !hasWaterBucket && hasSlimeBlock;
    }

    private static boolean hasInventoryItem(ServerPlayer bot, Item item) {
        var inv = bot.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            if (inv.getItem(i).is(item)) return true;
        }
        return false;
    }
}
