package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.mc.TachyonPushGridEntityAccess;
import dev.tachyoncore.mc.TachyonSectionPushGrid;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * O(1) incremental {@link TachyonSectionPushGrid} AABB update hook on {@link Entity#setBoundingBox}
 * ({@code BL-73}; active in BOTH Standalone AND {@code +Lithium}).
 */
@Mixin(value = Entity.class, priority = 450)
public abstract class EntityPushGridHookMixin implements TachyonPushGridEntityAccess {
    @Unique
    private TachyonSectionPushGrid tachyon$pushGrid;

    @Unique
    private int tachyon$pushGridSlot = -1;

    @Override
    public TachyonSectionPushGrid tachyon$getPushGrid() {
        return this.tachyon$pushGrid;
    }

    @Override
    public void tachyon$setPushGrid(TachyonSectionPushGrid grid, int slot) {
        this.tachyon$pushGrid = grid;
        this.tachyon$pushGridSlot = slot;
    }

    @Override
    public int tachyon$getPushGridSlot() {
        return this.tachyon$pushGridSlot;
    }

    @Inject(method = "setBoundingBox", at = @At("RETURN"))
    private void tachyon$onSetBoundingBox(AABB bb, CallbackInfo ci) {
        TachyonSectionPushGrid grid = this.tachyon$pushGrid;
        if (grid != null) {
            grid.onEntityBoundingBoxChanged((Entity) (Object) this, this.tachyon$pushGridSlot, bb);
        }
    }
}
