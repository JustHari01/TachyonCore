import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;
import java.security.MessageDigest;
import jdk.jfr.consumer.*;

/**
 * Local source-mode JFR helper. Emits aggregate application stacks, not paths,
 * usernames, arguments or event payloads. No re-profiling and no interaction with a running JVM.
 */
public final class ProbeStackReceipts {
    static String inputHash(Path path) throws Exception {
        var digest=MessageDigest.getInstance("SHA-256");
        try (var in=Files.newInputStream(path)) {
            var buf=new byte[32768];
            for(int count;(count=in.read(buf))!=-1;)digest.update(buf,0,count);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    static String call(RecordedFrame frame) {
        var method=frame.getMethod();
        return method.getType().getName()+"."+method.getName()+":"+frame.getLineNumber();
    }

    static String group(RecordedThread thread) {
        if(thread==null || thread.getJavaName()==null)return "unknown";
        String name=thread.getJavaName();
        if(name.equals("Server thread"))return "owner";
        if(name.startsWith("Tachyon"))return "tachyon";
        return "other";
    }

    public static void main(String[] args) throws Exception {
        if(args.length!=6)throw new IllegalArgumentException("jfr sha256 start end c3Start c3End");
        var file=Path.of(args[0]).toRealPath();
        if(!Files.isRegularFile(file) || !file.endsWith("profile.jfr") || Files.size(file)>160L*1024*1024
          || !inputHash(file).equals(args[1]))throw new IllegalArgumentException("Recording mismatch");
        Instant start=Instant.parse(args[2]),end=Instant.parse(args[3]),cstart=Instant.parse(args[4]),cend=Instant.parse(args[5]);
        if(!start.isBefore(end) || end.isAfter(cstart) || !cstart.isBefore(cend))
            throw new IllegalArgumentException("Non-overlapping windows required");
        var rows=new TreeMap<String,long[]>();
        try (RecordingFile stream=new RecordingFile(file)) {
            while(stream.hasMoreEvents()) {
                var e=stream.readEvent();
                String kind=e.getEventType().getName();
                boolean allocation=kind.equals("jdk.ObjectAllocationSample");
                if(!allocation && !kind.equals("jdk.ExecutionSample") && !kind.equals("jdk.NativeMethodSample"))continue;
                Instant when=e.getStartTime();
                String stage=(!when.isBefore(start) && when.isBefore(end))?"hotspot":
                    ((!when.isBefore(cstart) && when.isBefore(cend))?"villager":"");
                if(stage.isEmpty())continue;
                RecordedThread thread=e.hasField("sampledThread")?e.getThread("sampledThread"):e.getThread();
                var type=allocation?e.getClass("objectClass"):null;
                String name=type==null?"-":type.getName();
                var stack=e.getStackTrace();
                String path=stack==null?"-":stack.getFrames().stream().filter(f->f.isJavaFrame() && f.getMethod()!=null)
                    .map(ProbeStackReceipts::call).filter(s->!s.startsWith("java.") && !s.startsWith("jdk."))
                    .limit(10).collect(Collectors.joining("<"));
                String key=stage+"\t"+kind+"\t"+group(thread)+"\t"+name+"\t"+path;
                if(!rows.containsKey(key) && rows.size()>=35000)throw new IllegalStateException("Unexpected profile cardinality");
                var values=rows.computeIfAbsent(key,k->new long[2]);
                values[0]++;
                values[1]=Math.addExact(values[1],allocation?e.getLong("weight"):0);
            }
        }
        if(rows.isEmpty() || !inputHash(file).equals(args[1]))throw new IllegalStateException("Changed or empty profile");
        rows.forEach((key,count)->System.out.println(count[0]+"\t"+count[1]+"\t"+key));
    }
}
