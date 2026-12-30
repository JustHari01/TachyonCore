package dev.tachyoncore.mc;

import dev.tachyoncore.engine.telemetry.TickTelemetry;
import dev.tachyoncore.mc.mixin.ClassInstanceMultiMapAccessor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.AbortableIterationConsumer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.entity.EntitySection;
import net.minecraft.world.level.entity.EntitySectionStorage;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.scores.Team;

/**
 * Reusable zero-allocation thread-local scratch buffers and direct section collectors for
 * untruncated Vanilla-exact {@code LivingEntity.pushEntities()} and {@code Player.aiStep()} touch
 * scans (lives outside {@code .mixin} per {@code BL-07}).
 *
 * <p>Active in BOTH Standalone AND {@code +Lithium}:
 *  1. Skips {@code Scoreboard.getPlayersTeam(String)} hash lookups when {@code getPlayerTeams().isEmpty()}
 *     for vanilla entity classes (saving 10,000-30,000 String-keyed map probes/tick).
 *  2. Traverses {@link EntitySectionStorage#forEachAccessibleNonEmptySection} directly via
 *     {@code section.getEntities(box, consumer)}, eliminating per-entity capturing lambdas,
 *     {@code EntityTypeTest} indirection, and {@code ArrayList} resize churn while preserving
 *     100% Vanilla encounter order.
 */
public final class TachyonPushHelper {
    private static final int INITIAL_CAPACITY = 128;
    private static final int SHRINK_THRESHOLD = 1024;

    private static final ClassValue<Boolean> VANILLA_ENTITY_CLASS = new ClassValue<>() {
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
                        if (Team.class.isAssignableFrom(rt) || rt == boolean.class) {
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

    private static final ThreadLocal<PushScratch> SCRATCH =
        ThreadLocal.withInitial(PushScratch::new);

    private static final ThreadLocal<TouchScratch> TOUCH_SCRATCH =
        ThreadLocal.withInitial(TouchScratch::new);

    private TachyonPushHelper() {}

    public static boolean isVanillaEntity(Entity entity) {
        return entity != null && VANILLA_ENTITY_CLASS.get(entity.getClass());
    }

    public static PushScratch tryAcquire(Entity self, Team selfTeam, Team.CollisionRule selfRule, boolean noTeams) {
        PushScratch s = SCRATCH.get();
        if (s.inUse) {
            return null; // Re-entrant pushEntities() falls back cleanly to Vanilla
        }
        s.inUse = true;
        s.self = self;
        s.selfTeam = selfTeam;
        s.selfRule = selfRule;
        s.noTeams = noTeams;
        s.list.clear();
        return s;
    }

    public static List<Entity> collectPlayerTouchEntities(
        Level level,
        Player self,
        AABB box,
        boolean profilerInactive
    ) {
        if (!profilerInactive
            || level.getClass() != ServerLevel.class
            || !(level instanceof TachyonLevelSpatialAccess access)
            || !TachyonHopperHelper.hasNoPartEntities((ServerLevel) level)) {
            return level.getEntities(self, box);
        }
        EntitySectionStorage<Entity> storage = access.tachyon$getEntitySectionStorage();
        if (storage == null) {
            return level.getEntities(self, box);
        }
        TouchScratch s = TOUCH_SCRATCH.get();
        long epoch = TickTelemetry.get().getTickEpoch();
        if (s.inUse) {
            if (s.acquiredEpoch == epoch) {
                return level.getEntities(self, box);
            }
            // Auto-recover if a previous tick aborted aiStep() via exception without hitting RETURN
            s.release();
        }
        s.inUse = true;
        s.acquiredEpoch = epoch;
        s.owner = self;
        s.queryBox = box;
        s.list.clear();
        storage.forEachAccessibleNonEmptySection(box, s);
        return s.list;
    }

    public static void releasePlayerTouchEntities(Player self) {
        TouchScratch s = TOUCH_SCRATCH.get();
        if (s.inUse && s.owner == self) {
            s.release();
        }
    }

    public static final class PushScratch
        implements Predicate<Entity>, AbortableIterationConsumer<EntitySection<Entity>> {
        public ArrayList<Entity> list = new ArrayList<>(INITIAL_CAPACITY);
        boolean inUse;
        Entity self;
        Team selfTeam;
        Team.CollisionRule selfRule;
        boolean noTeams;
        AABB queryBox;
        Class<?> lastVanillaCls;
        boolean lastVanillaRes;

        boolean isVanillaCached(Entity e) {
            Class<?> c = e.getClass();
            if (c == this.lastVanillaCls) {
                return this.lastVanillaRes;
            }
            boolean r = VANILLA_ENTITY_CLASS.get(c);
            this.lastVanillaCls = c;
            this.lastVanillaRes = r;
            return r;
        }

        private final AbortableIterationConsumer<Entity> entityCollector = new AbortableIterationConsumer<>() {
            @Override
            public Continuation accept(Entity other) {
                if (other != PushScratch.this.self && !other.isSpectator() && other.isPushable()) {
                    if (PushScratch.this.noTeams && PushScratch.this.isVanillaCached(other)) {
                        PushScratch.this.list.add(other);
                    } else if (PushScratch.this.matchesTeamRules(other)) {
                        PushScratch.this.list.add(other);
                    }
                }
                return Continuation.CONTINUE;
            }
        };

        public boolean collectDirect(ServerLevel level, AABB box) {
            if (!(level instanceof TachyonLevelSpatialAccess access)) {
                return false;
            }
            EntitySectionStorage<Entity> storage = access.tachyon$getEntitySectionStorage();
            if (storage == null) {
                return false;
            }
            this.queryBox = box;
            storage.forEachAccessibleNonEmptySection(box, this);
            this.queryBox = null;
            return true;
        }

        @Override
        @SuppressWarnings("unchecked")
        public Continuation accept(EntitySection<Entity> section) {
            if (!TachyonEntityWaveContext.isWaveActive() && section instanceof TachyonPushGridSectionAccess secAcc) {
                Object raw = secAcc.tachyon$getRawStorage();
                if (raw instanceof ClassInstanceMultiMapAccessor mapAcc) {
                    List<Entity> all = (List<Entity>) mapAcc.tachyon$getAllInstances();
                    if (all.size() >= 16) {
                        return secAcc.tachyon$getOrCreatePushGrid().query(all, this.queryBox, this.entityCollector);
                    }
                }
            }
            return section.getEntities(this.queryBox, this.entityCollector);
        }

        @Override
        public boolean test(Entity other) {
            if (other == this.self || other.isSpectator() || !other.isPushable()) {
                return false;
            }
            if (this.noTeams && this.isVanillaCached(other)) {
                return true;
            }
            return matchesTeamRules(other);
        }

        boolean matchesTeamRules(Entity other) {
            Team otherTeam = other.getTeam();
            if (this.selfTeam == null && otherTeam == null) {
                return true;
            }
            Team.CollisionRule otherRule =
                otherTeam == null ? Team.CollisionRule.ALWAYS : otherTeam.getCollisionRule();
            if (otherRule == Team.CollisionRule.NEVER) {
                return false;
            }
            boolean allied = this.selfTeam != null && this.selfTeam.isAlliedTo(otherTeam);
            if ((this.selfRule == Team.CollisionRule.PUSH_OWN_TEAM
                || otherRule == Team.CollisionRule.PUSH_OWN_TEAM) && allied) {
                return false;
            }
            if ((this.selfRule == Team.CollisionRule.PUSH_OTHER_TEAMS
                || otherRule == Team.CollisionRule.PUSH_OTHER_TEAMS) && !allied) {
                return false;
            }
            return true;
        }

        public void release() {
            if (this.list.size() > SHRINK_THRESHOLD) {
                this.list = new ArrayList<>(INITIAL_CAPACITY);
            } else {
                this.list.clear();
            }
            this.self = null;
            this.selfTeam = null;
            this.selfRule = null;
            this.queryBox = null;
            this.lastVanillaCls = null;
            this.noTeams = false;
            this.inUse = false;
        }
    }

    private static final class TouchScratch implements AbortableIterationConsumer<EntitySection<Entity>> {
        ArrayList<Entity> list = new ArrayList<>(INITIAL_CAPACITY);
        boolean inUse;
        long acquiredEpoch;
        Player owner;
        AABB queryBox;

        private final AbortableIterationConsumer<Entity> entityCollector = new AbortableIterationConsumer<>() {
            @Override
            public Continuation accept(Entity other) {
                if (other != TouchScratch.this.owner && !other.isSpectator()) {
                    TouchScratch.this.list.add(other);
                }
                return Continuation.CONTINUE;
            }
        };

        @Override
        @SuppressWarnings("unchecked")
        public Continuation accept(EntitySection<Entity> section) {
            if (!TachyonEntityWaveContext.isWaveActive() && section instanceof TachyonPushGridSectionAccess secAcc) {
                Object raw = secAcc.tachyon$getRawStorage();
                if (raw instanceof ClassInstanceMultiMapAccessor mapAcc) {
                    List<Entity> all = (List<Entity>) mapAcc.tachyon$getAllInstances();
                    if (all.size() >= 16) {
                        return secAcc.tachyon$getOrCreatePushGrid().query(all, this.queryBox, this.entityCollector);
                    }
                }
            }
            return section.getEntities(this.queryBox, this.entityCollector);
        }

        void release() {
            if (this.list.size() > SHRINK_THRESHOLD) {
                this.list = new ArrayList<>(INITIAL_CAPACITY);
            } else {
                this.list.clear();
            }
            this.owner = null;
            this.queryBox = null;
            this.inUse = false;
        }
    }
}
