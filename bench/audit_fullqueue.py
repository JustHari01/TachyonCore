"""Audit exact owner-thread native FULL overlap and the resulting closed chunks, never infer a global speed ranking."""
from datetime import datetime
from itertools import combinations
from pathlib import Path
import argparse, hashlib, json, re
from audit_frontier import EULA, SEED, TEMPLATE, RUNS, once, sha, chunk, payload, canonical
from run import reject_broken_workload

PAIR={"candidate":"active", "control":"observer"}
ORIGINS=(120,184)
GUIDE="Controlled one-tick overlap only; x-major 6x6 FEATURES preparation excluded; no players, no public scheduler or live game claim."

def timing(receipts,width,origin):
    q=receipts
    assert q["scope"]=="one owner tick; fixed residence before native FULL promotion; no players"
    assert q["entryPoint"]=="ServerChunkCache.getChunkFutureMainThread" and q["width"]==width
    assert q["worldTime"]==105 and q["gameTick"]==1
    assert q["targetCount"]==q["invocations"]==q["completed"]==len(q["targets"])==16
    keys=("width","targetCount","invocations","completed","peakActuallyPending","initialWavePending","ownerQueuePolls",
          "ownerQueueProgressPolls","idleParks","idleParkWallNanos","elapsedNanos","lastCallbackNanos","deadlineNanos")
    assert all(type(q[k]) is int and q[k]>=0 for k in keys)
    assert q["ownerQueuePolls"]==q["ownerQueueProgressPolls"]+q["idleParks"]
    assert q["ownerQueuePolls"]>0 and q["idleParkWallNanos"]<q["elapsedNanos"]<=q["deadlineNanos"]==25_000_000_000
    assert q["lastCallbackNanos"]==max(t["callbackNanos"] for t in q["targets"])
    assert 2<=q["peakActuallyPending"]==max(t["pendingAfterAdmission"] for t in q["targets"])<=width
    assert q["initialWavePending"]==q["targets"][width-1]["pendingAfterAdmission"]
    previous=0
    for i,target in enumerate(q["targets"]):
        t=target
        assert all(type(t[k]) is int for k in ("index","x","z","invokeNanos","returnNanos","callbackNanos",
                   "ownerObservedNanos","pendingAfterAdmission"))
        assert (t["index"],t["x"],t["z"])==(i,origin+i//4,origin+i%4)
        assert t["initialStage"]=="minecraft:features"
        assert t["stageAtInvoke"] in {"minecraft:"+s for s in ("features","initialize_light","light","spawn")}
        assert type(t["doneOnReturn"]) is bool and t["callbackThread"]
        assert previous<=t["invokeNanos"]<=t["returnNanos"]<=t["callbackNanos"]<=t["ownerObservedNanos"]<=q["elapsedNanos"]
        previous=t["returnNanos"]
        open_now=1+sum(1 for prev in q["targets"][:i] if prev["ownerObservedNanos"]>t["invokeNanos"])
        assert open_now<=width and 0<=t["pendingAfterAdmission"]<=open_now-int(t["doneOnReturn"])

def parse_queue(log,mode,reverse):
    if not __debug__:raise RuntimeError("Full queue evidence requires assertions")
    if "[TachyonFullQueue] FAILED" in log or "[TachyonFullQueue] REFUSED" in log:
        raise ValueError("Rejected native queue trial")
    matches=re.findall(r"\[TachyonFullQueue\] REPORT (\{[^\r\n]*\})",log)
    assert len(matches)==1
    result=json.loads(matches[0])
    assert result["protocol"]=="fixed-features-interior-16-v1"
    assert result["mcVersion"]=="1.21.1" and result["loader"]=="neoforge"
    assert result["seed"]==SEED and result["maxBgSetting"]==4 and result["worldTime"]==105 and result["serverTick"]==1
    assert result["observer"] is (mode=="observer") and result["reverse"] is reverse
    assert result["completed"] is True and result["offloads"]==0
    assert len(result["cases"])==2
    for i,(origin,item) in enumerate(zip(ORIGINS,result["cases"],strict=True)):
        width=16 if (i==0)^reverse else 4
        assert (item["origin"],item["limit"],item["prepared"])==(origin,width,36)
        assert all(type(item[k]) is int and item[k]>0 for k in ("prepareThroughCarversNs","carversToFeaturesNs"))
        for phase in ("features","full"):
            assert len(item[phase])==16
            for j,cell in enumerate(item[phase]):
                assert cell["status"]=="minecraft:"+phase and cell["minY"]==-64
                assert (cell["x"],cell["z"])==(origin+j//4,origin+j%4)
                assert cell["blockCells"]==98304 and cell["quartBiomeCells"]==1536
                assert all(re.fullmatch("[0-9a-f]{64}",cell[k]) for k in ("blocksSha256","biomesSha256"))
        timing(item["receipts"],width,origin)
        start,end=[datetime.fromisoformat(item[k]) for k in ("startUtc","endUtc")]
        assert start.tzinfo and end.tzinfo and end>=start
        assert (end-start).total_seconds()+.025>=item["receipts"]["elapsedNanos"]/1e9
    return result

def lighting(data):
    sections=sorted(data["sections"],key=lambda s:s["Y"])
    ys=[s["Y"] for s in sections]
    assert ys and len(set(ys))==len(ys) and min(ys)>=-5 and max(ys)<=20
    states={}
    for layer in ("BlockLight","SkyLight"):
        h=hashlib.sha256()
        included=0
        for s in sections:
            values=s.get(layer)
            if values is None:continue
            assert isinstance(values,bytes) and len(values)==2048
            h.update(bytes([s["Y"]+5]))
            h.update(values)
            included+=1
        states[layer]=dict(included=included,sha256=h.hexdigest())
    states["tagIsLightOn"]=data.get("isLightOn")
    assert states["tagIsLightOn"]==1 and states["SkyLight"]["included"]>0
    return states

def audit(case):
    m=json.loads((case/"manifest.json").read_text(encoding="utf-8"))
    roundnum=int(case.name.split("-")[0][1:])
    reverse=roundnum%2==0
    assert case.name==f'r{roundnum:02d}-{m["label"]}' and m["mode"]==PAIR[m["label"]]
    assert m["state"]=="passed" and m["scenario"]=="fullqueue" and m["loader"]=="neoforge"
    assert not m["instrumentedProfile"] and m["requestedWorldgenTreatment"]=="vanilla"
    assert m["properties"]["server-ip"]=="127.0.0.1" and m["properties"]["server-port"]==0
    assert m["properties"]["level-name"]=="generated-world" and m["properties"]["level-seed"]==SEED
    assert m["exitCode"]==0 and m["closedSharedWorldTemplateSha256"]==TEMPLATE
    assert sha(case/"eula.txt")==m["unchangedPreExistingEulaSha256"]==EULA
    assert m["approvalReceiptSha256"]=="bb3e23ded637f6412f1047cda28eacc0bf99729ef91e49152db2e8fe929c4e6f"
    assert m['runtime']['javaExeSha256']=="5f6248f9c0f32b38ffaba813819bf3331536a48c7ddc45b18e73acd15a6cf7ef"
    lock=RUNS.parent/"cache"/"neoforge-21.1.227-runtime"/"installed-runtime-lock.json"
    assert sha(lock)=="967686e5e8cc8fb37d80c335341641b77bb7e1b39c4293f51c976640043c5d61"
    assert m["actualRuntimeSha256"]==json.loads(lock.read_text(encoding="utf-8-sig"))["files"]
    assert len(m["mods"])==1
    mod,=m["mods"]
    assert re.fullmatch(r"tachyon-neoforge-[a-f0-9]{7}\.jar",mod["file"])
    assert mod["sha256"]==sha(case/"mods"/mod["file"])==sha(RUNS.parent/"cache"/mod["file"])
    assert m["verifiedLoadedModIds"]==["tachyoncore"] and m["reportSha256"]==sha(case/"report.json")
    assert (m["mode"]=="observer")==("-Dtachyon.benchmarkObserverOnly=true" in m["command"])
    assert {"-Xms4G","-Xmx4G","-XX:+UseG1GC","-Dmax.bg.threads=4","-Dtachyon.fullQueue.probe=true",
            "-Dtachyon.forceVanillaWorldgen=true","-Dtachyon.fullQueue.reverse="+str(reverse).lower(),
            "-Dtachyon.frontier.templateSha256="+TEMPLATE}<=set(m["command"])
    log=(case/"stdout.log").read_text(encoding="utf-8",errors="replace")
    reject_broken_workload(log+"\n"+(case/"stderr.log").read_text(encoding="utf-8",errors="replace"))
    assert "All dimensions are saved" in log and "Starting Minecraft server on 127.0.0.1:0" in log
    assert "NeoForge mod loading, version 21.1.227, for MC 1.21.1" in log
    assert ("OptimizationMixins=0" in log)==(m["mode"]=="observer")
    r=parse_queue(log,m["mode"],reverse)
    assert r==json.loads((case/"report.json").read_text(encoding="utf-8"))
    archive=case/"queue-payloads"
    assert archive.resolve()==archive
    archive.mkdir(exist_ok=True)
    saved=case/"generated-world"
    records=[]
    for cohort in r["cases"]:
        states=[]
        for cell in cohort["full"]:
            x,z=cell["x"],cell["z"]
            target=archive/f"r{x}_{z}.payload"
            assert target.resolve()==target
            if saved.is_dir():
                assert saved.resolve(strict=True)==saved
                blob,_=chunk(saved,x,z)
                if not target.exists():
                    with target.open("xb") as fp:fp.write(blob)
                assert target.read_bytes()==blob
            fp=sha(target)
            data=payload(target,fp)
            assert (data["xPos"],data["zPos"])==(x,z)
            snap=canonical(data)
            states.append(dict(file=target.name,sha256=fp,**snap,lights=lighting(data),
                               sameAsFull=all(cell[k]==v for k,v in snap.items())))
        proof=cohort["receipts"]
        records.append(dict(origin=cohort["origin"],width=proof["width"],chunks=states,
            elapsedNs=proof["elapsedNanos"],overlap=proof["peakActuallyPending"],
            allSavedMatch=all(v["sameAsFull"] for v in states)))
    assert len(list(archive.glob("*.payload")))==32
    hashes={n:sha(case/n) for n in ("manifest.json","stdout.log","stderr.log","report.json","process-samples.json","gc.log")}
    row=dict(scope=GUIDE,mode=m["mode"],round=roundnum,run=case.name,hashes=hashes,records=records)
    once(case/"independent-replay.json",row)
    return m,r,row

def compare(a,b):
    ma,ra,sa=a
    mb,rb,sb=b
    assert all(ma[k]==mb[k] for k in ("mods","properties","loader","actualRuntimeSha256","runtime","launcher"))
    checks=[]
    for ca,cb,xa,xb in zip(ra['cases'],rb['cases'],sa['records'],sb['records'],strict=True):
        assert ca['origin']==cb['origin']==xa['origin']==xb['origin']
        features=ca['features']==cb['features']
        full=ca['full']==cb['full']
        lights=all(a['lights']==b['lights'] for a,b in zip(xa['chunks'],xb['chunks'],strict=True))
        save=xa['allSavedMatch'] and xb['allSavedMatch']
        sameWidth=ca['limit']==cb['limit']
        sameState=features and full and lights and save
        item=dict(origin=ca['origin'],widths=[ca['limit'],cb['limit']],sameWidth=sameWidth,
            sameFeatures=features,sameFull=full,sameSavedLightTags=lights,eachMatchesOwnSave=save,controlledStateMatch=sameState)
        if sameWidth and sameState and ma['mode']!=mb['mode'] and sa['round']==sb['round']:
            item['pairedRawNs']={sa['mode']:xa['elapsedNs'],sb['mode']:xb['elapsedNs']}
        checks.append(item)
    return dict(left=sa['run'],right=sb['run'],checks=checks)

def main():
    if not __debug__:raise RuntimeError("Assertions required")
    ap=argparse.ArgumentParser(description=__doc__)
    ap.add_argument("batch",type=Path)
    batch=ap.parse_args().batch.resolve(strict=True)
    assert batch.parent==RUNS and re.fullmatch("[0-9]{8}T[0-9]{6}Z-[0-9a-f]{8}",batch.name)
    meta=json.loads((batch/"summary.json").read_text(encoding="utf-8"))
    assert meta["kind"]=="controlled-full-queue" and meta["completed"] and meta["rawRequested"] and meta["seed"]==SEED
    assert set(meta["results"])==set(PAIR)
    rounds=meta["results"]["candidate"]["count"]
    assert rounds==meta["results"]["control"]["count"] and rounds in (2,4,6)
    rows=[audit(p) for p in sorted(batch.glob("r*-*")) if p.is_dir() and p.resolve()==p]
    assert [r[2]["run"] for r in rows]==[f"r{i+1:02d}-{label}" for i in range(rounds) for label in sorted(PAIR)]
    temporal=sorted(rows,key=lambda r:r[0]["startedAt"])
    order=[r[0]["label"] for r in temporal[:2]]
    assert set(order)==set(PAIR)
    assert [r[0]["label"] for r in temporal]==[v for i in range(rounds) for v in (order if i%2==0 else order[::-1])]
    for left,right in zip(temporal,temporal[1:]):
        gap=(datetime.fromisoformat(right[0]["startedAt"])-datetime.fromisoformat(left[0]["startedAt"])).total_seconds()
        assert gap>=left[0]["elapsedSecondsWholeRun"]-0.002
    pairs=[compare(a,b) for a,b in combinations(rows,2)]
    m=rows[0][0]
    ok=all(c["controlledStateMatch"] for item in pairs for c in item["checks"])
    verdict=dict(scope=GUIDE,jar=m["mods"][0],summarySha256=sha(batch/"summary.json"),
        allStatesEqual=ok,rows=[r[2] for r in rows],pairs=pairs,
        ranking="NONE. Stage receipts only; pinned private native entry point, not competitor or production timing.")
    once(batch/"queue-comparison.json",verdict)
    for row in verdict["rows"]:print(row["run"],[(r["origin"],r["width"],r["overlap"],r["elapsedNs"],r["allSavedMatch"]) for r in row["records"]])
    print("All pairs same FEATURES/FULL/closed contents and saved light arrays?",ok)
    if not ok:raise SystemExit("Not equivalent; do not score")

if __name__=="__main__":main()
