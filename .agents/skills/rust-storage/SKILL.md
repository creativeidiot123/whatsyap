---
name: rust-storage
description: "Rust persistence: databases (sqlx, rusqlite), transactions, migrations, atomic file writes, fsync, caches, offline queues, sync cursors and crash recovery."
---

# Protect durable state and synchronize safely

## Establish the durability promise

Find all readers and writers, schema versions, startup paths, backup/restore and old clients. State what survives a task failure, process crash or power loss. A successful buffered write alone establishes none of the stronger guarantees.

## Pick the relevant mechanism

- **Database.** Keep related changes and checkpoint in one transaction. Enforce uniqueness and conditional updates where competing writers meet. Check affected row counts. Avoid a remote call inside a transaction. Review connection-local settings, pool limits and actual query plans for large paths.
- **File.** For replacement, create a unique temporary file securely in the destination directory, apply appropriate permissions, write fully, flush and sync as required. Use replacement semantics supported by the target filesystem. Sync directory metadata when required and supported. Handle failure before and after rename separately. Atomic visibility and power-loss durability are separate claims. Concurrent writers still need coordination.
- **Cache.** Include identity and all value-changing dimensions in the key. Bound bytes, age and churn. Invalidate or version on commit. Prevent a late fill resurrecting invalidated data. Verify eviction cannot destroy pending work. Avoid caching if a cheap calculation suffices.

Log each migration's start and finish with from and to versions, row counts and duration at info. Log an affected-row count that does not match the expectation at warn. Never log stored values.

## Upgrade without losing data

Test a fresh install and actual older fixtures through supported upgrade paths. Prefer additive changes during mixed-version operation. Backfill in restartable units with stable ordering. Verify row counts, foreign keys, uniqueness, defaults and semantic values before removing old fields. Check lock duration and free disk space. If downgrade cannot read the result, describe restore or roll-forward before destructive work. Never interpret an unreadable database as empty.

## Offline mutation failure windows

| Failure | Required evidence |
| --- | --- |
| Before local commit | No visible successful write or orphan queue entry |
| After local commit before send | Pending intent can be rediscovered if durability was promised |
| Server accepted, local acknowledgement lost | Stable ID allows deduplication or status lookup, otherwise expose uncertainty |
| After acknowledgement, before refresh | Older snapshots cannot overwrite a newer confirmed revision |

For incremental reads, advance the cursor with the applied records. Include a deterministic tie breaker and scope cursors to the account and query. Verify duplicate pages, tombstones, interrupted updates and account changes using a reopened real store.

## Test

Use a real temporary store: a `tempfile` directory, file-backed SQLite or a disposable database. Inject a failure between steps, drop the handle, reopen and assert the exact contents. Run every migration from each supported historical fixture. Never treat an empty result from an unreadable store as success.
