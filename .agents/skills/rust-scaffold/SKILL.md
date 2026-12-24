---
name: rust-scaffold
description: "Start a new Rust project, crate or workspace. Covers layout, Cargo.toml lints, edition, MSRV, default crate choices (thiserror, anyhow, clap, tokio, axum, sqlx), a thin main and CI."
---

# Start a Rust project small and let it grow

Use this guide for a new project, a new crate, or a project that has no baseline yet. In an existing project, keep its layout, stack and lint policy. Only add what is missing.

## Grow the shape when there is evidence

| Stage | Shape | Move on when |
| --- | --- | --- |
| Start | One package: thin `main.rs` plus `lib.rs` with modules named after concepts | Never for size alone |
| Second binary or proc macro | Workspace with flat `crates/<name>` siblings | Each crate has its own dependency set, target or release cycle |
| Published library | Separate crate with its own semver policy and docs | Outside users exist |

Keep logic in `lib.rs` so integration tests and future binaries can call it. Do not create layer folders such as `models/`, `services/`, `controllers/` or `utils/` up front. Do not add repository traits per table, DI containers, in-process event buses, ports-and-adapters layers or plugin systems until a second real implementation or a hard isolation need exists.

## Thin entry point

```rust
use std::process::ExitCode;

fn main() -> ExitCode {
    let args = Args::parse();
    init_logging(args.verbose, args.quiet); // see rust-observability
    // Runtime and config are also set up here and nowhere else.
    match run(args) {
        Ok(()) => ExitCode::SUCCESS,
        Err(err) => {
            eprintln!("error: {err:#}");
            ExitCode::FAILURE
        }
    }
}

fn run(args: Args) -> anyhow::Result<()> {
    let store = app::Store::open(&args.db)?; // construct each resource once
    app::execute(&store, args.command)       // library code, testable without the binary
}
```

Libraries never install a logging subscriber, build a global runtime or read the process environment on their own. The binary passes these in.

## Manifest baseline

```toml
[package]
name = "app"
version = "0.1.0"
edition = "2024"
rust-version = "1.88"   # lowest version CI really builds; edition 2024 needs 1.85, let chains need 1.88
publish = false         # remove for a crate you intend to publish

[lints.rust]
unsafe_code = "deny"    # override per module with #[expect(unsafe_code, reason = "...")] when FFI requires it

[lints.clippy]          # default groups stay on; these restriction lints add value
undocumented_unsafe_blocks = "warn"
allow_attributes_without_reason = "warn"
dbg_macro = "warn"
todo = "warn"
unwrap_used = "warn"
too_many_lines = "warn"            # size limits, see rust-lean
excessive_nesting = "warn"
fn_params_excessive_bools = "warn"
struct_excessive_bools = "warn"
```

For a workspace, put `[workspace.package]`, `[workspace.dependencies]` and `[workspace.lints]` in the root manifest, set `resolver = "3"` there, and use `x.workspace = true` in members. Add `clippy.toml` with `allow-unwrap-in-tests = true` and the size thresholds from `rust-lean`: `too-many-lines-threshold = 60`, `too-many-arguments-threshold = 5`, `excessive-nesting-threshold = 4`, `max-fn-params-bools = 1` and `max-struct-bools = 2`. Treat `pedantic` as an opt-in for published libraries, then use `#[expect]` for the specific lints you disagree with. Commit `Cargo.lock`. Keep the default release profile until a measurement justifies changing it. Pin `rust-toolchain.toml` only when reproducible builds matter, and then include the `rustfmt` and `clippy` components.

## Default stack when the project has not chosen

Add dependencies with `cargo add NAME` (or `cargo add NAME --no-default-features -F feat`) so the resolver picks a real current version. Never type version numbers from memory. Add each crate only when the first feature needs it.

| Need | Default | Notes |
| --- | --- | --- |
| Library errors | `thiserror` | A matchable enum per crate boundary |
| Application errors | `anyhow` | Use one application error crate only |
| CLI arguments | `clap` with `derive` | |
| Serialization | `serde` with `derive`, plus `serde_json` or `toml` | |
| Logging | `tracing`, plus `tracing-subscriber` with `env-filter` in the binary only | `json` feature for services |
| Async runtime | `tokio` with only the features in use | Only when there is real concurrent I/O |
| HTTP server | `axum` with `tower-http` for timeouts, limits and tracing | |
| HTTP client | `reqwest` with rustls, or `ureq` for small synchronous tools | |
| Database | `sqlx` for async SQL servers, `rusqlite` for embedded SQLite | |
| Data parallelism | `rayon` | CPU-bound batches only |
| Tests | `proptest` for invariants, `insta` for large stable outputs, `tempfile` | |
| Benchmarks | `criterion` or `divan` | |
| Supply chain | `cargo deny check` in CI | Advisories, licenses, duplicates |

## Test and CI baseline

Run these in order and fail on the first error. Add only what the project needs.

1. `cargo fmt --all -- --check`
2. `cargo clippy --workspace --all-targets --locked -- -D warnings`
3. `cargo test --workspace --locked`
4. `cargo doc --no-deps` with `RUSTDOCFLAGS=-D warnings`, for libraries
5. A build on the declared `rust-version`, and on each supported feature set or target where they differ

Before handing over, build and run the real binary once with a realistic invocation.
