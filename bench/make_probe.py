#!/usr/bin/env python3
"""From the same remapped artifact, emit a no-optimizer Fabric benchmark probe."""
import argparse
import json
from pathlib import Path
import zipfile

ap = argparse.ArgumentParser(description=__doc__)
ap.add_argument("source",type=Path)
ap.add_argument("destination",type=Path)
args=ap.parse_args()
mixins="tachyoncore.mixins.json"
package="dev.tachyoncore.mc.mixin"
hook="MinecraftServerMixin"
with zipfile.ZipFile(args.source) as src:
    mod=json.loads(src.read("fabric.mod.json"))
    mixin=json.loads(src.read(mixins))
    assert mod["id"]=="tachyoncore" and mod["mixins"]==[mixins]
    assert mixin["package"]==package and hook in mixin["mixins"]
    assert not any(n.startswith("META-INF/services/") and not n.endswith("/") for n in src.namelist())
    probe={"schemaVersion":1,"id":"tachyon_bench_probe","version":mod["version"],
           "name":"Tachyon benchmark probe (no optimizer)","environment":"server",
           "mixins":["tachyon-bench-probe.mixins.json"],"depends":mod["depends"]}
    probe_mixin={k:v for k,v in mixin.items() if k in
                 ("required","minVersion","package","compatibilityLevel","injectors","refmap")}
    probe_mixin["mixins"]=[hook]
    with zipfile.ZipFile(args.destination,"x",compression=zipfile.ZIP_DEFLATED) as dst:
        dst.writestr("fabric.mod.json",json.dumps(probe))
        dst.writestr("tachyon-bench-probe.mixins.json",json.dumps(probe_mixin))
        for name in src.namelist():
            if name in ("fabric.mod.json",mixins) or name.startswith(("META-INF/","natives/")):
                continue
            if name.startswith(package.replace(".","/")+"/") and not name.endswith("/"+hook+".class"):
                continue
            dst.writestr(name,src.read(name))
print(args.destination)

