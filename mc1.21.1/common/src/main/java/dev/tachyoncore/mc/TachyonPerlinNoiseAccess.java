package dev.tachyoncore.mc;

import net.minecraft.world.level.levelgen.synth.ImprovedNoise;

/**
 * Zero-reflection octave accessor exposed by PerlinNoiseMixin for BlendedNoise baking.
 */
public interface TachyonPerlinNoiseAccess {
    ImprovedNoise tachyon$getOctave(int index);
}
