#!/usr/bin/env python3
"""Real, bounded TCP smoke for one process-owned NeoForge 1.21.1 loopback server; not a stress test."""
from pathlib import Path
from datetime import datetime, timezone
import argparse
import gzip
import hashlib
import json
import math
import os
import re
import shutil
import socket
import subprocess
import time
import uuid

BENCH=Path(__file__).resolve().parent
CACHE=BENCH/"cache"
RUNS=BENCH/"runs"
JAR_RE=re.compile(r"tachyon-neoforge-[0-9a-f]{7}\.jar")
LOADER="21.1.227"
PINNED_CLIENT_LOCK="cfaa07ab0d8a5bf7274814e9ac9fb72d2296aa616b1cd98ffc2df55b84139ef5"
PINNED_WORLD="fcfdcfe0976436a869ded6bf542491d7d39efe33c15ec3d0160267efeccc25f0"
FIXTURE="tcp-smoke-20261217T045056Z-f3e77276"
VIEW="VIEW4_FULL_109"

def sha(p):
    with p.open("rb") as f:
        return hashlib.file_digest(f,"sha256").hexdigest()

def dump(path,value):
    tmp=path.with_suffix(".json.pending")
    tmp.write_text(json.dumps(value,indent=2)+"\n",encoding="utf-8")
    os.replace(tmp,path)

def wait_until(description, check, process, timeout):
    deadline=time.monotonic()+timeout
    while time.monotonic()<deadline:
        value=check()
        if value:
            return value
        if process.poll() is not None:
            raise RuntimeError(f"{description}: process exited {process.returncode}")
        time.sleep(0.15)
    raise TimeoutError(description)

def local_port():
    with socket.socket(socket.AF_INET,socket.SOCK_STREAM) as probe:
        probe.bind(("127.0.0.1",0))
        return probe.getsockname()[1]

def check_clients(records,full=False):
    # Configuration, active PLAY, observed world data, and actual motion are
    # independent. A TCP connection or "login" event alone is not success.
    names=[f"TCNet{i:02d}" for i in range(8)]
    if [x.get("name") for x in records]!=names:
        raise ValueError("Missing or repeated loopback identities")
    for i, rec in enumerate(records):
        if not (0 in rec.get("configurationPongs",[])
                and "configuration" in rec.get("states",[]) and "play" in rec["states"]
                and rec.get("login") and rec.get("position") and rec.get("stillInPlay")
                and rec.get("playLoginMs",0)>rec.get("connectedMs",0)>0):
            raise ValueError("No valid CONFIGURATION to PLAY receipt for "+rec["name"])
        if not (rec.get("teleportsAcknowledged",0)>0 and rec.get("chunks",0)>0 and rec.get("uniqueRecipes")==1290
                and 0<sum(rec.get("acknowledgedBatches",[]))<=rec["chunks"]
                and rec.get("bytesRead",0)>0 and rec.get("bytesWritten",0)>0 and rec.get("movesSent")==8):
            raise ValueError("Missing world, teleport or movement receipt for "+rec["name"])
        target={"x":(1.5 if full else 0.5)+(i%4-1.5)*0.9,"y":220,"z":0.5+(i//4-0.5)*0.9}
        if not all(abs(rec["target"][k]-v)<1e-9 for k,v in target.items()):
            raise ValueError("Incorrect movement target")
        if full:
            # Independently recompute the exact 1.21.1 ChunkTrackingView radius FOUR, including border.
            expected=set()
            for x in range(-5,6):
                for z in range(-5,6):
                    near=max(0,min(abs(x),abs(z))-1)
                    far=max(0,max(abs(x),abs(z))-2)
                    if near*near+far*far<16: expected.add((x,z))
            frames=rec.get("viewFrames",[])
            if (len(expected)!=109 or len(frames)!=109 or rec["chunks"]!=109 or
                {(f["x"],f["z"]) for f in frames}!=expected or
                not all(isinstance(s,int) and s>0 for s in rec["acknowledgedBatches"]) or
                sum(rec["acknowledgedBatches"])!=109 or not rec.get("viewCompleteMs",0)>rec["playLoginMs"]):
                raise ValueError("Incomplete distinct initial view or ACK drain for "+rec["name"])
            for f in frames:
                if not (100<=f["sectionLength"]<f["packetLength"]<=8388608
                        and all(re.fullmatch("[a-f0-9]{64}",f.get(k,"")) for k in ("sectionSha256","packetSha256"))):
                    raise ValueError("Missing directional chunk frame proof")
    return names

def check_echo(records):
    """8 x 8 same-host PLAY request/echo; not movement acknowledgement, baseline ping or WAN."""
    if len(records)!=8:raise ValueError("Wrong peer count for PLAY echo")
    def valid(v):
        return type(v) in (float,int) and math.isfinite(v) and v>0
    timings=[]
    for i,row in enumerate(records):
        if row.get("name")!=f"TCNet{i:02d}" or row.get("movesSent")!=8 or len(row.get("echo",[]))!=8:
            raise ValueError("Expected eight matched PLAY echo steps per peer")
        before=row.get("beforeMovesMs")
        if (not all(valid(v) for v in (before,row.get("playLoginMs"),row.get("viewCompleteMs")))
                or not row["playLoginMs"]<row["viewCompleteMs"]<=before):
            raise ValueError("Incomplete world view before movement")
        for key in ("bytesWritten","bytesRead"):
            start=row.get(key+"BeforeMoves")
            if type(start)!=int or type(row.get(key))!=int or not 0<start<row[key]:
                raise ValueError("Missing client socket progress during PLAY echo")
        previous=None
        previous_reply=None
        for step,packet in enumerate(row["echo"]):
            expected=str(0x5a43000000000000+(i<<8)+step)
            if (type(packet.get("step"))!=int or packet.get("step")!=step
                    or packet.get("sentId")!=expected or packet.get("receivedId")!=expected):
                raise ValueError("Duplicate or unmatched PLAY echo")
            sent,received,rtt=[packet.get(k) for k in ("sentMs","receivedMs","roundTripMs")]
            if (not all(valid(v) for v in (sent,received,rtt)) or not before<=sent<received
                    or (previous is not None and (sent<=previous or received<previous_reply))
                    or abs((received-sent)-rtt)>1e-6):
                raise ValueError("Invalid client monotonic PLAY echo timing")
            previous=sent
            previous_reply=received
            timings.append(rtt)
    def summary(values):
        ordered=sorted(values)
        return dict(n=len(ordered),minMs=ordered[0],p50Ms=ordered[math.floor(.5*len(ordered))],
            p95Ms=ordered[math.floor(.95*len(ordered))],maxMs=ordered[-1])
    return dict(protocol="PLAY_ECHO_V1",scope="Local application round trip only, not movement ACK or WAN",
        roundTrips=summary(timings),playLogin=summary([x["playLoginMs"] for x in records]),
        fullView=summary([x["viewCompleteMs"] for x in records]),
        inboundSocketBytesAtBarrier=sum(x["bytesReadBeforeMoves"] for x in records),
        outgoingSocketBytesAtBarrier=sum(x["bytesWrittenBeforeMoves"] for x in records))

def check_frozen_view(text):
    matches=re.findall(r"\[TachyonFrozenView\] (start|stop) serverTick=(\d+) worldTime=(\d+) frozen=(true|false) initialTime=(\d+)",text)
    if len(matches)!=2:
        raise ValueError("Expected one frozen start and one frozen stop")
    (a,t0,v0,f0,i0),(b,t1,v1,f1,i1)=matches
    if not (a=="start" and b=="stop" and int(t0)==0<int(t1) and v0==v1==i0==i1 and f0==f1=="true"):
        raise ValueError("The frozen fixture advanced or has no player/network ticks")
    return dict(worldTime=int(v0),serverTicks=int(t1))

def check_decode_log(text):
    # protodef@FullPacketParser can log and silently drop a packet, then return success.
    if re.search(r"PartialReadError|partial packet|Parse error|Error:|non-exhaustive decode",text,re.I):
        raise ValueError("Incomplete or invalid packet decoding on synthetic TCP peer")

def check_offline_player_saves(world, records):
    from audit_neo_persistence import nbt
    # Recompute the deterministic Java offline UUID only for our own synthetic names.
    observed=[]
    for rec in records:
        name=rec["name"]
        uid=uuid.UUID(bytes=hashlib.md5(("OfflinePlayer:"+name).encode("ascii")).digest(),version=3)
        path=world/"playerdata"/(str(uid)+".dat")
        data=nbt(gzip.decompress(path.read_bytes()))
        if data["DataVersion"]!=3955 or data["Dimension"]!="minecraft:overworld":
            raise ValueError("Incorrect persisted dimension/data version")
        got=data["Pos"]
        if len(got)!=3 or not all(abs(got[i]-rec["target"][k])<0.065 for i,k in enumerate("xyz")):
            raise ValueError(f"Saved position differs for {name}: {got}")
        observed.append({"name":name,"position":got,"sha256":sha(path),"uuid":str(uid)})
    return observed

def main():
    if not __debug__:
        raise RuntimeError("Run without -O: safety assertions are required")
    ap=argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--existing-eula",type=Path,required=True)
    ap.add_argument("--jar",type=Path,required=True)
    ap.add_argument("--sha256",required=True)
    ap.add_argument("--lab-slot",action="store_true",required=True)
    ap.add_argument("--template-only",action="store_true",help="Create and close one clean, no-client seeded benchmark world")
    ap.add_argument("--full-view",action="store_true",help="Clone pinned donor; require all 109 initial chunks, all ACKs, then move in chunk zero")
    ap.add_argument("--freeze-before-play",action="store_true",help="Separate correctness probe: hold game time on the disposable clone")
    ap.add_argument("--hotpath",action="store_true",help="Exercise the declared standalone worker lookup, partition and POI treatment")
    ap.add_argument("--echo",action="store_true",help="8 matched PLAY request/response exchanges per client, after full view")
    ap.add_argument("--local-opt",action="append",default=[],choices=("orderedSlots","moveCoords","gateIteration","lazyHybrid"),
                    help="Exercise the same candidate switches as the isolated game canary")
    ap.add_argument("--observer",action="store_true",help="Disable all Tachyon optimizations for a matched TCP control")
    ap.add_argument("--memo",action="store_true",help="Exercise the opt-in bounded repeated-frame path on this active server")
    a=ap.parse_args()
    if a.memo and (a.observer or a.template_only):
        ap.error("The compression experiment requires an active build with real loopback clients")
    if a.template_only and a.full_view:
        ap.error("Full-view clients cannot create a template")
    if a.freeze_before_play and not a.full_view:
        ap.error("Freeze requires the pinned full-view clone")
    if a.hotpath and (not a.full_view or not a.memo or a.observer):
        ap.error("Hotpath requires a standalone candidate with complete view and memo")
    if a.echo and not a.full_view:ap.error("PLAY echo requires 109 distinct full-view coordinates")
    if a.local_opt and (not a.hotpath or not a.echo or len(a.local_opt)!=len(set(a.local_opt))):
        ap.error("Local opt-ins only on a unique full-view hotpath candidate with echo")
    jar=a.jar.resolve(strict=True)
    assert jar.parent==CACHE.resolve() and JAR_RE.fullmatch(jar.name) and sha(jar)==a.sha256
    accept=a.existing_eula.resolve(strict=True)
    assert BENCH.parent not in accept.parents and accept.name=="eula.txt"
    receipt=accept.with_name("approval.json")
    authorization=json.loads(receipt.read_text(encoding="utf-8-sig"))
    assert sha(accept)==authorization["acceptedSha256"] and authorization["serverBind"]=="127.0.0.1:0"
    assert authorization["publicHost"] is False and LOADER in authorization["scope"]
    assert "eula=true" in accept.read_text(encoding="utf-8-sig").splitlines()
    runtime=CACHE/f"neoforge-{LOADER}-runtime"
    rt_lock=runtime/"installed-runtime-lock.json"
    assert sha(rt_lock)==authorization["pinnedRuntimeLockSha256"]
    nf=json.loads(rt_lock.read_text(encoding="utf-8"))
    if not a.template_only:
        assert sha(CACHE/"tcp-client-v1.68.0/package-lock.json")==PINNED_CLIENT_LOCK
    RUNS.mkdir(exist_ok=True)
    if shutil.disk_usage(RUNS).free < 3 * 1024**3:
        raise RuntimeError("Insufficient isolated scratch space")
    lock=RUNS/"exclusive.lock"
    with lock.open("x",encoding="ascii") as fd: fd.write(str(os.getpid()))
    try:
        work=RUNS/("tcp-smoke-"+datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%SZ")+"-"+uuid.uuid4().hex[:8])
        work.mkdir()
        print("Evidence:",work,flush=True)
        for name,want in nf["files"].items():
            p=(runtime/name).resolve(strict=True)
            p.relative_to(runtime.resolve())
            assert sha(p)==want,name
        shutil.copytree(runtime/"libraries",work/"libraries")
        (work/"mods").mkdir()
        shutil.copy2(jar,work/"mods"/jar.name)
        (work/"config").mkdir()
        (work/"config/fml.toml").write_text("versionCheck = false\n",encoding="ascii")
        shutil.copyfile(accept,work/"eula.txt")
        assert sha(work/"eula.txt")==authorization["acceptedSha256"]
        port=local_port()
        props={"server-ip":"127.0.0.1","server-port":port,"online-mode":"false","enforce-secure-profile":"false",
               "enable-rcon":"false","enable-query":"false","gamemode":"creative","force-gamemode":"true",
               "allow-flight":"true","spawn-protection":0,"difficulty":"peaceful","view-distance":4,
               "simulation-distance":4,"level-name":"generated-tcp-world","level-seed":20261216999}
        if a.full_view:
            origin=RUNS/FIXTURE
            source=origin/props['level-name']
            report=origin/'template-evidence.json'
            assert origin.resolve()==origin and source.resolve()==source and sha(report)==PINNED_WORLD
            fixture=json.loads(report.read_text(encoding="utf-8"))
            assert fixture["nativeClients"]==0 and fixture["savedAndJvmClosed"] and fixture["seed"]==props['level-seed']
            assert fixture["authorizedFixtureSha256"]==sha(accept) and len(fixture["persistedFullHubChunkRecordsSha256"])==121
            def verified_files(folder):
                if not folder.resolve()==folder or any(p.resolve()!=p for p in folder.rglob("*")):
                    raise ValueError("Nested reparse or path drift in temporary clone")
                return {p.relative_to(folder).as_posix():sha(p) for p in folder.rglob('*') if p.is_file() and p.name!='session.lock'}
            assert verified_files(source)==fixture["files"]
            target=work/props['level-name']
            shutil.copytree(source,target,ignore=shutil.ignore_patterns("session.lock"))
            assert verified_files(target)==fixture["files"]
        (work/"server.properties").write_text("".join(f"{k}={v}\n" for k,v in props.items()),encoding="ascii")
        nf_args=f"libraries/net/neoforged/neoforge/{LOADER}/win_args.txt"
        args=["java","-Xms4G","-Xmx4G","-XX:+UseG1GC","-Djava.awt.headless=true","-Dtachyon.forceVanillaWorldgen=true","-Xlog:gc*:file=gc.log:uptimemillis,level,tags",
              "-Dhttp.proxyHost=127.0.0.1","-Dhttp.proxyPort=9","-Dhttps.proxyHost=127.0.0.1","-Dhttps.proxyPort=9",
              "@"+nf_args,"nogui"]
        if a.observer:
            args.insert(1,"-Dtachyon.benchmarkObserverOnly=true")
        if a.memo:
            args[1:1]=["-Dtachyon.chunkDeflateMemo=true","-Dtachyon.memoReceipt=true"]
        if a.freeze_before_play:
            args.insert(1,"-Dtachyon.tcp.frozenView="+PINNED_WORLD)
        if a.hotpath:
            args[1:1]=["-Dtachyon.chunkThreadGate=true","-Dtachyon.secondaryPoi=true","-Dtachyon.partitionMemo=true"]
        args[1:1]=["-Dtachyon."+v+"=true" for v in sorted(a.local_opt)]
        metadata={"state":"booting","observer":a.observer,
                  "initialViewProof":VIEW if a.full_view else None,"donorSha256":PINNED_WORLD if a.full_view else None,
                  "deflateMemoRequested":a.memo,
                  "tickFreeze":a.freeze_before_play,
                  "hotpathRequested":a.hotpath,
                  "localOpts":sorted(a.local_opt),"echoProtocol":"PLAY_ECHO_V1" if a.echo else None,
                  "scope":"shared closed baseline world; no clients" if a.template_only else "8 legitimate synthetic vanilla-protocol clients over native loopback TCP",
                  "isBenchmarkTemplate":a.template_only,
                  "gameVersion":"1.21.1","neoForgeVersion":LOADER,"host":"127.0.0.1","port":port,"clients":0 if a.template_only else 8,
                  "clientSourceSha256":sha(BENCH/"loopback_clients.cjs"),"launcherSourceSha256":sha(Path(__file__)),
                  "recipeRegistryAdapterSha256":sha(BENCH/"recipe_protocol_767.cjs"),
                  "modSha256":a.sha256,"mod":jar.name,"clientLockSha256":PINNED_CLIENT_LOCK,
                  "runtimeLockSha256":sha(rt_lock),"acceptedFixtureSha256":sha(accept),"approvalReceiptSha256":sha(receipt),
                  "argv":args,"serverProperties":props,"requestedWorldgenTreatment":"vanilla"}
        dump(work/"manifest.json",metadata)
        flags=subprocess.CREATE_NO_WINDOW if os.name=="nt" else 0
        env={k:v for k,v in os.environ.items() if k not in ("JAVA_TOOL_OPTIONS","_JAVA_OPTIONS","JDK_JAVA_OPTIONS","NODE_OPTIONS")}
        server=None
        client=None
        so=work/"stdout.log"; se=work/"stderr.log"; co=work/"tcp-clients.log"
        def readlog():
            return so.read_text(encoding="utf-8",errors="replace")
        def send(cmd):
            assert server is not None and server.stdin is not None
            server.stdin.write((cmd+"\n").encode("ascii"))
            server.stdin.flush()
        saved=False
        try:
            with so.open("xb") as out,se.open("xb") as err,co.open("xb") as tcp_log:
                server=subprocess.Popen(args,cwd=work,env=env,stdout=out,stderr=err,stdin=subprocess.PIPE,creationflags=flags)
                metadata["javaPid"]=server.pid
                wait_until("server readiness",lambda: "For help, type" in readlog(),server,120)
                log=readlog()
                assert f"Starting Minecraft server on 127.0.0.1:{port}" in log
                assert f"NeoForge mod loading, version {LOADER}, for MC 1.21.1" in log
                assert ("OptimizationMixins=0" in log)==a.observer
                if a.template_only:
                    send("gamerule doMobSpawning false")
                    send("forceload add -80 -80 95 95")
                    targets={(x,z) for x in range(-5,6) for z in range(-5,6)}
                    marker=re.compile(r"\[Server\] TC_TEMPLATE_(-?\d+)_(-?\d+)")
                    limit=time.monotonic()+75
                    while True:
                        done={(int(x),int(z)) for x,z in marker.findall(readlog())}
                        missing=targets-done
                        if not missing: break
                        if time.monotonic()>=limit or server.poll() is not None:
                            raise TimeoutError(f"Template FULL load not observed for {len(missing)} chunks")
                        for x,z in sorted(missing):
                            send(f"execute if loaded {16*x} 64 {16*z} run say TC_TEMPLATE_{x}_{z}")
                        time.sleep(2.5)
                    send("save-all flush")
                    wait_until("template save acknowledgement",lambda:"Saved the game" in readlog(),server,30)
                    saved=True
                    metadata.update({"state":"passed","closedSeededWorldExpected":True,"loadedHubChunksObserved":121})
                else:
                    if a.full_view:
                        if a.freeze_before_play:
                            wait_until("pre-tick freeze of the disposable clone",lambda:
                                re.search(r"\[TachyonFrozenView\] start serverTick=0 worldTime=\d+ frozen=true",readlog()),server,10)
                        send("gamerule randomTickSpeed 0")
                        send("gamerule doWeatherCycle false")
                        send("gamerule doDaylightCycle false")
                    send("setworldspawn 0 220 0")
                    send("gamerule spawnRadius 0")
                    send("gamerule doMobSpawning false")
                    send("fill -3 219 -3 3 219 3 minecraft:stone")
                    send("say TC_TCP_SETUP_COMPLETE")
                    wait_until("verified fresh level fixture setup",
                        lambda: "TC_TCP_SETUP_COMPLETE" in readlog() and re.search(r"filled 49 blocks?",readlog(),re.I),server,20)
                    metadata["state"]="ready-for-local-clients"
                    dump(work/"manifest.json",metadata)
                    client=subprocess.Popen(["node",str(BENCH/"loopback_clients.cjs"),str(work)],cwd=work,env=env,
                        stdout=tcp_log,stderr=subprocess.STDOUT,stdin=subprocess.DEVNULL,creationflags=flags)
                    evidence_file=work/"client-evidence.json"
                    wait_until("8 combined TCP admissions + chunk deliveries",evidence_file.is_file,client,60)
                    records=json.loads(evidence_file.read_text(encoding="utf-8"))["records"]
                    names=check_clients(records,a.full_view)
                    if a.echo:metadata["echoProof"]=check_echo(records)
                    for i,rec in enumerate(records):
                        t=rec["target"]
                        send(f"execute positioned {t['x']:.3f} {t['y']} {t['z']:.3f} if entity @a[name={rec['name']},distance=..0.065] run say TC_TCP_POS_{rec['name']}")
                    def accepted_positions():
                        lines=readlog()
                        matches=set(re.findall(r"\[Server\] TC_TCP_POS_(TCNet\d\d)",lines))
                        return matches if matches==set(names) else None
                    matched=wait_until("server-side coherent positions for all 8 clients",accepted_positions,server,15)
                    assert len(matched)==8
                    (work/"stop-clients").touch(exist_ok=False)
                    if client.wait(timeout=9)!=0:
                        raise RuntimeError("client observed a failed or interrupted connection")
                    check_decode_log(co.read_text(encoding="utf-8",errors="replace"))
                    send("save-all flush")
                    wait_until("server save acknowledgement",lambda:"Saved the game" in readlog(),server,30)
                    saved=True
                    metadata.update({"state":"passed","movedAndConfirmed":8,"totalReceivedChunkPackets":sum(x["chunks"] for x in records),
                        "totalRxBytes":sum(x["bytesRead"] for x in records),"totalTxBytes":sum(x["bytesWritten"] for x in records),
                        "clientEvidenceSha256":sha(evidence_file),"serverPositions":sorted(matched)})
        except Exception as e:
            metadata.update({"state":"failed","reason":repr(e)})
            raise
        finally:
            if client and client.poll() is None:
                client.terminate(); client.wait(timeout=10)
            if server and server.poll() is None:
                try:
                    send("stop")
                    server.wait(timeout=45)
                except (BrokenPipeError,subprocess.TimeoutExpired):
                    server.terminate(); server.wait(timeout=10)
                    metadata.update({"state":"failed","reason":"No graceful stop; preserve generated world"})
            metadata["saveInWorldAcknowledged"]=saved
            metadata["serverExit"]=server.returncode if server else None
            metadata["shutdownAllDimensionsSaved"]="All dimensions are saved" in readlog() if so.exists() else False
            if metadata["serverExit"]!=0 or not metadata["shutdownAllDimensionsSaved"] or not saved:
                metadata["state"]="failed"
            if metadata["state"]=="passed" and not a.template_only:
                try:
                    if re.search(r"\[[^\]\n]*/(?:ERROR|FATAL)\]|EncoderException|DecoderException|moved too quickly|moved wrongly",readlog(),re.I):
                        raise ValueError("Server log shows protocol, movement or game errors")
                    metadata["offlineSavedPositions"]=check_offline_player_saves(work/props["level-name"],records)
                    if a.freeze_before_play:
                        metadata["freezeEvidence"]=check_frozen_view(readlog())
                    if a.memo:
                        proof=re.findall(r"\[TachyonDeflate\] publications=(\d+) hits=(\d+) remainingBeforeStop=(\d+)",readlog())
                        if len(proof)!=1:
                            raise ValueError("Missing unique bounded memo shutdown evidence")
                        publications,hits,remaining=map(int,proof[0])
                        if remaining>10*1024*1024 or hits>metadata["totalReceivedChunkPackets"]:
                            raise ValueError("Incorrectly attributable cache data")
                        metadata["deflateMemoEvidence"]={"publications":publications,"hits":hits,
                            "remainingBeforeStop":remaining,"pathExercised":hits>0}
                except Exception as e:
                    metadata.update({"state":"failed","reason":repr(e)})
            dump(work/"manifest.json",metadata)
        if metadata["state"]=="passed" and a.template_only:
            from audit_neo_persistence import nbt
            from compare_saved_frontier import chunk
            world=work/props["level-name"]
            allHub={}
            for x in range(-5,6):
                for z in range(-5,6):
                    data,replay=chunk(world,x,z)
                    assert replay["DataVersion"]==3955
                    allHub[f"{x},{z}"]=hashlib.sha256(data).hexdigest()
            assert nbt(gzip.decompress((world/"level.dat").read_bytes()))["Data"]["WorldGenSettings"]["seed"]==props["level-seed"]
            dirs=[path for path in world.rglob("*") if path.is_dir()]
            assert not any(p.is_symlink() for p in dirs)
            files={p.relative_to(world).as_posix():sha(p) for p in sorted(world.rglob("*"))
                   if p.is_file() and p.name!="session.lock"}
            manifest={"worldFolder":props["level-name"],"seed":props["level-seed"],"loader":"neoforge",
                      "authorizedFixtureSha256":sha(accept),"files":files,"savedAndJvmClosed":True,"nativeClients":0,
                      "persistedFullHubChunkRecordsSha256":allHub}
            dump(work/"template-evidence.json",manifest)
        print(json.dumps(metadata,indent=2))
        if metadata["state"]!="passed":
            raise RuntimeError("TCP smoke not validated")
    finally:
        lock.unlink(missing_ok=True)

if __name__=="__main__":
    main()
