package dev.tachyoncore.mc.mixin;

import java.util.List;
import java.util.Map;
import net.minecraft.util.ClassInstanceMultiMap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Direct backing-list accessor for {@link ClassInstanceMultiMap} (Standalone-only, yielded to
 * Lithium/Harium &amp; Moonrise), eliminating {@code UnmodifiableIterator}, {@code UnmodifiableCollection},
 * and {@code ArrayList$Itr} allocations on every {@code EntitySection.getEntities} scan.
 */
@Mixin(ClassInstanceMultiMap.class)
public interface ClassInstanceMultiMapAccessor {
    @Accessor("allInstances")
    List<?> tachyon$getAllInstances();

    @Accessor("byClass")
    Map<Class<?>, List<?>> tachyon$getByClass();
}
