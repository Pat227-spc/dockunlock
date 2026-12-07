# Lenovo HA-200 Smart Dock unlock: write-up

## Privacy concerns

Privacy — what this app does and doesn't do:
- It has no internet access (requests no INTERNET permission), so nothing it reads can leave your device. No analytics, accounts, tracking, or server logging.
- Why it asks for Location: Android 11 and older require Location permission for any app that scans for Bluetooth devices; it's an OS rule. This app uses it only to find your dock. On Android 12+ it uses the newer Bluetooth permissions and doesn't ask for location.
- It does not use GPS, and it never reads your location. It only checks whether the Location setting is switched on, because Android requires that for Bluetooth scanning on older versions.
- All it does: reads your device's own Bluetooth address and sends it once to the dock over Bluetooth to unlock the speaker.

Confidence labels: **Confirmed** = checked on the device or in logs/code. **Likely** = strong source, not tested. **Unverified** = not tested.

## What we found
- The HA-200 dock needs a **one-time Bluetooth LE (BLE) activation**: one GATT write of a **6-byte Bluetooth MAC**, in display order.
  - Service `D7AAEA88-4B83-493C-B6CF-1C5BD964E34C`, characteristic `72E8A3F7-62B5-4133-B5F6-77DC10F37786`.
  - Source: decompiled Lenovo/Alexa "Vega" app (Show Mode) from the TB-X606FA firmware. **Confirmed in code.**
- Only **Vega** sends that write, and only when `isDocked()` is true (Lenovo `Settings.System DOCKSTATUS == 1`, set from the pogo `charge_dock` detect). **Confirmed in code.**
- After activation, holding the dock's **Bluetooth button** puts it in normal pairing mode, and **any device can pair**. **Confirmed on 1 dock (dock 1) with an iPhone.**

## What stops people
- Plain tablets and phones (for example the TB-X606F, or an iPhone) don't have Vega, so nothing sends the activation write.
- Vega only sends the write while it thinks the tablet is docked (`charge_dock` gate). A dock that isn't charging the tablet would be skipped by Vega. (Vega's logic, confirmed in code.)
- A dock that was never activated won't pair normally as a Bluetooth speaker.

## What we do differently
- We send the activation write ourselves, from a small app: service `D7AAEA88…`, characteristic `72E8A3F7…`, value = 6 raw bytes of a Bluetooth MAC in display order.
- We **skip the dock-charge gate**. Dock 2 was not pogo-charging the tablet (powered, lights on) and the unlock still worked. **Confirmed on dock 2.**
- On Android, about 1.5 s after the write returns status=0, the app starts pairing itself with `createBond()` on the dock's **classic** address (the BLE address with the first byte inverted, e.g. BLE `XX:XX:XX:AA:BB:CC` → classic `YY:XX:XX:AA:BB:CC`). The user taps **Pair** on the system popup.
- The app never calls `setPairingConfirmation` or `abortBroadcast` on the pairing request. In testing those suppressed the system popup and the dock's request timed out (BONDING → NONE after about 30 s).
- No root, no flashing, no Amazon account.

## Unique (Likely)
- No prior public documentation of this activation method was found in our earlier research. **Likely**, not proven: we didn't do an exhaustive search.

## Tested (Confirmed)
- **2 docks** (dock 1 and dock 2), both with a **Lenovo TB-X606F**, using the DockUnlock test app. We heard audio from the dock speakers on both.
- Dock 2 worked **without** pogo charging.
- **An iPhone** paired through the dock's Bluetooth button on an unlocked dock (dock 1) and played audio, with no app on the iPhone.

## Untested (Unverified)
- Unlocking from a **non-Lenovo Android** device (the new Android app).
- Unlocking from the **Web Bluetooth page** (Chrome/Edge, or Bluefy on iOS).
- Unlocking from an **iPhone with nRF Connect**.
- Other **dock firmware versions or dock models**.
- Whether activation **persists** after a dock reset or power loss.
- **Multi-dock / multi-device** use. So far, one tablet plays through one dock at a time.
- A **2GB tablet**.
- Whether the MAC in the write must belong to the device that will play audio, or any valid MAC works for a one-time activation.
- The 30-second fallbacks in the new app (make discoverable, re-send pairing request).
