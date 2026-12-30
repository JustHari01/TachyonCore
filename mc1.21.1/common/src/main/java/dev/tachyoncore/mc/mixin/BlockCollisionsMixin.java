package dev.tachyoncore.mc.mixin;

import com.google.common.collect.AbstractIterator;
import dev.tachyoncore.mc.TachyonNavRegionAccess;
import dev.tachyoncore.mc.TachyonSimpleBoxVoxelShape;
import dev.tachyoncore.mc.TachyonVoxelShapeHelper;
import java.util.function.BiFunction;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Cursor3D;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.BlockCollisions;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.CollisionGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Lazy {@code entityShape} + cached {@code LevelChunkSection} air-skip + {@link TachyonSimpleBoxVoxelShape}
 * full-cube path for {@link BlockCollisions} ({@code BL-49a/b}).
 *
 * <p>Eliminates eager {@code Shapes.create(box)} allocation on air/full-block sweeps (~7.90 MiB)
 * AND replaces {@code Shapes.block().move(x, y, z)} 4-object allocations (~52.12 MiB) with a
 * single 0.0-ULP bit-exact {@link TachyonSimpleBoxVoxelShape}. Yields cleanly to Lithium/Harium
 * and Valkyrien Skies 2.
 */
@Mixin(BlockCollisions.class)
public abstract class BlockCollisionsMixin<T> extends AbstractIterator<T> {
    @Shadow @Final private AABB box;
    @Shadow @Final private CollisionContext context;
    @Shadow @Final private Cursor3D cursor;
    @Shadow @Final private BlockPos.MutableBlockPos pos;
    @Shadow @Final @Mutable private VoxelShape entityShape;
    @Shadow @Final private CollisionGetter collisionGetter;
    @Shadow @Final private boolean onlySuffocatingBlocks;
    @Shadow @Final private BiFunction<BlockPos.MutableBlockPos, VoxelShape, T> resultProvider;

    @Shadow
    @Nullable
    private BlockGetter getChunk(int x, int z) {
        throw new AssertionError();
    }

    @Unique private LevelChunk tachyon$lastChunk;
    @Unique private int tachyon$lastSecIdx = Integer.MIN_VALUE;
    @Unique private LevelChunkSection tachyon$lastSection;
    @Unique private static final String TACHYON_COLLISION_GETTER_PREFIX = CollisionGetter.class.getName() + "$$";
    @Unique private static volatile BiFunction<?, ?, ?> TACHYON_POS_ONLY_PROVIDER;

    @Redirect(
        method = "<init>(Lnet/minecraft/world/level/CollisionGetter;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/AABB;ZLjava/util/function/BiFunction;)V",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/world/phys/shapes/Shapes;create(Lnet/minecraft/world/phys/AABB;)Lnet/minecraft/world/phys/shapes/VoxelShape;"
        )
    )
    private VoxelShape tachyon$deferEntityShape(AABB box) {
        return null;
    }

    /**
     * @author TachyonCore
     * @reason Zero-CallbackInfoReturnable fast section-cached collision sweep (yielded cleanly to Lithium/Harium and VS2).
     */
    @Overwrite
    @Override
    public T computeNext() {
        Cursor3D cur = this.cursor;
        AABB bb = this.box;
        boolean fastGetter = (this.collisionGetter.getClass() == ServerLevel.class)
            || (this.collisionGetter instanceof TachyonNavRegionAccess);
        if (!fastGetter) {
            while (cur.advance()) {
                int x = cur.nextX();
                int y = cur.nextY();
                int z = cur.nextZ();
                int type = cur.getNextType();
                if (type == 3) {
                    continue;
                }
                BlockGetter chunk = this.getChunk(x, z);
                if (chunk == null) {
                    continue;
                }
                this.pos.set(x, y, z);
                BlockState state = chunk.getBlockState(this.pos);
                if (this.onlySuffocatingBlocks && !state.isSuffocating(chunk, this.pos)) {
                    continue;
                }
                if (type == 1 && !state.hasLargeCollisionShape()) {
                    continue;
                }
                if (type == 2 && !state.is(Blocks.MOVING_PISTON)) {
                    continue;
                }
                VoxelShape shape = state.getCollisionShape(this.collisionGetter, this.pos, this.context);
                if (shape == Shapes.block()) {
                    if (bb.intersects(x, y, z, x + 1.0D, y + 1.0D, z + 1.0D)) {
                        return this.resultProvider.apply(this.pos, shape.move(x, y, z));
                    }
                } else {
                    VoxelShape moved = shape.move(x, y, z);
                    if (!moved.isEmpty()) {
                        VoxelShape entShape = this.entityShape;
                        if (entShape == null) {
                            entShape = Shapes.create(bb);
                            this.entityShape = entShape;
                        }
                        if (Shapes.joinIsNotEmpty(moved, entShape, BooleanOp.AND)) {
                            return this.resultProvider.apply(this.pos, moved);
                        }
                    }
                }
            }
            return this.endOfData();
        }

        boolean isDebugWorld = (this.collisionGetter instanceof ServerLevel sl)
            ? sl.isDebug()
            : (((TachyonNavRegionAccess) this.collisionGetter).tachyon$getLevel() != null
                && ((TachyonNavRegionAccess) this.collisionGetter).tachyon$getLevel().isDebug());
        if (isDebugWorld) {
            while (cur.advance()) {
                int type = cur.getNextType();
                if (type == 3) {
                    continue;
                }
                int x = cur.nextX();
                int y = cur.nextY();
                int z = cur.nextZ();
                BlockGetter chunk = this.getChunk(x, z);
                if (chunk == null) {
                    continue;
                }
                this.pos.set(x, y, z);
                BlockState state = chunk.getBlockState(this.pos);
                if (this.onlySuffocatingBlocks && !state.isSuffocating(chunk, this.pos)) {
                    continue;
                }
                if (type == 1 && !state.hasLargeCollisionShape()) {
                    continue;
                }
                if (type == 2 && !state.is(Blocks.MOVING_PISTON)) {
                    continue;
                }
                VoxelShape shape = state.getCollisionShape(this.collisionGetter, this.pos, this.context);
                if (shape == Shapes.block()) {
                    if (bb.intersects(x, y, z, x + 1.0D, y + 1.0D, z + 1.0D)) {
                        return this.resultProvider.apply(this.pos, shape.move(x, y, z));
                    }
                } else {
                    VoxelShape moved = shape.move(x, y, z);
                    if (!moved.isEmpty()) {
                        VoxelShape entShape = this.entityShape;
                        if (entShape == null) {
                            entShape = Shapes.create(bb);
                            this.entityShape = entShape;
                        }
                        if (Shapes.joinIsNotEmpty(moved, entShape, BooleanOp.AND)) {
                            return this.resultProvider.apply(this.pos, moved);
                        }
                    }
                }
            }
            return this.endOfData();
        }
        int minY = this.collisionGetter.getMinBuildHeight();
        int maxY = this.collisionGetter.getMaxBuildHeight();

        while (cur.advance()) {
            int type = cur.getNextType();
            if (type == 3) {
                continue;
            }
            int x = cur.nextX();
            int y = cur.nextY();
            int z = cur.nextZ();
            if (y < minY || y >= maxY) {
                continue;
            }
            BlockGetter chunk = this.getChunk(x, z);
            if (chunk == null) {
                continue;
            }

            BlockState state;
            if (chunk.getClass() == LevelChunk.class) {
                LevelChunk lc = (LevelChunk) chunk;
                int secIdx = lc.getSectionIndex(y);
                LevelChunkSection section;
                if (lc == this.tachyon$lastChunk && secIdx == this.tachyon$lastSecIdx) {
                    section = this.tachyon$lastSection;
                } else {
                    LevelChunkSection[] sections = lc.getSections();
                    section = (secIdx >= 0 && secIdx < sections.length) ? sections[secIdx] : null;
                    this.tachyon$lastChunk = lc;
                    this.tachyon$lastSecIdx = secIdx;
                    this.tachyon$lastSection = section;
                }
                if (section == null || section.hasOnlyAir()) {
                    continue;
                }
                state = section.getBlockState(x & 15, y & 15, z & 15);
            } else {
                this.pos.set(x, y, z);
                state = chunk.getBlockState(this.pos);
            }

            Block block = state.getBlock();
            if (block == Blocks.AIR || block == Blocks.CAVE_AIR || block == Blocks.VOID_AIR) {
                continue;
            }

            this.pos.set(x, y, z);
            if (this.onlySuffocatingBlocks && !state.isSuffocating(chunk, this.pos)) {
                continue;
            }
            if (type == 1 && !state.hasLargeCollisionShape()) {
                continue;
            }
            if (type == 2 && !state.is(Blocks.MOVING_PISTON)) {
                continue;
            }

            VoxelShape shape = state.getCollisionShape(this.collisionGetter, this.pos, this.context);
            if (shape == Shapes.empty()) {
                continue;
            }
            if (shape == Shapes.block()) {
                if (bb.intersects(x, y, z, x + 1.0D, y + 1.0D, z + 1.0D)) {
                    BiFunction<BlockPos.MutableBlockPos, VoxelShape, T> provider = this.resultProvider;
                    if (provider == TACHYON_POS_ONLY_PROVIDER) {
                        return provider.apply(this.pos, Shapes.block());
                    }
                    T res = provider.apply(
                        this.pos,
                        new TachyonSimpleBoxVoxelShape(x, y, z, x + 1.0D, y + 1.0D, z + 1.0D)
                    );
                    if (res == (Object) this.pos
                        && TACHYON_POS_ONLY_PROVIDER == null
                        && provider.getClass().getName().startsWith(TACHYON_COLLISION_GETTER_PREFIX)) {
                        TACHYON_POS_ONLY_PROVIDER = provider;
                    }
                    return res;
                }
                continue;
            }
            if (TachyonVoxelShapeHelper.intersectsMovedNonFull(
                shape, x, y, z, bb.minX, bb.minY, bb.minZ, bb.maxX, bb.maxY, bb.maxZ
            )) {
                BiFunction<BlockPos.MutableBlockPos, VoxelShape, T> provider = this.resultProvider;
                if (provider == TACHYON_POS_ONLY_PROVIDER) {
                    return provider.apply(this.pos, Shapes.block());
                }
                VoxelShape moved = shape.move(x, y, z);
                T res = provider.apply(this.pos, moved);
                if (res == (Object) this.pos
                    && TACHYON_POS_ONLY_PROVIDER == null
                    && provider.getClass().getName().startsWith(TACHYON_COLLISION_GETTER_PREFIX)) {
                    TACHYON_POS_ONLY_PROVIDER = provider;
                }
                return res;
            }
        }
        return this.endOfData();
    }
}
