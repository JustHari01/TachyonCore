package dev.tachyoncore.engine.benchmark;

import dev.tachyoncore.engine.ai.EpochLongObjectTable;
import dev.tachyoncore.engine.hybrid.HybridComputeRouter;
import dev.tachyoncore.engine.memory.SlabBufferPool;
import dev.tachyoncore.engine.nativeaccel.SimdKernel;
import dev.tachyoncore.engine.network.FastVarInt;
import dev.tachyoncore.engine.scheduler.TopologyAwareScheduler;
import dev.tachyoncore.engine.spatial.Morton3D;
import dev.tachyoncore.engine.spatial.SoaAabbCollisionEngine;
import dev.tachyoncore.engine.spatial.SpatialIslandPartitioner;
import dev.tachyoncore.engine.worldgen.VectorizedNoiseAccelerator;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * Head-to-Head Quantitative Benchmark Suite comparing Vanilla Minecraft Algorithms
 * against TachyonCore Accelerated Engines on the live host hardware.
 * Callable both standalone (CLI / CI verification) and in-game via `/tachyon benchmark`.
 */
public final class TachyonBenchmarkSuite {
    public record BenchResult(
        String name,
        double vanillaMs,
        double tachyonMs,
        double speedup,
        String notes
    ) {}

    private static final int[][] VANILLA_GRADIENT = {
        {1, 1, 0}, {-1, 1, 0}, {1, -1, 0}, {-1, -1, 0},
        {1, 0, 1}, {-1, 0, 1}, {1, 0, -1}, {-1, 0, -1},
        {0, 1, 1}, {0, -1, 1}, {0, 1, -1}, {0, -1, -1},
        {1, 1, 0}, {0, -1, 1}, {-1, 1, 0}, {0, -1, -1}
    };

    private static volatile double blackholeDouble;
    private static volatile long blackholeLong;

    private TachyonBenchmarkSuite() {}

    public static List<BenchResult> runSuite(boolean quickMode) {
        List<BenchResult> results = new ArrayList<>();
        int warmup = quickMode ? 2 : 5;
        int iters = quickMode ? 4 : 10;

        results.add(benchAabbCollisions(quickMode ? 1500 : 2500, warmup, iters));
        results.add(benchWorldgenNoise(quickMode ? 32768 : 65536, warmup, iters));
        results.add(benchParallelSpatialEntityTicks(quickMode ? 2400 : 6000, warmup, iters));
        results.add(benchPathfindingNodeTable(quickMode ? 250 : 600, warmup, iters));
        results.add(benchVarIntEncoding(quickMode ? 400_000 : 1_000_000, warmup, iters));
        results.add(benchSlabBufferPool(quickMode ? 2000 : 6000, warmup, iters));
        results.add(benchHybridGpuCpuField(quickMode ? 65536 : 131072, warmup, iters));

        return results;
    }

    private static BenchResult benchHybridGpuCpuField(int samples, int warmup, int iters) {
        int[] perm512 = new int[512];
        for (int i = 0; i < 256; i++) {
            perm512[i] = (i * 197 + 13) & 255;
            perm512[i + 256] = perm512[i];
        }
        byte[] p256 = new byte[256];
        for (int i = 0; i < 256; i++) p256[i] = (byte) perm512[i];

        float[] fxs = new float[samples];
        float[] fys = new float[samples];
        float[] fzs = new float[samples];
        float[] fout = new float[samples];
        double[] dxs = new double[samples];
        double[] dys = new double[samples];
        double[] dzs = new double[samples];
        double[] dout = new double[samples];

        for (int i = 0; i < samples; i++) {
            fxs[i] = (i & 127) * 0.0625f + 5.25f;
            fys[i] = ((i >>> 7) & 15) * 0.125f - 2.5f;
            fzs[i] = (i >>> 11) * 0.0625f + 19.75f;
            dxs[i] = fxs[i];
            dys[i] = fys[i];
            dzs[i] = fzs[i];
        }

        HybridComputeRouter router = HybridComputeRouter.get();
        TopologyAwareScheduler scheduler = TopologyAwareScheduler.get();

        for (int w = 0; w < warmup; w++) {
            blackholeDouble += runVanillaNoise(p256, 4.5, -2.25, 11.125, dxs, dys, dzs, dout);
            router.evaluateHybridPerlinFieldF32(
                perm512, 4.5f, -2.25f, 11.125f, fxs, fys, fzs, fout, samples, scheduler.getBackgroundPool()
            );
            blackholeDouble += fout[0];
        }

        long t0 = System.nanoTime();
        for (int r = 0; r < iters; r++) {
            blackholeDouble += runVanillaNoise(p256, 4.5, -2.25, 11.125, dxs, dys, dzs, dout);
        }
        double vanillaMs = (System.nanoTime() - t0) / (1_000_000.0 * iters);

        long t1 = System.nanoTime();
        for (int r = 0; r < iters; r++) {
            router.evaluateHybridPerlinFieldF32(
                perm512, 4.5f, -2.25f, 11.125f, fxs, fys, fzs, fout, samples, scheduler.getBackgroundPool()
            );
            blackholeDouble += fout[samples - 1];
        }
        double tachyonMs = (System.nanoTime() - t1) / (1_000_000.0 * iters);

        return new BenchResult(
            "Hybrid GPU+CPU 3D Field (" + samples + " pts)",
            vanillaMs,
            tachyonMs,
            vanillaMs / Math.max(0.0001, tachyonMs),
            router.describeHybridEngine()
        );
    }

    private record VanillaBox(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {}

    private static BenchResult benchAabbCollisions(int n, int warmup, int iters) {
        Random rng = new Random(42L);
        VanillaBox[] boxes = new VanillaBox[n];
        SoaAabbCollisionEngine engine = new SoaAabbCollisionEngine(n);
        for (int i = 0; i < n; i++) {
            // Cluster mobs into realistic farms across a 40x8x40 area
            double x = rng.nextDouble() * 40.0;
            double y = rng.nextDouble() * 6.0;
            double z = rng.nextDouble() * 40.0;
            boxes[i] = new VanillaBox(x, y, z, x + 0.6, y + 1.8, z + 0.6);
        }

        // Warmup
        for (int w = 0; w < warmup; w++) {
            blackholeLong += runVanillaAabb(boxes);
            blackholeLong += runTachyonAabb(boxes, engine);
        }

        long t0 = System.nanoTime();
        long vPairs = 0;
        for (int r = 0; r < iters; r++) {
            vPairs += runVanillaAabb(boxes);
        }
        double vanillaMs = (System.nanoTime() - t0) / (1_000_000.0 * iters);

        long t1 = System.nanoTime();
        long tPairs = 0;
        for (int r = 0; r < iters; r++) {
            tPairs += runTachyonAabb(boxes, engine);
        }
        double tachyonMs = (System.nanoTime() - t1) / (1_000_000.0 * iters);
        blackholeLong ^= (vPairs + tPairs);

        return new BenchResult(
            "AABB Entity Broadphase (N=" + n + ")",
            vanillaMs,
            tachyonMs,
            vanillaMs / Math.max(0.0001, tachyonMs),
            SimdKernel.describeTier() + ", SoA Sweep-and-Prune vs O(N^2) Object AABB"
        );
    }

    private static int runVanillaAabb(VanillaBox[] boxes) {
        int n = boxes.length;
        int pairs = 0;
        for (int i = 0; i < n; i++) {
            VanillaBox a = boxes[i];
            int local = 0;
            for (int j = i + 1; j < n; j++) {
                VanillaBox b = boxes[j];
                if (a.minX <= b.maxX && a.maxX >= b.minX
                    && a.minY <= b.maxY && a.maxY >= b.minY
                    && a.minZ <= b.maxZ && a.maxZ >= b.minZ) {
                    pairs++;
                    if (++local >= 24) break;
                }
            }
        }
        return pairs;
    }

    private static int runTachyonAabb(VanillaBox[] boxes, SoaAabbCollisionEngine engine) {
        engine.clear();
        for (int i = 0; i < boxes.length; i++) {
            VanillaBox b = boxes[i];
            engine.addBox(i, (float) b.minX, (float) b.minY, (float) b.minZ,
                (float) b.maxX, (float) b.maxY, (float) b.maxZ);
        }
        return engine.computeCollisionPairs(24);
    }

    private static BenchResult benchWorldgenNoise(int samples, int warmup, int iters) {
        Random rng = new Random(1337L);
        byte[] p256 = new byte[256];
        for (int i = 0; i < 256; i++) p256[i] = (byte) i;
        for (int i = 255; i > 0; i--) {
            int j = rng.nextInt(i + 1);
            byte tmp = p256[i]; p256[i] = p256[j]; p256[j] = tmp;
        }
        int[] perm512 = VectorizedNoiseAccelerator.expandPermTable(p256);
        double[] xs = new double[samples];
        double[] ys = new double[samples];
        double[] zs = new double[samples];
        double[] out = new double[samples];
        for (int i = 0; i < samples; i++) {
            xs[i] = (i & 63) * 0.0625 + 14.3;
            ys[i] = ((i >>> 6) & 15) * 0.125 - 3.7;
            zs[i] = ((i >>> 10) & 63) * 0.0625 + 91.2;
        }
        double xo = 12.75, yo = -4.5, zo = 31.125;

        for (int w = 0; w < warmup; w++) {
            blackholeDouble += runVanillaNoise(p256, xo, yo, zo, xs, ys, zs, out);
            VectorizedNoiseAccelerator.batchNoise(perm512, xo, yo, zo, xs, ys, zs, out, samples);
            blackholeDouble += out[0];
        }

        long t0 = System.nanoTime();
        for (int r = 0; r < iters; r++) {
            blackholeDouble += runVanillaNoise(p256, xo, yo, zo, xs, ys, zs, out);
        }
        double vanillaMs = (System.nanoTime() - t0) / (1_000_000.0 * iters);

        long t1 = System.nanoTime();
        for (int r = 0; r < iters; r++) {
            VectorizedNoiseAccelerator.batchNoise(perm512, xo, yo, zo, xs, ys, zs, out, samples);
            blackholeDouble += out[samples - 1];
        }
        double tachyonMs = (System.nanoTime() - t1) / (1_000_000.0 * iters);

        return new BenchResult(
            "3D Worldgen Noise (" + samples + " samples)",
            vanillaMs,
            tachyonMs,
            vanillaMs / Math.max(0.0001, tachyonMs),
            SimdKernel.describeTier() + " AVX2+FMA batch vs Vanilla 2D GRADIENT[][]"
        );
    }

    private static double runVanillaNoise(
        byte[] p, double xo, double yo, double zo,
        double[] xs, double[] ys, double[] zs, double[] out
    ) {
        double sum = 0.0;
        for (int i = 0; i < xs.length; i++) {
            double dx = xs[i] + xo;
            double dy = ys[i] + yo;
            double dz = zs[i] + zo;
            int ix = (int) Math.floor(dx);
            int iy = (int) Math.floor(dy);
            int iz = (int) Math.floor(dz);
            double fx = dx - ix, fy = dy - iy, fz = dz - iz;

            int a = p[ix & 255] & 255;
            int b = p[(ix + 1) & 255] & 255;
            int aa = p[(a + iy) & 255] & 255;
            int ab = p[(a + iy + 1) & 255] & 255;
            int ba = p[(b + iy) & 255] & 255;
            int bb = p[(b + iy + 1) & 255] & 255;

            double g000 = dotVanilla(p[(aa + iz) & 255] & 255, fx, fy, fz);
            double g100 = dotVanilla(p[(ba + iz) & 255] & 255, fx - 1.0, fy, fz);
            double g010 = dotVanilla(p[(ab + iz) & 255] & 255, fx, fy - 1.0, fz);
            double g110 = dotVanilla(p[(bb + iz) & 255] & 255, fx - 1.0, fy - 1.0, fz);
            double g001 = dotVanilla(p[(aa + iz + 1) & 255] & 255, fx, fy, fz - 1.0);
            double g101 = dotVanilla(p[(ba + iz + 1) & 255] & 255, fx - 1.0, fy, fz - 1.0);
            double g011 = dotVanilla(p[(ab + iz + 1) & 255] & 255, fx, fy - 1.0, fz - 1.0);
            double g111 = dotVanilla(p[(bb + iz + 1) & 255] & 255, fx - 1.0, fy - 1.0, fz - 1.0);

            double u = fx * fx * fx * (fx * (fx * 6.0 - 15.0) + 10.0);
            double v = fy * fy * fy * (fy * (fy * 6.0 - 15.0) + 10.0);
            double w = fz * fz * fz * (fz * (fz * 6.0 - 15.0) + 10.0);

            double x00 = g000 + u * (g100 - g000);
            double x10 = g010 + u * (g110 - g010);
            double x01 = g001 + u * (g101 - g001);
            double x11 = g011 + u * (g111 - g011);
            double y0 = x00 + v * (x10 - x00);
            double y1 = x01 + v * (x11 - x01);
            double res = y0 + w * (y1 - y0);
            out[i] = res;
            sum += res;
        }
        return sum;
    }

    private static double dotVanilla(int hash, double x, double y, double z) {
        int[] g = VANILLA_GRADIENT[hash & 15];
        return g[0] * x + g[1] * y + g[2] * z;
    }

    private static BenchResult benchParallelSpatialEntityTicks(int n, int warmup, int iters) {
        Random rng = new Random(99L);
        int[] cx = new int[n];
        int[] cz = new int[n];
        int[] bx = new int[n];
        int[] by = new int[n];
        int[] bz = new int[n];
        long[] mortonKeys = new long[n];
        double[] state = new double[n];

        // 16 distinct regions (simulating players/bases across world) + dense spawn cluster
        for (int i = 0; i < n; i++) {
            int region = i & 15;
            int rx = (region & 3) * 16 + rng.nextInt(4);
            int rz = (region >>> 2) * 16 + rng.nextInt(4);
            cx[i] = rx;
            cz[i] = rz;
            bx[i] = (rx << 4) + rng.nextInt(16);
            by[i] = 64 + rng.nextInt(32);
            bz[i] = (rz << 4) + rng.nextInt(16);
            state[i] = rng.nextDouble();
        }

        SpatialIslandPartitioner partitioner = new SpatialIslandPartitioner();
        TopologyAwareScheduler scheduler = TopologyAwareScheduler.get();

        // Simulated realistic entity AI + movement math workload (~1.5us/entity)
        for (int w = 0; w < warmup; w++) {
            for (int i = 0; i < n; i++) state[i] = simulateEntityStep(state[i], bx[i], bz[i]);
            Morton3D.encodeBatch(bx, by, bz, mortonKeys, n);
            var plan = partitioner.partition(cx, cz, n);
            for (int wave = 0; wave < plan.waveCount; wave++) {
                int ws = plan.waveTaskStart[wave];
                int wc = plan.waveTaskEnd[wave] - ws;
                scheduler.executeWave(wc, local -> {
                    int t = ws + local;
                    for (int k = plan.taskStart[t]; k < plan.taskEnd[t]; k++) {
                        int eIdx = plan.entityIndices[k];
                        state[eIdx] = simulateEntityStep(state[eIdx], bx[eIdx], bz[eIdx]);
                    }
                }, null);
            }
        }

        long t0 = System.nanoTime();
        for (int r = 0; r < iters; r++) {
            for (int i = 0; i < n; i++) {
                state[i] = simulateEntityStep(state[i], bx[i], bz[i]);
            }
        }
        double vanillaMs = (System.nanoTime() - t0) / (1_000_000.0 * iters);

        long t1 = System.nanoTime();
        int lastIslands = 0;
        int lastWaves = 0;
        for (int r = 0; r < iters; r++) {
            Morton3D.encodeBatch(bx, by, bz, mortonKeys, n);
            var plan = partitioner.partition(cx, cz, n);
            lastIslands = plan.islandCount;
            lastWaves = plan.waveCount;
            for (int wave = 0; wave < plan.waveCount; wave++) {
                int ws = plan.waveTaskStart[wave];
                int wc = plan.waveTaskEnd[wave] - ws;
                scheduler.executeWave(wc, local -> {
                    int t = ws + local;
                    for (int k = plan.taskStart[t]; k < plan.taskEnd[t]; k++) {
                        int eIdx = plan.entityIndices[k];
                        state[eIdx] = simulateEntityStep(state[eIdx], bx[eIdx], bz[eIdx]);
                    }
                }, null);
            }
        }
        double tachyonMs = (System.nanoTime() - t1) / (1_000_000.0 * iters);
        blackholeDouble += state[0];

        return new BenchResult(
            "Multi-Core Spatial Entity Tick (N=" + n + ")",
            vanillaMs,
            tachyonMs,
            vanillaMs / Math.max(0.0001, tachyonMs),
            scheduler.getPTierWorkerCount() + " P-Wave workers, " + lastIslands + " islands, " + lastWaves + " wave(s)"
        );
    }

    private static double simulateEntityStep(double v, int bx, int bz) {
        double acc = v + (bx & 15) * 0.01 - (bz & 15) * 0.01;
        for (int k = 0; k < 24; k++) {
            acc = Math.sin(acc * 0.91 + 0.13) + Math.cos(acc * 0.47);
        }
        return acc;
    }

    private static BenchResult benchPathfindingNodeTable(int searches, int warmup, int iters) {
        final int nodesPerSearch = 256;
        int[] xs = new int[nodesPerSearch];
        int[] ys = new int[nodesPerSearch];
        int[] zs = new int[nodesPerSearch];
        for (int i = 0; i < nodesPerSearch; i++) {
            xs[i] = 1000 + (i & 15);
            ys[i] = 64 + ((i >>> 4) & 3);
            zs[i] = -2000 + ((i >>> 6) & 15);
        }
        EpochLongObjectTable<int[]> epochTable = new EpochLongObjectTable<>(512);
        HashMap<Integer, int[]> vanillaMap = new HashMap<>(512);

        for (int w = 0; w < warmup; w++) {
            blackholeLong += runVanillaPathTable(vanillaMap, xs, ys, zs, searches / 4);
            blackholeLong += runTachyonPathTable(epochTable, xs, ys, zs, searches / 4);
        }

        long t0 = System.nanoTime();
        for (int r = 0; r < iters; r++) {
            blackholeLong += runVanillaPathTable(vanillaMap, xs, ys, zs, searches);
        }
        double vanillaMs = (System.nanoTime() - t0) / (1_000_000.0 * iters);

        long t1 = System.nanoTime();
        for (int r = 0; r < iters; r++) {
            blackholeLong += runTachyonPathTable(epochTable, xs, ys, zs, searches);
        }
        double tachyonMs = (System.nanoTime() - t1) / (1_000_000.0 * iters);

        return new BenchResult(
            "A* Pathfinding Node Cache (" + searches + "x256 lookups)",
            vanillaMs,
            tachyonMs,
            vanillaMs / Math.max(0.0001, tachyonMs),
            "O(1) EpochLongObjectTable vs boxed computeIfAbsent + clear()"
        );
    }

    private static long runVanillaPathTable(HashMap<Integer, int[]> map, int[] xs, int[] ys, int[] zs, int searches) {
        long acc = 0;
        for (int s = 0; s < searches; s++) {
            map.clear();
            for (int pass = 0; pass < 3; pass++) {
                for (int i = 0; i < xs.length; i++) {
                    int x = xs[i], y = ys[i], z = zs[i];
                    int hash = (y & 255) | ((x & 32767) << 8) | ((z & 32767) << 24);
                    int[] node = map.computeIfAbsent(hash, h -> new int[]{x, y, z});
                    acc += node[0];
                }
            }
        }
        return acc;
    }

    private static long runTachyonPathTable(EpochLongObjectTable<int[]> table, int[] xs, int[] ys, int[] zs, int searches) {
        long acc = 0;
        for (int s = 0; s < searches; s++) {
            table.resetEpoch();
            for (int pass = 0; pass < 3; pass++) {
                for (int i = 0; i < xs.length; i++) {
                    int[] node = table.getOrCreate(xs[i], ys[i], zs[i], (x, y, z) -> new int[]{x, y, z});
                    acc += node[0];
                }
            }
        }
        return acc;
    }

    private static BenchResult benchVarIntEncoding(int count, int warmup, int iters) {
        int[] values = new int[count];
        Random rng = new Random(77L);
        for (int i = 0; i < count; i++) {
            int bucket = i & 7;
            values[i] = switch (bucket) {
                case 0, 1, 2 -> rng.nextInt(128);
                case 3, 4 -> 128 + rng.nextInt(16_000);
                case 5 -> 16_384 + rng.nextInt(2_000_000);
                case 6 -> 2_097_152 + rng.nextInt(200_000_000);
                default -> -rng.nextInt(100_000) - 1;
            };
        }
        byte[] buf = new byte[count * 5];

        for (int w = 0; w < warmup; w++) {
            blackholeLong += runVanillaVarInt(values, buf);
            blackholeLong += runTachyonVarInt(values, buf);
        }

        long t0 = System.nanoTime();
        for (int r = 0; r < iters; r++) {
            blackholeLong += runVanillaVarInt(values, buf);
        }
        double vanillaMs = (System.nanoTime() - t0) / (1_000_000.0 * iters);

        long t1 = System.nanoTime();
        for (int r = 0; r < iters; r++) {
            blackholeLong += runTachyonVarInt(values, buf);
        }
        double tachyonMs = (System.nanoTime() - t1) / (1_000_000.0 * iters);

        return new BenchResult(
            "Network VarInt Encode (" + count + " ints)",
            vanillaMs,
            tachyonMs,
            vanillaMs / Math.max(0.0001, tachyonMs),
            "Branchless FastVarInt unrolled vs vanilla while loop"
        );
    }

    private static int runVanillaVarInt(int[] values, byte[] buf) {
        int pos = 0;
        for (int v : values) {
            while ((v & -128) != 0) {
                buf[pos++] = (byte) ((v & 127) | 128);
                v >>>= 7;
            }
            buf[pos++] = (byte) v;
        }
        return pos;
    }

    private static int runTachyonVarInt(int[] values, byte[] buf) {
        int pos = 0;
        for (int v : values) {
            pos = FastVarInt.writeToArray(buf, pos, v);
        }
        return pos;
    }

    private static BenchResult benchSlabBufferPool(int allocs, int warmup, int iters) {
        SlabBufferPool pool = SlabBufferPool.get();
        for (int w = 0; w < warmup; w++) {
            blackholeLong += runHeapAlloc(allocs / 4);
            blackholeLong += runPoolAlloc(pool, allocs / 4);
        }

        long t0 = System.nanoTime();
        for (int r = 0; r < iters; r++) {
            blackholeLong += runHeapAlloc(allocs);
        }
        double vanillaMs = (System.nanoTime() - t0) / (1_000_000.0 * iters);

        long t1 = System.nanoTime();
        for (int r = 0; r < iters; r++) {
            blackholeLong += runPoolAlloc(pool, allocs);
        }
        double tachyonMs = (System.nanoTime() - t1) / (1_000_000.0 * iters);

        return new BenchResult(
            "Chunk 64KB Buffer Alloc (" + allocs + " chunks)",
            vanillaMs,
            tachyonMs,
            vanillaMs / Math.max(0.0001, tachyonMs),
            "Thread-Local SlabBufferPool (0 B GC) vs heap new byte[65536]"
        );
    }

    private static long runHeapAlloc(int allocs) {
        long sum = 0;
        for (int i = 0; i < allocs; i++) {
            byte[] b = new byte[SlabBufferPool.CLASS_64K];
            b[0] = (byte) i;
            b[65535] = (byte) (i ^ 0x5A);
            sum += b[0] + b[65535];
        }
        return sum;
    }

    private static long runPoolAlloc(SlabBufferPool pool, int allocs) {
        long sum = 0;
        for (int i = 0; i < allocs; i++) {
            byte[] b = pool.acquire(SlabBufferPool.CLASS_64K);
            b[0] = (byte) i;
            b[65535] = (byte) (i ^ 0x5A);
            sum += b[0] + b[65535];
            pool.release(b);
        }
        return sum;
    }

    public static String formatTable(List<BenchResult> results) {
        StringBuilder sb = new StringBuilder();
        sb.append("=== TachyonCore Benchmark Suite ===\n");
        sb.append("Hardware Tier : ").append(SimdKernel.describeTier()).append('\n');
        sb.append("Hybrid GPU/CPU: ").append(HybridComputeRouter.get().describeHybridEngine()).append('\n');
        sb.append("Scheduler     : ").append(TopologyAwareScheduler.get().describeTopology()).append('\n');
        sb.append(String.format(Locale.ROOT, "%-42s | %10s | %10s | %9s | %s%n",
            "Benchmark", "Vanilla ms", "Tachyon ms", "Speedup", "Engine"));
        sb.append("-".repeat(120)).append('\n');
        for (BenchResult r : results) {
            sb.append(String.format(Locale.ROOT, "%-42s | %10.3f | %10.3f | %8.2fx | %s%n",
                r.name(), r.vanillaMs(), r.tachyonMs(), r.speedup(), r.notes()));
        }
        return sb.toString();
    }

    public static String toJson(List<BenchResult> results) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\n");
        sb.append("  \"simdTier\": \"").append(escape(SimdKernel.describeTier())).append("\",\n");
        sb.append("  \"nativeActive\": ").append(SimdKernel.isNativeAccelerated()).append(",\n");
        sb.append("  \"topology\": \"").append(escape(TopologyAwareScheduler.get().describeTopology())).append("\",\n");
        sb.append("  \"benchmarks\": [\n");
        for (int i = 0; i < results.size(); i++) {
            BenchResult r = results.get(i);
            sb.append("    {")
                .append("\"name\": \"").append(escape(r.name())).append("\", ")
                .append("\"vanillaMs\": ").append(String.format(Locale.ROOT, "%.4f", r.vanillaMs())).append(", ")
                .append("\"tachyonMs\": ").append(String.format(Locale.ROOT, "%.4f", r.tachyonMs())).append(", ")
                .append("\"speedup\": ").append(String.format(Locale.ROOT, "%.2f", r.speedup())).append(", ")
                .append("\"notes\": \"").append(escape(r.notes())).append("\"")
                .append("}").append(i + 1 < results.size() ? "," : "").append("\n");
        }
        sb.append("  ]\n}\n");
        return sb.toString();
    }

    private static String escape(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    public static void main(String[] args) throws IOException {
        List<BenchResult> results = runSuite(false);
        String text = formatTable(results);
        String json = toJson(results);
        System.out.println(text);

        if (args.length >= 1) {
            Path jsonPath = Paths.get(args[0]);
            if (jsonPath.getParent() != null) Files.createDirectories(jsonPath.getParent());
            Files.writeString(jsonPath, json);
        }
        if (args.length >= 2) {
            Path txtPath = Paths.get(args[1]);
            if (txtPath.getParent() != null) Files.createDirectories(txtPath.getParent());
            Files.writeString(txtPath, text);
        }
        TopologyAwareScheduler.get().shutdown();
    }
}
