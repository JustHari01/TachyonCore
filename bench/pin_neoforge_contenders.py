#!/usr/bin/env python3
"""Pin and optionally download NeoForge 1.21.1 comparator artifacts from original project release metadata."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import shutil
from urllib.request import Request,urlopen

ROOT=Path(__file__).resolve().parent
MODS={
    "lithium":"DDUrRVCA","c2me-neoforge":"VACgDPOc","moonrise":"eIaUXSTm",
    "async":"pP8zrgTu","servercore":"6N9hXiRa","ferritecore":"x7kQWVju",
    "modernfix":"bxqTIGhS","noisium":"nJBE6tif","scalablelux":"j10HNoNf",
}
p=argparse.ArgumentParser(description=__doc__)
p.add_argument("names",nargs="*",choices=tuple(MODS))
p.add_argument("--download",action="store_true")
a=p.parse_args()
records={}
for slug in a.names:
    vid=MODS[slug]
    endpoint=f"https://api.modrinth.com/v2/version/{vid}"
    with urlopen(Request(endpoint,headers={"User-Agent":"TachyonCore benchmark reproducibility audit"}),timeout=20) as f:
        item=json.load(f)
    if item.get("id")!=vid or "neoforge" not in item["loaders"] or "1.21.1" not in item["game_versions"]:
        raise ValueError(f"{slug} release does not match expected loader/game")
    primary=[file for file in item["files"] if file["primary"] and file["filename"].endswith(".jar")]
    if len(primary)!=1:
        raise ValueError(f"{slug} has no unique primary JAR")
    file=primary[0]
    digest=file["hashes"]["sha512"].lower()
    name=file["filename"]
    if (not file["url"].startswith("https://cdn.modrinth.com/") or
        re.search(r"[/\\:\x00]",name) or not re.fullmatch(r"[0-9a-f]{128}",digest)):
        raise ValueError("Unexpected version file metadata")
    records[slug]={"id":vid,"version":item["version_number"],"channel":item["version_type"],
        "metadata":endpoint,"url":file["url"],"filename":name,"sha512":digest,
        "bytes":file["size"],"requiredDependencies":[d for d in item["dependencies"] if d["dependency_type"]=="required"]}
    if a.download:
        cache=ROOT/"cache/neoforge-contenders"/slug
        cache.mkdir(parents=True,exist_ok=True)
        f=cache/name
        if not f.exists():
            t=cache/(name+".download")
            with urlopen(file["url"],timeout=30) as src,t.open("xb") as dst:
                if not src.geturl().startswith("https://cdn.modrinth.com/"):
                    raise ValueError("Unexpected CDN redirect")
                shutil.copyfileobj(src,dst)
            with t.open("rb") as stream:
                if hashlib.file_digest(stream,"sha512").hexdigest()!=digest:
                    raise ValueError("Checksum mismatch during download")
            t.rename(f)
        with f.open("rb") as stream:
            if hashlib.file_digest(stream,"sha512").hexdigest()!=digest:
                raise ValueError("Local artifact checksum mismatch")
        records[slug]["downloadedAndHashed"]=True
print(json.dumps(records,indent=2))

