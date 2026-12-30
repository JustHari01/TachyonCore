# NeoForge 1.21.1 benchmark matrix

Loader under test: official NeoForge 21.1.227, Java 21.0.9, Windows x64, pinned local installation and 4 GiB G1. This pin reproduces the Antigravity build; newer 21.1.x support is a different test. See [server install](https://docs.neoforged.net/user/docs/server/) and [official pin](https://maven.neoforged.net/releases/net/neoforged/neoforge/21.1.227/).

## Comparators

The selected release, loader+MC declarations, required dependencies, primary filename and SHA-512 are in neoforge-contender-lock.json. The stored public binaries match these hashes. Do not run a candidate labeled with workload advantages it doesn't implement. For example, a ticking-range reduction is a behavioral tradeoff; keep the same ticked entity count, saved state, packet work and generated chunks before claiming a faster equivalent workload. Never run overlapping chunk-engine mods in one stack until official compatibility is established; in particular no Moonrise+C2ME/ScalableLux/Async combination. Fabric-only VMP and Krypton are not direct NeoForge peers.

| Workload family | Same-workload variants | Metrics / correctness gates |
| --- | --- | --- |
| Server ticks / entity AI and collisions | observer with the same instrumented workload, Tachyon old/new, Lithium, Async, Moonrise, ServerCore with dynamic suppressions disabled | Raw tick start/end, p50/p95/p99/max/over-50ms count, observed pacing/TPS, player/mob count and simulated actions for every run, CPU/GC/allocation, save gate; do not score a disabled behavior flag as equivalent. |
| Chunk generation, loading, storage and lighting | old/new, C2ME NeoForge, Noisium, ScalableLux, Moonrise, compatible stacks only | Actual completed cold/warm gen/load chunks per second, tail latency and throughput under entity load, task backlog at end, same seed/byte-parity terrain+light, save/reopen. Warm OS-cache tests are not cold disk. |
| Sessions, networking and mixed SMP | instrumented NeoForge old/new on synthetic postconfig and separately over explicitly exercised loopback sockets; relevant NeoForge builds only | 100 verified embedded admissions, ≥8,100 successfully completed hub writes, source payload equivalence; real TCP handshake/chunks/bytes/pacing/RTT measured separately; 256 hoppers, 16 TNT, 128 villagers, 600 item/XP, recipes, redstone/automation networks. No external hosts. |
| Memory / startup / contention | old/new, FerriteCore, ModernFix and compatible combined configurations | Startup-to-Done and time to settled world, peak/RSS/heap/GC pauses MB vs load, allocations profile (separate untimed JFR), wait duration, CPU breakdown, queue drain, no leaks in soak. Measured on same platform and worker conditions. |
| Save, stop and independent reload; version scope | old/new and storage-only candidate under NeoForge; additional versions and Forge tracked in separate rows | Same test seed, dimensions/entities/NBT/markers and inventory before flush/restart; verify world integrity independently. Preserve errors and test-world-only scope. |

No weighted total or headline "wins all metrics." Record every metric at equal visibility; pairwise run values and ranges, exact pin/control, negative cases, PASS/FAIL/INCONCLUSIVE/NOT MEASURED. Unvalidated combinations are not silent skips. Distinguish observer controls from a zero-mod baseline; the current synthetic fixture still has to inject workload. The transport fixture uses NeoForge's vanilla-like postconfiguration connection attributes, no claim of real TCP or login/auth coverage. Nonparticipating external app sources are unrelated.

## Exact verification and cleanup

Use python -B bench/prepare_neoforge.py once in the isolated lab, then add --loader neoforge to the recorded runner commands. Core and module builds reuse the approved Gradle 9.9.4 + Java 21; no independently verified launcher/signature was supplied by users. For comparators run pin_neoforge_contenders.py with explicit slugs, not auto-latest. JVM logs, actual runtime-library hashes, contents-derived fixture state, loader/seed/JAR/Python command, expected vs actual completion, and raw samples must be recorded. A marker alone cannot validate a contaminated benchmark. A STOP_AFTER_CURRENT file in a known batch directory checkpoints between runs.

After a batch, reclaim each closed generated-world and loader copy with checked bench/reclaim-run.ps1, preserving one reproducible receipt and evidence per test. Preserve failed-run state until triage confirms no further need; known failed log/PASS discrepancy is never hidden. The main source, test JARs, dependencies used for release/repro, all original paths and saves remain untouched. Independent storage patch fixture and rejection cases are separate provenance.

