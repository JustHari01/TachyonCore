package dev.tachyoncore.mc;

import net.minecraft.util.ClassInstanceMultiMap;

/**
 * Duck interface on {@code EntitySection} providing lazy {@link TachyonSectionPushGrid}
 * and raw {@code ClassInstanceMultiMap} access across Standalone and {@code +Lithium} ({@code BL-73}).
 */
public interface TachyonPushGridSectionAccess {
    TachyonSectionPushGrid tachyon$getOrCreatePushGrid();
    ClassInstanceMultiMap<?> tachyon$getRawStorage();
}
