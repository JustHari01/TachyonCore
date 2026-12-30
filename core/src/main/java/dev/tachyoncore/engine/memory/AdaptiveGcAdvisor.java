package dev.tachyoncore.engine.memory;

import dev.tachyoncore.engine.chunk.AsyncRegionIoCache;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.lang.management.MemoryUsage;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * JVM GC-Aware Memory Pressure Advisor (ZGC / Generational ZGC / Shenandoah / G1GC).
 * Trims internal TachyonCore slab & region caches cleanly above 80% heap occupancy
 * and STRICTLY NEVER calls System.gc() (avoiding stop-the-world Full GC freezes).
 */
public final class AdaptiveGcAdvisor {
    private static final AdaptiveGcAdvisor INSTANCE = new AdaptiveGcAdvisor();

    private final String detectedGcName;
    private volatile long lastTrimNanos = 0L;
    private volatile int trimCount = 0;

    private AdaptiveGcAdvisor() {
        List<GarbageCollectorMXBean> beans = ManagementFactory.getGarbageCollectorMXBeans();
        if (beans.isEmpty()) {
            this.detectedGcName = "UnknownGC";
        } else {
            this.detectedGcName = beans.stream()
                .map(GarbageCollectorMXBean::getName)
                .collect(Collectors.joining("+"));
        }
    }

    public static AdaptiveGcAdvisor get() {
        return INSTANCE;
    }

    public String getDetectedGcName() {
        return detectedGcName;
    }

    public boolean isLowLatencyGc() {
        String lower = detectedGcName.toLowerCase(Locale.ROOT);
        return lower.contains("zgc") || lower.contains("shenandoah");
    }

    public double getHeapOccupancyRatio() {
        MemoryMXBean mem = ManagementFactory.getMemoryMXBean();
        MemoryUsage heap = mem.getHeapMemoryUsage();
        long max = heap.getMax() > 0 ? heap.getMax() : heap.getCommitted();
        if (max <= 0) {
            return 0.0;
        }
        return (double) heap.getUsed() / (double) max;
    }

    public boolean checkAndTrimIfUnderPressure(AsyncRegionIoCache regionCache) {
        double ratio = getHeapOccupancyRatio();
        long now = System.nanoTime();
        if (ratio >= 0.82 && (now - lastTrimNanos) > 5_000_000_000L) {
            forceTrimInternalCaches(regionCache);
            return true;
        }
        return false;
    }

    public void forceTrimInternalCaches(AsyncRegionIoCache regionCache) {
        lastTrimNanos = System.nanoTime();
        trimCount++;
        SlabBufferPool.get().requestGlobalTrim();
        if (regionCache != null) {
            regionCache.trimHalf();
        }
    }

    public int getTrimCount() {
        return trimCount;
    }

    public String formatMemorySummary() {
        MemoryUsage heap = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
        long usedMb = heap.getUsed() / (1024 * 1024);
        long maxMb = (heap.getMax() > 0 ? heap.getMax() : heap.getCommitted()) / (1024 * 1024);
        return String.format(Locale.ROOT, "GC=%s, Heap=%d/%dMB (%.1f%%), Trims=%d",
            detectedGcName, usedMb, maxMb, getHeapOccupancyRatio() * 100.0, trimCount);
    }
}
