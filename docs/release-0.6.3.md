<p align="center">
  <img src="https://raw.githubusercontent.com/YeahItsMeAgain/KF32-Control/master/docs/assets/logo.png" width="140" alt="KF32 FPV logo">
</p>

## KF32 FPV 0.6.3

Self-ADB pairing notification fix.

### What's fixed

- **Pairing notification is actually visible now:** the “KF32 FPV
  pairing” prompt moved to a new high-importance notification channel
  with a heads-up alert, so it is no longer silent or collapsed under
  “Silent notifications” on HyperOS. Android notification channels
  can't be upgraded in place, hence the new channel id.
- **Blocked notifications are surfaced and fixable:** Diagnostics now
  reports whether notifications/permission blocked the prompt and adds
  an **Allow notifications** button that opens the app's notification
  settings.
- **Pairing discovery window extended from 20 s to 90 s:** after tapping
  **Find pairing port**, there is enough time to open Developer options
  → Wireless debugging → “Pair device with pairing code”. The UI
  instructions now spell out that order and how to enter the code from
  the notification shade without leaving the Settings dialog.
- **Diagnostics logging** now records `notificationPosted` and
  `notificationsBlocked` for the discovery step.

Everything else — dual Wi-Fi with the hardened self-ADB flow,
shareable diagnostics log, FPV driving, recording, gallery, and the
in-app player — is unchanged from 0.6.2.

### Install

Download `KF32FPV-0.6.3.apk` below (arm64-v8a, Android 8.0/API 24+),
verify with `sha256sum -c SHA256SUMS.txt`, allow installs from
unknown sources, and sideload. Uninstall any debug-signed test build
first if Android reports a signature mismatch.
