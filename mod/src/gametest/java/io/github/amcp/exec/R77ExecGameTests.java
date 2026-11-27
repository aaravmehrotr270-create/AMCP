package io.github.amcp.exec;

import io.github.amcp.AMCP;
import io.github.amcp.AmcpContainer;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** GameTests for package-private/MC-coupled r77/r78 fixes in io.github.amcp.exec. */
@GameTestHolder(AMCP.MODID)
@PrefixGameTestTemplate(false)
public class R77ExecGameTests {

    @GameTest(template = "empty")
    public void candidateNamespaceRankingPrefersUnifiedAtm10Mods(GameTestHelper helper) {
        helper.assertTrue(WorkSupport.scoreCandidateNamespace("minecraft")
                        > WorkSupport.scoreCandidateNamespace("alltheores"),
                "minecraft namespace must rank above alltheores");
        helper.assertTrue(WorkSupport.scoreCandidateNamespace("alltheores")
                        > WorkSupport.scoreCandidateNamespace("ad_astra"),
                "alltheores namespace must rank above ad_astra");
        helper.assertTrue(WorkSupport.scoreCandidateNamespace("mekanism")
                        > WorkSupport.scoreCandidateNamespace("mffs"),
                "mekanism namespace must rank above mffs");
        helper.assertTrue(WorkSupport.scoreCandidateNamespace("immersiveengineering")
                        > WorkSupport.scoreCandidateNamespace("everythingcopper"),
                "immersiveengineering namespace must rank above everythingcopper");
        helper.succeed();
    }

    @GameTest(template = "platform")
    public void r78UnpackRecipeAndChestBreakdownGuards(GameTestHelper helper) {
        helper.assertTrue(WorkSupport.isUnpackBlockRecipe(
                        Items.IRON_INGOT, 9, List.of(Ingredient.of(Items.IRON_BLOCK))),
                "iron_block -> 9 iron_ingot must classify as unpack recipe");
        helper.assertFalse(WorkSupport.isUnpackBlockRecipe(
                        Items.IRON_INGOT, 1, List.of(Ingredient.of(Items.IRON_NUGGET))),
                "9 nuggets -> 1 iron_ingot must not classify as unpack recipe");

        BlockPos chestRel = new BlockPos(2, 2, 2);
        helper.setBlock(chestRel, Blocks.CHEST.defaultBlockState());
        BlockPos chestAbs = helper.absolutePos(chestRel);
        ChestBlockEntity chest = (ChestBlockEntity) helper.getLevel().getBlockEntity(chestAbs);
        helper.assertTrue(chest != null, "chest block entity expected");
        chest.setItem(0, new ItemStack(Items.RAW_IRON, 5));
        String breakdown = AmcpContainer.formatMachineBreakdown(helper.getLevel(), chestAbs);
        helper.assertTrue(breakdown.isEmpty(),
                "storage chest must never emit machine UP/SIDE/DOWN breakdown, got: " + breakdown);

        BlockPos furnaceRel = new BlockPos(3, 2, 2);
        helper.setBlock(furnaceRel, Blocks.FURNACE.defaultBlockState());
        String furnaceBreakdown = AmcpContainer.formatMachineBreakdown(helper.getLevel(), helper.absolutePos(furnaceRel));
        helper.assertTrue(furnaceBreakdown.contains("[熔炉槽位:"),
                "furnace must still emit furnace slot breakdown, got: " + furnaceBreakdown);

        helper.succeed();
    }
}
