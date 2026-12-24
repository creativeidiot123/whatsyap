---
name: rust-wasm
description: "Rust WebAssembly in the browser: wasm-bindgen, wasm-pack, JS interop, typed-array memory views, closures and listeners, web workers, panic hooks and bundling."
---

# Manage Rust at the browser boundary

Identify the host first. A browser, Node and WASI expose different capabilities even when the code is Rust. Inspect target, bundler, binding generation, loader and actual environment. Keep host-specific dependencies behind the appropriate target configuration.

## Browser boundary

- Keep CPU-heavy work from starving rendering. Chunk work with host scheduling or use a worker when transfer cost permits. Verify thread and shared-memory support in the deployed context before assuming parallelism.
- Decide who owns each byte buffer. JS typed-array views into Wasm memory may become stale after memory growth or Rust reallocation. Reacquire views after potentially invalidating calls, or copy for independent retention. Document who releases exported handles.
- Define number precision for large IDs, string encoding, null versus undefined and rejected Promise mapping. Batch high-frequency calls when profiling shows boundary cost.
- In the entry point only, install `console_error_panic_hook` and a tracing layer that writes to the browser console. Keep trace-level logging off in production builds.
- Tie event closures to an explicit owner. Remove listeners before dropping callbacks. Avoid leaking closures to extend lifetimes. Dropping a Rust future need not abort an underlying browser operation. Wire host cancellation where available and suppress late updates after unmount.

## Packaging

Confirm generated JS and Wasm come from the same build. Check deployed asset paths, content type, caching policy and worker URLs.

## Test

Test initialization failure and repeated mount/unmount. Run browser-facing tests in an actual supported browser for DOM, storage and worker behavior. A successful target check cannot establish that the loader resolves the module or callbacks survive a redraw.
