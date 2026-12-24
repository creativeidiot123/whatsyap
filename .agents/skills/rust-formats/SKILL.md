---
name: rust-formats
description: "Rust serialization and parsing: serde models, JSON, TOML, binary formats, framing, length checks, untrusted input limits, schema evolution, optional vs null fields, and golden fixtures."
---

# Keep parsers bounded and formats compatible

## Pin the format

Find a producer and an independent consumer or historical fixture. Specify byte order, lengths, signedness, units, encoding, version and trailing data policy. Text delimiters and character counts are different from byte offsets. Check UTF-8 boundaries before slicing str. Preserve non-Unicode OS paths as OS strings where supported.

## Parse in stages

1. Limit incoming bytes, nesting, record count and expansion before allocating. Parse length fields with checked conversion to usize. Use checked_add or checked_mul for offsets and sizes. Validate remaining bytes before indexing.
2. Distinguish incomplete input from malformed input. A complete invalid frame needs an error or defined resynchronization. Every successful loop consumes input or reaches a terminal state. Handle EOF mid-record explicitly.
3. Validate cross-field invariants before constructing domain values. Derived Deserialize can bypass validating constructors. Use a raw boundary type and TryFrom or an appropriate custom conversion.
4. Choose owned output for retained data. Borrowing can help for short-lived slices but may retain entire buffers. Do not depend on zero-copy for escaped strings or reader-backed deserializers.

Report parse failures with byte offset, record number and expected shape, never the raw payload.

## Serde compatibility traps

- Missing, explicit null and unchanged can mean three different things for patches. A plain Option often loses that distinction. Test fixtures for all three and use explicit presence handling when required.
- Choose unknown-field policy from the protocol. Typo-sensitive configuration and forward-compatible event readers have different needs. Defaults must preserve old meaning. An alias can preserve an old read name while writing the new name.
- Avoid untagged alternatives whose accepted shapes overlap silently. Check unknown enum variants, duplicate keys, numeric precision and canonical ordering when bytes are signed or hashed. Native repr and Rust memory layout are poor wire contracts.

## Test

Round-trip tests can let an encoder and decoder agree on the same error. Add external golden bytes. Split a valid frame at each boundary, concatenate two frames, truncate the last byte, exceed the length limit and exercise zero-length input. Assert no panic, runaway allocation or infinite loop. Use an existing fuzz harness for complex parsers.
