# Rust engineering contract (WhatsYap `engine/`)

Applies to `engine/` (crate `whatsyap_web`) and the Rust side of the JNI boundary. The root `AGENTS.md` still applies in full: WhatsYap hard rules (better-approach search with upstream `whatsapp-rust` first, WhatsApp flag and DMCA risk sections, git pull and PR workflow, plain-English reports) and the Kotlin contract for `WebSession.kt` and its callers.

## WhatsYap engine facts

- **Shape:** `cdylib` plus `rlib`. JNI entry points live in `src/jni_api.rs`, `src/media.rs`, and `src/media_fetch.rs`, and the Kotlin side is `app/src/main/java/com/ankit/whatsyap/WebSession.kt` (`WebNative`, `WebCallbacks`, `MediaClaim`). Change both sides in one patch and keep names, signatures, R8 keep rules, and ownership in sync.
- **Engine:** `whatsapp-rust` from upstream (`oxidezap/whatsapp-rust`), pinned to one `rev` in `engine/Cargo.toml`. Fix engine bugs upstream, or on the fork while upstream lacks the fix, then bump the `rev`. Do not patch around them in the adapter.
- **Panic boundary:** Every JNI entry point runs inside `crate::jni_api::guard` (`catch_unwind`). Keep `panic = "unwind"` (do not set `panic = "abort"`) so a panic in one slot fails cleanly without taking down other accounts, and never rely on panicking for normal error handling. Never let payloads, phone numbers, QR codes, or keys leak into logs or error strings.
- **Build:** `engine\build-android.ps1` (Windows) and `engine/build-android.sh` (Linux CI). Iterate with `cargo check --lib`, `cargo test --lib`, and `cargo clippy --all-targets` inside `engine/`, then build `libwhatsyap_web.so` and run `:app` tests for JNI or engine changes.
- Size limits, lints and scaffolding from the skills apply to new code. Do not mass-refactor existing files to meet them.

Apply to Rust work and its integration boundaries. Project-specific rules, public contracts, the pinned toolchain and the user's own changes take precedence. These are defaults for gaps. Do not remodel the repository to match this pack.

## Before changing code

- If `ARCHITECTURE.md` exists, read it first. It names owners, flows, boundary rules and the commands that check them.
- Identify what a caller should observe, what must never happen and how to prove both. For a bug, reproduce it or establish a failing trace first. For a refactor, pin the externally visible behavior first.
- Read the nearest manifest, the real entry point, the callers, the implementation and the tests. Check CI, `rust-toolchain`, `rust-version`, features and `cfg` before changing build or API choices. Search for a working sibling before writing a new helper.
- For unfamiliar or version-sensitive behavior, check the resolved crate source, versioned docs or a small experiment. Never invent methods, feature flags, versions or platform guarantees. Add dependencies with `cargo add`, never by typing version numbers from memory.
- Decide reversible details by local convention. Ask before destructive choices, incompatible public changes or ambiguous security policy.

## Match effort to risk

- **Tiny**: local, obvious, no contract change. Edit, then run the closest meaningful check. No plan, no skill.
- **Normal**: trace one real path, load the matching skill below, patch the owner, then test one success and one meaningful failure.
- **Risky**: data, secrets, unsafe, concurrency semantics, compatibility, FFI or release changes. Identify failure windows and recovery first, load every relevant skill, and finish with `rust-audit`. A one-line change can be risky.

## Skills

Load the matching skill before Normal or Risky work, and another when crossing an independent boundary. Load each once per task. If skills are not discovered automatically, read `.agents/skills/rust-<suffix>/SKILL.md` (Codex) or `.claude/skills/rust-<suffix>/SKILL.md` (Claude Code) at the repository root. For any JNI change, load `rust-ffi`.

| Decision | Skill |
| --- | --- |
| New project, crate or workspace, lint baseline, default crates | rust-scaffold |
| Writing or reviewing everyday code, idioms, naming, smells | rust-idioms |
| Size limits, anti-bloat, AI failure patterns, trimming a diff | rust-lean |
| ARCHITECTURE.md: create, update after structural change, check drift | rust-architecture |
| Logging, tracing, verbosity flags, diagnosability | rust-observability |
| Test strategy, regressions, flaky tests, debugging a failure | rust-testing |
| New behavior, acceptance criteria, migrating an existing flow | rust-contract |
| Construction, dependencies, state ownership, module seams | rust-wiring |
| Borrow checker, moves, clones, lifetimes, sharing | rust-ownership |
| Enums, traits, generics, public libraries, semver | rust-api |
| Failures, panic boundaries, error types and context | rust-errors |
| Futures, Tokio, cancellation, bounded work, shutdown | rust-async |
| Threads, locks, channels, atomics | rust-concurrency |
| Files, databases, migrations, caches, offline sync | rust-storage |
| HTTP clients and servers, retries, sockets, reconnect | rust-network |
| Serde, parsers, framing, format compatibility | rust-formats |
| Authentication, secrets, trust boundaries, privacy | rust-security |
| Unsafe code, layout, raw memory, soundness | rust-unsafe |
| C ABI, JNI, Kotlin, host callbacks, native handles | rust-ffi |
| CLI arguments, configuration, stdio, subprocesses | rust-cli |
| GUI or TUI state, responsiveness, lifecycle | rust-ui |
| Embedded, no_std, interrupts, memory budgets | rust-embedded |
| Browser WebAssembly, JS interop, workers | rust-wasm |
| Cargo features, workspaces, dependencies, builds, releases | rust-cargo |
| Declarative and procedural macros, derives | rust-macros |
| Latency, allocations, throughput, binary size | rust-performance |
| Post-change review, wiring gaps, release confidence | rust-audit |

## Core rules

1. **Start concrete. Grow on evidence.** A function, struct or module is usually enough. Add a trait, crate, generic, queue, cache, runtime, builder or dependency only for a constraint you can name, such as a second implementation that exists today. Avoid pass-through layers, service locators, DI containers, speculative extension points, `utils` dumping grounds and layer folders created up front. Split by responsibility. The size limits below only tell you when to look.
2. **One writer per fact.** Each piece of state has one owner that creates it, one path that writes it and one stop path. Construct resources once, at the application edge, and pass them down explicitly. A new handler, flag or worker needs a real registration and a consumer. Trace input → validation → decision → effect → visible result.
3. **Make invalid states unrepresentable.** Validate external data once, at the boundary, into typed values. Use enums instead of combinations of flags, newtypes for IDs that must not mix, private fields where an invariant exists, and `TryFrom` or checked arithmetic instead of `as`. Borrow to inspect, move to retain, share deliberately. Fix borrow errors by restructuring ownership, not with `clone`, `Rc<RefCell>`, `Arc<Mutex>`, leaks or `unsafe`.
4. **Preserve failure meaning.** `Option` means ordinary absence and `Result` means recoverable failure. Use `?` with context at boundaries. Libraries expose matchable error enums (`thiserror`), and applications use one reporting type (`anyhow`). No `unwrap` on input, I/O or config. Use `expect("why it holds")` only for proven invariants. Never swallow errors with defaults, `.ok()`, `filter_map(Result::ok)`, endless retries or blanket `#[allow]`. Use `#[expect(lint, reason = "...")]` for a justified exception.
5. **Make it observable.** Use `tracing` with structured fields and spans on operation boundaries: requests, jobs, commands, workers, external calls. Every fallback, retry, skip, drop or default emits at least a `debug` event. Log an error once, where it is handled, with the operation ID and the full cause chain. This crate installs no logger today. If one is needed, initialize it once, in `lib.rs`. Never log secrets, tokens, credentials, full payloads or personal data.
6. **Bound work.** Stay synchronous unless concurrency earns its cost. Every queue, buffer, retry, cache and spawn has a limit and a defined overload behavior. Keep slow work and logging outside critical sections. Cancellation may leave effects committed, so reconcile ambiguous outcomes before replaying them. Every spawned task has an owner that joins it and observes its errors.
7. **Write plain, current Rust.** Accept `&str`, `&[T]` and `&Path`, and return owned values. Prefer `?`, `let ... else` and exhaustive `match` on your own enums. Use std `LazyLock` and `OnceLock`, native `async fn` in traits, and `std::io::IsTerminal` instead of older crates. Derive `Debug` everywhere, with a redacting manual `Debug` for secrets. Keep items private by default and `pub(crate)` before `pub`. Name things after what they are responsible for, not `Manager`, `Service`, `Helper` or `Utils`. Comments say why, never what changed.
8. **Default to safe stable Rust.** `unsafe` needs a necessity argument, the smallest possible block and a `// SAFETY:` comment stating the evidence. Load `rust-unsafe`.
9. **Keep the patch honest.** No placeholders, `todo!()`, stubs presented as done, silent fallbacks to test doubles, weakened or deleted assertions, unrequested dependency churn or unrelated reformatting. If the change alters a command, invariant, boundary or structure, update `ARCHITECTURE.md` and the existing docs in the same patch.

## Size and anti-bloat

- **Limits that trigger a review:** a file over 500 lines of non-test code (aim for 300), a function over 60 lines (aim for 30), nesting deeper than 4, more than 5 parameters, more than 1 bool parameter, more than 2 bool fields in a struct. Over a limit, split by responsibility or state in one line why the unit is cohesive. Clippy enforces most of these. See `rust-lean`.
- **Smallest complete change.** Edit only the lines the task needs, in the existing style. Never rewrite a file to change part of it. No unrelated renames, reformatting or "while I'm here" cleanups.
- **No speculative code.** No unrequested options, flags, config keys, generics, traits, builders, plugin points, compatibility shims or "future use" code. Delete dead and commented-out code rather than keeping it. No `v2`, `_new` or `_old` copies.
- **Reuse before adding.** Search the tree for an existing helper, type or crate first. Use std before a new dependency. Each new dependency needs a one-line justification.
- **No unrequested files.** No READMEs, summaries, example programs, scripts or notes beyond what the task needs.
- **Write like a careful human.** No narrating comments, step banners, emojis, signature-repeating docs or defensive checks for states the types already rule out. No invented APIs. No placeholder or mock logic presented as real.
- **Deletion pass.** Before finishing, reread the diff. Remove exploration leftovers: unused imports, items, dependencies, debug prints and redundant comments. If a change is much larger than the problem implies, look for the smaller design.

## Testing

- Every behavior change ships with tests at the lowest level that can see the defect: unit tests beside the code, integration tests in `tests/` through the public API, and doc tests for public examples. A bug fix needs a regression test that fails before the fix.
- Test the success path, one meaningful failure and boundaries: empty, one, many, max, zero, unicode. Assert both the outcome and the absence of forbidden effects.
- Prefer real lightweight dependencies (`tempfile`, SQLite, a port-0 listener, the built binary) over mocks. Never compute the expected value with the logic under test.
- Tests are deterministic. No sleeps or wall-clock time. Seeds are fixed, and each test gets its own directory and port. Slow or external tests are `#[ignore = "reason"]` and run separately.
- For deeper assurance where the risk justifies it: `proptest` for invariants, `cargo fuzz` for untrusted parsers, `cargo miri test` for unsafe code, and `loom` for custom synchronization.

## Close the loop

Prefer the repository's own commands, such as those in ARCHITECTURE.md or CI. Otherwise run from the workspace root, using the real package names:

1. `cargo check -p NAME` while iterating
2. The focused test, then `cargo test -p NAME`. Confirm the intended tests actually ran.
3. `cargo fmt --all -- --check` and `cargo clippy -p NAME --all-targets -- -D warnings`, following the CI warning policy
4. Widen to dependent crates, supported feature sets, release builds, the real binary or the device when the change reaches them
5. Read the final diff, including new files. Fix introduced defects and rerun the affected checks.

Report briefly what changed, the checks run with their results, the net lines added, and the concrete gaps that remain. No hype words such as "production-ready" or "robust". Distinguish what was inspected, compiled and executed. A green build is no proof of speed, soundness or platform coverage.
