# TachyonCore v2.1.14 ("Absolute Apex #1") — Pure Server-Side Optional Multi-Core, Dual-OS Rust SIMD, Hybrid OpenCL GPU & 0.0-ULP Zero-Corruption Server Engine

**TachyonCore v2.1.14** (`modid: tachyoncore`, packaged as `tachyoncore-2.0.0-mc*.jar`) là bộ máy lõi đa luồng **1-JAR độc lập (KHÔNG cần C2ME / ScalableLux / Noisium / Moonrise / VMP / Krypton / Fabric API / Architectury API)** và **100% Pure Server-Side Optional** (Client Vanilla kết nối trực tiếp vào máy chủ không cần cài mod; đồng thời hoạt động nguyên vẹn trên Singleplayer / LAN / Dedicated Server) cho **Minecraft `1.20.1` (Fabric/Forge, Java 17)**, **`1.21.1` (Fabric/NeoForge/Forge, Java 21)** và **`1.21.11` (Fabric, Java 21)**.

> **Undisputed `#1` & `#2` Sweep Trên Toàn Bộ Đấu Trường Khớp Mã SHA-256 (Cả Standalone 1-JAR Lẫn `+Lithium`), `0` Lỗi, `100%` Toàn Vẹn Thế Giới, `3/3` Hội Đồng Đối Kháng Đồng Thuận `APPROVE`**:
> Toàn bộ 6 file `.jar` đóng băng trong [`dist/`](dist) (`776.9 – 964.5 KB/file`, tổng `5,184,291 B` = `4.94 MiB`) nhúng sẵn **cả 2 thư viện Rust SIMD nhị phân gốc**: `natives/windows-x86_64/tachyon_native.dll` (`231,936 B`, PE64 `+crt-static`, **0 phụ thuộc `VCRUNTIME140.dll`**, unfused `0-ULP` AVX2, Win32 `ThreadPowerThrottling = 3` EcoQoS, dynamic OpenCL) và `natives/linux-x86_64/libtachyon_native.so` (`27,944 B`, Freestanding **Zero-Glibc** ELF64, `0 DT_NEEDED` / `0 GLIBC`), kèm Pure-Java Superword fallback cho macOS/ARM64. Toàn bộ tính năng Vanilla-exact bật mặc định out-of-the-box (`BL-50`), vượt qua **80/80** JUnit 5 (`20` suites), **28/28** bài kiểm định đúng đắn độc lập (`check.py`) trên cả 3 nhánh MC, **6/6** kiểm toán nhị phân (`dist-jars-audit.json`), **6/6** máy chủ Dedicated Server chạy thực tế (`live-6-servers-verification.json`, gồm Production Forge `1.21.1-52.1.14`), và **82 luật bất biến (`BL-01`–`BL-82`)**.

---

## 1. Danh Sách 6 Bản JAR Phát Hành Chính Thức Đóng Băng (`dist/`)

Nguồn kiểm toán nhị phân tự động: [`reports/dist-jars-audit.json`](reports/dist-jars-audit.json) (`auditedAt: 2026-12-30T14:12:45Z`, `allPassed: true`, `bl35MethodTypeMixinLeaks: []`, `nonMixinClassesInMixinPackage: []`, `forbiddenMixins: []`, tổng `5,184,291 B`):

| File JAR | Minecraft (Range chuẩn xác) | Loader | Kích thước | Bytecode | Mixins / Classes | Dual-OS Native & Exact SHA-256 |
| :--- | :--- | :--- | :---: | :---: | :---: | :--- |
| [`tachyoncore-2.0.0-mc1.21.1-neoforge.jar`](dist/tachyoncore-2.0.0-mc1.21.1-neoforge.jar) | `[1.21.1,1.21.2)` | **NeoForge** | `964,458 B` | Java 21 (`65`) | `120` / `353` | `f58c49ff6aef7c0f6fb3c47ff91255893f2abe59a8e37a47f8d4db362599c132` |
| [`tachyoncore-2.0.0-mc1.21.1-fabric.jar`](dist/tachyoncore-2.0.0-mc1.21.1-fabric.jar) | `>=1.21.1 <1.21.2` | **Fabric** | `928,246 B` | Java 21 (`65`) | `120` / `348` | `e2d497da1634d3709045bce5816b58a657e078cae96487e95c1380749c163619` |
| [`tachyoncore-2.0.0-mc1.21.1-forge.jar`](dist/tachyoncore-2.0.0-mc1.21.1-forge.jar) | `[1.21.1,1.21.2)` | **Forge** | `938,423 B` | Java 21 (`65`) | `120` / `348` | `9e4027dd42e317c2014e184b3d2b20494d3be7abf74dff40a2f9a2132396e020` |
| [`tachyoncore-2.0.0-mc1.20.1-forge.jar`](dist/tachyoncore-2.0.0-mc1.20.1-forge.jar) | `[1.20.1,1.20.2)` | **Forge** | `792,605 B` | **Java 17 (`61`)** | `109` / `299` | `8c375ed0bfc20fb5fbcf7737024fe67abef57f593ce609d8799058823c611a33` |
| [`tachyoncore-2.0.0-mc1.20.1-fabric.jar`](dist/tachyoncore-2.0.0-mc1.20.1-fabric.jar) | `>=1.20.1 <1.20.2` | **Fabric** | `783,642 B` | **Java 17 (`61`)** | `109` / `299` | `ce63e0ed63256f9e8f89cb6e7aa7e51676329b582bf773d0ec9c4bea8ca8ad6d` |
| [`tachyoncore-2.0.0-mc1.21.11-fabric.jar`](dist/tachyoncore-2.0.0-mc1.21.11-fabric.jar) | `>=1.21.11 <1.21.12` | **Fabric** | `776,917 B` | Java 21 (`65`) | `110` / `304` | `73065bbc57b0b42542d54ea9da41a02793161a05bf73694eb1b25a10e9299e0e` |

---

## 2. Đấu Trường Tier 2 Zero-Observer Ngoại Tuyến (100% Khớp Mã SHA-256 Đóng Băng, KHÔNG Nhúng Observer Vào Đối Thủ)

Mọi số liệu đo **100% từ ngoài JVM** bằng Minecraft native JMX MBean, Win32 Process CPU/RSS (đối xứng `win32ProcessHighQos = true` trên mọi máy chủ), 24 bot TCP thật (`minecraft-protocol@1.68.0`) và giải nén kiểm định ngoại tuyến từng chunk `.mca` (`bench/external_arena.py`, `observerInjectedInCompetitors = false`).

### A. NeoForge `1.21.1` E1 Cold 256-Chunk Worldgen — 7 Stacks, 2 Vòng ABBA ([`reports/tier2-e1-worldgen-neoforge-1.21.1.json`](reports/tier2-e1-worldgen-neoforge-1.21.1.json))

| Hạng | Cấu hình (`f58c49ff6aef`, Median 2 Vòng ABBA) | Cold 256 Wall (s) | Cold CPS | Peak RSS (MiB) | `.mca` Intact | Log Errors |
| :---: | :--- | :---: | :---: | :---: | :---: | :---: |
| **#1** | **`TachyonCore_Plus_Lithium`** (`2` mods) | **`2.3647 s`** | **`109.677 CPS`** *(peak `122.148`)* | `2,113.11` | **`256/256`** | **`0`** |
| **#2** | **`TachyonCore_Standalone_1JAR`** (**`1` JAR**) | **`2.5099 s`** | **`102.054 CPS`** *(peak `104.534`)* | `2,100.77` | **`256/256`** | **`0`** |
| #3 | `Ultimate_6Mod_Meta_Stack` (`6` mods) | `2.5185 s` | `101.689 CPS` | `2,070.94` | `256/256` | `2` / run |
| #4 | `C2ME_ScalableLux_Noisium_Lithium` (`4` mods) | `2.7180 s` | `94.189 CPS` | `2,135.73` | `256/256` | `2` / run |
| #5 | `Moonrise_Plus_Lithium` (`2` mods) | `3.2755 s` | `78.230 CPS` | `2,138.23` | `256/256` | `0` |
| #6 | `Lithium` (`1` mod) | `5.3717 s` | `47.659 CPS` | `2,118.28` | `256/256` | `0` |
| #7 | `Pure_Vanilla` (`0` mods) | `5.7569 s` | `44.473 CPS` | `2,017.43` | `256/256` | `0` |

- **1 JAR độc lập `TachyonCore_Standalone_1JAR` (`102.054 CPS`, `0` lỗi)** vượt cả bộ 6 mod `Ultimate_6Mod_Meta_Stack` (`101.689 CPS`, `2` lỗi), vượt `C2ME 4-Mod` **`+8.4%`**, vượt `Moonrise+Lithium` **`+30.5%`**, và gấp **`2.29×`** `Pure_Vanilla`.
- **`TachyonCore_Plus_Lithium` (`109.677 CPS`, `0` lỗi)** chiếm **#1 tuyệt đối** (`+7.9%` vs `Ultimate 6-Mod`, `+16.4%` vs `C2ME 4-Mod`, **`2.47×`** `Pure_Vanilla`).

### B. NeoForge `1.21.1` E2 Live 24-TCP-Bot + 600-Mob + 256-Hopper Arena — 7 Stacks Xen Kẽ × 3 Vòng ([`reports/tier2-e2-live-arena-neoforge-1.21.1.json`](reports/tier2-e2-live-arena-neoforge-1.21.1.json))

| Hạng | Cấu hình (`f58c49ff6aef`, Median 3 Vòng, `21/21` `allBotsReady=true`) | Avg MSPT | P50 MSPT | P95 / P99 MSPT | TPS | CPU (s) | Join Ready (ms) | Peak RSS (MiB) | Errors |
| :---: | :--- | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: |
| **#1** | **`TachyonCore_Plus_Lithium`** | **`43.2827 ms`** | `33.8789` | `107.59` / `124.94` | **`20.000`** | `73.11 s` | `2,396.71` | `2,190.48` | **`0`** |
| **#2** | **`TachyonCore_Standalone_1JAR`** | **`43.4859 ms`** | **`31.0016` (#1)** | `110.14` / `133.43` | **`20.000`** | `73.94 s` | **`2,015.00` (#1)** | `2,219.81` | **`0`** |
| #3 | `Moonrise_Plus_Lithium` | `46.0543 ms` | `33.8206` | `110.54` / `121.36` | `20.000` | `69.44 s` | `2,513.48` | `2,213.12` | `0` |
| #4 | `Lithium` | `46.2608 ms` | `35.0867` | `113.90` / `136.25` | `20.000` | `81.78 s` | `2,080.20` | `2,146.87` | `0` |
| #5 | `C2ME_ScalableLux_Noisium_Lithium` | `48.4327 ms` | `39.9187` | **`106.30` (#1)** / `121.46` | `20.000` | `75.16 s` | `2,515.26` | `2,297.53` | `2` / run |
| #6 | `Ultimate_6Mod_Meta_Stack` | `49.3675 ms` | `38.5023` | `107.81` / **`118.96` (#1)** | `20.000` | `74.64 s` | `2,434.14` | `2,346.95` | `2` / run |
| #7 | `Pure_Vanilla` | `53.6895 ms` | `39.6987` | `129.41` / `142.66` | `18.626` | `77.17 s` | `2,240.12` | `2,146.68` | `0` |

- Cả **`TachyonCore_Plus_Lithium` (`#1`, `43.2827 ms`)** lẫn **`TachyonCore_Standalone_1JAR` (`#2`, `43.4859 ms`, `#1` P50 `31.0016 ms`, `#1` 24-bot Join `2,015.00 ms`)** đều đánh bại `Moonrise+Lithium` (`-6.0%`/`-5.6%`), `Lithium` (`-6.4%`/`-6.0%`), **`C2ME 4-Mod` (`-10.6%`/`-10.2%`, `2` lỗi)**, **`Ultimate 6-Mod` (`-12.3%`/`-11.9%`, `2` lỗi)** và `Pure_Vanilla` (`-19.4%`/`-19.0%`), với CPU thấp hơn và RAM nhẹ hơn `78–156 MiB` so với bộ 4/6 mod. *(Ghi nhận trung thực: đuôi P95/P99 trong E2 nghiêng nhẹ về `C2ME 4-Mod` `106.30 ms` P95 và `Ultimate 6-Mod` `118.96 ms` P99.)*

### C. NeoForge `1.21.1` E3 Persistence & Fabric `1.21.1` E1 + E2

- **NeoForge `1.21.1` E3 ([`reports/tier2-e3-persistence-dedup-neoforge-1.21.1.json`](reports/tier2-e3-persistence-dedup-neoforge-1.21.1.json))**: Cả `Standalone` lẫn `+Lithium` đạt **`64/64` chunk nguyên vẹn** sau Save 1 và sau khi tắt/mở lại Save 2, **`RegionDedup = 46`** (`Pure_Vanilla = 0`), `0` lỗi.
- **Fabric `1.21.1` Zero-Observer E1 + E2 ([`reports/tier2-external-arena-fabric-1.21.1.json`](reports/tier2-external-arena-fabric-1.21.1.json), `e2d497da1634`)**:
  - **E1 Cold 256 Worldgen**: **`115.157 CPS`** (`2.2235 s`) vs `Pure_Vanilla_Fabric` `45.146 CPS` (`5.6715 s`) = **`2.55×`**, `256/256` `.mca` toàn vẹn, `0` lỗi.
  - **E2 Live 24-Bot + 600-Mob + 256-Hopper**: **`38.4352 ms`** Avg / **`27.5682 ms`** P50 / **`105.9144 ms`** P95 / **`120.4939 ms`** P99 / **`20.000 TPS`** (`66.91 s` CPU) vs `Pure_Vanilla_Fabric` `46.9171 ms` Avg / `35.0926` P50 / `115.0643` P95 / `128.7648` P99 / `19.799 TPS` (`73.37 s` CPU) — nhanh hơn **`-18.1%` Avg MSPT** & **`-21.4%` P50**. *(Ghi nhận trung thực: Vanilla Join Ready `1,917.01 ms` vs TachyonCore `2,086.40 ms`.)*

---

## 3. Chứng Thực Tier 1 ABBA — 100-Player MMO & 5 Hệ Con SMP (NeoForge `1.21.1`, `f58c49ff6aef`, `20/20` & `24/24` Invariants True)

Nguồn JSON gốc khớp 100% SHA-256 đóng băng: [`reports/tier1-neoforge-1.21.1-abba-lithium.json`](reports/tier1-neoforge-1.21.1-abba-lithium.json) (Session A, 2 vòng), [`reports/tier1-neoforge-1.21.1-abba-contenders.json`](reports/tier1-neoforge-1.21.1-abba-contenders.json) (Session B, 4 vòng = 24 lượt), và [`reports/tier1-neoforge-1.21.1-canary-interactions.json`](reports/tier1-neoforge-1.21.1-canary-interactions.json) (Session C, `24/24` bất biến nghiêm ngặt `true`):

| Hạng mục (Median ABBA, NeoForge `1.21.1`) | **`TachyonCore 2.1.14`** *(Batch A / B)* | **`Tachyon + Lithium`** *(Batch A / B)* | `Lithium` *(A)* | `Async 0.2.0` *(B)* | `ModernFix` *(B)* | `ServerCore` *(B)* | `FerriteCore` *(B)* |
| :--- | :---: | :---: | :---: | :---: | :---: | :---: | :---: |
| **100 Players + 320 Mobs Hotspot Avg MSPT** | **`5.369` / `5.311 ms`** | **`4.896` / `5.027 ms` (#1)** | `6.963 ms` | `5.483 ms` | `7.418 ms` | `7.691 ms` | `8.194 ms` |
| **Hotspot P50 / P99 MSPT** | `5.000/11.717` · `4.906/`**`10.657` (#1)** | **`4.348`/`11.555`** · **`4.592`/11.200** | `6.388/13.287` | `5.057/11.221` | `7.016/13.162` | `7.274/15.105` | `7.700/14.860` |
| **100 Đăng nhập đồng thời (`Login100`)** | **`1,190.5` / `1,189.8 ms` (#1)** | `1,195.6` / `1,310.4 ms` | `4,078.5 ms` | `5,221.1 ms` | `1,240.6 ms` | `4,076.1 ms` | `4,044.7 ms` |
| **Phát sóng `8,100` gói Chunk Hub** | `230.8` / `217.5 ms` | **`212.9` / `180.5 ms` (#1)** | `258.0 ms` | `250.4 ms` | `395.3 ms` | `265.9 ms` | `264.8 ms` |
| **Nén Netty `8,100` gói Chunk (Zlib)** | **`146.8` / `146.9 ms` (#1)** | `150.7` / `151.4 ms` | `4,349.7 ms` | `4,326.1 ms` | `4,426.3 ms` | `4,321.4 ms` | `4,311.0 ms` |
| **256 Hopper không che (`x80` ticks)** | **`10.85` / `11.89 ms` (#1)** | `18.84` / `19.89 ms` | `19.92 ms` | `17.74 ms` | `17.06 ms` | `15.86 ms` | `18.32 ms` |
| **16 Vụ nổ TNT (`8,418` block, hash khớp)** | **`17.63`** / `18.18 ms` | `17.84` / **`17.87 ms`** | `35.30 ms` | `41.43 ms` | `38.51 ms` | `41.33 ms` | `41.70 ms` |
| **128 Dân làng `1x1` (`x80` ticks)** | `201.9` / `206.7 ms` | `169.3` / **`161.4 ms`** | **`137.2 ms`** *(A)* | `254.7 ms` | `247.8 ms` | `246.2 ms` | `236.0 ms` |
| **600 Item/XP Storm (`x40` ticks)** | `56.28` / `58.22 ms` | **`48.40` / `44.18 ms` (#1)** | `51.56 ms` | `90.98 ms` | `73.13 ms` | `71.31 ms` | `74.30 ms` |
| **10,000 Tra cứu `RecipeManager` (hash khớp)** | **`6.69`** / `6.89 ms` | `6.78` / **`6.84 ms`** | `14.53 ms` | `10.67 ms` | `16.55 ms` | `10.89 ms` | `10.89 ms` |
| **Heap Alloc / Peak RSS (200 ticks)** | **`219–227 MiB` (#1)** · `2.30 GiB` | `256–265 MiB` · **`2.05–2.47 GiB`** | `657–661 MiB` · `3.21 GiB` | `612–661 MiB` · `3.21–3.32 GiB` | `722–757 MiB` | `751–753 MiB` | `755–760 MiB` |

- **Session B (4 vòng ABBA)**: **1-JAR `TachyonCore` độc lập thắng `12/12` chỉ số (`100%`)** trước cả `Async 0.2.0`, `ModernFix`, `ServerCore`, lẫn `FerriteCore` — kể cả **Hotspot Avg MSPT (`5.311` vs `Async` `5.483`)**, **P99 (`10.657` vs `11.221`)**, và giảm cấp phát bộ nhớ **hơn `3×`** (`219–225 MiB` vs `612–760 MiB`).
- **Session A**: **`TachyonCore + Lithium`** đạt **`4.896 mspt` (`-29.7%` vs `Lithium` `6.963 mspt`)**, `TachyonCore` 1-JAR đạt **`5.369 mspt` (`-22.9%` vs `Lithium`)**, Netty nhanh hơn **`29.63×`**, Login nhanh hơn **`3.43×`**, tiết kiệm **`~1 GiB` RSS**. *(Ghi nhận trung thực: riêng tiểu mục `VillagerHall 128x80` trong Batch A, `Lithium` đạt `137.18 ms` so với `+Lithium` `169.34 ms` và `Standalone` `201.92 ms`.)*
- **Session C (Dispatch Canary + Interactions, `24/24` invariants `true`)**: `TachyonCore` đạt **`5.190 mspt`** vs Vanilla **`7.965 mspt`** (**`-34.8%`**), `222.7 MiB` alloc vs `758.8 MiB` (**`-70.6%`**), khớp tuyệt đối `interactionTrace64`, `blastPositions`, `playerContactSequence64 = 0x70184B2109486FC8`, `playerVelocityQuantized64 = 0xAFAB926B0C851B44`, `corruptedSections = 0`.

---

## 4. Toàn Vẹn Thế Giới 100.000000% & 6/6 Live Dedicated Server (`reports/live-6-servers-verification.json`)

Toàn bộ **6/6** máy chủ Dedicated Server thực tế trên bản khóa cuối `v2.1.14` (gồm **Production Forge `1.21.1-52.1.14`** chạy trực tiếp `dist/tachyoncore-2.0.0-mc1.21.1-forge.jar`, đóng `LAB-008`) đều đạt **`passed = true`**, **`0` lỗi fatal/mixin**, **`0 / 655,360`** sai lệch block, **`0 / 10,240`** sai lệch 3D biome, **`0 / 4,096`** sai lệch Voronoi, **`38,926`** mẫu `0.0-ULP`, **`0 / 1,536`** section lỗi, `worldHashIdenticalAfterSave = true`, `regionUnchangedWritesSkipped = 64`, `nativeSimdActive = true`, `gpuOpenClActive = true`, và `circuitBreakerTrips = 0`:

| Máy chủ kiểm chứng (`6/6 PASSED`, Frozen `v2.1.14`) | Entity Pass (`Vanilla → Tachyon`) | Full-Tick MSPT (`Vanilla → Tachyon`) | Burst 64 CPS | Stream 32 (1k Mob) | Cold Disk Reload (`64/64`) | Exact-Seed Hash64 (`Vanilla == Tachyon`) |
| :--- | :---: | :---: | :---: | :---: | :---: | :---: |
| **MC `1.20.1` Fabric** (`ce63e0ed6325`) | `15.480 → 6.936 ms` (`2.23x`) | `20.483 → 11.131 ms` (`1.84x`) | `15.99 → 59.46` (`3.72x`) | `13.99 → 35.36` (`2.53x`) | `5,480.06 CPS` | `0xBD9840EC40BB3831` (**`0` diff**) |
| **MC `1.20.1` Forge** (`8c375ed0bfc2`) | `17.035 → 7.284 ms` (`2.34x`) | `21.584 → 13.087 ms` (`1.65x`) | `18.02 → 54.48` (`3.02x`) | `14.32 → 49.66` (`3.47x`) | `3,226.31 CPS` | `0x064B4AEF38511DBA` (**`0` diff**) |
| **MC `1.21.1` Fabric** (`e2d497da1634`) | `17.895 → 3.403 ms` (**`5.26x`**) | `21.337 → 5.100 ms` (**`4.18x`**) | `21.41 → 44.48` (`2.08x`) | `14.35 → 39.36` (`2.74x`) | `3,923.52 CPS` | `0xABC354B79DC588FA` (**`0` diff**) |
| **MC `1.21.1` NeoForge** (`f58c49ff6aef`) | `25.732 → 5.630 ms` (**`4.57x`**) | `29.394 → 7.716 ms` (**`3.81x`**) | `16.87 → 39.09` (`2.32x`) | `13.16 → 36.93` (`2.81x`) | `3,881.94 CPS` | `0x9B8B9BEF8CFE25BE` (**`0` diff**) |
| **MC `1.21.1` Forge `52.1.14` (Prod)** (`9e4027dd42e3`) | `26.002 → 4.517 ms` (**`5.76x`**) | `30.591 → 6.141 ms` (**`4.98x`**) | `20.22 → 58.06` (`2.87x`) | `15.29 → 48.06` (`3.14x`) | `4,143.92 CPS` | `0x232DA6DCE4F2C215` (**`0` diff**) |
| **MC `1.21.11` Fabric** (`73065bbc57b0`) | `31.390 → 11.441 ms` (`2.74x`) | `35.096 → 14.465 ms` (`2.43x`) | `17.10 → 56.52` (`3.31x`) | `17.22 → 47.22` (`2.74x`) | `4,506.28 CPS` | `0xF5BD62F3FA53AE1B` (**`0` diff**) |

---

## 5. Tương Thích Hệ Sinh Thái Modpack Nặng, Pure Server-Side & Lệnh In-Game

- **1-JAR Standalone hoặc song kiếm hợp bích với Lithium/Harium**:
  - **`TachyonCore v2.1.14 Standalone`**: 1 file JAR duy nhất (`777–964 KB`), mọi tối ưu Vanilla-exact bật sẵn out-of-the-box (`BL-50`), mọi tính năng xấp xỉ mặc định tắt (`false`).
  - **`TachyonCore v2.1.14 + Lithium` (`1.21.1+`) / `+ Harium` (`1.20.1`)**: `EcosystemCompatController` tự động đàm phán từng mixin (giữ `TachyonAnvilBatchCompressor`, `Block||Sky Light`, `OreFeatureFastMixin`, `NoiseChunk` direct-array, `TachyonVoxelShapeHelper.tryFindSupportingBlock`, `ConnectionBatchFlushMixin`, `TachyonDeflateCache`, `TachyonParallelEntityRunner`, đồng thời nhường sạch `PalettedContainerMixin`, `SimpleBitStorageFastMixin`, `LevelChunkSectionMixin`, `BlockCollisionsMixin`, `EntityCollideFastMixin`, `SecondaryPoiSensorMixin`, `PoiManagerFastMixin`, và `PathNavigationRegionFastMixin` khi `Lithium ai.pathing` đang bật; bảo toàn `ListeningLong2ObjectOpenHashMap` tại `SectionStorageMixin` `priority = 1500`).
- **Tương thích an toàn tuyệt đối modpack nặng**: **Valkyrien Skies 2 / Eureka** (cô lập Shipyard cả trong `PredictiveChunkPrioritizer` & `TachyonFrustumPrefetcher` `BL-82a`, nhường collision/explosion), **Distant Horizons** (seqlock không khóa trên `PalettedContainer`, giữ riêng ngân sách luồng LOD), **Create (`6.0.8+`)** (ghim Contraption/Train, bỏ qua `FakeWorld`/Ponder bằng exact `ServerLevel.class`), **Immersive Portals & `createportal`** (nhường `ChunkMapTrackedEntityMixin`, `ServerEntityMixin`, `PathNavigationRegionFastMixin`, `ConnectionBatchFlushMixin`, dùng bơm hàng đợi thuần `tachyon$pollQueueOnlyTask()` loại bỏ treo watchdog R60).
- **Lệnh quản trị trong game** (`OP level 2`, đăng ký tại `TachyonCommands.java`): `/tachyon status`, `/tachyon cps [verify]`, `/tachyon diag`, `/tachyon verify-world`, `/tachyon benchmark`, `/tachyon mode <ultra|balanced|vanilla_strict>`, `/tachyon gc-trim`.

Xem đầy đủ số liệu gốc, sổ cái 82 luật lỗi vĩnh viễn (`BL-01`–`BL-82`) và báo cáo kiểm toán tại [`BENCHMARKS_AND_PROOF.md`](BENCHMARKS_AND_PROOF.md), [`CODE_REVIEW_AUDIT.md`](CODE_REVIEW_AUDIT.md), [`BUG_LEDGER_AND_COUNTEREXAMPLES.md`](BUG_LEDGER_AND_COUNTEREXAMPLES.md) và [`DEEP_RESEARCH_ARCHITECTURE.md`](DEEP_RESEARCH_ARCHITECTURE.md).
