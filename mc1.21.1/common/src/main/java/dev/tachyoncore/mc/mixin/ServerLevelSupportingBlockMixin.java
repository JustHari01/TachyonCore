package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.mc.TachyonVoxelShapeHelper;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Zero-allocation {@code CollisionGetter.findSupportingBlock} fast path on {@link ServerLevel}
 * ({@code BL-75a}). Active in BOTH Standalone and {@code +Lithium}; yields cleanly to VS2 and IP.
 */
@Mixin(value = ServerLevel.class, priority = 910)
public abstract class ServerLevelSupportingBlockMixin extends Level {
    private ServerLevelSupportingBlockMixin() {
        super(null, null, null, null, null, false, false, 0L, 0);
    }

    @Override
    public Optional<BlockPos> findSupportingBlock(Entity entity, AABB box) {
        Optional<BlockPos> fast = TachyonVoxelShapeHelper.tryFindSupportingBlock(
            (ServerLevel) (Object) this, entity, box
        );
        return fast != null ? fast : super.findSupportingBlock(entity, box);
    }
}
