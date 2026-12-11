<p align="center">
  <img src="https://raw.githubusercontent.com/YeahItsMeAgain/KF32-Control/master/docs/assets/logo.png" width="140" alt="KF32 FPV logo">
</p>

## KF32 FPV 0.6.1

Bugfix release: the self-ADB dual-Wi-Fi setup flow no longer crashes
on phones other than the tested POCO X8 Pro, and failures are now
visible (and shareable) in Diagnostics instead of silent.

### What's fixed

- **Self-ADB hardening:** every failure in the pairing / enable flow
  (missing native ADB pieces, Wireless Debugging off, pre-API-30
  phones, mDNS weirdness, corrupt keys, stuck plugin calls) now
  surfaces as plain text in the Diagnostics panel instead of crashing
  or hanging the app. Timeouts bound every step, and the boot-time
  enable service no-ops quietly until the phone is paired.
- **Share log:** Diagnostics gained a **Share log** button next to
  Copy log — it opens the Android share sheet with the diagnostics
  log as a text file, so a bug report carries the full trace.

Everything else (dual Wi-Fi, FPV video, driving, recording, gallery
with frame previews and in-player Share/Delete) is unchanged from
0.6.0.

### Install

Download `KF32FPV-0.6.1.apk` below (arm64-v8a, Android 8.0/API 24+),
verify with `sha256sum -c SHA256SUMS.txt`, allow installs from
unknown sources, and sideload. Uninstall any debug-signed test build
first if Android reports a signature mismatch. If your phone needs
the dual-Wi-Fi overlay flipped, use the pairing flow in the app's
Diagnostics panel (Wireless Debugging must be on); if anything
fails, tap **Share log** and attach `kf32-diagnostics.txt` to the
report.
