# TachyonCore regression ledger: storage and player lifetime

**What ran:** 7cb07d941932bbb3585bc1d2e6e9f96b475cc956 vs 01-storage.patch only. Real JVM executing the production common 1.21.1 callback methods, core cache and locks; Minecraft, Mixin, NBT and scheduler APIs are test doubles. The stub NbtIo reads short strings in disposable directories. Neither a server, a transformed mixin nor an actual save corruption incident is established. No timing verdict.

**Reproduction on an independent checkout:** start from 7cb07d9 in a disposable clone. Verify SHA-256 of 01-storage.patch is cda84b8e8929c38963202f2b89991894f77b31e7cfc55c2771a302ccf65787f6. Apply that patch alone. Run:

    python bench/correctness/check.py --before 7cb07d9 --version mc1.21.1/common --output new-storage-16.json

Expected exact case IDs, diagnostics, hashes and JDK are in storage-16.json (sha256 eb2dbe85d2c2a864af9cf16257f2580a275df1689e7cd491209ee60bad3e57a5). Verify source/fixture SHA fields, not just a process exit code. 5 controls unchanged, 11 failing assertions on baseline, none on candidate. Different assertions can share a root cause; this is not 11 instances of world corruption.

| Case | Classification | Baseline observation | Invariant on every future change |
|---|---|---|---|
| absent-region | control | initial absent | Empty directory can avoid I/O before any store. |
| store-over-negative | control | visible | A queued write supersedes a cached negative. |
| store-at-capacity | pending-write visibility | false after 16,384 markers | A full index falls back to vanilla, never loses a pending positive. |
| snapshot-from-caller | ownership | 9 | Caller mutation must not alter a cached copy (=2). |
| snapshot-to-caller | ownership | 7 | Returned arrays cannot mutate a cached copy (=2). |
| lru-lock | concurrency probe | 4/5 accesses without exclusive lock | Access-order map.get mutates LRU links. All accesses require exclusive ownership. This probe inspects locks, not a corrupt chain. |
| identical-commit-1 | control | skipped | Identical committed bytes may skip. |
| direct-buffer-rewrite | stale write | old bytes skipped | Direct-buffer rewrite invalidates previous evidence. |
| identical-commit-2 | control | skipped | Second fixture independently reaches same hit. |
| failed-rewrite | stale write | old bytes skipped | No RETURN means no proof of committed bytes; do not suppress the next write. |
| prefetch-once | control | A, fallback | Consume a valid prefetch once. |
| same-uuid-new-world | world lifetime | B received A | Directory switch invalidates the previous world's entry. |
| absent-prefetch | fallback | cancelled empty | A negative probe before first save cannot suppress vanilla load. |
| save-window | save interleaving | old B0 | Invalidate at save HEAD and RETURN. A read started between callbacks cannot override B1. |
| detached-future | world lifetime | A received B1 | Late completion from old world must stay detached. |
| executor-rejected | shutdown fallback | rejection escaped | A stopped prefetch executor means vanilla load, not failed login. |

**Independent gate:** rerun without the original operator, verify exact evidence and source hashes, then test transformed NeoForge launch, controlled save/stop/restart and re-read. Check the real login/quit and UUID inventory path separately; a console-only restart cannot validate player NBT. Verify JAR identity after build. Reject all performance rows with changed semantic work, exceptions, missing output, circuit-breaker trips or inconsistent world state. The access-order lock and saturation fallback can trade throughput for correctness; neither is performance evidence. The optional wave patch is a separate experiment; never combine it for attribution.
