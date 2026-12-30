"""Stream only the recorded windows of one closed, independently replayable local JFR batch."""
import argparse, json, os, re, shutil, subprocess
from pathlib import Path
from audit_frontier import once
from audit_persistent import audit,read_json,digest,RUNS
from datetime import datetime

def inspect_case(p,java):
    audit(p)
    m=read_json(p/'manifest.json')
    r=read_json(p/'report.json')
    jfr=p/'profile.jfr'
    assert jfr.resolve(strict=True)==jfr and 1024<jfr.stat().st_size<160*1024*1024
    assert m['runtime']['javaExeSha256']==digest(java) and m['instrumentedProfile'] and m['exitCode']==0
    assert m['scenario']=='hotspot' and m['state']=='passed' and m['loader']=='neoforge'
    fp=digest(jfr)
    env={k:v for k,v in os.environ.items() if k not in ('JAVA_TOOL_OPTIONS','_JAVA_OPTIONS','JDK_JAVA_OPTIONS','CLASSPATH')}
    def extract(name,prefix,start,end):
        analyzer=RUNS.parent/(name+".java")
        argv=[str(java),str(analyzer),str(jfr),start,end]
        if name=='ProfileWindowAllocations':argv+=['24',fp]
        q=subprocess.run(argv,text=True,env=env,cwd=RUNS.parent,timeout=75,capture_output=True,creationflags=getattr(subprocess,"CREATE_NO_WINDOW",0))
        if q.returncode: raise ValueError(q.stderr[:600])
        assert fp==digest(jfr)
        value=json.loads(q.stdout)
        if name=='ProfileWindowAllocations':
            assert value["windowStartInclusive"]==start and value["windowEndExclusive"]==end and value["recordingSha256"]==fp
        else:
            assert value["start"]==start and value["end"]==end
        dest=p/(prefix+name+".json")
        once(dest,value)
        return dict(file=dest.name,sha256=digest(dest),analyzerSha256=digest(analyzer))
    entries=[]
    for key,prefix in (("hotspot",""),("villager","C3-")):
        if key=="villager" and not r.get(key+"WindowStartUtc"):continue
        begin,end=(r[key+"Window"+side+"Utc"] for side in ("Start","End"))
        duration=(datetime.fromisoformat(end)-datetime.fromisoformat(begin)).total_seconds()
        assert duration>0
        if key=='villager':
            assert abs(duration-r['villagerHall128x80Ms']/1000)<0.025
        item=extract("ProfileWindowAllocations",prefix,begin,end)
        entries.append(item)
        if key=="hotspot":entries.append(extract("ProfileProbeReceipt",prefix,begin,end))
        value=read_json(p/item["file"])
        print(p.name,key,[(k.split(" ->")[0],d["total"]) for k,d in value["watchedAllocationStacks"].items()])
    once(p/"jfr-window-evidence.json",dict(scope="Not a speed comparison. JFR weights are samples, never retained bytes or exact counts.",
         manifestSha256=digest(p/'manifest.json'),reportSha256=digest(p/'report.json'),profileSha256=fp,windows=entries))

def main():
    if not __debug__:raise RuntimeError("Assertions required")
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("batch",type=Path)
    batch=parser.parse_args().batch.resolve(strict=True)
    assert batch.parent==RUNS and re.fullmatch(r"[0-9]{8}T[0-9]{6}Z-[0-9a-f]{8}",batch.name)
    meta=read_json(batch/"summary.json")
    assert meta["kind"]=="probe-only" and meta["completed"] and all(meta["invariantChecks"].values())
    cases=sorted(p for p in batch.glob("r*-*") if p.is_dir() and p.resolve()==p)
    assert cases and len(cases)==sum(v["count"] for v in meta["results"].values())
    java=Path(shutil.which('java')).resolve(strict=True)
    lock=RUNS/'exclusive.lock'
    with lock.open("x",encoding="ascii") as f:f.write(str(os.getpid()))
    try:
        for p in cases:inspect_case(p,java)
    finally:
        if lock.resolve()==lock and lock.read_text(encoding="ascii")==str(os.getpid()):
            lock.unlink()

if __name__=="__main__":main()
