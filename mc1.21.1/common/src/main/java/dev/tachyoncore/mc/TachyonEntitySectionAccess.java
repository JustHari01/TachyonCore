package dev.tachyoncore.mc;

/**
 * Duck interface implemented by Standalone {@code EntitySectionMixin} exposing strictly
 * immutable-class counters ({@code BL-30}) for O(1) hard-collider and hopper section fast paths.
 */
public interface TachyonEntitySectionAccess {
    int tachyon$getPotentialHardColliders();

    int tachyon$getItemEntityCount();

    int tachyon$getPotentialHopperSources();
}
