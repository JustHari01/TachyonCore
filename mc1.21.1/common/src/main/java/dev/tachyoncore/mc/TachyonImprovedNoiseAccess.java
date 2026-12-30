package dev.tachyoncore.mc;

/**
 * Zero-reflection accessor exposed by ImprovedNoiseMixin for 3-layer PerlinNoise/BlendedNoise baking.
 */
public interface TachyonImprovedNoiseAccess {
    int[] tachyon$getPerm512();
    double tachyon$getXo();
    double tachyon$getYo();
    double tachyon$getZo();
}
