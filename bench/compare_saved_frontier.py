#!/usr/bin/env python3
"""Read saved FULL chunks from two owned frontier worlds; compare decoded blocks/biomes, not palette ordering."""
import argparse, gzip, hashlib, json, struct, zlib
from pathlib import Path
from audit_neo_persistence import nbt,sha

def coordinates(anchors):
    return [(bx+x,bz+z) for bx,bz in anchors for x in range(4) for z in range(4)]

FRONTIERS={"burst":[(120,120),(136,120),(120,136),(136,136)],
           "stream":[(-174,-174),(-190,-174)]}

def chunk(world,cx,cz):
    f=world/"region"/f"r.{cx>>5}.{cz>>5}.mca"
    slot=(cx&31)+32*(cz&31)
    with f.open("rb") as stream:
        stream.seek(4*slot)
        index=stream.read(4)
        assert len(index)==4
        start,count=int.from_bytes(index[:3],"big"),index[3]
        assert start>=2 and count>0
        stream.seek(start*4096)
        size=struct.unpack(">I",stream.read(4))[0]
        if not 1<size<=count*4096-4:
            raise ValueError("invalid selected MCA sector length")
        saved=stream.read(size)
        assert len(saved)==size
    if saved[0]==2:
        data=zlib.decompress(saved[1:])
    elif saved[0]==1:
        data=gzip.decompress(saved[1:])
    else:
        raise ValueError("unsupported external, uncompressed, or LZ4 chunk")
    value=nbt(data)
    assert [value["xPos"],value["zPos"]]==[cx,cz]
    assert value["Status"]=="minecraft:full"
    return saved,value

def entries(section, kind):
    region=section[kind]
    pal=region["palette"]
    if kind=="block_states":
        pal=[(x["Name"],tuple(sorted(x.get("Properties",{}).items()))) for x in pal]
        minimum,cells=4,4096
    else:
        minimum,cells=1,64
    values=region.get("data")
    if len(pal)==1:
        return pal,(),0,cells
    width=max(minimum,(len(pal)-1).bit_length())
    step=64//width
    assert values is not None and len(values)==(cells+step-1)//step
    return pal,tuple(values),width,cells

def palette_compare(left,right,coord,sy,kind):
    a,b=entries(left,kind),entries(right,kind)
    if a==b:
        return 0,[]
    def value(enc,i):
        pal,data,bits,_=enc
        if not bits: return pal[0]
        width=64//bits
        return pal[(data[i//width]>>((i%width)*bits))&((1<<bits)-1)]
    diff=0
    examples=[]
    for i in range(a[3]):
        x,y=value(a,i),value(b,i)
        if x==y: continue
        diff+=1
        if len(examples)<4:
            if kind=="block_states":
                pos=[coord[0]*16+(i&15),sy*16+(i>>8),coord[1]*16+((i>>4)&15)]
            else:
                pos=[coord[0]*4+(i&3),sy*4+(i>>4),coord[1]*4+((i>>2)&3)]
            examples.append({"position":pos,"a":x,"b":y})
    return diff,examples

def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument("owned_run_a",type=Path)
    p.add_argument("owned_run_b",type=Path)
    p.add_argument("output",type=Path)
    p.add_argument("--hub",action="store_true",help="Compare the 9x9 hub after clean shutdown, not frontier probes")
    a=p.parse_args()
    roots=[a.owned_run_a.resolve(strict=True),a.owned_run_b.resolve(strict=True)]
    manifests=[json.loads((root/"manifest.json").read_text(encoding="utf8")) for root in roots]
    for root,receipt in zip(roots,manifests):
        assert receipt["isDisposableWorld"] is True and receipt["properties"]["level-name"]=="generated-world"
        assert receipt["exitCode"]==0 and receipt["loader"]=="neoforge"
        data=nbt(gzip.decompress((root/"generated-world"/"level.dat").read_bytes()))
        assert data["Data"]["WorldGenSettings"]["seed"]==receipt["properties"]["level-seed"]
    assert manifests[0]["properties"]["level-seed"]==manifests[1]["properties"]["level-seed"]
    a.output.mkdir()
    summary={}
    for phase,anchors in ({"hub":None} if a.hub else FRONTIERS).items():
        phase_result=[]
        selected=[(x,z) for x in range(-4,5) for z in range(-4,5)] if a.hub else coordinates(anchors)
        for coords in selected:
            l,r=[chunk(root/"generated-world",*coords) for root in roots]
            x,y=l[1],r[1]
            xs={section["Y"]:section for section in x["sections"] if "block_states" in section}
            ys={section["Y"]:section for section in y["sections"] if "block_states" in section}
            assert xs.keys()==ys.keys()
            out={"coordinates":coords,"counts":{},"examples":{},
                 "savedRawSha256s":[hashlib.sha256(l[0]).hexdigest(),hashlib.sha256(r[0]).hexdigest()],
                 "lastUpdate":[x["LastUpdate"],y["LastUpdate"]]}
            for kind in ["block_states","biomes"]:
                count=0
                examples=[]
                for sy in sorted(xs):
                    delta,values=palette_compare(xs[sy],ys[sy],coords,sy,kind)
                    count+=delta
                    examples.extend(values[:4-len(examples)])
                out["counts"][kind]=count
                if examples:
                    out["examples"][kind]=examples
            if a.hub or any(out["counts"].values()):
                for label,raw in zip(("a","b"),(l[0],r[0])):
                    (a.output/f"{phase}.{coords[0]}.{coords[1]}.{label}.payload").write_bytes(raw)
            phase_result.append(out)
        summary[phase]={"chunksRead":len(phase_result),
                        "differentChunks":sum(any(x["counts"].values()) for x in phase_result),
                        "differentBlocks":sum(x["counts"]["block_states"] for x in phase_result),
                        "differentQuartBiomes":sum(x["counts"]["biomes"] for x in phase_result),
                        "chunks":phase_result}
    record={"scope":("After shutdown, saved 9x9 hub: not proof of the state at preload or at transmit time" if a.hub else
                     "Independent decode of all expected persisted frontier chunk blocks and quart biomes, excluding lighting and entity NBT"),
            "seed":manifests[0]["properties"]["level-seed"],
            "runs":[{"name":r.name,"batch":r.parent.name,"sha256":sha(r/"manifest.json")} for r in roots],
            "frontiers":summary}
    (a.output/"report.json").write_text(json.dumps(record,indent=2)+"\n",encoding="utf-8")
    for name,phase in summary.items():
        print(name, {k:v for k,v in phase.items() if k!="chunks"})
        for c in [x for x in phase['chunks'] if x['examples']][:4]:
            print(c['coordinates'],c['counts'],c['examples'])
if __name__=="__main__": main()
