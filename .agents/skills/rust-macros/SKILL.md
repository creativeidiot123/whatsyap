---
name: rust-macros
description: "Rust macros: macro_rules, procedural and derive macros with syn and quote, hygiene, $crate, span-accurate errors, expansion debugging and compile-fail tests."
---

# Keep generated Rust understandable

Start by writing the desired expansion for one real invocation. A generic function handles most repetition involving values. Use a macro for syntax, repetition over structure or compile-time generation that a function cannot express. Keep emitted code small and delegate ordinary behavior to normal tested functions.

## Declarative macros

- Define a narrow grammar. Choose fragment kinds intentionally. Match specific arms before broad ones. Check empty input, optional trailing comma and nested expressions where supported.
- Evaluate an argument once unless repetition is part of the documented semantics. Expansion can change move, borrow, temporary lifetime and control flow. Test with an expression that increments a counter and a non-Copy value.
- Use $crate for defining-crate helpers in exported macros. Confirm downstream visibility. Avoid accidental dependence on imports at the call site. Check edition-dependent matching when changing the defining crate.

## Procedural macros

Parse tokens structurally. Preserve generics, lifetimes, const parameters, where clauses and useful spans. Add only bounds required by the expansion. Resolve paths for renamed dependencies. Avoid identifier collisions, implicit filesystem dependencies and nondeterministic iteration order.

Report malformed input at the offending span with a repair the caller can make. Avoid panics for user syntax errors. Keep parsing, validation and token emission separable when complexity warrants it. Check generated unsafe code under the same obligations as handwritten code.

## Test

Compile a separate consumer with minimal imports. Include a realistic generic type, a renamed dependency if supported and invalid input that should fail for a specific reason. Inspect expansion using existing tooling when available. Ensure compile-fail tests fail for the intended diagnostic. Avoid adding a heavy snapshot framework for one small macro.
