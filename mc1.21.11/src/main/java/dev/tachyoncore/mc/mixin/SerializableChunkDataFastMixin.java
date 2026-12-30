package dev.tachyoncore.mc.mixin;

import com.mojang.serialization.Codec;
import dev.tachyoncore.mc.TachyonSectionNbtEncoder;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.storage.SerializableChunkData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Zero-DFU Direct Section NBT Serialization for {@link SerializableChunkData} (MC 1.21.11).
 * Flat mixin (zero inner classes/lambdas per {@code BL-07}/{@code BL-35}). Active in both Standalone and +Lithium.
 */
@Mixin(value = SerializableChunkData.class, priority = 900)
public abstract class SerializableChunkDataFastMixin {
    @Redirect(
        method = "write",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/nbt/CompoundTag;store(Ljava/lang/String;Lcom/mojang/serialization/Codec;Ljava/lang/Object;)V"
        )
    )
    @SuppressWarnings({"unchecked", "rawtypes"})
    private void tachyon$fastStoreSectionContainer(CompoundTag tag, String key, Codec codec, Object value) {
        if (value instanceof PalettedContainer<?> pc) {
            boolean isStates = "block_states".equals(key);
            if (isStates || "biomes".equals(key)) {
                CompoundTag fast = TachyonSectionNbtEncoder.tryEncode(pc, isStates);
                if (fast != null) {
                    tag.put(key, fast);
                    return;
                }
            }
        }
        tag.store(key, codec, value);
    }
}
