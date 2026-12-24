---
name: rust-cargo
description: "Cargo builds and dependencies: workspaces, features, resolver, cargo tree, duplicate versions, MSRV, build.rs, cross-compilation, profiles, cargo deny and publishing."
---

# Keep the build graph intentional

## Establish the supported graph

Read workspace members, default-members, resolver, edition, rust-version, lockfile policy, target config and CI. Check the actual binary or library consumed in production. A workspace-wide build can accidentally enable features absent for one consumer.

Use cargo metadata --format-version 1 when resolution is appropriate. Inspect cargo tree -p NAME -e features, cargo tree -i DEP and cargo tree -d for activation paths, reverse users and duplicate versions. Match the target and feature flags under investigation. A duplicate version is a clue, not an automatic reason to upgrade.

## Dependency decision

1. Check std and dependencies already present. Prefer a maintained specialized crate to hand-rolling a difficult protocol. Compare MSRV, transitive graph, platform support, license policy, build scripts, native libraries and relevant advisories.
2. Select necessary features. Cargo features generally combine additively. Disabling defaults on one edge may leave them enabled elsewhere. Avoid relying on a dev-dependency for production features.
3. Keep changes local. Inspect lockfile diffs, especially unrelated upgrades. Respect the project's lockfile policy and use --locked where appropriate. Avoid a workspace-wide update to fix a single constraint.
4. For build.rs distinguish host tools from target libraries. Use target configuration supplied by Cargo. Specify rerun inputs including environment, write generated output under OUT_DIR and avoid machine-specific paths or hidden network requirements.

## Test matrix

| Change | Evidence |
| --- | --- |
| Optional dependency | Package alone with defaults, supported minimal build and feature enabled |
| Shared library | Downstream consumer, public examples and declared minimum compiler |
| Cross-target dependency | Check actual target, then link the deliverable with its native dependencies |
| Release profile | Build the shipping binary with matching flags and smoke-test its artifact |
| Published crate | Inspect cargo package --list and verify the packaged crate when appropriate |

Use --all-features only when the combination is supported. Exercise mutually exclusive backends separately. Test targets and doc tests may need separate commands. Inspect release-only cfg, debug assertions, overflow behavior, panic strategy and dynamic library loading. Avoid changing LTO, codegen units or panic mode by folklore. Packaging verification need not publish anything.
