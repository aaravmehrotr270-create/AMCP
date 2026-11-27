package io.github.amcp;

import com.player2.playerengine.automaton.api.pathing.goals.Goal;
import com.player2.playerengine.automaton.api.pathing.goals.GoalNearUnoccluded;
import com.player2.playerengine.util.helpers.EntityHelper;
import dev.anvilcraft.rg.sd.entity.FakePlayer;
import io.github.amcp.exec.Actuator;
import io.github.amcp.exec.InteractActuator;
import io.github.amcp.exec.MineActuator;
import io.github.amcp.exec.SafetyActuator;
import io.github.amcp.snapshot.EventJournal;
import io.github.amcp.snapshot.EventKind;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.entity.monster.warden.Warden;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.Map;

/** Regression GameTests for r71 wall-mining look ownership, spirit filtering, and mainhand yielding. */
@GameTestHolder(AMCP.MODID)
@PrefixGameTestTemplate(false)
public final class CombatAndSafetyGameTests {

    @GameTest(template = "platform", timeoutTicks = 40, batch = "amcp_combat_r71")
    public static void combatYieldSpiritFilterAndLookOwnership(GameTestHelper helper) {
        BodyResourceLock lock = new BodyResourceLock();
        CharacterContext ctx = new CharacterContext() {
            @Override public String name() { return "TestR71"; }
            @Override public long tick() { return 0L; }
            @Override public net.minecraft.server.level.ServerPlayer body() { return null; }
            @Override public IntentArbiter arbiter() { return null; }
            @Override public SafetyGovernor safety() { return null; }
            @Override public BodyResourceLock resourceLock() { return lock; }
            @Override public EventJournal journal() { return null; }
            @Override public PuppetDriver driver() { return null; }
            @Override public com.player2.playerengine.PlayerEngineController controller() { return null; }
            @Override public boolean building() { return false; }
            @Override public void speak(String line, int delayTicks) {}
            @Override public void interruptSpeech() {}
            @Override public io.github.amcp.vision.VisionService vision() { return null; }
        };
        SafetyGovernor safety = new SafetyGovernor(ctx);
        helper.assertTrue(lock.tryAcquire(BodyResourceLock.Slot.MAINHAND, "safety.combat", BodyResourceLock.PRIORITY_REFLEX),
                "safety.combat should acquire mainhand");
        helper.assertFalse(lock.tryAcquire(BodyResourceLock.Slot.MAINHAND, "interact.attack", BodyResourceLock.PRIORITY_INTENT),
                "intent must not acquire mainhand while safety.combat holds it");
        safety.yieldMainhandForIntent(null);
        helper.assertTrue(lock.tryAcquire(BodyResourceLock.Slot.MAINHAND, "interact.attack", BodyResourceLock.PRIORITY_INTENT),
                "intent must acquire mainhand after safety yield");
        lock.release(BodyResourceLock.Slot.MAINHAND, "interact.attack");
        helper.assertTrue(lock.tryAcquire(BodyResourceLock.Slot.MAINHAND, "interact.eat", BodyResourceLock.PRIORITY_INTENT),
                "eat must acquire mainhand after safety yield");

        helper.assertTrue(SafetyGovernor.isUntargetableSpiritId("evilcraft:vengeance_spirit"),
                "SafetyGovernor should filter EvilCraft Vengeance Spirit");
        helper.assertFalse(SafetyGovernor.isUntargetableSpiritId("minecraft:enderman"),
                "SafetyGovernor must not filter Enderman");
        helper.assertTrue(EntityHelper.isUntargetableSpiritId("evilcraft:vengeance_spirit"),
                "EntityHelper should filter EvilCraft Vengeance Spirit");
        helper.assertFalse(EntityHelper.isUntargetableSpiritId("minecraft:hoglin"),
                "EntityHelper must not filter Hoglin");

        helper.assertFalse(InteractActuator.shouldFaceCombatTarget(true, true, true, false, 4.0, true),
                "must not override camera while mining blocking wall");
        helper.assertFalse(InteractActuator.shouldFaceCombatTarget(false, false, true, false, 9.0, false),
                "must not override camera while pathing behind wall without LOS");
        helper.assertTrue(InteractActuator.shouldFaceCombatTarget(false, true, true, false, 6.0, true),
                "should face target once unoccluded and in melee reach");

        EventJournal journal = new EventJournal();
        PerceptionEvents perception = new PerceptionEvents(journal, () -> 1L);
        IntentArbiter arbiter = new IntentArbiter(perception);
        arbiter.register(new Actuator() {
            @Override public Intent.Kind kind() { return Intent.Kind.INTERACT; }
            @Override public void start(Intent intent) {}
            @Override public Status tick() { return Status.FINISHED; }
            @Override public void stop(String reason) {}
            @Override public IntentResult evaluate(Intent intent) {
                return IntentResult.failed(intent, "MAINHAND_BUSY:safety.combat");
            }
        });
        Intent attack = Intent.command(Intent.Kind.INTERACT, "mind.attack", 75, Map.of(), "attacked", 200L);
        helper.assertTrue(arbiter.submit(attack, null).isAccepted(), "attack intent accepted");
        arbiter.tick(1L, null);
        boolean sawReason = journal.since(-1L).stream()
                .anyMatch(e -> e.kind() == EventKind.INTENT_FINISHED
                        && e.detail().contains("FAILED (MAINHAND_BUSY:safety.combat)"));
        helper.assertTrue(sawReason, "INTENT_FINISHED perception event should include failure reason");
        helper.succeed();
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 100, batch = "amcp_combat_r72_pickup")
    public static void pickupPartialStackWhenInventoryFullAndNoLoopOnUncollectibleDrops(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(5.5, 2.0, 5.5));
        ServerPlayer[] bot = {null};
        boolean created = FakePlayer.createFake(server, "AMCPPupPick72", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    for (int i = 0; i < 35; i++) {
                        fake.getInventory().setItem(i, new ItemStack(Items.DIRT, 64));
                    }
                    fake.getInventory().setItem(35, new ItemStack(Items.COBBLESTONE, 16));
                });
        helper.assertTrue(created, "pickup test bot not created");

        TestCharacter ch = new TestCharacter().body(bot[0]);
        MineActuator mine = new MineActuator(ch);
        ch.arbiter().register(mine);

        // Spawn one mergeable cobblestone drop at feet and one uncollectible apple drop 4 blocks away.
        ItemEntity cobbleDrop = new ItemEntity(level, spawn.x, spawn.y, spawn.z, new ItemStack(Items.COBBLESTONE, 4));
        cobbleDrop.setNoPickUpDelay();
        ItemEntity appleDrop = new ItemEntity(level, spawn.x + 4.0, spawn.y, spawn.z, new ItemStack(Items.APPLE, 1));
        appleDrop.setNoPickUpDelay();
        level.addFreshEntity(cobbleDrop);
        level.addFreshEntity(appleDrop);

        Intent autoDrops = Intent.command(Intent.Kind.MINE, "java.drops", 15,
                Map.of("radius", 8), "drops within 8 blocks collected", 200L);
        helper.assertTrue(ch.arbiter().submit(autoDrops, ch.driver()).isAccepted(),
                "java.drops must be accepted when mergeable drop exists despite 0 free slots");

        helper.succeedWhen(() -> {
            ch.advance(1L);
            ch.arbiter().tick(ch.tick(), ch.driver());
            IntentResult done = ch.arbiter().resultOf(autoDrops.id());
            if (done == null) {
                helper.fail("waiting for java.drops pickup completion");
                return;
            }
            helper.assertTrue(done.status() == IntentResult.Status.SUCCEEDED,
                    "java.drops must succeed rather than loop INVENTORY_FULL, got " + done);
            helper.assertTrue(bot[0].getInventory().getItem(35).getCount() == 20,
                    "cobblestone stack should merge from 16 to 20, got " + bot[0].getInventory().getItem(35).getCount());

            // Second java.drops with only the uncollectible apple remaining must also finish SUCCEEDED (not INVENTORY_FULL).
            Intent secondSweep = Intent.command(Intent.Kind.MINE, "java.drops", 15,
                    Map.of("radius", 8), "drops within 8 blocks collected", 400L);
            ch.arbiter().submit(secondSweep, ch.driver());
            ch.arbiter().tick(ch.tick() + 1L, ch.driver());
            IntentResult secondDone = ch.arbiter().resultOf(secondSweep.id());
            helper.assertTrue(secondDone != null && secondDone.status() == IntentResult.Status.SUCCEEDED,
                    "second java.drops with only uncollectible apple must finish SUCCEEDED, got " + secondDone);
        });
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 40, batch = "amcp_combat_r72_unoccluded")
    public static void goalNearUnoccludedAcceptsOpenSlopeAndRejectsSolidRoof(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos origin = helper.absolutePos(new BlockPos(5, 2, 5));
        // Build a solid roof at y+3 above (0..1, y, 0..2), leaving +X step (dx=2) open overhead.
        for (int dx = 0; dx <= 1; dx++) {
            for (int dz = 0; dz <= 2; dz++) {
                level.setBlock(origin.offset(dx, 3, dz), Blocks.STONE.defaultBlockState(), 3);
            }
        }
        // Step block at (2, 1, 1) next to target (1, 1, 1): open air above stand (2, 2, 1) with clear eye ray to (1, 1, 1).
        level.setBlock(origin.offset(2, 1, 1), Blocks.STONE.defaultBlockState(), 3);

        BlockPos target = origin.offset(1, 1, 1);
        Goal goal = GoalNearUnoccluded.forTarget(target, 2, level);
        helper.assertTrue(goal instanceof GoalNearUnoccluded,
                "expected GoalNearUnoccluded around roofed room with open stands, got " + goal);
        // Stand above the solid roof must be rejected.
        helper.assertFalse(goal.isInGoal(origin.getX() + 1, origin.getY() + 4, origin.getZ() + 1),
                "stand separated by solid stone roof must be rejected");
        // Elevated open step (2, 2, 1) has clear eye ray to (1, 1, 1) and must be accepted (no waist-ray rejection).
        helper.assertTrue(goal.isInGoal(origin.getX() + 2, origin.getY() + 2, origin.getZ() + 1),
                "open sloped stand with clear eye ray must be accepted");
        helper.succeed();
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 180, batch = "amcp_combat_r75_overpowered_warden")
    public static void wardenTriggersImmediateDangerFleeUnlessExplicitlyTargeted(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        Difficulty prevDifficulty = level.getDifficulty();
        server.setDifficulty(Difficulty.EASY, true);
        Vec3 spawn = helper.absoluteVec(new Vec3(2.5, 2.0, 5.5));
        ServerPlayer[] bot = {null};
        boolean created = FakePlayer.createFake(server, "AMCPWarden75", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    fake.getInventory().setItem(0, new ItemStack(Items.IRON_SWORD));
                    fake.getInventory().selected = 0;
                    fake.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.IRON_CHESTPLATE));
                    fake.setHealth(20.0f);
                });
        helper.assertTrue(created, "warden flee test bot not created");

        TestCharacter ch = new TestCharacter().body(bot[0]);
        SafetyGovernor governor = ch.safety();
        ch.arbiter().register(new SafetyActuator(ch));
        ch.arbiter().register(new Actuator() {
            @Override public Intent.Kind kind() { return Intent.Kind.MOVE; }
            @Override public void start(Intent intent) {}
            @Override public Status tick() { return Status.RUNNING; }
            @Override public void stop(String reason) {}
            @Override public IntentResult evaluate(Intent intent) { return IntentResult.succeeded(intent, "moving"); }
        });
        ch.arbiter().register(new Actuator() {
            @Override public Intent.Kind kind() { return Intent.Kind.INTERACT; }
            @Override public void start(Intent intent) {}
            @Override public Status tick() { return Status.RUNNING; }
            @Override public void stop(String reason) {}
            @Override public IntentResult evaluate(Intent intent) { return IntentResult.succeeded(intent, "attacking"); }
        });

        Warden warden = EntityType.WARDEN.create(level);
        helper.assertTrue(warden != null, "warden entity failed to create");
        warden.moveTo(spawn.x + 8.5, spawn.y, spawn.z, 0.0f, 0.0f);
        level.addFreshEntity(warden);

        try {
            // Even while traveling (> 8 blocks away), overpowered Warden must trigger immediate DANGER flee.
            Intent travel = Intent.command(Intent.Kind.MOVE, "mind.move", 60, Map.of(), "walk", 400L);
            helper.assertTrue(ch.arbiter().submit(travel, ch.driver()).isAccepted(), "travel intent must be accepted");
            ch.advance(1L);
            governor.tick(bot[0], ch.arbiter(), ch.driver());

            helper.assertTrue(governor.state() == SafetyGovernor.State.DANGER,
                    "traveling near Warden (8.5 blocks) must immediately enter DANGER, got " + governor.state());
            helper.assertTrue("HOSTILE_NEARBY".equals(governor.reason()),
                    "expected HOSTILE_NEARBY flee reason against Warden, got " + governor.reason());
            helper.assertTrue(ch.arbiter().active() != null && ch.arbiter().active().kind() == Intent.Kind.SAFETY,
                    "active intent must switch to SAFETY flee");

            // Move Warden away first so SafetyGovernor clears DANGER cleanly (RECOVERY_TICKS=100)
            // and SafetyActuator finishes before submitting explicit mind.attack.
            warden.moveTo(spawn.x + 40.0, spawn.y, spawn.z, 0.0f, 0.0f);
            for (int i = 0; i < 105; i++) {
                ch.advance(1L);
                governor.tick(bot[0], ch.arbiter(), ch.driver());
                ch.arbiter().tick(ch.tick(), ch.driver());
            }
            helper.assertTrue(governor.state() != SafetyGovernor.State.DANGER,
                    "governor should clear DANGER after Warden is out of range, got " + governor.state());

            Intent explicitAttack = Intent.command(Intent.Kind.INTERACT, "mind.attack", 80,
                    Map.of("entity", "warden"), "attack warden", 400L);
            helper.assertTrue(ch.arbiter().submit(explicitAttack, ch.driver()).isAccepted(),
                    "explicit mind.attack against warden must be accepted");
            warden.moveTo(spawn.x + 6.0, spawn.y, spawn.z, 0.0f, 0.0f);
            ch.advance(1L);
            governor.tick(bot[0], ch.arbiter(), ch.driver());
            helper.assertTrue(governor.state() != SafetyGovernor.State.DANGER,
                    "explicit mind.attack at healthy HP must NOT be preempted by flee, got " + governor.state());

            helper.succeed();
        } finally {
            ch.driver().hardStop();
            warden.discard();
            bot[0].kill();
            server.setDifficulty(prevDifficulty, true);
        }
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 60, batch = "amcp_combat_r75_overpowered_attr")
    public static void highAttributeNormalMobTriggersOverpoweredFlee(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        Difficulty prevDifficulty = level.getDifficulty();
        server.setDifficulty(Difficulty.EASY, true);
        Vec3 spawn = helper.absoluteVec(new Vec3(5.5, 2.0, 5.5));
        ServerPlayer[] bot = {null};
        boolean created = FakePlayer.createFake(server, "AMCPBossAttr75", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    fake.getInventory().setItem(0, new ItemStack(Items.IRON_SWORD));
                    fake.getInventory().selected = 0;
                    fake.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.IRON_CHESTPLATE));
                    fake.setHealth(20.0f);
                });
        helper.assertTrue(created, "attribute overmatch bot not created");

        TestCharacter ch = new TestCharacter().body(bot[0]);
        SafetyGovernor governor = ch.safety();
        ch.arbiter().register(new SafetyActuator(ch));

        Zombie normalZombie = EntityType.ZOMBIE.create(level);
        Zombie bossZombie = EntityType.ZOMBIE.create(level);
        helper.assertTrue(normalZombie != null && bossZombie != null, "test zombies failed to create");
        try {
            // 1. Ordinary Zombie (20 HP, 3 dmg) within 6 blocks: fightable, not DANGER.
            normalZombie.moveTo(spawn.x + 6.0, spawn.y, spawn.z, 0.0f, 0.0f);
            level.addFreshEntity(normalZombie);
            ch.advance(1L);
            governor.tick(bot[0], ch.arbiter(), ch.driver());
            helper.assertTrue(governor.state() != SafetyGovernor.State.DANGER,
                    "ordinary single zombie with iron gear should NOT trigger flee, got " + governor.state());
            normalZombie.discard();

            // 2. Attribute-boosted mini-boss Zombie (120 HP, 12 armor, 18 attack dmg) within 6 blocks: overpowered -> immediate DANGER flee.
            var maxHpAttr = bossZombie.getAttribute(Attributes.MAX_HEALTH);
            if (maxHpAttr != null) maxHpAttr.setBaseValue(120.0);
            var armorAttr = bossZombie.getAttribute(Attributes.ARMOR);
            if (armorAttr != null) armorAttr.setBaseValue(12.0);
            var dmgAttr = bossZombie.getAttribute(Attributes.ATTACK_DAMAGE);
            if (dmgAttr != null) dmgAttr.setBaseValue(18.0);
            bossZombie.setHealth(120.0f);
            bossZombie.moveTo(spawn.x + 6.0, spawn.y, spawn.z, 0.0f, 0.0f);
            level.addFreshEntity(bossZombie);

            ch.advance(1L);
            governor.tick(bot[0], ch.arbiter(), ch.driver());
            helper.assertTrue(governor.state() == SafetyGovernor.State.DANGER,
                    "attribute-overpowered modded/boss mob must trigger immediate DANGER flee, got " + governor.state());
            helper.assertTrue("HOSTILE_NEARBY".equals(governor.reason()),
                    "expected HOSTILE_NEARBY for attribute-overpowered mob, got " + governor.reason());

            helper.succeed();
        } finally {
            ch.driver().hardStop();
            normalZombie.discard();
            bossZombie.discard();
            bot[0].kill();
            server.setDifficulty(prevDifficulty, true);
        }
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 40, batch = "amcp_combat_r77_guards")
    public static void r77PortableStorageFilterStrictBiomeAndRangedImmunityGuards(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(5.5, 2.0, 5.5));
        ServerPlayer[] bot = {null};
        boolean created = FakePlayer.createFake(server, "AMCPR77Guard", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(created, "r77 guard test bot not created");

        try {
            // 1. BUG-10: furnace/chest blocks (even with stacked count or container component) must NOT be portable bags.
            helper.assertFalse(ModpackPlayerBridge.isPortableStorage(new ItemStack(Items.FURNACE, 2)),
                    "stacked furnace must not be classified as portable storage");
            helper.assertFalse(ModpackPlayerBridge.isPortableStorage(new ItemStack(Items.FURNACE, 1)),
                    "single furnace must not be classified as portable storage");
            helper.assertFalse(ModpackPlayerBridge.isPortableStorage(new ItemStack(Items.CHEST, 1)),
                    "placeable chest block must not be classified as portable storage");
            helper.assertTrue(ModpackPlayerBridge.isPortableStorage(new ItemStack(Items.SHULKER_BOX, 1)),
                    "shulker box count=1 must remain portable storage");
            helper.assertTrue(ModpackPlayerBridge.isPortableStorage(new ItemStack(Items.BUNDLE, 1)),
                    "bundle count=1 must remain portable storage");

            // 2. BUG-09: strict namespaced/snake_case biome predicate must NOT match vanilla forest fallback.
            var forestHolder = level.registryAccess()
                    .registryOrThrow(net.minecraft.core.registries.Registries.BIOME)
                    .getHolderOrThrow(net.minecraft.world.level.biome.Biomes.FOREST);
            helper.assertFalse(BiomeLocator.predicateForQuery("ars_nouveau:archwood_forest").test(forestHolder),
                    "strict ars_nouveau:archwood_forest query must not fall back to minecraft:forest");
            helper.assertTrue(BiomeLocator.predicateForQuery("森林").test(forestHolder),
                    "generic forest query must still match minecraft:forest");

            // 3. Ranged-first selection & ammo check + armor/ammo preservation.
            bot[0].getInventory().clearContent();
            bot[0].getInventory().setItem(0, new ItemStack(Items.IRON_SWORD));
            bot[0].getInventory().setItem(1, new ItemStack(Items.BOW));
            helper.assertTrue(InventoryPolicy.findBestRangedWeaponSlot(bot[0]) < 0,
                    "unarmed bow without arrows must not be selected as ready ranged weapon");
            bot[0].getInventory().setItem(2, new ItemStack(Items.ARROW, 16));
            helper.assertTrue(InventoryPolicy.findBestRangedWeaponSlot(bot[0]) == 1,
                    "bow with arrows must be selected at slot 1");
            helper.assertTrue(InventoryPolicy.bestCarriedWeaponDamage(bot[0]) >= 7.0,
                    "ready ranged weapon must contribute >= 7.0 effective weapon rating");

            // 4. BUG-15: SafetyGovernor immune mark skips non-aggroed targets during threat scan.
            Zombie dummy = EntityType.ZOMBIE.create(level);
            helper.assertTrue(dummy != null, "dummy zombie failed to create");
            dummy.setInvulnerable(true);
            TestCharacter ch = new TestCharacter().body(bot[0]);
            ch.safety().markCombatImmune(dummy.getUUID(), level.getGameTime());
            helper.assertTrue(ch.safety().isCombatImmuneIgnored(dummy.getUUID(), level.getGameTime()),
                    "marked combat immune target must be ignored within TTL");
            dummy.discard();

            // 5. BUG-12: Dedicated-server-safe guidebook text holder extraction prefers key + langMap.
            String extracted = ModpackGuidebookBridge.extractHolderOrString(
                    new FakeModonomiconTextHolder(),
                    java.util.Map.of("book.modonomicon.test.title", "Mekanism Infuser Guide"));
            helper.assertTrue("Mekanism Infuser Guide".equals(extracted),
                    "extractHolderOrString must resolve langMap key without calling client getString(): " + extracted);

            // 6. Ranged-first weapon & ammo classification excludes crafting parts and shelves.
            helper.assertTrue(InventoryPolicy.isRangedWeaponId("immersiveengineering", "revolver", false),
                    "IE revolver must classify as ranged weapon");
            helper.assertTrue(InventoryPolicy.isRangedWeaponId("reliquary", "handgun", false),
                    "Reliquary handgun must classify as ranged weapon");
            helper.assertTrue(InventoryPolicy.isRangedWeaponId("create", "potato_cannon", false),
                    "Create potato cannon must classify as ranged weapon");
            helper.assertTrue(InventoryPolicy.isRangedWeaponId("pneumaticcraft", "minigun", false),
                    "PNC minigun must classify as ranged weapon");
            helper.assertTrue(InventoryPolicy.isRangedWeaponId("ars_nouveau", "novice_spell_book", false),
                    "Ars Nouveau spellbook must classify as ranged weapon");
            helper.assertTrue(InventoryPolicy.isRangedWeaponId("irons_spellbooks", "graybeard_staff", false),
                    "Iron's Spellbooks staff must classify as ranged weapon");
            helper.assertFalse(InventoryPolicy.isRangedWeaponId("immersiveengineering", "gunpart_barrel", false),
                    "gunpart_barrel must not classify as ranged weapon");
            helper.assertFalse(InventoryPolicy.isRangedWeaponId("minecraft", "bookshelf", false),
                    "bookshelf must not classify as ranged weapon");
            helper.assertFalse(InventoryPolicy.isRangedWeaponId("irons_spellbooks", "scroll", false),
                    "scroll must not auto-select without explicit opt-in");
            helper.assertTrue(InventoryPolicy.isRangedWeaponId("irons_spellbooks", "scroll", true),
                    "scroll must classify as ranged weapon when explicit opt-in is enabled");
            helper.assertTrue(InventoryPolicy.isRangedAmmoId("casull")
                    && InventoryPolicy.isRangedAmmoId("spectral_arrow")
                    && !InventoryPolicy.isRangedAmmoId("empty_casing"),
                    "ranged ammo classifier must include rounds/arrows and exclude empty casings");

            helper.succeed();
        } finally {
            bot[0].kill();
        }
    }

    @GameTest(template = "scaffold_arena", timeoutTicks = 40, batch = "amcp_combat_r79_guards")
    public static void r79FakePlayerCleanupAndPitRetreatGuards(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var server = level.getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(5.5, 2.0, 5.5));
        ServerPlayer[] bot = {null};
        boolean created = FakePlayer.createFake(server, "AMCPR79", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(created, "r79 guard test bot not created");
        try {
            TestCharacter ch = new TestCharacter().body(bot[0]);
            PuppetDriver driver = new PuppetDriver(bot[0], ch);
            ch.driver(driver);

            // 1. ConversationManager.queueData must not leak dead FakePlayer references after unregister.
            var character = new com.player2.playerengine.player2api.Character(
                    "amcp", "AMCPR79", "R79", "", "", "", new String[0]);
            var controller = new com.player2.playerengine.PlayerEngineController(
                    driver.baritone(), character, "amcp", bot[0]);
            ch.controller(controller);
            com.player2.playerengine.player2api.manager.ConversationManager.getOrCreateEventQueueData(controller);
            java.util.UUID botUuid = bot[0].getUUID();
            helper.assertTrue(
                    com.player2.playerengine.player2api.manager.ConversationManager.queueData.containsKey(botUuid),
                    "queueData should contain bot before unregister");
            com.player2.playerengine.PlayerEngineController.unregisterFromGlobalRegistry(botUuid);
            helper.assertFalse(
                    com.player2.playerengine.player2api.manager.ConversationManager.queueData.containsKey(botUuid),
                    "queueData must be removed on unregisterFromGlobalRegistry to avoid FakePlayer retention");

            // 2. RetreatPlanner inside a walled pit with a 1-block-wide exit finds a valid escape candidate.
            for (int y = 2; y <= 4; y++) {
                for (int dx = -2; dx <= 2; dx++) {
                    for (int dz = -2; dz <= 2; dz++) {
                        if (Math.abs(dx) == 2 || Math.abs(dz) == 2) {
                            if (!(dx == 2 && dz == 0 && (y == 2 || y == 3))) {
                                helper.setBlock(new BlockPos(5 + dx, y, 5 + dz), net.minecraft.world.level.block.Blocks.COBBLESTONE);
                            }
                        }
                    }
                }
            }
            helper.setBlock(new BlockPos(7, 2, 5), net.minecraft.world.level.block.Blocks.AIR);
            helper.setBlock(new BlockPos(7, 3, 5), net.minecraft.world.level.block.Blocks.AIR);
            helper.setBlock(new BlockPos(8, 2, 5), net.minecraft.world.level.block.Blocks.AIR);
            helper.setBlock(new BlockPos(8, 3, 5), net.minecraft.world.level.block.Blocks.AIR);

            RetreatPlanner planner = new RetreatPlanner(bot[0], ch, driver.baritone());
            Zombie threat = EntityType.ZOMBIE.create(level);
            helper.assertTrue(threat != null, "threat zombie failed to create");
            BlockPos threatPos = helper.absolutePos(new BlockPos(4, 2, 5));
            threat.moveTo(threatPos.getX() + 0.5, threatPos.getY(), threatPos.getZ() + 0.5, 0f, 0f);
            level.addFreshEntity(threat);

            RetreatResult first = planner.startRetreat(threat, pos -> { });
            helper.assertTrue(first.target() != null, "retreat planner must choose a valid escape candidate");
            threat.discard();

            helper.succeed();
        } finally {
            if (bot[0] != null) {
                bot[0].kill();
            }
        }
    }

    @GameTest(template = "empty", timeoutTicks = 40, batch = "amcp_combat_r80_guards")
    public static void r80NetherCeilingStepTargetAndVanillaBookshelfGuards(GameTestHelper helper) {
        ServerLevel nether = helper.getLevel().getServer().getLevel(net.minecraft.world.level.Level.NETHER);
        helper.assertTrue(nether != null && nether.dimensionType().hasCeiling(),
                "nether dimension with ceiling expected in GameTestServer");
        BlockPos step = WorldQueryService.computeBiomeStepTarget(
                nether, new BlockPos(0, 64, 0), new BlockPos(200, 64, 0));
        helper.assertTrue(step.getX() > 0 && step.getY() >= nether.getMinBuildHeight() + 4 && step.getY() < 120,
                "ceiling-dimension biome step target must stay below y=120 bedrock roof, got " + step);
        helper.assertFalse(WorldMemoryScanner.isLandmarkCandidate(
                        net.minecraft.world.level.block.Blocks.BOOKSHELF.defaultBlockState()),
                "vanilla bookshelf must not trigger modded key-block landmark noise (UX-03)");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 40, batch = "amcp_combat_r81_guards")
    public static void r81CommandPermissionsAndFishingBobberCategoryGuards(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        var dispatcher = server.getCommands().getDispatcher();
        net.minecraft.commands.CommandSourceStack nonOp = server.createCommandSourceStack().withPermission(0);
        net.minecraft.commands.CommandSourceStack op = server.createCommandSourceStack().withPermission(2);

        String[] opOnlyCommands = {
                "amcp debug",
                "amcp build status",
                "amcp chat hello",
                "amcp character spawn TestBot",
                "amcp character despawn XiaoJing",
                "amcp character delete TestBot",
                "playerengine tpto XiaoJing",
                "playerengine relog"
        };
        for (String cmd : opOnlyCommands) {
            helper.assertTrue(dispatcher.parse(cmd, nonOp).getContext().getCommand() == null,
                    "non-OP must be denied admin command: " + cmd);
            helper.assertTrue(dispatcher.parse(cmd, op).getContext().getCommand() != null,
                    "OP level 2 must be allowed admin command: " + cmd);
        }
        helper.assertTrue(dispatcher.parse("amcp character list", nonOp).getContext().getCommand() != null,
                "non-OP must still be allowed read-only amcp character list");
        var bobberType = net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getOptional(
                net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("playerengine", "custom_fishing_bobber"));
        helper.assertTrue(bobberType.isPresent()
                        && bobberType.get().getCategory() == net.minecraft.world.entity.MobCategory.MISC,
                "playerengine:custom_fishing_bobber must use MobCategory.MISC to avoid no-attributes warning");
        helper.succeed();
    }

    @SuppressWarnings("unused")
    private static final class FakeModonomiconTextHolder {
        public String getKey() {
            return "book.modonomicon.test.title";
        }

        public String getString() {
            throw new AssertionError("Server-side extractor must not call client I18n getString() when getKey() exists");
        }
    }
}
