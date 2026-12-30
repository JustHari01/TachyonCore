import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import jdk.jfr.consumer.RecordedClass;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedStackTrace;
import jdk.jfr.consumer.RecordedThread;
import jdk.jfr.consumer.RecordingFile;

/**
 * Java 21 source launcher, no external dependencies:
 * java bench/ProfileWindowAllocations.java /path/profile.jfr START_ISO END_ISO [TOP_N] [EXPECTED_SHA256]
 *
 * Use the archived report's hotspotWindowStartUtc and hotspotWindowEndUtc. The window is half-open.
 * Samples and their JFR weights are diagnostic estimates, not calls, exact allocated bytes, or RSS.
 */
public class ProfileWindowAllocations {
    private static final int DEFAULT_TOP = 20;
    private static final int MAX_TOP = 100;
    private static final int MAX_SITE_KEYS = 16_384;
    private static final int MAX_PRINTED_LABEL = 320;
    private static final String ALLOCATION = "jdk.ObjectAllocationSample";
    private static final String EXECUTION = "jdk.ExecutionSample";
    private static final String NATIVE = "jdk.NativeMethodSample";
    private static final String CALLBACK = "org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable";
    private static final String PROFILER = "net.minecraft.world.level.Level.getProfiler";
    private static final String CHUNK = "net.minecraft.server.level.ServerChunkCache.getChunk";

    private enum ThreadGroup {
        SERVER("serverThread"), ENTITY("tachyonEntityWorkers"), TACHYON_OTHER("otherTachyonThreads"),
        OTHER("otherNamedThreads"), UNKNOWN("unknownThread");

        final String jsonName;
        ThreadGroup(String jsonName) { this.jsonName = jsonName; }
    }

    private static final class Weight {
        long events;
        long bytes;

        void add(long sampleWeight) {
            events = Math.incrementExact(events);
            bytes = Math.addExact(bytes, sampleWeight);
        }

        void append(StringBuilder out) {
            out.append("{\"sampleEvents\":").append(events).append(",\"sampleWeightBytes\":").append(bytes).append('}');
        }
    }

    private static final class AllocationCounts {
        final Weight total = new Weight();
        final EnumMap<ThreadGroup, Weight> groups = new EnumMap<>(ThreadGroup.class);

        AllocationCounts() {
            for (ThreadGroup group : ThreadGroup.values()) groups.put(group, new Weight());
        }

        void add(ThreadGroup group, long sampleWeight) {
            total.add(sampleWeight);
            groups.get(group).add(sampleWeight);
        }

        void append(StringBuilder out) {
            out.append("{\"total\":");
            total.append(out);
            out.append(",\"byThread\":{");
            boolean first = true;
            for (var entry : groups.entrySet()) {
                if (!first) out.append(',');
                first = false;
                quote(out, entry.getKey().jsonName);
                out.append(':');
                entry.getValue().append(out);
            }
            out.append("}}");
        }
    }

    private static final class SampleCounts {
        long total;
        final long[] perThread = new long[ThreadGroup.values().length];

        void add(ThreadGroup group) {
            total = Math.incrementExact(total);
            int slot = group.ordinal();
            perThread[slot] = Math.incrementExact(perThread[slot]);
        }

        void append(StringBuilder out) {
            out.append("{\"sampleEvents\":").append(total).append(",\"byThread\":{");
            for (ThreadGroup group : ThreadGroup.values()) {
                if (group.ordinal() != 0) out.append(',');
                quote(out, group.jsonName);
                out.append(':').append(perThread[group.ordinal()]);
            }
            out.append("}}");
        }
    }

    private record AllocationSite(String frame, String allocatedClass) {}

    private static final class Analysis {
        final AllocationCounts allocations = new AllocationCounts();
        final AllocationCounts profilerCallbacks = new AllocationCounts();
        final AllocationCounts chunkCallbacks = new AllocationCounts();
        final SampleCounts execution = new SampleCounts();
        final SampleCounts nativeMethods = new SampleCounts();
        final Map<AllocationSite, Weight> sites = new HashMap<>();
        final Weight overflow = new Weight();
        long missingStack;
        long truncatedStack;
        long missingAllocationClass;

        void allocation(RecordedEvent event) {
            long weight = event.getLong("weight");
            if (weight < 0) throw new IllegalStateException("Negative JFR allocation sample weight");
            ThreadGroup group = threadGroup(event.getThread());
            allocations.add(group, weight);
            RecordedClass allocatedClass = event.getClass("objectClass");
            String allocated = allocatedClass == null ? "<unknown>" : dots(allocatedClass.getName());
            if (allocatedClass == null) missingAllocationClass++;
            boolean callback = CALLBACK.equals(allocated);
            boolean profiler = false, chunk = false;
            String site = null;
            RecordedStackTrace stack = event.getStackTrace();
            if (stack == null || stack.getFrames().isEmpty()) missingStack++;
            if (stack != null) {
                if (stack.isTruncated()) truncatedStack++;
                for (var frame : stack.getFrames()) {
                    var method = frame.getMethod();
                    if (method == null || method.getType() == null) continue;
                    String owner = dots(method.getType().getName());
                    if (site == null && application(owner)) site = owner + "." + method.getName();
                    if (callback) {
                        if (owner.equals("net.minecraft.world.level.Level") && method.getName().equals("getProfiler")) profiler = true;
                        if (owner.equals("net.minecraft.server.level.ServerChunkCache") && method.getName().equals("getChunk")) chunk = true;
                    }
                    if (site != null && (!callback || (profiler && chunk))) break;
                }
            }
            if (profiler) profilerCallbacks.add(group, weight);
            if (chunk) chunkCallbacks.add(group, weight);
            AllocationSite key = new AllocationSite(site == null ? "<no application frame>" : site, allocated);
            Weight siteCount = sites.get(key);
            if (siteCount == null && sites.size() < MAX_SITE_KEYS) {
                siteCount = new Weight();
                sites.put(key, siteCount);
            }
            (siteCount == null ? overflow : siteCount).add(weight);
        }

        String json(Instant start, Instant end, String sha256, int top, long fileBytes) {
            StringBuilder out = new StringBuilder(8192);
            out.append("{\"scope\":\"JFR diagnostic; sample counts and weights are not exact calls, bytes, CPU time or RSS\",");
            out.append("\"windowStartInclusive\":");
            quote(out, start.toString());
            out.append(",\"windowEndExclusive\":");
            quote(out, end.toString());
            out.append(",\"recordingSha256\":");
            quote(out, sha256);
            out.append(",\"recordingBytes\":").append(fileBytes);
            out.append(",\"allocationSamplesObserved\":").append(allocations.total.events > 0);
            out.append(",\"allocationSamples\":");
            allocations.append(out);
            out.append(",\"allocationSamplesWithoutStack\":").append(missingStack);
            out.append(",\"allocationSamplesWithTruncatedStack\":").append(truncatedStack);
            out.append(",\"allocationSamplesWithoutRecordedClass\":").append(missingAllocationClass);
            out.append(",\"watchedAllocationStacksOverlap\":true,\"watchedAllocationStacks\":{");
            quote(out, PROFILER + " -> " + CALLBACK);
            out.append(':');
            profilerCallbacks.append(out);
            out.append(',');
            quote(out, CHUNK + " -> " + CALLBACK);
            out.append(':');
            chunkCallbacks.append(out);
            out.append("},\"cpuStackSampleCounts\":{");
            quote(out, EXECUTION);
            out.append(':');
            execution.append(out);
            out.append(',');
            quote(out, NATIVE);
            out.append(':');
            nativeMethods.append(out);
            out.append("},\"siteKeyLimit\":").append(MAX_SITE_KEYS);
            out.append(",\"trackedSiteKeys\":").append(sites.size()).append(",\"siteOverflow\":");
            overflow.append(out);
            out.append(",\"topAllocationSitesExcludesOverflow\":").append(overflow.events != 0);
            out.append(",\"topAllocationSites\":[");
            var ranked = sites.entrySet().stream().sorted(
                Comparator.<Map.Entry<AllocationSite, Weight>>comparingLong(e -> e.getValue().bytes).reversed()
                    .thenComparing(e -> e.getKey().frame()).thenComparing(e -> e.getKey().allocatedClass())
            ).limit(top).toList();
            for (int i = 0; i < ranked.size(); i++) {
                if (i != 0) out.append(',');
                var row = ranked.get(i);
                out.append("{\"firstApplicationFrame\":");
                quote(out, row.getKey().frame());
                out.append(",\"allocatedClass\":");
                quote(out, row.getKey().allocatedClass());
                out.append(",\"sampleEvents\":").append(row.getValue().events);
                out.append(",\"sampleWeightBytes\":").append(row.getValue().bytes).append('}');
            }
            return out.append("]}").toString();
        }
    }

    private static boolean application(String name) {
        return !(name.startsWith("java.") || name.startsWith("javax.") || name.startsWith("jdk.")
            || name.startsWith("sun.") || name.startsWith("com.sun.") || name.startsWith("org.spongepowered.asm.mixin."));
    }

    private static String dots(String name) { return name.replace('/', '.'); }

    private static ThreadGroup threadGroup(RecordedThread thread) {
        if (thread == null) return ThreadGroup.UNKNOWN;
        String name = thread.getJavaName();
        if (name == null || name.isEmpty()) name = thread.getOSName();
        if (name == null || name.isEmpty()) return ThreadGroup.UNKNOWN;
        if (name.equals("Server thread")) return ThreadGroup.SERVER;
        if (name.startsWith("Tachyon-PWorker-")) return ThreadGroup.ENTITY;
        if (name.startsWith("Tachyon-")) return ThreadGroup.TACHYON_OTHER;
        return ThreadGroup.OTHER;
    }

    private static RecordedThread sampledThread(RecordedEvent event) {
        RecordedThread sampled = event.hasField("sampledThread") ? event.getThread("sampledThread") : null;
        return sampled == null ? event.getThread() : sampled;
    }

    private static void quote(StringBuilder out, String text) {
        out.append('"');
        int end = Math.min(text.length(), MAX_PRINTED_LABEL);
        if (end < text.length() && Character.isHighSurrogate(text.charAt(end - 1))) end--;
        for (int i = 0; i < end; i++) {
            char c = text.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 32) {
                        out.append("\\u00").append(Character.forDigit(c >> 4, 16)).append(Character.forDigit(c & 15, 16));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        if (end < text.length()) out.append("...");
        out.append('"');
    }

    private static String sha256(Path recording) throws IOException, NoSuchAlgorithmException {
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        byte[] block = new byte[65_536];
        try (var in = Files.newInputStream(recording)) {
            for (int size; (size = in.read(block)) != -1;) sha.update(block, 0, size);
        }
        return HexFormat.of().formatHex(sha.digest());
    }

    public static void main(String[] args) throws IOException, NoSuchAlgorithmException {
        if (args.length < 3 || args.length > 5) {
            throw new IllegalArgumentException("Use profile.jfr START_ISO END_ISO [TOP_N] [EXPECTED_SHA256]");
        }
        Path recording = Path.of(args[0]).toRealPath();
        Instant start = Instant.parse(args[1]), end = Instant.parse(args[2]);
        if (!end.isAfter(start)) throw new IllegalArgumentException("Unordered JFR window");
        int top = args.length > 3 ? Integer.parseInt(args[3]) : DEFAULT_TOP;
        if (top < 1 || top > MAX_TOP) throw new IllegalArgumentException("TOP_N must be between 1 and " + MAX_TOP);
        if (args.length == 5 && !args[4].matches("[0-9a-fA-F]{64}")) throw new IllegalArgumentException("Invalid SHA-256");
        BasicFileAttributes before = Files.readAttributes(recording, BasicFileAttributes.class);
        if (!before.isRegularFile()) throw new IllegalArgumentException("Recording must be a regular local file");
        String hash = sha256(recording);
        if (args.length == 5 && !hash.equalsIgnoreCase(args[4])) throw new IllegalStateException("Recording SHA-256 mismatch");
        Analysis result = new Analysis();
        try (RecordingFile input = new RecordingFile(recording)) {
            while (input.hasMoreEvents()) {
                RecordedEvent event = input.readEvent();
                Instant now = event.getStartTime();
                if (now.isBefore(start) || !now.isBefore(end)) continue;
                switch (event.getEventType().getName()) {
                    case ALLOCATION -> result.allocation(event);
                    case EXECUTION -> result.execution.add(threadGroup(sampledThread(event)));
                    case NATIVE -> result.nativeMethods.add(threadGroup(sampledThread(event)));
                    default -> { }
                }
            }
        }
        BasicFileAttributes after = Files.readAttributes(recording, BasicFileAttributes.class);
        if (before.size() != after.size() || !before.lastModifiedTime().equals(after.lastModifiedTime())
                || !Objects.equals(before.fileKey(), after.fileKey())) {
            throw new IllegalStateException("Recording changed during analysis");
        }
        if (result.allocations.total.events == 0 && result.execution.total == 0 && result.nativeMethods.total == 0) {
            throw new IllegalStateException("No allocation or CPU samples recorded inside the requested window");
        }
        System.out.println(result.json(start, end, hash, top, before.size()));
    }
}
