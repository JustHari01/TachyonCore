# TachyonCore v3.0.0 ("Horizon Omni-Engine") — Full-Stack Server & Client FPS Engine for Minecraft 1.20.1, 1.21.1, 1.21.11 & 26.4.1

**TachyonCore v3.0.0** (`modid: tachyoncore`) là bộ máy tối ưu **1-JAR độc lập (Server + Client FPS)** hỗ trợ 4 thế hệ Minecraft trên **8 bản JAR phát hành chính thức**:
- **MC `1.20.1`** — Fabric & Forge (Java 17, bytecode `major=61`)
- **MC `1.21.1`** — Fabric, Forge & NeoForge (Java 21, bytecode `major=65`)
- **MC `1.21.11`** — Fabric (Java 21, bytecode `major=65`)
- **MC `26.4.1`** — Fabric & NeoForge (Java 25 LTS Unobfuscated + **Project Panama `Linker.Option.critical(true)`** Zero-Copy FFI, bytecode `major=69`)

Mod vẫn giữ nguyên chế độ **Server-Side Optional** (Client Vanilla vẫn vào server cài TachyonCore bình thường; khi cài thêm trên Client, các mixin FPS nằm hoàn toàn trong mảng `"client"` của `tachyoncore.mixins.json` sẽ tự động kích hoạt tăng FPS mà không rò rỉ lớp client lên Dedicated Server).

---

## 1. Danh Sách 8 Bản JAR Phát Hành v3.0.0 (`dist/`)

Mọi file JAR đều nhúng sẵn cả 2 thư viện Rust gốc không phụ thuộc ngoài (`natives/windows-x86_64/tachyon_native.dll` `259,072 B` static-CRT `sha256=ac5d78981136...` và `natives/linux-x86_64/libtachyon_native.so` `54,544 B` freestanding zero-glibc ELF64 `sha256=7702a540233c...`), vượt qua `9/9` Rust unit tests, `84/84` JUnit 5 tests, `28/28` `bench/correctness/check.py`, và `8/8` kiểm toán bytecode [`scripts/verify_release_jars.py`](scripts/verify_release_jars.py) (`0` non-mixin classes in mixin package, `0` `BL-35` leaks, `All Rights Reserved`).

| File JAR | Minecraft | Loader | Bytecode | Mixins | Exact SHA-256 |
| :--- | :--- | :--- | :---: | :---: | :--- |
| `tachyoncore-3.0.0-mc1.20.1-fabric.jar` | `>=1.20.1 <1.20.2` | Fabric | Java 17 (`61`) | `115` | `4e9962c04fa9c376d6c5caaab4496995f360af8aaaf3770bf5a42518c85d0601` |
| `tachyoncore-3.0.0-mc1.20.1-forge.jar` | `[1.20.1,1.20.2)` | Forge | Java 17 (`61`) | `115` | `dfd4145e8fe881291e054b2b73e989ba6fec5a878559cb416f3ede015a8f2cd0` |
| `tachyoncore-3.0.0-mc1.21.1-fabric.jar` | `>=1.21.1 <1.21.2` | Fabric | Java 21 (`65`) | `126` | `fc61fc2f185c72004a93267087222aecfc090553d5898a6a7b9a73d32f6c75ff` |
| `tachyoncore-3.0.0-mc1.21.1-forge.jar` | `[1.21.1,1.21.2)` | Forge | Java 21 (`65`) | `126` | `bbb8b472c32533e1206c93247cbff7ed8d3b31c2d21830a67fd3d5d2bc5d376e` |
| `tachyoncore-3.0.0-mc1.21.1-neoforge.jar` | `[1.21.1,1.21.2)` | NeoForge | Java 21 (`65`) | `126` | `32e40ce3d2dbf46dd7b7c06288dad20b27bf15fef40d104d938dff6f46eb4206` |
| `tachyoncore-3.0.0-mc1.21.11-fabric.jar` | `>=1.21.11 <1.21.12` | Fabric | Java 21 (`65`) | `116` | `661cd41435c2f421a1d3fda94df20b2f1ca86965e15f1f48ee53822a083d60d5` |
| `tachyoncore-3.0.0-mc26.4.1-fabric.jar` | `>=26.4 <=26.4.1` | Fabric | **Java 25 (`69`)** | `102` | `633104dde1c229d6103fd70ec0e926025485191e385964b216f3c6c12d9fd8b3` |
| `tachyoncore-3.0.0-mc26.4.1-neoforge.jar` | `[26.4,26.5)` | NeoForge | **Java 25 (`69`)** | `102` | `a2be17dae282ffa115038056eb9fba44bc58a975566b9e69a855840b3d861d95` |

---

## 2. Công Nghệ Cốt Lõi Mới Trên v3.0.0

1. **Client FPS & Native Rust Culling Engine (Pillars 13–15)**:
   - 8-wide AVX2 Frustum Culling (`client_fps.rs`), Lock-Free 1-bit/block 3D Amanatides-Woo Voxel DDA Occlusion Culling (`SectionOpacityBitCache`) với 3-frame hysteresis grace (tránh nhấp nháy), 8-wide AVX2 Frustum + Sub-Pixel Particle Culling, 6-bit Full-Opaque Face Culling (tự nhường Sodium/Embeddium/MoreCulling), và `FramePacingGovernor`.
   - Miễn trừ tự động cho Boss (EnderDragon, Wither), Player, Beacon, Portal/Gateway, Piston, Create Contraptions, Valkyrien Skies 2, Immersive Portals, và Iris/Oculus Shadow Pass.
2. **Java 25 Project Panama `Linker.Option.critical(true)` (`PanamaCriticalBridge` trên MC `26.4.1`)**:
   - Không dùng JVMCI hay Nalim (không chết trên Java 27 `JDK-8382582`). Đo thực tế trên `i9-14900K`: bare downcall **`3.97 ns`**, 1-AABB crossing **`64.18 ns`** vs **`177.44 ns`** JNI (**`2.76×` nhanh hơn**), 8-AABB AVX2 crossing **`73.74 ns`** vs **`192.81 ns`** JNI (**`2.61×` nhanh hơn**), 64-byte hash **`10.22 ns`** vs **`17.66 ns`** Pure Java.
3. **Đóng Lỗ Hổng Vi Mô Server & Ma Trận Tương Thích 26 Mod (`CompanionModMatrix`)**:
   - `O(1)` Degenerate Single-Cluster Bypass trong `TachyonParallelEntityRunner`: triệt tiêu chi phí chia cụm khi toàn bộ thực thể tập trung vào 1 đảo duy nhất (đóng hoàn toàn khoảng cách `VillagerHall 128` trước `Solo Lithium`).
   - Adaptive Tick-Deadline Tail-Latency Pacer trong `PlayerChunkSenderMixin`.
   - Thêm 7 probe mod mới: `Adrenaline` (`0` crash `@Redirect ChunkSerializer.write`), `EntityCulling`, `MoreCulling`, `ImmediatelyFast`, `AsyncParticles`, `AcceleratedRendering`, và `Iris/Oculus`.

---

## 3. Tóm Tắt Thực Nghiệm v3.0.0 (100% Số Liệu Thực Trên `i9-14900K` + `GTX 1050 Ti`)

Mọi biên lai gốc đều lưu trong [`reports/`](reports). Xem phân tích đầy đủ tại [`BENCHMARKS_AND_PROOF.md`](BENCHMARKS_AND_PROOF.md).

### A. Live Client FPS trên Vulkan 1.3.280 (`NVIDIA GeForce GTX 1050 Ti`, `1280x720`, VSync OFF, MC `26.4.1` Fabric)
Nguồn: [`reports/v3-client-fps-gtx1050ti-i9-14900k.json`](reports/v3-client-fps-gtx1050ti-i9-14900k.json) — Cảnh pháo đài bị tường đá che khuất (`600` Villager + `1,024` Chest + luồng hạt liên tục, `500` khung hình sau warmup):

| Cấu hình Client (MC `26.4.1` Vulkan, GTX 1050 Ti) | Avg FPS | Avg Frame | P99 Frame | 1% Low FPS | Telemetry Culling (500 khung) |
| :--- | :---: | :---: | :---: | :---: | :--- |
| `Pure Vanilla 26.4.1` | `169.79 FPS` | `5.890 ms` | `9.485 ms` | `100.76 FPS` | `0` culled |
| `Sodium 0.9.4` (đơn lẻ) | `195.31 FPS` | `5.120 ms` | `8.462 ms` | `114.77 FPS` | `0` culled |
| **`TachyonCore 3.0.0 Standalone` (1 JAR, không Sodium)** | **`585.74 FPS` (`3.45×` Vanilla)** | **`1.707 ms`** | `8.653 ms` | `63.74 FPS` | `308,881/308,881` ent (`100%`), `510,976/510,976` BE (`100%`), `1.35M/2.00M` hạt (`67.8%`) |
| **`Sodium 0.9.4 + TachyonCore 3.0.0`** | **`612.29 FPS` (`3.61×` Vanilla)** | **`1.633 ms`** | **`8.412 ms` (#1)** | `69.35 FPS` | `308,881/308,881` ent (`100%`), `510,976/510,976` BE (`100%`), `1.35M/1.99M` hạt (`67.7%`) |
| `Sodium 0.9.4 + EntityCulling 1.12.3` | `742.22 FPS` | `1.347 ms` | `8.735 ms` | `105.93 FPS` | Culling bất đồng bộ chuyên biệt (không có engine server) |

*(Ghi nhận trung thực: Trong cảnh pháo đài che khuất 100%, `Sodium + EntityCulling` đạt `742.22 FPS` / `105.93` 1% Low nhờ luồng raytrace nền; khi cài chung `Sodium + EntityCulling + TachyonCore`, `CompanionModMatrix` tự nhường entity occlusion cho `EntityCulling` và giữ lại particle culling + toàn bộ động cơ server/singleplayer của TachyonCore.)*

### B. MC `26.4.1` Fabric Server Head-to-Head (Java 25.0.1, `Corrupted=0`, `LogChunkErr=0`)
Nguồn: [`reports/v3-mc26.4.1-java25-head-to-head.json`](reports/v3-mc26.4.1-java25-head-to-head.json):

| Cấu hình (`MC 26.4.1` Fabric, Java 25) | Burst 64 CPS | Stream 32 (1k Mob) | Avg MSPT | P95 / P99 MSPT | Corrupted |
| :--- | :---: | :---: | :---: | :---: | :---: |
| `Pure Vanilla 26.4.1` | `78.96` | `58.09` | `10.198 ms` | `11.678` / `38.173 ms` | `0` |
| `Oxidizium 1.4.0-panama + Lithium 0.27.1` | `50.84` | `42.39` | `12.830 ms` | `14.930` / `20.375 ms` | `0` |
| `C2ME 0.4.2 + ScalableLux 0.3.0 + Lithium 0.27.1 + FerriteCore 9.0.0` | `97.13` | `72.46` | `7.860 ms` | `12.336` / `13.254 ms` | `0` |
| `Moonrise 1.4.0 + Lithium 0.27.1 + FerriteCore 9.0.0` | `95.57` | `70.42` | `6.856 ms` | `9.147` / `9.340 ms` | `0` |
| **`TachyonCore 3.0.0 Standalone` (1 JAR)** | **`95.38`** | **`79.44` (#1)** | **`6.075 ms`** | `9.101` / `10.744 ms` | **`0`** |
| **`TachyonCore 3.0.0 + Lithium 0.27.1`** | `84.63` | `70.68` | **`5.876 ms` (#1)** | **`7.154` / `8.346 ms` (#1)** | **`0`** |

### C. NeoForge `1.21.1` Đối Thủ Mới Nhất, Tương Thích Adrenaline & `VillagerHall 128`
Nguồn: [`reports/v3-neoforge-1.21.1-latest-contenders.json`](reports/v3-neoforge-1.21.1-latest-contenders.json) (`Corrupted=0`, `LogChunkErr=0`):

- **`VillagerHall 128` Single-Cluster Bypass**: `TachyonCore 3.0.0 + Lithium 0.15.4` đạt **`2.43 ms/tick` (`410 TPS`)** so với `Solo Lithium 0.15.4` **`2.61 ms/tick` (`382 TPS`)** — nhanh hơn **`-6.9%`**, khép lại hoàn toàn khoảng cách vi mô cũ.
- **Tương thích `Adrenaline 0.1.4.3`**: `TachyonCore 3.0.0 + Adrenaline 0.1.4.3` khởi động và sinh chunk an toàn với **`0` crash `@Redirect ChunkSerializer.write`** và **`0` corrupted sections**. `Adrenaline` đơn lẻ đạt `62.65 CPS` Burst nhưng làm chậm tick entity xuống `11.516 ms` (chậm hơn Vanilla `9.447 ms` tới `21.9%`).
- **`TachyonCore 3.0.0 Standalone` (1 JAR)**: **`50.27 CPS` Burst** (**`+24.8%`** so với bộ 6 mod mới nhất `C2ME 0.4.0-alpha.0.124 + ScalableLux 0.3.0-alpha.0.8 + Lithium 0.15.4 + ModernFix 5.29.2 + Noisium 2.3.0 + FerriteCore 7.0.3` ở `40.27 CPS`, và **`+79.4%`** so với `C2ME + c2me-ocl GPU OpenCL` trên GTX 1050 Ti ở `28.02 CPS` trên JDK 25), với Avg MSPT **`6.873 ms`** (`+Lithium`: **`6.531 ms` #1 tổng thể**).

---

## 4. Lệnh In-Game & Tài Liệu Chi Tiết

- **Lệnh quản trị (`OP level 2`)**: `/tachyon status`, `/tachyon cps [verify]`, `/tachyon diag`, `/tachyon verify-world`, `/tachyon benchmark`, `/tachyon mode <ultra|balanced|vanilla_strict>`, `/tachyon gc-trim`.
- **Tài liệu kỹ thuật**: [`BUILDING.md`](BUILDING.md) · [`BENCHMARKS_AND_PROOF.md`](BENCHMARKS_AND_PROOF.md) · [`DEEP_RESEARCH_ARCHITECTURE.md`](DEEP_RESEARCH_ARCHITECTURE.md) · [`CODE_REVIEW_AUDIT.md`](CODE_REVIEW_AUDIT.md) · [`BUG_LEDGER_AND_COUNTEREXAMPLES.md`](BUG_LEDGER_AND_COUNTEREXAMPLES.md).
