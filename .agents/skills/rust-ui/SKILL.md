---
name: rust-ui
description: "Rust GUI and TUI apps (egui, iced, Slint, Tauri, ratatui): event to state to effect flow, background work, stale results, rendering cost, accessibility and terminal restore."
---

# Keep native interfaces responsive and coherent

## Follow one interaction

Trace actual widget binding, shortcut or menu → command → state transition → effect → completion → redraw. Find the framework's thread and lifetime constraints. Keep persistent state with its owner. The view owns presentation details such as current focus and transient input.

Rendering may repeat every frame. Do not start I/O, subscribe repeatedly or construct heavy clients during render. Start effects from a state transition or lifecycle hook. Retain cancellation and subscription handles until disposal. Ensure a background completion wakes the event loop using the supported mechanism.

## Example — search races

On query change, update the input immediately and assign a generation. Cancel superseded work if economical. Pass query and generation to the worker. Apply a completion only if the active view, account and generation match. This covers A → B → A where comparing strings alone fails. Treat errors from stale generations identically. Clearing input invalidates outstanding work.

Log each intent and its completion at debug with view, account and generation. Log dropped stale completions at debug. Then "clicked but nothing happened" can be answered from the log.

Use different semantics for actions such as saving. A second click might join the existing submission or enqueue another intentional mutation. Closing the window must not silently erase accepted persistent work.

## Rendering and usability

Keep expensive decoding, blocking work and large sorts off the event thread. Bound per-frame work and queued updates. Coalesce replaceable progress while retaining completion and error events. Use stable IDs across reordering. Preserve focus and scroll anchors. For long lists consider virtualization after checking realistic data.

Support keyboard operation, accessible names, visible focus, scaling and reduced motion where applicable. Distinguish empty, unavailable and loading. Keep typed input after recoverable failure. On a TUI restore terminal state on ordinary exit and error paths.

## Test

Test the transition separately, then drive the actual control. Complete requests out of order, close and reopen, resize and repeat the action. Verify one effect per intent and inspect the rendered result on the target.
