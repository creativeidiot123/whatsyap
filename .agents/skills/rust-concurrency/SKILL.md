---
name: rust-concurrency
description: "Rust threads and shared state: Mutex, RwLock, channels, atomics and memory ordering, deadlocks, lock scope, poisoning, Condvar, scoped threads, race conditions and loom."
---

# Reason about shared state and thread progress

## Name the indivisible step

Write the invariant as a sentence. For example, at most one thread may reserve the last seat. Identify the instant the operation takes effect. A locked read followed by a separately locked write still races. Use one critical section for check and transition, a conditional database update across processes, or a single command owner.

Prefer ownership transfer when work naturally belongs to one worker. For small shared in-memory mutations start with a mutex. RwLock needs a measured benefit and a starvation review. For scoped independent work consider scoped threads, accounting for creation costs.

## Lock discipline

- Keep guard lifetimes obvious with lexical blocks. Inspect temporaries in if let and match. Do not call unknown callbacks, drop reentrant objects, block on channels or perform slow I/O while holding a lock. Extract the old value and drop it outside when destruction can reenter.
- For multiple locks define one order including cleanup and callbacks. Avoid read-to-write upgrades unless the primitive explicitly supports the protocol. Recheck assumptions after releasing and reacquiring.
- Snapshot → compute → commit only if the revision still matches. Every conflicting mutation must advance that revision. Reject or recompute stale work within a bound. Do not replay external effects as part of this loop.
- Never log while holding a lock. Log overload symptoms such as a full queue, rejected work or a lock-wait timeout at warn, with queue depth and key.
- Treat poisoning as a warning about potentially interrupted invariants. Validate or rebuild state before reuse. Absence of poisoning is no soundness proof. With condition variables wait in a predicate loop and model shutdown as a state change.

## Atomics require a proof

A standalone metric may tolerate Relaxed. Publishing other data requires a documented synchronization relationship and safe access to that data. Identify the exact write a reader observes, who can reuse storage, and whether values can cycle back to the same representation. Stronger ordering cannot make a compound protocol atomic. Prefer a lock if the proof is unclear.

## Test

Force reader A to pause after snapshot, let B commit, then release A. Check the final invariant and absence of lost updates. Place test barriers outside locks needed by the other participant. Include receiver disconnect, queue full and worker panic. For small intricate algorithms use an existing Loom setup with modeled primitives and bounded exploration. Stress loops alone give weak evidence.
