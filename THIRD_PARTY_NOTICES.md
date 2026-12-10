# Third-party notices

KF32 FPV is MIT-licensed (see `LICENSE`). It incorporates or adapts the
following third-party components, each under its own licence:

## libadb-android — Apache-2.0 (with LGPL dependency)

- `com.github.MuntashirAkon:libadb-android` — ADB wire protocol client
  (SPAKE2 pairing, TLS connect, shell streams).
  https://github.com/MuntashirAkon/libadb-android
- Its `spake2-android` dependency is **LGPL-3.0**; the corresponding
  source is available from https://github.com/MuntashirAkon/spake2-java
  and the native library is replaceable.
- The library states it has not been security-audited. Treat the paired
  ADB key in app-private storage as shell-equivalent secret material.

## Conscrypt — Apache-2.0

`org.conscrypt:conscrypt-android` (TLS provider needed for same-device
ADB pairing key export on Android 15/16).

## Bouncy Castle — MIT-style licence

`org.bouncycastle:bcprov-jdk15on` / `bcpkix-jdk15on` (self-signed
certificate generation for the ADB client key).

## Boot sequencing adapted from adb-auto-enable — MIT

The self-ADB pairing/boot/enable flow (`AdbSelfClient`,
`DualWifiBootService`, mDNS discovery shape) adapts techniques from
mouldybread/adb-auto-enable (MIT):
https://github.com/mouldybread/adb-auto-enable

## Tauri 2 / Wry / crates

Tauri, Wry, and the Rust crate dependencies are used under their
respective MIT/Apache-2.0 licences; see each project's repository.

## Pattern reference (no code copied)

The repository layout (headless `core/`, `src-tauri/` shell,
`src/platform/` seam, diagnostics approach) follows PocketLibrary
(MIT) conventions. No PocketLibrary code or assets are included.
