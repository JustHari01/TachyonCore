package dev.tachyoncore.neoforge;

import dev.tachyoncore.mc.TachyonCoreMod;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;

@Mod(TachyonCoreMod.MOD_ID)
public final class TachyonNeoForgeMod {
    public TachyonNeoForgeMod(IEventBus modBus) {
        TachyonCoreMod.init("neoforge");
    }
}
