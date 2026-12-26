---
name: rust-idioms
description: "Write or review everyday Rust code. Covers signatures, naming, iterators, conversions, modern std features that replace old crates, code smells such as unwrap, clone and Rc<RefCell>, and comments."
---

# Write plain, idiomatic, current Rust

Match the surrounding code first. These are defaults for new code and for lines you are already changing. Do not sweep a codebase to apply them.

## Signatures

- Accept the most general borrow the body needs: `&str`, `&[T]`, `&Path`, `&mut impl Write`. Never `&String`, `&Vec<T>` or `&Box<T>`. Take ownership only when the value is stored or consumed.
- Return owned values. Use `impl Into<String>` or `impl AsRef<Path>` only on public convenience constructors, not throughout internal code.
- Replace a `bool` argument that changes behavior with a two-variant enum. Group arguments that always travel together into a struct.
- Put a computation in a free function. Keep associated functions for constructing and operating on the type.

## Control flow and expressions

- Use `?`, `let ... else` for early exit, and `if let ... && cond` let chains on edition 2024 (Rust 1.88+). Avoid nested `match` pyramids.
- Match your own enums exhaustively. A `_` arm silently absorbs future variants. Use `matches!` for a boolean test.
- Use iterator chains when they read as a pipeline. Use a `for` loop for side effects, early exit or several accumulators. Do not `collect()` only to iterate again.
- Convert numbers with `From` or `TryFrom`. `as` truncates and wraps silently. Use checked, saturating or wrapping arithmetic deliberately where overflow is possible.
- Use inline format arguments: `format!("{id}: {err}")`. Build long strings with `write!` into one buffer.

## Types and naming

- Derive `Debug` on every type. Derive `Clone`, `PartialEq`, `Eq`, `Hash` and `Default` when they are meaningful for value types. Write `Debug` by hand for types holding secrets.
- Add `#[must_use]` to pure functions and builders whose result is easy to drop by mistake.
- Follow standard casing and conversion names: `as_` is free and borrowed, `to_` is costly or owned, `into_` consumes. Getters drop `get_`. `new` constructs. `is_` and `has_` return bool.
- Avoid vague names such as `Manager`, `Service`, `Helper`, `Utils`, `Data` and `Info`, and stutter such as `config::ConfigError`. Name the responsibility.

## Modern std replaces old crates

Check `rust-version` before relying on these.

| Instead of | Use | Since |
| --- | --- | --- |
| `lazy_static`, `once_cell` | `std::sync::LazyLock`, `OnceLock` | 1.80 / 1.70 |
| `async-trait` for static dispatch | native `async fn` in traits; keep the crate only for `dyn` | 1.75 |
| `atty` | `std::io::IsTerminal` | 1.70 |
| `#[allow(lint)]` | `#[expect(lint, reason = "...")]`, which warns when no longer needed | 1.81 |
| `clippy.toml` or crate-root lint attributes alone | `[lints]` table in Cargo.toml | 1.74 |
| `Option::map_or(true, ...)` | `is_none_or`, `is_some_and` | 1.82 / 1.70 |
| index juggling for two `&mut` | `get_disjoint_mut` on slices and HashMap | 1.86 |
| `CString::new("x").unwrap()` for literals | `c"x"` literal | 1.77 |

## Smells and their usual repair

| Smell | Usual repair |
| --- | --- |
| `.unwrap()` on input, I/O or config | Propagate with `?`. Use `expect("why this holds")` only for proven invariants. |
| `.clone()` added to silence the borrow checker | Narrow the borrow or restructure ownership (see ownership guide) |
| `Rc<RefCell<T>>` or `Arc<Mutex<T>>` across most types | One owner plus IDs, message passing, or `&mut` threaded through |
| Trait with one implementation "for testing" | Concrete type and a real disposable resource in the test |
| Getter and setter for every field | Public fields on plain data, or methods that protect an invariant |
| `pub` on everything | Private by default, then `pub(crate)` |
| `String` or `Box<dyn Error>` as a library error | An error enum that callers can match |
| `println!` or `dbg!` for diagnostics | `tracing` in services and libraries, stderr in CLIs |
| Global mutable state | Pass the owner explicitly from `main` |
| Macro where a generic function works | A generic function |
| `Send + Sync + 'static + Clone` bounds "just in case" | Only the bounds the body needs |
| `utils.rs` collecting unrelated code | Move each function next to its only caller or name its module after the concept |

## Comments

Explain why: an invariant, a constraint, a workaround with a link. Do not narrate the code or log the change history. Do not write design journals, "why we chose X over Y" essays or compliance tables into code docs. A `// SAFETY:` comment states the evidence, not the obligation.

## Test

Run `cargo clippy --all-targets` with the project's lints and fix new warnings in the changed lines rather than silencing them. Public examples in docs compile as doc tests, so keep them real.
