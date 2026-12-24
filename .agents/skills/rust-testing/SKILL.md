---
name: rust-testing
description: "Rust test strategy and debugging: unit, integration and doc tests, regression tests, proptest, fuzzing, snapshots, Miri, flaky tests, deterministic time, nextest and coverage."
---

# Test deeply where risk lives, cheaply everywhere else

Prefer few tests that would catch a real regression over many that restate the code. A suite stays fast, deterministic and trusted only if it is designed for that.

## Decide what each change needs

| Change | Minimum evidence |
| --- | --- |
| Tiny local fix | Closest existing test still passes, plus one assertion for the fixed case |
| New behavior | One success path, one meaningful failure, and boundaries: empty, one, many, max, zero, unicode |
| Bug fix | A regression test that fails before the fix for the reported reason |
| Refactor | Existing behavior pinned first. Tests must not change unless they asserted internals. |
| Risky change (data, concurrency, unsafe, security, format) | Add the specialist test from that skill: reopen store, forced interleaving, Miri, denial test, golden bytes |

## Place tests at the lowest level that can see the defect

| Defect | Test and oracle |
| --- | --- |
| Invalid transition | Table of inputs, expected state and forbidden effect |
| Algorithm | Independent simple model over small inputs, plus boundary values |
| Parser | Historical fixtures, truncation and bounded malformed inputs |
| Registration or wiring | Actual production constructor and public trigger, observe normal consumer |
| Transaction or migration | Real temporary store, fail midway, reopen and inspect contents |
| Race | Controlled barrier, reordered completion, invariant after joining |
| CLI or binding | Start the binary or invoke the host binding and inspect external outputs |

- Unit tests go in `#[cfg(test)] mod tests` next to private logic. Integration tests go in `tests/` against the public API. Each `tests/*.rs` file is a separate binary, so once there are several, group them as modules under `tests/it/main.rs`. Doc examples are tests too, so keep them runnable.
- Use real lightweight dependencies: `tempfile` directories, in-memory or file SQLite, a local listener on port 0, the built binary. Fake only at process or network boundaries you do not control. Do not mock internal calls or assert call order.
- Write table-driven tests with named cases for transitions and validation. Name tests after the behavior, such as `rejects_expired_token`. Match error variants with `matches!`, not by comparing strings, unless the text is the contract.
- Assert the outcome and the absence of forbidden effects: no duplicate row, no file left behind, no secret in the logs. Never compute the expected value with the code under test's own logic, and never assert that a constant equals its literal.

## Go deeper only where it pays

| Tool | Use when |
| --- | --- |
| `proptest` | An invariant holds for all inputs: round trip, conservation, ordering, idempotence. Commit the regression files. |
| `cargo fuzz` | Parsers or decoders of untrusted bytes |
| `insta` snapshots | Large stable structured output. Review every diff and never bulk-accept. |
| `loom` | Small custom synchronization primitives |
| `cargo miri test` | Any `unsafe` code path that can run under Miri |
| `cargo llvm-cov` | Finding untested branches in changed code. Coverage is not a percentage target. |
| `cargo mutants` | Checking that tests for critical logic actually fail when that logic changes |

## Keep it fast and deterministic

- Avoid sleeps and wall-clock time. Inject time, or use `tokio::time::pause` and `#[tokio::test(start_paused = true)]`. Wait on readiness signals rather than delays.
- Seed every randomness source and print the seed on failure. Give each test its own directory, port and environment. Never mutate process-global environment variables in parallel tests.
- Keep the default `cargo test` run fast. Mark slow or external tests with `#[ignore = "needs docker"]` and run them in a separate CI step with `-- --ignored`. `cargo nextest run` adds per-test process isolation and is faster on large suites. Use it if the project already does.
- Capture logs with `tracing_subscriber::fmt().with_test_writer().try_init()` so failures explain themselves.

## Debug a failure efficiently

Capture the exact command, toolchain, target, features, seed and environment. Reduce to the smallest case that still crosses the real failure boundary. Compare against a working sibling. Trace the first wrong state, not the final symptom. Rerun with `RUST_LOG=debug` and `RUST_BACKTRACE=1`.

Find tests with `cargo test -p NAME -- --list`. Narrow with `--test TARGET` and a full name plus `-- --exact`. For flakes, compare the normal run with `-- --test-threads=1` and repeat the single test in a loop. A filter that matches zero tests, or a compile error elsewhere, proves nothing.

## Test

Run the focused test, then its neighbors and the package suite under normal settings. Confirm the expected count ran and nothing was silently ignored or feature-gated out. State what the host suite cannot exercise, such as device, browser, release-only or unsafe behavior outside Miri.
