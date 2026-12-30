"""Exact matched-view diagnostic for two independently audited 1.21.1 loopback cases.
Never infer causation or throughput from these separate correctness fixtures.
"""
import argparse
import json
from pathlib import Path
from audit_persistent import audit,read_json,TEMPLATE,RUNTIME,ACCEPTED,RUNS
from run_loopback_smoke import check_clients,sha,VIEW
from compare_saved_frontier import chunk,palette_compare
from audit_neo_persistence import payload
from audit_frontier import once

SHARED=('initialViewProof','donorSha256','gameVersion','neoForgeVersion','host','clients',
        'clientSourceSha256','launcherSourceSha256','recipeRegistryAdapterSha256',
        'modSha256','mod','clientLockSha256','runtimeLockSha256','acceptedFixtureSha256',
        'approvalReceiptSha256','requestedWorldgenTreatment','tickFreeze')

def load(root):
    if not __debug__ or root.parent!=RUNS or not root.name.startswith('tcp-smoke-'):
        raise ValueError("Only local TCP evidence with enabled assertions")
    m=read_json(root/'manifest.json')
    assert m['state']=='passed' and m['initialViewProof']==VIEW and m['donorSha256']==TEMPLATE
    assert m['gameVersion']=='1.21.1' and m['neoForgeVersion']=='21.1.227' and m['host']=='127.0.0.1'
    assert m['runtimeLockSha256']==RUNTIME and m['acceptedFixtureSha256']==ACCEPTED
    assert m['clients']==8 and m['totalReceivedChunkPackets']==872 and m['serverExit']==0
    audit(root)
    r=read_json(root/'independent-replay.json')
    assert r['run']==root.name and r['chunkPackets']==872 and r['mods']=={m['mod']:m['modSha256']}
    assert all(sha(root/n)==v for n,v in r['hashes'].items())
    client=read_json(root/'client-evidence.json')['records']
    names=check_clients(client,True)
    assert sorted(r['savedPlayers'])==names==m['serverPositions']
    frames={rec['name']:{(v['x'],v['z']):v for v in rec['viewFrames']} for rec in client}
    return m,frames

def body_counts(frames,field):
    keys=next(iter(frames.values()))
    return [[x,z] for x,z in sorted(keys) if len({p[(x,z)][field+'Sha256'] for p in frames.values()})!=1]

def compare(left,right):
    assert left.keys()==right.keys() and left
    diff={}
    for key in ('section','packet'):
        detail=[]
        n=0
        for name in left:
            assert left[name].keys()==right[name].keys()
            for x,z in sorted(left[name]):
                a,b=left[name][x,z],right[name][x,z]
                if any(a[key+k]!=b[key+k] for k in ('Sha256','Length')):
                    detail.append([name,x,z])
                n+=1
        diff[key]={'comparedFrames':n,'mismatchedFrames':len(detail),
            'differentByNameAndCoordinate':detail,
            'differentWithinObserver':body_counts(left,key),'differentWithinCandidate':body_counts(right,key)}
    return diff

def saved(root,x,z):
    # Keep compressed chunks; replay after disposable worlds have gone.
    arc=root/'view-payloads'
    assert arc.resolve()==arc
    arc.mkdir(exist_ok=True)
    f=arc/f'r{x}_{z}.payload'
    assert f.resolve()==f
    world=root/'generated-tcp-world'
    if world.is_dir():
        assert world.resolve()==world
        blob,data=chunk(world,x,z)
        if not f.exists():
            with f.open("xb") as stream:stream.write(blob)
        assert f.read_bytes()==blob
    digest=sha(f)
    data=payload(f,digest)
    assert data['Status']=='minecraft:full' and (data['xPos'],data['zPos'])==(x,z)
    return data,digest

def saved_compare(a,b,positions):
    result=[]
    for x,z in sorted(positions):
        l,ls=saved(a,x,z)
        r,rs=saved(b,x,z)
        left={s['Y']:s for s in l['sections'] if 'block_states' in s}
        right={s['Y']:s for s in r['sections'] if 'block_states' in s}
        assert left.keys()==right.keys()==set(range(-4,20))
        row=dict(x=x,z=z,observerSha256=ls,candidateSha256=rs,
                 lightDiffAtSave=[y for y in sorted(left) if any(left[y].get(name)!=right[y].get(name) for name in ('SkyLight','BlockLight'))])
        for kind in ('block_states','biomes'):
            count=0
            examples=[]
            for y in sorted(left):
                n,detail=palette_compare(left[y],right[y],(x,z),y,kind)
                count+=n
                examples+=detail[:4-len(examples)]
            row[kind]=dict(differentCells=count,examples=examples)
        result.append(row)
    return result

def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('observer',type=Path)
    p.add_argument('candidate',type=Path)
    args=p.parse_args()
    a,b=args.observer.resolve(strict=True),args.candidate.resolve(strict=True)
    ma,fa=load(a)
    mb,fb=load(b)
    assert ma['observer'] is True and not ma['deflateMemoRequested']
    assert mb['observer'] is False and mb['deflateMemoRequested']
    assert (mb['deflateMemoEvidence']['pathExercised'] and mb['deflateMemoEvidence']['hits']>0)
    assert all(ma.get(k)==mb.get(k) for k in SHARED)
    assert all(k in ma and k in mb for k in SHARED if k!='tickFreeze')
    assert ma.get('echoProtocol')==mb.get('echoProtocol')
    def props(m):return {k:v for k,v in m['serverProperties'].items() if k!='server-port'}
    assert props(ma)==props(mb)
    if ma.get('tickFreeze'):
        assert ma['freezeEvidence']['worldTime']==mb['freezeEvidence']['worldTime']
    assert all(x['name']==y['name'] and all(abs(u-v)<0.065 for u,v in zip(x['position'],y['position']))
               for x,y in zip(ma['offlineSavedPositions'],mb['offlineSavedPositions']))
    diff=compare(fa,fb)
    saved=saved_compare(a,b,next(iter(fa.values())).keys())
    exact={k:v['mismatchedFrames']==0 for k,v in diff.items()}
    totals={k:sum(s[k]['differentCells'] for s in saved) for k in ('block_states','biomes')}
    out=dict(observer=a.name,candidate=b.name,
             scope='8 synthetic peers. Decoded post-inflate packets matched by name/x/z, not arrival order. Saved cells sampled later; no attribution or speed claim.',
             pins={k:ma.get(k) for k in SHARED},receiptSha256={c.name:sha(c/'independent-replay.json') for c in (a,b)},
             exact=exact,view=diff,savedDifferenceTotals=totals,saved=saved)
    if mb.get('hotpathRequested'):
        out['candidateFlags']=[arg for arg in mb['argv'] if arg.startswith('-Dtachyon.')]
    if ma.get('echoProtocol'):
        assert ma['echoProtocol']=='PLAY_ECHO_V1'
        out['echoDiagnostics']=dict(observer=ma['echoProof'],candidate=mb['echoProof'],
            caution='One same-host example, candidate flags are separate. Not movement acknowledgement, capacity or a ranking.')
    once(b/'view-comparison.json',json.loads(json.dumps(out)))
    print('Changed per-player frames', {k:v['mismatchedFrames'] for k,v in diff.items()},
          'saved cells different',totals,'exact view',exact)

if __name__=='__main__':main()
