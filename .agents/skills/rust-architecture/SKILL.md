---
name: rust-architecture
description: "Create, update or check ARCHITECTURE.md (init, update, check). Use after adding, moving or removing crates, modules, entry points, state owners or boundary rules, or to detect architecture drift."
---

# Maintain ARCHITECTURE.md as a checked map of the code

`ARCHITECTURE.md` at the repository root is a short, accurate map for the next human or agent. It records what stays true across many changes: shape, owners, flows, boundary rules and the commands that verify them. It is not a file listing, a changelog or a design essay.

Pick the mode from the request: `init`, `update` or `check`. Without an argument, use `check` when the file exists and `init` when it does not.

## init: write it from evidence

1. Read the workspace manifest, `cargo metadata --no-deps --format-version 1`, each binary's `main`, route or command registration, scheduled jobs, the top-level modules and CI.
2. Fill the template below only with facts you verified. Put open questions in an Unknowns list for the user. Do not guess.
3. Every boundary rule must have a command that checks it. Run each command and paste only rules that pass today. Record a violation as a known issue instead.
4. Keep it under about 150 lines. Name modules and concepts, not every file.

## update: keep it in step with the code

Run this in the same patch as any change that adds, removes or moves a crate, top-level module, entry point, state owner, store, external integration, background worker, boundary rule or project command. Edit only the affected sections. Add a dated one-line Decisions entry when a choice constrains future work. Skip updates for changes inside a module that do not alter its responsibility.

## check: detect drift

Run every command in the Commands and Rules sections. Confirm every path in the Map exists, every entry point is still registered and every named owner still constructs its state. Compare the module list against `cargo metadata` and `src/`. Report drift as file, claim and reality. Fix the document. Change code only if the user asks, because a broken rule can be a real design regression for the user to decide.

## Template

```markdown
# Architecture

## Purpose
Two or three sentences: what the system does, for whom, and its main constraint.

## Commands
| Task | Command |
| --- | --- |
| Build | `cargo build --workspace` |
| Test | `cargo test --workspace` |
| Lint | `cargo clippy --workspace --all-targets -- -D warnings` |
| Run locally | `RUST_LOG=app=debug cargo run -p app -- serve` |
| Check architecture | the commands in Rules |

## Map
| Path | Responsibility | Owns |
| --- | --- | --- |
| crates/app/src/main.rs | Parse config, construct resources, start runtime | Process lifetime, logging setup |
| crates/core/src/orders | Order state transitions, pure | Order invariants |

## Entry points
Binaries, routes, subcommands, jobs and exported FFI functions, with the file where each is registered.

## Flows
2 to 5 key paths: input → validation → decision → effect → visible result, naming the modules involved.

## State and data
Each authoritative fact, its single writer, its store and its schema or migration location.

## Rules
Each rule has a check that prints nothing when it holds.
- core has no I/O dependencies:
  `cargo tree -p core -e normal --prefix none | grep -E "^(tokio|reqwest|sqlx) "`
- Only main constructs the store:
  `grep -rn "Store::open" crates --include=*.rs | grep -v main.rs`

## Cross-cutting
Errors, logging and tracing setup, configuration precedence, concurrency model, test layout.

## Invariants
Things that must never happen, with the test that guards each one.

## Decisions
- 2026-12-14: SQLite over Postgres because the app is single-user offline. Revisit if multi-user sync lands.

## Unknowns
```

## Test

After any mode, run the Commands table and every Rules check, and confirm each path link resolves. The document is correct only if a reader can follow one flow from its entry point to its effect, using only the file and the code it names.
