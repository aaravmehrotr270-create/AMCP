package io.github.amcp;

import io.github.amcp.build.BuildAnalyzer;
import io.github.amcp.build.BuildPlan;
import io.github.amcp.build.BuildProjection;
import io.github.amcp.build.BuildVerifier;
import io.github.amcp.build.SimpleSchematic;
import io.github.amcp.net.BuildProjectionPayload;
import io.netty.buffer.Unpooled;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.Arrays;
import java.util.List;

/**
 * vx1 §9.5: the projection is derived from the verifier's remaining bitset, and
 * the payload survives a real encode/decode with zlib-compressed arrays.
 */
@GameTestHolder(AMCP.MODID)
@PrefixGameTestTemplate(false)
public final class ProjectionTests {

    @GameTest(template = "empty", timeoutTicks = 40, batch = "amcp_projection_payload")
    public static void payloadRoundTripKeepsGeometryAndDiff(GameTestHelper helper) {
        List<String> ids = List.of("minecraft:stone", "minecraft:oak_planks");
        int[] colors = {0xFF888888, 0xFFB8945F};
        int[] geometry = {0, -1, 1, 0};
        long[] bits = {0b1010L};
        BuildProjectionPayload full = new BuildProjectionPayload(
                "plan-1", "procedural:shelter", 10, 64, -3, 2, 2, 1,
                true, true, 0, 1, ids, colors,
                BuildProjectionPayload.compressInts(geometry),
                BuildProjectionPayload.compressLongs(bits));
        BuildProjectionPayload decodedFull = roundTrip(helper, full);
        helper.assertTrue(decodedFull.planId().equals("plan-1"), decodedFull.planId());
        helper.assertTrue(decodedFull.schematicId().equals("procedural:shelter"),
                decodedFull.schematicId());
        helper.assertTrue(decodedFull.originX() == 10 && decodedFull.originY() == 64
                && decodedFull.originZ() == -3, "origin changed in round trip");
        helper.assertTrue(decodedFull.width() == 2 && decodedFull.height() == 2
                && decodedFull.length() == 1, "dims changed in round trip");
        helper.assertTrue(decodedFull.full() && decodedFull.active(), "flags changed");
        helper.assertTrue(decodedFull.currentLayer() == 0 && decodedFull.nextIndex() == 1,
                "layer/target changed");
        helper.assertTrue(decodedFull.paletteIds().equals(ids), "palette changed");
        helper.assertTrue(Arrays.equals(decodedFull.paletteColors(), colors), "colors changed");
        helper.assertTrue(Arrays.equals(
                BuildProjectionPayload.decompressInts(decodedFull.geometry()), geometry),
                "geometry changed");
        helper.assertTrue(Arrays.equals(
                BuildProjectionPayload.decompressLongs(decodedFull.bits()), bits),
                "bits changed");

        BuildProjectionPayload diff = new BuildProjectionPayload(
                "plan-1", "procedural:shelter", 10, 64, -3, 2, 2, 1,
                false, true, 1, -1, ids, colors, new byte[0],
                BuildProjectionPayload.compressLongs(new long[]{0b0100L}));
        BuildProjectionPayload decodedDiff = roundTrip(helper, diff);
        helper.assertTrue(!decodedDiff.full() && decodedDiff.active(), "diff flags changed");
        helper.assertTrue(decodedDiff.nextIndex() == -1, "sentinel target changed");
        helper.assertTrue(decodedDiff.geometry().length == 0, "diff carried geometry");
        helper.assertTrue(Arrays.equals(
                BuildProjectionPayload.decompressLongs(decodedDiff.bits()),
                new long[]{0b0100L}), "diff bits changed");
        helper.succeed();
    }

    private static BuildProjectionPayload roundTrip(GameTestHelper helper,
                                                    BuildProjectionPayload payload) {
        RegistryFriendlyByteBuf buffer = new RegistryFriendlyByteBuf(
                Unpooled.buffer(), helper.getLevel().registryAccess());
        BuildProjectionPayload.STREAM_CODEC.encode(buffer, payload);
        return BuildProjectionPayload.STREAM_CODEC.decode(buffer);
    }

    /**
     * The ghost's remaining set is the verifier's bitset: a placed block clears
     * its bit, and the next target moves on. This is the anti-drift guarantee.
     */
    @GameTest(template = "scaffold_arena", timeoutTicks = 60, batch = "amcp_projection_bits")
    public static void remainingBitsFollowTheWorld(GameTestHelper helper) {
        BlockState[][][] states = new BlockState[2][1][1];
        states[0][0][0] = Blocks.STONE.defaultBlockState();
        states[1][0][0] = Blocks.OAK_PLANKS.defaultBlockState();
        SimpleSchematic schematic = new SimpleSchematic(2, 1, 1, states);
        BlockPos origin = helper.absolutePos(new BlockPos(1, 2, 1));
        helper.setBlock(new BlockPos(1, 2, 1), Blocks.AIR);
        helper.setBlock(new BlockPos(2, 2, 1), Blocks.AIR);

        BuildPlan plan = new BuildPlan("projection:test", origin, schematic,
                BuildAnalyzer.analyze(schematic), List.of(BuildPlan.Stage.LAYERS));
        BuildVerifier verifier = new BuildVerifier(schematic, origin, helper.getLevel());
        BuildProjection projection = BuildProjection.capture("plan-test", plan,
                verifier, helper.getLevel());

        helper.assertTrue(projection != null, "projection was not produced");
        helper.assertTrue(projection.cellCount() == 2, "cell count " + projection.cellCount());
        helper.assertTrue(projection.remainingCount() == 2,
                "fresh projection should have both cells remaining");
        helper.assertTrue(projection.currentLayer() == 0, "current layer should be 0");
        helper.assertTrue(projection.nextIndex() == 0, "next cell should be the first");
        helper.assertTrue("minecraft:stone".equals(projection.blockIdAt(0)),
                "wrong block at 0: " + projection.blockIdAt(0));

        helper.setBlock(new BlockPos(1, 2, 1), Blocks.STONE);
        verifier.markDirty(origin);
        verifier.tick(helper.getLevel().getGameTime() + 1, false);
        verifier.sweepOneLayerNow();
        helper.assertTrue(verifier.mismatched() == 1,
                "verifier still sees " + verifier.mismatched() + " mismatched");
        BuildProjection one = projection.withRemaining(verifier.copyMismatchBits());
        helper.assertTrue(!one.bit(0), "placed cell is still remaining");
        helper.assertTrue(one.bit(1), "missing planks cell is not remaining");
        helper.assertTrue(one.remainingCount() == 1, "remaining " + one.remainingCount());
        helper.assertTrue(one.nextIndex() == 1, "next cell did not move: " + one.nextIndex());

        helper.setBlock(new BlockPos(2, 2, 1), Blocks.OAK_PLANKS);
        verifier.markDirty(origin.offset(1, 0, 0));
        verifier.sweepOneLayerNow();
        helper.assertTrue(verifier.mismatched() == 0,
                "verifier still sees " + verifier.mismatched() + " mismatched");
        BuildProjection done = projection.withRemaining(verifier.copyMismatchBits());
        helper.assertTrue(done.remainingCount() == 0, "ghost cells survived the build");
        helper.assertTrue(done.nextIndex() == -1, "target survived the build");
        helper.assertTrue(done.currentLayer() == -1, "current layer survived the build");
        helper.succeed();
    }
}
