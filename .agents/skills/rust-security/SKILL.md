---
name: rust-security
description: "Rust security: authentication, authorization, tokens and JWT verification, secrets handling, redaction in Debug and logs, multi-tenant isolation, path traversal and subprocess injection."
---

# Enforce trust and identity boundaries

Identify the protected operation, untrusted inputs and the authority that may approve it. Follow identity from verification through cache, queued work, execution and returned data. Check failure paths as carefully as success.

## Authorization and session lifetime

- Derive the principal from verified context. Authorize the requested action on the actual resource. A valid identity alone cannot establish resource access. Scope queries and cache keys to tenant and account.
- Pin token verification to the intended issuer, audience and supported algorithms using the established library. Preserve transport verification. Distinguish an unavailable verifier from a valid grant. Do not create a permissive fallback.
- Coordinate refresh per session. Compare session generation before installing refreshed credentials. On logout, invalidate the generation, clear scoped secrets and prevent late work from publishing to a new account. Revalidate permission at execution when delayed work requires current authority.

Log authorization denials and session changes with principal ID, action, resource ID and reason. These events are how incidents get reconstructed. Never log the credential itself.

## Reduce exposure

Inspect derived Debug, error chains, tracing instrumentation, HTTP headers, query strings, panic reports, test snapshots and crash uploads. Prefer explicit safe fields. Skip secret arguments before instrumentation captures them. Avoid exposing tokens via command arguments. Use the platform credential store or existing secret mechanism. Minimize copies and lifetime. Use maintained cryptographic libraries and their recommended randomness and key management.

## Files and processes

Validate paths relative to an authorized root. Lexical checks alone cannot address symlink races. When another actor can change the tree, prefer directory-relative capability APIs with an appropriate link policy. Create sensitive files with restrictive access from the start. Pass subprocess arguments separately and guard against option injection. Limit inherited environment and handles where appropriate.

## Test

Use synthetic credentials and two isolated identities. Assert another account cannot read, change or observe cached results. Expire credentials during a queued operation. Check both the returned error and absence of side effects. Capture diagnostics with a synthetic secret marker and verify it never appears. Keep real credentials out of fixtures and reports.
