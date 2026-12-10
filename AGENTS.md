# KF32 FPV — agent notes

Android-first FPV driving app for the KF32 MAX 1:64 mini RC car
(cooingdv wifi-car camera module, SSID `WIFI-UFO-*`), built with Tauri 2.

## Layout (mirrors PocketLibrary)

- `core/` — headless Rust crate: wire protocol (packet encode/decode),
  diagnostics rolling log. No Tauri, no Android deps; host `cargo test`.
- `src-tauri/` — Tauri 2 shell. Thin commands over `core/`; Android
  network plugin (Kotlin: `WifiNetworkSpecifier`, bound sockets,
  self-ADB/Shizuku enablement) lives here once wired — see
  `docs/ANDROID_PLATFORM.md`.
- `src/` — React + TypeScript UI. `src/platform/` is the only UI↔native
  seam: `types.ts` contract, `tauri.ts` real adapter, `mock/` browser
  mock used by Vite dev.
- `docs/` — `PROTOCOL.md` (wire spec, golden vectors), build and
  Android platform notes.

## Gates

`./scripts/check.sh` — Rust core tests, `tsc --noEmit`, frontend build.
Android builds are opt-in (see `docs/BUILD.md`); host builds must stay green.

## Hard-won device facts (do not rediscover)

- Car: `192.168.1.1`, RTSP MJPEG `rtsp://192.168.1.1:7070/webcam`
  (RTP payload 26), UDP control `:7099`, module-id byte **5** (wifi-car
  family, 480p). RTSP only streams while UDP heartbeat `{01 01}` flows.
- Tested device — POCO X8 Pro (klee, Android 16/HyperOS): local-only STA
  concurrency is overlay-disabled by default; forcing
  `config_wifiMultiStaLocalOnlyConcurrencyEnabled=true` via
  `cmd wifi force-overlay-config-value ...` makes the car land on a
  secondary `wlan1` while home stays default on `wlan0`. The public
  `isStaConcurrencyForLocalOnlyConnectionsSupported()` still reports
  `false` after forcing (cached feature bit) — detect empirically.
