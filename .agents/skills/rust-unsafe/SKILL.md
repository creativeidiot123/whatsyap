---
name: rust-unsafe
description: "Review or write unsafe Rust: raw pointers, from_raw_parts, MaybeUninit, transmute, repr layout, manual Send and Sync, pinning, SAFETY comments and Miri."
---

# Review the soundness of unsafe Rust

## Establish necessity

Try safe slices, split access, standard ownership types and an existing reviewed abstraction first. A borrow error or presumed speedup is insufficient. If unsafe remains necessary, identify each obligation from the exact API documentation. Keep the block small and the surrounding invariant visible.

For each unsafe operation record what must be true, where it is established and how long it remains true. A SAFETY comment should identify the evidence. “Pointer is valid” simply repeats the obligation. Public unsafe functions need a Safety section spelling out caller duties. Use explicit unsafe blocks inside unsafe functions.

## Check the entire safe surface

- **Pointer to reference.** Prove provenance, alignment, non-nullness, initialized valid values, one live allocation and appropriate aliasing for the full lifetime. For from_raw_parts check size bounds including isize::MAX and no wrap. A null pointer with zero length still cannot be passed directly. Avoid unconstrained lifetimes on returned references.
- **Initialization.** Track precisely which elements are live. Advance length only after successful initialization. Handle early returns and panic midway. Ensure cleanup drops only initialized values once. Zeroed bytes are invalid for many types.
- **Layout.** Verify representation and target-specific padding. Avoid treating padding as initialized bytes. Never create an unaligned reference to a packed field. Check discriminants before creating enums. Avoid transmute when a checked conversion exists.
- **Sharing and pinning.** For unsafe impl Send or Sync reason about every reachable operation, generic bound, destructor and thread-affine resource. For pin projection account for moving, replacement and Drop. A safe caller may forget a guard, so memory safety cannot depend on every destructor running.

## Test

Review constructors, safe mutation, callbacks, panic paths and destruction together. Test safe rejection paths without invoking undefined behavior. Use Miri on supported isolated tests and sanitizers on supported native targets when available. Model foreign assumptions separately. Passing tools cannot prove soundness. If an obligation remains unproved, remove the unsafe route or report the precise gap before calling it safe.
