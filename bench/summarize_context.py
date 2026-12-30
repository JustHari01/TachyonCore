"""Retain every observed pair and label comparability risk separately. Never infer a global winner."""
from pathlib import Path
import datetime as dt
import argparse, json, math, re, subprocess, sys
from audit_frontier import RUNS,sha,once

# Descriptive sensitivity flags. Selected before the new 3-experiment runs; retrospective for
# earlier runs, not a statistical test, not a reason to remove any observed slow or fast sample.
EXTERNAL_HIGH=.10
EXTERNAL_GAP=.035
MIN_COVERAGE=.90
def environment(before,after):
    a,b=before["estimatedOutsideCpuShare"],after["estimatedOutsideCpuShare"]
    tags=[]
    if not (0<=a<=1 and 0<=b<=1):tags.append("outside-load estimate out of range")
    if max(a,b)>EXTERNAL_HIGH:tags.append("high outside-load estimate")
    if abs(a-b)>EXTERNAL_GAP:tags.append("outside-load estimates differ")
    if any(t["intervalSamples"]<3 or t["sampleIntervalSeconds"]*1000<MIN_COVERAGE*t["uptimeMs"]
           for t in (before,after)):tags.append("partial resource coverage")
    return dict(outsideFractions=[a,b],sampledSeconds=[before["sampleIntervalSeconds"],after["sampleIntervalSeconds"]],flags=tags)

def tail(raw):
    assert raw and all(type(n) is int and n>0 for n in raw)
    values=sorted(raw)
    n=len(values)
    def above(budget):return sum(v>budget for v in raw)
    thresholds={"25":above(25_000_000),"40":above(40_000_000),"50":above(50_000_000)}
    maximum=max(values)
    longest=0
    current=0
    for t in raw:
        current=current+1 if t>50_000_000 else 0
        longest=max(longest,current)
    return dict(n=n,aboveMs=thresholds,longestAdjacentOver50=longest,maxNs=maximum,firstMaxIndex=raw.index(maximum),
                excessNsOver50=sum(max(v-50_000_000,0) for v in raw),
                worst20TickMeanMs=max(sum(raw[i:i+20]) for i in range(n-19))/20_000_000 if n>=20 else None,
                upperQuantileNs={str(k):values[min(n-1,math.floor(k/100*n))] for k in (50,95,99)})

def read(path):return json.loads(path.read_text(encoding="utf-8"))
def write_text_once(path,text):
    assert path.resolve()==path
    if path.exists():assert path.read_text(encoding="utf-8")==text
    else:
        with path.open("x",encoding="utf-8",newline="\n") as f:f.write(text)

def replay_pair(doc,left,right):
    # The canonical reducer refuses an existing result if *any* pair value changed.
    # Never create missing analyses here or trust direction labels without replay.
    assert doc.is_file() and doc.resolve(strict=True)==doc
    fp=sha(doc)
    script=RUNS.parent/"describe_pairs.py"
    process=subprocess.run([sys.executable,"-B",str(script),str(doc.parent),"--before",left,"--after",right],
        cwd=RUNS.parent,capture_output=True,timeout=60,creationflags=getattr(subprocess,"CREATE_NO_WINDOW",0))
    if process.returncode:raise ValueError("Pair did not replay: "+process.stderr[:500].decode(errors="replace"))
    assert sha(doc)==fp and json.loads(process.stdout)==read(doc)
    return fp

def analyze(batch,left,right):
    assert batch.parent==RUNS and batch.resolve()==batch and re.fullmatch("[0-9]{8}T[0-9]{6}Z-[0-9a-f]{8}",batch.name)
    assert left!=right and all(re.fullmatch("[a-zA-Z0-9][a-zA-Z0-9_-]*",k) for k in (left,right))
    doc=batch/f"paired-{left}-to-{right}.json"
    original_digest=replay_pair(doc,left,right)
    evidence=read(doc)
    summary=read(batch/"summary.json")
    assert evidence["loader"]=="neoforge" and evidence["scenario"]=="hotspot"
    assert (evidence["before"],evidence["after"])==(left,right)
    assert summary["kind"]=="timing" and summary["completed"] and summary["rawRequested"]
    assert evidence["summarySha256"]==sha(batch/"summary.json")
    assert evidence["invariants"]==summary["invariantChecks"] and all(evidence["invariants"].values())
    assert evidence["nativeGameplayPolicy"]=="native-order-v1"
    rows=[]
    previousEnd=None
    for ix in range(evidence["pairedRounds"]):
        parties={}
        for label in (left,right):
            case=batch/f"r{ix+1:02d}-{label}"
            assert case.resolve()==case
            manifest=read(case/"manifest.json")
            replay=read(case/"independent-replay.json")
            r=read(case/"report.json")
            assert manifest["label"]==label and manifest["mods"]==evidence["variants"][label][0]
            assert replay["run"]==case.name and all(sha(case/f)==v for f,v in replay["hashes"].items())
            assert manifest["state"]=="passed" and manifest["exitCode"]==0 and not manifest["instrumentedProfile"]
            assert not manifest["diagnosticDispatchCanary"] and not manifest["diagnosticInteractions"]
            resources=manifest["hotspotResources"]
            assert resources==replay["hotspotResources"]==evidence["hostLoadSamples"][ix][label]
            trace=tail(r["hotspotTickNanos"])
            stall=evidence["matchedHotspotStallsOver50ms"][ix]["variants"][label]
            assert trace["n"]==summary["samplesRequested"]==stall["nTicks"]
            assert trace["aboveMs"]["50"]==stall["countOver50ms"] and abs(stall["maxMs"]-trace["maxNs"]/1e6)<.001
            for k,v in trace["upperQuantileNs"].items():
                assert abs(v/1e6-r["hotspot100pP"+k+"Mspt"])<=.000501
            parties[label]=dict(case=case.name,recordedStart=manifest["startedAt"],wholeRunSeconds=manifest["elapsedSecondsWholeRun"],
                replaySha256=sha(case/"independent-replay.json"),reportSha256=sha(case/"report.json"),
                tail=trace,payload=[r["codecInputPayloadSha256"],r["codecTotalInputBytes"]],resources=resources)
        order=sorted([left,right],key=lambda k:parties[k]["recordedStart"])
        for name in order:
            row=parties[name]
            start=dt.datetime.fromisoformat(row["recordedStart"])
            assert previousEnd is None or (start-previousEnd).total_seconds()>=-.010
            previousEnd=start+dt.timedelta(seconds=row["wholeRunSeconds"])
        checks=environment(parties[left]["resources"],parties[right]["resources"])
        rows.append(dict(round=ix+1,order=order,parties=parties,context=checks))
    assert len(rows)>=2 and all(a["order"]==b["order"][::-1] for a,b in zip(rows,rows[1:]))
    matched=len({tuple(x["payload"]) for row in rows for x in row["parties"].values()})==1
    cautions=any(row["context"]["flags"] for row in rows)
    def interpretation(metric):
        if not metric.get("pairs"):return "not measured"
        if metric["metric"]=="Observed TPS":return "pacing, not throughput"
        if metric["metric"]=="Compression and sampled verification" and not matched:return "different inputs; do not rank"
        if cautions:return "load sensitivity; keep raw"
        return {"same directional improvement":"lower in every pair","same directional regression":"higher in every pair",
            "mixed/tied":"mixed or tied"}.get(metric["directionObserved"],"see raw")
    result=dict(nonRanking=True,left=left,right=right,batch=batch.name,documentSha256=sha(doc),
         controller=evidence["variants"][right][0][0],sameCompressionInput=matched,contextCautions=cautions,
         screen=dict(outsideHigh=EXTERNAL_HIGH,outsideGap=EXTERNAL_GAP,minimumIntervalFraction=MIN_COVERAGE),
         observations=rows,metrics=[dict(r,reading=interpretation(r)) for r in evidence["metrics"]])
    assert sha(doc)==original_digest
    stub=f"context-{left}-to-{right}"
    once(batch/(stub+".json"),result)
    table=[f"# {left} vs {right} | {batch.name}", "", "Unscored evidence. Left to right in each pair. Fresh JVMs, not independent players.",
        "All 100 peers are embedded synthetic actors. No authentication, WAN, live village or unbounded workload claim.",
        f"Controller: {result['controller']['file']}, SHA-256 {result['controller']['sha256']}.",
        f"Same compressor input across all compared copies: {matched}. Distinct from game or wire throughput.",
        "Est. outside CPU >10%, gap >3.5 percentage points or <90% interval coverage flags environmental risk. No row removed.",
        "Whole-process and window metrics are distinct. Maxima sampled every ~250 ms can miss peaks.",
        "Raw percentile index: floor(n*p/100), 0-based. 50 ms budget counted strictly above, not equal.",
        "No statistical certainty, composite score, placement, causal latency attribution or release inference.", "",
        "| Round | Run order | Est. other CPU, L/R | Max tick ms, L/R | Over 50 ms, L/R | Context |",
        "|---|---|---|---|---|---|"]
    for row in rows:
        x,y=[row["parties"][k]["tail"] for k in (left,right)]
        fractions=" / ".join(f"{v*100:.2f}%" for v in row["context"]["outsideFractions"])
        flags="; ".join(row["context"]["flags"]) or "no screen flag"
        table.append(f"| {row['round']} | {' then '.join(row['order'])} | {fractions} | {x['maxNs']/1e6:.4f} / {y['maxNs']/1e6:.4f} | {x['aboveMs']['50']} / {y['aboveMs']['50']} | {flags} |")
    table+=["","| Metric | Unit | Raw observations: left / right | Interpretation |", "|---|---|---|---|"]
    for m in result["metrics"]:
        pairs="; ".join(f"{x} / {y}" for x,y in m.get("pairs",[])) or "n/a"
        table.append(f"| {m['metric']} | {m['unit']} | {pairs} | {m['reading']} |")
    table+=["",evidence["timingCaveat"],"",f"Source: {doc.name}, SHA-256 {sha(doc)}.",""]
    write_text_once(batch/(stub+".md"),"\n".join(table))
    print(batch.name,left,right,"sensitivity",cautions,"matched source",matched)

def main():
    if not __debug__:raise RuntimeError("Assertions required")
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("batch",type=Path)
    parser.add_argument("before",nargs="+")
    parser.add_argument("--after",default="candidate")
    opts=parser.parse_args()
    for k in opts.before:analyze(opts.batch.resolve(strict=True),k,opts.after)

if __name__=="__main__":main()
