package dev.tachyoncore.mc;

import it.unimi.dsi.fastutil.objects.Object2DoubleMap;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.function.Predicate;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.phys.AABB;

/**
 * Exact dry-section fluid short-circuit helper for {@code Entity.updateInWaterStateAndDoFluidPushing()}
 * (lives outside {@code .mixin} per {@code BL-07}).
 *
 * <p>Resolves NeoForge/Forge's {@code forgeFluidTypeHeight} field once via {@link MethodHandle}
 * (zero platform imports in {@code common}). Eliminates NeoForge/Forge's per-tick Stream allocation
 * and {@code BlockPos.MutableBlockPos} AABB scans for dry vanilla entities in fluid-empty sections.
 */
public final class TachyonFluidHelper {
    public static final Predicate<BlockState> HAS_FLUID = state -> !state.getFluidState().isEmpty();

    private static final ClassValue<Boolean> VANILLA_FLUID_ENTITY_CLASS = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            if (type.getName().startsWith("net.minecraft.")) {
                return Boolean.TRUE;
            }
            if (!Entity.class.isAssignableFrom(type)) {
                return Boolean.FALSE;
            }
            try {
                for (Class<?> c = type; c != null && !c.getName().startsWith("net.minecraft."); c = c.getSuperclass()) {
                    for (Method m : c.getDeclaredMethods()) {
                        Class<?> rt = m.getReturnType();
                        if (rt == boolean.class || rt == double.class) {
                            return Boolean.FALSE;
                        }
                    }
                }
                return Boolean.TRUE;
            } catch (Throwable ignored) {
                return Boolean.FALSE;
            }
        }
    };

    private static final MethodHandle FORGE_FLUID_HEIGHT_GETTER = resolveForgeFluidHeightGetter();

    private TachyonFluidHelper() {}

    private static MethodHandle resolveForgeFluidHeightGetter() {
        try {
            for (Field f : Entity.class.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                if (Object2DoubleMap.class.isAssignableFrom(f.getType())) {
                    String name = f.getName();
                    if ("forgeFluidTypeHeight".equals(name)
                        || "neoforgeFluidTypeHeight".equals(name)
                        || name.toLowerCase(java.util.Locale.ROOT).contains("fluidtypeheight")) {
                        f.setAccessible(true);
                        return MethodHandles.lookup().unreflectGetter(f)
                            .asType(MethodType.methodType(Object2DoubleMap.class, Entity.class));
                    }
                }
            }
        } catch (Throwable ignored) {
            // Fabric / Vanilla do not define forge/neoforge FluidTypeHeight
        }
        return null;
    }

    public static boolean isDryVanillaEntityInFluidEmptySections(Entity entity) {
        if (entity == null || !VANILLA_FLUID_ENTITY_CLASS.get(entity.getClass())) {
            return false;
        }
        Level level = entity.level();
        if (level == null || level.getClass() != ServerLevel.class) {
            return false;
        }
        if (FORGE_FLUID_HEIGHT_GETTER != null) {
            try {
                Object2DoubleMap<?> forgeMap = (Object2DoubleMap<?>) FORGE_FLUID_HEIGHT_GETTER.invokeExact(entity);
                if (forgeMap != null && !forgeMap.isEmpty()) {
                    return false;
                }
            } catch (Throwable ignored) {
                return false;
            }
        }

        AABB box = entity.getBoundingBox();
        double minX = box.minX + 0.001D;
        double minY = box.minY + 0.001D;
        double minZ = box.minZ + 0.001D;
        double maxX = box.maxX - 0.001D;
        double maxY = box.maxY - 0.001D;
        double maxZ = box.maxZ - 0.001D;
        if (minX > maxX || minY > maxY || minZ > maxZ) {
            return false;
        }

        int bx0 = Mth.floor(minX);
        int bx1 = Mth.ceil(maxX) - 1;
        int by0 = Mth.floor(minY);
        int by1 = Mth.ceil(maxY) - 1;
        int bz0 = Mth.floor(minZ);
        int bz1 = Mth.ceil(maxZ) - 1;
        if (bx1 < bx0) bx1 = bx0;
        if (by1 < by0) by1 = by0;
        if (bz1 < bz0) bz1 = bz0;

        int minCx = bx0 >> 4;
        int maxCx = bx1 >> 4;
        int minCz = bz0 >> 4;
        int maxCz = bz1 >> 4;
        if (maxCx - minCx > 1 || maxCz - minCz > 1) {
            return false;
        }

        ServerLevel serverLevel = (ServerLevel) level;
        for (int cx = minCx; cx <= maxCx; cx++) {
            for (int cz = minCz; cz <= maxCz; cz++) {
                LevelChunk chunk = serverLevel.getChunkSource().getChunkNow(cx, cz);
                if (chunk == null || chunk.getClass() != LevelChunk.class) {
                    return false;
                }
                LevelChunkSection[] sections = chunk.getSections();
                int sMin = Math.max(0, chunk.getSectionIndex(by0));
                int sMax = Math.min(sections.length - 1, chunk.getSectionIndex(by1));
                for (int s = sMin; s <= sMax; s++) {
                    LevelChunkSection section = sections[s];
                    if (section != null && !section.hasOnlyAir()) {
                        if (!(section instanceof TachyonSectionFluidAccess fluidAccess)
                            || !fluidAccess.tachyon$isFluidEmpty()) {
                            return false;
                        }
                    }
                }
            }
        }
        return true;
    }
}
