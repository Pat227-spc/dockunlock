# [GUIDE] Turn a Lenovo HA-200 Smart Dock into a normal Bluetooth speaker

## The problem
The Lenovo HA-200 dock is a great little speaker, but it won't pair with a normal phone or tablet out of the box. It only works after a Lenovo Alexa Smart Tab has "woken" it once. No Smart Tab, no sound — so tons of these docks sit dead in drawers and bins.

## The solution
The dock only needs **one** Bluetooth command, sent **one time**. After that it behaves like any normal Bluetooth speaker: hold its Bluetooth button and pair whatever you want. No root, no flashing, no Amazon account.

**Download & source:** APK, full source, and build steps are on GitHub (MIT, open): https://github.com/Pat227-spc/dockunlock  — APK is under **Releases**.

The easy way is a small Android app (DockUnlock) that sends that command and starts pairing. For tinkerers, the one-time unlock could also be done from a web browser (Web Bluetooth) or on an iPhone (nRF Connect) — see the technical section below.

## How to do it

**Step 1 — Unlock the dock (once):**
- **Android (easiest):** install DockUnlock, tap **Unlock Dock**, then tap **Pair** when it asks.

**Step 2 — Pair anything:**
- Hold the dock's Bluetooth button until it's in pairing mode, then pair from your phone, tablet, or computer like any other speaker.

That's it. The dock needs wall power, and you only ever do Step 1 once per dock.

**Other ways (untested):** the one-time unlock in Step 1 can also be done from a web browser (Web Bluetooth, Chrome/Edge) or on an iPhone with nRF Connect — both are unverified so far, see the technical section. The whole project is **open source (MIT)**, so anyone is free to build it, tweak it, or roll their own version — DIY away.

## Why this works (short version)
Lenovo's Smart Tab firmware quietly sends the dock a short activation signal the first time it docks. A plain device never sends it, so the dock stays locked. This sends that same signal yourself, then kicks off pairing. We also found the dock doesn't actually need to be charging your device for this to work, even though the official firmware checks for it.

## What's tested
- **Confirmed:** unlock + audio on two docks using a Lenovo tablet, and an iPhone paired afterward.
- **Not yet tested:** the Android app on other devices, the browser method, and other dock models/firmware.

## Technical details (for tinkerers)
- One-time activation = a single GATT write of the device's **6-byte Bluetooth MAC**:
  - Service: `D7AAEA88-4B83-493C-B6CF-1C5BD964E34C`
  - Characteristic: `72E8A3F7-62B5-4133-B5F6-77DC10F37786`
- In stock firmware only Vega (Alexa Show Mode) sends this, and only while the tablet reports `charge_dock`. You can skip that charge gate.
- On Android, after the write is confirmed, pairing is started with `createBond()` on the dock's **classic** address (the BLE address with the first byte inverted); the user taps Pair.
- Android 12+ may require the BLUETOOTH_ADVERTISE permission.
- **Browser (no app):** a page using Web Bluetooth can write to the service/characteristic above from Chrome or Edge. *(Unverified)*
- **iPhone (no app store app needed beyond a BLE tool):** using nRF Connect, connect to "Lenovo Smart Dock…", write a 6-byte BYTE ARRAY to the characteristic above. *(Unverified)*

Use at your own risk. Not affiliated with Lenovo or Amazon.
