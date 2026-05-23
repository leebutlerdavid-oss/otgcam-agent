# OTGCam Agent — Setup Guide

## Table of Contents
1. [Create a Telegram Bot](#1-create-a-telegram-bot)
2. [Get Your Telegram Chat ID](#2-get-your-telegram-chat-id)
3. [Define Your Agent ID](#3-define-your-agent-id)
4. [Build the APK via GitHub Actions](#4-build-the-apk-via-github-actions)
5. [Build the APK Locally](#5-build-the-apk-locally)
6. [Install on the Device](#6-install-on-the-device)
7. [First-Launch Configuration](#7-first-launch-configuration)
8. [Grant "Display Over Other Apps" Permission](#8-grant-display-over-other-apps-permission)
9. [Disable Battery Optimisation](#9-disable-battery-optimisation)
10. [Earpiece Button Reference](#10-earpiece-button-reference)
11. [Troubleshooting](#11-troubleshooting)

---

## 1. Create a Telegram Bot

1. Open Telegram and search for **@BotFather**.
2. Send `/newbot`.
3. Follow the prompts — choose a name (e.g. `OTGCam Field Bot`) and a username ending in `bot`
   (e.g. `otgcam_field_bot`).
4. BotFather will reply with your **Bot Token** — a string like:
   ```
   7412036890:AAHk3lf-mGh5TxJzYkPQr2wNfDsaBcDeFgH
   ```
   Copy this. It is a secret; do not share it publicly.
5. To enable the bot to receive messages in a group, send `/setprivacy` → select your bot → **Disable**.

---

## 2. Get Your Telegram Chat ID

### Option A — Private chat (simplest)
1. In Telegram, start a conversation with your bot by clicking its link or searching its username.
2. Send any message to it (e.g. `hello`).
3. Open this URL in a browser (replace `YOUR_BOT_TOKEN`):
   ```
   https://api.telegram.org/botYOUR_BOT_TOKEN/getUpdates
   ```
4. Look for `"chat":{"id":` in the JSON response. The number is your **Chat ID** (positive for
   private chats, e.g. `912345678`).

### Option B — Group or channel
1. Add the bot to your group or channel as an administrator.
2. Send a message in the group.
3. Call `getUpdates` as above. For a group the ID is a large negative number
   (e.g. `-1001234567890`). For a channel use the channel ID (also negative).

---

## 3. Define Your Agent ID

The Agent ID is a short alphanumeric label you choose to identify this specific device.
It must match exactly between the Agent app and the Receiver app.

Examples: `field01`, `alpha`, `unit3`

Rules:
- Only letters and digits (no spaces, no special characters).
- Case-sensitive — `Field01` ≠ `field01`.
- Maximum 32 characters.

---

## 4. Build the APK via GitHub Actions (recommended)

1. **Fork or push** this project to your own GitHub repository.
   The repo root should contain `gradlew`, `app/`, `build.gradle`, etc.
2. Go to your repository on GitHub → **Actions** tab.
3. If prompted, click **"I understand my workflows, enable them"**.
4. Click **Build OTGCam Agent APK** in the left sidebar.
5. Click **Run workflow** → **Run workflow** (green button).
6. Wait ~4–8 minutes for the build to complete.
7. Click the completed workflow run → scroll to **Artifacts** → download
   **otgcam-agent-debug-N**.
8. Unzip the artifact to retrieve `app-debug.apk`.

The workflow file is at `.github/workflows/build.yml` — no secrets or signing keys are required
for a debug build.

---

## 5. Build the APK Locally

**Prerequisites:** Android Studio Electric Eel (2022.1.1) or newer, JDK 17.

```bash
# Clone your repository
git clone https://github.com/YOUR_USERNAME/otgcam-agent.git
cd otgcam-agent

# Generate the Gradle wrapper JAR if it is missing
gradle wrapper --gradle-version 8.2.1   # only needed once

# Build the debug APK
./gradlew assembleDebug

# The APK will be at:
# app/build/outputs/apk/debug/app-debug.apk
```

If `gradle` is not on your PATH, open the project in Android Studio and use
**Build → Build Bundle(s)/APK(s) → Build APK(s)**.

---

## 6. Install on the Device

Connect the field device via USB with USB debugging enabled
(**Settings → Developer Options → USB Debugging**).

```bash
# Install
adb install app/build/outputs/apk/debug/app-debug.apk

# Verify installation
adb shell pm list packages | grep otgcam
```

To reinstall (update) over an existing installation:
```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

---

## 7. First-Launch Configuration

1. Open **OTGCam Agent** on the device.
2. The setup screen appears. Enter:
   - **Bot Token** — from BotFather (§1)
   - **Chat ID** — from §2
   - **Agent ID** — from §3
3. Tap **Save and Continue**.
4. The main status screen appears. Grant all requested permissions.
5. Grant "Display Over Other Apps" (see §8).
6. Tap **Start Service**.
7. Connect the UVC camera via the OTG adapter — the phone will vibrate for 3 seconds.

---

## 8. Grant "Display Over Other Apps" Permission

This permission is required to keep the UVC camera surface alive while the screen is off.

| Android version | Path |
|---|---|
| Android 6–9 | Settings → Apps → OTGCam Agent → Advanced → Draw over other apps |
| Android 10–12 | Settings → Apps → OTGCam Agent → Display over other apps |
| Android 13+ | Settings → Apps → Special app access → Display over other apps → OTGCam Agent |

The app will open this settings page automatically on first launch.
Toggle the switch to **Allowed** and return to the app.

---

## 9. Disable Battery Optimisation

Android's battery optimisation will kill the background service after a few minutes on most
devices unless you disable it. Follow the steps for your device manufacturer.

### Stock Android (Pixel, Android One)
Settings → Battery → Battery Saver → App battery usage → OTGCam Agent → **Unrestricted**

### Samsung (One UI)
Settings → Apps → OTGCam Agent → Battery → **Unrestricted**

Also: Settings → Device Care → Battery → Background usage limits → disable "Put unused apps to sleep"

### Xiaomi / MIUI
Settings → Apps → Manage apps → OTGCam Agent → Battery saver → **No restrictions**

Also: Settings → Battery & Performance → App battery saver → OTGCam Agent → **No restrictions**

Also enable **Autostart**: Settings → Apps → Manage apps → OTGCam Agent → toggle Autostart **ON**

### OnePlus / OxygenOS
Settings → Battery → Battery Optimization → OTGCam Agent → **Don't optimize**

Also: Settings → Apps → OTGCam Agent → Battery → **Allow background activity**

---

## 10. Earpiece Button Reference

| Taps within 600 ms | Action |
|---|---|
| **1 tap** | Capture photo → vibrate 150 ms on capture, 2× vibrate on upload |
| **2 taps** | Record 30-second video → vibrate 150 ms when recording starts, 2× on upload |
| **3 taps** | Start live call (if idle) / End call (if live) |

Works with: wired earphones (KEYCODE_HEADSETHOOK), Bluetooth headsets, AirPods (KEYCODE_MEDIA_PLAY_PAUSE).

---

## 11. Troubleshooting

| Problem | Cause | Solution |
|---|---|---|
| UVC camera not detected | OTG adapter not granting USB host mode | Confirm adapter is a **USB OTG host** adapter, not a charge-only cable. Try a powered OTG hub. |
| Camera detected but no frames | Overlay permission denied | Grant "Display over other apps" (§8) and restart the service. |
| Service stops after ~5 minutes | Battery optimisation | Follow §9 for your device manufacturer. |
| Photos not appearing in Telegram | Wrong Chat ID | Verify Chat ID via `getUpdates` (§2). Negative IDs for groups require the `-` prefix. |
| Bot token rejected (401) | Token has spaces or newline | Re-copy from BotFather; do not include any whitespace. |
| Earpiece button not responding | Audio focus issue | Tap Start Service before connecting earphones. Check that no other media app holds audio focus. |
| Calls never connect | Agent ID mismatch | Both Agent and Receiver apps must have identical Agent ID values (case-sensitive). |
| Live call audio echo | Speaker mode active | Disable speakerphone in the Receiver's call screen. |
| "Cannot capture: camera not connected" | Camera session dropped | Disconnect and reconnect the OTG camera. If persistent, stop and restart the service. |
| Service crashes immediately | Missing permissions | Open the app, go to Settings → Apps → OTGCam Agent, and grant Camera, Microphone, and Storage. |
| App crashes on first launch | Encrypted prefs corruption | Uninstall and reinstall the app, then re-enter credentials. |
| Upload queued indefinitely | No internet / mobile data | Confirm internet access. The queue drains automatically on the next successful upload. |
| Vibration not firing | Do Not Disturb enabled | Disable Do Not Disturb, or add OTGCam Agent to DND exception list. |
| Service does not restart after reboot | Autostart blocked (Xiaomi / Samsung) | Enable Autostart in manufacturer settings (see §9). |

---

> **Icon note:** The launcher icon is a placeholder vector. Replace
> `app/src/main/res/drawable/ic_launcher_fg.xml` with your custom icon before distributing
> a production build.

> **Signing note:** The APK built by `assembleDebug` is signed with the Android debug keystore
> and is suitable for testing and sideloading. For a production release build a release keystore,
> configure `signingConfigs` in `app/build.gradle`, and run `assembleRelease`.
