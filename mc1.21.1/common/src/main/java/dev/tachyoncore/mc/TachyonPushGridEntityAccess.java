package dev.tachyoncore.mc;

/**
 * Duck interface on {@code Entity} linking each entity to its cached section push grid
 * for O(1) incremental AABB updates on {@code setBoundingBox} ({@code BL-73}).
 */
public interface TachyonPushGridEntityAccess {
    TachyonSectionPushGrid tachyon$getPushGrid();
    void tachyon$setPushGrid(TachyonSectionPushGrid grid, int slot);
    int tachyon$getPushGridSlot();
}
