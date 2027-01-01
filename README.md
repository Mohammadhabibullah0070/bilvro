<div align="center">

<img src="apps/app/assets/bilvro.png" alt="Bilvro logo" width="84" height="84" />

# Bilvro

**Fast, private file sharing between your Windows PC, Android phone,macOS,Linux and browser.**

No accounts. No ads. No cloud uploads. Just pick a file and send.

[![Version](https://img.shields.io/badge/version-v0.5.3-0f766e?style=flat-square)](https://github.com/Mohammadhabibullah0070/bilvro/releases/tag/v0.5.3)
[![Platforms](https://img.shields.io/badge/platforms-Windows%20%7C%20Android%20%7C%20macOS%20%7C%20Linux%20%7C%20iOS%20PWA-2563eb?style=flat-square)](https://bilvro.vercel.app/)
[![Price](https://img.shields.io/badge/price-Free-15803d?style=flat-square)](https://github.com/Mohammadhabibullah0070/bilvro/releases/tag/v0.5.3)
[![Account](https://img.shields.io/badge/account-Not%20required-64748b?style=flat-square)](https://bilvro.vercel.app/)
[![Privacy](https://img.shields.io/badge/transfer-Encrypted%20P2P-0f766e?style=flat-square)](#faq)

<br />

| Windows (64-bit) | Android (arm64) | macOS (Apple Silicon) | Linux (x64) | iPhone / iPad (PWA) |
| :---: | :---: | :---: | :---: | :---: |
| [**ZIP (19.7 MB)**](https://github.com/Mohammadhabibullah0070/bilvro/releases/download/v0.5.3/Bilvro-windows-x64.zip)<br /><sub>Windows 10/11</sub> | [**APK (37.7 MB)**](https://github.com/Mohammadhabibullah0070/bilvro/releases/download/v0.5.3/Bilvro-android-arm64.apk)<br /><sub>Android 8+</sub> | [**DMG (17.6 MB)**](https://github.com/Mohammadhabibullah0070/bilvro/releases/download/v0.5.3/Bilvro-macos-arm64.dmg)<br /><sub>M1–M4 Mac</sub> | [**TAR.GZ (25.6 MB)**](https://github.com/Mohammadhabibullah0070/bilvro/releases/download/v0.5.3/Bilvro-linux-x64.tar.gz)<br /><sub>64-bit Linux</sub> | [**Open Web App**](https://bilvro.vercel.app/send)<br /><sub>Add to Home Screen</sub> |

[Website](https://bilvro.vercel.app/) • [All Releases](https://github.com/Mohammadhabibullah0070/bilvro/releases) • [Report an Issue](https://github.com/Mohammadhabibullah0070/bilvro/issues)

</div>

---

## Which option should I use?

| Option | Best for | Needs same Wi-Fi? | Works on |
| :--- | :--- | :---: | :--- |
| **Same Wi-Fi (App)** | Huge videos, whole folders, fastest speeds | Yes | Windows & Android |
| **Different Networks (App)** | Sending across Wi-Fi & mobile data with a 6-digit code | No | Windows & Android |
| **Browser Only (`/send`)** | Quick sharing with zero installation | No | Windows, Android, iPhone & Mac |

---

## What Bilvro does

- **Any file, any size** — photos, videos, `.mkv`, `.zip`, PDFs, and whole folders stay intact and untouched.
- **Same Wi-Fi or anywhere** — send locally at full Wi-Fi speed with no internet, or across different networks using a 6-digit code.
- **Live progress you can actually read** — per-file progress bars, clear time remaining (`s` / `m` / `h`), and per-file **Pause / Resume / Skip** while other files keep sending.
- **One-tap in-app updates** — checks GitHub Releases automatically (or via **Settings → Check for updates**) and upgrades in place on Windows and Android with zero unzipping.
- **Searchable transfer history** — real filenames for LAN, Internet, and Browser `/send` transfers, filter pills (*All / Sent / Received / Failed*), and local date/time stamps.
- **Built for real-life interruptions** — WakeLock/WifiLock background reliability, QUIC keep-alive, and **Retry / Resume** from verified chunks if Wi-Fi drops.
- **Zero-copy Android storage** — receive and send large videos or nested folders straight to/from internal storage or your SD card without double-copying.
- **Everyday conveniences** — share directly from Android Gallery (`Share → Bilvro`), send copied text or links in one tap, and set a custom device name.
- **Private by design** — transfers are encrypted directly between devices with no accounts, no tracking, and no cloud storage.

---

## Quick start (3 simple steps)

### Option A — Same Wi-Fi (fastest)
1. Open **Bilvro** on both your Windows PC and Android phone (connected to the same Wi-Fi).
2. On **Home**, tap the other device when it appears.
3. Add your files or folders, click **Send encrypted**, and tap **Accept** on the other device.

### Option B — Different networks (6-digit code)
1. Open **Pair → Internet pair (across networks)** on both devices.
2. On one device, tap **Host internet code** to get a 6-digit code.
3. Enter that code on the other device, tap **Join over internet**, then go to **Send** and share your files.

### Option C — No install (browser)
1. Open **[bilvro.vercel.app/send](https://bilvro.vercel.app/send)** in any browser (works on iPhone, Mac, Windows, and Android).
2. Share the 6-digit code shown on screen with the other person (in another browser or inside the Bilvro app).
3. Drop your files in and accept the transfer.

---

## How to install

### Windows (`Bilvro-windows-x64.zip`)
1. Download **[Bilvro-windows-x64.zip](https://github.com/Mohammadhabibullah0070/bilvro/releases/download/v0.5.3/Bilvro-windows-x64.zip)** (19.7 MB).
2. Right-click the ZIP → **Extract All…**, then double-click `lan-transfer-app.exe`.
3. If Windows SmartScreen shows *"Windows protected your PC"*, click **More info → Run anyway** (this release isn't code-signed yet).

### Android (`Bilvro-android-arm64.apk`)
1. Download **[Bilvro-android-arm64.apk](https://github.com/Mohammadhabibullah0070/bilvro/releases/download/v0.5.3/Bilvro-android-arm64.apk)** (37.7 MB).
2. Tap the downloaded APK to install. If prompted, enable **Allow from this source**.
3. Open **Bilvro** and allow the Wi-Fi / notification permissions. To pick where received files go, open **More → Save to → Change**.

### macOS (`Bilvro-macos-arm64.dmg`)
1. Download **[Bilvro-macos-arm64.dmg](https://github.com/Mohammadhabibullah0070/bilvro/releases/download/v0.5.3/Bilvro-macos-arm64.dmg)** (17.6 MB, Apple Silicon M1–M4).
2. Open the DMG and drag **Bilvro** into **Applications**.
3. First launch only: if macOS Gatekeeper warns you, go to **System Settings → Privacy & Security → Open Anyway**.

### Linux (`Bilvro-linux-x64.tar.gz`)
1. Download **[Bilvro-linux-x64.tar.gz](https://github.com/Mohammadhabibullah0070/bilvro/releases/download/v0.5.3/Bilvro-linux-x64.tar.gz)** (25.6 MB).
2. Extract it and run `./bilvro` inside the extracted folder.

### iPhone & iPad (Installable Web App / PWA)
1. Open **[bilvro.vercel.app/send](https://bilvro.vercel.app/send)** in **Safari**.
2. Tap **Share → Add to Home Screen** to install Bilvro like an app.

### Updating Bilvro
Already on an older version? Open **Settings → Check for updates** (or wait for the automatic prompt) and tap **Update now**. Your settings, history, and paired devices stay intact.

---

## FAQ

**Is Bilvro really free?**  
Yes. There are no ads, subscriptions, or hidden limits.

**Do I need an account or login?**  
No. Just open the app (or `/send` in a browser) and start sending.

**Does it work on iPhone, Mac, or Linux?**  
Yes — native builds are available for **macOS (Apple Silicon)** and **Linux (x64)** above. On **iPhone & iPad**, open **[bilvro.vercel.app/send](https://bilvro.vercel.app/send)** in Safari and tap **Share → Add to Home Screen** to install the PWA.

**Does the 6-digit code expire during a large transfer?**  
No. The 10-minute timer only applies to **connecting/pairing**. Once devices are paired, active transfers have no time limit.

**What happens if a file already exists on the receiving device?**  
By default, Bilvro keeps both files safely (adding `(1)` to the new file name). You can change this anytime in **Settings → Conflict policy** (*Keep Both*, *Skip Existing*, *Replace Existing*, or *Ask*).

**What if Wi-Fi drops during a big transfer?**  
Wait until both devices reconnect, then tap **Retry / Resume** on the transfer card. Already-verified chunks don't have to be sent again.

---

## Support & feedback

If Bilvro helped you move files quickly, consider giving this repo a **star** ⭐ — it helps others find it.  
Found a bug or have a feature idea? Open a [GitHub Issue](https://github.com/Mohammadhabibullah0070/bilvro/issues).

---

<details>
<summary><strong>For developers: architecture, security & building from source</strong></summary>

<br />

### Architecture
- **`crates/transfer-core`** — Shared Rust transfer engine: QUIC + TLS 1.3 LAN transport (`quinn` / `rustls`), framed TCP+TLS fallback, mDNS discovery (`mdns-sd`), SPAKE2 / QR 6-digit pairing, chunked streaming with SQLite checkpoints, per-chunk & full-file BLAKE3 verification, cross-network WebRTC/PeerJS/TURN support (`internet.rs`), and GitHub Releases updater (`updater.rs`).
- **`crates/platform`** — OS integration (file pickers, notifications, Credential Manager / DPAPI key storage on Windows).
- **`crates/transfer-cli`** — Command-line client.
- **`apps/app`** — Native desktop app (Rust + Slint UI).
- **`apps/android`** — Native Android app (Rust + `cargo-ndk` + Slint `NativeActivity` + minimal Kotlin shim for SAF, Share Sheet, camera QR scanner, foreground service, and in-app APK updater via `UpdateFileProvider.kt`).
- **`website`** — Static landing page and zero-install WebRTC `/send` client (hosted on Vercel).
- **`turn-worker`** — Cloudflare Worker issuing short-lived Cloudflare Realtime TURN credentials (secrets live only in Worker env).

### Local testing & builds
```powershell
# Run core unit & integration tests
cargo test -p transfer-core

# Build & package Windows release (dist/bilvro-windows-x64.zip)
powershell -ExecutionPolicy Bypass -File scripts/package-windows.ps1

# Build Android native library (.so) and APK (requires Android SDK, NDK, JDK 17, Gradle)
powershell -ExecutionPolicy Bypass -File scripts/build-android.ps1
```

### Key security notes
- Local transfers use TLS 1.3 with device Ed25519 certificates and BLAKE3 verification on every chunk and completed file.
- Cross-network transfers use WebRTC DTLS encryption end-to-end (including when relayed through TURN).
- Incoming transfers always require explicit approval before writing any files.

</details>

---

<div align="center">

Dual-licensed under **MIT / Apache-2.0** • [Releases](https://github.com/Mohammadhabibullah0070/bilvro/releases) • [Issues](https://github.com/Mohammadhabibullah0070/bilvro/issues) • [Website](https://bilvro.vercel.app/)

</div>
