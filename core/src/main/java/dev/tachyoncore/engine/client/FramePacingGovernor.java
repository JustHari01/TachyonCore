package dev.tachyoncore.engine.client;

import java.util.Arrays;
import java.util.Locale;

/**
 * Render-Thread Frame-Pacing & 1% Low FPS Stabilizer (Zero-Allocation Ring Buffer).
 * Monitors real frame durations and camera angular velocity on the client render thread so
 * integrated-server background worldgen/save threads yield CPU bandwidth before frame hitches occur.
 */
public final class FramePacingGovernor {
    private static final FramePacingGovernor INSTANCE = new FramePacingGovernor();
    private static final int RING_SIZE = 256;
    private static final int RING_MASK = RING_SIZE - 1;
    private static final long PRESSURE_THRESHOLD_NS = 12_500_000L; // 12.5 ms (< 80 FPS instantaneous)

    private final long[] frameDurationsNs = new long[RING_SIZE];
    private final long[] sortScratch = new long[RING_SIZE];
    private long totalFrames = 0L;
    private long lastFrameStartNs = 0L;
    private volatile long lastFrameDurationNs = 0L;
    private volatile boolean underPressure = false;
    private volatile boolean rapidCameraTurn = false;

    private float lastYaw = Float.NaN;
    private float lastPitch = Float.NaN;

    private FramePacingGovernor() {}

    public static FramePacingGovernor get() {
        return INSTANCE;
    }

    public void beginFrame(long nowNs) {
        if (lastFrameStartNs != 0L) {
            long delta = nowNs - lastFrameStartNs;
            if (delta > 0L && delta < 5_000_000_000L) {
                recordFrameDurationNs(delta);
            }
        }
        lastFrameStartNs = nowNs;
    }

    public void recordFrameDurationNs(long durationNs) {
        if (durationNs <= 0L) {
            return;
        }
        int idx = (int) (totalFrames & RING_MASK);
        frameDurationsNs[idx] = durationNs;
        totalFrames++;
        lastFrameDurationNs = durationNs;
        underPressure = (durationNs >= PRESSURE_THRESHOLD_NS) || rapidCameraTurn;
    }

    public void updateCameraOrientation(float yawDeg, float pitchDeg) {
        if (!Float.isNaN(lastYaw)) {
            float dy = Math.abs(yawDeg - lastYaw);
            if (dy > 180.0f) {
                dy = 360.0f - dy;
            }
            float dp = Math.abs(pitchDeg - lastPitch);
            rapidCameraTurn = (dy + dp) > 14.0f;
        }
        lastYaw = yawDeg;
        lastPitch = pitchDeg;
    }

    public boolean isRenderThreadUnderPressure() {
        return underPressure;
    }

    public boolean isRapidCameraTurn() {
        return rapidCameraTurn;
    }

    public long getTotalFrames() {
        return totalFrames;
    }

    public long getLastFrameDurationNs() {
        return lastFrameDurationNs;
    }

    public void reset() {
        Arrays.fill(frameDurationsNs, 0L);
        totalFrames = 0L;
        lastFrameStartNs = 0L;
        lastFrameDurationNs = 0L;
        underPressure = false;
        rapidCameraTurn = false;
        lastYaw = Float.NaN;
        lastPitch = Float.NaN;
    }

    public synchronized double getAvgFrameMs() {
        int n = (int) Math.min(totalFrames, RING_SIZE);
        if (n <= 0) {
            return 0.0;
        }
        long sum = 0L;
        for (int i = 0; i < n; i++) {
            sum += frameDurationsNs[i];
        }
        return (sum / (double) n) / 1_000_000.0;
    }

    public synchronized double getAvgFps() {
        double avgMs = getAvgFrameMs();
        return avgMs > 0.0 ? (1000.0 / avgMs) : 0.0;
    }

    public synchronized double getP99FrameMs() {
        int n = (int) Math.min(totalFrames, RING_SIZE);
        if (n <= 0) {
            return 0.0;
        }
        System.arraycopy(frameDurationsNs, 0, sortScratch, 0, n);
        Arrays.sort(sortScratch, 0, n);
        int idx = Math.min(n - 1, (int) Math.floor((n - 1) * 0.99));
        return sortScratch[idx] / 1_000_000.0;
    }

    public synchronized double getOnePercentLowFps() {
        int n = (int) Math.min(totalFrames, RING_SIZE);
        if (n <= 0) {
            return 0.0;
        }
        System.arraycopy(frameDurationsNs, 0, sortScratch, 0, n);
        Arrays.sort(sortScratch, 0, n);
        int tailCount = Math.max(1, (n + 99) / 100);
        long tailSum = 0L;
        for (int i = n - tailCount; i < n; i++) {
            tailSum += sortScratch[i];
        }
        double avgTailNs = tailSum / (double) tailCount;
        return avgTailNs > 0.0 ? (1_000_000_000.0 / avgTailNs) : 0.0;
    }

    public String describeSummary() {
        return String.format(
            Locale.ROOT,
            "FPS=%.1f (1%%Low=%.1f, Avg=%.2fms, P99=%.2fms, Frames=%d)",
            getAvgFps(), getOnePercentLowFps(), getAvgFrameMs(), getP99FrameMs(), totalFrames
        );
    }
}
