package io.github.amcp;

import com.mojang.authlib.GameProfile;
import dev.anvilcraft.rg.sd.entity.FakePlayer;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.UUID;

/** Phase 8: signed pool parsing, pre-join profile injection, and runtime refresh. */
@GameTestHolder(AMCP.MODID)
@PrefixGameTestTemplate(false)
public final class SkinTests {

    private static final String SYNTHETIC_TEXTURE_BASE64 = "eyJ0ZXh0dXJlcyI6e319"; // {"textures":{}}

    @GameTest(template = "empty", timeoutTicks = 40, batch = "amcp_skin_apply")
    public static void signedEntryIsAppliedToGameProfile(GameTestHelper helper) {
        SkinPool.install("""
                [{"id":"test","value":"%s","signature":"c2ln",
                  "model":"classic","source":"manual","licence":"test","attribution":""}]
                """.formatted(SYNTHETIC_TEXTURE_BASE64));
        GameProfile profile = new GameProfile(UUID.randomUUID(), "XiaoJing");
        helper.assertTrue(SkinPool.apply(profile), "signed skin was not applied");
        var textures = profile.getProperties().get("textures");
        helper.assertTrue(textures != null && !textures.isEmpty(), "textures property missing");
        helper.assertTrue(SYNTHETIC_TEXTURE_BASE64.equals(textures.iterator().next().value()),
                "wrong texture value");
        helper.assertTrue("c2ln".equals(textures.iterator().next().signature()),
                "wrong signature");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 40, batch = "amcp_skin_invalid")
    public static void invalidEntryIsRejected(GameTestHelper helper) {
        SkinPool.install("""
                [{"id":"broken","value":"","signature":"","model":"classic",
                  "source":"manual","licence":"test","attribution":""}]
                """);
        GameProfile profile = new GameProfile(UUID.randomUUID(), "XiaoJing");
        helper.assertTrue(!SkinPool.apply(profile), "invalid skin was applied");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 40, batch = "amcp_skin_corrupted")
    public static void corruptedSignatureOrValueIsDetected(GameTestHelper helper) {
        // Corrupted base64 value, missing textures JSON, and corrupt signature
        SkinPool.install("""
                [
                  {"id":"corrupt_val","value":"!!!not-base64!!!","signature":"c2ln","model":"classic","source":"manual","licence":"","attribution":""},
                  {"id":"no_textures","value":"dGVzdA==","signature":"c2ln","model":"classic","source":"manual","licence":"","attribution":""},
                  {"id":"corrupt_sig","value":"%s","signature":"???bad-sig???","model":"classic","source":"manual","licence":"","attribution":""}
                ]
                """.formatted(SYNTHETIC_TEXTURE_BASE64));
        helper.assertTrue(SkinPool.size() == 0, "corrupted entries were not rejected: " + SkinPool.size());
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 40, batch = "amcp_skin_bundled")
    public static void bundledSkinPoolLoadsMultipleEntries(GameTestHelper helper) {
        int count = SkinPool.load(null);
        helper.assertTrue(count >= 3, "bundled skin pool has fewer than 3 entries: " + count);

        boolean hasClassic = false;
        boolean hasSlim = false;
        for (var entry : SkinPool.entries()) {
            helper.assertTrue(entry.valid(), "bundled entry invalid: " + entry.id());
            helper.assertTrue(entry.value() != null && !entry.value().isEmpty(), "empty value in " + entry.id());
            helper.assertTrue(entry.signature() != null && !entry.signature().isEmpty(), "empty signature in " + entry.id());
            if ("classic".equalsIgnoreCase(entry.model())) hasClassic = true;
            if ("slim".equalsIgnoreCase(entry.model())) hasSlim = true;
        }
        helper.assertTrue(hasClassic, "skin pool missing classic model");
        helper.assertTrue(hasSlim, "skin pool missing slim model");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 40, batch = "amcp_skin_first_packet")
    public static void firstPacketCarriesSkinOnSpawn(GameTestHelper helper) {
        SkinPool.load(null);
        var server = helper.getLevel().getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(1.5, 2.0, 1.5));
        ServerPlayer[] bot = {null};

        boolean accepted = FakePlayer.createFake(server, "AMCPSkinFirst", spawn, Vec2.ZERO,
                helper.getLevel(), GameType.SURVIVAL, false, fake -> {
                    bot[0] = fake;
                    // Gate Phase 8a: Assert textures property is present inside spawn callback
                    // (before any client packet or broadcast occurs)
                    var textures = fake.getGameProfile().getProperties().get("textures");
                    helper.assertTrue(textures != null && !textures.isEmpty(),
                            "GameProfile missing textures property on spawn callback");
                    var prop = textures.iterator().next();
                    helper.assertTrue(prop.value() != null && !prop.value().isEmpty(), "empty texture value");
                    helper.assertTrue(prop.signature() != null && !prop.signature().isEmpty(), "empty texture signature");
                });
        helper.assertTrue(accepted, "body creation not accepted");
        helper.runAfterDelay(2, helper::succeed);
    }

    @GameTest(template = "empty", timeoutTicks = 40, batch = "amcp_skin_refresh")
    public static void runtimeSwitchViaInfoPacketRefresh(GameTestHelper helper) {
        SkinPool.load(null);
        helper.assertTrue(SkinPool.size() >= 2, "need >= 2 entries for runtime switch test");

        var server = helper.getLevel().getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(1.5, 2.0, 1.5));
        ServerPlayer[] bot = {null};

        boolean accepted = FakePlayer.createFake(server, "AMCPSkinSwitch", spawn, Vec2.ZERO,
                helper.getLevel(), GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(accepted, "body creation not accepted");

        helper.runAfterDelay(3, () -> {
            var player = bot[0];
            int originalEntityId = player.getId();
            UUID originalUuid = player.getUUID();

            var firstEntry = SkinPool.entries().get(0);
            var secondEntry = SkinPool.entries().get(1);

            // Apply first skin
            boolean initialApplied = SkinPool.apply(player.getGameProfile(), firstEntry.id());
            helper.assertTrue(initialApplied, "failed to apply initial skin");
            var textures1 = player.getGameProfile().getProperties().get("textures").iterator().next();
            helper.assertTrue(firstEntry.value().equals(textures1.value()), "initial texture mismatch");

            // Gate Phase 8b: Runtime switch via info-packet refresh within 2 s (40 ticks timeout)
            long startTick = helper.getTick();
            boolean refreshed = SkinPool.refresh(player, secondEntry.id());
            helper.assertTrue(refreshed, "runtime refresh failed");

            // Verify GameProfile textures updated
            var textures2 = player.getGameProfile().getProperties().get("textures").iterator().next();
            helper.assertTrue(secondEntry.value().equals(textures2.value()), "refreshed texture mismatch");
            helper.assertTrue(!textures1.value().equals(textures2.value()), "skin did not change");

            // Verify body was NOT destroyed or recreated (entityId & UUID unchanged)
            helper.assertTrue(player.getId() == originalEntityId, "body entityId changed (recreated)");
            helper.assertTrue(player.getUUID().equals(originalUuid), "body UUID changed (recreated)");

            long elapsed = helper.getTick() - startTick;
            helper.assertTrue(elapsed < 40, "runtime refresh exceeded 2 s: " + elapsed + " ticks");
            AMCP.LOG.info("[AMCP] Phase 8b Runtime Skin Switch PASSED: from={} to={} in {} ticks",
                    firstEntry.id(), secondEntry.id(), elapsed);
            helper.succeed();
        });
    }
}
