---
name: android-run-and-break
description: "Use after changing WhatsYap UI, behavior, lifecycle, permissions or background work: run it on the emulator, take screenshots, then try to break it (process death, offline, permissions, large text, Arabic, dark, rotation, Doze)."
---

# Run it and try to break it

Reading code and passing a build don't show that a feature works. Use the app before saying it does. Every command here was run on the `Pixel_4a` emulator (API 35).

## Safety first

- **Emulator only.** The user's own phone is often connected over wireless adb and holds real linked accounts. Put `-s emulator-5554` on every command. Never run plain `adb`, `connectedAndroidTest` or `installDebug`, which can pick the phone.
- **No linked accounts** on that emulator, and never pair one to test. The harness uses made-up chats and a fake server, so nothing reaches WhatsApp.
- Note each setting before changing it and put it back at the end, also after a failure.
- Ask before clearing app data, uninstalling, or wiping the emulator.

## 1. Start

Run in Git Bash. `MSYS_NO_PATHCONV` stops it from rewriting `/sdcard` paths.

```bash
export PATH="$PATH:$LOCALAPPDATA/Android/Sdk/platform-tools:$LOCALAPPDATA/Android/Sdk/emulator" MSYS_NO_PATHCONV=1
E="adb -s emulator-5554"; P=com.ankit.whatsyap; SHOTS=/sdcard/Android/data/$P/files/shots
adb devices
```

If `emulator-5554` is missing, start it as a background task. Without `-gpu host` the emulator itself dies when a chat opens.

```bash
emulator -avd Pixel_4a -no-window -no-audio -no-snapshot-save -no-snapshot-load -gpu host
```

Build with `:app:assembleDebug :app:assembleDebugAndroidTest`, and check that both APKs are newer than your last edit. Then install:

```bash
$E install -r -t app/build/outputs/apk/debug/WhatsYap-*-universal-debug.apk
$E install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
```

## 2. See it

`WholeAppTest` opens the real app with fake chats. `FeatureScreensTest` opens single screens. Clear old pictures first, or you will judge a stale one.

```bash
run() { $E shell am instrument -w -e class $P.$1 -e homeUi true -e mediaUi true -e shots true "${@:2}" $P.test/androidx.test.runner.AndroidJUnitRunner; }
$E shell rm -f "$SHOTS/*.png"
run WholeAppTest
$E pull $SHOTS <scratch folder>
```

- Without `-e homeUi true` and `-e mediaUi true` tests skip silently and still say OK.
- Add `-e dark true` for the dark theme. Each class takes under a minute. Run one at a time.
- **Open the pictures and look at them.** Several side by side in one image is enough for a first look. Open the full size where something seems off.
- If your screen isn't in the harness, add it there with `shoot("name")`. That also keeps it covered later.
- For one picture of whatever is on screen: `$E shell screencap -p /sdcard/s.png`, then `$E pull /sdcard/s.png`. In PowerShell, redirecting `exec-out` corrupts the file.

## 3. Break it

Pick the rows your change can touch, and at least one for any behavior change. Say what should happen **before** you try it.

| Try | Command | Undo |
|---|---|---|
| Text at 200% | `$E shell settings put system font_scale 2.0` | `... font_scale 1.0` |
| Arabic, right to left | `$E shell cmd locale set-app-locales $P --locales ar` | `... --locales ""` |
| Rotate | `$E shell wm user-rotation lock 1` | `$E shell wm user-rotation free` |
| Animations off | `$E shell settings put global animator_duration_scale 0` | `$E shell settings delete global animator_duration_scale` |
| Process death | `$E shell input keyevent HOME`, wait a second, `$E shell am kill $P`, check `$E shell pidof $P` is empty, then `$E shell am start -W -n $P/.MainActivity` | none |
| Offline | `$E shell cmd connectivity airplane-mode enable` | `... disable`, or as it was |
| Permission taken away | `$E shell pm revoke $P android.permission.POST_NOTIFICATIONS` (this also stops the app) | `$E shell pm grant ...` |
| Doze | `$E shell dumpsys battery unplug`, then `$E shell dumpsys deviceidle force-idle` | `$E shell dumpsys deviceidle unforce`, then `$E shell dumpsys battery reset` |

Also try what a real person does: double-tap the main button, press Back halfway, leave and return, paste a very long text, send only an emoji.

After each one, look for a crash:

```bash
$E logcat -d -b crash | tail -20
```

## 4. Read the result honestly

- A harness failure under 200% text or Arabic can be the test's own assumption: some checks expect the last message to be on screen, or a word to appear once. Look at `app_failed.png` first, then decide whether the app or the test is wrong. Never loosen a test to hide an app bug.
- If the emulator goes offline, that is the emulator, not a crash in the app.
- Debug builds on an emulator say nothing about speed or battery.
- The emulator can't show phone-brand battery limits, real push timing or a real WhatsApp link. List those as `UNVERIFIED`.

A bug you find in your own change gets fixed and rerun. One that was there before gets reported, not fixed on the side.

## 5. Leave it as you found it

Undo each change, then check it:

```bash
$E shell settings get system font_scale
$E shell cmd locale get-app-locales $P
$E shell settings get global animator_duration_scale
$E shell dumpsys package $P | grep "POST_NOTIFICATIONS: granted"
```

Stop the emulator only if you started it: `$E emu kill`.

## Report

```text
Build tested (APK time) and device:
Screens looked at (theme, text size, language):
Tried to break: action -> expected -> what happened
Problems found, and whether they are new:
UNVERIFIED:
```

If you couldn't run it, say so and why. Don't replace this step with reading the code again.
