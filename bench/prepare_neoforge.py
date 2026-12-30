#!/usr/bin/env python3
"""Install the checksum-verified NeoForge dedicated runtime, no gameplay."""
from pathlib import Path
import hashlib
import json
import re
import shutil
import subprocess
from urllib.request import urlopen

VERSION="21.1.227"
NAME=f"neoforge-{VERSION}-installer.jar"
URL=f"https://maven.neoforged.net/releases/net/neoforged/neoforge/{VERSION}/{NAME}"
CACHE=Path(__file__).resolve().parent/"cache"
TARGET=CACHE/f"neoforge-{VERSION}-runtime"
CACHE.mkdir(exist_ok=True)
if (TARGET/"installed-runtime-lock.json").exists():
    raise SystemExit("Already installed; use the pinned cache")
TARGET.mkdir()
installer=CACHE/NAME
with urlopen(URL+".sha256",timeout=30) as response:
    expected=response.read().decode().split()[0].lower()
if not re.fullmatch(r"[a-f0-9]{64}",expected):
    raise ValueError("Unexpected NeoForge checksum document")
if not installer.exists():
    stage=installer.with_suffix(".jar.download")
    with urlopen(URL,timeout=40) as response, stage.open("xb") as out:
        if not response.geturl().startswith("https://maven.neoforged.net/"):
            raise ValueError("Unexpected NeoForge installer redirect")
        shutil.copyfileobj(response,out)
    with stage.open("rb") as f:
        if hashlib.file_digest(f,"sha256").hexdigest()!=expected:
            raise ValueError("NeoForge installer checksum failed")
    stage.rename(installer)
with installer.open("rb") as f:
    if hashlib.file_digest(f,"sha256").hexdigest()!=expected:
        raise ValueError("NeoForge installer checksum failed on cache")
print(f"Official NeoForge {VERSION} installer SHA-256: {expected}",flush=True)
cmd=["java","-jar",str(installer),"--installServer"]
with (TARGET/"install.log").open("wb") as log:
    subprocess.run(cmd,cwd=TARGET,stdout=log,stderr=subprocess.STDOUT,timeout=420,check=True)
args=TARGET/f"libraries/net/neoforged/neoforge/{VERSION}/win_args.txt"
assert args.is_file(),f"Missing {args}"
artifacts={}
for f in sorted((TARGET/"libraries").rglob("*")):
    if f.is_file():
        with f.open("rb") as fh: artifacts[f.relative_to(TARGET).as_posix()]=hashlib.file_digest(fh,"sha256").hexdigest()
(TARGET/"installed-runtime-lock.json").write_text(json.dumps({"version":VERSION,"installer":NAME,
        "installerSha256":expected,"provider":URL,"files":artifacts},indent=2)+"\n",encoding="utf-8")
print("Runtime installed:",TARGET,len(artifacts),"pinned files",flush=True)

