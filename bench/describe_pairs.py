#!/usr/bin/env python3
"""Describe paired NeoForge/Fabric test results by metric. No weighted score or winner."""
from pathlib import Path
from statistics import median
from run import digest, validate_protected_hotspot
from audit_persistent import TEMPLATE,ACCEPTED
from run import resource_receipt,gameplay_proof
import argparse
import json
import re

ap=argparse.ArgumentParser(description=__doc__)
ap.add_argument("batch",type=Path)
ap.add_argument("--before",default="nochange")
ap.add_argument("--after",default="candidate")
args=ap.parse_args()
if args.before==args.after or not all(re.fullmatch("[A-Za-z0-9][A-Za-z0-9_-]*",s) for s in (args.before,args.after)):
    raise SystemExit("Expected two distinct, path-free variant names")
batch=args.batch.resolve(strict=True)
exclusions=Path(__file__).with_name("pre-neoforge-dispatch-exclusions.json")
if batch.name in json.loads(exclusions.read_text(encoding="utf-8"))["batches"]:
    raise SystemExit("Historic NeoForge batch excluded: invalid loader dispatch equivalence. Keep only for diagnostics.")
if (batch/"adjudication.json").exists():
    adjudication=json.loads((batch/"adjudication.json").read_text(encoding="utf-8"))
    if adjudication["result"]=="FAILED":
        raise SystemExit("Batch workload failed adjudication; no timing interpretation")
summary=json.loads((batch/"summary.json").read_text(encoding="utf-8"))
if summary.get("kind")!="timing":
    raise SystemExit("Profiler or diagnostic evidence is not a scoring run")
if not summary.get("completed") or not summary.get("invariantChecks") or not all(v is True for v in summary["invariantChecks"].values()):
    raise SystemExit("Require a completed batch with matching integrity checks")
parts={}
protected=(summary["loader"],summary["scenario"])==("neoforge","hotspot")
baseline=None
variant_pins={}
if protected and not all(summary["invariantChecks"].get(k) is True for k in
    ("recipeHash64","explosionBlocksHash64","hubBlockBiomeFingerprint64","fullPlayerDoTicks","playerPushPasses",
     "playerContacts","playerContactSequence64","playerVelocityQuantized64","flowControlChunks")):
    raise SystemExit("Require fully ticked v3 peers and active collision/flow proofs")
for p in batch.iterdir():
    m=re.fullmatch(r"r(\d+)-(.+)",p.name)
    if p.is_dir() and m and m[2] in (args.before,args.after):
        rec=json.loads((p/"manifest.json").read_text(encoding="utf-8"))
        if (rec["state"]!="passed" or rec["label"]!=m[2] or rec.get("reportSha256")!=digest(p/"report.json")
                or rec["loader"]!=summary["loader"] or rec["scenario"]!=summary["scenario"]
                or rec.get("diagnosticDispatchCanary") or rec["instrumentedProfile"] or rec["exitCode"]!=0
                or (p/"adjudication.json").exists()):
            raise SystemExit(f"Not a scored run: {p.name}")
        r=json.loads((p/"report.json").read_text(encoding="utf-8"))
        if r.get("label",rec["label"])!=rec["label"] or r.get("observerOnly",rec["mode"]=="observer")!=(rec["mode"]=="observer"):
            raise SystemExit("Run labels/modes disagree")
        if protected:
            validate_protected_hotspot(r)
            if (rec["closedSharedWorldTemplateSha256"]!=TEMPLATE or rec["unchangedPreExistingEulaSha256"]!=ACCEPTED
                or rec["requestedWorldgenTreatment"]!="vanilla" or r["forceVanillaWorldgen"] is not True
                or rec["gameVersion"]!="1.21.1" or rec["launcher"]["neoForgeVersion"]!="21.1.227"
                or rec["properties"]["level-seed"]!=summary["seed"] or rec["properties"]["max-players"]!=100
                or rec["verifiedLoadedModIds"]!=rec["expectedLoadedModIds"] or "tachyoncore" not in rec["verifiedLoadedModIds"]
                or r["hotspotWarmupTicks"]!=summary["warmupRequested"] or r["hotspotMeasureTicks"]!=summary["samplesRequested"]
                or not r.get("zlibIntegrityVerified") or r.get("zlibPayloadsComparedByteForByte")!=20):
                raise SystemExit(f"Missing protected baseline evidence: {p.name}")
            evidence=json.loads((p/"independent-replay.json").read_text(encoding="utf-8"))
            if (evidence["run"]!=p.name or
                {"manifest.json","report.json","stdout.log","stderr.log","process-samples.json","gc.log"}!=set(evidence["hashes"])
                or any(digest(p/f)!=v for f,v in evidence["hashes"].items())
                or len(evidence["savedPlayers"])!=100 or evidence["connectionTicks"]!=r["fullPlayerDoTicks"]):
                raise SystemExit(f"Unreplayed or changed logs: {p.name}")
            if "hotspotResources" in rec or "hotspotResourcesStart" in r:
                gameplay_proof(r,(p/"stdout.log").read_text(encoding="utf-8",errors="replace"),False)
                actual=resource_receipt(r,json.loads((p/"process-samples.json").read_text(encoding="utf-8")))
                if (actual!=rec["hotspotResources"] or actual!=evidence["hotspotResources"] or
                    rec.get("diagnosticInteractions") or evidence.get("gameplayPolicy")!=r["gameplayPolicy"] or
                    actual["intervalSamples"]<25 or rec["deflateMemoRequested"]!=r["deflateMemoEnabled"]
                    or rec["partitionMemoRequested"]!=r["partitionMemoEnabled"]):
                    raise SystemExit(f"Changed gameplay, treatment or resource windows: {p.name}")
                for key,val in actual.items():
                    rec["atWindow."+key]=val
            elif batch.name!="20261217T052909Z-eba7c95a":
                raise SystemExit("Only the archived same-build deflate A/B is eligible under historical rules")
            # Keep order/config and the exact observer/harness build fixed. Variants may add only
            # declared treatments. No differing runtime, seed, heap, window or fixed inputs.
            flags=[f for f in rec["command"] if not f.startswith(("-Dtachyon.mmo.report=", "-Dtachyon.mmo.label=",
                    "-Dtachyon.benchmarkObserverOnly=", "-Dtachyon.partitionMemo=", "-Dtachyon.chunkDeflateMemo=",
                    "-Dtachyon.chunkThreadGate=", "-Dtachyon.secondaryPoi=", "-Dtachyon.lazyHybrid=",
                    "-Dtachyon.orderedSlots=", "-Dtachyon.moveCoords=", "-Dtachyon.gateIteration="))]
            common=[flags,rec["launcher"],rec["properties"],rec["runtime"],rec["actualRuntimeSha256"],rec["mods"][0],
                    {k:r[k] for k in summary["invariantChecks"]}]
            pins=[rec["mods"],rec["mode"],rec.get("partitionMemoRequested"),rec.get("deflateMemoRequested")]
            if "workerBranchRequested" in r or "secondaryPoiRequested" in r:
                requested=[r["workerBranchRequested"],r["secondaryPoiRequested"]]
                if any(requested) and (rec["mode"]!="active" or len(rec["mods"])!=1):
                    raise SystemExit("Standalone opt-ins require an active candidate without other mods")
                for name,want in zip(("chunkThreadGate","secondaryPoi"),requested):
                    specified=[f for f in rec["command"] if f.startswith("-Dtachyon."+name+"=")]
                    if type(want)!=bool or specified!=(["-Dtachyon."+name+"=true"] if want else []):
                        raise SystemExit("Worker/POI treatment differs from raw flags")
                pins.extend(requested)
            elif any(v.startswith(("-Dtachyon.chunkThreadGate=","-Dtachyon.secondaryPoi=")) for v in rec["command"]):
                raise SystemExit("Unreported worker/POI treatment")
            if "lazyHybridRequested" in r or any(f.startswith("-Dtachyon.lazyHybrid=") for f in rec["command"]):
                from run import verify_hybrid
                hybrid=verify_hybrid(r,(p/"stdout.log").read_text(encoding="utf-8",errors="replace"),rec["command"],rec["mode"])
                if not hybrid or hybrid!=rec.get("startupHybridProof") or hybrid!=evidence.get("startupHybridProof"):
                    raise SystemExit("Mismatched startup and hybrid-dispatch proof")
                pins.append(hybrid["lazy"])
            from run import verify_experiments
            local=verify_experiments(r,(p/"stdout.log").read_text(encoding="utf-8",errors="replace"),rec["command"],False,rec["mode"])
            if local!=rec.get("localProof") or local!=evidence.get("localProof"):
                raise SystemExit("Missing localized treatment proof")
            if local is not None:
                if any(local["requested"].values()) and len(rec["mods"])!=1:
                    raise SystemExit("Local opt-in experiment must be isolated")
                pins.append(local)
            if baseline is None: baseline=common
            if baseline!=common or variant_pins.setdefault(m[2],pins)!=pins:
                raise SystemExit("Changed JARs, fixed inputs, runtime flags or invariants; cannot pair")
        if m[2] in parts.get(int(m[1]),{}):
            raise SystemExit("Duplicate round")
        parts.setdefault(int(m[1]),{})[m[2]]=(rec,r)
if not parts or any(set(value)!={args.before,args.after} for value in parts.values()):
    raise SystemExit("Every round must contain both variants")
if any(summary["results"][k]["count"]!=len(parts) for k in (args.before,args.after)):
    raise SystemExit("One or more manifest pairs are missing")
ordered=[parts[k] for k in sorted(parts)]
edges=all("hotspotResources" in row[0] for pair in ordered for row in pair.values())
scales=[
    ("Avg MSPT", "ms","hotspot100pAvgMspt", "r", "lower"),
    ("P50 MSPT", "ms","hotspot100pP50Mspt", "r", "lower"),
    ("P95 MSPT", "ms","hotspot100pP95Mspt", "r", "lower"),
    ("P99 MSPT", "ms","hotspot100pP99Mspt", "r", "lower"),
    ("Observed TPS", "tick/s","hotspotObservedTps", "r", "higher"),
    ("Synthetic post-config admission","ms","login100PlayersTotalMs","r","lower"),
    ("Admission including prefetch","ms","admissionIncludingPrefetchMs","r","lower"),
    ("Embedded hub sends","ms","hubChunkBroadcast8100Ms","r","lower"),
    ("Compression and sampled verification","ms","nettyCompression8100Ms","r","lower"),
    ("Hoppers","ms","hopper256x80Ms","r","lower"),
    ("TNT","ms","explosion16Ms","r","lower"),
    ("Villagers","ms","villagerHall128x80Ms","r","lower"),
    ("Item/XP","ms","itemXpStorm600x40Ms","r","lower"),
    ("Recipe lookups","ms","recipe10000Ms","r","lower"),
    ("Process peak working set incl startup/save (sample)","byte","wholeRunPeakWorkingSetSampleBytes","m","lower"),
    ("Whole process CPU user time (sample)","s","wholeRunLastCpuUserSeconds","m","lower"),
    ("Whole process CPU kernel time (sample)","s","wholeRunLastCpuKernelSeconds","m","lower"),
    ("Whole process GC pause count","count","wholeRunGcPauseCount","m","lower"),
    ("Whole process GC pause sum","ms","wholeRunGcPauseTotalMs","m","lower"),
    ("Whole process GC pause max","ms","wholeRunGcPauseMaxMs","m","lower"),
    ("World setup-to-ready reported","s","worldPreparationSecondsReported","m","lower"),
    ("Whole process wall time","s","elapsedSecondsWholeRun","m","lower"),
    ("Chunk burst","chunk/s","burstPreGenCps","r","higher"),
    ("Chunk stream","chunk/s","gameplay32Under1000EntitiesCps","r","higher"),
]
if edges:
    scales.extend([
        ("Hotspot JVM process CPU at edges","ns","atWindow.processCpuNs","m","lower"),
        ("Hotspot game-thread CPU at edges","ns","atWindow.gameThreadCpuNs","m","lower"),
        ("Hotspot game-thread allocation at edges","byte","atWindow.allocatedMainBytes","m","lower"),
        ("Hotspot collections at edges","count","atWindow.gcs","m","lower"),
        ("Hotspot collector time at edges","ms","atWindow.gcMillis","m","lower"),
        ("Hotspot heap used at end; not retained","byte","atWindow.endHeapBytes","m","lower"),
        ("Hotspot NIO direct pool at end","byte","atWindow.endNioDirectBytes","m","lower"),
        ("Hotspot maximum sampled working set","byte","atWindow.peakObservedWorkingSetBytes","m","lower"),
        ("Hotspot maximum sampled private bytes","byte","atWindow.peakObservedPrivateBytes","m","lower"),
    ])
def stall_summary(record):
    nanos=record.get("hotspotTickNanos")
    if not nanos:
        return None
    over=[v-50_000_000 for v in nanos if v>50_000_000]
    n=len(nanos)
    return {"nTicks":n,"countOver50ms":len(over),"excessMsAbove50Total":sum(over)/1e6,
            "countOver50Per1000":len(over)*1000/n,"excessMsAbove50Per1000":sum(over)/1e6*1000/n,
            "maxMs":max(nanos)/1e6}

stall_sets=[]
if summary["scenario"]=="hotspot":
    warmups=set()
    measured_ticks=set()
    for index,pair in zip(sorted(parts),ordered):
        item={}
        for label in (args.before,args.after):
            r=pair[label][1]
            warmups.add(r.get("hotspotWarmupTicks"))
            measured_ticks.add(r.get("hotspotMeasureTicks"))
            item[label]=stall_summary(r)
        stall_sets.append({"round":index,"variants":item})
    if len(warmups)!=1 or len(measured_ticks)!=1 or None in (next(iter(warmups)),next(iter(measured_ticks))):
        stall_sets={"status":"not comparable","reason":"Raw windows missing or different warmups/sample counts"}
out=[]
for label,unit,key,scope,better in scales:
    idx=0 if scope=="m" else 1
    vals=[[pair[x][idx].get(key) for x in (args.before,args.after)] for pair in ordered]
    if any(None in pair for pair in vals):
        out.append({"metric":label,"unit":unit,"status":"NOT MEASURED"})
        continue
    before=[v[0] for v in vals]; after=[v[1] for v in vals]
    delta=[round(y-x,6) for x,y in vals]
    direction="mixed/tied"
    if all(d<0 for d in delta):
        direction="same directional improvement" if better=="lower" else "same directional regression"
    if all(d>0 for d in delta):
        direction="same directional improvement" if better=="higher" else "same directional regression"
    note=None
    if key=="nettyCompression8100Ms":
        payloads={(r.get("codecInputPayloadSha256"),r.get("codecTotalInputBytes")) for pair in ordered for rec,r in pair.values()}
        if len(payloads)!=1 or not all(re.fullmatch("[0-9a-f]{64}",s or "") and (n or 0)>0 for s,n in payloads):
            out.append({"metric":label,"unit":unit,"status":"INCOMPARABLE","pairs":vals,
                        "note":"Absent or non-identical codec input bytes for this pair; no direction or gain."})
            continue
        note=("Exact codec input payloads matched across variants, including source lengths."
              if len(payloads)==1 else
              "Timing descriptive only: source payload digest absent or unequal across worlds.")
    if key=="hotspotObservedTps":
        note="Around 20 ± scheduler jitter is not evidence of client experience or faster game speed."
    if key=="elapsedSecondsWholeRun":
        note="Includes setup/workload/save, not isolated startup-to-ready."
    out.append({"metric":label,"unit":unit,"status":"INCONCLUSIVE","pairs":vals,
                "beforeMedian":median(before),"afterMedian":median(after),"pairedDeltas":delta,
                "directionObserved":direction,"note":note})
result={"loader":summary["loader"],"scenario":summary["scenario"],"pairedRounds":len(ordered),
        "before":args.before,"after":args.after,"summarySha256":digest(batch/"summary.json"),
        "variants":variant_pins,
        "invariants":summary.get("invariantChecks",{}),
        "matchedHotspotStallsOver50ms":stall_sets,
        "workloadsMissing":["real socket/TCP/auth","cold save/reload","long soak","cross-loader","all pinned competitors",
                            "complex redstone (beyond hopper, TNT)"],"metrics":out}
destination=batch/f"paired-{args.before}-to-{args.after}.json"
if edges:
    result["nativeGameplayPolicy"]="native-order-v1"
    result["timingCaveat"]=("Synthetic window wall UTC, process resource observations near boundaries, 250ms sampled maxima. "
        "End heap may drop after GC and is not retained memory. No true peak, CPU causality or statistical superiority inferred. "
        "TNT entries time only proposed explosion positions; actual fuse and event proof is a separate unscored run. "
        "Villagers/items are direct tickNonPassenger exercises with fixed level clock, not live server tick trains.")
    result["hostLoadSamples"]=[{label:pair[label][0]["hotspotResources"] for label in (args.before,args.after)}
                                 for pair in ordered]
if destination.exists():
    if json.loads(destination.read_text(encoding="utf-8"))!=result:
        raise SystemExit("Different evidence already retained; refusing overwrite")
else:
    with destination.open("x",encoding="utf-8") as f: f.write(json.dumps(result,indent=2)+"\n")
print(json.dumps(result,indent=2))

