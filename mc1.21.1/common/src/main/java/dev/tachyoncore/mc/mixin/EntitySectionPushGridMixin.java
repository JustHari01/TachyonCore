package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.mc.TachyonPushGridSectionAccess;
import dev.tachyoncore.mc.TachyonSectionPushGrid;
import net.minecraft.util.ClassInstanceMultiMap;
import net.minecraft.world.level.entity.EntityAccess;
import net.minecraft.world.level.entity.EntitySection;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Lazy per-{@link EntitySection} {@link TachyonSectionPushGrid} attachment &amp; invalidation hook
 * ({@code BL-73}; uses {@code @Inject(RETURN)} for zero conflict with Standalone {@code EntitySectionMixin}
 * AND Lithium's {@code EntitySectionMixin}).
 */
@Mixin(value = EntitySection.class, priority = 1100)
public abstract class EntitySectionPushGridMixin<T extends EntityAccess> implements TachyonPushGridSectionAccess {
    @Shadow @Final private ClassInstanceMultiMap<T> storage;

    @Unique
    private TachyonSectionPushGrid tachyon$pushGrid;

    @Override
    public TachyonSectionPushGrid tachyon$getOrCreatePushGrid() {
        TachyonSectionPushGrid g = this.tachyon$pushGrid;
        if (g == null) {
            g = new TachyonSectionPushGrid();
            this.tachyon$pushGrid = g;
        }
        return g;
    }

    @Override
    public ClassInstanceMultiMap<?> tachyon$getRawStorage() {
        return this.storage;
    }

    @Inject(method = "add", at = @At("RETURN"))
    private void tachyon$invalidatePushGridOnAdd(T entity, CallbackInfo ci) {
        TachyonSectionPushGrid g = this.tachyon$pushGrid;
        if (g != null) {
            g.invalidate();
        }
    }

    @Inject(method = "remove", at = @At("RETURN"))
    private void tachyon$invalidatePushGridOnRemove(T entity, CallbackInfoReturnable<Boolean> cir) {
        TachyonSectionPushGrid g = this.tachyon$pushGrid;
        if (g != null) {
            g.invalidate();
        }
    }
}
