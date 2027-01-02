package dev.tachyoncore.mc.panama;

import dev.tachyoncore.engine.client.ClientFpsEngine;
import dev.tachyoncore.engine.nativeaccel.JavaSuperwordKernel;
import dev.tachyoncore.engine.nativeaccel.NativeBridge;
import dev.tachyoncore.engine.nativeaccel.SimdKernel;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.file.Path;

/**
 * Java 25 Project Panama Zero-Copy Critical Downcall Bridge ({@code Linker.Option.critical(true)}).
 *
 * <p>Unlike JVMCI/Nalim hacks (which require unstable JVM flags and are removed in JDK 27 via
 * JDK-8382582), standard Java 25 {@code java.lang.foreign.Linker.Option.critical(true)} passes
 * on-heap Java primitive arrays directly as pinned raw pointers into our Rust AVX2/BMI2/SSE4.2
 * kernels with ~3–4 ns call latency and survives Java 25, Java 27, and future JDK LTS releases.
 * Automatically falls back to {@link NativeBridge} JNI if native library lookup is unavailable.
 */
public final class PanamaCriticalBridge implements ClientFpsEngine.NativeCullingBackend, SimdKernel.FastNativeProvider {
    private static final PanamaCriticalBridge INSTANCE = new PanamaCriticalBridge();

    private final boolean active;
    private final String status;
    private final MethodHandle mhGetSimdCaps;
    private final MethodHandle mhBatchMorton3d;
    private final MethodHandle mhBatchAabbBroadphase;
    private final MethodHandle mhBatchImprovedNoise;
    private final MethodHandle mhFastHash64;
    private final MethodHandle mhBatchFrustumCull;
    private final MethodHandle mhBatchVoxelDda;
    private final MethodHandle mhBatchParticleCull;

    private PanamaCriticalBridge() {
        boolean ok = false;
        String st = "FALLBACK_JNI";
        MethodHandle hCaps = null;
        MethodHandle hMorton = null;
        MethodHandle hAabb = null;
        MethodHandle hNoise = null;
        MethodHandle hHash = null;
        MethodHandle hFrustum = null;
        MethodHandle hDda = null;
        MethodHandle hParticle = null;

        if (NativeBridge.isNativeActive() && !Boolean.getBoolean("tachyon.disablePanama")) {
            String libPath = NativeBridge.getExtractedLibraryPath();
            if (libPath != null && !libPath.isEmpty()) {
                try {
                    SymbolLookup lookup = SymbolLookup.libraryLookup(Path.of(libPath), Arena.global());
                    Linker linker = Linker.nativeLinker();
                    Linker.Option criticalHeap = Linker.Option.critical(true);

                    hCaps = linker.downcallHandle(
                        lookup.findOrThrow("tachyon_c_get_simd_caps"),
                        FunctionDescriptor.of(ValueLayout.JAVA_INT),
                        criticalHeap
                    );
                    hMorton = linker.downcallHandle(
                        lookup.findOrThrow("tachyon_c_batch_morton3d"),
                        FunctionDescriptor.ofVoid(
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS, ValueLayout.JAVA_INT
                        ),
                        criticalHeap
                    );
                    hAabb = linker.downcallHandle(
                        lookup.findOrThrow("tachyon_c_batch_aabb_broadphase"),
                        FunctionDescriptor.of(
                            ValueLayout.JAVA_INT,
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT,
                            ValueLayout.ADDRESS, ValueLayout.JAVA_INT
                        ),
                        criticalHeap
                    );
                    hNoise = linker.downcallHandle(
                        lookup.findOrThrow("tachyon_c_batch_improved_noise"),
                        FunctionDescriptor.ofVoid(
                            ValueLayout.ADDRESS,
                            ValueLayout.JAVA_DOUBLE, ValueLayout.JAVA_DOUBLE, ValueLayout.JAVA_DOUBLE,
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS, ValueLayout.JAVA_INT
                        ),
                        criticalHeap
                    );
                    hHash = linker.downcallHandle(
                        lookup.findOrThrow("tachyon_c_fast_hash64"),
                        FunctionDescriptor.of(
                            ValueLayout.JAVA_LONG,
                            ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_LONG
                        ),
                        criticalHeap
                    );
                    hFrustum = linker.downcallHandle(
                        lookup.findOrThrow("tachyon_c_batch_frustum_cull"),
                        FunctionDescriptor.of(
                            ValueLayout.JAVA_INT,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS, ValueLayout.JAVA_INT
                        ),
                        criticalHeap
                    );
                    hDda = linker.downcallHandle(
                        lookup.findOrThrow("tachyon_c_batch_voxel_dda"),
                        FunctionDescriptor.of(
                            ValueLayout.JAVA_INT,
                            ValueLayout.JAVA_FLOAT, ValueLayout.JAVA_FLOAT, ValueLayout.JAVA_FLOAT,
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_INT,
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT
                        ),
                        criticalHeap
                    );
                    hParticle = linker.downcallHandle(
                        lookup.findOrThrow("tachyon_c_batch_particle_cull"),
                        FunctionDescriptor.of(
                            ValueLayout.JAVA_INT,
                            ValueLayout.ADDRESS,
                            ValueLayout.JAVA_FLOAT, ValueLayout.JAVA_FLOAT, ValueLayout.JAVA_FLOAT,
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                            ValueLayout.JAVA_FLOAT, ValueLayout.JAVA_FLOAT,
                            ValueLayout.ADDRESS, ValueLayout.JAVA_INT
                        ),
                        criticalHeap
                    );

                    int caps = (int) hCaps.invokeExact();
                    ok = true;
                    st = "Java25-Panama-Critical[" + NativeBridge.formatCapabilities(caps) + "]";
                } catch (Throwable t) {
                    ok = false;
                    st = "FALLBACK_JNI(" + t.getClass().getSimpleName() + ")";
                }
            }
        }
        this.active = ok;
        this.status = st;
        this.mhGetSimdCaps = hCaps;
        this.mhBatchMorton3d = hMorton;
        this.mhBatchAabbBroadphase = hAabb;
        this.mhBatchImprovedNoise = hNoise;
        this.mhFastHash64 = hHash;
        this.mhBatchFrustumCull = hFrustum;
        this.mhBatchVoxelDda = hDda;
        this.mhBatchParticleCull = hParticle;
    }

    public static PanamaCriticalBridge get() {
        return INSTANCE;
    }

    public boolean isActive() {
        return active;
    }

    @Override
    public String getName() {
        return status;
    }

    public int getSimdCapsCritical() {
        if (active) {
            try {
                return (int) mhGetSimdCaps.invokeExact();
            } catch (Throwable ignored) {
            }
        }
        return NativeBridge.getSimdCapabilities();
    }

    @Override
    public void batchMorton3D(int[] xs, int[] ys, int[] zs, long[] outKeys, int count) {
        if (active && count > 0) {
            try {
                mhBatchMorton3d.invokeExact(
                    MemorySegment.ofArray(xs),
                    MemorySegment.ofArray(ys),
                    MemorySegment.ofArray(zs),
                    MemorySegment.ofArray(outKeys),
                    count
                );
                return;
            } catch (Throwable ignored) {
            }
        }
        JavaSuperwordKernel.batchMorton3D(xs, ys, zs, outKeys, count);
    }

    @Override
    public int batchAabbBroadphase(
        float[] minX, float[] minY, float[] minZ,
        float[] maxX, float[] maxY, float[] maxZ,
        int[] origIndices, int count, int maxPairsPerEntity,
        int[] outPairs, int maxTotalPairs
    ) {
        if (active && count > 1) {
            try {
                return (int) mhBatchAabbBroadphase.invokeExact(
                    MemorySegment.ofArray(minX), MemorySegment.ofArray(minY), MemorySegment.ofArray(minZ),
                    MemorySegment.ofArray(maxX), MemorySegment.ofArray(maxY), MemorySegment.ofArray(maxZ),
                    MemorySegment.ofArray(origIndices),
                    count, maxPairsPerEntity,
                    MemorySegment.ofArray(outPairs), maxTotalPairs
                );
            } catch (Throwable ignored) {
            }
        }
        return -1;
    }

    @Override
    public void batchImprovedNoise(
        int[] perm512, double xo, double yo, double zo,
        double[] xs, double[] ys, double[] zs, double[] out, int count
    ) {
        if (active && count > 0) {
            try {
                mhBatchImprovedNoise.invokeExact(
                    MemorySegment.ofArray(perm512), xo, yo, zo,
                    MemorySegment.ofArray(xs), MemorySegment.ofArray(ys), MemorySegment.ofArray(zs),
                    MemorySegment.ofArray(out), count
                );
                return;
            } catch (Throwable ignored) {
            }
        }
        JavaSuperwordKernel.batchImprovedNoise(perm512, xo, yo, zo, xs, ys, zs, out, count);
    }

    @Override
    public long fastHash64(byte[] bytes, int offset, int len, long seed) {
        if (active && bytes != null && offset >= 0 && len >= 0 && offset <= bytes.length - len) {
            try {
                return (long) mhFastHash64.invokeExact(MemorySegment.ofArray(bytes), offset, len, seed);
            } catch (Throwable ignored) {
            }
        }
        return JavaSuperwordKernel.fastHash64(bytes, offset, len, seed);
    }

    @Override
    public int batchFrustumCull(
        float[] planes24,
        float[] minX, float[] minY, float[] minZ,
        float[] maxX, float[] maxY, float[] maxZ,
        byte[] outVis, int count
    ) {
        if (active && count > 0 && planes24 != null && planes24.length >= 24) {
            try {
                return (int) mhBatchFrustumCull.invokeExact(
                    MemorySegment.ofArray(planes24),
                    MemorySegment.ofArray(minX), MemorySegment.ofArray(minY), MemorySegment.ofArray(minZ),
                    MemorySegment.ofArray(maxX), MemorySegment.ofArray(maxY), MemorySegment.ofArray(maxZ),
                    MemorySegment.ofArray(outVis), count
                );
            } catch (Throwable ignored) {
            }
        }
        return NativeBridge.batchFrustumCull(planes24, minX, minY, minZ, maxX, maxY, maxZ, outVis, count);
    }

    @Override
    public int batchVoxelOcclusionDda(
        float camX, float camY, float camZ,
        long[] secKeys, long[] secBits, int tableMask,
        float[] minX, float[] minY, float[] minZ,
        float[] maxX, float[] maxY, float[] maxZ,
        byte[] outVis, int count, int maxSteps
    ) {
        if (active && count > 0 && secKeys != null && secBits != null && tableMask >= 0) {
            try {
                return (int) mhBatchVoxelDda.invokeExact(
                    camX, camY, camZ,
                    MemorySegment.ofArray(secKeys), MemorySegment.ofArray(secBits), tableMask,
                    MemorySegment.ofArray(minX), MemorySegment.ofArray(minY), MemorySegment.ofArray(minZ),
                    MemorySegment.ofArray(maxX), MemorySegment.ofArray(maxY), MemorySegment.ofArray(maxZ),
                    MemorySegment.ofArray(outVis), count, maxSteps
                );
            } catch (Throwable ignored) {
            }
        }
        return NativeBridge.batchVoxelOcclusionDda(
            camX, camY, camZ, secKeys, secBits, tableMask,
            minX, minY, minZ, maxX, maxY, maxZ, outVis, count, maxSteps
        );
    }

    @Override
    public int batchParticleCull(
        float[] planes24,
        float camX, float camY, float camZ,
        float[] px, float[] py, float[] pz, float[] radius,
        float minTanSq, float maxDistSq,
        byte[] outVis, int count
    ) {
        if (active && count > 0 && planes24 != null && planes24.length >= 24) {
            try {
                return (int) mhBatchParticleCull.invokeExact(
                    MemorySegment.ofArray(planes24),
                    camX, camY, camZ,
                    MemorySegment.ofArray(px), MemorySegment.ofArray(py), MemorySegment.ofArray(pz),
                    MemorySegment.ofArray(radius),
                    minTanSq, maxDistSq,
                    MemorySegment.ofArray(outVis), count
                );
            } catch (Throwable ignored) {
            }
        }
        return NativeBridge.batchParticleCull(
            planes24, camX, camY, camZ, px, py, pz, radius, minTanSq, maxDistSq, outVis, count
        );
    }
}
