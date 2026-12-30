# Isolated NeoForge 1.21.1 experiments after 25abaec

This file describes proposed comparisons and hard limits, not measured results.

## Rules

- Use the separately approved local headless test setup only: NeoForge 21.1.227, Java 21.0.9, G1 fixed 4 GiB. No foreground client, keyboard, mouse or screen automation; no public binding. The recorded launch uses "nogui"; local synthetic sockets only. Never infer approval for another runtime or server.
- Pin the existing hash-checked closed spawn template (seed 20261216999), copy into a new owned run directory, preserve the template, and force the same native worldgen. Check the existing EULA hash and its scoped approval. Never create an unrelated EULA. Keep a single benchmark JVM, no co-running builds/games by this project.
- Same controller JAR for each experimental comparison. The "control" target is the instrumented observer, not vanilla without a mod. Opt-ins are independent; no legacy config toggles. Do not install a test JAR or publish it. No branch gets fewer ticks, smaller worlds, disabled AI, reduced updates, or an altered RNG budget.
- A fresh interaction canary with control and candidate must exercise both sides first. A build, successfully joined player count, profiler dump or in-process future is not a substitute for active gameplay proof. Preserve failed attempts. The detached probes exercise controlled subpaths; do not call them evidence that an arbitrary modpack is compatible.
- Run candidate/disabled comparisons in reversed order on the second round. Synthetic warmup 90 and 240 measured ticks; 100 protected embedded peers and 320 real registered entities. The queue harness is a **different diagnostic**, not part of a timed warm comparison. Exclude profiled or diagnostic runs from timing comparisons.
- Comparator kernels use cached, hash-locked loader-compatible artifacts separately. Do not stack incompatible mods or repurpose the private native FULL invoker for replacements. A warmed Noisium result cannot measure cold generation. A default activation-range or suppressed-tick build is not equivalent. Save and inspect true failure reasons. Do not compare independent batches as a matched experiment.
- All paired fields have equal visibility. Keep individual raw ticks, label actual workload completion, report tail/stall counts and sample windows. The current small reverse-order pairs show observations, not statistical confidence. Mark a front end as unmeasured when that work was not exercised. A gap between nominal TPS and a scheduler catch-up burst is not throughput. Memory snapshots at an endpoint are not retention and can drop because of GC.
- Diagnose external-load risk with an unadjusted screen: estimated non-JVM machine CPU >10%, inter-variant gap >3.5 points, an invalid load estimate, or sampled interval coverage <90%. This is a smoke flag, not causal attribution or a basis for excluding a slow observation. Preserve all runs, including previous slow or favorable outliers. Repeated on quieter host conditions only as a separately attributed batch.
- Retain candidate and control SHA-256, paired summary, raw report, stdout, stderr, GC and resource samples, independent replay, all applicable compact saved-state proofs, and regression notes before reclaiming only closed, clearly owned scratch. Do not delete a donor or original user save.

## Candidate mechanisms and negative gates

1. Ordered inventory read. Validate slots 0..40 against a detached native inventory's actual live main, armor and offhand lists. Include replacement, same-stack mutation and empty state. Preserve negative-slot exception and out-of-range empty. Never shortcut a subclass or cache the mutable stack.
2. Moved collision coordinates. Only the offset wrapper's private unit-grid delegate for native cubes of size 1,2,4,8 is shared. Compare raw coordinate bits including signed zero, chained movement, wrapper freshness, independent public coordinate reads and non-cubes. Require fallback for unsupported sizes, true delegate identity evidence, and equivalent collision outcomes.
3. Villager gate iteration. Do not cache running status or skip a sensor. Preserve native order, live reads before each tick and a separate short-circuit pass. Use native terminal doStop, exercise late activation, early exit, memory retention/erasure and reentrancy. Verify at least one **actual registered** villager reaches this branch in an unscored ordinary C3, not just a synthetic child.
4. Profile only in separate cases: record full sampler source, two disjoint UTC windows, SHA-256 of the JFR before and after analysis, event weights and counts. Never confuse a sampled allocation site or blocked native frame with real CPU time. Compute direct game-thread allocation and process CPU from counter edges before relying on a hypothesis. A branch can lower sampled weight yet fail to improve measured wall latency.

## Replaying completed cases

Use each actual private run directory, not the sample names. Run the existing audit before describing pairs. The reducer rejects any attempt to rewrite differing results. The optional context view checks the canonical reducer again, shows all reported rows, and marks missing inputs explicitly.

    python -B bench/audit_persistent.py bench/runs/<timing-batch>
    python -B bench/describe_pairs.py bench/runs/<timing-batch> --before <baseline> --after candidate
    python -B bench/summarize_context.py bench/runs/<timing-batch> <baseline> --after candidate
    python -B bench/audit_fullqueue.py bench/runs/20261217T062848Z-6a5f031f

Profile decoders require a free JVM slot and do not launch the game:

    python -B bench/profile_owned_windows.py bench/runs/<profile-batch>
    python -B bench/profile_calls.py bench/runs/<profile-batch>
