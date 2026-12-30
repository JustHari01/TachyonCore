import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.TreeMap;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedFrame;
import jdk.jfr.consumer.RecordedStackTrace;
import jdk.jfr.consumer.RecordedThread;
import jdk.jfr.consumer.RecordingFile;

/** Streaming JFR ownership receipt; never expand a whole recording to JSON. */
public class ProfileProbeReceipt {
    private static String quoted(String text) {
        return "\"" + text.replace("\\","\\\\").replace("\"","\\\"")
            .replace("\n","\\n").replace("\r","\\r").replace("\t","\\t") + "\"";
    }
    private static String object(Map<String,Integer> values) {
        return values.entrySet().stream()
            .map(e -> quoted(e.getKey()) + ":" + e.getValue())
            .collect(java.util.stream.Collectors.joining(",","{","}"));
    }
    public static void main(String[] args) throws IOException {
        if (args.length!=3) throw new IllegalArgumentException("Use recording.jfr start-ISO end-ISO");
        Instant start=Instant.parse(args[1]), end=Instant.parse(args[2]);
        if (!end.isAfter(start)) throw new IllegalArgumentException("Unordered hotspot window");
        Map<String,Integer> observed=new TreeMap<>();
        Map<String,Integer> nativeCpuProbe=new TreeMap<>();
        int selected=0;
        try (RecordingFile source=new RecordingFile(Path.of(args[0]))) {
            while (source.hasMoreEvents()) {
                RecordedEvent event=source.readEvent();
                Instant now=event.getStartTime();
                String kind=event.getEventType().getName();
                if (now.isBefore(start)||now.isAfter(end)||
                    (!kind.equals("jdk.ExecutionSample")&&!kind.equals("jdk.NativeMethodSample"))) continue;
                RecordedThread thread=event.hasField("sampledThread")?event.getThread("sampledThread"):event.getThread();
                String label=thread==null?"unknown":thread.getJavaName();
                if (label==null) label=thread.getOSName();
                if (label==null) label="unknown";
                selected++;
                observed.merge(kind+"|"+label,1,Integer::sum);
                RecordedStackTrace stack=event.getStackTrace();
                if (stack==null) continue;
                for (String cpuMethod : new String[]{"getProcessCpuLoad0","getCpuLoad0"}) {
                    boolean inStack=false;
                    for (RecordedFrame frame:stack.getFrames()) {
                        var method=frame.getMethod();
                        if (method.getName().equals(cpuMethod) &&
                            method.getType().getName().equals("com.sun.management.internal.OperatingSystemImpl")) {
                            inStack=true;break;
                        }
                    }
                    if (inStack) nativeCpuProbe.merge(kind+"|"+label+"|"+cpuMethod,1,Integer::sum);
                }
            }
        }
        if (selected==0) throw new IllegalStateException("No JFR samples in the exact reported window");
        System.out.println("{\"scope\":\"JFR diagnostic ownership only, not calls or ms\","
            +"\"start\":"+quoted(start.toString())+",\"end\":"+quoted(end.toString())+","
            +"\"totalSampleEvents\":"+selected+",\"samplesByKindAndThread\":"+object(observed)+","
            +"\"nativeCpuProbeStacks\":"+object(nativeCpuProbe)+"}");
    }
}
