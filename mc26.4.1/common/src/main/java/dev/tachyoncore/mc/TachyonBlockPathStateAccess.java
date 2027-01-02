package dev.tachyoncore.mc;

import org.jetbrains.annotations.Nullable;

/**
 * Duck interface on {@code BlockBehaviour.BlockStateBase} storing an immutable JLS 17.5
 * tag-epoch-validated pathfinding snapshot ({@code BL-73}, {@code BL-78b}; outside {@code .mixin} per {@code BL-07}).
 */
public interface TachyonBlockPathStateAccess {
    final class CachedPathState {
        public final int epoch;
        public final byte burningCode;
        public final byte neighborHazardCode;
        @Nullable
        public final Object intrinsicPathType;

        public CachedPathState(
            int epoch,
            byte burningCode,
            byte neighborHazardCode,
            @Nullable Object intrinsicPathType
        ) {
            this.epoch = epoch;
            this.burningCode = burningCode;
            this.neighborHazardCode = neighborHazardCode;
            this.intrinsicPathType = intrinsicPathType;
        }
    }

    @Nullable
    CachedPathState tachyon$getPathCache();

    void tachyon$setPathCache(@Nullable CachedPathState cache);
}
