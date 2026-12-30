# TachyonCore | NeoForge 1.21.1 isolated correctness evidence

**Not a release or performance result.** No server launch or new terms acceptance was made for this storage change. Do not use this JAR on a real save until the missing gates below are verified.

## Source and artifact identity

- Source: lab baseline 7cb07d941932bbb3585bc1d2e6e9f96b475cc956. Original project and main upgrade snapshot were read-only.
- **Storage-only candidate:** apply 01-storage.patch exclusively on a fresh baseline. Git tree 6ff2a3bc81b2bbd057387bbcf45388cc0b9e19ed. Compiled JAR tachyoncore-storage-only-neoforge.jar SHA256 0151437e8396d865397e1d69dd08b78e4efd5f461ed6db9576bd092220736a6b. Stock 95b11b81c52396b9af4e3a0850b696c9d97950ee434806fd0740828c6ac47b76. Byte-for-byte ZIP entry comparison: eight storage/cache-related class entries differ, one class added, nothing removed. See storage-build-inventory.json. No worker or performance patch in this JAR. Existing version field is 2.0.0: identify by digest, never filename or display version alone.
- **Experimental wave source only:** 02-wave.patch changes the barrier and journal. 03-extra-case.patch expands the JDK harness and requires the exact set of 28 IDs. Full tree after ordered 01/02/03: f3d742a8714bad2c441d8f80d355a8786ed0234a. Verified with a disposable git index that the patches apply and reconstruct all modified sources byte-for-byte. No separate wave mod JAR, no wave server test. Avoid merging into unrelated optimizations before attribution is measured.
- **Study order:** Minecraft 1.21.1 NeoForge 21.1.227 first. Forge selector scan is secondary historical-baseline-only data. Other loader branches in the storage patch are source adaptations; not compiled or run here.

## Reproduction and evidence

Use a new disposable clone per independent experiment, not an existing user project. PowerShell from that clone, with $E the absolute folder of this handoff:

    git -c core.autocrlf=false switch --detach 7cb07d9
    git apply --check "$E/01-storage.patch"
    git apply --index "$E/01-storage.patch"
    git write-tree
    python bench/correctness/check.py --before 7cb07d9 --version mc1.21.1/common --output rerun-storage.json
    gradle --no-daemon --offline --max-workers=4 -p core test jar
    gradle --no-daemon --offline --max-workers=4 -p mc1.21.1 :neoforge:remapJar
    python -B "$E/neoforge_selectors.py" --mod "$E/tachyoncore-storage-only-neoforge.jar" --output rerun-neo-static.json

The build used cached Gradle 9.9.4, Architectury Loom 1.13.467 and Adoptium JDK 21.0.9. The JDK fixture runs javac --release 17 with JVM resource caps; it does NOT use the Minecraft classpath. The supplied check.py and Regression.java are convenience copies of the 16-case fixture; execute them at bench/correctness in the patched clone. Check storage-16.json and STORAGE-LEDGER.md for all raw values, source hashes, exact controls and narrow invariants. An independent source reviewer verified patch/fixture receipts and the direct/failed rewrite model; independent execution is still required. Prelim.json and expanded-first.json are intermediate diagnostic runs, not extra samples; use storage-16.json and expanded-28.json.

- Fixture setup lesson: the first javac dry run rejected the incomplete CallbackInfoReturnable stub (missing getReturnValue). Fixed the stub before any counted run. Treat compilation exceptions, missing fixture IDs or unexpected output as invalid, not as test observations.
- Storage-only: real JVM with stubbed annotations, scheduler, Minecraft/NBT APIs. Stock failed 11 of 16 assertions, storage-only failed none. Concurrent interleavings are modeled explicitly, not probabilistic stress.
- Existing core: 6 XML suites, 41 test cases, 0 failures, errors or skipped, with storage-only sources; see compile-core.log, compile-neo.log and test-reports.
- Static only: 249 unique field/method selectors across 56 mixin classes in both stock and candidate NeoForge JARs resolve against the pinned Mojang-mapped development classes. Not a Mixin transform, injection point, full runtime linkage, or boot result.
- Optional extended reproduction, after 01 in the isolated clone:

    git apply --index "$E/02-wave.patch"
    git apply --index "$E/03-extra-case.patch"
    git write-tree
    python bench/correctness/check.py --before 7cb07d9 --version mc1.21.1/common --output rerun-expanded.json

28 asserted IDs; 20 stock failures, none on 01+02+03. These include all 16 earlier IDs; do not add them. New cases below. Real worker callbacks use CountDownLatch coordination, not sleeps; the owner and worker are distinct threads.

| Addition | Baseline | Patched observation / limitation |
|---|---|---|
| slice-offset-and-position | exact | Same nonzero offset and consumed buffer accepted. |
| read-only-rewrite | old proof survived | A read-only heap replacement invalidates old evidence. |
| disabled-does-not-admit | new state admitted | Disabled dedup cannot seed a later skip. |
| close-invalidates | invalidated | Close callback prevents next hit. |
| region-token-collision | same key indistinguishable | Forced shared signed hash, distinct token prevented false hit. Simulated collision, not a measured JVM collision frequency. |
| same-path-restart | stale | Explicit stop helper followed by same-directory register returns fallback. This does not validate transformed stopServer. |
| worker-propagates / worker-survives | owner got no exception; worker terminated | Original exception returned to owner and worker remained alive. No callback reinvocation. |
| journal-is-empty-after-abort | 1 stale action | Aborted worker journals cleared after quiescence. |
| next-wave | 8 callbacks | Same 8 callbacks; alone does not prove workers survived. |
| pump-joins-workers | 1 running at return | Owner serviced queued handoff until callback settled before rethrow. Recurring permanent failures remain untested. |
| journal-worker-task-order | same-key order [1,0] | [0,1] by input task ordinal before local sequence. Does not make owner-side effects transactional. |

**Remaining caveats:** in-place mutations cannot be rolled back by a journal discard. TachyonParallelEntityRunner still catches exceptions per entity and may retain pending work; invalidate any benchmark with breaker trips. Caller-vs-worker timing, chaos shutdown, cross-dimension, and concurrent login during an active save or an exceptional replacement are not proven. No claim of zero corruption.

## Actual server fixture (unrun)

neoforge_world.py is prepared for isolated local execution only when the exact existing same-operator agreement is independently confirmed. Do not create or change a legal acceptance on anyone's behalf. Use only an already-authorized EULA file and an exclusive lab window; never operate on a player world. The server is restricted to 127.0.0.1, ephemeral port, whitelist on, query/rcon off, max players 1. Use one unique work and evidence directory per variant.

    python -B "$E/neoforge_world.py" --runtime $verifiedRuntime --existing-eula $alreadyAuthorizedFile --jar "$E/tachyoncore-storage-only-neoforge.jar" --sha256 0151437e8396d865397e1d69dd08b78e4efd5f461ed6db9576bd092220736a6b --work $newDisposableFolder --evidence $newEvidenceFolder --lab-slot

Run stock separately with its exact SHA. Input runtime lock must match the pinned checksum. Audit both JVM logs, assert exact four quadrant marker counts, four slot-0 diamond stacks rewritten after initial flush, no circuit trips, no save or loader errors, shutdown followed by cold process reopen, and independently compare 8 compressed .mca payloads per phase. The scanner read four region chunks with correct chunk coordinates and data version 3955 in an older rejected work fixture (codec-smoke.json), only to check decoding; those scratch files may be reclaimed. This is not persistence proof. Real player login/inventory and abnormal shutdown require separate tests.

After all JVMs exit, preserve compact logs, manifests, raw sector proof and SHA verification. Reclaim only the exact lab-owned scratch tree after canonical path and no-reparse checks. Never remove or modify shared caches, originals or other workspaces.
