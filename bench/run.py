#!/usr/bin/env python3
"""Sequential, pinned Fabric benchmark runner. No writes outside bench/runs and bench/cache."""
from __future__ import annotations
import argparse
import ctypes
from ctypes import wintypes
from datetime import datetime, timezone
import hashlib
import json
import math
import os
from pathlib import Path
import platform
import re
import shutil
import statistics
import subprocess
import sys
import time
import tomllib
from urllib.request import urlopen
import uuid
import zipfile

BENCH = Path(__file__).resolve().parent
CACHE, RUNS = BENCH / "cache", BENCH / "runs"
VERSION, LOADER, INSTALLER = "1.21.1", "0.20.1", "1.1.2"
NEOFORGE_VERSION = "21.1.227"
SEED = 20261216999
FABRIC_NAME = f"fabric-server-mc.{VERSION}-loader.{LOADER}-launcher.{INSTALLER}.jar"
FABRIC_URL = f"https://meta.fabricmc.net/v2/versions/loader/{VERSION}/{LOADER}/{INSTALLER}/server/jar"
PROPS = {
    "server-ip": "127.0.0.1", "server-port": 0, "online-mode": "false",
    "level-seed": SEED, "view-distance": 4, "simulation-distance": 4,
    "spawn-protection": 0, "max-tick-time": -1, "motd": "Local TachyonCore benchmark",
    "level-name": "generated-world", "enable-rcon": "false", "enable-query": "false"
}
SCENARIOS = {
    "hotspot": ("-Dtachyon.mmo.bench=true", "tachyon.mmo", "TachyonCore-MMOBench"),
    "chunks": ("-Dtachyon.competitor.bench=true", "tachyon.competitor", "TachyonCore"),
    "seed": (None, "tachyon.seedproof", "TachyonCore"),
    "frontier": ("-Dtachyon.frontier.probe=true","tachyon.frontier","TachyonFrontierProbe"),
    "fullqueue": ("-Dtachyon.fullQueue.probe=true","tachyon.fullQueue","TachyonFullQueue"),
}
PINNED_FABRIC_LOG = rf"Loading Minecraft {re.escape(VERSION)} with Fabric Loader {re.escape(LOADER)}(?:\s|$)"
METRIC_FIELDS = (
    "hotspot100pAvgMspt", "hotspot100pP50Mspt", "hotspot100pP95Mspt", "hotspot100pP99Mspt",
    "hotspotObservedTps", "login100PlayersTotalMs", "admissionIncludingPrefetchMs", "hubChunkBroadcast8100Ms",
    "nettyCompression8100Ms", "hopper256x80Ms", "explosion16Ms", "villagerHall128x80Ms",
    "itemXpStorm600x40Ms", "recipe10000Ms", "avgMspt", "p50Mspt", "p95Mspt", "p99Mspt",
    "burstPreGenCps", "gameplay32Under1000EntitiesCps", "settledHeapMb",
)

def digest(path: Path) -> str:
    with path.open("rb") as f:
        h = hashlib.sha256()
        for block in iter(lambda: f.read(1 << 20), b""):
            h.update(block)
    return h.hexdigest()

def artifact(path: Path) -> dict:
    return {"file": path.name, "bytes": path.stat().st_size, "sha256": digest(path)}

def dump(path: Path, data) -> None:
    path.write_text(json.dumps(data, ensure_ascii=False, indent=2, allow_nan=False)+"\n", encoding="utf-8")

def prepare():
    """Download version-pinned Fabric launcher from first party; no JVM execution."""
    CACHE.mkdir(parents=True, exist_ok=True)
    target = CACHE / FABRIC_NAME
    if not target.exists():
        temp = target.with_suffix(".jar.download")
        with urlopen(FABRIC_URL, timeout=40) as response, temp.open("xb") as f:
            if not response.geturl().startswith("https://meta.fabricmc.net/"):
                raise RuntimeError("Unexpected launcher redirect")
            shutil.copyfileobj(response, f)
        with zipfile.ZipFile(temp) as z:
            properties = z.read("install.properties").decode()
            if f"fabric-loader-version={LOADER}" not in properties.splitlines() or f"game-version={VERSION}" not in properties.splitlines():
                raise RuntimeError("Launcher versions do not match")
        temp.rename(target)
    dump(CACHE / "fabric-launcher.json", {"url": FABRIC_URL, **artifact(target)})
    print(artifact(target), flush=True)

class WinMemory(ctypes.Structure):
    _fields_ = [("cb", wintypes.DWORD), ("faults", wintypes.DWORD)] + [
        (n, ctypes.c_size_t) for n in (
            "peakRss", "rss", "quotaPeakPaged", "quotaPaged", "quotaPeakNonPaged",
            "quotaNonPaged", "pagefile", "peakPagefile", "privateBytes"
        )
    ]

class WinPowerThrottling(ctypes.Structure):
    _fields_ = [
        ("Version", wintypes.ULONG),
        ("ControlMask", wintypes.ULONG),
        ("StateMask", wintypes.ULONG),
    ]

def enable_win32_high_qos(proc) -> bool:
    """Opt a spawned child JVM out of Windows 11 background EcoQoS/E-core throttling
    (symmetric across Vanilla, Competitors, and TachyonCore; zero OS power-plan edits)."""
    if os.name != "nt" or proc is None or proc.poll() is not None:
        return False
    try:
        st = WinPowerThrottling(1, 1, 0)
        ok = ctypes.windll.kernel32.SetProcessInformation(
            wintypes.HANDLE(int(proc._handle)), 4, ctypes.byref(st), ctypes.sizeof(st)
        )
        return bool(ok)
    except Exception:
        return False

def win_process_usage(proc):
    if os.name != "nt":
        return {}
    k32 = ctypes.windll.kernel32
    handle = wintypes.HANDLE(int(proc._handle))
    creation, exit_, kernel, user = (wintypes.FILETIME() for _ in range(4))
    out = {}
    if k32.GetProcessTimes(handle, *map(ctypes.byref,(creation,exit_,kernel,user))):
        def sec(f):
            return ((f.dwHighDateTime << 32) | f.dwLowDateTime) * 1e-7
        out.update(cpuUserSeconds=sec(user), cpuKernelSeconds=sec(kernel))
        # Anonymous machine-wide load only; no names, windows or other process details.
        idle=wintypes.FILETIME()
        if k32.GetSystemTimes(*map(ctypes.byref,(idle,kernel,user))):
            out.update(systemIdleSeconds=sec(idle),systemTotalSeconds=sec(kernel)+sec(user))
    mem = WinMemory()
    mem.cb = ctypes.sizeof(mem)
    if ctypes.windll.psapi.GetProcessMemoryInfo(handle, ctypes.byref(mem), mem.cb):
        out.update(peakWorkingSetBytes=mem.peakRss, workingSetBytes=mem.rss, privateBytes=mem.privateBytes)
    return out

def resource_receipt(report,samples):
    """JVM edge counters plus explicitly sampled, in-window Windows statistics."""
    edges=[report[k] for k in ("hotspotResourcesStart","hotspotResourcesEnd")]
    start,end=edges
    cumulative=("uptimeMs","processCpuNs","gameThreadCpuNs","allocatedMainBytes","gcs","gcMillis")
    for s in edges:
        if any(type(s.get(k))!=int or s[k]<-1 for k in (*cumulative,"usedHeapBytes","usedNioDirectBytes")):
            raise ValueError("Invalid harvest of JVM boundary counters")
        if s["usedHeapBytes"]<=0 or s["uptimeMs"]<=0:
            raise ValueError("Missing heap or uptime boundary inputs")
    out={}
    for k in cumulative:
        if start[k]==end[k]==-1:
            out[k]=None
        elif start[k]<0 or end[k]<start[k]:
            raise ValueError("Non-monotone JVM counter "+k)
        else:
            out[k]=end[k]-start[k]
    ns=report["hotspotWindowElapsedNanos"]
    if not ns>0 or abs(ns/1e6-out["uptimeMs"])>100:
        raise ValueError("JVM resource edges did not bracket the tick window")
    lo,hi=(datetime.fromisoformat(report[k]) for k in ("hotspotWindowStartUtc","hotspotWindowEndUtc"))
    if abs((hi-lo).total_seconds()-ns/1e9)>0.2:
        raise ValueError("Non-monotonic host clock: cannot align samples")
    within=[s for s in samples if lo<=datetime.fromisoformat(s["utc"])<=hi]
    out.update(intervalSamples=len(within),
               peakObservedWorkingSetBytes=max((s["workingSetBytes"] for s in within),default=None),
               peakObservedPrivateBytes=max((s["privateBytes"] for s in within),default=None),
               endHeapBytes=end["usedHeapBytes"],endNioDirectBytes=end["usedNioDirectBytes"] if end["usedNioDirectBytes"]>=0 else None)
    if len(within)>1:
        def delta(k):
            return within[-1][k]-within[0][k]
        total=delta("systemTotalSeconds")
        if total<=0 or delta("elapsedSeconds")<=0:
            raise ValueError("No positive-duration in-window process samples")
        cpu=delta("cpuUserSeconds")+delta("cpuKernelSeconds")
        out.update(sampleIntervalSeconds=round(delta("elapsedSeconds"),4),
                   sampledCpuUserSeconds=round(delta("cpuUserSeconds"),5),
                   sampledCpuKernelSeconds=round(delta("cpuKernelSeconds"),5),
                   estimatedOutsideCpuShare=round((total-delta("systemIdleSeconds")-cpu)/total,6))
    return out

def parse_variant(value):
    # label:observer OR label:active followed by one or more JARs separated by semicolons.
    try:
        label, mode, paths = value.split(":", 2)
        if not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9_-]{0,47}",label) or mode not in ("observer","active"):
            raise ValueError(value)
        mods = [Path(s).resolve(strict=True) for s in paths.split(";")]
        if not all(p.is_file() and p.suffix.lower()==".jar" for p in mods) or len({p.name for p in mods}) != len(mods):
            raise ValueError("Use distinct JAR files")
        return label, mode, mods
    except (ValueError, FileNotFoundError) as exc:
        raise argparse.ArgumentTypeError("Expected safe-label:observer|active:mod.jar[;mod2.jar]") from exc

def is_portable_artifact(path):
    return path.is_file() and not path.is_symlink() and zipfile.is_zipfile(path)

BAD_BENCHMARK_LOG = re.compile(
    r"EncoderException|DecoderException|Exception caught in connection|"
    r"TachyonCore-MMOBench\] FATAL|TachyonCore-CompetitorBench\] EXCEPTION|Encountered an unexpected exception|"
    r"crash report has been saved|A single server tick took", re.IGNORECASE)

def reject_broken_workload(log):
    failure = BAD_BENCHMARK_LOG.search(log)
    if failure:
        raise ValueError(f"Benchmark rejected despite report marker: {failure.group()}")

INTERACTION_MARKERS=(
    r"\[TachyonSpatial\] tie=true boundary=true negative=true nan=true predicate=true liveMode=true frozen=true refreshed=true replaced=true restored=true",
    r"\[TachyonRecipes\] overlap=true explicitHint=true empty=true replace=true",
    r"\[TachyonInteractions\] ticks=64 gold=4 copper=10 xp=123 orbs=40 pickup=(\d+) transferred=(\d+) itemMerge=(\d+) xpMerge=(\d+) trace=(0x[0-9A-F]{16})",
    r"\[TachyonHopperCapabilityCanary\] noBlockEntity=true inactiveTransfer=0 sourceBefore=2 sourceAfter=1 hopperReceived=1 cleanup=true",
    r"\[TachyonBlastCanary\] seed=20261217230 tntTicks=1 start=1 detonate=1 knockback=1 proposed=([0-9]+) fixture=2 destroyed=1 retained=1 push=0\.125,0\.25,-0\.375 restored=true",
)

def verify_hybrid(report,log,command,mode):
    v2 = report.get("tachyonConfigPolicy") == "default-on-v2"
    choices=[f for f in command if f.startswith("-Dtachyon.lazyHybrid=")]
    if not choices and "lazyHybridRequested" not in report:
        return None
    lazy=report.get("lazyHybridRequested")
    if type(lazy)!=bool:
        raise ValueError("Mismatch between hybrid policy and configured command")
    if v2:
        expected_lazy = (mode == "active") and ("-Dtachyon.lazyHybrid=false" not in command)
        if lazy is not expected_lazy:
            raise ValueError("Mismatch between default-on-v2 hybrid policy and command")
    else:
        if choices!=(["-Dtachyon.lazyHybrid=true"] if lazy else []):
            raise ValueError("Mismatch between hybrid policy and configured command")
    if lazy and mode!="active":
        raise ValueError("Observer cannot request active treatments")
    calibrated=report.get("hybridCalibrated")
    # This fixture contains no application calls to the standalone hybrid Perlin API.
    work={k:report[k] for k in ("hybridDispatches","hybridGpuSamples","hybridCpuSamples")}
    if any(type(v)!=int or v!=0 for v in work.values()):
        raise ValueError("Work unexpectedly used the hybrid field router; staged startup comparisons no longer comparable")
    if calibrated is not (mode=="active" and not lazy) or log.count("Hybrid=deferred until requested")!=int(lazy):
        raise ValueError("Requested GPU setup policy did not occur")
    return dict(lazy=lazy,calibrated=calibrated,**work)

def verify_experiments(report,log,command,requested,mode):
    v2 = report.get("tachyonConfigPolicy") == "default-on-v2"
    names=("orderedSlots","moveCoords","gateIteration")
    values=report.get("localExperiments")
    flags={k:[s for s in command if s.startswith(f"-Dtachyon.{k}=")] for k in names}
    if values is None and not any(flags.values()):
        return None
    if type(values)!=dict or set(values)!=set(names) or any(type(v)!=bool for v in values.values()):
        raise ValueError("Missing local treatment record")
    if mode!="active" and any(values.values()):
        raise ValueError("Local treatments not permitted for observer")
    if v2:
        if values["gateIteration"]:
            raise ValueError("BL-45 gateIteration regression must stay disabled in default-on-v2")
        for k in ("orderedSlots", "moveCoords"):
            exp = (mode == "active") and (f"-Dtachyon.{k}=false" not in command)
            if values[k] is not exp:
                raise ValueError("Local treatment differs from default-on-v2 policy: " + k)
    else:
        if any(flags[k]!=([f"-Dtachyon.{k}=true"] if values[k] else []) for k in names):
            raise ValueError("Local treatment differs from explicit launch flags")
        if any(values.values()) and "Companions=[No recognized companion mods]" not in log:
            raise ValueError("Expected stand-alone local trial")
    expected={"orderedSlots":("TachyonOrderedSlots",
              "distinct=41 reverse=41 references=164 high=2 negative=throw subclass=native fast="+str(164 if values["orderedSlots"] else 0))}
    share=values["moveCoords"]
    coords=dict(flag=share,observer=mode=="observer",sharingObserved=share,eligiblePairs=44,
                supportedSharedPairs=44 if share else 0,supportedFreshPairs=0 if share else 44,
                unsupportedFreshPairs=16,arrayDelegatePairs=12,chainAxes=72,publicFreshAxes=15,
                rawCoordinateChecks=1224,emptyMoves=4,collisionChecks=8,parts=[1,2,4,8])
    expected["moveCoords"]=("TachyonMoveCoords",json.dumps(coords,separators=(",",":")))
    if not v2:
        gate=values["gateIteration"]
        expected["gateIteration"]=("TachyonGateIterationCanary",
            "cases=5 statusReads=22 childTicks=4 childStops=1 memoryErased=3 memoryRetained=2 optimized="
            +("4 treatment=true" if gate else "0 treatment=false")
            +" lateActivation=true earlyExit=true reentrantFallback=true customFallback=true detached=true")
    proof={"requested":values,"markers":{}}
    for name,(tag,marker) in expected.items():
        matches=re.findall(r"\["+re.escape(tag)+r"\] ([^\r\n]*)",log)
        if matches!=([marker] if requested else []):
            raise ValueError("Unexpected, missing or incorrect post-window proof: "+name)
        if matches:proof["markers"][name]=marker
    if not v2:
        c3=re.findall(r"\[TachyonGateIterationC3\] ([^\r\n]*)",log)
        if len(c3)!=int(requested):
            raise ValueError("Unexpected number of real C3 diagnostic gates")
        if requested:
            m=re.fullmatch(r"gates=(\d+) runOne=(\d+) total=(\d+) registeredVillagers=(\d+)",c3[0])
            if not m:raise ValueError("Unrecognized C3 gate proof")
            gates,runone,total,actors=map(int,m.groups())
            if (gates+runone!=total or (not gate and (total or actors))
                    or (gate and not 1<=actors<=min(128,total))):
                raise ValueError("C3 stock behavior fast path not exercised as requested")
            proof["stockC3"]=dict(gates=gates,runOne=runone,total=total,registeredVillagers=actors)
    return proof

def verify_worker_and_poi(report,log,command,requested,mode):
    """The old raw controls did not request or implement these probes."""
    v2 = report.get("tachyonConfigPolicy") == "default-on-v2"
    branch = ((mode == "active") and ("-Dtachyon.chunkThreadGate=false" not in command)) if v2 else ("-Dtachyon.chunkThreadGate=true" in command)
    poi = ((mode == "active") and ("-Dtachyon.secondaryPoi=false" not in command)) if v2 else ("-Dtachyon.secondaryPoi=true" in command)
    order_lines=re.findall(r"\[TachyonSectionOrderCanary\] ([^\r\n]+)",log)
    if "sectionOrderChecked" in report or order_lines:
        prefix=("cases=6 typed=6 untyped=6 abort=6 cleanup=6 zMixed=3,4,1,2 yMixed=3,4,1,2 "
                "yzMixed=7,8,5,6,3,4,1,2 xMixed=1,2,3,4 yzPositive=1,2,3,4,5,6,7,8 "
                "yzNegative=1,2,3,4,5,6,7,8 concurrentStorage=")
        expected=[prefix+str(mode=="active").lower()] if requested else []
        if report.get("sectionOrderChecked") is not requested or order_lines!=expected:
            raise ValueError("Detached typed/plain callback order, abort, storage or cleanup proof missing")
    if not (branch or poi or "workerBranchRequested" in report or "secondaryPoiRequested" in report):
        return None
    if (report.get("workerBranchRequested") is not branch or report.get("secondaryPoiRequested") is not poi
        or (mode!="active" and (branch or poi))):
        raise ValueError("Worker/POI configuration differs from the manifest")
    if not requested:
        if "[TachyonSecondaryPoi" in log or "[TachyonWorkerRead]" in log:
            raise ValueError("Canary unexpectedly present in timing run")
        return None
    markers=re.findall(r"\[TachyonSecondaryPoi\] (\{[^\r\n]*\})",log)
    workers=re.findall(r"\[TachyonWorkerRead\] resident=(true|false) wrongDimension=rejected wrongPosition=rejected nonTicking=present absent=absent tasks=(\d+) workerClosed=true",log)
    raw=re.findall(r"\[TachyonSecondaryPoiCanary\] reached=1 memoryWasPresent=(true|false) memoryNowAbsent=true",log)
    if len(markers)!=1 or len(workers)!=1 or workers[0][0]!=str(mode=="active").lower() or int(workers[0][1])<2:
        raise ValueError("Missing resident identity or worker fallback proof")
    if raw!=(["true"] if poi else []):
        raise ValueError("Missing proof of actual empty-profession branch with previously populated memory")
    row=json.loads(markers[0])
    due=row["noneDue"]
    if (type(due)!=int or not 1<=due<=40
        or any(row[k]!=40 for k in ("farmerAcquireDue","farmerGoneDue","farmerReacquireDue","professionChangeDue"))
        or row["sensorTicks"]!=due+160 or row["memoryChecks"]!=due+165
        or row["observedDueCallbacks"]!=5 or row["farmerSites"]!=6 or row["reacquiredSites"]!=2
        or not all(row[k] is True for k in ("noneCleared","farmerDisappeared","professionCleared","ordering","outOfBoxIgnored","restored"))):
        raise ValueError("Incorrect native secondary POI result/cadence")
    result=dict(poi=row,emptyPathVerified=bool(raw),resident=workers[0][0]=="true",tasks=int(workers[0][1]))
    if order_lines:result["sectionOrder"]=order_lines[0]
    return result

def gameplay_proof(report,log,requested):
    if report.get("gameplayPolicy")!="native-order-v1" or report.get("interactionProbe") is not requested:
        raise ValueError("No matching strict gameplay policy receipt")
    for counter in ("villagerSensorSkips","itemXpMergeSkips","recipeCacheHits","explosionCacheHits"):
        if report.get(counter)!=0:
            raise ValueError("Altered or unverified gameplay fast path: "+counter)
    if not requested:
        if any(re.search(pattern,log) for pattern in INTERACTION_MARKERS):
            raise ValueError("Unexpected interaction probe in timing case")
        return None
    found=[]
    for pattern in INTERACTION_MARKERS:
        hits=list(re.finditer(pattern+r"\s*$",log,re.MULTILINE))
        if len(hits)!=1 or (found and hits[0].start()<=found[-1].start()):
            raise ValueError("Missing, duplicated or unordered interaction proof: "+pattern)
        found.append(hits[0])
    pickup,finish,merged,xp=map(int,found[2].groups()[:4])
    trace=found[2].group(5)
    proposed=int(found[4].group(1))
    if not (1<=pickup<finish<=64 and 9<=merged<=64 and 1<=xp<=64 and proposed>=2 and int(trace,16)>0):
        raise ValueError("Unexercised tick, merge, hopper, or explosion interaction")
    return dict(pickup=pickup,transferred=finish,itemMerge=merged,xpMerge=xp,
                trace64=trace,proposedBlastPositionsIncludingAir=proposed,probeTicks=64)

def validate_protected_hotspot(report,revision=3):
    if revision not in (2,3):
        raise ValueError("Unknown protected fixture")
    target={"protectedHotspotFixture":revision, "checkedInventorySlots":3600,
            "hotspotMobsBefore":320, "hotspotMobsAfter":320, "liveHoppers":256,
            "liveVillagers":128,"stormStone":12800,"stormLogs":200,"stormXp":600,
            "recipeMatchedCount":10000,"neoForgeMatchingAuxLightPackets":8100,
            "neoForgeChunkWatchSentEvents":8100,"neoForgeOrderedSentEvents":8100}
    wrong={k:report.get(k) for k,v in target.items() if report.get(k)!=v}
    if wrong:
        raise ValueError(f"Protected workload/state does not match its contract: {wrong}")
    if revision==3:
        n=report.get("hotspotMeasureTicks",0)
        if (report.get("encodedHubChunks")!=8100 or report.get("encodedHubBytes",0)<=0 or
            report.get("fullPlayerDoTicks")!=n*100 or report.get("playerPushPasses")!=n*100 or
            report.get("approximateCollisions") is not False or report.get("tickIncludesGovernor") is not True or
            report.get("minPlayerContacts",0)<=0 or report.get("playerContacts",0)<100*report["minPlayerContacts"] or
            report.get("teleportAcks",0)<100 or report.get("flowControlAcks",0)<100 or
            report.get("flowControlChunks",0)<100 or
            not all(re.fullmatch("0x[0-9A-F]{16}",report.get(k,"")) for k in
                    ["playerContactSequence64","playerVelocityQuantized64"])):
            raise ValueError("Full player tick, push contact, velocity, flow control or strict collision check failed")
    if (report.get("hotspotMeasureTicks",0)<1 or report.get("trackedMobTicks",0)!=320*report["hotspotMeasureTicks"]
        or not 0<report.get("stormTicksExecuted",0)<=24000 or
        not report.get("admissionIncludingPrefetchMs",0)>=report.get("login100PlayersTotalMs",0)>0):
        raise ValueError("Missing actual tick count or inclusive admission duration")

def validate_report(args, report, label, mode):
    if report.get("mcVersion") != VERSION:
        raise ValueError("Report Minecraft version mismatch")
    if args.scenario in ("hotspot","chunks"):
        if report.get("label") != label or report.get("observerOnly") != (mode == "observer"):
            raise ValueError("Report label/observer mismatch")
        if report.get("corruptedSections") != 0:
            raise ValueError("World chunk auditor reported errors")
    if args.scenario == "hotspot":
        if report.get("simulatedPlayers") != 100 or report.get("zlibIntegrityVerified") is not True:
            raise ValueError("Unexpected benchmark player count or zlib roundtrip mismatch")
        if args.require_raw:
            if getattr(args,"protected_hotspot",False):
                validate_protected_hotspot(report)
            if (report.get("embeddedSuccessfullyAdmittedPlayers")!=100
                    or report.get("embeddedSuccessfulHubChunkWrites")!=8100
                    or report.get("hotspotCircuitBreakerTrips")!=0):
                raise ValueError("PLAY admissions, accepted writes or circuit-breaker evidence failed")
            if getattr(args,"worldgen","configured")=="vanilla" and (
                    report.get("forceVanillaWorldgen") is not True
                    or report.get("parallelStageOffloadsProcessTotal")!=0
                    or report.get("featureDagTasksProcessTotal")!=0
                    or not re.fullmatch("0x[0-9A-F]{16}",report.get("hubBlockBiomeFingerprint64",""))
                    or not re.fullmatch("[0-9a-f]{64}",report.get("codecInputPayloadSha256",""))
                    or report.get("codecTotalInputBytes",0)<=0):
                raise ValueError("Hotspot unoptimized worldgen or codec-input proof missing")
            full_stream=getattr(args,"dispatch_canary",False) and "deflateMemoEnabled" in report
            if report.get("zlibPayloadsComparedByteForByte") != (8100 if full_stream else 20):
                raise ValueError("Incomplete sampled compression payload checks")
            if full_stream and not re.fullmatch("[0-9a-f]{64}",report.get("diagnosticDeflateSha256","")):
                raise ValueError("Missing digest of complete compressed stream")
            v2_default_on = report.get("tachyonConfigPolicy") == "default-on-v2"
            memo_expected = (label in getattr(args,"memo_label",())) or (v2_default_on and mode=="active")
            if memo_expected:
                if (report.get("deflateMemoEnabled") is not True or
                    not 0<report.get("deflateMemoHits",0)<8100 or report["deflateMemoHits"]+report["zeroCopyNettyPackets"]!=8100
                    or not 0<report["deflateMemoPublications"]<=128
                    or not 0<report["deflateMemoRetainedPayloadBytes"]<=10*1024*1024):
                    raise ValueError("Bounded memo treatment not exercised")
            elif report.get("deflateMemoEnabled") or any(report.get(k) for k in
                    ("deflateMemoHits","deflateMemoPublications","deflateMemoRetainedPayloadBytes")):
                raise ValueError("Unrequested memo treatment")
            raw=report["hotspotTickNanos"]
            if len(raw)!=args.samples or not all(isinstance(x,int) and x>0 for x in raw):
                raise ValueError("Incomplete raw tick trace")
            for p,name in [(0.5,"P50"),(0.95,"P95"),(0.99,"P99")]:
                expected=sorted(raw)[min(math.floor(len(raw)*p),len(raw)-1)]/1e6
                if abs(expected-report[f"hotspot100p{name}Mspt"])>0.000501:
                    raise ValueError(f"Incorrect {name} against raw trace")
            if abs(statistics.mean(raw)/1e6-report["hotspot100pAvgMspt"])>0.000501:
                raise ValueError("Incorrect MSPT against raw trace")
    if args.scenario=="chunks" and args.require_raw:
        expect={"entitiesAlive":1000,"entitiesAliveAfterStream":1000,"protectedFixtureEntities":True,
                "ticksWarmup":args.warmup,"ticksMeasured":args.samples,
                "burst64ChunksCompleted":64,"stream32ChunksCompleted":32,
                "burstInitiallyLoaded":0,"streamInitiallyLoaded":0,"circuitBreakerTrips":0}
        wrong={k:report.get(k) for k,v in expect.items() if report.get(k)!=v}
        if wrong or report.get("worldSaveOk") is not True:
            raise ValueError(f"Incomplete or incomparable frontier/CPU fixture: {wrong}")
        raw=report.get("tickNanos",[])
        if len(raw)!=args.samples or not all(isinstance(x,int) and x>0 for x in raw):
            raise ValueError("Incomplete frontier CPU raw tick trace")
        for p,name in [(0.5,"p50"),(0.95,"p95"),(0.99,"p99")]:
            expected=sorted(raw)[min(math.floor(len(raw)*p),len(raw)-1)]/1e6
            if abs(expected-report[f"{name}Mspt"])>0.000501:
                raise ValueError(f"Incorrect chunk fixture {name} against raw trace")
        if abs(statistics.mean(raw)/1e6-report["avgMspt"])>0.000501:
            raise ValueError("Incorrect chunk fixture MSPT against raw trace")
        mode=getattr(args,"worldgen","configured")
        if (report.get("dimension")!="minecraft:overworld"
                or report.get("forceVanillaWorldgen")!=(mode=="vanilla")
                or report.get("worldSeed")!=args.seed):
            raise ValueError("Unverified dimension, seed or requested worldgen treatment")
        if mode=="vanilla" and (report.get("parallelWorldgenMixinEligible") is not False
                or report.get("parallelStageOffloadsProcessTotal")!=0
                or report.get("featureDagTasksProcessTotal")!=0):
            raise ValueError("Disabled worldgen treatment still offloaded stages or feature tasks")
        for name in ("burstBlockBiomeFingerprint64","streamBlockBiomeFingerprint64"):
            if not re.fullmatch("0x[0-9A-F]{16}",report.get(name,"")) or int(report[name],16)==0:
                raise ValueError(f"Missing {name}")
    if args.scenario=="seed":
        if report.get("worldSaveOk") is not True:
            raise ValueError("World save was not confirmed")

def run_instance(args, location, label, mode, jars, launcher, java, identity):
    free=shutil.disk_usage(location.parent).free
    if free < 3 * (1 << 30):
        raise RuntimeError(f"Only {free} free bytes: stop before starting another test")
    location.mkdir()
    runtime_tree=CACHE/"fabric-1.21.1-0.20.1-runtime"
    runtime_lock=BENCH/"runtime-template-lock.json"
    source_runtime={}
    if args.loader=="neoforge":
        runtime_tree=CACHE/f"neoforge-{NEOFORGE_VERSION}-runtime"
        installed=json.loads((runtime_tree/"installed-runtime-lock.json").read_text(encoding="utf-8"))
        if installed["version"]!=NEOFORGE_VERSION:
            raise RuntimeError("NeoForge prepared runtime does not match pin")
        source_runtime=installed["files"]
        runtime_subtrees=("libraries",)
    else:
        runtime_subtrees=(".fabric/server","versions","libraries")
        if args.cached_runtime:
            source_runtime=json.loads(runtime_lock.read_text(encoding="utf-8"))
    if source_runtime:
        for name,want in source_runtime.items():
            p=(runtime_tree/name).resolve(strict=True)
            p.relative_to(runtime_tree.resolve(strict=True))
            if digest(p)!=want:
                raise RuntimeError(f"Cached runtime digest mismatch: {name}")
        for sub in runtime_subtrees:
            (location/sub).parent.mkdir(parents=True,exist_ok=True)
            shutil.copytree(runtime_tree/sub,location/sub)
    template_receipt_sha=None
    if args.generated_template:
        template_path=args.generated_template/"template-evidence.json"
        template=json.loads(template_path.read_text(encoding="utf-8"))
        meta=json.loads((args.generated_template/"manifest.json").read_text(encoding="utf-8"))
        if (meta.get("state")!="passed" or meta.get("isBenchmarkTemplate") is not True
                or meta.get("serverExit")!=0 or not template.get("savedAndJvmClosed")
                or template.get("nativeClients")!=0 or template.get("seed")!=args.seed
                or len(template.get("persistedFullHubChunkRecordsSha256",{}))!=121
                or template.get("loader")!=args.loader or template.get("authorizedFixtureSha256")!=args.existing_eula_sha256
                or template.get("worldFolder")!="generated-tcp-world"):
            raise ValueError("This shared template was not verified closed, authorized, clientless and seed-matched")
        test_world=args.generated_template/template["worldFolder"]
        for path in test_world.rglob("*"):
            if path.is_symlink():
                raise ValueError("World template cannot contain symlinks")
        files={p.relative_to(test_world).as_posix():digest(p) for p in sorted(test_world.rglob("*"))
               if p.is_file() and p.name!="session.lock"}
        if files!=template["files"]:
            raise ValueError("Closed world template source changed")
        test_copy=location/"generated-world"
        shutil.copytree(test_world,test_copy,ignore=shutil.ignore_patterns("session.lock"))
        if {p.relative_to(test_copy).as_posix():digest(p) for p in sorted(test_copy.rglob("*")) if p.is_file()}!=files:
            raise ValueError("Closed world template copy differs from source")
        template_receipt_sha=digest(template_path)
    (location/"mods").mkdir()
    mod_records = []
    for path in jars:
        if not is_portable_artifact(path):
            raise ValueError(f"Invalid JAR: {path.name}")
        dest = location/"mods"/path.name
        shutil.copy2(path,dest)
        record = artifact(dest)
        if record["sha256"] != digest(path):
            raise ValueError(f"Copy verification failed: {path.name}")
        mod_records.append(record)
    # Reuse only the exact file independently verified by the operator ahead of this lab.
    shutil.copyfile(args.existing_eula, location/"eula.txt")
    if digest(location/"eula.txt")!=args.existing_eula_sha256:
        raise RuntimeError("Accepted configuration changed while staging; abort before launch")
    props=dict(PROPS, **{"level-seed":args.seed})
    if args.scenario=="hotspot":
        props["max-players"]=100
    if args.scenario in ("chunks","seed"):
        props.update({"view-distance":8,"simulation-distance":8})
    (location/"server.properties").write_text("".join(f"{k}={v}\n" for k,v in props.items()),encoding="ascii")
    std_marker, prop, _ = SCENARIOS[args.scenario]
    report_path = location/"report.json"
    flags = ["-Xms4G", "-Xmx4G", "-XX:+UseG1GC", "-Djava.awt.headless=true", "-Xlog:gc*:file=gc.log:uptimemillis,level,tags",
             "-Dhttp.proxyHost=127.0.0.1", "-Dhttp.proxyPort=9", "-Dhttps.proxyHost=127.0.0.1", "-Dhttps.proxyPort=9"]
    if args.single_background_worker:
        flags.append("-Dmax.bg.threads=1")
    if std_marker:
        flags.append(std_marker)
    flags += [f"-D{prop}.report={report_path}",f"-D{prop}.label={label}"]
    if args.scenario=="seed":
        flags += [f"-Dtachyon.forceVanillaWorldgen={str(mode=='observer').lower()}",f"-Dtachyon.selftest.loader={args.loader}"]
    elif mode=="observer":
        flags.append("-Dtachyon.benchmarkObserverOnly=true")
    if args.scenario=="hotspot":
        flags += [f"-Dtachyon.mmo.warmupTicks={args.warmup}",f"-Dtachyon.mmo.measureTicks={args.samples}"]
    if args.scenario=="chunks":
        flags += [f"-Dtachyon.competitor.warmupTicks={args.warmup}",f"-Dtachyon.competitor.measureTicks={args.samples}"]
    if args.worldgen=="vanilla":
        flags.append("-Dtachyon.forceVanillaWorldgen=true")
    if args.scenario=="frontier":
        from audit_frontier import TEMPLATE,EULA,allowed_order
        if template_receipt_sha!=TEMPLATE or args.existing_eula_sha256!=EULA or not allowed_order(label,mode,args.fixed_halo):
            raise ValueError("Cold foreground capture requires the pinned isolated clone, case and exact local authorization")
        if (location/"generated-world"/"region"/"r.3.4.mca").exists():
            raise ValueError("Target frontier region already exists")
        flags+=[f"-Dtachyon.frontier.order={label[0]}",f"-Dtachyon.frontier.templateSha256={TEMPLATE}"]
        if args.fixed_halo: flags.append("-Dtachyon.frontier.fixedHalo=true")
    if args.scenario=="fullqueue":
        from audit_frontier import TEMPLATE,EULA
        if template_receipt_sha!=TEMPLATE or args.existing_eula_sha256!=EULA or not args.approval_receipt_sha256:
            raise ValueError("Queue probe requires exact closed donor and scope")
        if any((location/"generated-world"/"region"/f"r.{r}.{r}.mca").exists() for r in (3,5)):
            raise ValueError("Controlled promotion regions already exist")
        reverse=int(location.name.split("-")[0][1:])%2==0
        flags+=["-Dmax.bg.threads=4",f"-Dtachyon.frontier.templateSha256={TEMPLATE}",
                f"-Dtachyon.fullQueue.reverse={str(reverse).lower()}"]
    if args.dispatch_canary:
        flags.append("-Dtachyon.mmo.lightCanary=true")
    if args.interactions:
        flags.append("-Dtachyon.mmo.interactions=true")
    if label in args.partition_label:
        flags.append("-Dtachyon.partitionMemo=true")
    if label in args.memo_label:
        flags.append("-Dtachyon.chunkDeflateMemo=true")
    if label in args.branch_label:
        flags.append("-Dtachyon.chunkThreadGate=true")
    if label in args.poi_label:
        flags.append("-Dtachyon.secondaryPoi=true")
    if label in args.lazy_label:
        flags.append("-Dtachyon.lazyHybrid=true")
    for v,prop in ((args.slot_label,"orderedSlots"),(args.move_label,"moveCoords"),(args.gate_label,"gateIteration")):
        if label in v:flags.append("-Dtachyon."+prop+"=true")
    if args.probe:
        flags += [
            "-XX:StartFlightRecording=name=tachyon_hotspot,settings=profile,disk=true,maxsize=128m",
            f"-Dtachyon.mmo.profile={location/'profile.jfr'}",
        ]
    if args.loader=="neoforge":
        (location/"config").mkdir()
        (location/"config"/"fml.toml").write_text("versionCheck = false\n",encoding="ascii")
        nf_args=f"libraries/net/neoforged/neoforge/{NEOFORGE_VERSION}/win_args.txt"
        cmd=[java,*flags,"@"+nf_args,"nogui"]
        launch_receipt={"neoForgeVersion":NEOFORGE_VERSION,"args":artifact(location/nf_args),
                        "installerSha256":installed["installerSha256"]}
    else:
        cmd=[java,*flags,"-jar",str(launcher),"--nogui"]
        launch_receipt=artifact(launcher)
    rec={"state":"running","startedAt":datetime.now(timezone.utc).isoformat(),"command":cmd,
         "runtime":identity,"gameVersion":VERSION,"loader":args.loader,
         "scenario":args.scenario,"label":label,"mode":mode,"mods":mod_records,
         "launcher":launch_receipt,"properties":props,"instrumentedProfile":args.probe,
         "freeBytesBeforeRun":free,"useCachedRuntime":bool(source_runtime),"isDisposableWorld":True,
         "unchangedPreExistingEulaSha256":args.existing_eula_sha256,
         "approvalReceiptSha256":args.approval_receipt_sha256,"requestedWorldgenTreatment":args.worldgen,
         "closedSharedWorldTemplateSha256":template_receipt_sha,
         "diagnosticDispatchCanary":args.dispatch_canary,
         "diagnosticInteractions":args.interactions,
         "partitionMemoRequested":label in args.partition_label,
         "deflateMemoRequested":label in args.memo_label,
         "requestedSingleVanillaBackgroundWorker":args.single_background_worker,
         "neoForgeVersionCheckDisabled":args.loader=="neoforge"}
    manifest=location/"manifest.json"
    dump(manifest,rec)
    started=time.monotonic()
    try:
        env={k:v for k,v in os.environ.items() if k not in ("JAVA_TOOL_OPTIONS","_JAVA_OPTIONS","JDK_JAVA_OPTIONS")}
        with (location/"stdout.log").open("wb") as out, (location/"stderr.log").open("wb") as err:
            p=subprocess.Popen(cmd, cwd=location, env=env, stdin=subprocess.DEVNULL, stdout=out, stderr=err,
                               creationflags=subprocess.CREATE_NO_WINDOW if os.name=="nt" else 0)
            rec["win32ProcessHighQos"] = enable_win32_high_qos(p)
            sampled=[]
            try:
                while p.poll() is None:
                    if time.monotonic()-started>args.timeout:
                        raise TimeoutError(f"Server exceeded {args.timeout}s, output retained")
                    sample=win_process_usage(p)
                    if sample:
                        sample["utc"]=datetime.now(timezone.utc).isoformat()
                        sample["elapsedSeconds"]=round(time.monotonic()-started,3)
                        sampled.append(sample)
                    time.sleep(0.25)
            finally:
                if p.poll() is None:
                    p.terminate()
                rec["exitCode"]=p.wait(timeout=10)
                dump(location/"process-samples.json",sampled)
                if sampled:
                    rec["wholeRunPeakWorkingSetSampleBytes"]=max(x.get("peakWorkingSetBytes",0) for x in sampled)
                    rec["wholeRunLastCpuUserSeconds"]=sampled[-1].get("cpuUserSeconds")
                    rec["wholeRunLastCpuKernelSeconds"]=sampled[-1].get("cpuKernelSeconds")
        if rec["exitCode"] != 0:
            raise RuntimeError(f"JVM exit {rec['exitCode']}")
        log=(location/"stdout.log").read_text(encoding="utf-8",errors="replace")
        err=(location/"stderr.log").read_text(encoding="utf-8",errors="replace")
        reject_broken_workload(log+"\n"+err)
        if args.loader=="fabric":
            correct_banner=re.search(PINNED_FABRIC_LOG,log)
        else:
            correct_banner=(re.search(r"--fml.neoForgeVersion(?:,\s*|=|\s+)"+re.escape(NEOFORGE_VERSION)+r"\b",log)
                         and re.search(r"--fml.mcVersion(?:,\s*|=|\s+)"+re.escape(VERSION)+r"\b",log))
        if not correct_banner:
            raise RuntimeError("Pinned game/loader banner missing")
        if args.scenario=="hotspot" and "[TachyonCore-MMOBench] BENCH_PASSED" not in log:
            raise RuntimeError("No completion marker")
        if args.dispatch_canary:
            proof="[TachyonDispatchCanary] ordered=12 confirmed=12 lights=0,0,7,13,0,0/0,0,7,13,0,0 cacheHit="+str(mode=="active").lower()+" fallback=true"
            if log.count(proof)!=1:
                raise RuntimeError("NeoForge live auxiliary-light, event order and fallback probe failed")
            rec["dispatchProof"]=proof
        if args.require_raw and "All dimensions are saved" not in log:
            raise RuntimeError("Clean shutdown save marker missing")
        if args.probe and not (location/"profile.jfr").is_file():
            raise RuntimeError("JFR profile missing")
        if args.scenario=="frontier":
            from audit_frontier import parse_observations,once
            once(report_path,parse_observations(log,label,mode,args.fixed_halo))
        if args.scenario=="fullqueue":
            from audit_fullqueue import parse_queue,once
            once(report_path,parse_queue(log,mode,reverse))
        report=json.loads(report_path.read_text(encoding="utf-8-sig"))
        validate_report(args,report,label,mode)
        if args.protected_hotspot:
            interaction=gameplay_proof(report,log,args.interactions)
            hybrid=verify_hybrid(report,log,rec["command"],mode)
            if hybrid is not None:rec["startupHybridProof"]=hybrid
            worker_proof=verify_worker_and_poi(report,log,rec['command'],args.interactions,mode)
            local=verify_experiments(report,log,rec['command'],args.interactions,mode)
            if local is not None:rec["localProof"]=local
            if worker_proof is not None:
                rec["workerAndPoiProof"]=worker_proof
            # This exact strict-gameplay build predates resource edges. Retain
            # it solely for JFR source-diagnostic comparisons, never scoring.
            legacy_profile=(args.probe and args.loader=="neoforge" and mode=="active"
                and len(mod_records)==1 and mod_records[0]["sha256"]=="b2c9fe9b457c1d441084d381b0f554d710e37b446d3bd62300a74aff0334ecf6"
                and "hotspotResourcesStart" not in report and "hotspotResourcesEnd" not in report)
            if legacy_profile:
                rec["missingResourceReason"]="ce7f977: JFR diagnostic only, no resource edges"
            else:
                rec["hotspotResources"]=resource_receipt(report,sampled)
                if not args.dispatch_canary and args.samples>=240 and rec["hotspotResources"]["intervalSamples"]<25:
                    raise ValueError("Insufficient in-window host resource samples")
            if args.interactions:
                worker="notRequested" if mode=="observer" else "inactive"
                if log.count("[TachyonProfiler] sameAsSupplier=true worker="+worker)!=1:
                    raise ValueError("Profiler supplier path not confirmed")
            if interaction:
                rec["interactionProof"]=interaction
                # Derived from raw log; never alter the JVM-produced report on disk.
                report["interactionTrace64"]=interaction["trace64"]
                report["blastPositions"]=interaction["proposedBlastPositionsIncludingAir"]
        if args.scenario=="hotspot" and report.get("protectedHotspotFixture")==3:
            validate_protected_hotspot(report)
            v2_default_on = report.get("tachyonConfigPolicy") == "default-on-v2"
            part_expected = rec["partitionMemoRequested"] or (v2_default_on and mode=="active")
            if v2_default_on and mode=="observer":
                part_expected = report.get("partitionMemoEnabled", False)
            if not v2_default_on and report["partitionMemoEnabled"]!=rec["partitionMemoRequested"]:
                raise ValueError("Partition treatment did not match variant")
            if v2_default_on and mode=="active" and not report["partitionMemoEnabled"]:
                raise ValueError("Default-on partition memo not enabled on active variant")
            if part_expected and mode=="active" and report["partitionMemoHits"]+report["partitionMemoMisses"]<=0:
                raise ValueError("Partition experiment did not execute")
            if args.dispatch_canary:
                proof="[TachyonDispatchCanaryBytes] exact=20/20 mutationChanged=true restored=true sameEpoch=true"
                phases=re.findall(r"\[TachyonHubPhase\] (preload|preCanary|restored)=(0x[0-9A-F]{16})",log)
                if (log.count(proof)!=1 or [p[0] for p in phases]!=["preload","preCanary","restored"]
                        or phases[1][1]!=phases[2][1] or phases[2][1]!=report["hubBlockBiomeFingerprint64"]):
                    raise ValueError("Missing fresh-encoded same-tick chunk or unrestored hub at diagnostic close")
                rec["dispatchBytes"]=proof
                rec["hubPhaseChecks"]=dict(phases)
                if log.count(f'[TachyonHubEncoded] fresh=8100 ordered=true bytes={report["encodedHubBytes"]}')!=1:
                    raise ValueError("Unverified after-encoding hub deliveries")
        if args.probe and (location/"profile.jfr").stat().st_size<1024:
            raise RuntimeError("JFR profile file incomplete")
        actual_runtime={j.relative_to(location).as_posix():digest(j)
                        for sub in runtime_subtrees
                        for j in sorted((location/sub).rglob("*"))
                        if j.is_file() and (args.loader=="neoforge" or j.suffix==".jar")}
        rec["actualRuntimeSha256"]=actual_runtime
        if source_runtime and actual_runtime!=source_runtime:
            raise ValueError("Pinned runtime artifacts changed during the benchmark")
        if args.loader=="neoforge":
            expected_mods=set()
            for jar in jars:
                with zipfile.ZipFile(jar) as spec:
                    for nam in ("META-INF/neoforge.mods.toml","META-INF/mods.toml"):
                        if nam in spec.namelist():
                            data=tomllib.loads(spec.read(nam).decode("utf-8-sig"))
                            expected_mods.update(m["modId"] for m in data.get("mods",[]))
                            break
            actual_mods=set(re.findall(r"\(([a-z][a-z0-9_]{1,63})\)\s*$",log,re.MULTILINE))
            if not expected_mods or not expected_mods.issubset(actual_mods):
                raise ValueError(f"Pinned NeoForge comparator mods did not all load: {sorted(expected_mods-actual_mods)}")
            rec["expectedLoadedModIds"]=sorted(expected_mods)
            rec["verifiedLoadedModIds"]=sorted(expected_mods & actual_mods)
        gc_log=(location/"gc.log").read_text(encoding="utf-8",errors="replace")
        pause_ms=[float(x) for x in re.findall(
            r"\[gc\s*\]\s+GC\(\d+\) Pause [^\n]*?([0-9]+(?:\.[0-9]+)?)ms\s*$",gc_log,re.MULTILINE)]
        rec["wholeRunGcPauseCount"]=len(pause_ms)
        rec["wholeRunGcPauseTotalMs"]=round(sum(pause_ms),3)
        rec["wholeRunGcPauseMaxMs"]=max(pause_ms,default=0.0)
        ready=re.search(r"Done \(([0-9]+(?:\.[0-9]+)?)s\)! For help",log)
        rec["worldPreparationSecondsReported"]=float(ready[1]) if ready else None
        rec.update(state="passed", reportSha256=digest(report_path))
        print(f"{label} {location.name}: PASS ",{k:report[k] for k in METRIC_FIELDS if k in report},flush=True)
        return report
    except BaseException as err:
        rec.update(state="failed",reason=str(err))
        print(f"{label} {location.name}: FAIL: {err}",file=sys.stderr,flush=True)
        raise
    finally:
        rec["elapsedSecondsWholeRun"]=round(time.monotonic()-started,3)
        dump(manifest,rec)

def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument("--prepare",action="store_true")
    p.add_argument("--cached-runtime",action="store_true", help="Clone hash-locked built-in runtime JARs before each run")
    p.add_argument("--lab-slot",action="store_true",help="Use only while workstation benchmark slot is exclusive")
    p.add_argument("--existing-eula",type=Path,help="Operator-verified pre-existing accepted test configuration, unchanged")
    p.add_argument("--loader",choices=("fabric","neoforge"),default="fabric")
    p.add_argument("--launcher",type=Path,default=CACHE/FABRIC_NAME)
    p.add_argument("--java",default="java")
    p.add_argument("--variant",type=parse_variant,action="append",default=[])
    p.add_argument("--rounds",type=int,default=4)
    p.add_argument("--timeout",type=int,default=300)
    p.add_argument("--scenario",choices=SCENARIOS,default="hotspot")
    p.add_argument("--generated-template",type=Path,help="Verified closed owned test world for the matched hotspot only")
    p.add_argument("--single-background-worker",action="store_true",help="Diagnostic only: cap Mojang's background executor")
    p.add_argument("--fixed-halo",action="store_true",help="Diagnostic: pre-stage a 4x4 vanilla FEATURE halo in canonical order before FULL")
    p.add_argument("--worldgen",choices=("configured","vanilla"),default="configured",
                   help="Diagnostic chunks/hotspot: disable Tachyon generation mixins for an unoptimized reference")
    p.add_argument("--probe",action="store_true",help="Profile run, not a timed comparison")
    p.add_argument("--seed",type=int,default=SEED)
    p.add_argument("--warmup",type=int,default=15)
    p.add_argument("--samples",type=int,default=60)
    p.add_argument("--require-raw",action="store_true")
    p.add_argument("--protected-hotspot",action="store_true",help="Require v3 active connection ticks, actor, inventory and storm receipts")
    p.add_argument("--partition-label",action="append",default=[],help="Enable exact-prefix partition memo on this explicit active variant")
    p.add_argument("--branch-label",action="append",default=[],help="Opt-in: exact off-thread getChunk branch only on the specified candidate")
    p.add_argument("--poi-label",action="append",default=[],help="Opt-in: empty secondary POI result without skipping sensor cadence")
    p.add_argument("--lazy-label",action="append",default=[],help="Opt-in: delay opening the GPU context until requested")
    p.add_argument("--slot-label",action="append",default=[],help="Opt-in native 36/4/1 inventory read without a compartment iterator")
    p.add_argument("--move-label",action="append",default=[],help="Opt-in internal immutable unit coordinates in moved cubes")
    p.add_argument("--gate-label",action="append",default=[],help="Opt-in two-pass villager behavior gate traversal")
    p.add_argument("--memo-label",action="append",default=[],help="Enable bounded exact-byte chunk deflate memo on one active variant")
    p.add_argument("--dispatch-canary",action="store_true",help="Unscored diagnostic: mutate auxiliary light, test cache hit and fallback")
    p.add_argument("--interactions",action="store_true",help="Unscored post-window live item, XP, capability, recipe, spatial, TNT receipts")
    args=p.parse_args()
    if args.prepare:
        prepare()
        return
    if not args.lab_slot or not args.existing_eula or not args.variant:
        p.error("Independent benchmark slot, verified pre-existing operator test configuration and explicit variants required")
    if len({label for label,_,_ in args.variant})!=len(args.variant):
        p.error("Use distinct labels")
    optins=args.branch_label+args.poi_label+args.lazy_label+args.slot_label+args.move_label+args.gate_label
    if optins and (args.loader!="neoforge" or not args.protected_hotspot
            or not set(optins)<={label for label,mode,jars in args.variant if mode=="active" and len(jars)==1}):
        p.error("Optional experiments require protected standalone NeoForge candidates")
    if (args.partition_label or args.memo_label) and (not args.protected_hotspot or not set(args.partition_label+args.memo_label)<=
            {label for label,mode,_ in args.variant if mode=="active"}):
        p.error("Memo treatments require a named active variant and protected hotspot")
    if args.protected_hotspot and (args.scenario!="hotspot" or not args.require_raw or not args.generated_template or args.worldgen!="vanilla"):
        p.error("The protected hotspot requires a cloned world, raw samples, and disabled Tachyon worldgen")
    if args.dispatch_canary and (args.scenario!="hotspot" or not args.require_raw or args.loader!="neoforge" or args.probe):
        p.error("Dispatch diagnostic requires NeoForge hotspot with raw evidence and without profiling")
    if args.interactions and not (args.dispatch_canary and args.protected_hotspot):
        p.error("Interactions require an unscored protected NeoForge dispatch canary")
    if args.fixed_halo and args.scenario!="frontier":
        p.error("--fixed-halo is diagnostic only")
    if args.scenario=="frontier":
        from audit_frontier import allowed_order
        if (not __debug__ or not args.require_raw or args.loader!="neoforge" or not args.generated_template
            or not args.single_background_worker or args.worldgen!="vanilla" or args.seed!=SEED
            or any(not allowed_order(k,mode,args.fixed_halo) or len(mods)!=1 or mods[0].parent!=CACHE.resolve() or
                   not re.fullmatch(r"tachyon-neoforge-[a-f0-9]{7}\.jar",mods[0].name) for k,mode,mods in args.variant)):
            p.error("Use A/B observer or, in fixed halo only, Aactive/Bactive on the controlled far region")
    if args.scenario=="fullqueue":
        if (not __debug__ or not args.require_raw or args.loader!="neoforge" or not args.generated_template
            or args.worldgen!="vanilla" or args.seed!=SEED or args.rounds not in (2,4,6)
            or sorted((k,mode) for k,mode,_ in args.variant)!=[("candidate","active"),("control","observer")]
            or any(len(mods)!=1 or mods[0].parent!=CACHE.resolve() or not re.fullmatch(
                r"tachyon-neoforge-[a-f0-9]{7}\.jar",mods[0].name) for _,_,mods in args.variant)
            or args.variant[0][2]!=args.variant[1][2]):
            p.error("Allow only balanced matched standalone candidate and observer using one controlled native engine")
    args.existing_eula=args.existing_eula.resolve(strict=True)
    if BENCH.parent in args.existing_eula.parents or args.existing_eula.name.lower()!="eula.txt":
        p.error("A file from this benchmark checkout is not prior acceptance evidence")
    if "eula=true" not in args.existing_eula.read_text(encoding="utf-8-sig").splitlines():
        p.error("The existing configuration is not already set to accepted; no edit made")
    args.existing_eula_sha256=digest(args.existing_eula)
    approval_receipt=args.existing_eula.with_name("approval.json")
    args.approval_receipt_sha256=None
    if approval_receipt.is_file():
        approval=json.loads(approval_receipt.read_text(encoding="utf-8-sig"))
        if (approval.get("acceptedSha256")!=args.existing_eula_sha256
                or approval.get("serverBind")!="127.0.0.1:0" or approval.get("publicHost") is not False
                or args.loader!="neoforge" or NEOFORGE_VERSION not in approval.get("scope","")):
            p.error("The verified local lab receipt does not cover the requested loader/configuration")
        args.approval_receipt_sha256=digest(approval_receipt)
    if args.generated_template:
        args.generated_template=args.generated_template.resolve(strict=True)
        if (args.scenario not in ("hotspot","frontier","fullqueue") or args.generated_template.parent!=RUNS.resolve(strict=True)
                or not args.generated_template.name.startswith("tcp-smoke-")):
            p.error("Only a closed owned NeoForge test-world template can seed this hotspot")
    if args.single_background_worker and (args.scenario not in ("chunks","frontier") or args.worldgen!="vanilla"):
        p.error("Single background worker is for the unoptimized frontier correctness diagnostic only")
    if args.worldgen=="vanilla" and args.scenario=="seed":
        p.error("The independent seed fixture controls generation mode through its variant")
    if args.probe and args.scenario!="hotspot":
        p.error("The explicit manual JFR drain is implemented for hotspot probes only")
    if args.rounds < 1 or not 1 <= args.samples <= 256 or not 1 <= args.warmup <= 7200:
        p.error("Invalid rounds or tick counts")
    if len({label for label,_,_ in args.variant}) != len(args.variant):
        p.error("Variant labels must be unique")
    launcher=None
    if args.loader=="neoforge":
        if os.name!="nt":
            p.error("NeoForge runner currently pins the official Windows args file")
        if not (CACHE/f"neoforge-{NEOFORGE_VERSION}-runtime"/"installed-runtime-lock.json").is_file():
            p.error("Run prepare_neoforge.py before starting tests")
    else:
        launcher=args.launcher.resolve(strict=True)
        if not is_portable_artifact(launcher):
            p.error("Not a valid Fabric launcher JAR")
    java=str(Path(shutil.which(args.java) or args.java).resolve(strict=True))
    version=subprocess.check_output([java,"-version"],stderr=subprocess.STDOUT,text=True)
    if not re.search(r'version "21[.]',version):
        p.error("Expected pinned major Java 21")
    identity={"javaVersion":version,"javaExeSha256":digest(Path(java)),"cpu":platform.processor(),
              "logicalCpuCount":os.cpu_count(),"os":platform.platform()}
    RUNS.mkdir(parents=True,exist_ok=True)
    lab_lock=RUNS/"exclusive.lock"
    with lab_lock.open("x",encoding="ascii") as lock:
        lock.write(str(os.getpid()))
    try:
        session=RUNS/(datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%SZ")+"-"+uuid.uuid4().hex[:8])
        session.mkdir()
        print("Artifacts:",session,flush=True)
        flavor="dispatch-proof-only" if args.dispatch_canary else "probe-only" if args.probe else "timing"
        if args.scenario=="frontier":flavor="frontier-fixed-halo" if args.fixed_halo else "frontier-order-only"
        if args.scenario=="fullqueue":flavor="controlled-full-queue"
        summary={"kind":flavor,"loader":args.loader,"scenario":args.scenario,"seed":args.seed,"rawRequested":args.require_raw,
                 "warmupRequested":args.warmup,"samplesRequested":args.samples,"results":{},"completed":False}
        outputs={}
        summary_file=session/"summary.json"
        dump(summary_file,summary)
        for i in range(args.rounds):
            for label,mode,mods in (args.variant if i%2==0 else reversed(args.variant)):
                if (session/"STOP_AFTER_CURRENT").is_file():
                    summary["stoppedBetweenRuns"]=True
                    dump(summary_file,summary)
                    return
                location=session/f"r{i+1:02d}-{label}"
                r=run_instance(args,location,label,mode,mods,launcher,java,identity)
                outputs.setdefault(label,[]).append(r)
                summary["results"][label]={"count":len(outputs[label]),
                    "runs":[{k:rr[k] for k in METRIC_FIELDS if k in rr} for rr in outputs[label]],
                    "medianOfPerRunMetrics":{k:statistics.median(rr[k] for rr in outputs[label])
                                              for k in METRIC_FIELDS if k in r}}
                dump(summary_file,summary)
        if args.scenario=="hotspot":
            measures=["explosionBlocksHash64","recipeHash64"]
            if args.interactions:
                measures+=["interactionTrace64","blastPositions"]
            if args.protected_hotspot:
                measures += ["checkedInventorySlots","hotspotMobsBefore","hotspotMobsAfter","liveHoppers","liveVillagers",
                             "stormStone","stormLogs","stormXp","stormTicksExecuted","recipeMatchedCount","explosionBlocksBlownTotal"]
                measures+=["fullPlayerDoTicks","playerPushPasses","playerContacts","playerContactSequence64",
                           "playerVelocityQuantized64","flowControlChunks"]
            if args.worldgen=="vanilla":
                measures.append("hubBlockBiomeFingerprint64")
                summary["codecInputsMatched"]=len({r.get("codecInputPayloadSha256") for reports in outputs.values()
                                                   for r in reports})==1
                if args.dispatch_canary and summary["codecInputsMatched"] and all("deflateMemoEnabled" in r
                        for reports in outputs.values() for r in reports):
                    measures+=["diagnosticDeflateSha256","compressedTotalBytes"]
            for k in measures:
                vals={r[k] for reports in outputs.values() for r in reports}
                summary.setdefault("invariantChecks",{})[k]=len(vals)==1
        if args.scenario=="chunks" and args.require_raw:
            for k in ("burstBlockBiomeFingerprint64","streamBlockBiomeFingerprint64"):
                vals={r[k] for reports in outputs.values() for r in reports}
                summary.setdefault("invariantChecks",{})[k]=len(vals)==1
        if args.scenario=="seed":
            for k in ("carversStageHash64","lightAndFluidHash64","exhaustiveWorldHash64"):
                vals={r[k] for reports in outputs.values() for r in reports}
                summary.setdefault("invariantChecks",{})[k]=len(vals)==1
        summary["completed"]=True
        dump(summary_file,summary)
        if not all(summary.get("invariantChecks",{}).values()):
            raise RuntimeError("Cross-run integrity invariant mismatch; verdict not accepted")
    finally:
        lab_lock.unlink(missing_ok=True)

if __name__=="__main__":
    main()

