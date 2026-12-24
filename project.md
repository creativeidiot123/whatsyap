# WhatsYap project facts

Verified facts about the repo. Owners and rules live in [architecture.md](architecture.md), build steps in [app/README.md](app/README.md).

- **App:** one module, `:app`, package `com.ankit.whatsyap`, minSdk 26, targetSdk 36, compileSdk 37.2.
- **Engine:** crate `whatsyap_web` in `engine/`, on upstream `oxidezap/whatsapp-rust` v0.9.0, pinned by `rev` in `engine/Cargo.toml`. The `ring` feature is required.
- **Database:** Room `AccountDatabase`, version 10, one file per linked account. Schemas are exported to `app/schemas/com.ankit.whatsyap.AccountDatabase/`. Shipped files there never change.
- **Languages:** English, Arabic, Spanish, French, Italian, Turkish. Every string goes in all six.
- **Release:** `.github/workflows/release.yml` builds from a tag and takes its notes from `CHANGELOG.md`. It stops if the signing secrets are missing.

## Checks

| What | Command |
| --- | --- |
| Unit tests and lint | `.\gradlew.bat :app:testDebugUnitTest :app:lintDebug --no-daemon --console=plain` |
| Rust lint | `cargo clippy --lib --tests` in `engine/` |
| Native library | `engine\build-android.ps1 -Abi arm64-v8a` (or `x86_64` for an emulator) |
| Device tests | install both debug APKs on an emulator with no linked accounts, then `am instrument` with `-e homeUi true -e mediaUi true` |

Rust tests need an Android target: the test binary does not run on a Windows host.
