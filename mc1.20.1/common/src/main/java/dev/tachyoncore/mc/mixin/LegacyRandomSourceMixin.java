package dev.tachyoncore.mc.mixin;

import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.MarsagliaPolarGaussian;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Eliminates Mojang's fatal single-shot compareAndSet ThreadingDetector exception
 * ("Accessing LegacyRandomSource from multiple threads") using a proper lock-free CAS loop.
 */
@Mixin(LegacyRandomSource.class)
public abstract class LegacyRandomSourceMixin {
    @Shadow
    @Final
    private AtomicLong seed;

    @Shadow
    @Final
    private MarsagliaPolarGaussian gaussianSource;

    @Inject(method = "setSeed", at = @At("HEAD"), cancellable = true)
    private void tachyon$lockFreeSetSeed(long newSeed, CallbackInfo ci) {
        long scrambled = (newSeed ^ 25214903917L) & 281474976710655L;
        this.seed.set(scrambled);
        this.gaussianSource.reset();
        ci.cancel();
    }

    @Inject(method = "next", at = @At("HEAD"), cancellable = true)
    private void tachyon$lockFreeNext(int bits, CallbackInfoReturnable<Integer> cir) {
        long oldSeed;
        long nextSeed;
        do {
            oldSeed = this.seed.get();
            nextSeed = (oldSeed * 25214903917L + 11L) & 281474976710655L;
        } while (!this.seed.compareAndSet(oldSeed, nextSeed));
        cir.setReturnValue((int) (nextSeed >>> (48 - bits)));
    }
}
