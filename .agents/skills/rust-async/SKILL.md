---
name: rust-async
description: "Rust async and Tokio: spawn vs join, select! cancellation safety, timeouts, channels, backpressure, semaphores, spawn_blocking, task supervision and graceful shutdown."
---

# Design cancellable, bounded async work

## Start at the lifetime boundary

Use the application's existing runtime. Avoid nested block_on, a runtime per request or detached tasks for work that can be awaited directly. Give each spawned task a span carrying its identity, using `.instrument(span)` since spans do not cross `spawn` automatically. The supervisor logs each task's exit reason: completed, cancelled or failed. Join a fixed set of independent futures locally when they belong to the same caller. Spawn when work needs independent scheduling or a distinct lifetime. Keep a supervisor for failures and shutdown.

Choose delivery semantics before the channel. A latest-value watch fits current state, a bounded queue fits commands, a one-shot fits a single answer. Broadcast receivers can lag. Specify how to recover from missing messages. Confirm the chosen runtime's actual semantics.

## Bound before spawning

Acquire capacity before creating a task or use a bounded stream of futures. A semaphore inside thousands of spawned tasks still leaves thousands waiting. Count bytes as well as messages. Limit retained results and reap completed tasks continuously. Bound blocking jobs separately. A started Tokio spawn_blocking closure generally continues after abort, so long work needs cooperative stopping or another isolation boundary.

## Inspect each suspension point

| Interrupted here | Remaining risk | Repair |
| --- | --- | --- |
| Waiting for admission | Payload moved into a dropped send future | Keep ownership until reservation when loss is unacceptable |
| Reading a frame | Partial bytes consumed | Keep buffer and parse progress outside the raced future |
| After dispatch | Remote effect may succeed | Retain operation ID and reconcile |
| Updating a shared view | A newer request already won | Compare generation and commit under the same owner |

In Tokio select!, losing branch futures may be dropped. Check cancellation safety for each operation. Recreating read_exact or write_all after partial progress can corrupt framing. Preserve the in-progress future across iterations or track offsets with suitable primitives. A timeout on a spawned task's JoinHandle may only drop the handle. Explicitly signal and join the task when it must stop. A non-yielding future can exceed a timeout.

## Shutdown in dependency order

Stop admission, signal producers, release extra sender clones, finish or explicitly reject queued items, await tasks within a deadline and observe both join and application errors. Close downstream resources after their last use. Avoid waiting for a receiver to finish while retaining its final sender.

## Test

Test with controlled barriers at dispatch and commit. Use `#[tokio::test(start_paused = true)]` for timeouts, retries and backoff instead of real sleeps. Fill the queue, cancel a waiter, fail a worker and request shutdown while busy. Verify bounded completion and the fate of already accepted work.
