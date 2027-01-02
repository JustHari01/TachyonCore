package dev.tachyoncore.engine.client;

import dev.tachyoncore.engine.nativeaccel.NativeBridge;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

/**
 * TachyonCore v3.0 Client FPS &amp; Native SIMD Culling Engine (Pillars 13–15).
 *
 * <p>Provides:
 * <ul>
 *   <li>8-wide Native Rust AVX2 Frustum Plane AABB Culling (SoA float arrays).</li>
 *   <li>Lock-free 3D Amanatides-Woo Voxel DDA Occlusion Culling over {@link SectionOpacityBitCache}
 *       with 3-frame hysteresis grace to guarantee zero visual flicker / pop-in.</li>
 *   <li>8-wide Native Rust AVX2 Frustum + Sub-Pixel Solid-Angle Particle Culling.</li>
 *   <li>Pluggable {@link NativeCullingBackend} so MC 26.4.1 (Java 25) upgrades automatically from
 *       JNI to Project Panama {@code Linker.Option.critical(true)} (~3–4 ns zero-copy calls).</li>
 * </ul>
 */
public final class ClientFpsEngine {
    public interface NativeCullingBackend {
        String getName();

        int batchFrustumCull(
            float[] planes24,
            float[] minX,
            float[] minY,
            float[] minZ,
            float[] maxX,
            float[] maxY,
            float[] maxZ,
            byte[] outVis,
            int count
        );

        int batchVoxelOcclusionDda(
            float camX,
            float camY,
            float camZ,
            long[] secKeys,
            long[] secBits,
            int tableMask,
            float[] minX,
            float[] minY,
            float[] minZ,
            float[] maxX,
            float[] maxY,
            float[] maxZ,
            byte[] outVis,
            int count,
            int maxSteps
        );

        int batchParticleCull(
            float[] planes24,
            float camX,
            float camY,
            float camZ,
            float[] px,
            float[] py,
            float[] pz,
            float[] radius,
            float minTanSq,
            float maxDistSq,
            byte[] outVis,
            int count
        );
    }

    private static final NativeCullingBackend DEFAULT_BACKEND = new NativeCullingBackend() {
        @Override
        public String getName() {
            return NativeBridge.isNativeActive()
                ? "Rust-JNI[" + NativeBridge.formatCapabilities(NativeBridge.getSimdCapabilities()) + "]"
                : "Java-Scalar-Fallback";
        }

        @Override
        public int batchFrustumCull(
            float[] planes24,
            float[] minX,
            float[] minY,
            float[] minZ,
            float[] maxX,
            float[] maxY,
            float[] maxZ,
            byte[] outVis,
            int count
        ) {
            return NativeBridge.batchFrustumCull(planes24, minX, minY, minZ, maxX, maxY, maxZ, outVis, count);
        }

        @Override
        public int batchVoxelOcclusionDda(
            float camX,
            float camY,
            float camZ,
            long[] secKeys,
            long[] secBits,
            int tableMask,
            float[] minX,
            float[] minY,
            float[] minZ,
            float[] maxX,
            float[] maxY,
            float[] maxZ,
            byte[] outVis,
            int count,
            int maxSteps
        ) {
            return NativeBridge.batchVoxelOcclusionDda(
                camX, camY, camZ, secKeys, secBits, tableMask,
                minX, minY, minZ, maxX, maxY, maxZ, outVis, count, maxSteps
            );
        }

        @Override
        public int batchParticleCull(
            float[] planes24,
            float camX,
            float camY,
            float camZ,
            float[] px,
            float[] py,
            float[] pz,
            float[] radius,
            float minTanSq,
            float maxDistSq,
            byte[] outVis,
            int count
        ) {
            return NativeBridge.batchParticleCull(
                planes24, camX, camY, camZ, px, py, pz, radius, minTanSq, maxDistSq, outVis, count
            );
        }
    };

    private static final ClientFpsEngine INSTANCE = new ClientFpsEngine();
    private static final int VIS_CACHE_CAP = 4096;
    private static final int VIS_CACHE_MASK = VIS_CACHE_CAP - 1;
    private static final long EMPTY_TARGET_ID = Long.MIN_VALUE;
    private static final long HYSTERESIS_GRACE_FRAMES = 3L;
    private static final long RETEST_INTERVAL_FRAMES = 2L;

    private volatile NativeCullingBackend backend = DEFAULT_BACKEND;
    private final SectionOpacityBitCache opacityCache = new SectionOpacityBitCache();

    // Render-thread confined zero-boxing visibility cache
    private final long[] visTargetIds = new long[VIS_CACHE_CAP];
    private final long[] visLastTestedFrame = new long[VIS_CACHE_CAP];
    private final long[] visGraceUntilFrame = new long[VIS_CACHE_CAP];
    private final long[] visTestedMutationGen = new long[VIS_CACHE_CAP];
    private final byte[] visState = new byte[VIS_CACHE_CAP];

    // Single-target scratch arrays (render-thread confined, zero allocation)
    private final float[] sMinX = new float[1];
    private final float[] sMinY = new float[1];
    private final float[] sMinZ = new float[1];
    private final float[] sMaxX = new float[1];
    private final float[] sMaxY = new float[1];
    private final float[] sMaxZ = new float[1];
    private final byte[] sOut = new byte[1];

    private long currentFrameIndex = 1L;
    private float cameraX = 0.0f;
    private float cameraY = 0.0f;
    private float cameraZ = 0.0f;
    private float lastAnchorCamX = Float.NaN;
    private float lastAnchorCamY = Float.NaN;
    private float lastAnchorCamZ = Float.NaN;
    private long cameraShiftEpoch = 1L;
    private volatile boolean enabled = !"false".equalsIgnoreCase(System.getProperty("tachyon.clientFps", "true"));

    // Telemetry counters
    private final AtomicLong entitiesTested = new AtomicLong();
    private final AtomicLong entitiesCulledOcclusion = new AtomicLong();
    private final AtomicLong blockEntitiesTested = new AtomicLong();
    private final AtomicLong blockEntitiesCulled = new AtomicLong();
    private final AtomicLong particlesTested = new AtomicLong();
    private final AtomicLong particlesCulled = new AtomicLong();
    private final AtomicLong shadowsCulled = new AtomicLong();
    private final AtomicLong faceChecksFastPassed = new AtomicLong();

    private ClientFpsEngine() {
        Arrays.fill(visTargetIds, EMPTY_TARGET_ID);
    }

    public static ClientFpsEngine get() {
        return INSTANCE;
    }

    public void setNativeBackend(NativeCullingBackend customBackend) {
        if (customBackend != null) {
            this.backend = customBackend;
        }
    }

    public NativeCullingBackend getNativeBackend() {
        return backend;
    }

    public SectionOpacityBitCache getOpacityCache() {
        return opacityCache;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public void onWorldReset() {
        opacityCache.clear();
        Arrays.fill(visTargetIds, EMPTY_TARGET_ID);
        lastAnchorCamX = Float.NaN;
        cameraShiftEpoch++;
    }

    public void beginRenderFrame(float camX, float camY, float camZ, float yawDeg, float pitchDeg) {
        currentFrameIndex++;
        this.cameraX = camX;
        this.cameraY = camY;
        this.cameraZ = camZ;
        FramePacingGovernor.get().updateCameraOrientation(yawDeg, pitchDeg);
        opacityCache.setCameraAnchorBlock((int) Math.floor(camX), (int) Math.floor(camY), (int) Math.floor(camZ));
        if (Float.isNaN(lastAnchorCamX)) {
            lastAnchorCamX = camX;
            lastAnchorCamY = camY;
            lastAnchorCamZ = camZ;
            cameraShiftEpoch++;
        } else {
            float dx = camX - lastAnchorCamX;
            float dy = camY - lastAnchorCamY;
            float dz = camZ - lastAnchorCamZ;
            if (dx * dx + dy * dy + dz * dz >= 0.25f) {
                lastAnchorCamX = camX;
                lastAnchorCamY = camY;
                lastAnchorCamZ = camZ;
                cameraShiftEpoch++;
            }
        }
    }

    /**
     * Evaluates visibility for a single entity or block entity with 3-frame hysteresis grace
     * and zero heap allocation. Returns {@code true} when visible (or conservatively uncertain).
     */
    public boolean isAabbVisibleFromCamera(
        long targetId,
        boolean isBlockEntity,
        float minX,
        float minY,
        float minZ,
        float maxX,
        float maxY,
        float maxZ
    ) {
        if (isBlockEntity) {
            blockEntitiesTested.incrementAndGet();
        } else {
            entitiesTested.incrementAndGet();
        }
        if (!enabled || opacityCache.getPopulatedCount() == 0) {
            return true;
        }

        // Fast safety check: never occlude near targets (<= 6.0 blocks) or giant AABBs (> 8.0m)
        float cx = cameraX < minX ? minX : (cameraX > maxX ? maxX : cameraX);
        float cy = cameraY < minY ? minY : (cameraY > maxY ? maxY : cameraY);
        float cz = cameraZ < minZ ? minZ : (cameraZ > maxZ ? maxZ : cameraZ);
        float dx = cx - cameraX;
        float dy = cy - cameraY;
        float dz = cz - cameraZ;
        if (dx * dx + dy * dy + dz * dz <= 36.0f
            || (maxX - minX) > 8.0f || (maxY - minY) > 8.0f || (maxZ - minZ) > 8.0f) {
            return true;
        }

        long frame = currentFrameIndex;
        long gen = opacityCache.getMutationGeneration() ^ (cameraShiftEpoch * 0x9E37_79B9L);
        int slot = ((int) (targetId ^ (targetId >>> 32)) * 0x45D9F3B) & VIS_CACHE_MASK;

        if (visTargetIds[slot] == targetId && visTestedMutationGen[slot] == gen) {
            if (frame - visLastTestedFrame[slot] < RETEST_INTERVAL_FRAMES) {
                boolean cachedVis = (visState[slot] != 0) || (frame <= visGraceUntilFrame[slot]);
                if (!cachedVis) {
                    recordCull(isBlockEntity);
                }
                return cachedVis;
            }
        }

        sMinX[0] = minX;
        sMinY[0] = minY;
        sMinZ[0] = minZ;
        sMaxX[0] = maxX;
        sMaxY[0] = maxY;
        sMaxZ[0] = maxZ;
        sOut[0] = 1;

        backend.batchVoxelOcclusionDda(
            cameraX, cameraY, cameraZ,
            opacityCache.getKeysArray(), opacityCache.getBitWordsArray(), opacityCache.getTableMask(),
            sMinX, sMinY, sMinZ, sMaxX, sMaxY, sMaxZ, sOut, 1, 96
        );

        boolean visibleNow = sOut[0] != 0;
        boolean sameSlot = visTargetIds[slot] == targetId;
        visTargetIds[slot] = targetId;
        visLastTestedFrame[slot] = frame;
        visTestedMutationGen[slot] = gen;
        visState[slot] = (byte) (visibleNow ? 1 : 0);

        if (visibleNow) {
            visGraceUntilFrame[slot] = frame + HYSTERESIS_GRACE_FRAMES;
            return true;
        }
        if (sameSlot && frame <= visGraceUntilFrame[slot]) {
            return true;
        }
        recordCull(isBlockEntity);
        return false;
    }

    public int cullFrustumBatch(
        float[] planes24,
        float[] minX,
        float[] minY,
        float[] minZ,
        float[] maxX,
        float[] maxY,
        float[] maxZ,
        byte[] outVis,
        int count
    ) {
        return backend.batchFrustumCull(planes24, minX, minY, minZ, maxX, maxY, maxZ, outVis, count);
    }

    public int cullOcclusionBatch(
        float camX,
        float camY,
        float camZ,
        float[] minX,
        float[] minY,
        float[] minZ,
        float[] maxX,
        float[] maxY,
        float[] maxZ,
        byte[] outVis,
        int count,
        int maxSteps
    ) {
        return backend.batchVoxelOcclusionDda(
            camX, camY, camZ,
            opacityCache.getKeysArray(), opacityCache.getBitWordsArray(), opacityCache.getTableMask(),
            minX, minY, minZ, maxX, maxY, maxZ, outVis, count, maxSteps
        );
    }

    public int cullParticleBatch(
        float[] planes24,
        float camX,
        float camY,
        float camZ,
        float[] px,
        float[] py,
        float[] pz,
        float[] radius,
        float minTanSq,
        float maxDistSq,
        byte[] outVis,
        int count
    ) {
        int vis = backend.batchParticleCull(
            planes24, camX, camY, camZ, px, py, pz, radius, minTanSq, maxDistSq, outVis, count
        );
        particlesTested.addAndGet(count);
        particlesCulled.addAndGet(Math.max(0, count - vis));
        return vis;
    }

    public void recordParticleTested(boolean culled) {
        particlesTested.incrementAndGet();
        if (culled) {
            particlesCulled.incrementAndGet();
        }
    }

    public void recordShadowCulled() {
        shadowsCulled.incrementAndGet();
    }

    public void recordFaceFastPassed() {
        faceChecksFastPassed.incrementAndGet();
    }

    private void recordCull(boolean isBlockEntity) {
        if (isBlockEntity) {
            blockEntitiesCulled.incrementAndGet();
        } else {
            entitiesCulledOcclusion.incrementAndGet();
        }
    }

    public long getEntitiesTested() { return entitiesTested.get(); }
    public long getEntitiesCulledOcclusion() { return entitiesCulledOcclusion.get(); }
    public long getBlockEntitiesTested() { return blockEntitiesTested.get(); }
    public long getBlockEntitiesCulled() { return blockEntitiesCulled.get(); }
    public long getParticlesTested() { return particlesTested.get(); }
    public long getParticlesCulled() { return particlesCulled.get(); }
    public long getShadowsCulled() { return shadowsCulled.get(); }
    public long getFaceChecksFastPassed() { return faceChecksFastPassed.get(); }

    public void resetTelemetry() {
        entitiesTested.set(0L);
        entitiesCulledOcclusion.set(0L);
        blockEntitiesTested.set(0L);
        blockEntitiesCulled.set(0L);
        particlesTested.set(0L);
        particlesCulled.set(0L);
        shadowsCulled.set(0L);
        faceChecksFastPassed.set(0L);
    }

    public String describeSummary() {
        return String.format(
            Locale.ROOT,
            "ClientFPS[backend=%s, sections=%d, entCulled=%d/%d, beCulled=%d/%d, partCulled=%d/%d, shadowsCulled=%d, %s]",
            backend.getName(),
            opacityCache.getPopulatedCount(),
            entitiesCulledOcclusion.get(), entitiesTested.get(),
            blockEntitiesCulled.get(), blockEntitiesTested.get(),
            particlesCulled.get(), particlesTested.get(),
            shadowsCulled.get(),
            FramePacingGovernor.get().describeSummary()
        );
    }
}
