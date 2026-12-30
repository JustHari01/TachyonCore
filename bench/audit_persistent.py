"""Independent replay for privately owned NeoForge 1.21.1 game runs.
Retains compact synthetic player files prior to strictly bounded test-world cleanup.
Run only after each batch is closed; safe to repeat from the compact evidence.
"""
from pathlib import Path
import argparse, gzip, hashlib, json, re, uuid, statistics, math
from audit_neo_persistence import nbt
from run_loopback_smoke import check_decode_log,check_clients,check_frozen_view
from run_loopback_smoke import check_echo
from run import digest,reject_broken_workload,validate_protected_hotspot,gameplay_proof,resource_receipt,verify_worker_and_poi,verify_hybrid
from run import verify_experiments

RUNS=Path(__file__).resolve().parent/'runs'
ACCEPTED='64a220d44851dbdf304e017ba17f99e7ea996a5bbe75b6b08d10fa5bcfbde2a1'
TEMPLATE='fcfdcfe0976436a869ded6bf542491d7d39efe33c15ec3d0160267efeccc25f0'
RUNTIME='967686e5e8cc8fb37d80c335341641b77bb7e1b39c4293f51c976640043c5d61'

def read_json(path):
    return json.loads(path.read_text(encoding='utf-8-sig'))

def audit(root):
    tcp=root.name.startswith('tcp-smoke-')
    if not __debug__ or not (re.fullmatch('tcp-smoke-[0-9]{8}T[0-9]{6}Z-[0-9a-f]{8}',root.name) if tcp else
                              re.fullmatch('r[0-9]+-[A-Za-z0-9_-]+',root.name)):
        raise ValueError('Unexpected case or disabled safety checks')
    assert (root.parent if tcp else root.parent.parent)==RUNS
    assert not (root/'adjudication.json').exists()
    m=read_json(root/'manifest.json')
    assert m['state']=='passed' and m['gameVersion']=='1.21.1'
    assert digest(root/'eula.txt')==ACCEPTED and m.get('acceptedFixtureSha256',m.get('unchangedPreExistingEulaSha256'))==ACCEPTED
    props=m['serverProperties' if tcp else 'properties']
    assert props['server-ip']=='127.0.0.1' and props['enable-rcon']==props['enable-query']==props['online-mode']=='false'
    out=(root/'stdout.log').read_text(encoding='utf-8',errors='replace')
    err=(root/'stderr.log').read_text(encoding='utf-8',errors='replace')
    reject_broken_workload(out+'\n'+err)
    assert 'NeoForge mod loading, version 21.1.227, for MC 1.21.1' in out
    assert 'Starting Minecraft server on 127.0.0.1:'+str(props['server-port']) in out
    assert 'All dimensions are saved' in out and not re.search(r'\[[^\]\n]*/(?:ERROR|FATAL)\]',out+err)
    files=['manifest.json','stdout.log','stderr.log','gc.log']
    jars=({m['mod']:m['modSha256']} if tcp else {mo['file']:mo['sha256'] for mo in m['mods']})
    assert jars=={p.name:digest(p) for p in (root/'mods').glob('*.jar')}
    source=root/props['level-name']/'playerdata'
    saved=root/'verified-synthetic-players'
    assert not source.is_symlink() and not saved.is_symlink()
    if source.exists():
        assert source.resolve()==source and saved.resolve()==saved
    receipt={'run':root.name, 'scope':'8 synthetic TCP peers' if tcp else '100 embedded synthetic identities',
             'mods':jars,'savedPlayers':{}}
    if tcp:
        assert m['isBenchmarkTemplate'] is False and m['runtimeLockSha256']==RUNTIME and m['serverExit']==0
        assert m['saveInWorldAcknowledged'] and m['shutdownAllDimensionsSaved']
        assert m['clientEvidenceSha256']==digest(root/'client-evidence.json')
        check_decode_log((root/'tcp-clients.log').read_text(encoding='utf-8',errors='replace'))
        records=read_json(root/'client-evidence.json')['records']
        full=m.get("initialViewProof")=="VIEW4_FULL_109"
        names=check_clients(records,full)
        if m.get("echoProtocol") or any("echo" in r for r in records):
            assert full and m.get("echoProtocol")=="PLAY_ECHO_V1" and "-Djava.awt.headless=true" in m["argv"]
            echo=check_echo(records)
            assert echo==m.get("echoProof")
            receipt["echoProof"]=echo
        opts=("gateIteration","lazyHybrid","moveCoords","orderedSlots")
        requested=m.get("localOpts",[])
        if requested or any(arg.startswith(tuple("-Dtachyon."+v+"=" for v in opts)) for arg in m["argv"]):
            assert requested and m["hotpathRequested"] and m["echoProtocol"]=="PLAY_ECHO_V1"
            assert requested==sorted(set(requested)) and set(requested)<=set(opts)
            assert [arg for arg in m["argv"] if arg.startswith(tuple("-Dtachyon."+v+"=" for v in opts))]==[
                "-Dtachyon."+v+"=true" for v in requested]
            assert out.count("Hybrid=deferred until requested")==int("lazyHybrid" in requested)
            receipt["localOpts"]=requested
        if full:
            assert m["donorSha256"]==TEMPLATE and all(sum(r["acknowledgedBatches"])==109 for r in records)
            assert m["totalReceivedChunkPackets"]==872
            receipt["initialViewProof"]=m["initialViewProof"]
            receipt["donorSha256"]=TEMPLATE
        if m.get("tickFreeze"):
            assert full and "-Dtachyon.tcp.frozenView="+TEMPLATE in m["argv"]
            assert m["freezeEvidence"]==check_frozen_view(out)
            receipt["freezeEvidence"]=m["freezeEvidence"]
        else:
            assert "[TachyonFrozenView]" not in out and "-Dtachyon.tcp.frozenView="+TEMPLATE not in m["argv"]
        if m.get("hotpathRequested"):
            assert not m["observer"] and m["deflateMemoRequested"] and full
            assert {"-Dtachyon.chunkThreadGate=true","-Dtachyon.secondaryPoi=true","-Dtachyon.partitionMemo=true"}<=set(m["argv"])
            receipt["hotpathRequested"]=True
        assert sorted(re.findall(r'\[Server\] TC_TCP_POS_(TCNet\d\d)',out))==names
        assert sorted(re.findall(r'(TCNet\d\d)\[/127\.0\.0\.1:\d+\] logged in',out))==names
        assert [e['name'] for e in m['offlineSavedPositions']]==names
        receipt['chunkPackets']=sum(e['chunks'] for e in records)
        assert receipt['chunkPackets']==m['totalReceivedChunkPackets']
        if m.get('deflateMemoRequested'):
            proof=m['deflateMemoEvidence']
            marker="[TachyonDeflate] publications={publications} hits={hits} remainingBeforeStop={remainingBeforeStop}".format(**proof)
            assert not m["observer"] and out.count(marker)==1 and 0<=proof["hits"]<=receipt["chunkPackets"]
            assert proof["pathExercised"]==(proof["hits"]>0) and 0<=proof["remainingBeforeStop"]<=10*1024*1024
            receipt['deflateMemoEvidence']=proof
        files+=['client-evidence.json','tcp-clients.log']
    else:
        assert m['exitCode']==0 and m['loader']=='neoforge' and m['scenario']=='hotspot'
        diagnostic=m.get('diagnosticDispatchCanary',False)
        template=m['closedSharedWorldTemplateSha256']
        assert template==TEMPLATE or (diagnostic and template is None)
        assert m['reportSha256']==digest(root/'report.json')
        report=read_json(root/'report.json')
        if 'diagnosticInteractions' in m or 'gameplayPolicy' in report:
            requested=m['diagnosticInteractions']
            assert isinstance(requested,bool) and requested==('-Dtachyon.mmo.interactions=true' in m['command'])
            assert not requested or diagnostic
            interaction=gameplay_proof(report,out,requested)
            hybrid=verify_hybrid(report,out,m["command"],m["mode"])
            assert hybrid==m.get("startupHybridProof")
            if hybrid is not None:receipt["startupHybridProof"]=hybrid
            assert interaction==m.get('interactionProof')
            worker_proof=verify_worker_and_poi(report,out,m['command'],requested,m['mode'])
            local=verify_experiments(report,out,m["command"],requested,m["mode"])
            assert local==m.get("localProof")
            if local is not None:
                if report.get('tachyonConfigPolicy') != 'default-on-v2':
                    assert not any(local["requested"].values()) or len(m["mods"])==1
                receipt["localProof"]=local
            assert worker_proof==m.get("workerAndPoiProof")
            if worker_proof is not None:
                receipt["workerAndPoiProof"]=worker_proof
            receipt['gameplayPolicy']=report['gameplayPolicy']
            if interaction is not None:
                receipt['interactionProof']=interaction
            if 'hotspotResources' in m or 'hotspotResourcesStart' in report:
                assert m['hotspotResources']==resource_receipt(report,read_json(root/'process-samples.json'))
                receipt['hotspotResources']=m['hotspotResources']
                if requested:
                    worker="notRequested" if m["mode"]=="observer" else "inactive"
                    assert out.count("[TachyonProfiler] sameAsSupplier=true worker="+worker)==1
        assert root.name.split('-',1)[1]==report['label']==m['label']
        assert report['observerOnly']==(m['mode']=='observer') and m['mode'] in ('active','observer')
        assert (m['mode']=='observer')==('-Dtachyon.benchmarkObserverOnly=true' in m['command'])
        assert m.get('verifiedLoadedModIds')==m.get('expectedLoadedModIds') and 'tachyoncore' in m['verifiedLoadedModIds']
        meta=read_json(root.parent/'summary.json')
        assert meta['loader']==m['loader'] and meta['scenario']==m['scenario']
        assert meta['warmupRequested']==report['hotspotWarmupTicks'] and meta['samplesRequested']==report['hotspotMeasureTicks']
        assert meta['rawRequested'] and meta['seed']==props['level-seed']
        if diagnostic:
            assert meta['kind']=='dispatch-proof-only' and out.count(m['dispatchProof'])==1
            assert ('cacheHit='+str(m['mode']=='active').lower()+' fallback=true') in m['dispatchProof']
            receipt.update(scope='Embedded dispatch diagnostics only; no timing or comparative verdict',dispatch=m['dispatchProof'])
        assert report['embeddedSuccessfullyAdmittedPlayers']==100 and report['embeddedSuccessfulHubChunkWrites']==8100
        assert report['hotspotCircuitBreakerTrips']==0 and report['zlibIntegrityVerified'] and report['corruptedSections']==0
        assert report['forceVanillaWorldgen'] and not report['parallelStageOffloadsProcessTotal'] and not report['featureDagTasksProcessTotal']
        exclusions=read_json(Path(__file__).with_name('pre-neoforge-dispatch-exclusions.json'))['batches']
        if root.parent.name in exclusions:
            historical=exclusions[root.parent.name]['tests'][root.name]
            assert (m['reportSha256']==historical['sha256'] and jars==historical['installed']
                    and m['state']==historical['stateAtCapture'] and m['mode']==historical['mode'])
            if root.parent.name=='20261217T050206Z-824b6350':
                receipt['scope']='Historical pre-fix activation only; no auxiliary lights or matched dispatch'
        elif report.get('protectedHotspotFixture')==2:
            assert root.parent.name in {'20261217T050504Z-7cc8d77a','20261217T050754Z-0e23d78f','20261217T051204Z-dd32f0c5'}
            validate_protected_hotspot(report,revision=2)
        else:
            validate_protected_hotspot(report)
            v2_default_on = report.get('tachyonConfigPolicy') == 'default-on-v2'
            if v2_default_on:
                if m['mode'] == 'active':
                    assert report['partitionMemoEnabled'] is True
            else:
                assert m['partitionMemoRequested']==report['partitionMemoEnabled']
            if diagnostic:
                assert out.count(m['dispatchBytes'])==1 and m['hubPhaseChecks']['restored']==report['hubBlockBiomeFingerprint64']
                assert m['hubPhaseChecks']['preCanary']==m['hubPhaseChecks']['restored']
                assert out.count(f"[TachyonHubEncoded] fresh=8100 ordered=true bytes={report['encodedHubBytes']}")==1
            if "deflateMemoEnabled" in report:
                if v2_default_on:
                    assert report['deflateMemoEnabled'] == (m['mode'] == 'active')
                else:
                    assert m['deflateMemoRequested']==report['deflateMemoEnabled']
                assert report['zlibPayloadsComparedByteForByte']==(8100 if diagnostic else 20)
                if diagnostic:
                    assert re.fullmatch('[0-9a-f]{64}',report['diagnosticDeflateSha256'])
                if report['deflateMemoEnabled']:
                    assert 0<report['deflateMemoHits']<8100 and report['zeroCopyNettyPackets']+report['deflateMemoHits']==8100
                    assert 0<report['deflateMemoRetainedPayloadBytes']<=10*1024*1024
                receipt['deflateMemoHits']=report['deflateMemoHits']
            receipt.update(scope='100 ticked embedded synthetic players, protected from death; not real network clients'
                if not diagnostic else receipt['scope'],connectionTicks=report['fullPlayerDoTicks'],
                contacts=report['playerContacts'],motion=report['playerVelocityQuantized64'])
        ticks=report['hotspotTickNanos']
        assert len(ticks)==report['hotspotMeasureTicks']
        if not diagnostic and not m['instrumentedProfile']:
            if report.get('tachyonConfigPolicy') == 'default-on-v2':
                assert len(ticks) in (200, 240) and report['hotspotWarmupTicks'] in (60, 90)
            else:
                assert len(ticks)==240 and report['hotspotWarmupTicks']==90
        assert all(isinstance(t,int) and t>0 for t in ticks)
        for k,expected in [('Avg',statistics.mean(ticks))]+[(f'P{p}',sorted(ticks)[math.floor(p/100*len(ticks))]) for p in (50,95,99)]:
            assert abs(report[f'hotspot100p{k}Mspt']-expected/1e6)<0.000501
        names=[f'SimPlayer{i}' for i in range(100)]
        assert sorted(re.findall(r'(SimPlayer\d+)\[embedded\] logged in',out))==sorted(names)
        receipt.update(over50ms=sum(x>50_000_000 for x in ticks),maxMs=max(ticks)/1e6,
                       template=template,activeMobTicks=report.get('trackedMobTicks'),slotChecks=3600)
        files+=['report.json','process-samples.json']
    if source.exists():
        assert len(list(source.glob('*.dat')))==len(names)
    assert saved.resolve()==saved
    saved.mkdir(exist_ok=True)
    for i,name in enumerate(names):
        base='OfflinePlayer:'+name if tcp else f'TachyonStressPlayer_{i}'
        uid=uuid.UUID(bytes=hashlib.md5(base.encode('ascii')).digest(),version=3)
        filename=f'{uid}.dat'
        src=source/filename
        dest=saved/filename
        assert dest.resolve()==dest
        if source.is_dir():
            assert src.resolve()==src and src.is_file() and src.stat().st_size<512*1024
            if not dest.is_file():
                with dest.open('xb') as f: f.write(src.read_bytes())
            assert digest(src)==digest(dest)
        data=nbt(gzip.decompress(dest.read_bytes()))
        assert data['DataVersion']==3955 and data['Dimension']=='minecraft:overworld'
        if tcp:
            assert m['offlineSavedPositions'][i]['sha256']==digest(dest)
            assert all(abs(data['Pos'][j]-records[i]['target'][k])<0.065 for j,k in enumerate('xyz'))
        else:
            if report.get('protectedHotspotFixture')==3:
                assert data['Invulnerable']==1 and data['DeathTime']==0 and data['Health']>0
            slots={o['Slot']:(o['id'],o['count']) for o in data['Inventory']}
            assert len(data['Inventory'])==36 and slots=={j:('minecraft:cobblestone',j+1) for j in range(36)}
        receipt['savedPlayers'][name]={'file':filename,'sha256':digest(dest)}
    receipt['hashes']={f:digest(root/f) for f in files}
    dest=root/'independent-replay.json'
    if dest.exists():
        assert read_json(dest)==receipt
    else:
        with dest.open('x',encoding='utf-8') as f: json.dump(receipt,f,indent=2)
    print(root.name,len(names),receipt.get('chunkPackets'),receipt.get('activeMobTicks'),digest(dest))

if __name__=='__main__':
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('batch',nargs='+',type=Path)
    for supplied in p.parse_args().batch:
        batch=supplied.resolve(strict=True)
        assert batch.parent==RUNS
        if batch.name.startswith('tcp-smoke-'):
            audit(batch)
        else:
            for root in sorted(batch.glob('r[0-9]*-*')):
                if root.is_dir() and root.resolve()==root: audit(root)
