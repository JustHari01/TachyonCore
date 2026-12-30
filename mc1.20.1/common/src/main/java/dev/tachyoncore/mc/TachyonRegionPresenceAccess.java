package dev.tachyoncore.mc;

/**
 * Thread-safe negative region-file presence probe exposed by {@code IOWorkerMixin}.
 */
public interface TachyonRegionPresenceAccess {
    boolean tachyon$mightRegionHaveSavedChunks(int regionX, int regionZ);
}
