import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.lang.management.MemoryUsage;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import javax.management.MBeanServerConnection;
import javax.management.ObjectName;
import javax.management.remote.JMXConnector;
import javax.management.remote.JMXConnectorFactory;
import javax.management.remote.JMXServiceURL;

/**
 * External Zero-Observer JMX Tick & Resource Sampler for Pure Vanilla and Competitor MC Servers.
 * Connects over loopback RMI to Minecraft's native {@code net.minecraft.server:type=Server} MBean
 * ({@code enable-jmx-monitoring=true}) plus standard JVM OperatingSystem/Memory/GC MXBeans.
 * Zero mod JARs or agents are injected into the target server.
 */
public final class JmxTickSampler {
    public static void main(String[] args) throws Exception {
        if (args.length < 3) {
            System.err.println("Usage: JmxTickSampler <jmxPort> <durationSec> <outJson>");
            System.exit(2);
        }
        int port = Integer.parseInt(args[0]);
        int durationSec = Integer.parseInt(args[1]);
        Path outJson = Path.of(args[2]);

        JMXServiceURL url = new JMXServiceURL(
            "service:jmx:rmi:///jndi/rmi://127.0.0.1:" + port + "/jmxrmi");

        JMXConnector connector = null;
        long connectDeadline = System.nanoTime() + 15_000_000_000L;
        Exception lastErr = null;
        while (System.nanoTime() < connectDeadline) {
            try {
                connector = JMXConnectorFactory.connect(url, null);
                break;
            } catch (Exception e) {
                lastErr = e;
                Thread.sleep(200);
            }
        }
        if (connector == null) {
            throw new IllegalStateException("Failed to connect JMX on port " + port, lastErr);
        }

        try (JMXConnector conn = connector) {
            MBeanServerConnection mbsc = conn.getMBeanServerConnection();
            ObjectName mcServer = new ObjectName("net.minecraft.server:type=Server");
            ObjectName osBean = new ObjectName(ManagementFactory.OPERATING_SYSTEM_MXBEAN_NAME);
            MemoryMXBean memBean = ManagementFactory.newPlatformMXBeanProxy(
                mbsc, ManagementFactory.MEMORY_MXBEAN_NAME, MemoryMXBean.class);
            Set<ObjectName> gcNames = mbsc.queryNames(
                new ObjectName(ManagementFactory.GARBAGE_COLLECTOR_MXBEAN_DOMAIN_TYPE + ",*"), null);
            List<GarbageCollectorMXBean> gcBeans = new ArrayList<>();
            for (ObjectName gcn : gcNames) {
                gcBeans.add(ManagementFactory.newPlatformMXBeanProxy(mbsc, gcn.getCanonicalName(), GarbageCollectorMXBean.class));
            }

            // Wait until MinecraftServerStatistics MBean is registered
            long mbeanDeadline = System.nanoTime() + 15_000_000_000L;
            while (!mbsc.isRegistered(mcServer)) {
                if (System.nanoTime() >= mbeanDeadline) {
                    throw new IllegalStateException("net.minecraft.server:type=Server MBean not registered");
                }
                Thread.sleep(200);
            }

            long cpuStartNs = ((Number) mbsc.getAttribute(osBean, "ProcessCpuTime")).longValue();
            long gcCountStart = totalGcCount(gcBeans);
            long gcTimeStartMs = totalGcTimeMs(gcBeans);
            long wallStartNs = System.nanoTime();

            List<Double> rollingAvgMs = new ArrayList<>();
            List<Long> tickNanosSamples = new ArrayList<>();
            long peakHeapUsedBytes = 0L;
            boolean scaleVerified = false;
            double lastScaleErrMs = -1.0;

            long endNs = wallStartNs + durationSec * 1_000_000_000L;
            long nextRingCaptureNs = wallStartNs + 5_000_000_000L;

            while (System.nanoTime() < endNs) {
                float avgMs = ((Number) mbsc.getAttribute(mcServer, "averageTickTime")).floatValue();
                rollingAvgMs.add((double) avgMs);

                MemoryUsage heap = memBean.getHeapMemoryUsage();
                if (heap.getUsed() > peakHeapUsedBytes) {
                    peakHeapUsedBytes = heap.getUsed();
                }

                long now = System.nanoTime();
                if (now >= nextRingCaptureNs || now + 500_000_000L >= endNs) {
                    long[] ring = (long[]) mbsc.getAttribute(mcServer, "tickTimes");
                    if (ring != null && ring.length > 0) {
                        double sum = 0.0;
                        int nonZero = 0;
                        for (long t : ring) {
                            if (t > 0L) {
                                tickNanosSamples.add(t);
                                sum += t;
                                nonZero++;
                            }
                        }
                        if (nonZero == ring.length) {
                            double computedMs = (sum / ring.length) * 1.0E-6;
                            lastScaleErrMs = Math.abs(computedMs - avgMs);
                            if (lastScaleErrMs < 0.25) {
                                scaleVerified = true;
                            }
                        }
                        // Schedule next ring capture after ~100 ticks to minimize overlap
                        double tickPeriodMs = Math.max(50.0, avgMs);
                        long intervalNs = Math.max(5_000_000_000L, (long) (tickPeriodMs * 100.0 * 1_000_000.0));
                        nextRingCaptureNs = now + intervalNs;
                    }
                }
                Thread.sleep(500);
            }

            long wallEndNs = System.nanoTime();
            long cpuEndNs = ((Number) mbsc.getAttribute(osBean, "ProcessCpuTime")).longValue();
            long gcCountEnd = totalGcCount(gcBeans);
            long gcTimeEndMs = totalGcTimeMs(gcBeans);

            // Capture one final ring if none captured yet
            if (tickNanosSamples.isEmpty()) {
                long[] ring = (long[]) mbsc.getAttribute(mcServer, "tickTimes");
                if (ring != null) {
                    for (long t : ring) {
                        if (t > 0L) tickNanosSamples.add(t);
                    }
                }
            }

            long[] sorted = new long[tickNanosSamples.size()];
            double sumNs = 0.0;
            for (int i = 0; i < sorted.length; i++) {
                long v = tickNanosSamples.get(i);
                sorted[i] = v;
                sumNs += v;
            }
            Arrays.sort(sorted);

            double avgMspt = sorted.length > 0 ? (sumNs / sorted.length) / 1_000_000.0 : -1.0;
            double p50Mspt = percentileMs(sorted, 0.50);
            double p95Mspt = percentileMs(sorted, 0.95);
            double p99Mspt = percentileMs(sorted, 0.99);
            double maxMspt = sorted.length > 0 ? sorted[sorted.length - 1] / 1_000_000.0 : -1.0;
            double rollingMeanMspt = rollingAvgMs.stream().mapToDouble(Double::doubleValue).average().orElse(-1.0);
            double tps = avgMspt > 0.0 ? Math.min(20.0, 1000.0 / avgMspt) : 0.0;
            double cpuSeconds = Math.max(0L, cpuEndNs - cpuStartNs) / 1_000_000_000.0;
            double wallSeconds = (wallEndNs - wallStartNs) / 1_000_000_000.0;

            String json = String.format(
                Locale.ROOT,
                "{\n"
                + "  \"observerInjected\": false,\n"
                + "  \"jmxMBean\": \"net.minecraft.server:type=Server\",\n"
                + "  \"jmxScaleVerified\": %s,\n"
                + "  \"jmxScaleErrMs\": %.6f,\n"
                + "  \"wallSeconds\": %.3f,\n"
                + "  \"tickSamples\": %d,\n"
                + "  \"avgMspt\": %.4f,\n"
                + "  \"rollingAvgMspt\": %.4f,\n"
                + "  \"p50Mspt\": %.4f,\n"
                + "  \"p95Mspt\": %.4f,\n"
                + "  \"p99Mspt\": %.4f,\n"
                + "  \"maxMspt\": %.4f,\n"
                + "  \"effectiveTps\": %.3f,\n"
                + "  \"windowCpuSeconds\": %.4f,\n"
                + "  \"gcCountDelta\": %d,\n"
                + "  \"gcTimeDeltaMs\": %d,\n"
                + "  \"peakHeapUsedMiB\": %.2f\n"
                + "}\n",
                scaleVerified,
                lastScaleErrMs,
                wallSeconds,
                sorted.length,
                avgMspt,
                rollingMeanMspt,
                p50Mspt,
                p95Mspt,
                p99Mspt,
                maxMspt,
                tps,
                cpuSeconds,
                Math.max(0L, gcCountEnd - gcCountStart),
                Math.max(0L, gcTimeEndMs - gcTimeStartMs),
                peakHeapUsedBytes / (1024.0 * 1024.0)
            );
            Files.writeString(outJson, json, StandardCharsets.UTF_8);
        }
    }

    private static double percentileMs(long[] sorted, double p) {
        if (sorted.length == 0) return -1.0;
        int idx = Math.min(sorted.length - 1, (int) Math.floor(sorted.length * p));
        return sorted[idx] / 1_000_000.0;
    }

    private static long totalGcCount(List<GarbageCollectorMXBean> beans) {
        long total = 0L;
        for (GarbageCollectorMXBean b : beans) {
            long c = b.getCollectionCount();
            if (c > 0L) total += c;
        }
        return total;
    }

    private static long totalGcTimeMs(List<GarbageCollectorMXBean> beans) {
        long total = 0L;
        for (GarbageCollectorMXBean b : beans) {
            long t = b.getCollectionTime();
            if (t > 0L) total += t;
        }
        return total;
    }
}
