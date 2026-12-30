#!/usr/bin/env python3
"""Independent read-only replay of the 32 selected NeoForge persistence sector payloads."""
import argparse
import gzip
import hashlib
import io
import json
from pathlib import Path
import re
import struct
import zlib

def sha(p):
    return hashlib.sha256(p.read_bytes()).hexdigest()

def nbt(raw):
    f=io.BytesIO(raw)
    def take(n):
        if n<0 or n>len(raw): raise ValueError("invalid length")
        data=f.read(n)
        if len(data)!=n: raise ValueError("truncated NBT")
        return data
    def num(fmt):
        return struct.unpack(">"+fmt,take(struct.calcsize(">"+fmt)))[0]
    def string():
        return take(num("H")).decode("utf-8")
    formats={1:"b",2:"h",3:"i",4:"q",5:"f",6:"d"}
    def record(t,depth=0):
        if depth>60: raise ValueError("unexpected nesting")
        if t in formats: return num(formats[t])
        if t==7: return take(num("i"))
        if t==8: return string()
        if t==9:
            child,n=num("B"),num("i")
            if n<0 or n>len(raw): raise ValueError("invalid list count")
            return [record(child,depth+1) for _ in range(n)]
        if t==10:
            out={}
            while True:
                child=num("B")
                if child==0: return out
                name=string()
                if name in out: raise ValueError("duplicate tag")
                out[name]=record(child,depth+1)
        if t==11 or t==12:
            count=num("i"); fmt="i" if t==11 else "q"
            return struct.unpack(">"+str(count)+fmt,take(count*(4 if t==11 else 8)))
        raise ValueError(f"unsupported NBT type {t}")
    if num("B")!=10: raise ValueError("not a named compound")
    string()
    obj=record(10)
    if f.read(1): raise ValueError("trailing NBT")
    return obj

def payload(path,expected):
    assert sha(path)==expected
    raw=path.read_bytes()
    if raw[0]==2:
        dc=zlib.decompressobj()
        decoded=dc.decompress(raw[1:],2_000_000)
        assert dc.eof and not dc.unused_data and not dc.unconsumed_tail
    elif raw[0]==1:
        decoded=gzip.decompress(raw[1:])
    else:
        raise ValueError("unexpected sector compression")
    return nbt(decoded)

def main():
    ap=argparse.ArgumentParser(description=__doc__)
    ap.add_argument("evidence",type=Path)
    ap.add_argument("output",type=Path)
    a=ap.parse_args()
    root=a.evidence
    summary=json.loads((root/"summary.json").read_text(encoding="utf-8"))
    assert summary["runtime_lock_sha256"]=="967686e5e8cc8fb37d80c335341641b77bb7e1b39c4293f51c976640043c5d61"
    assert summary["eula_copied_unchanged_sha256"]=="64a220d44851dbdf304e017ba17f99e7ea996a5bbe75b6b08d10fa5bcfbde2a1"
    expected_jars={"baseline":"95b11b81c52396b9af4e3a0850b696c9d97950ee434806fd0740828c6ac47b76",
                   "storage":"0151437e8396d865397e1d69dd08b78e4efd5f461ed6db9576bd092220736a6b"}
    assert summary["pinned_jars"]==expected_jars
    allstates=[]
    receipts={}
    for label,want in expected_jars.items():
        d=root/label
        man=d/"manifest.json"; m=json.loads(man.read_text(encoding="utf-8"))
        assert m["jar_sha256"]==want and sha(man)==summary["runs"][label]["manifest"]
        assert m["eula_fixture_sha256"]==summary["eula_copied_unchanged_sha256"]
        assert m["runtime_sha256"]==summary["runtime_lock_sha256"]
        for ph in (1,2):
            phase=m["phases"][ph-1]
            log=d/f"phase{ph}.log"; text=log.read_text(encoding="utf-8")
            assert sha(log)==phase["log_sha256"] and phase["exit"]==0 and not phase["anomalies"]
            assert "NeoForge mod loading, version 21.1.227, for MC 1.21.1" in text
            assert "Starting Minecraft server on 127.0.0.1:0" in text and "All dimensions are saved" in text
            assert ("No existing world data, creating new world" in text)==(ph==1)
            assert sorted(re.findall(r"\[Server\] TC_ASSERT_(\w+)",text))==sorted(
                ["COUNT"]+[f"{p}_{i}" for p in ("BLOCK","MARKER") for i in range(4)])
            assert re.findall(r"\bCircuitTrips=(\d+)\b", text)==["0"]
            assert not re.search(r"\[[^]\n]*/(?:ERROR|FATAL)\]",text)
            proof=d/f"proof{ph}"
            catalogue={p["file"]:p for p in json.loads((proof/"payloads.json").read_text(encoding="utf-8"))}
            assert len(catalogue)==8
            expected=[]
            for i,(x,z) in enumerate([(-1,-1),(-1,0),(0,-1),(0,0)]):
                for kind in ("region","entities"):
                    filename=f"{kind}.{x}.{z}.payload"
                    rec=catalogue[filename]
                    assert rec["slot"]==31*(x<0)+32*31*(z<0)
                    n=payload(proof/filename,rec["sha256"])
                    assert n["DataVersion"]==3955
                    if kind=="region":
                        assert [n["xPos"],n["zPos"]]==[x,z]
                        items=[be for be in n["block_entities"] if (be["x"],be["y"],be["z"])==(x,220,z)]
                        assert len(items)==1 and items[0]["id"]=="minecraft:barrel"
                        stack=items[0]["Items"]
                        assert stack==[{"id":"minecraft:diamond","count":23+i,"Slot":0}]
                    else:
                        assert list(n["Position"])==[x,z]
                        markers=[en for en in n["Entities"] if "tc_proof" in en.get("Tags",[])]
                        assert len(markers)==1
                        entity=markers[0]
                        assert entity["id"]=="minecraft:armor_stand"
                        assert sorted(entity["Tags"])==[f"tc_{i}","tc_proof"]
                        assert entity["Pos"]==[x+0.5,222.0,z+0.5]
                expected.append({"pos":[x,z],"item":stack[0],"marker":entity["Pos"],"type":entity["id"],"tags":sorted(entity["Tags"])})
            assert hashlib.sha256(json.dumps(expected,sort_keys=True).encode()).hexdigest()==phase["state_sha256"]
            allstates.append(expected)
            receipts[f"{label}-phase{ph}"]={"selectedSectorCount":8,"phaseLogSha256":sha(log),"stateSha256":phase["state_sha256"],
                                             "dedupObserved":[int(v) for v in re.findall(r"RegionDedup=(\d+) skips",text)]}
    assert len(allstates)==4 and all(x==allstates[0] for x in allstates)
    out={"status":"PASSED_GRACEFUL_PARTIAL_PERSISTENCE_FIXTURE","audit":"independent NBT decoder + hash/condition replay",
         "scope":"4 barrels and 4 markers in 4 selected chunks after graceful save/stop and cold JVM reopen per variant",
         "notTested":["crash recovery","positive cache-dedup skip","network clients","production worlds","performance"],
         "states":allstates[0],"phases":receipts}
    with a.output.open("x",encoding="utf-8") as f: json.dump(out,f,indent=2);f.write("\n")
    print(json.dumps(out,indent=2))
if __name__=="__main__":main()
