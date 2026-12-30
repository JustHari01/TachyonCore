package dev.tachyoncore.fabric;

import dev.tachyoncore.mc.TachyonCoreMod;
import net.fabricmc.api.ModInitializer;

public final class TachyonFabricMod implements ModInitializer {
    @Override
    public void onInitialize() {
        TachyonCoreMod.init("fabric");
    }
}
