"""Read only reconciled per-window JFR samples and direct counters. No server or JVM launches."""
from collections import Counter
from pathlib import Path
import argparse,json,re
from audit_frontier import once,sha,RUNS

WATCHED={
    "slot":"net.minecraft.world.entity.player.Inventory.getItem",
    "move":"net.minecraft.world.phys.shapes.VoxelShape.move",
    "cube":"net.minecraft.world.phys.shapes.CubeVoxelShape.getCoords",
    "gate":"net.minecraft.world.entity.ai.behavior.GateBehavior.tickOrStop",
    "stop":"net.minecraft.world.entity.ai.behavior.GateBehavior.doStop",
    "shuffle":"net.minecraft.world.entity.ai.behavior.ShufflingList.stream",
}
def group(rows):
    # A sampled caller chain can intentionally belong to more than one path.
    allocation=[r for r in rows if r["kind"]=="jdk.ObjectAllocationSample"]
    def totals(values):
        return dict(sampleEvents=sum(r["events"] for r in values),sampleWeightBytes=sum(r["weight"] for r in values))
    def frame_set(row):return {s.split(":")[0] for s in row["trace"]}
    paths={}
    for name,method in WATCHED.items():
        entries=[r for r in allocation if method in frame_set(r)]
        by_type=Counter()
        for r in entries:by_type[r["allocated"]]+=r["weight"]
        paths[name]=dict(inclusive=totals(entries),
                         innermostNamedApplication=totals([r for r in entries if r["trace"][0].split(":")[0]==method]),
                         allocatedTypesByWeight=dict(sorted(by_type.items())))
    def counts(kind):
        return dict(sorted(Counter({t:sum(r["events"] for r in rows if r["thread"]==t and r["kind"]==kind)
                     for t in ("owner","other","tachyon","unknown")}).items()))
    return dict(paths=paths,total=totals(allocation),owner=totals([r for r in allocation if r["thread"]=="owner"]),
        executionSamples=counts("jdk.ExecutionSample"),nativeMethodSamples=counts("jdk.NativeMethodSample"))

def read(f):
    assert f.resolve(strict=True)==f
    return json.loads(f.read_text(encoding="utf-8"))

def extract(trial):
    m,r,x,window,tree=[read(trial/n) for n in ("manifest.json","report.json","independent-replay.json",
                                                "jfr-window-evidence.json","diagnostic-call-trees.json")]
    assert m["state"]=="passed" and m["instrumentedProfile"] and m["exitCode"]==0
    assert m["loader"]=="neoforge" and m["scenario"]=="hotspot" and m["gameVersion"]=="1.21.1"
    assert m["hotspotResources"]==x["hotspotResources"] and x["run"]==trial.name
    assert window["manifestSha256"]==sha(trial/"manifest.json") and window["reportSha256"]==sha(trial/"report.json")
    assert all(sha(trial/row["file"])==row["sha256"] for row in window["windows"])
    assert all(sha(trial/n)==v for n,v in x["hashes"].items())
    assert tree["profileSha256"]==window["profileSha256"]==sha(trial/"profile.jfr")
    assert [r[name+k] for name in ("hotspot","villager") for k in ("WindowStartUtc","WindowEndUtc")]==tree["windows"]
    stages={}
    for key,prefix in (("hotspot",""),("villager","C3-")):
        stats=group([v for v in tree["observations"] if v["stage"]==key])
        assert stats["total"]==read(trial/(prefix+"ProfileWindowAllocations.json"))["allocationSamples"]["total"]
        stages[key]=stats
    return dict(profileSha256=window["profileSha256"],callTreeSha256=sha(trial/"diagnostic-call-trees.json"),
                replaySha256=sha(trial/"independent-replay.json"),markersUtc=tree["windows"],diagnostics=stages,
                hotspotCounters=m["hotspotResources"],mods=m["mods"],mode=m["mode"],
                options=[a for a in m["command"] if a.startswith("-Dtachyon.")])

def main():
    if not __debug__:raise ValueError("Require assertions")
    ap=argparse.ArgumentParser(description=__doc__)
    ap.add_argument("batch",type=Path)
    batch=ap.parse_args().batch.resolve(strict=True)
    assert batch.parent==RUNS and re.fullmatch("[0-9]{8}T[0-9]{6}Z-[0-9a-f]{8}",batch.name)
    summary=read(batch/"summary.json")
    assert summary["kind"]=="probe-only" and summary["completed"] and all(summary["invariantChecks"].values())
    runs={p.name:extract(p) for p in sorted(batch.glob("r*-*")) if p.is_dir() and p.resolve()==p}
    assert runs and len(runs)==sum(v["count"] for v in summary["results"].values())
    once(batch/"profile-paths.json",dict(runs=runs,watched=WATCHED,summarySha256=sha(batch/"summary.json"),
        scope="Diagnostic only. Inclusive paths may overlap. No sample does not prove no allocation. JFR weights are not actual byte counts, native samples are not CPU time. Direct counters cover only the 100-player window, not the villager component."))
    for name,case in runs.items():
        print(name,"game-thread direct allocation bytes",case["hotspotCounters"]["allocatedMainBytes"])
        for stage,stats in case["diagnostics"].items():
            print(stage,{k:v["inclusive"]["sampleWeightBytes"] for k,v in stats["paths"].items()})
if __name__=="__main__":main()
