package io.github.amcp;

import dev.anvilcraft.rg.sd.entity.FakePlayer;
import com.player2.playerengine.PlayerEngineController;
import com.player2.playerengine.chains.MobDefenseChain;
import com.player2.playerengine.control.KillAura;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** Verify that the PlayerEngine defense forcefield causes real damage to a hostile. */
@GameTestHolder(AMCP.MODID)
@PrefixGameTestTemplate(false)
public final class ReflexTests {
    @GameTest(template = "platform", timeoutTicks = 600, batch = "amcp_reflex")
    public static void botFightsBackWhenAttacked(GameTestHelper helper) {
        var level = helper.getLevel();
        var server = level.getServer();
        server.setDifficulty(Difficulty.EASY, true);
        Vec3 spawn = helper.absoluteVec(new Vec3(1.5, 2.0, 1.5));
        String name = "AMCPDefender";
        ServerPlayer[] bot = {null};
        PuppetDriver[] driver = {null};
        Zombie[] zombie = {null};
        PlayerEngineController[] controller = {null};
        float[] initialZombieHealth = {0.0f};
        boolean[] botDamagedZombie = {false};
        int[] observedHostiles = {0};
        float[] defensePriority = {Float.NEGATIVE_INFINITY};

        boolean accepted = FakePlayer.createFake(server, name, spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    fake.setHealth(20.0f);
                    fake.getInventory().clearContent();
                    fake.getInventory().setItem(0, new ItemStack(Items.IRON_SWORD));
                    fake.getInventory().selected = 0;
                    AMCP.REGISTRY.bind(fake, ServerHooks.BOT_NAME, true);
                    driver[0] = AMCP.REGISTRY.primary().driver();
                    controller[0] = AMCP.REGISTRY.primary().controller();
                    controller[0].getTaskRunner().enable();
                });
        helper.assertTrue(accepted, "SiliconeDolls did not accept defense-test body");

        helper.runAfterDelay(2, () -> {
            helper.assertTrue(bot[0] != null, "defense-test body did not spawn");
            zombie[0] = helper.spawnWithNoFreeWill(EntityType.ZOMBIE,
                    new Vec3(1.5, 2.0, 3.5));
            zombie[0].setNoAi(true);
            zombie[0].setTarget(bot[0]);
            zombie[0].setAggressive(true);
            zombie[0].setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.LEATHER_HELMET));
            zombie[0].setTarget(bot[0]);
            initialZombieHealth[0] = zombie[0].getHealth();
            helper.assertTrue(controller[0] != null, "PlayerEngine controller was not created");
            helper.assertTrue(zombie[0].level() == level, "zombie spawned in a different level");
            helper.assertTrue(zombie[0].getTarget() == bot[0], "zombie target was not retained");
            helper.assertTrue(zombie[0].distanceTo(bot[0]) < 26.0f,
                    "zombie is outside tracker range: " + zombie[0].distanceTo(bot[0]));
        });

        helper.onEachTick(() -> {
            if (bot[0] == null || zombie[0] == null || controller[0] == null) return;
            zombie[0].setTarget(bot[0]);
            zombie[0].setAggressive(true);
            controller[0].serverTick();
            observedHostiles[0] = controller[0].getEntityTracker().getHostiles().size();
            defensePriority[0] = controller[0].getMobDefenseChain().getPriority();
            if (driver[0] != null) {
                driver[0].tickMining();
                driver[0].tick();
            }
            bot[0].gameMode.tick();
            if (zombie[0].getHealth() < initialZombieHealth[0]
                    && zombie[0].getLastHurtByMob() == bot[0]) {
                botDamagedZombie[0] = true;
            }
        });

        helper.succeedWhen(() -> {
            helper.assertTrue(bot[0] != null && zombie[0] != null, "waiting for combat entities");
            helper.assertTrue(observedHostiles[0] > 0,
                    "PlayerEngine tracker did not classify target zombie as hostile");
            helper.assertTrue(defensePriority[0] > 0.0f,
                    "MobDefenseChain did not activate; priority=" + defensePriority[0]);
            helper.assertTrue(botDamagedZombie[0],
                    "hostile was not damaged by the bot; botHp=" + bot[0].getHealth()
                            + " zombieHp=" + zombie[0].getHealth());
            helper.assertTrue(bot[0].isAlive(), "bot died before defending itself");
            AMCP.LOG.info("[AMCP] reflex-check botHp={} zombieHp={} hostiles={} defensePriority={}",
                    bot[0].getHealth(), zombie[0].getHealth(), observedHostiles[0], defensePriority[0]);
            AMCP.REGISTRY.remove(bot[0].getUUID());
        });
    }

    @GameTest(template = "platform", timeoutTicks = 200, batch = "amcp_reflex_phantom")
    public static void botAutoCountersSwoopingPhantomWithoutFleeing(GameTestHelper helper) {
        var level = helper.getLevel();
        var server = level.getServer();
        server.setDifficulty(Difficulty.EASY, true);
        Vec3 spawn = helper.absoluteVec(new Vec3(2.5, 2.0, 2.5));
        ServerPlayer[] bot = {null};
        net.minecraft.world.entity.monster.Phantom[] phantom = {null};
        float[] initialPhantomHp = {0.0f};
        boolean[] damagedPhantom = {false};

        boolean accepted = FakePlayer.createFake(server, "AMCPPhantomDef", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    // HP 11.0 (< 14.0 ENGAGE_HP) without a shield, sword in slot 4:
                    // must still auto-counter swooping Phantom without entering DANGER flee.
                    fake.setHealth(11.0f);
                    fake.getInventory().clearContent();
                    fake.getInventory().setItem(4, new ItemStack(Items.STONE_SWORD));
                    fake.getInventory().selected = 0;
                    AMCP.REGISTRY.bind(fake, ServerHooks.BOT_NAME, true);
                });
        helper.assertTrue(accepted, "phantom defender body not accepted");

        helper.runAfterDelay(3, () -> {
            helper.assertTrue(bot[0] != null, "phantom defender did not spawn");
            phantom[0] = helper.spawnWithNoFreeWill(EntityType.PHANTOM, new Vec3(2.5, 3.8, 4.2));
            phantom[0].setNoAi(true);
            phantom[0].setTarget(bot[0]);
            initialPhantomHp[0] = phantom[0].getHealth();
        });

        helper.onEachTick(() -> {
            if (bot[0] == null || phantom[0] == null) return;
            phantom[0].setTarget(bot[0]);
            phantom[0].clearFire();
            AMCP.REGISTRY.tickServer();
            if (phantom[0].getHealth() < initialPhantomHp[0]
                    && phantom[0].getLastHurtByMob() == bot[0]) {
                damagedPhantom[0] = true;
            }
        });

        helper.succeedWhen(() -> {
            helper.assertTrue(bot[0] != null && phantom[0] != null, "waiting for phantom fixture");
            CharacterRuntime rt = AMCP.REGISTRY.primary();
            helper.assertTrue(rt != null, "runtime not bound");
            helper.assertTrue(rt.safety().state() != SafetyGovernor.State.DANGER,
                    "bot at 11 HP should not panic-flee in DANGER from swooping Phantom: " + rt.safety().state());
            helper.assertTrue(damagedPhantom[0],
                    "automated proximity combat did not slash swooping Phantom; phantomHp=" + phantom[0].getHealth());
            helper.assertTrue(bot[0].getMainHandItem().is(Items.STONE_SWORD),
                    "automated proximity combat did not equip stone_sword");
            AMCP.REGISTRY.remove(bot[0].getUUID());
        });
    }
}
