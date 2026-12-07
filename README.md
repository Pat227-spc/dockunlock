# Dock Unlock: use a Lenovo HA-200 Smart Dock as a normal Bluetooth speaker

## What it does
- The HA-200 dock needs a **one-time activation**: a Bluetooth LE write of a 6-byte Bluetooth MAC to
  service `D7AAEA88-4B83-493C-B6CF-1C5BD964E34C`, characteristic `72E8A3F7-62B5-4133-B5F6-77DC10F37786`.
- Only the Alexa "Vega" app on Lenovo's Alexa Smart Tabs sends that write, and only while it detects the tablet is docked.
- After activation, the dock's **Bluetooth button** puts it in normal pairing mode, and any phone, tablet or laptop can pair.
- These tools send the activation write without Vega, without root, without flashing, and without an Amazon account.

## The flow
**Step 1: Unlock once.**
- **Android app** `releases/DockUnlock-1.0.apk` (any Android 6.0+ device with BLE).
- Alternatives for tinkerers (not shipped): a web browser (Web Bluetooth) or an iPhone (nRF Connect), see below.

**Step 2: Pair any device.** Hold the dock's **Bluetooth button** until it enters pairing mode, then pair from your device's Bluetooth settings (look for "Lenovo Smart Dock …").

Power: **the dock needs wall power. The device sending the unlock does not need to be charging on the dock** (tested on 2 docks; dock 2 was not pogo-charging).

## Android app
1. Install `releases/DockUnlock-1.0.apk` (sideload; allow "install unknown apps" for your file manager).
2. Turn on Bluetooth. On Android 11 and older, also turn on Location (needed for BLE scans).
3. Allow the Bluetooth permission when asked (Location on Android 11 and older).
4. If the app can't read this device's Bluetooth address, it shows **"Enter this device's Bluetooth address"**:
   - Why: "Android hides this device's Bluetooth address from apps."
   - Where: **Settings › About phone / About tablet › Status › Bluetooth address** (menu names vary).
   - Tap **Open Settings** (opens the device-info page), copy the address, come back, paste it, tap **Save**.
   - Format `XX:XX:XX:XX:XX:XX`. It's saved, so you only do this once.
5. Keep the device near the dock, tap **Unlock Dock**.
6. Status steps: *Searching → Found dock XXXX → Sending unlock → Unlocked → Playing through dock*.
   - If more than one dock is found, pick yours.
   - When the **Pair** popup appears, tap **Pair**.
7. Errors and retry:
   - **No dock found** → move closer, check the dock's wall power, **Try again**.
   - **The unlock failed** (write rejected or not confirmed) → **Try again**.
   - **No Pair popup by 30 s** → fallbacks appear: **Make this device discoverable**, **Send pairing request again**, or open Bluetooth settings.
   - **No pairing after 60 s** → try the fallbacks, check wall power, **Try again**.
   - **Dock audio disconnected** (A2DP can drop once right after pairing) → **Connect audio**, then tap the dock under Settings › Connected devices / Bluetooth.
8. One device plays through one dock at a time (observed so far).

How the app pairs: about 1.5 s after the unlock write is confirmed (status=0), it disconnects BLE and calls `createBond()` on the dock's classic address (BLE address with first byte inverted). It never uses `setPairingConfirmation` or `abortBroadcast`.

## Alternative methods (for tinkerers)
The one-time unlock could also be done from a web browser (Web Bluetooth) or on an iPhone (nRF Connect). These are possible alternatives, not shipped tools, and are untested. The iPhone steps are below.

## iPhone fallback: nRF Connect (no Android or Chrome device)
Unverified: not tested yet.
1. Install **nRF Connect for Mobile** (Nordic Semiconductor) from the App Store.
2. Find a Bluetooth address to send (your iPhone: Settings › General › About › Bluetooth).
3. Plug the dock into wall power. Open nRF Connect and scan.
4. Find **Lenovo Smart Dock …** and tap **Connect**.
5. Open service **D7AAEA88-4B83-493C-B6CF-1C5BD964E34C**.
6. On characteristic **72E8A3F7-62B5-4133-B5F6-77DC10F37786**, tap the **write (↑)** icon.
7. Choose **BYTE ARRAY / HEX**, enter the 6 bytes in display order with no separators, e.g. `AABBCCDDEEFF`, tap **Send/Write**.
8. Do Step 2: hold the dock's Bluetooth button, then pair from iPhone Settings › Bluetooth.

## Finding your Bluetooth address
- **Android:** Settings › About phone / About tablet › Status › Bluetooth address (menu names vary).
- **iPhone/iPad:** Settings › General › About › Bluetooth.
- **Windows:** Settings › Bluetooth & devices › Devices › More Bluetooth options › Hardware tab (Bluetooth radio address); or `getmac /v /fo list`.
- **Mac:** Option + Apple menu › System Information › Bluetooth › "Bluetooth Controller" › Address.

## Tested hardware
- A Lenovo TB-X606F with 2 docks: unlock + audio **Confirmed** (test app).
- An iPhone paired via the dock's Bluetooth button on an unlocked dock: **Confirmed** (1 dock).

## Untested (Unverified)
- The new Android app on any device, including the TB-X606F.
- Web Bluetooth page; iPhone nRF Connect unlock.
- Other dock firmware/models; persistence after dock reset or power loss; multi-dock/multi-device; a 2GB tablet.

## Repository layout
- `app/` — Android app source (Java, no AndroidX) and `app/tools/build.sh`.
- `releases/DockUnlock-1.0.apk` — signed release APK (also attached to GitHub Releases).
- `docs/WRITEUP.md` — technical write-up. `docs/XDA_POST.md` — forum post text. `docs/screenshot.png` — app screen.
- `LICENSE` — MIT.

## Build and signing
- Source: `app/` (Java, no AndroidX). Build: `ANDROID_SDK_ROOT=/path/to/android-sdk KS_PASS=… tools/build.sh` (aapt2 → javac → d8 → zipalign → apksigner). Set `ANDROID_SDK_ROOT` to your Android SDK (needs build-tools 35.0.0 and platforms/android-35).
- minSdk 23, targetSdk/compileSdk 35.
- Signed with a **self-made release key**, certificate DN `CN=DockUnlock`, cert SHA-256 `70a9a2df21c03bd8c3a42dd71e63b9ca351b164b65667ff9f8de2a721bb55f20`. Check this fingerprint before installing.

## Use at your own risk
These tools send a Bluetooth setting to the dock. It isn't a firmware flash, but there's no guarantee for other dock firmware or models. Not affiliated with Lenovo or Amazon.

## Privacy concerns

Privacy — what this app does and doesn't do:
- It has no internet access (requests no INTERNET permission), so nothing it reads can leave your device. No analytics, accounts, tracking, or server logging.
- Why it asks for Location: Android 11 and older require Location permission for any app that scans for Bluetooth devices; it's an OS rule. This app uses it only to find your dock. On Android 12+ it uses the newer Bluetooth permissions and doesn't ask for location.
- It does not use GPS, and it never reads your location. It only checks whether the Location setting is switched on, because Android requires that for Bluetooth scanning on older versions.
- All it does: reads your device's own Bluetooth address and sends it once to the dock over Bluetooth to unlock the speaker.

Made by Team Pat and Grok Bot
