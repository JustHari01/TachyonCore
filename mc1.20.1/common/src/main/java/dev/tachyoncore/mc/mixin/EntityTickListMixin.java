package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.engine.scheduler.TachyonWorkerThread;
import dev.tachyoncore.mc.TachyonEntityWaveContext;
import dev.tachyoncore.mc.TachyonParallelEntityRunner;
import java.util.Arrays;
import java.util.function.Consumer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityTickList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Zero-Field-Conflict Parallel Entity Dispatch Hook.
 * Never touches private EntityTickList fields (`active`, `passive`, `iterated`),
 * so Lithium 1.21.1+ and Harium 1.20.1 `collections.entity_ticking` mixins operate
 * with 100% compatibility and zero conflict!
 */
@Mixin(EntityTickList.class)
public abstract class EntityTickListMixin {
    @Inject(method = "add", at = @At("HEAD"), cancellable = true)
    private void tachyon$deferOffThreadAdd(Entity entity, CallbackInfo ci) {
        if (Thread.currentThread() instanceof TachyonWorkerThread worker && entity != null) {
            EntityTickList self = (EntityTickList) (Object) this;
            worker.getJournal().record(entity.getId(), () -> self.add(entity));
            ci.cancel();
        }
    }

    @Inject(method = "remove", at = @At("HEAD"), cancellable = true)
    private void tachyon$deferOffThreadRemove(Entity entity, CallbackInfo ci) {
        if (Thread.currentThread() instanceof TachyonWorkerThread worker && entity != null) {
            EntityTickList self = (EntityTickList) (Object) this;
            worker.getJournal().record(entity.getId(), () -> self.remove(entity));
            ci.cancel();
        }
    }
    @Unique
    private boolean tachyon$snapshotting = false;

    @Unique
    private Entity[] tachyon$snapshot = new Entity[256];

    @Unique
    private int tachyon$snapshotCount = 0;

    @Unique
    private final Consumer<Entity> tachyon$collector = entity -> {
        int c = this.tachyon$snapshotCount;
        if (c == this.tachyon$snapshot.length) {
            this.tachyon$snapshot = Arrays.copyOf(this.tachyon$snapshot, c << 1);
        }
        this.tachyon$snapshot[c] = entity;
        this.tachyon$snapshotCount = c + 1;
    };

    @Inject(method = "forEach", at = @At("HEAD"), cancellable = true)
    private void tachyon$interceptForEach(Consumer<Entity> action, CallbackInfo ci) {
        if (this.tachyon$snapshotting) {
            return;
        }
        ServerLevel level = TachyonEntityWaveContext.current();
        if (level == null) {
            return;
        }
        ci.cancel();

        // Snapshot all active entities on the main thread using Vanilla/Lithium/Harium's own forEach
        this.tachyon$snapshotCount = 0;
        this.tachyon$snapshotting = true;
        try {
            ((EntityTickList) (Object) this).forEach(this.tachyon$collector);
        } finally {
            this.tachyon$snapshotting = false;
        }

        int count = this.tachyon$snapshotCount;
        if (count > 0) {
            try {
                TachyonParallelEntityRunner.runTick(level, this.tachyon$snapshot, count, action);
            } finally {
                Arrays.fill(this.tachyon$snapshot, 0, count, null);
                this.tachyon$snapshotCount = 0;
            }
        }
    }
}
