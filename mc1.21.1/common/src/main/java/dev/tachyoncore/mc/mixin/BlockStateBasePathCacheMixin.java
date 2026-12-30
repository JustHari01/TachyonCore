package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.mc.TachyonBlockPathStateAccess;
import net.minecraft.world.level.block.state.BlockBehaviour;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/**
 * Single-{@code volatile} JLS 17.5 immutable tag-epoch pathfinding cache slot on
 * {@code BlockStateBase} ({@code BL-73}, {@code BL-78b}). Zero conflict with Lithium's
 * {@code BlockStateBaseMixin} (uses {@code tachyon$} unique field).
 */
@Mixin(BlockBehaviour.BlockStateBase.class)
public abstract class BlockStateBasePathCacheMixin implements TachyonBlockPathStateAccess {
    @Unique
    private volatile CachedPathState tachyon$pathCache;

    @Override
    @Nullable
    public CachedPathState tachyon$getPathCache() {
        return this.tachyon$pathCache;
    }

    @Override
    public void tachyon$setPathCache(@Nullable CachedPathState cache) {
        this.tachyon$pathCache = cache;
    }
}
