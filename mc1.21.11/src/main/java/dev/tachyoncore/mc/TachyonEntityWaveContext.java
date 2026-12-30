package dev.tachyoncore.mc;

import net.minecraft.server.level.ServerLevel;

/**
 * Main-thread context holder passing the active real ServerLevel into EntityTickList#forEach
 * plus a zero-cost volatile {@link #isWaveActive()} flag gating Standalone {@code EntitySectionMixin}
 * synchronization strictly to multi-threaded wave windows ({@code BL-31}).
 */
public final class TachyonEntityWaveContext {
    private static final ThreadLocal<ServerLevel> CURRENT_LEVEL = new ThreadLocal<>();
    private static volatile boolean waveActive = false;

    private TachyonEntityWaveContext() {}

    public static void enter(ServerLevel level) {
        CURRENT_LEVEL.set(level);
    }

    public static ServerLevel current() {
        return CURRENT_LEVEL.get();
    }

    public static void exit() {
        CURRENT_LEVEL.remove();
        waveActive = false;
    }

    public static void setWaveActive(boolean active) {
        waveActive = active;
    }

    public static boolean isWaveActive() {
        return waveActive;
    }
}
