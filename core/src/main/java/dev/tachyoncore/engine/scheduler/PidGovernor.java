package dev.tachyoncore.engine.scheduler;

/**
 * Discrete PID Tick-Budget Governor that dynamically scales background chunk/worldgen
 * concurrency against rolling server MSPT so rapid Elytra flight or Distant Horizons
 * generation never causes tick spikes or client frame micro-stutter.
 */
public final class PidGovernor {
    private final int minPermits;
    private final int maxPermits;
    private volatile double targetMspt;
    private volatile int currentPermits;

    private double integralError = 0.0;
    private double prevError = 0.0;
    private double emaMspt = 15.0;

    private static final double KP = 0.14;
    private static final double KI = 0.025;
    private static final double KD = 0.06;

    public PidGovernor(int minPermits, int maxPermits, double targetMspt) {
        this.minPermits = Math.max(1, minPermits);
        this.maxPermits = Math.max(this.minPermits, maxPermits);
        this.targetMspt = targetMspt;
        this.currentPermits = this.maxPermits;
    }

    public synchronized int update(double observedMspt) {
        emaMspt = (emaMspt * 0.85) + (observedMspt * 0.15);
        double error = targetMspt - emaMspt; // positive = headroom, negative = overload
        integralError = Math.max(-40.0, Math.min(40.0, integralError + error));
        double derivative = error - prevError;
        prevError = error;

        double delta = (KP * error) + (KI * integralError) + (KD * derivative);
        int next;
        if (observedMspt > 46.0) {
            // Emergency headroom protection before 50ms 20-TPS budget breaches
            next = Math.max(minPermits, currentPermits - 2);
        } else {
            next = (int) Math.round(currentPermits + delta);
        }
        currentPermits = Math.max(minPermits, Math.min(maxPermits, next));
        return currentPermits;
    }

    public int getCurrentPermits() {
        return currentPermits;
    }

    public double getSmoothedMspt() {
        return emaMspt;
    }

    public void setTargetMspt(double targetMspt) {
        this.targetMspt = Math.max(10.0, Math.min(48.0, targetMspt));
    }
}
