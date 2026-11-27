package io.github.amcp;

import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * L1 层测试：在无窗口的 GameTest 服务器里跑，退出码 = 失败用例数。
 *
 * 这两个用例只验证 headless 链路本身是通的：
 *   Gradle → NeoForge → GameTestServer → 结构模板加载 → 世界读写 → 断言
 *
 * 方块用代码放，不靠 .nbt 里的 blocks 字段——那个字段第一版没有生效
 * （加载成功但方块是空的），先绕过，结构文件只负责给出一块空地。
 *
 * 假玩家和寻路的测试排在后面，等 Carpet / PlayerEngine 接进来再写。
 */
@GameTestHolder(AMCP.MODID)
@PrefixGameTestTemplate(false)
public class AMCPGameTests {

    @GameTest(template = "empty")
    public void frameworkBoots(GameTestHelper helper) {
        helper.succeed();
    }

    @GameTest(template = "platform")
    public void worldIsWritable(GameTestHelper helper) {
        // 用金块，避免和结构里的石头混淆
        BlockPos pos = new BlockPos(2, 2, 2);
        helper.assertBlockPresent(Blocks.AIR, pos);

        helper.setBlock(pos, Blocks.GOLD_BLOCK);
        helper.assertBlockPresent(Blocks.GOLD_BLOCK, pos);
        helper.assertBlockPresent(Blocks.AIR, pos.above());

        helper.succeed();
    }
}