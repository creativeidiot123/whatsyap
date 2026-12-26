# WhatsYap Android App

A native Material 3 Android app implementing the [unified inbox architecture](../docs/WUPP_REBUILD_PLAN.md). Installs as `com.ankit.whatsyap`.

## Link an account

WhatsYap is unofficial. Linking can lead to temporary or permanent restrictions. Use an authorized account and build the matching native library first.

1. Tap **Link WhatsApp** (or open **Chats → Accounts → Link WhatsApp**). Read the warning before continuing. On your primary phone open **WhatsApp → Linked devices → Link a device** and scan the code. Closing the dialog cancels an unfinished request. Check Linked devices if the scan was already accepted.
2. Receive a direct or group message, or tap **New Chat** to pick a contact or enter an international number with `+`. Opening a chat only saves a local row. New history chunks from the phone import supported messages without alerts. Use **+** for photos, videos and documents or the microphone for voice notes.
3. Link additional accounts (up to four). Each account reconnects independently with its own Room database, pending queue, and cooldowns. Unconfirmed sends are never resubmitted automatically. Enable message alerts in Accounts so notifications open the right conversation even when another account is selected. Muted and archived chats stay quiet.
4. Unlink one account while others stay connected. If logout is not confirmed, remove the device from your primary phone. A clean disconnect frees the slot. Use **Remove** for a signed-out slot.

## Build and verify

Use JDK 17+, the Android SDK/NDK, Gradle, and the matching Rust Android target.

### Linux / macOS

```bash
bash engine/build-android.sh
gradle :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

### Windows

```powershell
.\engine\build-android.ps1 -Abi arm64-v8a
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lintDebug --no-daemon --console=plain
```

For an `x86_64` emulator and instrumentation tests:

```powershell
.\engine\build-android.ps1 -Abi x86_64
.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest --no-daemon --console=plain
adb install -r app/build/outputs/apk/debug/WhatsYap-2.0.0-universal-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w -e class com.ankit.whatsyap.WebSessionTest com.ankit.whatsyap.test/androidx.test.runner.AndroidJUnitRunner

# Optional on an isolated Android 15 emulator with no linked accounts and a test audio source.
adb shell pm grant com.ankit.whatsyap android.permission.RECORD_AUDIO
adb shell am instrument -w -e mediaUi true -e class com.ankit.whatsyap.MediaFlowTest com.ankit.whatsyap.test/androidx.test.runner.AndroidJUnitRunner
```

The build scripts stage `libwhatsyap_web.so` under `app/src/main/jniLibs/<abi>/`. Rebuild the native library after changing Rust code.

## Boundaries & architecture notes

- The app shares one process and one Rust runtime. A failed inbox or message transaction stops that account. A recoverable JNI panic reports failure, and a send that may have started stays unconfirmed. A native abort, segmentation fault, or process-wide memory failure can still stop every account.
- Automatic restore records one byte per attempt in the slot's private `opening` file. After two interrupted starts without a readable inbox, use **Retry** in Accounts. Reading the inbox clears the marker even offline. A signed-out slot still offers **Remove**.
- Automatic downloads queue at most 16 waiting references per account on validated Wi-Fi. During a burst, tap any skipped attachment to download it. A cache or notification failure after a successful database write leaves the message committed.
- Each account has a separate Room database, pending queue, connection state, and delivery coroutine. The inbox combines summaries using `(accountId, chatId)`. Calls run in official WhatsApp. The call buttons start one there for saved contacts, which needs the contacts and phone permissions.
- `WebSession.use` scopes one Room database and one native handle to a block. Rust owns four independent slots and a separate SQLite store per slot under Android's no-backup directory. Room files are scoped to the slot and a SHA-256 fingerprint of the linked device's public identity key.
- Supported incoming text, media descriptors, and revokes go through the SDK durability hook (batched up to 8 ms, 256 records, 1 MiB). Text statuses expire after 24 hours. View-once messages are skipped.
- Media attachments accept up to 128 MiB per file. Photos become JPEG (long side up to 2048 px), and Media3 converts incompatible video to H.264/AAC MP4. Recording stops at ten minutes.
- In **You → Storage and data**, toggle Wi-Fi downloads, choose the shared budget (250 MiB, 500 MiB, 1 GiB, or 2 GiB), or change the default lifetime (1–30 days, default 7 days).
- The engine saves cooldowns per slot: stream errors 429 and 503 pause for 3 minutes and 1 minute respectively; temporary bans use the reported duration or a 24-hour fallback; other terminal refusals wait an hour.
- Shutdown waits up to 30 seconds for the SDK to release the store and the batch worker to finish.
