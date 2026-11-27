package io.github.amcp;

import dev.anvilcraft.rg.sd.entity.FakePlayer;
import io.github.amcp.snapshot.EventJournal;
import io.github.amcp.snapshot.Snapshot;
import io.github.amcp.snapshot.SnapshotPublisher;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** v15 Phase 5: strict_survival must not leak wall-occluded blocks or entities. */
@GameTestHolder(AMCP.MODID)
@PrefixGameTestTemplate(false)
public final class PerceptionTests {
    @GameTest(template = "platform", timeoutTicks = 300, batch = "amcp_perception")
    public static void wallOccludedTargetsStayHidden(GameTestHelper helper) {
        var level = helper.getLevel();
        var server = level.getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(2.5, 2.0, 2.5));
        ServerPlayer[] bot = {null};

        boolean accepted = FakePlayer.createFake(server, "AMCPPerception", spawn, Vec2.ZERO,
                level, GameType.SURVIVAL, false, fake -> bot[0] = fake);
        helper.assertTrue(accepted, "SiliconeDolls did not accept perception body");

        helper.runAfterDelay(5, () -> {
            helper.assertTrue(bot[0] != null, "perception body did not spawn");

            // Wall between the bot and the hidden targets.
            for (int y = 2; y <= 4; y++) {
                for (int z = 0; z <= 5; z++) {
                    helper.setBlock(new BlockPos(4, y, z), Blocks.STONE);
                }
            }
            // Visible target in front of the wall.
            helper.setBlock(new BlockPos(3, 2, 1), Blocks.COAL_ORE);
            // Hidden target behind the wall, exposed to air on its far side.
            helper.setBlock(new BlockPos(5, 2, 2), Blocks.DIAMOND_ORE);

            helper.spawnWithNoFreeWill(EntityType.ZOMBIE, new Vec3(3.0, 2.0, 3.0));
            helper.spawnWithNoFreeWill(EntityType.SKELETON, new Vec3(6.0, 2.0, 2.0));
            Vec3 dropPos = helper.absoluteVec(new Vec3(3.0, 2.5, 3.0));
            level.addFreshEntity(new ItemEntity(level, dropPos.x, dropPos.y, dropPos.z,
                    new ItemStack(Items.STONE, 1)));

            TestCharacter context = new TestCharacter().body(bot[0]);
            var driver = new PuppetDriver(bot[0], context);
            SnapshotPublisher publisher = new SnapshotPublisher(context, 1);
            publisher.bindPerception(context.perception());
            publisher.tick(bot[0], driver, null);
            Snapshot snapshot = publisher.latest();
            helper.assertTrue(snapshot != null, "snapshot was not published");

            String notable = snapshot.terrain().notableBlocks().toString();
            helper.assertTrue(notable.contains("coal_ore"), "visible coal missing: " + notable);
            helper.assertTrue(!notable.contains("diamond_ore"), "hidden diamond leaked: " + notable);

            String threats = snapshot.threats().toString();
            helper.assertTrue(threats.contains("zombie"), "visible zombie missing: " + threats);
            helper.assertTrue(!threats.contains("skeleton"), "hidden skeleton leaked: " + threats);

            // One zombie and one drop must produce exactly one typed row each,
            // even across ten sampler runs (vx1 §7.3/§7.6).
            context.journal().clear();
            context.perception().reset(bot[0].getHealth(), bot[0].position());
            for (int i = 0; i < 10; i++) {
                publisher.tick(bot[0], driver, null);
            }
            var events = context.journal().recent(50);
            long hostileRows = events.stream()
                    .filter(event -> io.github.amcp.snapshot.EventKind.HOSTILE_APPROACHING
                            .equals(event.kind())).count();
            long dropRows = events.stream()
                    .filter(event -> io.github.amcp.snapshot.EventKind.ITEM_DROPPED_NEARBY
                            .equals(event.kind())).count();
            helper.assertTrue(hostileRows == 1, "zombie event rows=" + hostileRows + " " + events);
            helper.assertTrue(dropRows == 1, "drop event rows=" + dropRows + " " + events);

            AMCP.LOG.info("[AMCP] strict-perception snapshot={} events={}", snapshot, events);
            helper.succeed();
        });
    }
}
