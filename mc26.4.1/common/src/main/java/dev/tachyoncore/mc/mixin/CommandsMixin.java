package dev.tachyoncore.mc.mixin;

import com.mojang.brigadier.CommandDispatcher;
import dev.tachyoncore.mc.TachyonCommands;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Registers `/tachyon` directly via Mojang Brigadier so TachyonCore requires ZERO external
 * runtime mod libraries (no Fabric API or Architectury API required!).
 */
@Mixin(Commands.class)
public abstract class CommandsMixin {
    @Inject(method = "registerVanillaCommands", at = @At("RETURN"))
    private static void tachyon$registerCommands(
        CommandDispatcher<CommandSourceStack> dispatcher,
        Commands.CommandSelection selection,
        CommandBuildContext context,
        CallbackInfo ci
    ) {
        TachyonCommands.register(dispatcher);
    }
}
