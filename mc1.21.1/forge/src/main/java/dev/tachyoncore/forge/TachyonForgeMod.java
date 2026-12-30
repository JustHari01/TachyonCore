package dev.tachyoncore.forge;

import dev.tachyoncore.mc.TachyonCoreMod;
import dev.tachyoncore.mc.TachyonHopperHelper;
import dev.tachyoncore.mc.TachyonRecipeIndex;
import dev.tachyoncore.mc.TachyonTargetingHelper;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TagsUpdatedEvent;
import net.minecraftforge.fml.common.Mod;

@Mod(TachyonCoreMod.MOD_ID)
public final class TachyonForgeMod {
    public TachyonForgeMod() {
        TachyonCoreMod.init("forge");
        TachyonHopperHelper.registerNoPartEntitiesCheck(level -> level.getPartEntities().isEmpty());
        TachyonRecipeIndex.registerCustomIngredientPredicate(ing -> !ing.isSimple());
        TachyonTargetingHelper.registerVisibilityBoundedCheck(() -> false);
        MinecraftForge.EVENT_BUS.addListener((TagsUpdatedEvent event) -> TachyonRecipeIndex.invalidateGlobal());
    }
}
