package dev.tachyoncore.forge;

import dev.tachyoncore.mc.TachyonAsyncPlayerDataCache;
import dev.tachyoncore.mc.TachyonCoreMod;
import dev.tachyoncore.mc.TachyonHopperHelper;
import dev.tachyoncore.mc.TachyonRecipeIndex;
import dev.tachyoncore.mc.TachyonTargetingHelper;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.ForgeEventFactory;
import net.minecraftforge.event.TagsUpdatedEvent;
import net.minecraftforge.fml.common.Mod;

@Mod(TachyonCoreMod.MOD_ID)
public final class TachyonForgeMod {
    public TachyonForgeMod() {
        TachyonHopperHelper.registerNoPartEntitiesCheck(level -> level.getPartEntities().isEmpty());
        TachyonRecipeIndex.registerCustomIngredientPredicate(ing -> !ing.isSimple());
        // BL-58: Preserve Forge PlayerEvent.LoadFromFile on async playerdata cache hits
        TachyonAsyncPlayerDataCache.registerPostPlayerLoadHook(ForgeEventFactory::firePlayerLoadingEvent);
        // Conservative Forge 1.20.1 visibility bound: LivingVisibilityEvent may raise visibility above 1.0
        TachyonTargetingHelper.registerVisibilityBoundedCheck(() -> false);
        MinecraftForge.EVENT_BUS.addListener((TagsUpdatedEvent event) -> TachyonRecipeIndex.invalidateGlobal());
        TachyonCoreMod.init("forge");
    }
}
