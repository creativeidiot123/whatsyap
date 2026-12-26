---
name: rust-ffi
description: "Rust FFI and native bridges: C ABI, extern C, cbindgen, JNI, Android, Kotlin and UniFFI, handle lifetime, callbacks across threads, panics across boundaries and buffer ownership."
---

# Connect Rust to C, Android and Kotlin safely

## Trace the shipped bridge

Follow host call → generated or handwritten declaration → packaged symbol → Rust entry → result conversion → host observer. Check the real ABI, symbol visibility, library name, build variant and target architectures. Prefer the existing binding generator. Regenerate through the project workflow and inspect both sides.

## Write the ownership contract

| Resource | Specify |
| --- | --- |
| Input buffer | Encoding, length unit, null and empty semantics, lifetime, whether copied |
| Returned buffer | Owner, length, allocator and matching release function |
| Opaque handle | Creation, thread safety, close behavior and stale-call response |
| Callback | Registration owner, permitted thread, lifetime and quiescence guarantee |
| Error | Stable status or exception, cleanup, validity of output on failure |

Use ABI-safe types and explicit widths. repr(C) does not make nested Rust-only types portable. Avoid exporting Vec, String, references or Rust trait objects through a plain C interface. Validate signed lengths before conversion. A non-null pointer is insufficient evidence of validity. Do not free memory through the wrong allocator.

Prevent unintended unwinding across boundaries. Convert expected failures to the agreed channel. If using catch_unwind, account for panic strategy and state integrity. It cannot catch aborts. Respect any explicitly supported unwind ABI.

Route Rust logs to the host logger (logcat, os_log or the host callback) from the library's init function. Log boundary failures with handle ID and status code before converting them, so a host-side error can be traced into Rust.

## Android and JNI

- JNIEnv belongs to the current thread. Use the VM and binding-supported attachment rules for native workers. Scope local references to their valid frame and release them in loops. Retain a global reference only with an explicit release owner. Avoid retaining an Activity across recreation.
- Check for pending Java exceptions after fallible operations and obey JNI restrictions until handled. Preserve meaningful errors. Confirm string encoding including modified UTF-8 where relevant. Check direct buffer lifetime while native work runs.
- Keep the main thread responsive. Batch frequent calls where measured. Return results through the host's UI dispatcher. Kotlin coroutine cancellation needs an explicit native cancellation or stale-result strategy.
- Close races require more than a null check. Stop admission, retire the handle, unregister callbacks and drain in-flight users before releasing storage. Consider callback-initiated close to avoid a self-join. A synchronized handle table with generation checks can help when hosts can reuse stale IDs.

## Test

Test real library loading on a supported ABI and release variant, including shrinker-sensitive names. Exercise empty input, exception propagation, rotation, close during work and late callback. Distinguish host-only tests from on-device evidence.
