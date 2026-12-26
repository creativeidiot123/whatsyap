<div align="center">

<img src="assets/screenshots/banner.webp" alt="WhatsYap showing the Chats tab, the Communities tab, a chat and a group" width="100%" />

# WhatsYap

**An unofficial WhatsApp client for Android with a Material 3 Expressive design, built to keep the risk of a ban low.**

[![Latest release](https://img.shields.io/github/v/release/creativeidiot123/whatsyap?include_prereleases&style=for-the-badge&labelColor=0d1117&color=2BC46D)](https://github.com/creativeidiot123/whatsyap/releases)
[![Android 8.0+](https://img.shields.io/badge/Android-8.0%2B-3DDC84?style=for-the-badge&labelColor=0d1117)](#download)
[![License](https://img.shields.io/github/license/creativeidiot123/whatsyap?style=for-the-badge&labelColor=0d1117&color=8957e5)](LICENSE)

[**Features**](#features) · [**What it won't do**](#what-it-wont-do) · [**Ban risk**](#ban-risk) · [**Download**](#download) · [**Build**](#build-it-yourself)

<sub>The names, chats and groups in the pictures are made up.</sub>

</div>

> [!IMPORTANT]
> **Keep WhatsApp installed on your phone.** WhatsYap links to your account as a linked device, like WhatsApp Web does. You need the official app to link it, to make calls and to keep your account active.

WhatsYap aims to stay as close to WhatsApp as it can. It follows WhatsApp's own rules and limits, and changes how the app looks and feels.

## Features

- **Up to four accounts in one inbox.** Each has its own color, and you can filter by account.
- **Chats and groups.** Replies, reactions, mentions, polls, pinned and starred messages, disappearing messages, and who is typing or online.
- **Communities and channels.** See a community's groups, join new ones, and follow or create channels.
- **Voice notes.** Record, pause, play faster, or turn them into text on your phone (Android 13 and up).
- **Photos, videos, stickers and GIFs.** Edit a photo before you send it, or make your own stickers.
- **Status updates.** Post text, photos and videos, and see who viewed them.
- **Material 3 Expressive.** Light and dark themes, smooth motion, and a two-pane layout on tablets and foldables.
- **Six languages.** English, Arabic, Spanish, French, Italian and Turkish.

## What it won't do

We have no plans to add these:

- **Calls inside the app.** The call buttons hand the call over to WhatsApp.
- **Saving or reopening view-once messages.** You open those in WhatsApp.
- **Showing deleted messages.** If someone deletes a message, it's gone here too.
- **Bulk sending.** No mass messages, auto-replies or planned messages. Forwarding has the same limits as WhatsApp.

## Ban risk

WhatsYap is built to act like a normal linked device. It leaves out the features above, waits between reconnects, and never repeats a message by itself when it isn't sure the first one went through.

That keeps the risk low, but it can't remove it. WhatsApp doesn't allow unofficial clients and can restrict or ban an account that uses one. Don't use WhatsYap with an account you can't afford to lose.

Your chats, media and login stay on your phone. WhatsYap has no server of its own.

## Download

1. Keep WhatsApp installed and signed in on your phone.
2. Get the APK from [Releases](https://github.com/creativeidiot123/whatsyap/releases). Most phones need the `arm64-v8a` file. If that one doesn't install, use `universal`.
3. In WhatsYap, tap **Link WhatsApp**. In WhatsApp, open **Linked devices** and tap **Link a device**. If both apps are on the same phone, choose **Link with phone number instead** and enter the code WhatsYap shows. If WhatsYap is on another device, scan its QR code.

WhatsYap needs Android 8.0 or newer. It installs as a new app, so it won't update or replace Wupp.

## Build it yourself

You need the Android SDK, NDK 27, JDK 17 or newer, Gradle, and Rust with the Android target for your phone.

```bash
bash engine/build-android.sh
gradle :app:assembleDebug
```

On Windows, build the engine with `.\engine\build-android.ps1 -Abi arm64-v8a`.

- `app/` is the Android app, in Kotlin and Jetpack Compose.
- `engine/` is the Rust engine that talks to WhatsApp.
- [app/README.md](app/README.md) covers testing, and [architecture.md](architecture.md) explains how it fits together.

## Credits and license

Built with [whatsapp-rust](https://github.com/oxidezap/whatsapp-rust), Jetpack Compose, Material 3, Room and Media3. Released under the [MIT license](LICENSE).

WhatsYap is an independent project. It is not affiliated with or endorsed by WhatsApp LLC or Meta Platforms, Inc. WhatsApp is a trademark of its owner.
