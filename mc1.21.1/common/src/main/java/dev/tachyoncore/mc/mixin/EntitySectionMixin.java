package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.mc.TachyonEntitySectionAccess;
import dev.tachyoncore.mc.TachyonEntityWaveContext;
import dev.tachyoncore.mc.TachyonPushGridSectionAccess;
import java.util.List;
import java.util.Map;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.AbortableIterationConsumer;
import net.minecraft.util.ClassInstanceMultiMap;
import net.minecraft.world.Container;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.animal.horse.AbstractHorse;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Shulker;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.level.entity.EntityAccess;
import net.minecraft.world.level.entity.EntitySection;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

/**
 * Standalone-only ({@code !LITHIUM_HARIUM && !MOONRISE}) EntitySection safety, zero-iterator
 * direct {@code ArrayList} scan, and O(1) immutable-class counters ({@code BL-30}):
 *  1. Direct indexed access to {@code ClassInstanceMultiMap.allInstances} and {@code byClass},
 *     eliminating {@code UnmodifiableIterator}/{@code UnmodifiableCollection}/{@code ArrayList$Itr}.
 *  2. Synchronizes {@code add}, {@code remove}, and BOTH {@code getEntities} overloads strictly when
 *     {@link TachyonEntityWaveContext#isWaveActive()} is {@code true} (0 monitor locks on Main Thread).
 *  3. Maintains immutable-class {@code tachyon$potentialHardColliders}, {@code tachyon$itemEntityCount},
 *     and {@code tachyon$potentialHopperSources} counters.
 */
@Mixin(EntitySection.class)
public abstract class EntitySectionMixin<T extends EntityAccess> implements TachyonEntitySectionAccess {
    @Shadow
    @Final
    private ClassInstanceMultiMap<T> storage;

    @Unique
    private volatile int tachyon$potentialHardColliders;

    @Unique
    private volatile int tachyon$itemEntityCount;

    @Unique
    private volatile int tachyon$potentialHopperSources;

    @Override
    public int tachyon$getPotentialHardColliders() {
        return this.tachyon$potentialHardColliders;
    }

    @Override
    public int tachyon$getItemEntityCount() {
        return this.tachyon$itemEntityCount;
    }

    @Override
    public int tachyon$getPotentialHopperSources() {
        return this.tachyon$potentialHopperSources;
    }

    @Unique
    private static boolean tachyon$isPotentialHardColliderClass(Object entity) {
        if (entity == null) {
            return false;
        }
        Class<?> cls = entity.getClass();
        if (cls == ItemEntity.class || cls == ExperienceOrb.class) {
            return false;
        }
        if (!cls.getName().startsWith("net.minecraft.")) {
            return true;
        }
        if (entity instanceof Mob) {
            return entity instanceof Shulker;
        }
        return !(entity instanceof Projectile)
            && !(entity instanceof ArmorStand)
            && !(entity instanceof ServerPlayer);
    }

    @Unique
    private static boolean tachyon$isPotentialHopperSourceClass(Object entity) {
        if (entity == null) {
            return false;
        }
        if (entity instanceof ItemEntity || entity instanceof Container || entity instanceof AbstractHorse) {
            return true;
        }
        return !entity.getClass().getName().startsWith("net.minecraft.");
    }

    /**
     * @author TachyonCore
     * @reason Zero-allocation wave-guarded add + O(1) immutable-class counters (yielded to Lithium/Moonrise).
     */
    @Overwrite
    public void add(T entity) {
        boolean hard = tachyon$isPotentialHardColliderClass(entity);
        boolean isItem = entity instanceof ItemEntity;
        boolean hopperSrc = isItem || tachyon$isPotentialHopperSourceClass(entity);
        if (TachyonEntityWaveContext.isWaveActive()) {
            synchronized (this.storage) {
                this.storage.add(entity);
                if (hard) this.tachyon$potentialHardColliders++;
                if (isItem) this.tachyon$itemEntityCount++;
                if (hopperSrc) this.tachyon$potentialHopperSources++;
            }
        } else {
            this.storage.add(entity);
            if (hard) this.tachyon$potentialHardColliders++;
            if (isItem) this.tachyon$itemEntityCount++;
            if (hopperSrc) this.tachyon$potentialHopperSources++;
        }
    }

    /**
     * @author TachyonCore
     * @reason Zero-allocation wave-guarded remove + O(1) immutable-class counters (yielded to Lithium/Moonrise).
     */
    @Overwrite
    public boolean remove(T entity) {
        boolean hard = tachyon$isPotentialHardColliderClass(entity);
        boolean isItem = entity instanceof ItemEntity;
        boolean hopperSrc = isItem || tachyon$isPotentialHopperSourceClass(entity);
        boolean removed;
        if (TachyonEntityWaveContext.isWaveActive()) {
            synchronized (this.storage) {
                removed = this.storage.remove(entity);
                if (removed) {
                    if (hard && this.tachyon$potentialHardColliders > 0) this.tachyon$potentialHardColliders--;
                    if (isItem && this.tachyon$itemEntityCount > 0) this.tachyon$itemEntityCount--;
                    if (hopperSrc && this.tachyon$potentialHopperSources > 0) this.tachyon$potentialHopperSources--;
                }
            }
        } else {
            removed = this.storage.remove(entity);
            if (removed) {
                if (hard && this.tachyon$potentialHardColliders > 0) this.tachyon$potentialHardColliders--;
                if (isItem && this.tachyon$itemEntityCount > 0) this.tachyon$itemEntityCount--;
                if (hopperSrc && this.tachyon$potentialHopperSources > 0) this.tachyon$potentialHopperSources--;
            }
        }
        return removed;
    }

    /**
     * @author TachyonCore
     * @reason Zero-iterator indexed box scan over ClassInstanceMultiMap.allInstances.
     */
    @Overwrite
    @SuppressWarnings("unchecked")
    public AbortableIterationConsumer.Continuation getEntities(AABB box, AbortableIterationConsumer<T> consumer) {
        List<T> all = (List<T>) ((ClassInstanceMultiMapAccessor) (Object) this.storage).tachyon$getAllInstances();
        if (TachyonEntityWaveContext.isWaveActive()) {
            synchronized (this.storage) {
                for (int i = 0, n = all.size(); i < n; i++) {
                    T entity = all.get(i);
                    if (entity.getBoundingBox().intersects(box) && consumer.accept(entity).shouldAbort()) {
                        return AbortableIterationConsumer.Continuation.ABORT;
                    }
                }
            }
            return AbortableIterationConsumer.Continuation.CONTINUE;
        }
        if (all.size() >= 16
            && (Object) this instanceof TachyonPushGridSectionAccess secAcc
            && all.get(0) instanceof Entity) {
            return secAcc.tachyon$getOrCreatePushGrid().query(
                (List<Entity>) (List<?>) all,
                box,
                (AbortableIterationConsumer<Entity>) (AbortableIterationConsumer<?>) consumer
            );
        }
        for (int i = 0, n = all.size(); i < n; i++) {
            T entity = all.get(i);
            if (entity.getBoundingBox().intersects(box) && consumer.accept(entity).shouldAbort()) {
                return AbortableIterationConsumer.Continuation.ABORT;
            }
        }
        return AbortableIterationConsumer.Continuation.CONTINUE;
    }

    /**
     * @author TachyonCore
     * @reason Zero-iterator indexed typed scan over ClassInstanceMultiMap.byClass.
     */
    @Overwrite
    @SuppressWarnings("unchecked")
    public <U extends T> AbortableIterationConsumer.Continuation getEntities(
        EntityTypeTest<T, U> typeTest,
        AABB box,
        AbortableIterationConsumer<? super U> consumer
    ) {
        Class<?> baseClass = typeTest.getBaseClass();
        Map<Class<?>, List<?>> byClass = ((ClassInstanceMultiMapAccessor) (Object) this.storage).tachyon$getByClass();
        if (TachyonEntityWaveContext.isWaveActive()) {
            synchronized (this.storage) {
                List<T> found = (List<T>) byClass.get(baseClass);
                if (found == null) {
                    this.storage.find(baseClass);
                    found = (List<T>) byClass.get(baseClass);
                }
                if (found == null || found.isEmpty()) {
                    return AbortableIterationConsumer.Continuation.CONTINUE;
                }
                for (int i = 0, n = found.size(); i < n; i++) {
                    T entity = found.get(i);
                    U cast = typeTest.tryCast(entity);
                    if (cast != null && entity.getBoundingBox().intersects(box) && consumer.accept(cast).shouldAbort()) {
                        return AbortableIterationConsumer.Continuation.ABORT;
                    }
                }
            }
            return AbortableIterationConsumer.Continuation.CONTINUE;
        }
        List<T> found = (List<T>) byClass.get(baseClass);
        if (found == null) {
            this.storage.find(baseClass);
            found = (List<T>) byClass.get(baseClass);
        }
        if (found == null || found.isEmpty()) {
            return AbortableIterationConsumer.Continuation.CONTINUE;
        }
        for (int i = 0, n = found.size(); i < n; i++) {
            T entity = found.get(i);
            U cast = typeTest.tryCast(entity);
            if (cast != null && entity.getBoundingBox().intersects(box) && consumer.accept(cast).shouldAbort()) {
                return AbortableIterationConsumer.Continuation.ABORT;
            }
        }
        return AbortableIterationConsumer.Continuation.CONTINUE;
    }
}
