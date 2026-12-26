---
name: rust-audit
description: "Audit a Rust change before merge or release. Finds unreachable code, missing wiring, races, leaks, hidden failures, weak tests, missing logs, bloat and architecture drift."
---

# Audit a Rust change against the real program

Start with the patch and the requested outcome. Include staged, unstaged and relevant new files. Respect unrelated work. For a review request report findings. For an implementation task repair introduced defects within scope and repeat affected checks. Use only passes relevant to the risk.

## 1. Try to prove the code is unreachable

Trace forward from the shipped entry and backward from the visible result. Locate the exact registration, feature flag, cfg, generated binding and constructor where applicable. Check whether a test injects a dependency production never uses. Look for an old parallel path still receiving events. If removing the registration would leave every test green, identify the missing integration assertion.

## 2. Try to cause the wrong effect

Pick the most damaging plausible interleaving. Follow it through real functions. Examples include a timeout immediately after commit, an old callback after logout, a queue filling during shutdown and an old reader opening new data. Identify the exact line or constraint preventing loss, duplication or stale publication. Verify the protection spans all writers and processes.

## 3. Check what remains alive

Trace each spawned task, sender clone, guard, buffer, native handle, subscription or temporary file introduced. Examine early returns, cancellation, panic and restart where supported. Look for an Arc cycle, forgotten join result, accidental permanent allocation, retry loop with no progress, or cleanup waiting on itself. For unsafe changes review obligations across the full safe API.

## 4. Challenge the evidence

- Does a real caller exercise the changed path with release features? Did the intended test run and assert a meaningful outcome?
- Does the fix hide failure through a default, retry, broad allow, ignored result, sleep, fallback stub or weakened test?
- Did new public bounds, feature activation, schema, error text, exit status, logging or lockfile changes affect existing consumers?
- Can the new failure paths be diagnosed from logs at the default level, with operation ID and cause? Is any secret, token or payload logged?
- If crates, modules, entry points, owners or boundary rules changed, was ARCHITECTURE.md updated, and do its Rules checks still pass?
- Does the diff break the `rust-lean` limits or show AI failure patterns: speculative options, narrating comments, silent defaults, tautological tests, rewritten untouched code, unrequested files?
- Can a new abstraction be removed while keeping the same invariant and proof? Remove unused scaffolding within the patch.

## 5. Test and report

Prioritize concrete defects by impact. Give the relevant location, triggering input or interleaving, observable consequence and smallest useful correction. Distinguish reproduced findings from plausible risks. Avoid speculative laundry lists. If no defect is found, say what was actually checked and name consequential untested paths. Never equate passing tests with complete safety.
