# Building TachyonCore From Source (Modrinth Moderation & Audit Guide)

This repository contains 100% of the source code for the Java/Gradle Minecraft mod modules (`1.20.1`, `1.21.1`, `1.21.11`, and `26.4.1`) and the bundled Dual-OS Rust native acceleration libraries. Zero pre-compiled `.dll`, `.so`, or `.jar` binaries are committed to Git.

---

## 1. Native Code Inventory (`native-rust/`)

All native code is first-party Rust with zero external Cargo crates (`native-rust/Cargo.toml` has an empty `[dependencies]` section):

- [`native-rust/Cargo.toml`](native-rust/Cargo.toml) & [`native-rust/Cargo.lock`](native-rust/Cargo.lock) — Crate manifest (`tachyon_native v3.0.0`, `crate-type = ["cdylib"]`, `0` external dependencies).
- [`native-rust/src/lib.rs`](native-rust/src/lib.rs) — Computational SIMD kernels exported over both JNI (`Java_dev_tachyoncore_*`) and raw C-ABI (`tachyon_c_*` for Java 25 Project Panama `Linker.Option.critical(true)`): unfused `0.0-ULP` AVX2 Perlin `ImprovedNoise`, AVX2 AABB broadphase sweep, BMI2 Morton 3D encoding, SSE4.2 CRC32C/FastHash64, plus the Client FPS culling entry points. Compiles as `#![no_std]` freestanding ELF64 (`0 DT_NEEDED`, `0 GLIBC_*`) on Linux x86_64.
- [`native-rust/src/client_fps.rs`](native-rust/src/client_fps.rs) — 100% `#![no_std]`, zero-allocation Client FPS culling kernels: 8-wide AVX2 frustum culling, 1-bit-per-block 3D Amanatides-Woo voxel DDA occlusion culling, and 8-wide AVX2 frustum/sub-pixel particle culling.
- [`native-rust/src/gpu_qos.rs`](native-rust/src/gpu_qos.rs) — Windows-only (`#[cfg(target_os = "windows")]`) hardware helper containing:
  1. Win32 `SetThreadInformation(ThreadPowerThrottling)` EcoQoS tagging for background worker pools on hybrid P/E-Core CPUs.
  2. Optional dynamic `OpenCL.dll` (`LoadLibraryA`) 3D Perlin field batch kernel (returns `false` cleanly when no OpenCL GPU is present).

Neither native library performs network I/O, filesystem access, registry access, or process spawning.

---

## 2. Transparent Automated Build (GitHub Actions)

Every release artifact is compiled from clean source by [`.github/workflows/build.yml`](.github/workflows/build.yml) on GitHub-hosted `windows-latest` runners:

1. Verifies the Git checkout contains zero pre-existing `.dll`, `.so`, or `.jar` binary blobs.
2. Runs `cargo test --manifest-path native-rust/Cargo.toml` (`9/9` Rust unit tests).
3. Compiles `natives/windows-x86_64/tachyon_native.dll` (`+crt-static`, `x86_64-pc-windows-msvc`, zero `VCRUNTIME140.dll` dependency).
4. Compiles `natives/linux-x86_64/libtachyon_native.so` (`#![no_std]` freestanding zero-glibc ELF64 via `rust-lld`, `x86_64-unknown-linux-gnu`).
5. Under Temurin OpenJDK 21, runs `python bench/correctness/check.py` (`28/28` correctness assertions across `mc1.20.1`, `mc1.21.1`, `mc1.21.11`) and `gradle -p core --no-daemon test jar` (`84/84` JUnit 5 tests).
6. Compiles and remaps MC `1.20.1` (Fabric & Forge, Java 17 bytecode `major=61`), MC `1.21.1` (Fabric, NeoForge & Forge, Java 21 bytecode `major=65`), and MC `1.21.11` (Fabric, Java 21 bytecode `major=65`).
7. Switches to Temurin OpenJDK 25 LTS and builds unobfuscated MC `26.4.1` (Fabric & NeoForge, Java 25 bytecode `major=69` with Project Panama `Linker.Option.critical(true)`).
8. Runs [`scripts/verify_release_jars.py`](scripts/verify_release_jars.py) confirming bytecode major versions (`61`/`65`/`69`), zero non-mixin classes in `dev.tachyoncore.mc.mixin`, zero `BL-35` leaks, static-CRT PE64, zero-glibc ELF64, exact SHA-256 parity between compiled natives and embedded copies across all 8 JARs, and writes `SHA256SUMS.txt`.
9. Publishes all 8 JARs, both native libraries, and `SHA256SUMS.txt` in the `TachyonCore-Release-JARs` workflow artifact and job summary.

---

## 3. Manual Reproduction Commands

Prerequisites: Rust stable (`x86_64-pc-windows-msvc` + `x86_64-unknown-linux-gnu` targets), Temurin OpenJDK 21, Temurin OpenJDK 25 LTS, Gradle 9.9.4, and Python 3.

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

# 3. Verify core engine & build MC 1.20.1 / 1.21.1 / 1.21.11 (JDK 21)
python bench/correctness/check.py
gradle -p core --no-daemon test jar
gradle -p mc1.20.1 --no-daemon :fabric:remapJar :forge:remapJar
gradle -p mc1.21.1 --no-daemon :fabric:remapJar :neoforge:remapJar :forge:remapJar
gradle -p mc1.21.11 --no-daemon remapJar

# 4. Build MC 26.4.1 Fabric & NeoForge (JDK 25 LTS)
$env:JAVA_HOME = "<path-to-temurin-jdk-25>"
$env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
gradle -p mc26.4.1 --no-daemon :fabric:jar :neoforge:jar
```
