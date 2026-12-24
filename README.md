<div align="center">

<br/>

<img src="assets/whatsyap_logo.png" alt="WhatsYap logo" width="112" />

# WhatsYap

**A native Material 3 Android companion app for managing multiple WhatsApp accounts in one unified inbox.**

<br/>

[![Latest Release](https://img.shields.io/github/v/release/creativeidiot123/Wupp?style=for-the-badge&labelColor=0d1117&color=2BC46D)](https://github.com/creativeidiot123/Wupp/releases/latest)
[![Downloads](https://img.shields.io/github/downloads/creativeidiot123/Wupp/total?style=for-the-badge&labelColor=0d1117&color=1f6feb)](https://github.com/creativeidiot123/Wupp/releases)
[![Android 8.0+](https://img.shields.io/badge/Android-8.0%2B-3DDC84?style=for-the-badge&labelColor=0d1117)](https://github.com/creativeidiot123/Wupp/releases/latest)
[![License](https://img.shields.io/github/license/creativeidiot123/Wupp?style=for-the-badge&labelColor=0d1117&color=8957e5)](LICENSE)

<br/>

[**Download**](#download) · [**Features**](#features) · [**Build**](#for-developers)

</div>

> [!IMPORTANT]
> **Keep official WhatsApp installed.** WhatsYap links as an unofficial companion device, not a replacement. You still need the official app to verify your account, handle calls, and keep linked sessions active.

---

## <a id="features"></a>Features

- **Multi-Account Unified Inbox:** Link up to four accounts by QR code and read them in one timeline, with per-account labels, custom colors, and instant account filtering.
- **Isolated Storage & Sessions:** Each linked account keeps its own Room database, protocol store, drafts, pending queue, and cooldown tracking.
- **Material 3 Expressive UI:** Light and dark themes, adaptive two-pane layout on wide screens, collapsing headers, swipe-to-reply, pinned chats, communities, and view-only text Status updates.
- **Private Media & Storage Controls:** Send and view photos, videos, voice notes, and documents with bounded caches, per-chat retention, Wi-Fi auto-download controls, and explicit copy exports.
- **Honest Delivery & Privacy Behavior:** Normal read receipts, typing indicators, revocations, and disappearing-message expiry without hidden stealth overrides or scheduled-send automation.

---

## <a id="download"></a>Download

[![Download Latest APK](https://img.shields.io/badge/Download_APK-GitHub_Releases-2BC46D?style=for-the-badge&logo=github&logoColor=white)](https://github.com/creativeidiot123/Wupp/releases/latest)

1. Keep official WhatsApp installed and logged in.
2. Download and install the latest APK from [Releases](https://github.com/creativeidiot123/Wupp/releases/latest).
3. Tap **Link WhatsApp** and scan the QR code from **Linked devices** in official WhatsApp.

WhatsYap targets Android 8.0 (API 26) and newer. Most modern phones use the `arm64-v8a` APK; the universal build is available where needed.

---

## Privacy & Safety

WhatsYap stores your chats, media cache, and linked-session files locally on your device. Review the source code and permissions before using any unofficial WhatsApp companion client.

Unofficial companion clients may violate WhatsApp's Terms of Service and can lead to temporary or permanent account restrictions. Use at your own risk, and keep official WhatsApp installed.

---

## <a id="for-developers"></a>For Developers

- `app/` contains the Kotlin + Jetpack Compose Android application (`applicationId = com.ankit.whatsyap`, minSdk 26).
- `engine/` contains the Rust Web adapter (`libwhatsyap_web.so`).
- See [app/README.md](app/README.md) for testing and architecture details.

Build requirements include the Android SDK and NDK, JDK 17+, Gradle, and the Rust Android target for your ABI.

```bash
bash engine/build-android.sh
gradle :app:assembleDebug
```

On Windows:

```powershell
.\engine\build-android.ps1 -Abi arm64-v8a
.\gradlew.bat :app:assembleDebug --no-daemon --console=plain
```

---

## Disclaimer

WhatsYap is an independent, source-available app and is not affiliated with or endorsed by WhatsApp LLC or Meta Platforms, Inc. Use of unofficial companion clients may violate WhatsApp's Terms of Service and may result in account restrictions.

## Credits & License

Built with [whatsapp-rust](https://github.com/oxidezap/whatsapp-rust), Jetpack Compose, Material 3, Room, and Media3. See [LICENSE](LICENSE) for licensing terms.
