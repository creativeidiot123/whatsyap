---
name: rust-errors
description: "Rust error handling: Result vs Option, thiserror vs anyhow, ?, error context, From conversions, panic and unwrap policy, catch_unwind, and mapping internal errors to safe messages."
---

# Preserve actionable failures

Work backwards from recovery. Identify who can retry, reject input, request credentials, reconcile an uncertain write or terminate. Preserve distinctions that change that action.

## Place the conversion once

- A lookup can return Result<Option<T>, E>. Reserve None for a valid miss. Converting permission denied or malformed data to None can cause an overwrite.
- Use ? inside one abstraction. Add safe operation context at a boundary where it changes diagnosis. Use From only for unambiguous conversions. Keep the underlying source available when useful.
- Libraries should expose matchable failures when callers branch. Application edges can use the existing general error reporting mechanism. Do not introduce multiple error crates for one conversion.
- Map internal errors to stable public codes and safe messages. Log once where outcome and operation ID are known. Check nested sources, Debug and tracing fields for payloads, headers and paths.
- Emit diagnostics through `tracing` with named fields, such as `warn!(op_id, attempt, "upload retry")`, rather than formatted strings or `println!`. Keep events out of hot inner loops.

## Worked case — optional configuration

```rust
use std::{fs, io, path::Path};

fn optional_text(path: &Path) -> io::Result<Option<String>> {
    match fs::read_to_string(path) {
        Ok(text) => Ok(Some(text)),
        Err(e) if e.kind() == io::ErrorKind::NotFound => Ok(None),
        Err(e) => Err(e),
    }
}
```

Use this only for small trusted files where missing really means optional. An explicitly requested path may need to fail even when absent. Parse separately and report invalid syntax without dumping secrets.

## Failure traps

Inspect ignored join results, iterator flatten on Result, filter_map(Result::ok), lost flush errors and conversions to default values. If best effort is deliberate, define what loss is acceptable and how it is observed. Preserve the primary error when cleanup also fails. An explicit finish method can report errors that Drop cannot return.

Keep panics for violated internal invariants with evidence. catch_unwind cannot recover aborts or undo mutations. Check whether a panic kills one request, a critical worker or the process.

## Test

Verify with a forced failure that the caller gets the right category and the diagnostic is useful without leaking input.
