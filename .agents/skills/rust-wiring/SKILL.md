---
name: rust-wiring
description: "Wire Rust components. Covers who constructs and owns state, dependency passing, module seams, refactoring structure, avoiding DI frameworks, and finding why a handler, worker or refresh does nothing."
---

# Connect the real execution path

## Trace before splitting

Start from the shipped entry point. Follow the actual subcommand, route, event subscription, exported function or scheduled job. Inspect cfg guards, constructors, default values and launch configuration. Trace back from the observable output too. Where the traces fail to meet is often the bug.

For each changed dependency identify who constructs it, which instance receives writes, who reads it, and who closes it. Two independently constructed caches with identical configuration are still different stores. A cloned handle may share state or copy a snapshot. Check its implementation.

## Choose the cheapest seam

| Pressure | First move | Escalate when |
| --- | --- | --- |
| Pure decision mixed with I/O | Pass values into a function | Several operations protect the same invariant, then give a type private state |
| Need deterministic time | Pass a timestamp into the decision | A long loop schedules work, then inject a clock or runtime timer |
| One local dependency | Pass a concrete reference | A second backend or real isolation need justifies a narrow trait |
| Long argument list | Group values that vary together | Different callers need different subsets, then split responsibilities |
| Large module | Move a cohesive private operation to a child module | Separate dependency, target or release constraints justify a crate |

## Worked repair — a refresh appears to do nothing

Suppose startup constructs a store for the UI, while a worker creates its own default store. Reusing the same type does not connect them. Construct the store once. For sequential code pass the same mutable reference. For independent tasks choose one owner receiving commands or an existing shared handle. Publish the new revision only after the write succeeds. Reconnect views by reading the current snapshot before waiting for changes, closing any read/subscribe gap with the store's revision mechanism.

Keep parsing, policy and I/O separable without manufacturing a layer per verb. A small binary can have main parse arguments and construct resources, run coordinate calls and a pure function decide transitions. Do not pass an entire application context to a function that only needs a path.

At startup, log once at info which components were constructed and with what effective configuration, redacted. A second store or a missing worker then shows up in the first lines of the log.

## Test

Exercise the production constructor with disposable resources. Trigger the public input and observe the normal reader. Check that the effect happens once, a failure reaches the caller, and dropping or restarting the owner leaves no duplicate subscription. A unit test that manually calls an otherwise unregistered handler cannot establish wiring.
