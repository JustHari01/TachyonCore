# TachyonCore v3.0.0 ("Horizon Omni-Engine") — Full Empirical Proof Dossier

Mọi con số và mã SHA-256 trong tài liệu này được trích xuất nguyên văn từ các tệp JSON kết quả chạy thực tế trong [`reports/`](reports). Các điểm mạnh và điểm hạn chế đều được ghi nhận đầy đủ, không cắt xén hay suy diễn.

---

## 1. Phần Cứng Kiểm Thử & 8 Bản JAR Khóa v3.0.0 (`dist/SHA256SUMS.txt`)

- **Máy chủ đo thực tế**: Windows 11 x86_64 · **Intel Core i9-14900K (24C/32T)** · **64 GB RAM** · **NVIDIA GeForce GTX 1050 Ti (4 GB VRAM, Vulkan 1.3.280 NVIDIA 560.94 & OpenCL 3.0 CUDA 12.6.65)**
- **JVM**: Temurin **OpenJDK 21.0.9+10** (cho MC `1.20.1`, `1.21.1`, `1.21.11`) và Temurin **OpenJDK 25.0.1 LTS** (cho MC `26.4.1` Unobfuscated + Project Panama Critical)
- **Dual-OS Rust Native v3.0.0 (`0` crate ngoài, `9/9` `cargo test` PASS)**:
  - `natives/windows-x86_64/tachyon_native.dll` — `259,072 B`, PE64 `+crt-static` (`win64StaticCrt=true`), `sha256=ac5d78981136ace8e8e05584631af0f5c3a0afbf9577fe081f0784d991b96cb8`
  - `natives/linux-x86_64/libtachyon_native.so` — `54,544 B`, `#![no_std]` zero-glibc ELF64 (`linux64ZeroGlibc=true`), `sha256=7702a540233c707f3cad79462f006494f8fed6fe69ec0ff74fee380a479493dc`
- **Kiểm định mã nguồn & bytecode**: `28/28` `bench/correctness/check.py`, `84/84` JUnit 5 tests (`core`), `8/8` `scripts/verify_release_jars.py` (`allPassed=true`, `0` non-mixin classes in mixin package, `0` `BL-35` leaks, `All Rights Reserved`).

| Artifact (`dist/`) | Max Bytecode | Mixins | Exact SHA-256 |
| :--- | :---: | :---: | :--- |
| `tachyoncore-3.0.0-mc1.20.1-fabric.jar` | `61` (Java 17) | `115` | `4e9962c04fa9c376d6c5caaab4496995f360af8aaaf3770bf5a42518c85d0601` |
| `tachyoncore-3.0.0-mc1.20.1-forge.jar` | `61` (Java 17) | `115` | `dfd4145e8fe881291e054b2b73e989ba6fec5a878559cb416f3ede015a8f2cd0` |
| `tachyoncore-3.0.0-mc1.21.1-fabric.jar` | `65` (Java 21) | `126` | `fc61fc2f185c72004a93267087222aecfc090553d5898a6a7b9a73d32f6c75ff` |
| `tachyoncore-3.0.0-mc1.21.1-forge.jar` | `65` (Java 21) | `126` | `bbb8b472c32533e1206c93247cbff7ed8d3b31c2d21830a67fd3d5d2bc5d376e` |
| `tachyoncore-3.0.0-mc1.21.1-neoforge.jar` | `65` (Java 21) | `126` | `32e40ce3d2dbf46dd7b7c06288dad20b27bf15fef40d104d938dff6f46eb4206` |
| `tachyoncore-3.0.0-mc1.21.11-fabric.jar` | `65` (Java 21) | `116` | `661cd41435c2f421a1d3fda94df20b2f1ca86965e15f1f48ee53822a083d60d5` |
| `tachyoncore-3.0.0-mc26.4.1-fabric.jar` | `69` (Java 25) | `102` | `633104dde1c229d6103fd70ec0e926025485191e385964b216f3c6c12d9fd8b3` |
| `tachyoncore-3.0.0-mc26.4.1-neoforge.jar` | `69` (Java 25) | `102` | `a2be17dae282ffa115038056eb9fba44bc58a975566b9e69a855840b3d861d95` |

---

## 2. Suite C — Live Client FPS & Native Rust Culling trên Vulkan (`NVIDIA GeForce GTX 1050 Ti`)

Nguồn: [`reports/v3-client-fps-gtx1050ti-i9-14900k.json`](reports/v3-client-fps-gtx1050ti-i9-14900k.json) · MC `26.4.1` Fabric (Java 25.0.1) · `1280x720`, `enableVsync=false`, `maxFps=260`, `renderDistance=12`, Vulkan `1.3.280 NVIDIA 560.94`.
Cảnh đo tái lập: Pháo đài tường đá dày 3 block che khuất `600` Villager + `1,024` Chest BlockEntities + luồng sinh `64` hạt / `4` khung hình đồng nhất trên cả 5 cấu hình, đo `500` khung liên tiếp sau warmup.

| Cấu hình Client | Avg FPS | 1% Low FPS | Avg Frame (ms) | P50 / P95 / P99 (ms) | Max Frame (ms) | Telemetry Culling (500 khung) |
| :--- | :---: | :---: | :---: | :---: | :---: | :--- |
| `pure_vanilla_26.4.1` | `169.79` | `100.76` | `5.890` | `5.483` / `8.741` / `9.485` | `10.662` | `not_loaded` |
| `sodium_0.9.4_26.4.1` | `195.31` | `114.77` | `5.120` | `4.819` / `7.945` / `8.462` | `9.403` | `not_loaded` |
| **`tachyoncore_3.0.0_standalone_26.4.1`** | **`585.74`** | `63.74` | **`1.707`** | `1.411` / `2.115` / `8.653` | `41.662` | `ent=308,881/308,881` (`100%`), `be=510,976/510,976` (`100%`), `part=1,352,917/1,995,341` (`67.8%`) |
| **`sodium_0.9.4_plus_tachyoncore_3.0.0`** | **`612.29`** | `69.35` | **`1.633`** | `1.361` / `1.976` / **`8.412` (#1)** | `36.688` | `ent=308,881/308,881` (`100%`), `be=510,976/510,976` (`100%`), `part=1,345,289/1,987,262` (`67.7%`) |
| `sodium_0.9.4_plus_entityculling_1.12.3` | **`742.22`** | `105.93` | `1.347` | `1.084` / `1.554` / `8.735` | `11.427` | Culling bất đồng bộ trên luồng nền (không tối ưu server/tick) |

- **Tác động thực tế**: `TachyonCore 3.0.0 Standalone` tăng **`3.45×` FPS** so với Vanilla (`585.74` vs `169.79 FPS`) và **`3.00×` FPS** so với `Sodium` đơn lẻ (`195.31 FPS`). `Sodium + TachyonCore 3.0.0` đạt **`612.29 FPS`** (`3.61×` Vanilla, `3.14×` Solo Sodium) và dẫn đầu **P99 frame time (`8.412 ms`)**.
- **Ghi nhận trung thực**: `1% Low FPS` (`63.74` / `69.35`) chịu ảnh hưởng từ 1 khung hình spike `36–41 ms` (do quét incremental opacity cache trên render thread / G1GC pause) trong khi `P95` chỉ `1.976–2.115 ms`. Với người dùng cài sẵn `Sodium + EntityCulling`, `CompanionModMatrix` tự nhận diện `EntityCulling` và nhường phần occlusion entity/BE để giữ cả hai lợi thế cùng lúc.

---

## 3. Suite B — MC `26.4.1` (Java 25 LTS): Panama Critical vs JNI & Head-to-Head Server

Nguồn: [`reports/v3-mc26.4.1-java25-head-to-head.json`](reports/v3-mc26.4.1-java25-head-to-head.json) (khẳng định `observerOnly=true` cho mọi đối thủ, `Corrupted=0`, `LogChunkErr=0` trên 6/6 cấu hình).

### A. Microbenchmark Java 25 `Linker.Option.critical(true)` vs JNI trên `i9-14900K`

| Kernel / Phép đo (`Java 25.0.1`, AVX2+FMA+BMI2+SSE4.2) | JNI / Java | **Panama Critical** | Tốc độ / Tỉ lệ loại bỏ |
| :--- | :---: | :---: | :--- |
| Bare C-ABI downcall (`getSimdCaps`) | — | **`3.97 ns`** | Không cần JVMCI / Nalim |
| 1-AABB Frustum native boundary crossing | `177.44 ns` | **`64.18 ns`** | **`2.76×` nhanh hơn JNI** |
| 8-AABB single AVX2 vector crossing | `192.81 ns` | **`73.74 ns`** | **`2.61×` nhanh hơn JNI** |
| 64-byte `fastHash64` (Pure Java vs Rust Panama) | `17.66 ns` | **`10.22 ns`** | **`1.73×` nhanh hơn Pure Java** |
| Full Fortress Cull (`600` Ent + `1,024` BE + `4,096` Part) | `467.87 µs` | **`469.20 µs` (`0.469 ms`)** | `86.58%` AABB DDA culled · `70.90%` hạt culled |

### B. Live Fabric `26.4.1` Dedicated Server Head-to-Head (`seed=42424242`, `1,000` Live Entities)

| Cấu hình (`MC 26.4.1` Fabric, Java 25) | Burst 64 CPS | Stream 32 (1k Mob) | Avg MSPT | P50 / P95 / P99 MSPT | Corrupted |
| :--- | :---: | :---: | :---: | :---: | :---: |
| `pure_vanilla_26.4.1` | `78.96` | `58.09` | `10.198 ms` | `9.299` / `11.678` / `38.173 ms` | `0` |
| `oxidizium_panama_lithium_26.4.1` (`1.4.0-panama`) | `50.84` | `42.39` | `12.830 ms` | `12.487` / `14.930` / `20.375 ms` | `0` |
| `c2me_scalablelux_lithium_ferrite_26.4.1` (`4` JARs) | **`97.13`** | `72.46` | `7.860 ms` | `7.326` / `12.336` / `13.254 ms` | `0` |
| `moonrise_lithium_ferrite_26.4.1` (`4` JARs w/ FAPI) | `95.57` | `70.42` | `6.856 ms` | `6.572` / `9.147` / `9.340 ms` | `0` |
| **`tachyoncore_3.0.0_standalone_26.4.1`** (**`1` JAR**) | `95.38` | **`79.44` (#1)** | **`6.075 ms`** | `5.860` / `9.101` / `10.744 ms` | **`0`** |
| **`tachyoncore_3.0.0_plus_lithium_26.4.1`** (`2` JARs) | `84.63` | `70.68` | **`5.876 ms` (#1)** | **`5.710` / `7.154` / `8.346 ms` (#1)** | **`0`** |

- **`TachyonCore 3.0.0 Standalone` (1 JAR)** đứng **#1 Stream32 (`79.44 CPS`, `+9.6%` vs bộ 4 mod C2ME, `+12.8%` vs Moonrise)** và đánh bại mọi đối thủ về Avg MSPT (`6.075 ms` vs C2ME `7.860 ms` và Moonrise `6.856 ms`).
- **`TachyonCore 3.0.0 + Lithium 0.27.1`** đứng **#1 Avg (`5.876 ms`), #1 P50 (`5.710 ms`), #1 P95 (`7.154 ms`), #1 P99 (`8.346 ms`)**.
- **`Oxidizium 1.4.0-panama + Lithium`** tụt xuống dưới Vanilla (`50.84` vs `78.96 CPS`, `12.830` vs `10.198 ms`) cho thấy chi phí vượt ranh giới FFI không gộp lô sẽ làm giảm hiệu năng thay vì tăng.
- **Self-test trực tiếp MC `26.4.1`**: Cả [`reports/selftest-26.4.1-fabric.json`](reports/selftest-26.4.1-fabric.json) và [`reports/selftest-26.4.1-neoforge.json`](reports/selftest-26.4.1-neoforge.json) đều đạt `passed=true`, `0 / 655,360` block mismatch, `0 / 10,240` biome mismatch, `0 / 4,096` Voronoi mismatch, `0` section read/save errors, `corruptedSections=0`.

---

## 4. Suite A — NeoForge `1.21.1` Đối Thủ Mới Nhất, `c2me-ocl` GPU, Adrenaline & `VillagerHall 128`

Nguồn: [`reports/v3-neoforge-1.21.1-latest-contenders.json`](reports/v3-neoforge-1.21.1-latest-contenders.json) (`NeoForge 21.1.227`, `Corrupted=0`, `LogChunkErr=0` trên mọi lượt chạy thành công):

| Cấu hình (`NeoForge 1.21.1`) | Burst 64 CPS | Stream 32 (1k Mob) | Avg MSPT | P95 / P99 MSPT | Ghi chú thực tế |
| :--- | :---: | :---: | :---: | :---: | :--- |
| `pure_vanilla_1.21.1` | `15.87` | `13.56` | `9.447 ms` | `10.756` / `13.505 ms` | Mốc gốc Vanilla |
| `solo_lithium_0.15.4` | `17.38` | `14.64` | `8.448 ms` | `11.941` / `14.355 ms` | Không tăng tốc đa luồng chunk |
| `adrenaline_0.1.4.3_solo` | **`62.65`** | **`48.35`** | `11.516 ms` | `13.833` / `15.643 ms` | Tick chậm hơn Vanilla `21.9%` |
| `tachyoncore_3.0.0_plus_adrenaline_0.1.4.3` | `54.61` | `44.18` | `12.827 ms` | `16.561` / `27.364 ms` | **`0` crash `@Redirect`, `0` corrupt** |
| `c2me + scalablelux 0.3.0-alpha.0.8 + lithium + modernfix 5.29.2 + noisium + ferrite` (`6` JARs) | `40.27` | `31.33` | `9.843 ms` | `13.899` / `14.076 ms` | Chậm hơn Tachyon cả CPS lẫn MSPT |
| `c2me + c2me-ocl GPU + scalablelux + lithium` (JDK 21) | `CRASH` | `CRASH` | `CRASH` | — | Lỗi `class major 69` trên JDK 21 |
| `c2me + c2me-ocl GPU + scalablelux + lithium` (JDK 25, GTX 1050 Ti OpenCL 3.0) | `28.02` | `23.54` | `8.404 ms` | — | Chậm `-30.4%` so với CPU C2ME do PCIe DMA |
| `moonrise 0.1.0-beta.15 + lithium + ferrite` | `31.04` | `25.67` | `6.617 ms` | `8.644` / `9.361 ms` | Chậm `-38%` Burst CPS so với Tachyon |
| **`tachyoncore_3.0.0_standalone_1.21.1`** (**`1` JAR**) | **`50.27`** | `36.69` | `6.873 ms` | `10.532` / `12.401 ms` | **`+24.8%` Burst vs bộ 6 mod C2ME** |
| **`tachyoncore_3.0.0_plus_lithium_0.15.4`** (`2` JARs) | `47.00` | **`37.77`** | **`6.531 ms` (#1)** | `8.975` / `9.862 ms` | **`#1` Avg MSPT toàn bảng** |

### Xác Thực Đóng Lỗ Hổng Vi Mô `VillagerHall 128` (`O(1)` Single-Cluster Bypass, `/tick sprint 120t`)

| Cấu hình (`128` Villagers trong `1` cụm đơn `16x16`) | Sprint 1 (Warmup) | **Sprint 2 (Steady-State)** | So với Solo Lithium |
| :--- | :---: | :---: | :--- |
| `Solo Lithium 0.15.4` | `7.51 ms/tick` (`133 TPS`) | `2.61 ms/tick` (`382 TPS`) | Mốc đối chiếu |
| **`TachyonCore 3.0.0 + Lithium 0.15.4`** | `7.65 ms/tick` (`130 TPS`) | **`2.43 ms/tick` (`410 TPS`)** | **`-6.9%` nhanh hơn Solo Lithium (#1)** |
| `TachyonCore 3.0.0 Standalone` (1 JAR) | `7.35 ms/tick` (`136 TPS`) | `3.10 ms/tick` (`322 TPS`) | Độc lập 1 JAR không cần Lithium |

---

## 5. Biên Lai Lịch Sử v2.1.14 (`reports/`)

Các biên lai đấu trường Zero-Observer `Tier 2` (E1 `109.677` / `102.054 CPS`, E2 `43.28` / `43.49 ms`, E3 `RegionDedup=46`, Fabric `115.157 CPS`), `Tier 1 ABBA` (`100` players hotspot `4.896` / `5.311 ms`, Netty `29.6×`, Login `3.43×`, `24/24` invariants), và `6/6` Live Dedicated Server của v2.1.14 vẫn được lưu nguyên vẹn trong [`reports/`](reports) để đối chiếu hồi quy.
