<div align="center">

<img src="assets/whatsyap_logo.png" alt="WhatsYap app icon" width="120" />

# WhatsYap

**A Material 3 Expressive client for WhatsApp, designed to be safe and ban-resistant.**

[![Download](https://img.shields.io/github/v/release/creativeidiot123/whatsyap?style=for-the-badge&label=Download&labelColor=10382F&color=1E9E4A)](https://github.com/creativeidiot123/whatsyap/releases/latest)
[![Total downloads](https://img.shields.io/github/downloads/creativeidiot123/whatsyap/total?style=for-the-badge&label=Downloads&labelColor=10382F&color=1E9E4A)](https://github.com/creativeidiot123/whatsyap/releases)
[![Android 8.0+](https://img.shields.io/badge/Android-8.0%2B-1E9E4A?style=for-the-badge&labelColor=10382F)](#install)
[![License: MIT](https://img.shields.io/badge/License-MIT-1E9E4A?style=for-the-badge&labelColor=10382F)](LICENSE)
[![Join us on Telegram](https://img.shields.io/badge/Telegram-Join%20us-1E9E4A?style=for-the-badge&labelColor=10382F)](https://t.me/+Wu6uhWnoOWxlOTQ1)

<img src="assets/screenshots/banner.webp" alt="Five WhatsYap screens on a quilt of Material 3 shapes: the Chats tab, chat info in the dark theme, a group with quick reactions, the Communities tab in the dark theme, and the chat list next to an open chat with the phone sideways" width="100%" />

<sub>Real app screens with made-up names and chats.</sub>

</div>

> [!IMPORTANT]
> **You need to keep the WhatsApp app installed on your phone.** WhatsYap connects to your account as a linked device, the same way WhatsApp Web does. It doesn't replace WhatsApp.

## As close to WhatsApp as it can be

WhatsYap is meant to work the way you already know. Chats, groups, communities, channels and status updates are where you expect them, and it follows WhatsApp's own rules and limits. What's different is the design: Material 3 Expressive colors, shapes and motion on every screen.

## What you get

| | |
| --- | --- |
| **Main screen** | Up to four accounts in one inbox, with colors to tell them apart, and quick filters for groups and people |
| **Chats** | Replies, reactions, edits, polls, link previews, stickers, GIFs and disappearing messages |
| **Groups** | Member photos, pinned messages, mentions, and who is typing or online |
| **Communities** | All groups of a community in one place, including the ones you haven't joined |
| **Status and channels** | Post updates, see who viewed them, and follow or create channels |
| **Voice notes** | Record, pause, play faster, or turn them into text on your phone |
| **Photos** | Crop, draw, write and add filters before you send |
| **Big screens** | Chat list and chat side by side on tablets and foldables |

It speaks English, Arabic, Spanish, French, Italian and Turkish.

## What we won't add

These are left out on purpose, and there are no plans to change that:

- **No calls in the app.** The call buttons start the call in WhatsApp.
- **No view-once tricks.** View-once photos and messages can't be saved or reopened here.
- **No reading deleted messages.** When someone deletes a message, it's gone here too.
- **No bulk sending.** No mass messages, auto-replies or scheduled messages.

## How it stays safe

- **It behaves like a normal linked device.** The features that get accounts into trouble aren't in it.
- **It doesn't hammer WhatsApp.** It waits between reconnects and never resends a message by itself when it isn't sure the first one arrived.
- **Your data stays on your phone.** Chats, media and login are stored on your device. WhatsYap has no server of its own. Once a day, when you open it, it asks GitHub whether a new version is out.

> [!WARNING]
> Ban-resistant doesn't mean ban-proof. WhatsYap is unofficial, WhatsApp doesn't allow clients like it, and any account that uses one can be restricted or banned.

## Install

1. Keep WhatsApp installed and signed in on your phone.
2. Download the APK from the [latest release](https://github.com/creativeidiot123/whatsyap/releases/latest) and open it. It works on 64-bit ARM phones with Android 8.0 or newer, which is nearly every current phone.
3. Open WhatsYap and tap **Link WhatsApp**.
4. In WhatsApp, go to **Linked devices → Link a device**.
   - **Both apps on the same phone:** choose **Link with phone number instead** and enter the code WhatsYap shows.
   - **WhatsYap on another device:** scan the QR code it shows.

## Build it yourself

You need the Android SDK, NDK 27, JDK 17 or newer, Gradle, and Rust with the `aarch64-linux-android` target.

```bash
bash engine/build-android.sh
gradle :app:assembleDebug
```

On Windows, build the engine with `.\engine\build-android.ps1 -Abi arm64-v8a`.

The app in `app/` is Kotlin and Jetpack Compose. The engine in `engine/` is Rust, on top of [whatsapp-rust](https://github.com/oxidezap/whatsapp-rust). See [app/README.md](app/README.md) for testing and more detail.

## Join us

Questions, ideas or a bug to report? Join the [WhatsYap group on Telegram](https://t.me/+Wu6uhWnoOWxlOTQ1).

## Made by

[creativeidiot123](https://github.com/creativeidiot123), with [Claude](https://claude.com/claude-code).

WhatsYap is released under the [MIT license](LICENSE). It is an independent project, not affiliated with or endorsed by WhatsApp LLC or Meta Platforms, Inc.
