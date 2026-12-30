#!/usr/bin/env python3
"""Summarize JFR events scoped to the measured hotspot, not JVM startup."""
from collections import Counter
from datetime import datetime
import argparse
import json
import re
from pathlib import Path
import subprocess

ap=argparse.ArgumentParser(description=__doc__)
ap.add_argument("run",type=Path)
ap.add_argument("--jfr",default="jfr")
args=ap.parse_args()
run=args.run.resolve(strict=True)
report=json.loads((run/"report.json").read_text(encoding="utf-8"))
start=datetime.fromisoformat(report["hotspotWindowStartUtc"])
end=datetime.fromisoformat(report["hotspotWindowEndUtc"])
events=["jdk.ExecutionSample","jdk.NativeMethodSample","jdk.ObjectAllocationSample","jdk.JavaMonitorEnter",
        "jdk.ThreadPark","jdk.GarbageCollection","jdk.GCPhasePause","jdk.CPULoad"]
def event_stream():
    # JFR is compact. Do not expand an entire recording to multi-gigabyte JSON in memory.
    cmd=[args.jfr,"print","--json","--stack-depth","28","--events",",".join(events),str(run/"profile.jfr")]
    decoder=json.JSONDecoder()
    with subprocess.Popen(cmd,stdout=subprocess.PIPE,encoding="utf-8") as proc:
        assert proc.stdout is not None
        buffer=""
        while not (marker:=re.search(r'"events"\s*:\s*\[',buffer)):
            block=proc.stdout.read(65536)
            if not block or len(buffer)>524288:
                raise ValueError("JFR events envelope missing")
            buffer+=block
        buffer=buffer[marker.end():]
        while True:
            buffer=buffer.lstrip(" \r\n\t,")
            if buffer.startswith("]"):
                break
            try:
                value,position=decoder.raw_decode(buffer)
            except json.JSONDecodeError:
                block=proc.stdout.read(65536)
                if not block or len(buffer)>4_194_304:
                    raise ValueError("JFR event missing, malformed or too large")
                buffer+=block
                continue
            yield value
            buffer=buffer[position:]
        proc.stdout.read()
        if proc.wait()!=0:
            raise subprocess.CalledProcessError(proc.returncode,cmd)

def thread_of(d):
    t=d.get("sampledThread") or d.get("eventThread") or {}
    return t.get("javaName") or t.get("osName") or "unknown"
def frames(d):
    out=[]
    for frame in (d.get("stackTrace") or {}).get("frames",[]):
        method=frame.get("method") or {}
        typ=(method.get("type") or {}).get("name","").replace("/",".")
        out.append(f'{typ}.{method.get("name","?")}')
    return out

cpu_all,cpu_servers,cpu_mod,alloc,locks,parks,kinds=(Counter() for _ in range(7))
os_probe_stacks=Counter()
exec_native_by_thread=Counter()
os_probe_tail=("OperatingSystemImpl.getProcessCpuLoad0","OperatingSystemImpl.getCpuLoad0")
phase_cpu={"workload-a":Counter(),"workload-c":Counter()}
phase_stack={"workload-a":Counter(),"workload-c":Counter()}
phase_methods={"workload-a":"TachyonMassMultiplayerCertifier.runWorkloadAAndPrepareHotspot",
               "workload-c":"TachyonMassMultiplayerCertifier.runWorkloadCSmpSubsystems"}
window_events=[]
for row in event_stream():
    d=row["values"]
    k=row["type"]
    keys=frames(d)
    if k in ("jdk.ExecutionSample","jdk.NativeMethodSample") and thread_of(d)=="Server thread" and keys:
        for phase, method in phase_methods.items():
            if any(key.endswith(method) for key in keys):
                phase_cpu[phase][keys[0]]+=1
                phase_stack[phase].update(set(keys))
    if not start<=datetime.fromisoformat(d["startTime"])<=end:
        continue
    if k in ("jdk.GarbageCollection","jdk.GCPhasePause","jdk.CPULoad"):
        window_events.append(row)
    kinds[k]+=1
    if k in ("jdk.ExecutionSample","jdk.NativeMethodSample") and keys:
        thread=thread_of(d)
        exec_native_by_thread[(k,thread)]+=1
        for method in os_probe_tail:
            if any(key.endswith(method) for key in keys):
                os_probe_stacks[(k,thread,method)]+=1
        cpu_all[keys[0]]+=1
        if thread_of(d)=="Server thread":
            cpu_servers[keys[0]]+=1
        for x in set(keys):
            if x.startswith("dev.tachyoncore."):
                cpu_mod[x]+=1
    elif k=="jdk.ObjectAllocationSample" and keys:
        cls=(d.get("objectClass") or {}).get("name","?")
        alloc[(cls.replace("/","."),keys[0])]+=d.get("weight",0)
    elif k=="jdk.JavaMonitorEnter" and keys:
        locks[(thread_of(d),keys[0])]+=1
    elif k=="jdk.ThreadPark" and keys:
        parks[(thread_of(d),keys[0])]+=1
result={"eventsByType":dict(kinds),"window":[start.isoformat(),end.isoformat()],
        "cpuTopAllThreads":cpu_all.most_common(20),"cpuTopServerThread":cpu_servers.most_common(20),
        "tachyonInclusiveCpu":cpu_mod.most_common(25),"allocationSampleWeightBytes":alloc.most_common(25),
        "monitorEnterCounts":locks.most_common(20),"threadParkCounts":parks.most_common(20),
        "exactOsNativeProbeStacks":[{"kind":k,"thread":t,"method":m,"samples":v}
              for (k,t,m),v in sorted(os_probe_stacks.items())],
        "executionAndNativeSamplesByThread":[{"kind":k,"thread":t,"samples":v}
              for (k,t),v in exec_native_by_thread.most_common()],
        "profileOnlyWorkloadTopFrames":{p:n.most_common(20) for p,n in phase_cpu.items()},
        "profileOnlyWorkloadInclusiveFrames":{p:n.most_common(30) for p,n in phase_stack.items()},
        "gcAndCpuEvents":[e for e in window_events if e["type"] in ("jdk.GarbageCollection","jdk.GCPhasePause","jdk.CPULoad")]}
(run/"hotspot-profile-summary.json").write_text(json.dumps(result,indent=2)+"\n",encoding="utf-8")
print(json.dumps({k:v for k,v in result.items() if k!="gcAndCpuEvents"},indent=2))

