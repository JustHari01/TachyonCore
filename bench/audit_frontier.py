"""Unscored A/B order and fixed-halo probes. Keep complete stage snapshots and compare saved cells."""
from pathlib import Path
from collections import defaultdict
import argparse,hashlib,json,re
from audit_neo_persistence import payload,sha
from compare_saved_frontier import chunk,entries,palette_compare

SEED=20261216999
TEMPLATE="fcfdcfe0976436a869ded6bf542491d7d39efe33c15ec3d0160267efeccc25f0"
TARGETS=[(120,139),(121,139),(120,138),(121,138)]
PHASES=["CARVERS","FEATURES","FULL"]
RUNS=Path(__file__).resolve().parent/"runs"
EULA="64a220d44851dbdf304e017ba17f99e7ea996a5bbe75b6b08d10fa5bcfbde2a1"

def allowed_order(label,mode,fixed):
    return ((label in ("A","B") and mode=="observer") or
            (fixed and label in ("Aactive","Bactive") and mode=="active"))

def parse_observations(text,label,mode="observer",fixed=False):
    if not __debug__ or not allowed_order(label,mode,fixed):
        raise ValueError("Only explicit pinned cases permitted")
    order=label[0]
    by=defaultdict(list)
    for kind,raw in re.findall(r"\[TachyonFrontierProbe\] (CONFIG|RESULT|TRACE|STAGE) (\{[^\r\n]*\})",text):
        by[kind].append(json.loads(raw))
    if len(by["RESULT"])!=1 or not by["RESULT"][0].get("ok"):
        raise ValueError("Unsuccessful controlled generation: "+str(by["RESULT"]))
    config,=by["CONFIG"]
    result,=by["RESULT"]
    assert config["seed"]==result["seed"]==SEED and config["order"]==result["order"]==order
    assert config.get("fixedHalo",False) is fixed and config.get("observer",True) is (mode=="observer")
    if fixed:assert "observer" in config and "fixedHalo" in config
    assert config["backgroundWorkers"]==1 and config["templateSha256"]==TEMPLATE
    assert [tuple(v) for v in config["requests"]]==(TARGETS if order=="A" else TARGETS[::-1])
    assert config["featureTraceUnion"]==[119,137,122,140] and config["featureTraceCenter"]==[120,139]
    assert result["state"]=="CAPTURED" and result["forcedVanilla"] and result["shutdown"]=="requested"
    assert result["completed"]==4 and result["stageRecords"]==3 and result["traceEvents"]==len(by["TRACE"])
    assert [s["stage"] for s in by["STAGE"]]==PHASES
    for stage in by["STAGE"]:
        assert config["worldTime"]==stage["worldTime"] and config["tick"]==stage["tick"]
        assert stage["encoding"]=="v1-y-z-x-name-state-nul"
        assert [(c["x"],c["z"]) for c in stage["chunks"]]==TARGETS
        for c in stage["chunks"]:
            assert c["minY"]==-64 and c["blockCells"]==24*4096 and c["quartBiomeCells"]==24*64
            assert all(re.fullmatch("[0-9a-f]{64}",c[k]) for k in ("blocksSha256","biomesSha256"))
            assert c["status"].split(":")[-1].upper()==stage["stage"]
    pending={}
    seen=set()
    for i,row in enumerate(by["TRACE"]):
        x,z=key=row["x"],row["z"]
        assert 119<=x<=122 and 137<=z<=140 and row["seq"]==i+1
        assert row["witnessHalo"]==(abs(x-120)<=1 and abs(z-139)<=1)
        assert row["phase"] in ("FEATURES","FULL") and row["thread"]
        if row["edge"]=="enter":
            assert key not in pending and key not in seen
            pending[key]=row["thread"]
        else:
            assert row["edge"]=="return" and pending.pop(key)==row["thread"]
            seen.add(key)
    assert not pending and set(TARGETS)<=seen
    if fixed:
        assert [(v["phase"],v["x"],v["z"],v["edge"]) for v in by["TRACE"]]==[
            ("FEATURES",x,z,edge) for x in range(119,123) for z in range(137,141)
            for edge in ("enter","return")]
        for enter,exit in zip(by["TRACE"][::2],by["TRACE"][1::2],strict=True):
            assert re.fullmatch("Worker-Main-[1-9][0-9]*",enter["thread"]) and enter["thread"]==exit["thread"]
            assert type(enter["threadId"]) is int and enter["threadId"]==exit["threadId"]>0
    assert not re.search(r"\[[^\]\r\n]*/(?:ERROR|FATAL)\]|logged in with entity id",text)
    return dict(mcVersion="1.21.1",probe=config,observations=by["STAGE"],trace=by["TRACE"],result=result)

def canonical(data):
    assert data["DataVersion"]==3955 and data["Status"]=="minecraft:full"
    sections={s["Y"]:s for s in data["sections"] if "block_states" in s}
    assert sorted(sections)==list(range(-4,20))
    out=dict(x=data["xPos"],z=data["zPos"])
    for kind,name in (("block_states","blocksSha256"),("biomes","biomesSha256")):
        digest=hashlib.sha256()
        for sy in sorted(sections):
            pal,packed,width,count=entries(sections[sy],kind)
            if kind=="block_states":
                pal=[block+("["+",".join(k+"="+v for k,v in props)+"]" if props else "") for block,props in pal]
            values=[(s+"\0").encode("utf-8") for s in pal]
            if not width:
                digest.update(values[0]*count)
            else:
                per_word=64//width
                mask=(1<<width)-1
                digest.update(b"".join(values[(packed[cell//per_word]>>(cell%per_word*width))&mask] for cell in range(count)))
        out[name]=digest.hexdigest()
    return out

def once(p,obj):
    assert p.resolve()==p
    if p.exists():
        assert json.loads(p.read_text(encoding="utf-8"))==obj
    else:
        with p.open("x",encoding="utf-8") as f: json.dump(obj,f,indent=2)

def audit(case):
    m=json.loads((case/"manifest.json").read_text(encoding="utf-8"))
    fixed="-Dtachyon.frontier.fixedHalo=true" in m["command"]
    assert m["state"]=="passed" and allowed_order(m["label"],m["mode"],fixed) and m["scenario"]=="frontier" and m["loader"]=="neoforge"
    assert m["properties"]["server-ip"]=="127.0.0.1" and m["properties"]["level-name"]=="generated-world"
    assert m["exitCode"]==0 and m["closedSharedWorldTemplateSha256"]==TEMPLATE and sha(case/"eula.txt")==EULA
    assert len(m["mods"])==1 and m["mods"][0]["sha256"]==sha(case/"mods"/m["mods"][0]["file"])
    assert m["verifiedLoadedModIds"]==["tachyoncore"] and m["reportSha256"]==sha(case/"report.json")
    assert (m["mode"]=="observer")==("-Dtachyon.benchmarkObserverOnly=true" in m["command"])
    assert {"-Dmax.bg.threads=1","-Dtachyon.frontier.probe=true","-Dtachyon.forceVanillaWorldgen=true",
            "-Dtachyon.frontier.order="+m["label"][0],
            "-Dtachyon.frontier.templateSha256="+TEMPLATE}<=set(m["command"])
    log=(case/"stdout.log").read_text(encoding="utf-8",errors="replace")
    assert "All dimensions are saved" in log and "Starting Minecraft server on 127.0.0.1:0" in log
    assert "NeoForge mod loading, version 21.1.227, for MC 1.21.1" in log
    assert ("OptimizationMixins=0" in log)==(m["mode"]=="observer")
    r=parse_observations(log,m["label"],m["mode"],fixed)
    assert r==json.loads((case/"report.json").read_text(encoding="utf-8"))
    obs=[]
    all_data=[]
    archive=case/"frontier-payloads"
    assert archive.resolve()==archive
    archive.mkdir(exist_ok=True)
    saved=case/"generated-world"
    for i,(x,z) in enumerate(TARGETS):
        target=archive/f"r{x}_{z}.payload"
        assert target.resolve()==target
        if saved.is_dir():
            blob,_=chunk(saved,x,z)
            if not target.exists():
                with target.open("xb") as f:f.write(blob)
            assert target.read_bytes()==blob
        digest=sha(target)
        data=payload(target,digest)
        assert (data["xPos"],data["zPos"])==(x,z)
        data_hashes=canonical(data)
        keys=r["observations"][-1]["chunks"][i]
        obs.append(dict(file=target.name,hash=digest,**data_hashes,
                        exactFullBoth=all(k==keys[name] for name,k in data_hashes.items())))
        all_data.append(data)
    hashes={n:sha(case/n) for n in ("manifest.json","stdout.log","stderr.log","report.json","process-samples.json","gc.log")}
    status=dict(label=m["label"],run=case.name,scope="Untimed 2x2 cold observer, not a speed/capacity test",hashes=hashes,
                saved=obs,allPersistedEqualToFull=all(d["exactFullBoth"] for d in obs))
    if fixed:
        status.update(mode=m["mode"],scope="Untimed 2x2 cold fixed vanilla feature halo, not a speed/capacity test",
                      requestedBgLimit=1,observedFeatureThreadIds=sorted({v['threadId'] for v in r['trace']}))
    once(case/"independent-replay.json",status)
    print(case.name,"all FULL match saved?",status["allPersistedEqualToFull"])
    return m,r,status,all_data

def compare(a,b):
    ma,ra,sa,da=a
    mb,rb,sb,db=b
    assert all(ma[k]==mb[k] for k in ("mods","properties","loader","actualRuntimeSha256","runtime","launcher"))
    assert ra['probe']['worldTime']==rb['probe']['worldTime'] and ra['probe']['tick']==rb['probe']['tick']
    diffs={}
    for i,stage in enumerate(PHASES):
        diffs[stage]={}
        for field in ("blocksSha256","biomesSha256"):
            diffs[stage][field]=[pos for j,pos in enumerate(TARGETS)
                if ra["observations"][i]["chunks"][j][field]!=rb["observations"][i]["chunks"][j][field]]
    persisted={}
    for kind in ("block_states","biomes"):
        count=0
        examples=[]
        for pos,left,right in zip(TARGETS,da,db):
            aa={s["Y"]:s for s in left["sections"] if "block_states" in s}
            bb={s["Y"]:s for s in right["sections"] if "block_states" in s}
            for sy in sorted(aa):
                delta,detail=palette_compare(aa[sy],bb[sy],pos,sy,kind)
                count+=delta
                examples+=detail[:4-len(examples)]
        persisted[kind]=dict(differentCells=count,examples=examples)
    sequence=lambda r:[(t["phase"],t["edge"],t["x"],t["z"]) for t in r["trace"]]
    return dict(a=sa["run"],b=sb["run"],sameRequestOrder=sa["label"][0]==sb["label"][0],
                sameTracedFeatureOrder=sequence(ra)==sequence(rb),
                sameThreadAndTrace=ra["trace"]==rb["trace"],stageHashDifferences=diffs,saved=persisted)

def main():
    if not __debug__:raise RuntimeError("Assertions required")
    ap=argparse.ArgumentParser(description=__doc__)
    ap.add_argument('batch',type=Path)
    batch=ap.parse_args().batch.resolve(strict=True)
    assert batch.parent==RUNS and re.fullmatch(r"[0-9]{8}T[0-9]{6}Z-[0-9a-f]{8}",batch.name)
    summary=json.loads((batch/"summary.json").read_text(encoding="utf-8"))
    assert summary["kind"] in ("frontier-order-only","frontier-fixed-halo") and summary["completed"]
    rows=[audit(p) for p in sorted(batch.glob('r*-*')) if p.is_dir() and p==p.resolve()]
    assert len(rows)>=2 and len(rows)==sum(v["count"] for v in summary["results"].values())
    assert all(r[1]["probe"].get("fixedHalo",False)==(summary["kind"]=="frontier-fixed-halo") for r in rows)
    pairs=[compare(a,b) for i,a in enumerate(rows) for b in rows[i+1:]]
    result=dict(scope="No throughput verdict. Four far chunks only; no claim of global seed determinism.",
        rows=[r[2] for r in rows],pairs=pairs,summary=sha(batch/"summary.json"))
    once(batch/"frontier-comparison.json",json.loads(json.dumps(result)))
    for p in pairs:
        print(p["a"],p["b"],"trace alike?",p["sameTracedFeatureOrder"],"different state cells",p["saved"]["block_states"]["differentCells"])

if __name__=="__main__": main()
