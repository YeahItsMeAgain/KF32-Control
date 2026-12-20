<p align="center">
  <img src="https://raw.githubusercontent.com/YeahItsMeAgain/KF32-Control/master/docs/assets/logo.png" width="140" alt="KF32 FPV logo">
</p>

## KF32 FPV 0.6.3

Self-ADB pairing notification and discovery flow fix.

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
- **Find pairing port no longer just sits on “Finding… (90s)”:** after
  the notification permission prompt is answered, the app now opens
  **Developer options** automatically and runs discovery while you
  navigate to **Wireless debugging → “Pair device with pairing code”**.
- **Guidance notification appears immediately and can pair right away:**
  the “KF32 FPV pairing” notification now shows up as soon as discovery
  starts, telling you to tap **“Pair device with pairing code”** in
  Wireless debugging. It already has an **Enter port & code** action with
  one RemoteInput field, so you can enter the pairing port (from
  **IP address & Port**) followed by the 6-digit **Wi-Fi pairing code**
  shown in that dialog (for example `38287 646596`) and pair immediately,
  without waiting for auto-discovery. Once discovery finds the port, the
  notification updates with the discovered port and just the 6-digit code
  is enough (or type a different port before it); an error is shown if
  the 90 s window expires. Invalid port/code, pairing failures, and
  success are reported in the same notification, and a submitted manual
  attempt stops discovery so the outcome is not overwritten. Previously nothing
  appeared until the pairing dialog opened, leaving the Settings screen
  with no visible next step.
- **Notification permission is awaited first:** the 90 s discovery and
  Settings jump start only after the Android 13+ notification
  permission prompt is answered, and a denial returns immediately with
  the **Allow notifications** shortcut instead of searching silently.
- **Correct pairing port:** discovery now relies on the
  `_adb-tls-pairing._tcp` mDNS service and verifies the advertised port
  accepts a loopback connection before posting the notification, so a
  stale/closed record can no longer produce a wrong port and
  `ECONNREFUSED` at pairing time.
- **Pairing port found near-instantly:** discovery resolves the
  `_adb-tls-pairing._tcp` service directly and retries failed resolves
  every 0.6 s, instead of using the slow/stalling
  `registerServiceInfoCallback` path on Android 12+ that could sit on
  “Finding…” for much of the 90 s window.
- **Returning from Settings refreshes status:** paired-key and
  secure-settings grant status update when the app becomes visible
  again after pairing from the notification.
- **Diagnostics logging** records `notificationPosted` and
  `notificationsBlocked` for the discovery step.

Everything else — dual Wi-Fi with the hardened self-ADB flow,
shareable diagnostics log, FPV driving, recording, gallery, and the
in-app player — is unchanged from 0.6.2.

### Install

Download `KF32FPV-0.6.3.apk` below (arm64-v8a, Android 8.0/API 24+),
verify with `sha256sum -c SHA256SUMS.txt`, allow installs from
unknown sources, and sideload. Uninstall any debug-signed test build
first if Android reports a signature mismatch.
