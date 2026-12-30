# TachyonCore v2.1.14 ("Absolute Apex #1") — Production Security, Concurrency, Dual-OS JNI/GPU & World-Integrity Code Review Audit

## 1. Audit Summary & Final 3-Subagent Hostile Review Council (`3/3 UNANIMOUS APPROVE`)

- **Institutional Bug Ledger Enforced**: **82 permanent laws (`BL-01`–`BL-82`)** documented with executable/concrete counterexamples in [`BUG_LEDGER_AND_COUNTEREXAMPLES.md`](BUG_LEDGER_AND_COUNTEREXAMPLES.md).
- **Automated Verification Gates on Frozen `v2.1.14` (`2026-12-30`)**:
  - **Core JUnit 5 (`:core:test`)**: **`80/80` PASSED (`20` suites, `0` failures/errors/skipped)** including 15 executable adversarial counterexample proofs (`AdversarialCounterexampleProofTest`), `VoxelGridAndPaletteMagicExactnessTest` (`61,440` `magic32` pairs + `12,000+` `Double.doubleToRawLongBits` exact `VoxelGrid` collisions), `EcosystemCompatVerificationTest` (`Lithium`, `Harium`, `Moonrise`, `C2ME`, `VS2`, `DH`, `Create`, `IP`, `createportal`), `ConcurrencyAndSpatialInvariantTest` (`BL-81a`/`BL-82a` orbit/cross-chunk/VS2/dimension proofs), and `WorldIntegrityVerifier` (`38,926` samples, `MaxULP=0`).
  - **Independent Detached Correctness Suite (`bench/correctness/check.py`)**: **`28/28` PASSED** across ALL 3 MC versions (`mc1.20.1/common`, `mc1.21.1/common`, `mc1.21.11`, `failed: []`).
  - **Static 6-JAR Bytecode & Dual-OS Native Audit (`reports/dist-jars-audit.json`)**: **`6/6` PASSED**, `totalDistBytes = 5,184,291 B` (`4.94 MiB`), `maxClassMajor = 61` (`1.20.1`) / `65` (`1.21.1` & `1.21.11`), `win64StaticCrt = true` (`231,936 B`), `linux64ZeroGlibc = true` (`27,944 B`), `nonMixinClassesInMixinPackage = []`, `bl35MethodTypeMixinLeaks = []`, `forbiddenMixins = []`.
  - **Live 6/6 Dedicated Server Matrix (`reports/live-6-servers-verification.json`)**: **`6/6` PASSED** across `1.20.1 Fabric`, `1.20.1 Forge`, `1.21.1 Fabric`, `1.21.1 NeoForge`, **production `Forge 1.21.1-52.1.14`** (closing `LAB-008`), and `1.21.11 Fabric` — `0` fatal/mixin errors, `0 / 655,360` block mismatches, `0 / 10,240` biome mismatches, `0 / 4,096` Voronoi mismatches, `0 / 1,536` corrupted sections, `worldHashIdenticalAfterSave = true`, `regionUnchangedWritesSkipped = 64`, `circuitBreakerTrips = 0`, `6/6` exact SHA-256 match.
  - **Full Matched-SHA Tier 2 Zero-Observer + Tier 1 Persistent-World Matrix (7 JSON Receipts)**: Every single run matches the frozen `v2.1.14` JAR SHA-256s (`f58c49ff6aef...` NeoForge `1.21.1`, `e2d497da1634...` Fabric `1.21.1`), `0` errors on TachyonCore stacks, `256/256` `.mca` intact in E1, `24/24` bots ready in E2, `64/64` Save1/Save2 intact + `RegionDedup=46` in E3, and `20/20` & `24/24` strict Tier 1 invariants `true`.
- **Final 3-Subagent Hostile Review Council Verdict on Frozen `v2.1.14` — UNANIMOUS `3/3 APPROVE`**:
  1. **Cross-Version Mixin, Bytecode & Packaging Auditor (`22b9e885`)**: v2.1.11 `REJECT` (`BL-80`) -> v2.1.12 `APPROVE` -> v2.1.13 `REJECT` (`BL-82b/d`) -> frozen v2.1.14 **`APPROVE`** (`0` Blockers, `0` Majors, `0` Minors).
  2. **Hostile Concurrency & Safety Auditor (`abb65333`)**: v2.1.11 `REJECT` (`BL-80`) -> v2.1.12 `APPROVE` -> v2.1.13 `REJECT` (`BL-82a/b/c`) -> frozen v2.1.14 **`APPROVE`** (`0` Blockers, `0` Majors, `0` Minors).
  3. **Benchmark Honesty & World-Integrity Verifier (`466d641b`)**: Directly audited all 6 on-disk `dist/*.jar` ZIP/PE/ELF headers, all 9 regenerated JSON receipts (+ 6 `selftest-*.json` & 20 JUnit XMLs), recomputed every Tier 1 & Tier 2 median (`0.000000` discrepancy), verified 100% SHA-256 chain of custody -> frozen v2.1.14 **`APPROVE`** (`0` Blockers, `0` Majors, `0` Minors).
- **Final Release Verdict**: **UNANIMOUS `3/3 APPROVE` — PRODUCTION READY**.

---

## 2. Critical Bugs Discovered & Permanently Eliminated (`BL-01` – `BL-82` Highlights)

Full counterexamples and invariants live in [`BUG_LEDGER_AND_COUNTEREXAMPLES.md`](BUG_LEDGER_AND_COUNTEREXAMPLES.md).

| Group | Laws | Root Causes Caught & Permanently Eliminated | Verification Gate |
| :--- | :--- | :--- | :--- |
| **Foundational Core, TRIZ & Native ABI** | `BL-01`–`BL-43` | `WaveDescriptor` ABA fix, `0-ULP` unfused AVX2 + `+crt-static` Win64 DLL + Zero-Glibc Linux `.so`, Win32 EcoQoS `Class = 3`, OpenCL JNI region copies + `QueueFinishOnDrop`, `CowLongArrayIndex`, `TachyonConcurrentLong2ObjectMap`, `LosslessWakeupCoalescer`, `TickEpochDirectCache`, `BL-35`–`BL-43`. | `80/80` JUnit 5 + `7/7` Rust `cargo test` + 2-Server `2,621,440`-voxel parity. |
| **JFR Apex & Live Boot Hardening** | `BL-44`–`BL-64` | Deleted forbidden/regressive mixins, `28/28` `check.py`, `BL-50` default-on Vanilla-exact policy, `1.20.1` `VoxelShape.<clinit>` (`BL-51`), Fabric `public` `@Overwrite` (`BL-52`), `1.21.11` `Mth.clampedLerp` swap (`BL-53`), `1.21.11` inclusive `getMaxY()` (`BL-54`), `PalettedContainer.read()` invalidation (`BL-55`), dynamic despawn/dying pinning (`BL-56`), fail-closed off-thread `TargetingConditions` (`BL-59`), `StructureCheck`/`StructureStart` locking (`BL-60`, `BL-62`), single-probe `WaitFreeLongObjectTable.getOrDefault` (`BL-64`). | `28/28` `check.py` (3/3 MC) + `6/6` Live Servers (`0` mismatches). |
| **Absolute Apex #1 Tracks A/B/C & JFR Cycles** | `BL-65`–`BL-80` | Parallel Anvil batch compress, Block\|\|Sky Light, direct `NoiseChunk`, adaptive halo `Sep=3`, `TachyonSectionPushGrid`, `VoxelGrid` `0.0-ULP` collider, `magic32` + 3-sentinel `byId[]` `BoundData.getAt`, `PathNavigationRegion` `allEmpty`/`VOID_AIR`/`LevelChunk.class` exactness (`BL-80a`), Loom-remapped `VoxelShape` class-literal gating (`BL-80b`), Moonrise/IP yield (`BL-80c`). | `VoxelGridAndPaletteMagicExactnessTest` + `6/6` Live Servers + Council #1 & #2 `APPROVE`. |
| **Final JFR Sweep & Council Hardening** | `BL-81`–`BL-82` | Non-blocking `tachyon$prefetchChunkAsync` at `ChunkMap.move` `RETURN` with sustained cross-chunk guard, VS2 shipyard & `dimensionId` reset (`BL-81a`, `BL-82a`); re-entrant `depth` tick-phase Netty coalescing + `!packet.isTerminal()` + protocol/compression/encryption flushes (`BL-81b`, `BL-82c`); `SimpleBitStorage` `getAndSet`/`set` + epoch-guarded 1-slot MRU `PalettedContainer` (`BL-81c`, `BL-82d`); `0.0-ULP` `OreFeatureFastMixin` + `BelowZeroRetrogen` `!centerChunk.isUpgrading()` guard (`BL-81d`, `BL-82b`). | `80/80` JUnit + `28/28` `check.py` + `6/6` JAR Audit + `6/6` Live Servers + Full Matched-SHA Tier 2 & Tier 1 Sweep + **Unanimous `3/3 APPROVE`**. |

---

## 3. Final Frozen 6-JAR Static Bytecode & Dual-OS Native Verification

Nguồn JSON: [`reports/dist-jars-audit.json`](reports/dist-jars-audit.json) (`auditedAt: 2026-12-30T14:12:45.147242+00:00`, `totalDistBytes: 5,184,291 B` = `4.94 MiB`)

```text
tachyoncore-2.0.0-mc1.20.1-fabric.jar   | 783,642 B | 299 classes | maxMajor=61 | 109 Mixins | bl35=0 | forbidden=0 | winStaticCRT=True | linuxZeroGlibc=True | sha256=ce63e0ed63256f9e...
tachyoncore-2.0.0-mc1.20.1-forge.jar    | 792,605 B | 299 classes | maxMajor=61 | 109 Mixins | bl35=0 | forbidden=0 | winStaticCRT=True | linuxZeroGlibc=True | sha256=8c375ed0bfc20fb5...
tachyoncore-2.0.0-mc1.21.1-fabric.jar   | 928,246 B | 348 classes | maxMajor=65 | 120 Mixins | bl35=0 | forbidden=0 | winStaticCRT=True | linuxZeroGlibc=True | sha256=e2d497da1634d370...
tachyoncore-2.0.0-mc1.21.1-forge.jar    | 938,423 B | 348 classes | maxMajor=65 | 120 Mixins | bl35=0 | forbidden=0 | winStaticCRT=True | linuxZeroGlibc=True | sha256=9e4027dd42e317c2...
tachyoncore-2.0.0-mc1.21.1-neoforge.jar | 964,458 B | 353 classes | maxMajor=65 | 120 Mixins | bl35=0 | forbidden=0 | winStaticCRT=True | linuxZeroGlibc=True | sha256=f58c49ff6aef7c0f...
tachyoncore-2.0.0-mc1.21.11-fabric.jar  | 776,917 B | 304 classes | maxMajor=65 | 110 Mixins | bl35=0 | forbidden=0 | winStaticCRT=True | linuxZeroGlibc=True | sha256=73065bbc57b0b425...
ALL_AUDIT_PASSED=True | 6/6 LIVE_SERVERS_PASSED=True | 28/28 CORRECTNESS_FIXTURES_PASSED=True | 80/80 CORE_JUNIT_PASSED=True | COUNCIL=3/3_APPROVE
```
