package dev.tachyoncore.mc.mixin;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.DynamicOps;
import dev.tachyoncore.mc.TachyonSectionNbtEncoder;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerRO;
import net.minecraft.world.level.chunk.storage.ChunkSerializer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Zero-DFU Direct Section NBT Serialization &amp; Biome Codec Memoization for {@link ChunkSerializer} (MC 1.21.1).
 * Flat mixin (zero inner classes/lambdas per {@code BL-07}/{@code BL-35}). Active in both Standalone and +Lithium.
 */
@Mixin(value = ChunkSerializer.class, priority = 900)
public abstract class ChunkSerializerFastMixin {
    @Shadow
    @Final
    private static Codec<PalettedContainer<BlockState>> BLOCK_STATE_CODEC;

    @Inject(method = "makeBiomeCodec", at = @At("HEAD"), cancellable = true)
    private static void tachyon$getCachedBiomeCodec(
        Registry<Biome> registry,
        CallbackInfoReturnable<Codec<PalettedContainerRO<Holder<Biome>>>> cir
    ) {
        Codec<PalettedContainerRO<Holder<Biome>>> cached = TachyonSectionNbtEncoder.getCachedBiomeCodec(registry);
        if (cached != null) {
            cir.setReturnValue(cached);
        }
    }

    @Inject(method = "makeBiomeCodec", at = @At("RETURN"))
    private static void tachyon$storeCachedBiomeCodec(
        Registry<Biome> registry,
        CallbackInfoReturnable<Codec<PalettedContainerRO<Holder<Biome>>>> cir
    ) {
        Codec<PalettedContainerRO<Holder<Biome>>> built = cir.getReturnValue();
        if (built != null) {
            TachyonSectionNbtEncoder.cacheBiomeCodec(registry, built);
        }
    }

    @Redirect(
        method = "write",
        at = @At(
            value = "INVOKE",
            target = "Lcom/mojang/serialization/Codec;encodeStart(Lcom/mojang/serialization/DynamicOps;Ljava/lang/Object;)Lcom/mojang/serialization/DataResult;",
            remap = false
        )
    )
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static DataResult tachyon$fastEncodeSectionContainer(Codec codec, DynamicOps ops, Object input) {
        if (ops == NbtOps.INSTANCE && input instanceof PalettedContainer<?> pc) {
            boolean isStates = (codec == (Object) BLOCK_STATE_CODEC);
            CompoundTag fast = TachyonSectionNbtEncoder.tryEncode(pc, isStates);
            if (fast != null) {
                return DataResult.success(fast);
            }
        }
        return codec.encodeStart(ops, input);
    }
}
