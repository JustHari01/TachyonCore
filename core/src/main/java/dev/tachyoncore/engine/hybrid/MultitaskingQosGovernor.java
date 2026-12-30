package dev.tachyoncore.engine.hybrid;

import dev.tachyoncore.engine.nativeaccel.NativeBridge;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Method;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Real-Time OS-Wide Multitasking & EcoQoS Governor.
 *
 * Continuously compares System-Wide CPU Load against Minecraft's JVM Process CPU Load:
 *   externalAppLoad = max(0, systemCpuLoad - minecraftCpuLoad)
 *
 * Computes a concurrency recommendation from OS-wide load. It does not resize the
 * fixed worker pool or guarantee application latency. On supported platforms separate
 * worker hooks can tag OS thread priority. CPU counter refreshes do not block the server thread.
 */
public final class MultitaskingQosGovernor {
    static final long SAMPLE_INTERVAL_NANOS = 4_000_000_000L;
    private static final MultitaskingQosGovernor INSTANCE = new MultitaskingQosGovernor(
        System::nanoTime, createSampler(), operatingSystemProbe());

    record LoadReading(double system, double process) {}
    private record LoadState(double system, double process, double external, double scale,
                             long sampledAtNanos, boolean hasSample) {}

    private final LongSupplier clock;
    private final Executor sampler;
    private final Supplier<LoadReading> probe;
    private final AtomicLong lastSampleNanos;
    private final AtomicBoolean samplePending = new AtomicBoolean();
    private final Runnable sampleTask = this::refreshSample;
    private volatile LoadState state = new LoadState(0.0, 0.0, 0.0, 1.0, 0L, false);
    private volatile boolean ecoQosSupported = false;

    MultitaskingQosGovernor(LongSupplier clock, Executor sampler, Supplier<LoadReading> probe) {
        this.clock = Objects.requireNonNull(clock);
        this.sampler = Objects.requireNonNull(sampler);
        this.probe = Objects.requireNonNull(probe);
        // BL-22: Keep monotonic subtraction valid even if nanoTime starts negative.
        this.lastSampleNanos = new AtomicLong(clock.getAsLong() - SAMPLE_INTERVAL_NANOS);
    }

    private static Executor createSampler() {
        // A single daemon; no background queue growth and no thread until the first actual request.
        return new ThreadPoolExecutor(0, 1, 2, TimeUnit.SECONDS, new SynchronousQueue<>(), task -> {
            Thread t = new Thread(null, task, "Tachyon-OS-QoS-sample", 0, false);
            t.setDaemon(true);
            t.setPriority(Thread.NORM_PRIORITY - 1);
            return t;
        });
    }

    private static Supplier<LoadReading> operatingSystemProbe() {
        Object osBean = null;
        Method sysM = null;
        Method procM = null;
        try {
            osBean = ManagementFactory.getOperatingSystemMXBean();
            Class<?> pubIface = Class.forName("com.sun.management.OperatingSystemMXBean");
            if (pubIface.isInstance(osBean)) {
                for (String name : new String[]{"getCpuLoad", "getSystemCpuLoad"}) {
                    try {
                        sysM = pubIface.getMethod(name);
                        break;
                    } catch (NoSuchMethodException ignored) {
                    }
                }
                try {
                    procM = pubIface.getMethod("getProcessCpuLoad");
                } catch (NoSuchMethodException ignored) {
                }
            }
        } catch (ReflectiveOperationException | LinkageError | SecurityException ignored) {
        }
        Object bean = osBean;
        Method system = sysM;
        Method process = procM;
        return () -> new LoadReading(invokeLoad(bean, system), invokeLoad(bean, process));
    }

    public static MultitaskingQosGovernor get() {
        return INSTANCE;
    }

    /** Applies OS-level EcoQoS (E-Core routing on Intel Thread Director + BELOW_NORMAL priority). */
    public boolean tagCurrentThreadAsBackgroundEco() {
        Thread.currentThread().setPriority(Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 1));
        boolean ok = NativeBridge.applyCurrentThreadEcoQos(true);
        if (ok) {
            this.ecoQosSupported = true;
        }
        return ok;
    }

    /** Applies OS-level HighQoS (P-Core routing on Intel Thread Director) for sub-ms wave barriers. */
    public boolean tagCurrentThreadAsForegroundWave(boolean politeEcoOverride) {
        if (politeEcoOverride) {
            return NativeBridge.applyCurrentThreadEcoQos(true);
        }
        Thread.currentThread().setPriority(Thread.NORM_PRIORITY);
        return NativeBridge.applyCurrentThreadEcoQos(false);
    }

    /**
     * Queue at most one OS refresh per 400 ms and return the last published sample immediately.
     * Native Windows CPU-counter queries can block; never await them inside a Minecraft tick.
     */
    public double sampleAndComputeConcurrencyScale() {
        long now = clock.getAsLong();
        long prev = lastSampleNanos.get();
        if (now - prev >= SAMPLE_INTERVAL_NANOS && samplePending.compareAndSet(false, true)) {
            if (!lastSampleNanos.compareAndSet(prev, now)) {
                samplePending.set(false);
            } else {
                try {
                    sampler.execute(sampleTask);
                } catch (RejectedExecutionException | SecurityException unavailable) {
                    samplePending.set(false);
                    // Keep the last valid value and retry at the next normal sampling cadence.
                }
            }
        }
        return state.scale();
    }

    private void refreshSample() {
        try {
            LoadReading sample = probe.get();
            double sys = sample.system();
            double proc = sample.process();
            if (sys >= 0.0 && sys <= 1.0 && proc >= 0.0 && proc <= 1.0) {
                double external = Math.max(0.0, sys - proc);
                double smooth = state.external() * 0.65 + external * 0.35;
                state = new LoadState(sys, proc, smooth, computeScaleForExternalLoad(smooth), clock.getAsLong(), true);
            }
        } finally {
            samplePending.set(false);
        }
    }

    /** Pure deterministic transfer curve (also directly unit-tested across load regimes). */
    public static double computeScaleForExternalLoad(double externalCpuRatio) {
        if (externalCpuRatio <= 0.18) {
            return 1.00; // Full Turbo Harvest: user is dedicated to Minecraft
        }
        if (externalCpuRatio >= 0.65) {
            return 0.35; // Heavy external workload (OBS encoding / compiling): keep >=65% CPU free!
        }
        // Smooth linear ramp between 18% and 65% external load: 1.00 -> 0.35
        double t = (externalCpuRatio - 0.18) / (0.65 - 0.18);
        return 1.00 - (0.65 * t);
    }

    public int scaleWorkerBudget(int maxWorkers) {
        double scale = sampleAndComputeConcurrencyScale();
        return Math.max(1, (int) Math.round(maxWorkers * scale));
    }

    public double getExternalDesktopLoad() {
        return state.external();
    }

    public double getConcurrencyScaleFactor() {
        return state.scale();
    }

    public boolean isEcoQosActive() {
        return ecoQosSupported;
    }

    public String describeQosState() {
        sampleAndComputeConcurrencyScale();
        LoadState snapshot = state;
        String mode = snapshot.external() < 0.18 ? "TURBO_HARVEST" : "MULTITASK_ECO_SHARE";
        String ageMs = snapshot.hasSample()
            ? Long.toString(Math.max(0L, clock.getAsLong() - snapshot.sampledAtNanos()) / 1_000_000L)
            : "none";
        return String.format(
            Locale.ROOT,
            "QoS=%s (SysCPU=%.0f%%, GameCPU=%.0f%%, OtherApps=%.0f%%, WorkerScaleAdvice=%.0f%%, Win32EcoQoS=%s, SampleAgeMs=%s, RefreshPending=%s)",
            mode,
            snapshot.system() * 100.0,
            snapshot.process() * 100.0,
            snapshot.external() * 100.0,
            snapshot.scale() * 100.0,
            ecoQosSupported ? "ON(E-Core)" : "JVM-Priority",
            ageMs,
            samplePending.get()
        );
    }

    private static double invokeLoad(Object bean, Method m) {
        if (m == null) return -1.0;
        try {
            Object v = m.invoke(bean);
            if (v instanceof Number n) {
                return n.doubleValue();
            }
        } catch (ReflectiveOperationException | LinkageError | SecurityException ignored) {
        }
        return -1.0;
    }
}
