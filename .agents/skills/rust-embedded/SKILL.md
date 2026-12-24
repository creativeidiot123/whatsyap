---
name: rust-embedded
description: "Embedded and no_std Rust: HAL, interrupts, critical sections, static buffers, stack and memory budgets, DMA, defmt logging, Embassy and RTIC, and cross-target builds."
---

# Respect constrained Rust targets

Inspect target triple, linker script, HAL, startup entry, panic handler, enabled CPU features and whether alloc exists. no_std alone does not determine heap availability. Trace feature unification for accidental std usage. Keep host tests separate from target checks.

## Budget resources explicitly

- Estimate static buffers, stack depth including interrupt nesting, task or future storage and worst-case queue occupancy. Check linker map sections against actual memory regions. Include alignment and reserved memory.
- Use fixed capacities when needed and define behavior at capacity. Avoid formatting or allocation in latency-critical paths without a measured budget. Check wraparound and the valid comparison window for tick counters.
- Log through `defmt` over RTT or the project's existing sink. Keep logging out of interrupt handlers or make it bounded and non-blocking. Log initialization steps and fault resets with their cause.
- Give peripheral access a clear owner. Keep interrupt work bounded. Defer heavier processing using an appropriate signal or queue. Do not wait inside an interrupt for progress requiring a preempted task.
- Check target atomic support and critical-section coverage across interrupts and cores. Volatile access alone provides no inter-thread synchronization. For DMA establish exclusive buffer access, alignment, stable location and platform cache requirements until actual completion, including cancellation.

## Failure handling

Define initialization order, timeout behavior, partial initialization cleanup and restart behavior. Avoid assuming panic unwinds or runs Drop. Keep recovery bounded when a peripheral is unavailable.

## Test

Test pure logic on the host. Check the exact target with supported features, then link the real image to reveal section overflows and missing symbols. Inspect release size. Where hardware is available measure timing under realistic load, test saturation and restart. Identify which claims require hardware if only a cross-build was possible.
