package dev.tachyoncore.mc;

import net.minecraft.util.ClassInstanceMultiMap;

public interface TachyonPushGridSectionAccess {
    TachyonSectionPushGrid tachyon$getOrCreatePushGrid();
    ClassInstanceMultiMap<?> tachyon$getRawStorage();
}
