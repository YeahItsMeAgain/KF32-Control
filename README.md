# KF32 FPV

[![Check](https://github.com/YeahItsMeAgain/KF32-Control/actions/workflows/check.yml/badge.svg?branch=master)](https://github.com/YeahItsMeAgain/KF32-Control/actions/workflows/check.yml)

An open-source Android driving app for the KF32 MAX 1:64 mini RC car
(`WIFI-UFO-*` camera module): connect to the car's hotspot, watch the
live FPV feed, and drive from your phone — **while staying on your home
Wi-Fi** where the phone allows it. No account, no cloud, no telemetry.
Built by/for the owner and friends; sideloaded signed APKs, MIT licence.

**Status: 0.6.0.** Rust protocol core (audit-corrected against the
reference app) + driving UI + platform seam are done; the Android
plugin (Wi-Fi specifier connect with process binding, self-ADB
dual-Wi-Fi enablement with boot receiver and notification pairing,
mDNS pairing discovery), the RTSP→MJPEG relay, and photo/video
recording (JPG photos and MJPEG AVI from relay frames, saved locally
in app-private storage) are implemented, and debug APKs build —
on-device verification of pairing/dual/video/drive mapping is the
next step. See [`docs/ANDROID_PLATFORM.md`](docs/ANDROID_PLATFORM.md).

## Features

- **One-tap connect** to the car hotspot (`WIFI-UFO-*`, usually open),
  with empirical dual-Wi-Fi detection: on phones that support it, home
  internet stays up (`wlan0`) while the car takes a secondary interface
  (`wlan1`); otherwise the app falls back cleanly to replacement mode
  with cellular internet.
- **Easy driving:** big twin/car sticks, speed slider, emergency stop,
  gravity mode, LED/flip toggles, photo/video recording + album.
- **FPV video:** RTSP MJPEG from the car relayed to the WebView.
- **Diagnostics:** rolling log with one-tap copy/export, in the
  PocketLibrary style — the log is what makes field bug reports useful.

## Hardware facts (verified on POCO X8 Pro, klee, Android 16/HyperOS)

- Car AP `WIFI-UFO-<hex>` (open), car IP `192.168.1.1`
- Video `rtsp://192.168.1.1:7070/webcam` (MJPEG, payload 26);
  UDP heartbeat `{01 01}` to `:7099` ~1/s keeps the session alive
- Control UDP `:7099`; status replies start with module-id **5**
  (wifi-car family, 480p)
- Dual-Wi-Fi unlock on HyperOS (one line after reboot, see
  `docs/ANDROID_PLATFORM.md`)

Details: [`docs/PROTOCOL.md`](docs/PROTOCOL.md) ·
[`docs/ANDROID_PLATFORM.md`](docs/ANDROID_PLATFORM.md) ·
[`docs/BUILD.md`](docs/BUILD.md)

## Development

```bash
npm ci
./scripts/check.sh   # Rust core tests + tsc + frontend build
npm run dev          # browser mock UI (simulated car) on :1420
```

Architecture mirrors PocketLibrary: headless Rust `core/`, Tauri 2
shell in `src-tauri/`, React UI behind the single `src/platform/` seam
(types + Tauri adapter + browser mock).

### Releases

Signed release APKs will be attached to GitHub Releases as
`KF32FPV-<version>.apk`, with a `SHA256SUMS.txt` alongside — verify a
download with `sha256sum -c SHA256SUMS.txt` before sideloading. Debug
builds are for development only, not for sharing as releases.

## Licence

MIT — see [`LICENSE`](LICENSE). Clean-room implementation from observed
wire protocol; no reference-app code or assets are included.
