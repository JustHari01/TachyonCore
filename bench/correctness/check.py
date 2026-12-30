"""Replay detached TachyonCore correctness fixtures. No Minecraft server, network, Gradle, or user saves."""
import argparse
import hashlib
import json
import pathlib
import shutil
import subprocess
import sys
import tempfile

HERE = pathlib.Path(__file__).resolve().parent
ROOT = HERE.parents[1]
CORE = 'core/src/main/java/dev/tachyoncore/engine'
MC = 'src/main/java/dev/tachyoncore/mc'
VERSIONS = ['mc1.20.1/common', 'mc1.21.1/common', 'mc1.21.11']
# These stubs are deliberately minimal. They neither emulate the Mixin transformer nor load Minecraft.
STUBS = {
    'org.spongepowered.asm.mixin.Mixin': '@interface Mixin { Class<?> value(); int priority() default 1000; }',
    'org.spongepowered.asm.mixin.Shadow': '@interface Shadow {}',
    'org.spongepowered.asm.mixin.Final': '@interface Final {}',
    'org.spongepowered.asm.mixin.Unique': '@interface Unique {}',
    'org.spongepowered.asm.mixin.gen.Accessor': '@interface Accessor { String value(); }',
    'org.spongepowered.asm.mixin.injection.At': '@interface At { String value(); }',
    'org.spongepowered.asm.mixin.injection.Inject': '@interface Inject { String method(); At[] at(); boolean cancellable() default false; }',
    'org.spongepowered.asm.mixin.injection.callback.CallbackInfo': 'class CallbackInfo {public boolean cancelled; public void cancel(){cancelled=true;}}',
    'org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable': 'class CallbackInfoReturnable<T> extends CallbackInfo { public T getReturnValue(){return null;} public void setReturnValue(T value){cancel();}}',
    'net.minecraft.world.level.ChunkPos': '''record ChunkPos(int x, int z){
        public int getRegionX(){return x >> 5;} public int getRegionZ(){return z >> 5;}
        public static long asLong(int x,int z){return (x & 0xffffffffL) | ((long) z << 32);}
        public long toLong(){return asLong(x,z);}
    }''',
    'net.minecraft.world.level.chunk.storage.RegionFile': 'class RegionFile {}',
    'net.minecraft.world.level.chunk.storage.IOWorker': 'class IOWorker {}',
    'net.minecraft.world.level.chunk.storage.RegionFileStorage': 'class RegionFileStorage implements dev.tachyoncore.mc.mixin.RegionFileStorageAccessor { public java.nio.file.Path tachyon$getFolder(){return java.nio.file.Path.of("empty-region");}}',
    'net.minecraft.world.level.storage.PlayerDataStorage': 'class PlayerDataStorage {}',
    'net.minecraft.world.entity.player.Player': 'record Player(java.util.UUID getUUID){ public void load(net.minecraft.nbt.CompoundTag tag){} }',
    'net.minecraft.server.players.NameAndId': 'record NameAndId(java.util.UUID id){}',
    'net.minecraft.nbt.StreamTagVisitor': 'interface StreamTagVisitor {}',
    'net.minecraft.nbt.CompoundTag': 'record CompoundTag(String value){}',
    'net.minecraft.nbt.NbtAccounter': 'class NbtAccounter{ public static NbtAccounter unlimitedHeap(){return new NbtAccounter();}}',
    'net.minecraft.nbt.NbtUtils': 'class NbtUtils{public static int getDataVersion(CompoundTag tag,int i){return i;}}',
    'net.minecraft.nbt.NbtIo': '''class NbtIo{
        public static CompoundTag readCompressed(java.nio.file.Path p,NbtAccounter a) throws java.io.IOException {
            return new CompoundTag(java.nio.file.Files.readString(p));
        }
        public static CompoundTag readCompressed(java.io.File f) throws java.io.IOException {return readCompressed(f.toPath(),null);}
    }''',
    'com.mojang.datafixers.DataFixer': 'interface DataFixer {}',
    'net.minecraft.util.datafix.DataFixTypes': 'enum DataFixTypes {PLAYER; public net.minecraft.nbt.CompoundTag updateToCurrentVersion(com.mojang.datafixers.DataFixer fixer, net.minecraft.nbt.CompoundTag tag,int i){return tag;} }',
    'dev.tachyoncore.engine.scheduler.TopologyAwareScheduler': '''class TopologyAwareScheduler{
        public static Runnable pending;
        public static boolean reject, hold;
        public static TopologyAwareScheduler get(){return new TopologyAwareScheduler();}
        public void submitBackground(Runnable task){
            if(reject)throw new java.util.concurrent.RejectedExecutionException();
            if(hold) pending=task; else task.run();
        }
    }''',
}

def run(argv, cwd=ROOT):
    p = subprocess.run(argv, cwd=cwd, stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=40)
    if p.returncode:
        raise RuntimeError(f"{argv[0]} returned {p.returncode}: {p.stdout.decode(errors='replace')} {p.stderr.decode(errors='replace')}")
    return p.stdout

def check(version, revision):
    with tempfile.TemporaryDirectory(prefix="tc-fixture-") as d:
        workspace = pathlib.Path(d)
        source_root = workspace / 'src'
        source_root.mkdir()
        classes = workspace / 'classes'
        classes.mkdir()
        inputs = {}
        for name, stub in STUBS.items():
            pkg, typ = name.rsplit('.', 1)
            prefix = '@java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME) ' if stub.startswith('@interface') else ''
            (source_root / (typ + '.java')).write_text('package ' + pkg + '; ' + prefix + 'public ' + stub, encoding='utf-8')
        paths = [f'{CORE}/{cls}.java' for cls in (
            'chunk/AsyncRegionIoCache','config/TachyonConfig','nativeaccel/NativeBridge','nativeaccel/JavaSuperwordKernel',
            'nativeaccel/SimdKernel','telemetry/CpsTelemetry','telemetry/TickTelemetry','spatial/DeferredMutationJournal',
            'scheduler/TachyonWorkerThread','scheduler/ParallelWaveBarrier')]
        extra = f'{CORE}/chunk/RegionPresenceIndex.java'
        if revision:
            if run(['git','ls-tree','--name-only',revision,'--',extra]).strip():
                paths.append(extra)
        elif (ROOT/extra).exists():
            paths.append(extra)
        paths += [f'{version}/{MC}/{cls}.java' for cls in (
            'mixin/IOWorkerMixin','mixin/RegionFileStorageAccessor','mixin/RegionFileMixin','TachyonRegionPresenceAccess',
            'TachyonAsyncPlayerDataCache','mixin/PlayerDataStorageMixin')]
        for path in paths:
            data = run(['git','show',f'{revision}:{path}']) if revision else (ROOT/path).read_bytes()
            (source_root / pathlib.Path(path).name).write_bytes(data)
            inputs[path] = hashlib.sha256(data).hexdigest()
        shutil.copyfile(HERE/'Regression.java', source_root/'Regression.java')
        # Keep deterministic resource caps even on many-core workstations.
        cap = ['-XX:ActiveProcessorCount=1','-XX:TieredStopAtLevel=1','-Xmx96m']
        run(['javac', *['-J'+x for x in cap], '--release','17','-encoding','UTF-8','-proc:none','-d','classes',
             *sorted('src/'+p.name for p in source_root.glob('*.java'))], workspace)
        raw = run(['java',*cap,'-Dtachyon.disableNative=true','-cp','classes','Regression'],workspace).decode()
        lines = [line.split('\t',2) for line in raw.splitlines()]
        if not lines or any(len(row)!=3 or row[1] not in ['OK','FAIL'] for row in lines):
            raise RuntimeError('Unexpected fixture output: ' + raw)
        cases = {row[0]:row[1] for row in lines}
        expected=set(["absent-prefetch","absent-region","close-invalidates","detached-future","direct-buffer-rewrite","disabled-does-not-admit","executor-rejected","failed-rewrite","identical-commit-1","identical-commit-2","journal-is-empty-after-abort","journal-worker-task-order","lru-lock","next-wave","prefetch-once","pump-joins-workers","read-only-rewrite","region-token-collision","same-path-restart","same-uuid-new-world","save-window","slice-offset-and-position","snapshot-from-caller","snapshot-to-caller","store-at-capacity","store-over-negative","worker-propagates","worker-survives"])
        if len(cases)!=len(lines) or set(cases)!=expected: raise RuntimeError('Duplicate or changed fixture IDs: '+str(set(cases)^expected))
        print(version, revision or 'candidate', sum(s=='OK' for s in cases.values()),'/',len(cases), 'failed:', [k for k,v in cases.items() if v!='OK'])
        return {'version':version,'revision':revision or 'working_tree','sha256':inputs,'raw':raw,'cases':cases}

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--before',help='baseline revision in this local git repo')
    ap.add_argument('--output',type=pathlib.Path,help='new JSON evidence file')
    ap.add_argument('--version',choices=VERSIONS)
    args = ap.parse_args()
    versions = [args.version] if args.version else VERSIONS
    revision = run(['git','rev-parse','--verify','--end-of-options',args.before+'^{commit}']).decode().strip() if args.before else None
    result = {'scope':'Synthetic stubbed loader callbacks and real JVM core source. Not a server, NBT, Mixin injection or timing benchmark.',
              'jdk':run(['javac','-version']).decode().strip(),'fixture_sha256':{p.name:hashlib.sha256(p.read_bytes()).hexdigest() for p in [HERE/'Regression.java',pathlib.Path(__file__)]},
              'baseline':[check(v,revision) for v in versions] if revision else [],
              'candidate':[check(v,None) for v in versions]}
    if args.output:
        with args.output.open('x',encoding='utf-8') as f:
            json.dump(result,f,indent=2)
            f.write('\n')
    if any('FAIL' in d['cases'].values() for d in result['candidate']): return 1
    if revision and any(b['cases'].keys()!=a['cases'].keys() for b,a in zip(result['baseline'],result['candidate'])): return 2
    return 0

if __name__ == '__main__':
    sys.exit(main())
