package io.github.amcp;

import dev.anvilcraft.rg.sd.entity.FakePlayer;
import dev.anvilcraft.rg.sd.entity.PlayerActionPack;
import dev.anvilcraft.rg.sd.util.IServerPlayerInjector;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** SiliconeDolls body contract: real ServerPlayer, real player list, real input path. */
@GameTestHolder(AMCP.MODID)
@PrefixGameTestTemplate(false)
public final class SiliconeDollsBodyTests {
    @GameTest(template = "platform", timeoutTicks = 300)
    public static void bodySpawnsAndMoves(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        Vec3 spawn = helper.absoluteVec(new Vec3(2.5, 2.0, 2.5));
        String name = "AMCPBody";
        boolean accepted = FakePlayer.createFake(server, name, spawn, Vec2.ZERO,
                helper.getLevel(), GameType.SURVIVAL, false, fake -> {
                    helper.assertTrue(fake instanceof ServerPlayer, "body 不是 ServerPlayer");
                    helper.assertTrue(BodyAdapter.isAmcpBody(fake), "body 不是 SiliconeDolls FakePlayer");
                    PlayerActionPack pack = ((IServerPlayerInjector) fake).getActionPack();
                    pack.setForward(1.0f);
                });
        helper.assertTrue(accepted, "SiliconeDolls createFake() 未接受请求");
        helper.succeedWhen(() -> {
            ServerPlayer player = server.getPlayerList().getPlayerByName(name);
            helper.assertTrue(player != null, "body 没进入玩家列表");
            helper.assertTrue(player instanceof FakePlayer, "玩家列表里的 body 类型错误");
            helper.assertTrue(player.position().distanceTo(spawn) < 6.0,
                    "body 没在生成点附近: " + player.position());
            helper.assertTrue(((IServerPlayerInjector) player).getActionPack() != null,
                    "body 没有 ActionPack");
        });
    }
}
