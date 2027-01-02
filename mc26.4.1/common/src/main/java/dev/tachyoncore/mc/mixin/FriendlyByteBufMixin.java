package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.engine.config.TachyonConfig;
import dev.tachyoncore.engine.network.FastVarInt;
import net.minecraft.network.FriendlyByteBuf;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Packed Multi-Byte VarInt encoder reducing 1..5 Netty ByteBuf calls down to 1..2.
 * Auto-yielded by TachyonMixinPlugin if Krypton is installed.
 */
@Mixin(FriendlyByteBuf.class)
public abstract class FriendlyByteBufMixin {
    @Inject(method = "writeVarInt", at = @At("HEAD"), cancellable = true)
    private void tachyon$fastWriteVarInt(int value, CallbackInfoReturnable<FriendlyByteBuf> cir) {
        if (!TachyonConfig.get().fastVarIntEnabled) {
            return;
        }
        FriendlyByteBuf self = (FriendlyByteBuf) (Object) this;
        if ((value & (0xFFFFFFFF << 7)) == 0) {
            self.writeByte(value);
        } else if ((value & (0xFFFFFFFF << 14)) == 0) {
            self.writeShort(FastVarInt.pack2(value));
        } else if ((value & (0xFFFFFFFF << 21)) == 0) {
            self.writeMedium(FastVarInt.pack3(value));
        } else if ((value & (0xFFFFFFFF << 28)) == 0) {
            self.writeInt(FastVarInt.pack4(value));
        } else {
            int first4 = ((value & 0x7F | 0x80) << 24)
                | (((value >>> 7) & 0x7F | 0x80) << 16)
                | (((value >>> 14) & 0x7F | 0x80) << 8)
                | ((value >>> 21) & 0x7F | 0x80);
            self.writeInt(first4);
            self.writeByte(value >>> 28);
        }
        cir.setReturnValue(self);
    }
}
