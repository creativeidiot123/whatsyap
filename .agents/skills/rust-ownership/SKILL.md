---
name: rust-ownership
description: "Fix Rust borrow checker errors: lifetimes, moves, clone overuse, Rc, Arc, Weak, RefCell, self-referential data, map entry, disjoint borrows and borrowed captures in spawned tasks."
---

# Choose ownership and borrowing deliberately

Read the first diagnostic and identify the value, its owner, the last actual use of each loan and the operation requiring exclusivity. Decide whether the result is a view, a snapshot or a transfer. Change the ownership story before adding lifetime parameters.

## Repair in this order

1. Narrow the borrow. Compute a small owned decision, end the borrow, then mutate. Pass disjoint fields instead of borrowing the entire receiver. Use split_at_mut or safe disjoint access APIs supported by the toolchain.
2. Avoid duplicate lookups. For a map update, try entry and or_insert_with. If computing a value needs the same map, finish that read before acquiring the entry. Avoid expensive eager defaults.
3. Move when the source relinquishes the value. Use into_iter, remove, Option::take or mem::replace where the replacement is a valid state. If later work fails, decide whether the value must be restored. A temporary empty slot can become permanent after an early return.
4. Borrow slices and str for inspection, accept owned buffers when retained. Return an owned value when the backing allocation is local. Lifetimes describe relationships and cannot keep dropped storage alive.
5. Copy or clone for an independent snapshot when justified. Estimate retained bytes and frequency. Cow helps when a common path stays borrowed. A tiny copy may release a huge backing buffer earlier.

## Example — borrowing a row blocks a write

```rust
struct Row { id: u64, active: bool }

fn pop_active(rows: &mut Vec<Row>) -> Option<Row> {
    let i = rows.iter().position(|row| row.active)?;
    Some(rows.remove(i))
}
```

The index outlives the iterator borrow. Preserve order with remove. Use swap_remove only if order is irrelevant. For repeated front removal reconsider the collection. Never retain an index across a reordering mutation.

## Sharing and lifetimes

- Use local ownership first. Rc is for shared ownership on one thread. Arc shares ownership across threads when its contents permit it. Mutation needs its own synchronization. Use Weak for back-edges and handle failed upgrades.
- Prefer IDs or ranges over references into another field of the same movable object. Validate range boundaries after changes. Pin alone cannot establish reference validity.
- For a spawned task, move the minimal owned inputs. async move can still capture borrowed references. Use scoped threads for bounded synchronous borrows. Avoid turning a local lifetime error into a global 'static requirement.

## Test

Verify empty input, repeated updates and ownership after failure. Where retention matters, inspect live allocations after the owner drops.
