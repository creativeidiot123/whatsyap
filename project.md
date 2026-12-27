# WhatsYap project facts

Verified facts about the repo. Owners and rules live in `architecture.md` (kept locally), build steps in [app/README.md](app/README.md).

- **App:** one module, `:app`, package `com.ankit.whatsyap`, minSdk 26, targetSdk 36, compileSdk 37.2.
- **Engine:** crate `whatsyap_web` in `engine/`, on upstream `oxidezap/whatsapp-rust` at `de57892a` (v0.9.0 plus later fixes, for typed community joins), pinned by `rev` in `engine/Cargo.toml`. The `ring` feature is required.
- **Database:** Room `AccountDatabase`, version 12, one file per linked account. Schemas are exported to `app/schemas/com.ankit.whatsyap.AccountDatabase/`. Shipped files there never change.
- **Screens:** Jetpack Compose with Material 3, Navigation 3 (1.2.2) for pages and Material Adaptive (1.3.0) for two panes. Versions are set in `app/build.gradle.kts`.
- **Languages:** English, Arabic, Spanish, French, Italian, Turkish. Every string goes in all six.
- **Release:** `.github/workflows/release.yml` builds from a tag and takes its notes from `CHANGELOG.md`. It stops if the signing secrets are missing. The app finds a new version through the `releases/latest` link, so an update only reaches people as a full release with a `vX.Y.Z` tag.

## Checks

| What | Command |
| --- | --- |
| Unit tests and lint | `.\gradlew.bat :app:testDebugUnitTest :app:lintDebug --no-daemon --console=plain` |
| Fast build for a phone | `.\gradlew.bat :app:assembleFast --no-daemon --console=plain`. Shrunk like a release but signed with the debug key, so it installs over a debug build made on the same computer |
| Rust lint | `cargo clippy --lib --tests` in `engine/` |
| Native library | `engine\build-android.ps1 -Abi arm64-v8a` (or `x86_64` for an emulator) |
| Device tests | install both debug APKs on an emulator with no linked accounts, then `am instrument` with `-e homeUi true -e mediaUi true`. Add `-e shots true` for screenshots and `-e dark true` for the dark theme. Full steps: `android-run-and-break` |

Rust tests need an Android target: the test binary does not run on a Windows host.
