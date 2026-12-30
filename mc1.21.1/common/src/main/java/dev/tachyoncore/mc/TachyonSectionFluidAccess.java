package dev.tachyoncore.mc;

/**
 * Duck interface implemented by {@code LevelChunkSectionFluidTrackerMixin} exposing an exact
 * palette-verified fluid-emptiness check (covering still water, flowing water, waterlogged blocks,
 * lava, and modded fluids — never conflating {@code tickingFluidCount == 0} with dry sections!).
 */
public interface TachyonSectionFluidAccess {
    boolean tachyon$isFluidEmpty();
    boolean tachyon$isPathHazardEmpty();
}
