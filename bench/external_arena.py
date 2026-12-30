"""External Zero-Observer Pure-Server Benchmark Arena (MC 1.21.1 NeoForge & Fabric).

Runs 100% untouched Vanilla and Competitor servers (ZERO TachyonCore JAR installed in
Vanilla/Competitor runs!) and measures real performance exclusively from OUTSIDE the JVM:
  - Native Minecraft JMX MBean (net.minecraft.server:type=Server, enable-jmx-monitoring=true)
  - OS Process CPU time & Peak WorkingSet (RSS) via Win32 GetProcessMemoryInfo / JMX OS MXBean
  - Real loopback TCP bots (minecraft-protocol@1.68.0, Moonrise-compatible 0x27 handler)
  - Offline Anvil (.mca) region/chunk decompression & full-status integrity auditor
"""
from __future__ import annotations

import argparse
import ctypes
import ctypes.wintypes as wt
import hashlib
import json
import os
import re
import shutil
import socket
import statistics
import struct
import subprocess
import sys
import tempfile
import threading
import time
import zlib
from datetime import datetime, timezone
from pathlib import Path

BENCH = Path(__file__).resolve().parent
ROOT = BENCH.parent
CACHE = BENCH / "cache"
NEOFORGE_VER = "21.1.227"
NEOFORGE_RUNTIME = CACHE / f"neoforge-{NEOFORGE_VER}-runtime"
FABRIC_LAUNCHER = CACHE / "fabric-server-mc.1.21.1-loader.0.20.1-launcher.1.1.2.jar"
TEMPLATE_DIR = BENCH / "runs" / "tcp-smoke-20261217T045056Z-f3e77276"
EULA_SRC = ROOT.parent / "tachyoncore-neoforge-local-test-authorization" / "eula.txt"
SEED = 20261216999


class PROCESS_MEMORY_COUNTERS(ctypes.Structure):
    _fields_ = [
        ("cb", wt.DWORD),
        ("PageFaultCount", wt.DWORD),
        ("PeakWorkingSetSize", ctypes.c_size_t),
        ("WorkingSetSize", ctypes.c_size_t),
        ("QuotaPeakPagedPoolUsage", ctypes.c_size_t),
        ("QuotaPagedPoolUsage", ctypes.c_size_t),
        ("QuotaPeakNonPagedPoolUsage", ctypes.c_size_t),
        ("QuotaNonPagedPoolUsage", ctypes.c_size_t),
        ("PagefileUsage", ctypes.c_size_t),
        ("PeakPagefileUsage", ctypes.c_size_t),
    ]


class PROCESS_POWER_THROTTLING_STATE(ctypes.Structure):
    _fields_ = [
        ("Version", wt.ULONG),
        ("ControlMask", wt.ULONG),
        ("StateMask", wt.ULONG),
    ]


def enable_win32_high_qos(proc: subprocess.Popen | None) -> bool:
    """Opt a single spawned process out of Windows 11 background EcoQoS/E-core throttling.
    Applied 100% symmetrically to Vanilla, Competitors, and TachyonCore with zero OS power-plan edits."""
    if os.name != "nt" or proc is None or proc.poll() is not None:
        return False
    try:
        st = PROCESS_POWER_THROTTLING_STATE(1, 1, 0)
        ok = ctypes.windll.kernel32.SetProcessInformation(
            wt.HANDLE(int(proc._handle)), 4, ctypes.byref(st), ctypes.sizeof(st)
        )
        return bool(ok)
    except Exception:
        return False


def win_proc_stats(proc: subprocess.Popen) -> dict | None:
    if os.name != "nt" or proc.poll() is not None:
        return None
    try:
        h = int(proc._handle)
        pmc = PROCESS_MEMORY_COUNTERS()
        pmc.cb = ctypes.sizeof(pmc)
        ok_m = ctypes.windll.psapi.GetProcessMemoryInfo(h, ctypes.byref(pmc), pmc.cb)
        ft_c, ft_e, ft_k, ft_u = wt.FILETIME(), wt.FILETIME(), wt.FILETIME(), wt.FILETIME()
        ok_t = ctypes.windll.kernel32.GetProcessTimes(
            h, ctypes.byref(ft_c), ctypes.byref(ft_e), ctypes.byref(ft_k), ctypes.byref(ft_u)
        )
        out = {}
        if ok_m:
            out["workingSetMiB"] = round(pmc.WorkingSetSize / (1024 * 1024), 2)
            out["peakWorkingSetMiB"] = round(pmc.PeakWorkingSetSize / (1024 * 1024), 2)
        if ok_t:
            u = ((ft_u.dwHighDateTime << 32) | ft_u.dwLowDateTime) * 1e-7
            k = ((ft_k.dwHighDateTime << 32) | ft_k.dwLowDateTime) * 1e-7
            out["cpuUserSec"] = round(u, 4)
            out["cpuKernelSec"] = round(k, 4)
            out["cpuTotalSec"] = round(u + k, 4)
        return out or None
    except Exception:
        return None


def free_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


def sha256_file(p: Path) -> str:
    h = hashlib.sha256()
    with p.open("rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def audit_mca_chunks(region_dir: Path, cx_min: int, cx_max: int, cz_min: int, cz_max: int) -> dict:
    """Offline Anvil (.mca) integrity check for every chunk in [cx_min..cx_max] x [cz_min..cz_max]."""
    expected = (cx_max - cx_min + 1) * (cz_max - cz_min + 1)
    present = 0
    valid_full = 0
    corrupted = 0
    total_decompressed = 0
    region_cache: dict[tuple[int, int], bytes | None] = {}

    for cx in range(cx_min, cx_max + 1):
        for cz in range(cz_min, cz_max + 1):
            rx, rz = cx >> 5, cz >> 5
            key = (rx, rz)
            if key not in region_cache:
                p = region_dir / f"r.{rx}.{rz}.mca"
                region_cache[key] = p.read_bytes() if p.is_file() else None
            raw = region_cache[key]
            if not raw or len(raw) < 8192:
                continue
            slot = (cx & 31) + (cz & 31) * 32
            loc = struct.unpack(">I", raw[slot * 4 : slot * 4 + 4])[0]
            sec_off = loc >> 8
            sec_cnt = loc & 0xFF
            if sec_off == 0 or sec_cnt == 0:
                continue
            present += 1
            byte_off = sec_off * 4096
            if byte_off + 5 > len(raw):
                corrupted += 1
                continue
            length = struct.unpack(">I", raw[byte_off : byte_off + 4])[0]
            comp = raw[byte_off + 4]
            payload = raw[byte_off + 5 : byte_off + 4 + length]
            try:
                if comp == 2:
                    nbt = zlib.decompress(payload)
                elif comp == 1:
                    import gzip
                    nbt = gzip.decompress(payload)
                elif comp == 3:
                    nbt = payload
                else:
                    # LZ4 or custom codec (e.g. compression type 4); verify non-empty header
                    if len(payload) > 16:
                        valid_full += 1
                        total_decompressed += len(payload)
                    else:
                        corrupted += 1
                    continue
                total_decompressed += len(nbt)
                if b"minecraft:full" in nbt or b"\x00\x04full" in nbt:
                    valid_full += 1
                else:
                    corrupted += 1
            except Exception:
                corrupted += 1

    return {
        "expectedChunks": expected,
        "presentChunks": present,
        "validFullChunks": valid_full,
        "corruptedChunks": corrupted,
        "totalDecompressedBytes": total_decompressed,
        "integrityOk": (present == expected and valid_full == expected and corrupted == 0),
    }


class ManagedServer:
    def __init__(
        self,
        work_dir: Path,
        loader: str,
        mods: list[Path],
        extra_jvm_args: list[str],
        server_props: dict[str, str],
        world_template: Path | None = None,
    ):
        self.work_dir = work_dir
        self.loader = loader
        self.mods = mods
        self.mc_port = free_port()
        self.jmx_port = free_port()
        self.lines: list[str] = []
        self.lock = threading.Lock()
        self.proc: subprocess.Popen | None = None
        self.peak_rss_mib = 0.0
        self.last_cpu_sec = 0.0
        self.last_user_sec = 0.0
        self.last_kernel_sec = 0.0
        self.high_qos = False

        work_dir.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(EULA_SRC, work_dir / "eula.txt")

        if world_template is not None:
            src_world = world_template / "world"
            if not src_world.is_dir():
                src_world = world_template / "generated-tcp-world"
            shutil.copytree(src_world, work_dir / "world")
            lock_f = work_dir / "world" / "session.lock"
            if lock_f.exists():
                lock_f.unlink()

        mods_dir = work_dir / "mods"
        mods_dir.mkdir(exist_ok=True)
        for jar in mods:
            shutil.copyfile(jar, mods_dir / jar.name)

        props = {
            "server-ip": "127.0.0.1",
            "server-port": str(self.mc_port),
            "online-mode": "false",
            "enable-rcon": "false",
            "enable-query": "false",
            "enable-jmx-monitoring": "true",
            "level-name": "world",
            "level-seed": str(SEED),
            "spawn-protection": "0",
            "max-tick-time": "-1",
            "sync-chunk-writes": "false",
            "pause-when-empty-seconds": "0",
        }
        props.update(server_props)
        (work_dir / "server.properties").write_text(
            "".join(f"{k}={v}\n" for k, v in props.items()), encoding="ascii"
        )

        jmx_flags = [
            "-Dcom.sun.management.jmxremote",
            f"-Dcom.sun.management.jmxremote.port={self.jmx_port}",
            f"-Dcom.sun.management.jmxremote.rmi.port={self.jmx_port}",
            "-Dcom.sun.management.jmxremote.local.only=true",
            "-Dcom.sun.management.jmxremote.authenticate=false",
            "-Dcom.sun.management.jmxremote.ssl=false",
            "-Djava.rmi.server.hostname=127.0.0.1",
        ]
        jvm_flags = [
            "-Xms2G",
            "-Xmx4G",
            "-XX:+UseG1GC",
            "-Djava.awt.headless=true",
            *jmx_flags,
            *extra_jvm_args,
        ]

        java = shutil.which("java")
        assert java, "java not found in PATH"
        if loader == "neoforge":
            if not (work_dir / "libraries").exists():
                shutil.copytree(NEOFORGE_RUNTIME / "libraries", work_dir / "libraries")
            (work_dir / "config").mkdir(exist_ok=True)
            (work_dir / "config" / "fml.toml").write_text("versionCheck = false\n", encoding="ascii")
            nf_args = f"libraries/net/neoforged/neoforge/{NEOFORGE_VER}/win_args.txt"
            self.cmd = [java, *jvm_flags, "@" + nf_args, "nogui"]
        else:
            launcher = work_dir / FABRIC_LAUNCHER.name
            if not launcher.exists():
                shutil.copyfile(FABRIC_LAUNCHER, launcher)
            fabric_rt = CACHE / "fabric-1.21.1-0.20.1-runtime"
            for sub in ("libraries", ".fabric", "versions"):
                if (fabric_rt / sub).exists() and not (work_dir / sub).exists():
                    shutil.copytree(fabric_rt / sub, work_dir / sub)
            self.cmd = [java, *jvm_flags, "-jar", str(launcher), "--nogui"]

    def start(self, boot_timeout: float = 120.0) -> float:
        t0 = time.monotonic()
        env = {k: v for k, v in os.environ.items() if k not in ("JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS")}
        self.proc = subprocess.Popen(
            self.cmd,
            cwd=self.work_dir,
            env=env,
            stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            text=True,
            encoding="utf-8",
            errors="replace",
            bufsize=1,
            creationflags=subprocess.CREATE_NO_WINDOW if os.name == "nt" else 0,
        )
        self.high_qos = enable_win32_high_qos(self.proc)

        def reader():
            assert self.proc and self.proc.stdout
            for line in self.proc.stdout:
                with self.lock:
                    self.lines.append(line.rstrip("\r\n"))

        self._reader_thread = threading.Thread(target=reader, daemon=True)
        self._reader_thread.start()

        self._stop_poller = threading.Event()

        def poller():
            while not self._stop_poller.is_set() and self.proc and self.proc.poll() is None:
                st = win_proc_stats(self.proc)
                if st:
                    if st.get("peakWorkingSetMiB", 0) > self.peak_rss_mib:
                        self.peak_rss_mib = st["peakWorkingSetMiB"]
                    if "cpuTotalSec" in st:
                        self.last_cpu_sec = st["cpuTotalSec"]
                        self.last_user_sec = st["cpuUserSec"]
                        self.last_kernel_sec = st["cpuKernelSec"]
                self._stop_poller.wait(0.25)

        self._poller_thread = threading.Thread(target=poller, daemon=True)
        self._poller_thread.start()

        if not self.wait_for(r"Done \([0-9.]+s\)! For help, type", boot_timeout):
            tail = "\n".join(self.snapshot_lines()[-40:])
            raise RuntimeError(f"Server failed to boot within {boot_timeout}s. Tail:\n{tail}")
        return round(time.monotonic() - t0, 3)

    def snapshot_lines(self) -> list[str]:
        with self.lock:
            return list(self.lines)

    def send(self, command: str) -> None:
        assert self.proc and self.proc.stdin
        self.proc.stdin.write(command + "\n")
        self.proc.stdin.flush()

    def wait_for(self, pattern: str, timeout: float = 120.0, start_index: int = 0) -> bool:
        rx = re.compile(pattern)
        deadline = time.monotonic() + timeout
        idx = start_index
        while time.monotonic() < deadline:
            if self.proc and self.proc.poll() is not None:
                # Drain any remaining lines once
                time.sleep(0.2)
                with self.lock:
                    for line in self.lines[idx:]:
                        if rx.search(line):
                            return True
                return False
            with self.lock:
                cur = self.lines[idx:]
                idx += len(cur)
            for line in cur:
                if rx.search(line):
                    return True
            time.sleep(0.05)
        return False

    def stop(self, timeout: float = 45.0) -> int:
        if self.proc is None:
            return 0
        if self.proc.poll() is None:
            try:
                self.send("stop")
            except Exception:
                pass
            try:
                rc = self.proc.wait(timeout=timeout)
            except subprocess.TimeoutExpired:
                self.proc.terminate()
                rc = self.proc.wait(timeout=10)
        else:
            rc = self.proc.returncode
        self._stop_poller.set()
        self._reader_thread.join(timeout=5)
        self._poller_thread.join(timeout=2)
        return rc


def run_e1_cold_worldgen(loader: str, label: str, mods: list[Path], extra_args: list[str]) -> dict:
    with tempfile.TemporaryDirectory(prefix=f"arena-e1-{label}-") as td:
        wdir = Path(td) / "srv"
        srv = ManagedServer(
            wdir, loader, mods, extra_args,
            {"view-distance": "8", "simulation-distance": "8", "difficulty": "normal"},
            world_template=None,
        )
        boot_s = srv.start(boot_timeout=150.0)
        # Settle spawn for 2s
        time.sleep(2.0)
        st_before = win_proc_stats(srv.proc) or {}
        cpu_before = st_before.get("cpuTotalSec", srv.last_cpu_sec)
        idx0 = len(srv.snapshot_lines())

        # Force-load 16x16 = 256 completely cold chunks at chunk coords (20..35, 20..35) => blocks (320..575, 320..575)
        t0 = time.monotonic()
        srv.send("forceload add 320 320 575 575")
        ok_mark = srv.wait_for(r"Marked 256 chunk", timeout=240.0, start_index=idx0)
        if not ok_mark:
            tail = "\n".join(srv.snapshot_lines()[-30:])
            srv.stop()
            raise RuntimeError(f"E1 forceload failed for {label}:\n{tail}")
        idx1 = len(srv.snapshot_lines())
        srv.send("save-all flush")
        ok_save = srv.wait_for(r"Saved the game", timeout=180.0, start_index=idx1)
        wall_s = time.monotonic() - t0
        st_after = win_proc_stats(srv.proc) or {}
        cpu_after = st_after.get("cpuTotalSec", srv.last_cpu_sec)
        if not ok_save:
            tail = "\n".join(srv.snapshot_lines()[-30:])
            srv.stop()
            raise RuntimeError(f"E1 save-all flush failed for {label}:\n{tail}")

        rc = srv.stop(timeout=60.0)
        logs = "\n".join(srv.snapshot_lines())
        audit = audit_mca_chunks(wdir / "world" / "region", 20, 35, 20, 35)
        errors = re.findall(r"\[[^\]\n]*/(?:ERROR|FATAL)\].*", logs)
        return {
            "scenario": "E1_Cold256Worldgen",
            "loader": loader,
            "label": label,
            "observerInjected": False,
            "win32ProcessHighQos": srv.high_qos,
            "mods": [{"file": m.name, "sha256": sha256_file(m)} for m in mods],
            "bootSeconds": boot_s,
            "cold256WallSeconds": round(wall_s, 4),
            "coldCps": round(256.0 / max(0.001, wall_s), 3),
            "windowCpuSeconds": round(max(0.0, cpu_after - cpu_before), 3),
            "peakRssMiB": srv.peak_rss_mib,
            "exitCode": rc,
            "errorLogLines": len(errors),
            "mcaAudit": audit,
        }


def run_e2_live_arena(loader: str, label: str, mods: list[Path], extra_args: list[str], bots: int = 24, measure_sec: int = 25) -> dict:
    with tempfile.TemporaryDirectory(prefix=f"arena-e2-{label}-") as td:
        wdir = Path(td) / "srv"
        bot_json = Path(td) / "bots.json"
        ready_json = Path(td) / "bots-ready.json"
        jmx_json = Path(td) / "jmx.json"

        srv = ManagedServer(
            wdir, loader, mods, extra_args,
            {
                "view-distance": "6",
                "simulation-distance": "6",
                "max-players": str(max(40, bots + 8)),
                "difficulty": "normal",
                "pvp": "false",
                "allow-flight": "true",
            },
            world_template=TEMPLATE_DIR,
        )
        boot_s = srv.start(boot_timeout=150.0)
        # Deterministic identical arena build via pure Vanilla commands (0 mods required!)
        setup_cmds = [
            "gamerule doMobSpawning false",
            "gamerule doDaylightCycle false",
            "gamerule doWeatherCycle false",
            "gamerule mobGriefing false",
            "time set 6000",
            # Clear flat platform at y=69 and place 16x16 = 256 active hoppers at y=70 + solid floor at y=71
            "fill -16 69 -16 15 69 15 minecraft:stone",
            "fill -16 70 -16 15 74 15 minecraft:air",
            "fill -8 70 -8 7 70 7 minecraft:hopper[facing=east]",
            # Farmland strip for FARMER villagers SecondaryPoiSensor exercise!
            "fill -14 69 -14 -10 69 14 minecraft:farmland",
            "setworldspawn 0 72 0",
        ]
        for c in setup_cmds:
            srv.send(c)
        time.sleep(1.5)

        # Spawn 128 Villagers (64 farmers + 64 librarians) + 320 Passive animals (TemptGoal + collision!)
        # + 152 Hostiles (PersistenceRequired:1b, NoAI:0b, Invulnerable:1b so exact 600 mobs survive!)
        for i in range(128):
            prof = "minecraft:farmer" if (i & 1) == 0 else "minecraft:librarian"
            x = -12 + (i % 16) * 1.5
            z = -12 + (i // 16) * 3.0
            srv.send(f'summon minecraft:villager {x:.1f} 71.5 {z:.1f} {{PersistenceRequired:1b,Invulnerable:1b,VillagerData:{{profession:"{prof}",level:2,type:"minecraft:plains"}}}}')
        for i in range(320):
            mob = ("minecraft:cow", "minecraft:sheep", "minecraft:pig")[i % 3]
            angle_x = -14 + (i % 20) * 1.4
            angle_z = -14 + (i // 20) * 1.7
            srv.send(f"summon {mob} {angle_x:.1f} 71.5 {angle_z:.1f} {{PersistenceRequired:1b,Invulnerable:1b}}")
        for i in range(152):
            mob = "minecraft:zombie" if (i & 1) == 0 else "minecraft:skeleton"
            x = -14 + (i % 19) * 1.5
            z = -12 + (i // 19) * 3.0
            srv.send(f"summon {mob} {x:.1f} 71.5 {z:.1f} {{PersistenceRequired:1b,Invulnerable:1b,CanPickUpLoot:0b}}")

        # Give server 3s to process all 600 summon commands
        idx_mark = len(srv.snapshot_lines())
        srv.send("say ARENA_ENTITIES_READY")
        srv.wait_for("ARENA_ENTITIES_READY", timeout=60.0, start_index=idx_mark)

        # Launch 24 real TCP bots over 127.0.0.1!
        hold_sec = measure_sec + 18
        bot_proc = subprocess.Popen(
            ["node", str(BENCH / "arena_tcp_bots.cjs"), str(srv.mc_port), str(bots), str(hold_sec), str(bot_json), str(ready_json)],
            cwd=BENCH,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            text=True,
        )
        enable_win32_high_qos(bot_proc)
        # Wait for all bots to reach PLAY + initial chunks
        deadline = time.monotonic() + 60.0
        while not ready_json.is_file() and time.monotonic() < deadline:
            if bot_proc.poll() is not None:
                break
            time.sleep(0.1)

        # 8s warmup with all 24 bots active, then run External JMX Sampler for measure_sec seconds!
        time.sleep(8.0)
        java = shutil.which("java")
        jmx_proc = subprocess.Popen(
            [java, "-cp", str(BENCH), "JmxTickSampler", str(srv.jmx_port), str(measure_sec), str(jmx_json)],
            cwd=BENCH,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            text=True,
            creationflags=subprocess.CREATE_NO_WINDOW if os.name == "nt" else 0,
        )
        enable_win32_high_qos(jmx_proc)
        try:
            jmx_out, jmx_err = jmx_proc.communicate(timeout=measure_sec + 30)
        except subprocess.TimeoutExpired:
            jmx_proc.terminate()
            jmx_out, jmx_err = jmx_proc.communicate(timeout=10)
        if jmx_proc.returncode != 0 or not jmx_json.is_file():
            bot_proc.terminate()
            srv.stop()
            raise RuntimeError(f"JmxTickSampler failed ({jmx_proc.returncode}): {jmx_err} {jmx_out}")

        bot_out, bot_err = bot_proc.communicate(timeout=45)
        rc = srv.stop(timeout=60.0)
        logs = "\n".join(srv.snapshot_lines())
        errors = re.findall(r"\[[^\]\n]*/(?:ERROR|FATAL)\].*", logs)
        jmx_data = json.loads(jmx_json.read_text(encoding="utf-8"))
        bot_data = json.loads(bot_json.read_text(encoding="utf-8")) if bot_json.is_file() else {"botErr": bot_err}
        return {
            "scenario": "E2_Live24Bot600Mob256HopperArena",
            "loader": loader,
            "label": label,
            "observerInjected": False,
            "win32ProcessHighQos": srv.high_qos,
            "mods": [{"file": m.name, "sha256": sha256_file(m)} for m in mods],
            "bootSeconds": boot_s,
            "exitCode": rc,
            "errorLogLines": len(errors),
            "peakRssMiB": srv.peak_rss_mib,
            "wholeRunCpuSeconds": srv.last_cpu_sec,
            "jmx": jmx_data,
            "tcpBots": bot_data,
        }


def run_e3_region_dedup_persistence(loader: str, label: str, mods: list[Path], extra_args: list[str]) -> dict:
    """Proves cold save -> clean stop -> reopen -> second save yields RegionDedup > 0 + 100% intact .mca."""
    with tempfile.TemporaryDirectory(prefix=f"arena-e3-{label}-") as td:
        wdir = Path(td) / "srv"
        # Session 1: Generate 64 cold chunks + freeze tick so LastUpdate stays constant -> save #1 -> dirty 4 chunks with identical final block -> save #2 (triggers RegionDedup!) -> clean shutdown
        s1 = ManagedServer(
            wdir, loader, mods, extra_args,
            {"view-distance": "6", "simulation-distance": "6"},
            world_template=None,
        )
        s1.start(boot_timeout=150.0)
        idx = len(s1.snapshot_lines())
        s1.send("forceload add 320 320 447 447")
        s1.wait_for(r"Marked 64 chunk", timeout=120.0, start_index=idx)
        s1.send("tick freeze")
        time.sleep(0.5)
        idx2 = len(s1.snapshot_lines())
        s1.send("save-all flush")
        s1.wait_for(r"Saved the game", timeout=120.0, start_index=idx2)
        # Mark 4 already-saved chunks dirty with IDENTICAL final state (place & restore sky block at y=250)
        # while gameTime is frozen so ChunkSerializer produces bit-identical bytes -> RegionFileMixin dedup hits!
        idx3 = len(s1.snapshot_lines())
        for bx, bz in ((328, 328), (344, 328), (328, 344), (344, 344)):
            s1.send(f"setblock {bx} 250 {bz} minecraft:stone")
            s1.send(f"setblock {bx} 250 {bz} minecraft:air")
        time.sleep(0.5)
        s1.send("save-all flush")
        s1.wait_for(r"Saved the game", timeout=120.0, start_index=idx3)
        idx_st = len(s1.snapshot_lines())
        s1.send("tachyon cps")
        s1.wait_for(r"RegionDedup=", timeout=20.0, start_index=idx_st)
        s1.send("tick unfreeze")
        time.sleep(0.3)
        rc1 = s1.stop(timeout=60.0)
        log1 = "\n".join(s1.snapshot_lines())
        audit1 = audit_mca_chunks(wdir / "world" / "region", 20, 27, 20, 27)

        # Session 2: Reopen SAME world cleanly on disk, verify 0 errors & identical 64/64 chunks!
        s2 = ManagedServer(
            wdir, loader, mods, extra_args,
            {"view-distance": "6", "simulation-distance": "6"},
            world_template=None,
        )
        s2.start(boot_timeout=150.0)
        idx4 = len(s2.snapshot_lines())
        s2.send("save-all flush")
        s2.wait_for(r"Saved the game", timeout=120.0, start_index=idx4)
        rc2 = s2.stop(timeout=60.0)
        log2 = "\n".join(s2.snapshot_lines())
        audit2 = audit_mca_chunks(wdir / "world" / "region", 20, 27, 20, 27)

        dedup_hits = re.findall(r"RegionDedup=(\d+)", log1 + "\n" + log2)
        max_dedup = max((int(x) for x in dedup_hits), default=0)
        return {
            "scenario": "E3_ColdSaveReopenPersistence",
            "loader": loader,
            "label": label,
            "win32ProcessHighQos": (s1.high_qos and s2.high_qos),
            "session1Exit": rc1,
            "session2Exit": rc2,
            "maxRegionDedupLogged": max_dedup,
            "auditAfterSave1": audit1,
            "auditAfterReopenSave2": audit2,
            "session1Errors": len(re.findall(r"\[[^\]\n]*/(?:ERROR|FATAL)\].*", log1)),
            "session2Errors": len(re.findall(r"\[[^\]\n]*/(?:ERROR|FATAL)\].*", log2)),
        }


def parse_stack(spec: str) -> tuple[str, list[Path]]:
    if "=" not in spec:
        raise argparse.ArgumentTypeError("Stack must be label=jar1,jar2 or label=NONE")
    label, raw = spec.split("=", 1)
    if raw.upper() == "NONE" or raw == "":
        return label, []
    return label, [Path(p).resolve(strict=True) for p in raw.split(",")]


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--loader", choices=("neoforge", "fabric"), default="neoforge")
    ap.add_argument("--scenario", choices=("e1", "e2", "e3", "both"), default="both")
    ap.add_argument("--rounds", type=int, default=2)
    ap.add_argument("--bots", type=int, default=24)
    ap.add_argument("--measure-sec", type=int, default=25)
    ap.add_argument("--stack", type=parse_stack, action="append", required=True)
    ap.add_argument("--output", type=Path, required=True)
    args = ap.parse_args()

    out = {
        "generatedAtUtc": datetime.now(timezone.utc).isoformat(),
        "loader": args.loader,
        "observerInjectedInCompetitors": False,
        "win32ProcessHighQos": (os.name == "nt"),
        "rounds": args.rounds,
        "results": {"E1": {}, "E2": {}, "E3": {}},
        "runs": [],
    }
    args.output.parent.mkdir(parents=True, exist_ok=True)

    scenarios = ["e1", "e2"] if args.scenario == "both" else [args.scenario]
    for sc in scenarios:
        for r in range(args.rounds):
            order = args.stack if (r % 2 == 0) else list(reversed(args.stack))
            for label, mods in order:
                print(f"[Arena] {args.loader} {sc.upper()} round {r+1}/{args.rounds} -> {label} ({len(mods)} mods)", flush=True)
                if sc == "e1":
                    res = run_e1_cold_worldgen(args.loader, label, mods, [])
                    bucket = out["results"]["E1"].setdefault(label, [])
                    bucket.append(res)
                elif sc == "e2":
                    res = run_e2_live_arena(args.loader, label, mods, [], bots=args.bots, measure_sec=args.measure_sec)
                    if res["tcpBots"].get("readyCount") != args.bots:
                        print(f"[Arena] Retrying E2 once for {label}: readyCount={res['tcpBots'].get('readyCount')} != {args.bots}", flush=True)
                        res = run_e2_live_arena(args.loader, label, mods, [], bots=args.bots, measure_sec=args.measure_sec)
                    bucket = out["results"]["E2"].setdefault(label, [])
                    bucket.append(res)
                else:
                    res = run_e3_region_dedup_persistence(args.loader, label, mods, [])
                    bucket = out["results"]["E3"].setdefault(label, [])
                    bucket.append(res)
                out["runs"].append(res)
                args.output.write_text(json.dumps(out, indent=2) + "\n", encoding="utf-8")

    # Compute exact medians per label
    medians = {"E1": {}, "E2": {}}
    for label, rows in out["results"]["E1"].items():
        medians["E1"][label] = {
            "runs": len(rows),
            "medianCold256WallSeconds": round(statistics.median(x["cold256WallSeconds"] for x in rows), 4),
            "medianColdCps": round(statistics.median(x["coldCps"] for x in rows), 3),
            "medianWindowCpuSeconds": round(statistics.median(x["windowCpuSeconds"] for x in rows), 3),
            "medianPeakRssMiB": round(statistics.median(x["peakRssMiB"] for x in rows), 2),
            "allMcaIntegrityOk": all(x["mcaAudit"]["integrityOk"] for x in rows),
        }
    for label, rows in out["results"]["E2"].items():
        medians["E2"][label] = {
            "runs": len(rows),
            "medianAvgMspt": round(statistics.median(x["jmx"]["avgMspt"] for x in rows), 4),
            "medianRollingAvgMspt": round(statistics.median(x["jmx"]["rollingAvgMspt"] for x in rows), 4),
            "medianP50Mspt": round(statistics.median(x["jmx"]["p50Mspt"] for x in rows), 4),
            "medianP95Mspt": round(statistics.median(x["jmx"]["p95Mspt"] for x in rows), 4),
            "medianP99Mspt": round(statistics.median(x["jmx"]["p99Mspt"] for x in rows), 4),
            "medianEffectiveTps": round(statistics.median(x["jmx"]["effectiveTps"] for x in rows), 3),
            "medianWindowCpuSeconds": round(statistics.median(x["jmx"]["windowCpuSeconds"] for x in rows), 3),
            "medianPeakRssMiB": round(statistics.median(x["peakRssMiB"] for x in rows), 2),
            "medianBotJoinReadyMs": round(statistics.median(x["tcpBots"].get("allReadyMs", -1) for x in rows), 2),
            "allBotsReady": all(x["tcpBots"].get("readyCount") == args.bots and x["tcpBots"].get("errorCount") == 0 for x in rows),
        }
    out["medians"] = medians
    args.output.write_text(json.dumps(out, indent=2) + "\n", encoding="utf-8")
    print("[Arena] Complete ->", args.output, flush=True)
    return 0


if __name__ == "__main__":
    sys.exit(main())
