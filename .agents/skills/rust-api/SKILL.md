---
name: rust-api
description: "Design Rust types and public APIs: enums vs flags, newtypes, traits vs generics vs dyn, builders, visibility, rustdoc, semver compatibility and non_exhaustive."
---

# Design small, evolvable Rust interfaces

Sketch an actual downstream call including its error handling. Remove parameters that can be derived reliably. Start private, widen to pub(super) or pub(crate) where possible. Expose a stable path to types callers must name. Avoid exposing a dependency's types accidentally.

## Encode useful constraints

- When two IDs have the same representation but mixing them causes harm, use distinct newtypes. Keep fields private if validation matters. Implement TryFrom for fallible construction. Every entry including deserialization must preserve the invariant.
- Replace overlapping flags with an enum when combinations are impossible. For example, Idle, Sending { id }, Confirmed { receipt } and Unknown { id } encode different evidence. Use typestate only when valid transitions are known at compile time and materially improve call sites.
- Prefer ordinary arguments for short required inputs. A builder earns its keep for interacting options or staged validation. Avoid Default when there is no meaningful valid default.

## Dispatch and bounds

| Need | Consider | Check |
| --- | --- | --- |
| One implementation | Concrete type | Can a plain function do it? |
| One behavior argument | FnOnce, FnMut or Fn | Choose by use count and mutation |
| Closed alternatives | Enum and match | Can all variants evolve together? |
| Caller chooses implementation | Generic bound | Code size and necessary bounds only |
| Heterogeneous runtime values | Borrowed dyn Trait or owned box | Dyn compatibility, lifetime and allocation |

Put constraints on the operation needing them. Do not require Send, Sync, Clone or 'static for convenience. For public async traits, decide whether callers must spawn returned futures and whether dynamic dispatch is required. Verify those uses on the supported compiler.

Libraries emit `tracing` events and spans for their decisions and failures. They never install a subscriber, print, or decide log output.

## Test compatibility

Compare a downstream fixture before and after. Inspect exhaustive matches, struct literals, trait implementors, type inference, auto traits, feature-gated paths and documented panic behavior. Adding variants to an exhaustive public enum, adding required trait items, restricting bounds or losing Send can break users. Consider non_exhaustive at initial design if evolution requires it. Retrofitting it can itself break code.

Document every public item. Start with a one-line summary, then add `# Examples`, `# Errors`, `# Panics` and `# Safety` sections where they apply. Expose each public item through one path. Run public examples as doc tests. Use a consumer without dev-only features to catch accidental feature unification. For breaking changes supply a migration example and follow the project's versioning policy.
