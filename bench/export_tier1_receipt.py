"""Export compact Tier 1 ABBA receipt JSON (with CPU/Kernel/Alloc/RSS/Invariants) and reclaim heavy runtime/world bloat."""
import json
import pathlib
import shutil
import sys

def main():
    if len(sys.argv) < 3:
        print("Usage: export_tier1_receipt.py <session_dir> <out_json> [--reclaim]")
        return 2
    d = pathlib.Path(sys.argv[1]).resolve()
    out_path = pathlib.Path(sys.argv[2]).resolve()
    reclaim = "--reclaim" in sys.argv[3:]
    summary = json.loads((d / "summary.json").read_text(encoding="utf-8-sig"))
    runs = {}
    for sub in sorted(d.glob("r*-*")):
        r = json.loads((sub / "report.json").read_text(encoding="utf-8-sig"))
        m = json.loads((sub / "manifest.json").read_text(encoding="utf-8-sig"))
        hr = m.get("hotspotResources", {})
        runs[sub.name] = {
            "label": m["label"],
            "mode": m["mode"],
            "mods": m["mods"],
            "avgMspt": r["hotspot100pAvgMspt"],
            "p50Mspt": r["hotspot100pP50Mspt"],
            "p95Mspt": r["hotspot100pP95Mspt"],
            "p99Mspt": r["hotspot100pP99Mspt"],
            "tps": r["hotspotObservedTps"],
            "login100Ms": r["login100PlayersTotalMs"],
            "hub8100Ms": r["hubChunkBroadcast8100Ms"],
            "netty8100Ms": r["nettyCompression8100Ms"],
            "hopperMs": r["hopper256x80Ms"],
            "explosionMs": r["explosion16Ms"],
            "villagerMs": r["villagerHall128x80Ms"],
            "itemXpMs": r["itemXpStorm600x40Ms"],
            "recipeMs": r["recipe10000Ms"],
            "playerContacts": r["playerContacts"],
            "playerContactSequence64": r["playerContactSequence64"],
            "playerVelocityQuantized64": r["playerVelocityQuantized64"],
            "corruptedSections": r["corruptedSections"],
            "hotspotResources": hr,
        }
        print(
            f"{sub.name}: Avg={r['hotspot100pAvgMspt']} P99={r['hotspot100pP99Mspt']} "
            f"MainCpu={hr.get('gameThreadCpuNs', 0)/1e9:.2f}s ProcCpu={hr.get('processCpuNs', 0)/1e9:.2f}s "
            f"Kern={hr.get('sampledCpuKernelSeconds')}s Alloc={hr.get('allocatedMainBytes', 0)/1048576:.1f}MiB "
            f"RSS={hr.get('peakObservedWorkingSetBytes', 0)/1048576:.0f}MiB GCs={hr.get('gcs')}/{hr.get('gcMillis')}ms"
        )
    out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_text(
        json.dumps({"session": d.name, "summary": summary, "runs": runs}, indent=2) + "\n",
        encoding="utf-8",
    )
    inv = summary.get("invariantChecks", {})
    print("INVARIANTS:", all(inv.values()), f"({sum(inv.values())}/{len(inv)})")
    if reclaim:
        reclaimed = 0
        for sub in sorted(d.glob("r*-*")):
            for heavy in ("libraries", "world", "logs", "crash-reports", "config"):
                p = sub / heavy
                if p.exists():
                    for f in p.rglob("*"):
                        if f.is_file():
                            reclaimed += f.stat().st_size
                    shutil.rmtree(p, ignore_errors=True)
        print(f"Reclaimed {reclaimed / (1024 * 1024):.1f} MiB from {d.name}")
    return 0

if __name__ == "__main__":
    sys.exit(main())
