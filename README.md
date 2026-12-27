# HotspotTiles

**One-tap Android Quick Settings tiles to switch between `2.4 GHz` (Wi-Fi 6 Off) and `5 GHz` (Wi-Fi 6 On) hotspots — no root, no Shizuku required.**

![Android 13+](https://img.shields.io/badge/Android-13%2B-3DDC84?logo=android&logoColor=white)
![No Root](https://img.shields.io/badge/Root-Not%20Required-blue)
![Standalone](https://img.shields.io/badge/Shizuku-Not%20Required-teal)
![License: MIT](https://img.shields.io/badge/License-MIT-yellow.svg)

---

## The Problem It Solves

Modern Android phones default to **5 GHz + Wi-Fi 6 (`802.11ax`)** for mobile hotspots, which is great for speed—but breaks compatibility with older secondary phones, laptops, handheld consoles, and IoT devices that only support **2.4 GHz**.

Normally, switching back and forth means long-pressing the Hotspot tile, digging into Hotspot settings, toggling Wi-Fi 6 off, changing the AP band, and waiting for the hotspot to restart—every single time.

**HotspotTiles** puts dedicated preset buttons directly in your Control Center so you can flip between **2.4 GHz** and **5 GHz + Wi-Fi 6** in a single tap.

---

## Screenshots

| Control Center Tiles | Main App Dashboard | Setup Guide |
| :---: | :---: | :---: |
| <img src="assets/qs-tiles.png" width="240" alt="Quick Settings Tiles" /> | <img src="assets/app-main.png" width="240" alt="Main App" /> | <img src="assets/setup-guide.png" width="240" alt="Setup Guide" /> |

---

## Features

- **100% Standalone (No Root, No Shizuku):** Built-in Wireless ADB pairing spawns a lightweight local `app_process` daemon (`uid=2000`) directly on your phone.
- **Instant Control Center Presets:**
  - **`2.4 GHz`** — Switches to 2.4 GHz and disables Wi-Fi 6 (`802.11ax`) for maximum compatibility.
  - **`5 GHz · 6`** — Switches to 5 GHz and enables Wi-Fi 6 for maximum speed.
  - **`Dual Band`** *(auto-unlocked on supported hardware)* — Simultaneous 2.4 + 5 GHz Bridged AP.
- **Automatic Hardware Detection:** Probes your Wi-Fi chip on startup and automatically adapts to 2.4 GHz-only phones, standard switchable dual-band phones, and simultaneous dual-band (DBS) phones.
- **Live State Sync:** Automatically stays in sync with Android's stock Hotspot tile—no stuck states.
- **One-Tap Tile Setup:** Pin tiles straight to your Control Center from inside the app.

---

## Installation & Setup

### Requirements
- **Android 13 or higher** (API 33+)
- **Developer Options** enabled on your phone

### 1. Install the APK
Download the latest APK from the [Releases](../../releases) page and install it on your device.

### 2. One-Time Wireless Debugging Pairing
1. Connect to any Wi-Fi network and open **Settings → Developer options → Wireless debugging** (turn it ON).
2. Open **HotspotTiles** and tap **Pair Device**.
3. In Wireless debugging, tap **Pair device with pairing code**.
4. Enter the **6-digit pairing code** directly into the HotspotTiles notification.

> You only need to pair **once**—the RSA key is saved locally and survives reboots.

### 3. Start the Service
1. Tap **Start Service** in HotspotTiles.
2. The local daemon starts in the background and automatically grants `WRITE_SECURE_SETTINGS` so future starts are one-tap.
3. Tap the **Add to Control Center** buttons to pin **`2.4 GHz`** and **`5 GHz · 6`** to your Quick Settings panel.

### After a Phone Reboot
- Switching Wi-Fi networks, turning Wi-Fi off, or using mobile data **will not** stop the service.
- After a full **device reboot**, simply connect to Wi-Fi for a moment, open **HotspotTiles**, and tap **Start Service** once.

---

## Tested Devices

OEMs handle `SoftApConfiguration` and Quick Settings differently. Tested so far:

| Device | Android / ROM | Supported Modes | Status |
| :--- | :--- | :--- | :--- |
| Motorola Edge 50 Neo | Android 16 (Hello UI) | 2.4 GHz, 5 GHz + Wi-Fi 6 | ✅ Working |

> Tested HotspotTiles on another phone? Open a [Device Compatibility Report](../../issues/new?template=device_report.md) or a PR to add it to this table.

---

## How It Works

Android restricts `WifiManager.setSoftApConfiguration()` and `TetheringManager.startTethering()` to privileged system/shell callers. HotspotTiles uses built-in Wireless ADB (`libadb-android`) to launch a minimal background `app_process` daemon on `127.0.0.1:24567` running as `com.android.shell` (`uid=2000`). The app and Quick Settings tiles communicate with that local socket to read capabilities, update `SoftApConfiguration` (preserving your SSID and password), and cleanly restart tethering.

---

## Building from Source

```bash
git clone https://github.com/shreyansh-deb/HotspotTiles.git
cd HotspotTiles
./gradlew :app:assembleDebug
```
