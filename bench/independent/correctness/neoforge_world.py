"""NeoForge 21.1.227 console persistence fixture. No benchmark modes or EULA acceptance.
Only run in an exclusive lab slot with an existing, operator-authorized same-game server configuration.
"""
from pathlib import Path
import argparse, datetime, hashlib, json, os, queue, shutil, subprocess, threading, time, re
import io, struct, zlib

VER='21.1.227'
INSTALLER='5b98abd69f61c0f63901ecd0771f2175e93a0d1d94e1f2b5a6d7bf7bdf668ddc'
POSITIONS=[(-1,-1),(-1,0),(0,-1),(0,0)]
PROPS={'server-ip':'127.0.0.1','server-port':0,'online-mode':'false','enable-query':'false','enable-rcon':'false',
       'white-list':'true','enforce-whitelist':'true','enable-status':'false','max-players':1,
       'view-distance':4,'simulation-distance':4,'spawn-protection':0,'level-seed':20261216999,
       'level-name':'disposable-proof','motd':'TachyonCore local persistence fixture'}
def sha(p):
    with open(p,'rb') as f:return hashlib.file_digest(f,'sha256').hexdigest()
def snapshot(path,obj):
    path.write_text(json.dumps(obj,sort_keys=True,indent=2)+'\n',encoding='utf8')

class NBT:
    """Strict subset used by these generated vanilla-format .mca fixture sectors."""
    def __init__(self,b):self.s=io.BytesIO(b)
    def read(self,n):
        if n<0 or n>16_777_216:raise ValueError('invalid NBT length')
        b=self.s.read(n)
        if len(b)!=n:raise EOFError('short NBT field')
        return b
    def number(self,t):return struct.unpack('>'+t,self.read(struct.calcsize('>'+t)))[0]
    def string(self):return self.read(self.number('H')).decode('utf-8',errors='replace')
    def parse(self,t,depth=0):
        if depth>128:raise ValueError('NBT depth')
        if t in range(1,7):return self.number('bhiqfd'[t-1])
        if t in (7,11,12):
            self.read(self.number('i')*{7:1,11:4,12:8}[t]);return None
        if t==8:return self.string()
        if t==9:
            kind,size=self.number('B'),self.number('i')
            if size<0 or size>500000:raise ValueError('invalid list size')
            return [self.parse(kind,depth+1) for _ in range(size)]
        if t==10:
            d={}
            while True:
                kind=self.number('B')
                if not kind:return d
                name=self.string()
                if name in d:raise ValueError('duplicate NBT key')
                d[name]=self.parse(kind,depth+1)
        raise ValueError('unexpected NBT tag '+str(t))
    def root(self):
        if self.number('B')!=10:raise ValueError('root is not compound')
        self.string()
        tag=self.parse(10)
        if self.s.read(1):raise ValueError('trailing NBT')
        return tag

def capture(world,out):
    out.mkdir()
    descriptors=[]
    for kind in ['region','entities']:
        for x,z in POSITIONS:
            # At x,z=-1 or 0 each proof point is in chunk x,z and region x,z.
            path=world/kind/f'r.{x}.{z}.mca'
            index=(x&31)+(z&31)*32
            with path.open('rb') as f:
                f.seek(index*4)
                loc=int.from_bytes(f.read(4),'big')
                offset,blocks=loc>>8,loc&255
                if offset<2 or blocks<1:raise ValueError('missing proof sector '+str(path))
                f.seek(offset*4096)
                length=int.from_bytes(f.read(4),'big')
                if length<2 or length>blocks*4096-4:raise ValueError('invalid sector length')
                payload=f.read(length)
            if len(payload)!=length:raise EOFError('truncated payload')
            file=out/(kind+f'.{x}.{z}.payload')
            file.write_bytes(payload)
            descriptors.append({'file':file.name,'sha256':sha(file),'slot':index,'region':path.name})
    snapshot(out/'payloads.json',descriptors)
    return verify_capture(out)

def verify_capture(out):
    records={}
    for row in json.loads((out/'payloads.json').read_text()):
        p=out/row['file']
        if p.resolve().parent!=out.resolve() or sha(p)!=row['sha256']:raise ValueError('bad payload evidence')
        data=p.read_bytes()
        if data[0] not in (1,2,3):raise ValueError('unsupported codec')
        if data[0]==3:b=data[1:]
        else:
            dec=zlib.decompressobj(31 if data[0]==1 else 15)
            b=dec.decompress(data[1:],16_777_216)
            if not dec.eof or dec.unused_data:raise ValueError('bad zlib stream')
        doc=NBT(b).root()
        kind,x,z,_=p.name.split('.')
        x,z=int(x),int(z)
        if (kind,x,z) in records:raise ValueError('duplicate proof sector')
        records[kind,x,z]=doc
    result=[]
    if len(records)!=8:raise ValueError('incorrect sector count')
    for i,(x,z) in enumerate(POSITIONS):
        chunk=records['region',x,z]
        if (chunk['xPos'],chunk['zPos'])!=(x,z):raise ValueError('wrong chunk')
        barrels=[b for b in chunk['block_entities'] if (b['x'],b['y'],b['z'])==(x,220,z)]
        if len(barrels)!=1 or barrels[0]['id']!='minecraft:barrel':raise ValueError('bad barrel count')
        stack=barrels[0]['Items']
        if len(stack)!=1 or not all(stack[0].get(k)==v for k,v in {'id':'minecraft:diamond','Slot':0,'count':23+i}.items()):
            raise ValueError('incorrect item state: '+str(stack))
        markers=[e for e in records['entities',x,z]['Entities'] if 'tc_proof' in e.get('Tags',[])]
        if len(markers)!=1 or markers[0]['id']!='minecraft:armor_stand' or 'tc_'+str(i) not in markers[0]['Tags'] or markers[0]['Pos']!=[x+0.5,222.0,z+0.5]:
            raise ValueError('marker count, position or type mismatch at '+str((x,z)))
        result.append({'pos':[x,z],'item':stack[0],'type':markers[0]['id'],'marker':markers[0]['Pos'],'tags':sorted(markers[0]['Tags'])})
    return result

def command_batch(phase):
    cmds=['gamerule doMobSpawning false','gamerule randomTickSpeed 0','gamerule doWeatherCycle false']
    if phase==1:
        cmds.append('scoreboard objectives add tcProof dummy')
        for i,(x,z) in enumerate(POSITIONS):
            cmds.extend([f'setblock {x} 220 {z} minecraft:barrel', f'item replace block {x} 220 {z} container.0 with minecraft:diamond {11+i}',
                         f'summon minecraft:armor_stand {x+0.5} 222 {z+0.5} {{Tags:["tc_proof","tc_{i}"],Invulnerable:1b,NoGravity:1b,Marker:1b}}'])
        cmds.append('save-all flush')
        for i,(x,z) in enumerate(POSITIONS):
            cmds.append(f'item replace block {x} 220 {z} container.0 with minecraft:diamond {23+i}')
    cmds.extend(['scoreboard players set #total tcProof 0','execute as @e[tag=tc_proof] run scoreboard players add #total tcProof 1',
                 'execute if score #total tcProof matches 4 run say TC_ASSERT_COUNT'])
    for i,(x,z) in enumerate(POSITIONS):
        cmds.extend([f'data get block {x} 220 {z} Items',
                     f'execute if block {x} 220 {z} minecraft:barrel{{Items:[{{Slot:0b,id:"minecraft:diamond",count:{23+i}}}]}} run say TC_ASSERT_BLOCK_{i}',
                     f'execute if entity @e[tag=tc_{i},type=minecraft:armor_stand,x={x+0.5},y=222,z={z+0.5},distance=..0.01] run say TC_ASSERT_MARKER_{i}'])
    return cmds+['tachyon status','save-all flush',f'say TC_END_{phase}']

def launch(path,out,java,phase):
    args=[java,'-Xms1G','-Xmx4G','-XX:+UseG1GC','-Dterminal.jline=false','-Dterminal.ansi=false',
          f'@libraries/net/neoforged/neoforge/{VER}/win_args.txt','nogui']
    capture_path=out/f'phase{phase}.log'
    log=out/f'phase{phase}.commands'
    snapshot(out/f'phase{phase}.argv.json',args)
    env={k:v for k,v in os.environ.items() if k not in ('JAVA_TOOL_OPTIONS','_JAVA_OPTIONS','JDK_JAVA_OPTIONS')}
    p=subprocess.Popen(args,cwd=path,env=env,stdin=subprocess.PIPE,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,
                       creationflags=getattr(subprocess,'CREATE_NO_WINDOW',0))
    q=queue.Queue()
    def pump():
        with capture_path.open('xb') as stream:
            for b in iter(p.stdout.readline,b''):
                stream.write(b); stream.flush()
                q.put(b.decode(errors='replace').strip())
        q.put(None)
    th=threading.Thread(target=pump,daemon=True);th.start()
    def wait(needle,timeout):
        limit=time.monotonic()+timeout
        while time.monotonic()<limit:
            try:line=q.get(timeout=max(.01,limit-time.monotonic()))
            except queue.Empty:return False
            if line is None:raise RuntimeError(f'process exited before {needle}')
            if needle in line:return True
        return False
    def send(s):
        with log.open('a',encoding='utf8') as f:f.write(s+'\n')
        p.stdin.write((s+'\n').encode('ascii'));p.stdin.flush()
    try:
        if not wait('For help, type',150):raise TimeoutError('server startup')
        if phase==1:send('forceload add -1 -1 0 0')
        for attempt in range(45):
            send('execute '+' '.join(f'if loaded {x} 220 {z}' for x,z in POSITIONS)+' run say TC_READY')
            if wait('TC_READY',1):break
        else:raise TimeoutError('force-load')
        time.sleep(2)
        for cmd in command_batch(phase):send(cmd)
        if not wait(f'TC_END_{phase}',80):raise TimeoutError('command queue')
    finally:
        if p.poll() is None:
            try:send('stop')
            except BrokenPipeError:pass
            try:p.wait(timeout=90)
            except subprocess.TimeoutExpired:
                p.terminate()
                p.wait(timeout=12)
                raise RuntimeError('fixture process failed to stop gracefully')
        th.join(5)
        if th.is_alive():raise RuntimeError('incomplete log')
    if p.returncode!=0:raise RuntimeError(f'unclean exit={p.returncode}')
    text=capture_path.read_text(encoding='utf8',errors='replace')
    expected={'COUNT',*(f'{kind}_{i}' for kind in ('BLOCK','MARKER') for i in range(4))}
    found=re.findall(r'\[Server\] TC_ASSERT_([A-Z_0-9]+)',text)
    flags={'sentinels':sorted(found)==sorted(expected),'tachyon':bool(re.search('TachyonCore v.*1.21.1.*neoforge',text,re.I)),
           'zero_trips':bool(re.search(r'CircuitTrips=0\b',text)) and not re.search('TachyonCore/CircuitBreaker',text),
           'saved':text.count('Saved the game')>=(2 if phase==1 else 1),
           'stopped':'Stopping server' in text and 'All dimensions are saved' in text}
    anomalies=[s for s in text.splitlines() if re.search(r'/ERROR|/FATAL|Unknown or incomplete command|Failed to save|Exception in thread|Mixin apply failed|Failed to load chunk|corrupt(ed|ion)? (chunk|section)',s,re.I)]
    status={'exit':p.returncode,'flags':flags,'markers':found,'anomalies':anomalies,'log_sha256':sha(capture_path)}
    snapshot(out/f'phase{phase}.observed.json',status)
    return status

LOCK='967686e5e8cc8fb37d80c335341641b77bb7e1b39c4293f51c976640043c5d61'
def main():
    ap=argparse.ArgumentParser()
    ap.add_argument('--runtime',type=Path,required=True)
    ap.add_argument('--existing-eula',type=Path,required=True,help='already-authorized test server file, same operator and terms only')
    ap.add_argument('--jar',type=Path,required=True)
    ap.add_argument('--sha256',required=True)
    ap.add_argument('--work',type=Path,required=True,help='new disposable folder under the isolated lab')
    ap.add_argument('--evidence',type=Path,required=True,help='new output folder, never inside --work')
    ap.add_argument('--lab-slot',action='store_true',required=True)
    args=ap.parse_args()
    work,out=args.work.resolve(),args.evidence.resolve()
    rt=args.runtime.resolve(strict=True)
    if out==work or out.is_relative_to(work) or work.is_relative_to(out):raise ValueError('separate evidence and scratch')
    if work.exists() or out.exists():raise ValueError('only fresh paths')
    if shutil.disk_usage(work.parent).free<3*(1<<30):raise RuntimeError('low disk')
    lock=rt/'installed-runtime-lock.json'
    if sha(lock)!=LOCK:raise ValueError('different runtime: independently inspect and update pinned lock')
    rtdata=json.loads(lock.read_text(encoding='utf8'))
    if rtdata['version']!=VER or rtdata['installerSha256']!=INSTALLER:raise ValueError('version')
    if sha(args.jar)!=args.sha256.lower():raise ValueError('jar SHA256')
    if 'eula=true' not in args.existing_eula.read_text(encoding='utf8').splitlines():raise ValueError('existing, already-authorized test config required')
    java=shutil.which('java')
    if not java:raise RuntimeError('no java')
    ver=subprocess.run([java,'-version'],capture_output=True,check=True).stderr.decode(errors='replace')
    if not re.search(r'version "21\.',ver):raise ValueError('require Java 21')
    work.mkdir();out.mkdir()
    ledger={'started':datetime.datetime.now(datetime.timezone.utc).isoformat(),'jar_sha256':sha(args.jar),'jar':args.jar.name,
            'java':ver,'loader':VER,'runtime_sha256':LOCK,'script_sha256':sha(__file__),'requested_properties':PROPS,
            'scope':'Two independent dedicated-server JVMs, one disposable seed, four forced regions, inventory and marker persistence. No clients or timings.',
            'status':'INCOMPLETE','phases':[]}
    snapshot(out/'manifest.json',ledger)
    try:
        for name,want in rtdata['files'].items():
            source=(rt/name).resolve(strict=True)
            copy=(work/name).resolve()
            if not source.is_relative_to(rt/'libraries') or not copy.is_relative_to(work/'libraries'):raise ValueError(name)
            copy.parent.mkdir(parents=True,exist_ok=True)
            shutil.copy2(source,copy)
            if sha(copy)!=want:raise ValueError('runtime mismatch '+name)
        shutil.copy2(args.existing_eula,work/'eula.txt')
        (work/'mods').mkdir()
        dest=work/'mods'/'tachyoncore.jar'
        shutil.copy2(args.jar,dest)
        (work/'server.properties').write_text(''.join(f'{k}={v}\n' for k,v in PROPS.items()),encoding='ascii')
        for phase in (1,2):
            if sha(dest)!=ledger['jar_sha256']:raise ValueError('changed mod')
            cfg=(work/'server.properties').read_text(encoding='ascii').splitlines()
            if 'server-ip=127.0.0.1' not in cfg or 'level-name=disposable-proof' not in cfg:raise ValueError('unsafe configuration')
            print('starting phase',phase,flush=True)
            status=launch(work,out,java,phase)
            ledger['phases'].append(status)
            status['records']=capture(work/'disposable-proof',out/f'proof{phase}')
            status['state_sha256']=hashlib.sha256(json.dumps(status['records'],sort_keys=True).encode()).hexdigest()
            snapshot(out/'manifest.json',ledger)
        matched=ledger['phases'][0]['records']==ledger['phases'][1]['records']
        ledger['state_equal']=matched
        ledger['status']='OBSERVED_PENDING_INDEPENDENT_REVIEW' if matched and all(all(p['flags'].values()) and not p['anomalies'] for p in ledger['phases']) else 'REVIEW_REQUIRED'
    except Exception as e:
        ledger['error']=repr(e)
        raise
    finally:
        ledger['finished']=datetime.datetime.now(datetime.timezone.utc).isoformat()
        snapshot(out/'manifest.json',ledger)
    print(ledger['status'])
    return 0 if ledger['status']=='OBSERVED_PENDING_INDEPENDENT_REVIEW' else 1

if __name__=='__main__':
    raise SystemExit(main())
