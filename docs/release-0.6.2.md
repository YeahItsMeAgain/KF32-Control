<p align="center">
  <img src="https://raw.githubusercontent.com/YeahItsMeAgain/KF32-Control/master/docs/assets/logo.png" width="140" alt="KF32 FPV logo">
</p>

## KF32 FPV 0.6.2

Small gallery polish release on top of 0.6.1.

### What's fixed

- **Converting videos show a loading tile:** while a video's MP4
  conversion / preview frame is being generated, its gallery tile now
  shows a spinner with “Converting…” instead of sitting blank. The
  gallery itself opens immediately — photos and ready previews appear
  at once, and each video tile flips to its frame (with the ▶ badge)
  the moment its own conversion finishes. Tapping a converting tile
  joins the same conversion for playback instead of starting a
  duplicate one.

Everything else — dual Wi-Fi with the hardened self-ADB flow,
shareable diagnostics log, FPV driving, recording, and the in-app
player — is unchanged from 0.6.1.

### Install

Download `KF32FPV-0.6.2.apk` below (arm64-v8a, Android 8.0/API 24+),
verify with `sha256sum -c SHA256SUMS.txt`, allow installs from
unknown sources, and sideload. Uninstall any debug-signed test build
first if Android reports a signature mismatch.
