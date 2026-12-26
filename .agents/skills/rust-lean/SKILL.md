---
name: rust-lean
description: "Keep Rust code small and lean: file, function and argument size limits, anti-bloat, dead code, dependency weight, and a checklist of AI coding failure patterns. Use when writing, reviewing or trimming code."
---

# Keep code small, direct and reviewable

Every line costs reading, compiling and maintenance. The best change is the smallest one that fully solves the problem and stays easy to delete. The limits below trigger a review, not a mechanical split. When one is exceeded, look for mixed responsibilities and split along them. If the unit is genuinely cohesive, such as one state machine `match`, a table or generated code, keep it and add a one-line reason.

## Size budgets

| Unit | Aim | Review above | Usual repair |
| --- | --- | --- | --- |
| File (non-test code) | 300 lines | 500 | Move a cohesive private operation into a child module |
| Unit tests in a file | Fewer lines than the code | 300 | Move to `foo/tests.rs` with `#[cfg(test)] mod tests;` |
| Function body | 30 lines | 60 (clippy counts code lines) | Extract a named step or a pure decision function |
| Nesting depth | 2 | 4 | Early return, `let ... else`, `?`, or extracting the loop body |
| Parameters | 3 | 5 | A struct for values that travel together |
| Bool parameters | 0 | 1 | An enum |
| Bool fields per struct | 1 | 2 | An enum of states |
| Trait methods | 1 to 3 | 5 | Split by caller need, or use a concrete type |
| `lib.rs` and `main.rs` | Module declarations and wiring | 150 | Move logic into modules |
| New dependency | 0 | 1 per change | std, or a crate already in the tree |

## Enforce mechanically

Add this to `clippy.toml`:

```toml
too-many-lines-threshold = 60
too-many-arguments-threshold = 5
excessive-nesting-threshold = 4
max-fn-params-bools = 1
max-struct-bools = 2
```

Add this under `[lints.clippy]` in Cargo.toml: `too_many_lines`, `excessive_nesting`, `fn_params_excessive_bools` and `struct_excessive_bools`, each set to `"warn"`. In an existing project, enable them for new code first and do not mass-refactor. Clippy has no file-length lint, so list the largest files with one of these:

```bash
find . -name '*.rs' -not -path '*/target/*' -print0 | xargs -0 wc -l | sort -rn | head -15
```

```powershell
Get-ChildItem -Recurse -Filter *.rs | Where-Object FullName -notmatch '\\target\\' | ForEach-Object { '{0,6} {1}' -f (Get-Content $_.FullName).Count, $_.FullName } | Sort-Object -Descending | Select-Object -First 15
```

Find unused dependencies with `cargo machete` if it is installed. Do not install tools unasked.

## Anti-bloat rules

- Solve the stated problem only. No unrequested options, config keys, feature flags, CLI flags, generic parameters or extension points.
- Reuse before writing. Search for an existing function, type or crate in the tree first. Two near-identical functions are a defect, but tolerate a third copy before abstracting.
- Delete instead of keeping. No commented-out code, no `#[allow(dead_code)]` for "future use", no `_`-prefixed parameters kept for an imagined caller, no `v2`, `_new` or `_old` copies, and no compatibility shims for code with no external users.
- One way to do each thing. Do not keep the old path and the new path both alive after a migration completes.
- Prefer data over code. A `match` or a `const` table beats a hierarchy of types for a fixed set of cases.
- Do not wrap std or a crate in a thin module that only renames calls.
- New files need a reason. Do not create unrequested READMEs, summary docs, example programs, scripts or notes.

## AI failure patterns to refuse

| Pattern | Do instead |
| --- | --- |
| A trait, factory, builder or generic for one concrete use | The concrete type or a function |
| Comments narrating code (`// Create a vector`), step banners, docs that repeat the signature, emojis | No comment, or one line explaining why |
| Defensive checks for states the types already prevent, and validation repeated at every layer | Validate once at the boundary and trust the types |
| `unwrap_or_default()`, `.ok()` or catch-alls that turn failures into silent success | Propagate the error or handle the specific case |
| Invented methods, crates, feature flags or versions | Check docs or source, and use `cargo add` |
| Rewriting a whole file to change a few lines, or reformatting and renaming unrelated code | A minimal diff in the existing style |
| Placeholders such as "in a real app...", mock data, `todo!()` or hard-coded fake results | A real implementation, or say plainly what is missing |
| Tests that mirror the implementation, mock everything, assert nothing meaningful, or were edited until they pass | Tests of observable behavior with an independent oracle |
| `#[ignore]` on a failing test, loosened assertions or a raised timeout to get green | Fix the cause, or report the failure |
| Sprinkled `clone()`, `Arc<Mutex<_>>`, `Box<dyn Error>`, needless `async` and `pub` | The ownership, error and visibility rules in AGENTS.md |
| `info!` logs on every line, leftover `println!` or `dbg!` | The level table in rust-observability |
| Vague names such as `data`, `result`, `temp`, `handle_stuff`, `process`, `Manager` or `Helper` | A name for the domain responsibility |
| Claims like "production-ready", "blazingly fast" or "fully tested" without evidence | Report the checks actually run |

## Deletion pass before finishing

Reread the diff and remove anything added during exploration: unused imports, functions, types, parameters, dependencies, debug output, scaffolding and redundant comments. Report the net lines added. If a change adds much more code than the problem implies, look for the smaller design before handing it over.

## Test

Run `cargo clippy --all-targets` with the size lints, the file-size command and the project's tests. No new file or function should exceed its review threshold without a stated reason. Every new public item should have a real caller. After the deletion pass, check that the diff contains only lines that serve the request.
