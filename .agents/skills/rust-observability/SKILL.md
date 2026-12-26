---
name: rust-observability
description: "Rust logging and tracing: subscriber setup, RUST_LOG, -v and -q flags, spans, structured fields, log levels, error logging, redaction, JSON logs and panic hooks. Use to make code easy to debug."
---

# Make every operation debuggable from its logs

Goal: diagnose a failure from the logs alone, without a rerun. That means knowing which operation ran, for which IDs, which branch it took, the outcome, how long it took and the error chain. Keep a project's existing logging stack. Otherwise use `tracing`.

## Wire it once

- Libraries and modules only emit events and spans. Only the binary installs a subscriber, and it does so first thing in `main`. Never call `init` in library code or tests that share a process. Use `try_init`.
- Filter with `RUST_LOG` through `EnvFilter`. Default to `info` for your own crates and `warn` for dependencies. Write logs to stderr so stdout stays clean for program output.
- CLIs map `-v`, `-vv` and `-q` onto levels, and `RUST_LOG` overrides them. Services add a `--log-format json` option or a config switch for production. TUIs log to a file, because terminal output corrupts the screen. Keep the `tracing-appender` guard alive until exit.
- Platform sinks: on Android use the existing logcat bridge, on wasm a console layer plus `console_error_panic_hook`, on embedded `defmt`. Install a panic hook that logs location and message through `tracing`, then calls the previous hook.

```rust
use tracing_subscriber::{EnvFilter, fmt};

fn init_logging(verbose: u8, quiet: bool) {
    let default = match (quiet, verbose) {
        (true, _) => "warn",
        (false, 0) => "info",
        (false, 1) => "debug",
        _ => "trace",
    };
    let filter = EnvFilter::try_from_default_env().unwrap_or_else(|_| EnvFilter::new(default));
    fmt().with_env_filter(filter).with_writer(std::io::stderr).init();
}
```

## What to log at each level

| Level | Use for | Volume |
| --- | --- | --- |
| error | An operation failed and someone must act. Log once, where it is handled. | Rare |
| warn | Degraded but continuing: retry, fallback, slow call, dropped item, near-limit queue | Rare |
| info | Lifecycle and milestones: startup with redacted effective config, listen address, job finished with counts and duration, shutdown reason | A few lines per operation |
| debug | Decisions and branches taken, state transitions, external call summaries with status and duration | Per operation |
| trace | Per item and per iteration detail, sizes, intermediate values | Off by default |

## Write events that answer questions

- Use structured fields and a stable message: `info!(job_id, rows = batch.len(), elapsed_ms, "import finished")`. Keep variable data in fields. Do not interpolate values into the message text.
- Put a span on each operation boundary: request handler, job, command, worker loop, external call. Use `#[instrument(skip_all, fields(user_id = %req.user_id))]`. `skip_all` keeps secrets and large arguments out, and then you add the fields you need. Do not instrument tiny hot functions.
- Spans do not follow `tokio::spawn` on their own. Attach one with `.instrument(span)` or `.in_current_span()`.
- Log an error once, at the layer that decides what happens next, including the full chain (`{err:#}` with anyhow) and the operation ID. Intermediate layers add context with `?` and do not log.
- Every new branch that drops, retries, falls back, skips or defaults must emit at least a `debug` event saying so. Silent fallbacks are the hardest bugs to find.
- Log a loop's outcome as one aggregate event, not one event per item at info level or higher.

## Never log

Tokens, passwords, keys, session cookies, full request or response bodies, or personal data. Log IDs, sizes, counts, status codes and hashes instead. Wrap secrets in a type whose `Debug` prints a redaction marker. Field expressions run only when the level is enabled, but `#[instrument]` without `skip_all` records every argument's `Debug`.

## Test

- In tests, initialize with `fmt().with_test_writer().try_init()` so output appears only for failing tests.
- Force one failure path and check that exactly one error event appears, carrying the operation ID and the cause. Seed a synthetic secret marker and confirm it never appears in the output.
- Run the real binary with `RUST_LOG=debug`. The log should read as a step-by-step story of one operation.
