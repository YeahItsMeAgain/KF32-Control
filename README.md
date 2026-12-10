# KF32 FPV

[![Check](https://github.com/YeahItsMeAgain/KF32-Control/actions/workflows/check.yml/badge.svg?branch=master)](https://github.com/YeahItsMeAgain/KF32-Control/actions/workflows/check.yml)

<p align="center">
  <img src="docs/assets/logo.png" width="150" alt="KF32 FPV logo">
</p>

An open-source Android driving app for the KF32 MAX 1:64 mini RC car
([product page](https://vehiclelights.site/products/new-kf32-max-1-64-rc-mini-climbing-alloy-video-car-with-led-light-hd-camera-radio-remote-control-vehicle-toy-for-kids-best-gifts))
(`WIFI-UFO-*` camera module): connect to the car's hotspot, watch the
live FPV feed, and drive from your phone — **while staying on your home
Wi-Fi** where the phone allows it. No account, no cloud, no telemetry.
Built by/for the owner and friends; sideloaded signed APKs, MIT licence.

**Status: 0.6.0 (first public release).** Rust protocol core
(audit-corrected against the reference app) + driving UI + platform
seam; Android plugin (Wi-Fi specifier connect with process binding,
self-ADB dual-Wi-Fi enablement with boot receiver and notification
pairing, mDNS pairing discovery); RTSP→MJPEG relay with RFC 2435
header reconstruction; and photo/video recording (JPG photos and
MJPEG AVI from relay frames, saved to Pictures/Movies with an
in-app gallery and Android share sheet) are implemented and
verified on device (dual Wi-Fi, live video, driving). See
[`docs/ANDROID_PLATFORM.md`](docs/ANDROID_PLATFORM.md).

**Latest release 0.6.0** · `io.github.yeahitsmeagain.kf32fpv` · Android API 24+ (arm64-v8a, sideload)

## Features

- **One-tap connect** to the car hotspot (`WIFI-UFO-*`, usually open),
  with empirical dual-Wi-Fi detection: on phones that support it, home
  internet stays up (`wlan0`) while the car takes a secondary interface
  (`wlan1`); otherwise the app falls back cleanly to replacement mode
  with cellular internet.
- **Easy driving:** big twin/car sticks, speed slider and flip-video
  in a collapsible dock menu (the view stays clear), photo/video
  recording with an in-app gallery and Android share sheet.
- **FPV video:** RTSP MJPEG from the car relayed to the WebView,
  with RFC 2435 restart-marker/quant-table reconstruction and
  in-app relay diagnostics.
- **Diagnostics:** rolling log with one-tap copy/export, in the
  PocketLibrary style — the log is what makes field bug reports useful.

## Screenshots

<table>
  <tr>
    <td align="center" valign="top">
      <img src="docs/assets/screenshots/driving.png" width="380" alt="Driving view with sticks and collapsed menu">
      <br><sub>Driving view</sub>
    </td>
    <td align="center" valign="top">
      <img src="docs/assets/screenshots/menu.png" width="380" alt="Drive controls menu">
      <br><sub>Controls menu</sub>
    </td>
  </tr>
  <tr>
    <td align="center" valign="top">
      <img src="docs/assets/screenshots/gallery.png" width="380" alt="Recordings gallery">
      <br><sub>Recordings gallery</sub>
    </td>
    <td align="center" valign="top">
      <img src="docs/assets/logo.png" width="220" alt="KF32 FPV logo">
      <br><sub>Logo</sub>
    </td>
  </tr>
</table>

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

Signed release APKs are attached to
[GitHub Releases](https://github.com/YeahItsMeAgain/KF32-Control/releases)
as `KF32FPV-<version>.apk`, with a `SHA256SUMS.txt` alongside — verify
a download with `sha256sum -c SHA256SUMS.txt` before sideloading.
Debug builds are for development only, not for sharing as releases.

## Licence

MIT — see [`LICENSE`](LICENSE). Clean-room implementation from observed
wire protocol; no reference-app code or assets are included.
