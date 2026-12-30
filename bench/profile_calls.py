"""Read-only JFR gameplay call trees; compare raw event weights to the independent, bounded window extractor."""
from pathlib import Path
import argparse,json,subprocess,re,shutil,os
from audit_frontier import once,sha,RUNS

def extract(trial):
    read=lambda p:json.loads(p.read_text(encoding="utf-8"))
    manifest,report,receipt=[read(trial/n) for n in ("manifest.json","report.json","jfr-window-evidence.json")]
    assert receipt["manifestSha256"]==sha(trial/"manifest.json") and receipt["reportSha256"]==sha(trial/"report.json")
    assert manifest["state"]=="passed" and manifest["instrumentedProfile"] and manifest["exitCode"]==0
    assert manifest["scenario"]=="hotspot" and manifest["loader"]=="neoforge" and manifest["gameVersion"]=="1.21.1"
    assert all(row["sha256"]==sha(trial/row["file"]) for row in receipt["windows"])
    windows=[report[name+k] for name in ("hotspot","villager") for k in ("WindowStartUtc","WindowEndUtc")]
    jfr=trial/"profile.jfr"
    assert jfr.resolve(strict=True)==jfr and sha(jfr)==receipt["profileSha256"]
    java=Path(shutil.which("java")).resolve(strict=True)
    assert manifest["runtime"]["javaExeSha256"]==sha(java)
    reader=RUNS.parent/"ProbeStackReceipts.java"
    env={k:v for k,v in os.environ.items() if k not in ("JAVA_TOOL_OPTIONS","_JAVA_OPTIONS","JDK_JAVA_OPTIONS","CLASSPATH")}
    out=subprocess.run([java,reader,jfr,receipt["profileSha256"],*windows],capture_output=True,timeout=85,cwd=RUNS.parent,env=env,
        creationflags=getattr(subprocess,"CREATE_NO_WINDOW",0))
    if out.returncode or out.stderr:raise ValueError(out.stderr[:600])
    rows=[]
    for item in out.stdout.decode("utf-8").splitlines():
        count,weight,stage,kind,thread,typ,trace=item.split("\t")
        assert int(count)>0 and int(weight)>=0 and stage in ("hotspot","villager")
        rows.append(dict(stage=stage,kind=kind,thread=thread,allocated=typ,events=int(count),weight=int(weight),
                         trace=trace.split("<") if trace else []))
    for stage,prefix in (("hotspot",""),("villager","C3-")):
        sample=read(trial/(prefix+"ProfileWindowAllocations.json"))
        values=[r for r in rows if r["stage"]==stage and r["kind"]=="jdk.ObjectAllocationSample"]
        target=sample["allocationSamples"]["total"]
        assert target==dict(sampleEvents=sum(v["events"] for v in values),sampleWeightBytes=sum(v["weight"] for v in values))
        print(trial.name,stage,"matched event sample/weight",target)
    once(trial/"diagnostic-call-trees.json",dict(scope="Top ten non-JDK frames per path. Sample weights only, not actual allocation sizes or CPU time.",
         profileSha256=sha(jfr),readerSha256=sha(reader),wrapperSha256=sha(Path(__file__)),windows=windows,observations=rows))

def main():
    if not __debug__:raise RuntimeError("Require assertions")
    ap=argparse.ArgumentParser(description=__doc__)
    ap.add_argument("batch",type=Path)
    batch=ap.parse_args().batch.resolve(strict=True)
    assert batch.parent==RUNS and re.fullmatch("[0-9]{8}T[0-9]{6}Z-[0-9a-f]{8}",batch.name)
    summary=json.loads((batch/"summary.json").read_text(encoding="utf-8"))
    assert summary["completed"] and summary["kind"]=="probe-only" and all(summary["invariantChecks"].values())
    cases=sorted(p for p in batch.glob("r*-*") if p.is_dir() and p.resolve()==p)
    assert len(cases)==sum(v["count"] for v in summary["results"].values())
    lock=RUNS/"exclusive.lock"
    with lock.open("x",encoding="ascii") as f:f.write(str(os.getpid()))
    try:
        for trial in cases:extract(trial)
    finally:
        lock.unlink()

if __name__=="__main__":main()
