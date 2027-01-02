"""Verify all 8 TachyonCore v3.0.0 release JARs and embedded Dual-OS Rust native binaries."""
import hashlib
import json
import pathlib
import re
import struct
import sys
import zipfile

FORBIDDEN_MIXINS = {
    "NoiseChunkGeneratorMixin",
    "ChunkMapUnsafeMixin",
    "ServerLevelUnsafeMixin",
}

EXPECTED_JARS = [
    "tachyoncore-3.0.0-mc1.20.1-fabric.jar",
    "tachyoncore-3.0.0-mc1.20.1-forge.jar",
    "tachyoncore-3.0.0-mc1.21.1-fabric.jar",
    "tachyoncore-3.0.0-mc1.21.1-forge.jar",
    "tachyoncore-3.0.0-mc1.21.1-neoforge.jar",
    "tachyoncore-3.0.0-mc1.21.11-fabric.jar",
    "tachyoncore-3.0.0-mc26.4.1-fabric.jar",
    "tachyoncore-3.0.0-mc26.4.1-neoforge.jar",
]


def parse_class_info(data: bytes):
    if len(data) < 10 or data[:4] != b"\xCA\xFE\xBA\xBE":
        return 0, False, []
    major = struct.unpack(">H", data[6:8])[0]
    cp_count = struct.unpack(">H", data[8:10])[0]
    pos = 10
    cp = {}
    i = 1
    while i < cp_count and pos < len(data):
        tag = data[pos]
        pos += 1
        if tag == 1:
            length = struct.unpack(">H", data[pos:pos + 2])[0]
            pos += 2
            val = data[pos:pos + length].decode("utf-8", errors="replace")
            pos += length
            cp[i] = ("utf8", val)
        elif tag in (3, 4):
            pos += 4
            cp[i] = ("num4", None)
        elif tag in (5, 6):
            pos += 8
            cp[i] = ("num8", None)
            i += 1
        elif tag in (7, 8, 16, 19, 20):
            idx = struct.unpack(">H", data[pos:pos + 2])[0]
            pos += 2
            cp[i] = (tag, idx)
        elif tag in (9, 10, 11, 12, 17, 18):
            a, b = struct.unpack(">HH", data[pos:pos + 4])
            pos += 4
            cp[i] = (tag, (a, b))
        elif tag == 15:
            kind = data[pos]
            ref = struct.unpack(">H", data[pos + 1:pos + 3])[0]
            pos += 3
            cp[i] = (tag, (kind, ref))
        else:
            break
        i += 1

    has_mixin_annotation = False
    method_type_leaks = []
    for _, v in cp.items():
        if v[0] == "utf8" and "Lorg/spongepowered/asm/mixin/Mixin;" in v[1]:
            has_mixin_annotation = True
        elif v[0] == 16:
            utf = cp.get(v[1])
            if utf and utf[0] == "utf8" and "dev/tachyoncore/mc/mixin/" in utf[1]:
                method_type_leaks.append(utf[1])
    return major, has_mixin_annotation, method_type_leaks


def check_pe_static_crt(dll_bytes: bytes) -> bool:
    if not dll_bytes.startswith(b"MZ"):
        return False
    low = dll_bytes.lower()
    for bad in (b"vcruntime140", b"msvcp140", b"ucrtbase.dll", b"api-ms-win-crt-"):
        if bad in low:
            return False
    return True


def check_elf_zero_glibc(so_bytes: bytes) -> bool:
    if not so_bytes.startswith(b"\x7fELF"):
        return False
    low = so_bytes.lower()
    for bad in (b"libc.so.6", b"glibc_"):
        if bad in low:
            return False
    return True


def extract_mc_range_and_license(zf: zipfile.ZipFile) -> tuple[str, str]:
    names = set(zf.namelist())
    if "fabric.mod.json" in names:
        meta = json.loads(zf.read("fabric.mod.json").decode("utf-8"))
        mc = meta.get("depends", {}).get("minecraft", "")
        mc_str = mc if isinstance(mc, str) else " ".join(mc)
        lic = meta.get("license", "")
        lic_str = lic if isinstance(lic, str) else " ".join(lic)
        return mc_str, lic_str
    for toml_name in ("META-INF/neoforge.mods.toml", "META-INF/mods.toml"):
        if toml_name in names:
            txt = zf.read(toml_name).decode("utf-8", errors="replace")
            m_mc = re.search(r'modId\s*=\s*"minecraft".*?versionRange\s*=\s*"([^"]+)"', txt, re.S)
            m_lic = re.search(r'^\s*license\s*=\s*"([^"]+)"', txt, re.M)
            return (f'versionRange="{m_mc.group(1)}"' if m_mc else ""), (m_lic.group(1) if m_lic else "")
    return "", ""


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def audit_jar(jar_path: pathlib.Path, expected_dll_sha: str | None, expected_so_sha: str | None) -> dict:
    raw = jar_path.read_bytes()
    sha = sha256_bytes(raw)
    if "mc1.20.1" in jar_path.name:
        max_allowed = 61
    elif "mc26." in jar_path.name:
        max_allowed = 69
    else:
        max_allowed = 65
    class_count = 0
    max_major = 0
    non_mixin_in_pkg = []
    bl35_leaks = []
    win_bytes = 0
    win_static = False
    win_sha = ""
    lin_bytes = 0
    lin_zero_glibc = False
    lin_sha = ""
    mixin_cfg = {}

    with zipfile.ZipFile(jar_path, "r") as zf:
        mc_range, mod_license = extract_mc_range_and_license(zf)
        if "tachyoncore.mixins.json" in zf.namelist():
            mixin_cfg = json.loads(zf.read("tachyoncore.mixins.json").decode("utf-8"))
        declared_mixins = set(
            mixin_cfg.get("mixins", [])
            + mixin_cfg.get("server", [])
            + mixin_cfg.get("client", [])
        )
        mixin_pkg = mixin_cfg.get("package", "dev.tachyoncore.mc.mixin").replace(".", "/") + "/"
        mixin_plugin = mixin_cfg.get("plugin", "")
        forbidden = sorted(declared_mixins & FORBIDDEN_MIXINS)

        for info in zf.infolist():
            name = info.filename
            if name.endswith(".class"):
                class_count += 1
                cdata = zf.read(name)
                major, has_mixin_ann, leaks = parse_class_info(cdata)
                if major > max_major:
                    max_major = major
                for leak in leaks:
                    bl35_leaks.append(f"{name}:{leak}")
                if name.startswith(mixin_pkg):
                    rel = name[len(mixin_pkg):-6].replace("/", ".")
                    if "$" in rel or rel not in declared_mixins or not has_mixin_ann:
                        non_mixin_in_pkg.append(rel)
            elif name == "natives/windows-x86_64/tachyon_native.dll":
                b = zf.read(name)
                win_bytes = len(b)
                win_static = check_pe_static_crt(b)
                win_sha = sha256_bytes(b)
            elif name == "natives/linux-x86_64/libtachyon_native.so":
                b = zf.read(name)
                lin_bytes = len(b)
                lin_zero_glibc = check_elf_zero_glibc(b)
                lin_sha = sha256_bytes(b)

    native_match = (
        (expected_dll_sha is None or win_sha == expected_dll_sha)
        and (expected_so_sha is None or lin_sha == expected_so_sha)
    )
    passed = (
        class_count > 0
        and max_major <= max_allowed
        and len(declared_mixins) > 0
        and mixin_plugin == "dev.tachyoncore.mc.TachyonMixinPlugin"
        and len(non_mixin_in_pkg) == 0
        and len(bl35_leaks) == 0
        and len(forbidden) == 0
        and bool(mc_range)
        and mod_license == "All Rights Reserved"
        and win_bytes > 0
        and win_static
        and lin_bytes > 0
        and lin_zero_glibc
        and native_match
    )
    return {
        "jar": jar_path.name,
        "bytes": len(raw),
        "sha256": sha,
        "classCount": class_count,
        "maxClassMajor": max_major,
        "maxAllowedMajor": max_allowed,
        "mixinCount": len(declared_mixins),
        "mixinPlugin": mixin_plugin,
        "nonMixinClassesInMixinPackage": sorted(non_mixin_in_pkg),
        "bl35MethodTypeMixinLeaks": sorted(bl35_leaks),
        "forbiddenMixins": forbidden,
        "minecraftRange": mc_range,
        "license": mod_license,
        "win64DllBytes": win_bytes,
        "win64StaticCrt": win_static,
        "win64DllSha256": win_sha,
        "linux64SoBytes": lin_bytes,
        "linux64ZeroGlibc": lin_zero_glibc,
        "linux64SoSha256": lin_sha,
        "embeddedNativesMatchCiBuild": native_match,
        "passed": passed,
    }


def main():
    out_dir = pathlib.Path(sys.argv[1]) if len(sys.argv) > 1 else pathlib.Path("ci-out")
    if not out_dir.is_dir():
        raise SystemExit(f"Output directory not found: {out_dir}")

    dll_file = out_dir / "tachyon_native.dll"
    so_file = out_dir / "libtachyon_native.so"
    expected_dll_sha = sha256_bytes(dll_file.read_bytes()) if dll_file.is_file() else None
    expected_so_sha = sha256_bytes(so_file.read_bytes()) if so_file.is_file() else None

    if dll_file.is_file() and not check_pe_static_crt(dll_file.read_bytes()):
        raise SystemExit("ERROR: tachyon_native.dll failed static-CRT verification!")
    if so_file.is_file() and not check_elf_zero_glibc(so_file.read_bytes()):
        raise SystemExit("ERROR: libtachyon_native.so failed zero-glibc ELF64 verification!")

    results = []
    missing = []
    for name in EXPECTED_JARS:
        jp = out_dir / name
        if not jp.is_file():
            missing.append(name)
        else:
            results.append(audit_jar(jp, expected_dll_sha, expected_so_sha))

    all_passed = not missing and len(results) == len(EXPECTED_JARS) and all(r["passed"] for r in results)

    checksum_lines = []
    for f in sorted(out_dir.iterdir()):
        if f.is_file() and f.suffix in (".jar", ".dll", ".so"):
            checksum_lines.append(f"{sha256_bytes(f.read_bytes())}  {f.name}")
    (out_dir / "SHA256SUMS.txt").write_text("\n".join(checksum_lines) + "\n", encoding="utf-8")

    summary = {
        "allPassed": all_passed,
        "missingJars": missing,
        "jarCount": len(results),
        "win64DllSha256": expected_dll_sha,
        "linux64SoSha256": expected_so_sha,
        "jars": results,
    }
    print(json.dumps(summary, indent=2))
    if not all_passed:
        raise SystemExit(1)


if __name__ == "__main__":
    main()
