package dev.tachyoncore.mc;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.AbortableIterationConsumer.Continuation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityAccess;
import net.minecraft.world.level.entity.EntityInLevelCallback;
import net.minecraft.world.level.entity.EntitySection;
import net.minecraft.world.level.entity.EntitySectionStorage;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.level.entity.Visibility;
import net.minecraft.world.phys.AABB;

/** Opt-in proof of native section callback order; nothing is added to a live world. */
public final class SectionOrderCanary {
    private SectionOrderCanary() {}

    private record Case(String id, double x, double y, double z,
                        boolean crossX, boolean crossY, boolean crossZ, List<Integer> expected) {}

    private record Placed(long section, Marker marker) {}

    private record Marker(int id, BlockPos position, AABB bounds) implements EntityAccess {
        @Override public int getId() { return id; }
        @Override public UUID getUUID() { return new UUID(0L, id); }
        @Override public BlockPos blockPosition() { return position; }
        @Override public AABB getBoundingBox() { return bounds; }
        @Override public void setLevelCallback(EntityInLevelCallback callback) { }
        @Override public Stream<EntityAccess> getSelfAndPassengers() { return Stream.of(this); }
        @Override public Stream<EntityAccess> getPassengersAndSelf() { return Stream.of(this); }
        @Override public void setRemoved(Entity.RemovalReason reason) { }
        @Override public boolean shouldBeSaved() { return false; }
        @Override public boolean isAlwaysTicking() { return false; }
    }

    public static void verify(ServerLevel level) {
        if (!Boolean.getBoolean("tachyon.mmo.bench") || !Boolean.getBoolean("tachyon.mmo.interactions")
                || !level.getServer().isDedicatedServer() || !level.getServer().isSameThread()
                || !level.getServer().getPlayerList().getPlayers().isEmpty()
                || TachyonEntityWaveContext.isWaveActive()) {
            throw new IllegalStateException("Section order proof requires empty isolated lab server on its main thread");
        }
        // IDs are assigned by geometric low -> high X, then low -> high Z, then low -> high Y,
        // twice within each column section. The expected order below is explicit, not produced
        // by the implementation being tested.
        List<Case> cases = List.of(
            new Case("zMixed", 8, 8, 0, false, false, true, List.of(3, 4, 1, 2)),
            new Case("yMixed", 8, 0, 8, false, true, false, List.of(3, 4, 1, 2)),
            new Case("yzMixed", 8, 0, 0, false, true, true, List.of(7, 8, 5, 6, 3, 4, 1, 2)),
            new Case("xMixed", 0, 8, 8, true, false, false, List.of(1, 2, 3, 4)),
            new Case("yzPositive", 8, 16, 16, false, true, true, List.of(1, 2, 3, 4, 5, 6, 7, 8)),
            new Case("yzNegative", -8, -16, -16, false, true, true, List.of(1, 2, 3, 4, 5, 6, 7, 8))
        );
        boolean concurrentStorage = false;
        for (Case test : cases) {
            concurrentStorage |= verifyCase(test);
        }
        System.out.println("[TachyonSectionOrderCanary] cases=6 typed=6 untyped=6 abort=6 cleanup=6"
            + " zMixed=3,4,1,2 yMixed=3,4,1,2 yzMixed=7,8,5,6,3,4,1,2"
            + " xMixed=1,2,3,4 yzPositive=1,2,3,4,5,6,7,8 yzNegative=1,2,3,4,5,6,7,8"
            + " concurrentStorage=" + concurrentStorage);
    }

    private static boolean verifyCase(Case test) {
        EntitySectionStorage<Marker> storage = new EntitySectionStorage<>(Marker.class, key -> Visibility.TICKING);
        List<Placed> markers = new ArrayList<>();
        Set<Long> sections = new LinkedHashSet<>();
        AABB query = box(test.x(), test.y(), test.z(), 0.5D);
        try {
            for (int ix = 0; ix < width(test.crossX()); ix++) {
                double x = position(test.x(), test.crossX(), ix);
                for (int iz = 0; iz < width(test.crossZ()); iz++) {
                    double z = position(test.z(), test.crossZ(), iz);
                    for (int iy = 0; iy < width(test.crossY()); iy++) {
                        double y = position(test.y(), test.crossY(), iy);
                        BlockPos pos = BlockPos.containing(x, y, z);
                        long key = SectionPos.asLong(pos.getX() >> 4, pos.getY() >> 4, pos.getZ() >> 4);
                        sections.add(key);
                        EntitySection<Marker> section = storage.getOrCreateSection(key);
                        for (int i = 0; i < 2; i++) {
                            Marker marker = new Marker(markers.size() + 1, pos, box(x, y, z, 0.05D));
                            section.add(marker);
                            markers.add(new Placed(key, marker));
                        }
                    }
                }
            }
            List<Integer> untyped = new ArrayList<>();
            storage.getEntities(query, marker -> {
                untyped.add(marker.getId());
                return Continuation.CONTINUE;
            });
            check(test, "untyped", test.expected(), untyped);
            List<Integer> typed = new ArrayList<>();
            storage.getEntities(EntityTypeTest.forClass(Marker.class), query, marker -> {
                typed.add(marker.getId());
                return Continuation.CONTINUE;
            });
            check(test, "typed", test.expected(), typed);
            List<Integer> aborted = new ArrayList<>();
            storage.getEntities(query, marker -> {
                aborted.add(marker.getId());
                // Abort after crossing into the second section, not just the first entity.
                return aborted.size() == 3 ? Continuation.ABORT : Continuation.CONTINUE;
            });
            check(test, "abort", test.expected().subList(0, 3), aborted);
        } finally {
            try {
                for (Placed entry : markers) {
                    EntitySection<Marker> section = storage.getSection(entry.section());
                    if (section == null || !section.remove(entry.marker())) {
                        throw new IllegalStateException("Detached marker missing at cleanup: " + test.id());
                    }
                }
            } finally {
                for (long key : sections) storage.remove(key);
            }
        }
        if (storage.count() != 0) throw new IllegalStateException("Detached sections remain after " + test.id());
        return storage instanceof TachyonEntitySectionStorageAccess access
            && access.tachyon$getRawSectionsMap() instanceof TachyonConcurrentLong2ObjectMap<?>;
    }

    private static double position(double center, boolean cross, int index) {
        return !cross ? center : center + (index == 0 ? -0.25D : 0.25D);
    }

    private static int width(boolean cross) { return cross ? 2 : 1; }

    private static AABB box(double x, double y, double z, double halfWidth) {
        return new AABB(x - halfWidth, y - halfWidth, z - halfWidth, x + halfWidth, y + halfWidth, z + halfWidth);
    }

    private static void check(Case test, String method, List<Integer> expected, List<Integer> actual) {
        if (!actual.equals(expected)) {
            throw new IllegalStateException("Section order mismatch " + test.id() + "/" + method
                + ": expected=" + expected + ", actual=" + actual);
        }
    }
}
