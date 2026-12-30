# TachyonCore performance laboratory

This isolated checkout starts from an exact file-by-file copy (baseline `7cb07d9`, hashes in `baseline-source-sha256.json`). The original project is never a build, report, or save target. Every invocation creates a fresh run directory, expected config, mod fingerprints, logs, and a generated loopback-bound world. Use the existing operator agreement for Minecraft EULA; never use a real save.

## Reproduce

- Keep this host exclusive: no concurrent Minecraft, Gradle, profiling, video generation or large downloads. Save relevant OS/load conditions. Restarted JVMs are warm OS disk-cache runs unless explicitly tested otherwise. Warm up, save raw samples and rotate A–B/B–A. JFR runs are diagnostic only, not score runs.
- Use Java 21. Start with the shipped Fabric 1.21.1 artifact (SHA-256 in the baseline manifest); the runner uses the official Fabric launcher for MC 1.21.1, Loader 0.20.1, installer 1.1.2. Plain version discovery is not a test.
- `python -B bench/run.py --prepare` downloads only the version-pinned Fabric launcher. Runtime assets download on first start. Server binds only to 127.0.0.1 with an ephemeral port.
- Published JAR baseline: PowerShell set `$jar=(Resolve-Path dist/tachyoncore-2.0.0-mc1.21.1-fabric.jar).Path`; then `python -B bench/run.py --lab-slot --existing-eula <verified-pre-existing-operator-fixture> --variant "observer:observer:$jar" --variant "shipped:active:$jar" --rounds 4`. Observer disables every optimization mixin but still loads the same full JAR. It is not unmodded Vanilla.
- Rebuilt calibration: build a no-optimization-change JAR with raw instrumentation after `gradle -p core test jar` and `gradle -p mc1.21.1 :fabric:remapJar`. Keep it immutable; save git commit and SHA-256. For a stronger control, `python -B bench/make_probe.py <remapped-jar> <new-probe.jar>` strips the optimizer entrypoint, plugin, native libs and all mixins except the equivalent tick probe. It still uses Fabric and the same workload. Never call observer-only variants true Vanilla.
- Use `--warmup 90 --samples 240 --require-raw` in rebuilt controls and candidates. Default legacy cadence is 15 warmup ticks and 60 measured. Percentiles must match independently recomputed sample indices before acceptance.
- Add `--probe --rounds 1` as a separate JFR run for each representative build. Then `python -B bench/analyze_profile.py <run-dir>`; filter to the measured timestamps. Report sampled CPU/allocations as estimates, not exact call counts.
- Add `--scenario chunks` for a fresh chunk/1,000-entity load comparison. Add `--scenario seed --seed <matching-seed>` for a separate generated-world audit with exact carving/light/world hashes. Use at least one second fixed seed and cold save/reopen before release. Forge 1.21.1 binaries are not a substitute for Forge tests.
- Multi-mod configurations use `"label:observer:probe.jar;other.jar"`. Pin exact competitor jars/hashes and dependencies; run standalones separately from stacks. Check game/loader versions, JDK, ports/config, player/entity count, deterministic results and actual queue completion. Test under real socket traffic separately; EmbeddedChannel, a serial main-thread loop invoking fake logins and compression microbenchmarks do not prove TCP/network or multiplayer capacity.
- Per-run manifests, console/GC output, raw ticks, samples and generated worlds land under `bench/runs`. Keep reports/logs/manifests even on failure. Before reclaiming a generated test world, verify the absolute directory is underneath a known run and owned by its manifest. Do not delete source, server caches outside this lab, or users' files.

## Decision rule

We keep counterexamples. Track `NOT MEASURED`, `FAILED`, `INCONCLUSIVE`, or `PASSED` per check, rather than one global PASS. Four A/B time pairs are exploration, not enough for sweeping superiority. Use medians of per-run metrics; do not hide bad runs or pool ticks from different processes as independent replications. Never mark an optimization winner if integrity, exact protocol gating, queues drained/actual work completed, or reproducibility fails. Long soak, multi-world, wide-spread players, load gen, disk and server network must be reported separately from a short loopback synthetic scenario.

See [REGRESSIONS.md](REGRESSIONS.md).


## Reclaim disposable data after each completed test batch

The runner checks for at least 3 GiB free before launching a JVM. If there is insufficient space, stop cleanly and keep prior evidence. After processes have exited and no test references an output, preserve per-run manifest, server/stdout/stderr/GC logs, raw report and samples, cross-run summary, profile where useful, hashes/config/commands and proof of clean shutdown. Run bench/reclaim-run.ps1 -Run <exact completed run folder> to preview checked targets, then -Apply to release them. It must reject ambiguous/unverified paths, live processes, missing/corrupt evidence, any reparse point, or a target outside its immediate owned run. It appends the exact relative path, category, evidence digest and logical bytes reclaimed to reclaimed.jsonl. Retain sources, mods/JARs, profiles, evidence and original saves. Do not clean shared Gradle caches, installed Minecraft, or a failed run whose scratch is still needed.


## Server authorization gate

No new game agreement is accepted by these scripts. Use only an independently verified, pre-existing accepted test fixture for the same operator and terms. A benchmark-generated file, a prior run merely launching, or a command-line flag alone does not prove it. The updated runner requires the exact external file, retains its digest and copies it unchanged only for that authorized test. If verification is absent, leave further dedicated-server work untouched and mark it NOT MEASURED (authorization fixture unavailable). Continue code tests, pinned metadata checks, and other already authorized work. Never expose an external server port.
