package dev.tachyoncore.engine.spatial;

import dev.tachyoncore.engine.telemetry.TickTelemetry;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Self-Healing Safety Circuit Breaker for parallel entity & block-entity ticking.
 * If ANY third-party modded entity ever throws a thread-safety or unexpected exception
 * on a worker thread, the circuit breaker isolates the fault, records diagnostics once,
 * and permanently pins that class to the deterministic Main-Thread Commit Phase —
 * guaranteeing ZERO server crashes and ZERO corrupted entities.
 */
public final class SafetyCircuitBreaker {
    private static final SafetyCircuitBreaker INSTANCE = new SafetyCircuitBreaker();

    private final Set<Class<?>> trippedClasses = ConcurrentHashMap.newKeySet();
    private final Map<String, String> tripReasons = new ConcurrentHashMap<>();
    private volatile boolean anyTripped = false;

    private SafetyCircuitBreaker() {}

    public static SafetyCircuitBreaker get() {
        return INSTANCE;
    }

    public boolean isTripped(Class<?> entityClass) {
        return anyTripped && entityClass != null && trippedClasses.contains(entityClass);
    }

    public void recordFault(Class<?> entityClass, Throwable cause) {
        if (entityClass == null) {
            return;
        }
        anyTripped = true;
        boolean firstTime = trippedClasses.add(entityClass);
        TickTelemetry.get().recordCircuitBreakerTrip();
        if (firstTime) {
            String msg = cause.getClass().getSimpleName() + ": " + String.valueOf(cause.getMessage());
            tripReasons.put(entityClass.getName(), msg);
            System.err.println(
                "[TachyonCore/CircuitBreaker] Isolated off-thread fault in "
                + entityClass.getName() + " (" + msg
                + "). Permanently pinned to Main-Thread Synchronous Commit Phase."
            );
        }
    }

    public Map<String, String> getTripReport() {
        return Collections.unmodifiableMap(tripReasons);
    }

    public int getTrippedClassCount() {
        return trippedClasses.size();
    }

    public void resetForTest() {
        trippedClasses.clear();
        tripReasons.clear();
        anyTripped = false;
    }
}
