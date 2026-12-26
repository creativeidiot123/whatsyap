---
name: rust-performance
description: "Rust performance: profiling, benchmarks (criterion, divan), allocations, cloning, collections, hashing, lock contention, async overhead, binary size and build time."
---

# Measure the limiting resource

## Define the comparison

Choose the user-visible metric and one guardrail. Examples include time to first useful frame with peak memory, or sustained throughput with tail latency. Fix input size and distribution, build profile, target, toolchain, hardware and concurrency. Keep a correctness oracle. Separate cold starts from warmed runs.

Measure the real path first using release-equivalent settings. Record repeated runs and variation. Separate queue wait, CPU, I/O, synchronization and downstream time. If the limiting factor is unknown, collect a profile, trace or allocation count before changing representation.

## Match the fix to evidence

| Evidence | First experiment | Regression to watch |
| --- | --- | --- |
| Repeated linear lookups | Index once or sort and merge | Construction cost, ordering and memory |
| Allocation churn | Borrow, move, reuse or reserve a bounded estimate | Retaining a peak-sized buffer forever |
| High resident memory | Inspect live owners, queued bytes and shared slices | Extra copies from shortening lifetimes |
| Lock contention | Shorten the critical section or partition by independent key | Cross-key invariants and fairness |
| Excessive syscalls or JNI calls | Buffer or batch with a flush rule | Added latency and unreported final writes |
| Allocator-heavy multithreaded service | Try `mimalloc` as the global allocator | Memory footprint and platform build support |
| Large futures held across await | Measure with `size_of_val` and box the large state | Extra allocation per task |
| Large binary or slow build | Inspect dependency features and generic instantiations | Runtime regression, diagnostics and compatibility |

Put spans with durations on the measured path at debug level so traces show where the time goes. Never log per item inside the hot loop.

Change one cause at a time. A faster hasher can weaken resilience to adversarial keys. An unbounded cache converts CPU cost into memory growth. A concurrency increase can make queueing worse. SIMD or unsafe requires both a measured remaining bottleneck and a safe fallback where applicable.

## Test

For microbenchmarks isolate setup only when excluded from the metric. Use representative inputs and consume outputs to avoid optimizing away work. Check tiny and large workloads. Re-run the end-to-end comparison, including the guardrail and output equivalence. Report baseline, result, units, variation and environment. If results overlap the noise, call them inconclusive. Remove unjustified complexity.
