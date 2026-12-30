# Building TachyonCore From Source (Modrinth Moderation & Audit Guide)

This repository contains **100% of the source code** for both the Java/Gradle Minecraft mod modules and the bundled Dual-OS Rust native acceleration libraries. **Zero pre-compiled `.dll`, `.so`, or `.jar` binaries are committed to Git.**

---

## 1. Native Code Inventory (`native-rust/`)

All native code is 100% first-party Rust with **zero external Cargo crates** (`native-rust/Cargo.toml` has an empty `[dependencies]` section):

- [`native-rust/Cargo.toml`](native-rust/Cargo.toml) & [`native-rust/Cargo.lock`](native-rust/Cargo.lock) — Crate manifest (`tachyon_native v2.0.0`, `crate-type = ["cdylib"]`, `0` external dependencies).
- [`native-rust/src/lib.rs`](native-rust/src/lib.rs) — Pure computational JNI SIMD kernels (unfused `0.0-ULP` AVX2 Perlin `ImprovedNoise`, AVX2 AABB broadphase sweep, BMI2 Morton 3D encoding, SSE4.2 CRC32C/FastHash64). Compiles as `#![no_std]` freestanding ELF64 (`0 DT_NEEDED`, `0 GLIBC_*`) on Linux x86_64.
- [`native-rust/src/gpu_qos.rs`](native-rust/src/gpu_qos.rs) — Windows-only (`#[cfg(target_os = "windows")]`) hardware helper containing:
  1. Win32 `SetThreadInformation(ThreadPowerThrottling)` EcoQoS tagging for background worker pools (prevents desktop multitasking lag on hybrid P/E-Core CPUs).
  2. Optional dynamic `OpenCL.dll` (`LoadLibraryA`) 3D Perlin field batch kernel (gracefully returns `false` when no OpenCL GPU is present).

Neither native library performs any network I/O, filesystem access, registry access, or process spawning.

---

## 2. Transparent Automated Build (GitHub Actions)

Every release artifact is compiled completely from clean source by [`.github/workflows/build.yml`](.github/workflows/build.yml) on GitHub-hosted `windows-latest` runners:

1. Verifies the Git checkout contains zero pre-existing `.dll`, `.so`, or `.jar` binary blobs.
2. Runs `cargo test --manifest-path native-rust/Cargo.toml` (`7/7` Rust unit tests).
3. Compiles `natives/windows-x86_64/tachyon_native.dll` (`+crt-static`, `x86_64-pc-windows-msvc`, zero `VCRUNTIME140.dll` dependency).
4. Compiles `natives/linux-x86_64/libtachyon_native.so` (`#![no_std]` freestanding zero-glibc ELF64 via `rust-lld`, `x86_64-unknown-linux-gnu`).
5. Runs `python bench/correctness/check.py` (`28/28` correctness assertions across `mc1.20.1`, `mc1.21.1`, `mc1.21.11`) and `gradle -p core --no-daemon test jar` (`80/80` JUnit 5 tests).
6. Compiles and remaps all 6 mod JARs (`mc1.20.1` Fabric/Forge, `mc1.21.1` Fabric/NeoForge/Forge, `mc1.21.11` Fabric).
7. Runs [`scripts/verify_release_jars.py`](scripts/verify_release_jars.py) confirming bytecode major versions (`61` for `1.20.1`, `65` for `1.21.1`/`1.21.11`), static-CRT PE64, zero-glibc ELF64, exact byte-for-byte match between the freshly compiled `.dll`/`.so` and the copies embedded inside all 6 JARs, and writes `SHA256SUMS.txt`.
8. Publishes all 6 JARs, both native libraries, and `SHA256SUMS.txt` in the **`TachyonCore-Release-JARs`** workflow artifact and job summary.

---

## 3. Manual Reproduction Commands

Prerequisites: **Rust stable** (`x86_64-pc-windows-msvc` + `x86_64-unknown-linux-gnu` targets), **Temurin OpenJDK 21**, **Gradle 9.9.4**, and **Python 3**.

```powershell
# 1. Test & build Windows x64 static-CRT DLL
cargo test --manifest-path native-rust/Cargo.toml
$env:RUSTFLAGS = "-C target-feature=+crt-static"
cargo build --release --manifest-path native-rust/Cargo.toml --target x86_64-pc-windows-msvc
Remove-Item Env:RUSTFLAGS
New-Item -ItemType Directory -Force core/src/main/resources/natives/windows-x86_64, core/src/main/resources/natives/linux-x86_64 | Out-Null
Copy-Item native-rust/target/x86_64-pc-windows-msvc/release/tachyon_native.dll core/src/main/resources/natives/windows-x86_64/tachyon_native.dll -Force

# 2. Build freestanding zero-glibc Linux x64 ELF64 .so
$sysroot = (rustc --print sysroot).Trim()
$rustLld = Join-Path $sysroot "lib\rustlib\x86_64-pc-windows-msvc\bin\rust-lld.exe"
rustc --crate-type cdylib --edition 2021 -C opt-level=3 -C lto=fat -C codegen-units=1 -C panic=abort -C relocation-model=pic -C strip=symbols --target x86_64-unknown-linux-gnu -C linker="$rustLld" -C linker-flavor=ld.lld -C link-arg=--no-undefined -C link-arg=-soname=libtachyon_native.so native-rust/src/lib.rs -o core/src/main/resources/natives/linux-x86_64/libtachyon_native.so

# 3. Verify core engine & correctness suite
python bench/correctness/check.py
gradle -p core --no-daemon test jar

# 4. Build all 6 remapped Minecraft mod JARs
gradle -p mc1.20.1 --no-daemon :fabric:remapJar :forge:remapJar
gradle -p mc1.21.1 --no-daemon :fabric:remapJar :neoforge:remapJar :forge:remapJar
gradle -p mc1.21.11 --no-daemon remapJar
```
