package dev.tachyoncore.mc.mixin;

import com.google.common.collect.ImmutableList;
import com.mojang.datafixers.util.Pair;
import dev.tachyoncore.mc.duck.BrainMemoryCounterAccess;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.ai.behavior.Behavior;
import net.minecraft.world.entity.ai.behavior.BehaviorControl;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.MemoryStatus;
import net.minecraft.world.entity.schedule.Activity;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Eliminates per-tick nested TreeMap/HashMap/LinkedHashSet iterator and running-list heap
 * allocations inside {@code Brain.startEachNonRunningBehavior}, {@code tickEachRunningBehavior},
 * and {@code getRunningBehaviors} while preserving exact vanilla priority/activity/insertion order,
 * live mid-loop {@code activeActivities} transitions, and a monotonic memory presence counter.
 */
@Mixin(Brain.class)
public abstract class BrainFastTaskMixin<E extends LivingEntity> implements BrainMemoryCounterAccess {
    @Shadow @Final private Map<Integer, Map<Activity, Set<BehaviorControl<? super E>>>> availableBehaviorsByPriority;
    @Shadow @Final private Set<Activity> activeActivities;

    @Unique private static final BehaviorControl<?>[] TACHYON_EMPTY_BEHAVIORS = new BehaviorControl<?>[0];
    @Unique private static final Activity[] TACHYON_EMPTY_ACTIVITIES = new Activity[0];
    @Unique private static final int[] TACHYON_EMPTY_ENDS = new int[0];

    @Unique private long tachyon$memoryModCount = 1L;

    @Unique private BehaviorControl<? super E>[] tachyon$allBehaviors;
    @Unique private Activity[] tachyon$bucketActivities;
    @Unique private int[] tachyon$bucketEnds;
    @Unique private boolean tachyon$behaviorsDirty = true;

    @Unique private Activity tachyon$active0;
    @Unique private Activity tachyon$active1;
    @Unique private int tachyon$activeCount;
    @Unique private boolean tachyon$activeCacheValid = true;
    @Unique private boolean tachyon$activeActivitiesLeaked;

    @Unique private ObjectArrayList<BehaviorControl<? super E>> tachyon$runningScratch;
    @Unique private boolean tachyon$tickingRunning;

    @Override
    public long tachyon$getMemoryModCount() {
        return this.tachyon$memoryModCount;
    }

    @Inject(method = "setMemoryInternal(Lnet/minecraft/world/entity/ai/memory/MemoryModuleType;Ljava/lang/Object;J)V", at = @At("RETURN"))
    private void tachyon$onMemoryPutTimed(MemoryModuleType<?> type, Object value, long ttl, CallbackInfo ci) {
        this.tachyon$memoryModCount++;
    }

    @Inject(method = "setMemoryInternal(Lnet/minecraft/world/entity/ai/memory/MemoryModuleType;Ljava/lang/Object;)V", at = @At("RETURN"))
    private void tachyon$onMemoryPutSimple(MemoryModuleType<?> type, Object value, CallbackInfo ci) {
        this.tachyon$memoryModCount++;
    }

    @Inject(method = "eraseMemory", at = @At("RETURN"))
    private void tachyon$onEraseMemory(MemoryModuleType<?> type, CallbackInfo ci) {
        this.tachyon$memoryModCount++;
    }

    @Inject(method = "forgetOutdatedMemories", at = @At("RETURN"))
    private void tachyon$onForgetOutdatedMemories(CallbackInfo ci) {
        this.tachyon$memoryModCount++;
    }

    @Inject(method = "clearMemories", at = @At("RETURN"))
    private void tachyon$onClearMemories(CallbackInfo ci) {
        this.tachyon$memoryModCount++;
    }

    @Inject(method = "addActivity(Lnet/minecraft/world/entity/schedule/Activity;Lcom/google/common/collect/ImmutableList;Ljava/util/Set;Ljava/util/Set;)V", at = @At("RETURN"))
    private void tachyon$onAddActivity(
        Activity activity,
        ImmutableList<? extends Pair<Integer, ? extends BehaviorControl<? super E>>> behaviors,
        Set<Pair<MemoryModuleType<?>, MemoryStatus>> reqs,
        Set<MemoryModuleType<?>> eraseWhenStopped,
        CallbackInfo ci
    ) {
        this.tachyon$behaviorsDirty = true;
    }

    @Inject(method = "removeAllBehaviors", at = @At("RETURN"))
    private void tachyon$onRemoveAllBehaviors(CallbackInfo ci) {
        this.tachyon$behaviorsDirty = true;
    }

    @Inject(method = "setActiveActivity", at = @At("TAIL"))
    private void tachyon$onSetActiveActivity(Activity activity, CallbackInfo ci) {
        this.tachyon$refreshActiveActivitiesCache();
    }

    @Inject(method = "getActiveActivities", at = @At("HEAD"))
    private void tachyon$onGetActiveActivities(CallbackInfoReturnable<Set<Activity>> cir) {
        this.tachyon$activeActivitiesLeaked = true;
        this.tachyon$activeCacheValid = false;
    }

    @Inject(method = "getRunningBehaviors", at = @At("HEAD"), cancellable = true)
    private void tachyon$fastGetRunningBehaviors(CallbackInfoReturnable<List<BehaviorControl<? super E>>> cir) {
        if (this.tachyon$behaviorsDirty) {
            this.tachyon$rebuildBehaviorCache();
        }
        BehaviorControl<? super E>[] all = this.tachyon$allBehaviors;
        ObjectArrayList<BehaviorControl<? super E>> result = new ObjectArrayList<>();
        for (int i = 0, n = all.length; i < n; i++) {
            BehaviorControl<? super E> behavior = all[i];
            if (behavior.getStatus() == Behavior.Status.RUNNING) {
                result.add(behavior);
            }
        }
        cir.setReturnValue(result);
    }

    @Inject(method = "startEachNonRunningBehavior", at = @At("HEAD"), cancellable = true)
    private void tachyon$fastStartEachNonRunningBehavior(ServerLevel level, E owner, CallbackInfo ci) {
        long gameTime = level.getGameTime();
        if (this.tachyon$behaviorsDirty) {
            this.tachyon$rebuildBehaviorCache();
        }
        Activity[] bucketActs = this.tachyon$bucketActivities;
        int[] bucketEnds = this.tachyon$bucketEnds;
        BehaviorControl<? super E>[] all = this.tachyon$allBehaviors;
        int bucketCount = bucketActs.length;
        int start = 0;
        for (int bIdx = 0; bIdx < bucketCount; bIdx++) {
            int end = bucketEnds[bIdx];
            if (this.tachyon$isActivityActiveFast(bucketActs[bIdx])) {
                for (int i = start; i < end; i++) {
                    BehaviorControl<? super E> behavior = all[i];
                    if (behavior.getStatus() == Behavior.Status.STOPPED) {
                        behavior.tryStart(level, owner, gameTime);
                    }
                }
            }
            start = end;
        }
        ci.cancel();
    }

    @Inject(method = "tickEachRunningBehavior", at = @At("HEAD"), cancellable = true)
    private void tachyon$fastTickEachRunningBehavior(ServerLevel level, E owner, CallbackInfo ci) {
        if (this.tachyon$tickingRunning) {
            return;
        }
        long gameTime = level.getGameTime();
        if (this.tachyon$behaviorsDirty) {
            this.tachyon$rebuildBehaviorCache();
        }
        BehaviorControl<? super E>[] all = this.tachyon$allBehaviors;
        int len = all.length;
        if (len == 0) {
            ci.cancel();
            return;
        }
        ObjectArrayList<BehaviorControl<? super E>> scratch = this.tachyon$runningScratch;
        if (scratch == null) {
            scratch = new ObjectArrayList<>(8);
            this.tachyon$runningScratch = scratch;
        }
        this.tachyon$tickingRunning = true;
        try {
            for (int i = 0; i < len; i++) {
                BehaviorControl<? super E> behavior = all[i];
                if (behavior.getStatus() == Behavior.Status.RUNNING) {
                    scratch.add(behavior);
                }
            }
            int runningCount = scratch.size();
            for (int i = 0; i < runningCount; i++) {
                scratch.get(i).tickOrStop(level, owner, gameTime);
            }
        } finally {
            if (!scratch.isEmpty()) {
                scratch.clear();
            }
            this.tachyon$tickingRunning = false;
        }
        ci.cancel();
    }

    @Unique
    @SuppressWarnings("unchecked")
    private void tachyon$rebuildBehaviorCache() {
        int totalBehaviors = 0;
        int totalBuckets = 0;
        for (Map<Activity, Set<BehaviorControl<? super E>>> byActivity : this.availableBehaviorsByPriority.values()) {
            for (Set<BehaviorControl<? super E>> set : byActivity.values()) {
                int sz = set.size();
                if (sz > 0) {
                    totalBehaviors += sz;
                    totalBuckets++;
                }
            }
        }
        if (totalBehaviors == 0) {
            this.tachyon$allBehaviors = (BehaviorControl<? super E>[]) TACHYON_EMPTY_BEHAVIORS;
            this.tachyon$bucketActivities = TACHYON_EMPTY_ACTIVITIES;
            this.tachyon$bucketEnds = TACHYON_EMPTY_ENDS;
            this.tachyon$behaviorsDirty = false;
            return;
        }
        BehaviorControl<? super E>[] behaviors = (BehaviorControl<? super E>[]) new BehaviorControl<?>[totalBehaviors];
        Activity[] bucketActs = new Activity[totalBuckets];
        int[] bucketEnds = new int[totalBuckets];
        int bIdx = 0;
        int idx = 0;
        for (Map<Activity, Set<BehaviorControl<? super E>>> byActivity : this.availableBehaviorsByPriority.values()) {
            for (Map.Entry<Activity, Set<BehaviorControl<? super E>>> entry : byActivity.entrySet()) {
                Set<BehaviorControl<? super E>> set = entry.getValue();
                if (set.isEmpty()) {
                    continue;
                }
                bucketActs[bIdx] = entry.getKey();
                for (BehaviorControl<? super E> behavior : set) {
                    behaviors[idx++] = behavior;
                }
                bucketEnds[bIdx] = idx;
                bIdx++;
            }
        }
        this.tachyon$allBehaviors = behaviors;
        this.tachyon$bucketActivities = bucketActs;
        this.tachyon$bucketEnds = bucketEnds;
        this.tachyon$behaviorsDirty = false;
    }

    @Unique
    private void tachyon$refreshActiveActivitiesCache() {
        if (this.tachyon$activeActivitiesLeaked) {
            this.tachyon$activeCacheValid = false;
            return;
        }
        int size = this.activeActivities.size();
        this.tachyon$activeCount = size;
        if (size == 0) {
            this.tachyon$active0 = null;
            this.tachyon$active1 = null;
            this.tachyon$activeCacheValid = true;
        } else if (size <= 2) {
            Activity a0 = null;
            Activity a1 = null;
            int i = 0;
            for (Activity a : this.activeActivities) {
                if (i == 0) {
                    a0 = a;
                } else {
                    a1 = a;
                }
                i++;
            }
            this.tachyon$active0 = a0;
            this.tachyon$active1 = a1;
            this.tachyon$activeCacheValid = true;
        } else {
            this.tachyon$active0 = null;
            this.tachyon$active1 = null;
            this.tachyon$activeCacheValid = false;
        }
    }

    @Unique
    private boolean tachyon$isActivityActiveFast(Activity act) {
        if (this.tachyon$activeCacheValid) {
            int count = this.tachyon$activeCount;
            if (count == 2) {
                return tachyon$sameActivity(act, this.tachyon$active0)
                    || tachyon$sameActivity(act, this.tachyon$active1);
            }
            if (count == 1) {
                return tachyon$sameActivity(act, this.tachyon$active0);
            }
            if (count == 0) {
                return false;
            }
        }
        return this.activeActivities.contains(act);
    }

    @Unique
    private static boolean tachyon$sameActivity(Activity a, Activity b) {
        return a == b || (a != null && b != null && a.hashCode() == b.hashCode() && a.equals(b));
    }
}
