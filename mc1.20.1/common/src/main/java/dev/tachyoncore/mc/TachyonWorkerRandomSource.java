package dev.tachyoncore.mc;

import dev.tachyoncore.engine.scheduler.TachyonWorkerThread;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.BitRandomSource;
import net.minecraft.world.level.levelgen.MarsagliaPolarGaussian;
import net.minecraft.world.level.levelgen.PositionalRandomFactory;

/**
 * Contention-free RandomSource backed directly by the calling TachyonWorkerThread's
 * Xoroshiro128++ generator. Eliminates AtomicLong cache-line ping-pong and
 * LegacyRandomSource ThreadingDetector crashes across 32 threads.
 */
public final class TachyonWorkerRandomSource implements BitRandomSource {
    private static final ThreadLocal<TachyonWorkerRandomSource> WORKER_LOCAL =
        ThreadLocal.withInitial(TachyonWorkerRandomSource::new);

    private final MarsagliaPolarGaussian gaussian = new MarsagliaPolarGaussian(this);
    private TachyonWorkerThread boundWorker;

    private TachyonWorkerRandomSource() {}

    public static RandomSource forWorker(TachyonWorkerThread worker) {
        TachyonWorkerRandomSource src = WORKER_LOCAL.get();
        src.boundWorker = worker;
        return src;
    }

    @Override
    public RandomSource fork() {
        return RandomSource.create(nextLong());
    }

    @Override
    public PositionalRandomFactory forkPositional() {
        return RandomSource.create(nextLong()).forkPositional();
    }

    @Override
    public void setSeed(long seed) {
        gaussian.reset();
    }

    @Override
    public int next(int bits) {
        TachyonWorkerThread w = boundWorker;
        if (w != null) {
            return w.nextRandomBits(bits);
        }
        return (int) (System.nanoTime() >>> (64 - bits));
    }

    @Override
    public double nextGaussian() {
        return gaussian.nextGaussian();
    }
}
