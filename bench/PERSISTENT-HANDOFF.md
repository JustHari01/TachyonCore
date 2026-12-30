# Astra Persistent checkpoint — 2026-12-17

The previous worker was asked to stop at a clean checkpoint and hand off every current engineering activity. **Exclusive slot released**: run wrapper exited 0; no owned Java or Node process, no owned test listener on 61031/65324, no exclusive.lock immediately at handoff. A new owner may have claimed it since this was written. No new batch, launch, signing in, upload, or release. Original user checkout remained untouched (375 reference source hashes); changes and artifacts are under this isolated upgrade checkout. Preserve original worlds and current source.

## Reuse the authorized lab, not the user's saves

- Minecraft Java 1.21.1, NeoForge 21.1.227, Java 21.0.9. Exact installed runtime lock at bench/cache/neoforge-21.1.227-runtime/installed-runtime-lock.json, SHA-256 967686e5e8cc8fb37d80c335341641b77bb7e1b39c4293f51c976640043c5d61.
- Sibling ../tachyoncore-neoforge-local-test-authorization has approval.json and eula.txt. Hari explicitly authorized "Chấp nhận đi, ủy quyền hết mà" after official Minecraft Java EULA was identified as the test blocker. Only the isolated local dedicated NeoForge lab acceptance was changed, verified against the official redirect. Reuse unchanged bytes, SHA-256 64a220d44851dbdf304e017ba17f99e7ea996a5bbe75b6b08d10fa5bcfbde2a1; loopback only; no unrelated account/legal/platform action.
- Closed reusable template run: bench/runs/tcp-smoke-20261217T045056Z-f3e77276. Its template-evidence.json is SHA-256 fcfdcfe0976436a869ded6bf542491d7d39efe33c15ec3d0160267efeccc25f0. Seed 20261216999, 121 independently decoded persisted FULL chunks, 20 exact hashed world files, 0 clients, all dimensions saved and clean JVM exit 0. Keep this template, and validate source/copy hashes before using fresh copies. It was built before the model-switch checkpoint; **no timed run from template has been started**.
- Prior actual sockets run bench/runs/tcp-smoke-20261217T045010Z-0dcb23d2: 8 localhost sockets reached server CONFIGURATION; 0 PLAY / position / actual chunk receive. FAIL; Java and Node shut down normally. Minecraft NeoForge configuration handshake negotiation still open. Do not bypass with embedded clients and label them real TCP; no TCP throughput claim.

## Artifact and next controlled comparison

| Role | bench/cache file stem | SHA-256 |
|---|---|---|
| Current candidate source 48a9932 | tachyon-neoforge-48a9932.jar | 5ccb253a6bcb18e70db5fc1fa9436e52fc232513a2bffe92ab5ee023fc93c43f |
| Pre-QoS control 7e06322 | tachyon-neoforge-7e06322.jar | a4e563136262ab408dfa137b9edf43bdb35b21955af84f5bdc5fdd91429f5903 |
| Same newer fixture control 45146c4 | tachyon-neoforge-45146c4.jar | 5103a643703ea20fcc04a211e46373ab6074200f7b6597688debb0a0ac05c805 |
| Earlier exact same-build control | tachyon-neoforge-d18bc1e.jar | verify per raw manifest; do not substitute silently |

After confirming active ownership and latest user scope, an isolated **not-yet-run** first candidate-vs-pre-QoS command from project root is:

    $eula="$HOME\Desktop\VAR\tachyoncore-neoforge-local-test-authorization\eula.txt"
    python -B bench/run.py --loader neoforge --lab-slot --existing-eula "$eula" --scenario hotspot --worldgen vanilla --generated-template bench/runs/tcp-smoke-20261217T045056Z-f3e77276 --variant "nochange:active:bench/cache/tachyon-neoforge-7e06322.jar" --variant "candidate:active:bench/cache/tachyon-neoforge-48a9932.jar" --warmup 90 --samples 240 --rounds 2 --require-raw

This isolates a pre-QoS artifact comparison, not a clean-stock comparison. Before interpreting it, recheck pinned builds, config, exact world copy, counted embedded admissions, hub writes, codec/inventory data, raw sample count, crash/circuit trips, and which features differed between commits. Do unprofiled timings separately from JFR. bench/ProfileProbeReceipt.java is a prepared streaming exact event-type/thread JFR auditor, untested at checkpoint. Use validated older analyzer or test this before relying on it. bench/neoforge-contender-lock.json / NEOFORGE-MATRIX.md are exact candidate pins and compatibility plan, not measured contender rankings. All indicators carry equal decision weight: report each measured result independently; no composite score hides downswings.

## Results whose scope must survive transfer

- Corrected actual NeoForge benchmark, 2 paired repeats, bench/runs/20261217T035208Z-6b04d6f6. Phase A per run: 100 embedded post-CONFIG admissions, 8100 writes, 240 raw ticks. Candidate MSPT 5.551→5.297 and hub 127.828→102.553 ms; admission and TNT worse in both; P99 mixed and working set grew. No >50 ms ticks in these 480+480 samples only; no aggregate win. A prior runner emitted PASS with 100 encoder errors; retained negative fixture now must fail.
- Real NeoForge storage-only vs stock save/stop/cold reopen: four JVMs, exact same four barrel counts 23/24/25/26 and marker states; independently decoded 32 selected compressed sectors. bench/runs/neo-persistence-independent-r1.json; sibling tachyoncore-correctness-20261217-evidence/neoforge-persistence-r1. Canonical digest 1c01e0112a5c22632aff3ca1ea33d7409e55ae90045ffebd3c9c66f0f7b6829f. All RegionDedup=0, so ordinary graceful reopen only. No crash recovery or positive dedup proof; storage-only candidate not merged with performance artifact. 41 tests of its core are not world equivalence by themselves.
- JFR diagnostic bench/runs/20261217T042600Z-b32cb79e: 23 exact Server thread native getProcessCpuLoad0 samples in each old pair over 240 ticks. Samples are neither calls nor timings. New build moves queries to bounded daemon, 400 ms advice cadence/stale guard; no measured verdict yet on candidate thread/tail/pressure. Do not claim active concurrency-scaling; repo's caller discards computed permit advice.
- Cold-worldgen parity still blocks worldgen release/score. Actual full saved blocks, same seed, originally unloaded 64 burst +32 stream target chunks, zero biome differences:
  - Candidate vs control bench/runs/20261217T043523Z-a51be9fe/persisted-frontier-replay: 5042+1073 differing blocks (39/64 +15/32 chunks).
  - Active exact same-JAR control twice bench/runs/20261217T043855Z-7dc2527e/persisted-same-build-replay: 8449+1922 (46/64 +25/32); example deterministic receipt point (1928,12,1935), dirt vs lapis ore.
  - Tachyon generation switches forced off, 0 actual offloads and 0 DAG, bench/runs/20261217T044352Z-bf582af0/persisted-unoptimized-reference-replay: 4975+32.
  - Observer-only measuring hook and max.bg.threads=1, bench/runs/20261217T044653Z-edc8bed0/persisted-single-worker-observer-replay: 934+39. Underlying causes/control nondeterminism not isolated. No extrapolation to user saves, no existing save corruption claim, no CPS score from invalid parity. Keep whole-world equivalence separate from same-input warm-world A/B and socket protocol tests. Exact minimal serial all-vanilla control remains diagnosis, not rank.
- Preserve raw inputs/logs/manifests and exact failing evidence. Delete only validated generated files under the owning isolated scratch after no process or later case needs them; no template deletion. Apply documented path / reparse checks, log exact reclaimed bytes, avoid broad removes and shared caches. No routine user reports.
