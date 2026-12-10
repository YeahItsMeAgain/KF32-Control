# Security

KF32 FPV is a small, local-only driving app: no account, no cloud, no
telemetry. The car and the phone talk over the car's own Wi-Fi hotspot and
the loopback relay inside the app. This page covers the one feature that
needs real care — the optional dual-Wi-Fi self-setup — and how to report
problems.

## The ADB key and Wireless Debugging

To enable dual Wi-Fi after a reboot, the app can pair with the phone's own
`adbd` (Android's debugging daemon) using a key it generates and stores in
app-private storage, and then re-enable Wireless Debugging at boot to run
one `cmd wifi` overlay command. A paired ADB key is effectively
shell-equivalent for this device: anyone holding it can run shell commands
as the `shell` user. Treat it accordingly.

- **Install only from official releases.** Get KF32 FPV from this
  repository's GitHub Releases, and verify the download against the
  attached `SHA256SUMS.txt` (`sha256sum -c SHA256SUMS.txt`) before
  sideloading. Debug builds are for development, not for sharing.
- **Keep the key private.** The key lives in app-private storage and the
  app sets `android:allowBackup="false"`, so Android backup will not copy
  it out — keep backups of app data off, and never extract or share the
  app's private files. Anyone with that key and network reach to the
  phone's Wireless Debugging port has shell access to the phone.
- **Turn Wireless Debugging off when you don't need it.** If you have
  paired the key, Wireless Debugging comes back at boot so the overlay can
  be re-applied; switch it off in Developer options when you're done
  driving. To revoke the key entirely, remove the paired device under
  Developer options → Wireless debugging → Paired devices, or uninstall
  the app.
- **Use it only on trusted networks.** Pairing and connecting happen over
  the phone's local Wi-Fi/loopback. Never run the pairing flow on public
  or untrusted Wi-Fi, and never forward or expose Wireless Debugging (or
  the car/relay ports) to the internet.
- **Redact diagnostics before sharing.** The in-app log is useful for bug
  reports, but it can contain SSIDs, IP addresses and paths — check it
  before attaching it to a public issue.

## Reporting a vulnerability

Please do not open a public issue with exploit details. Once this
repository is published, open a private security advisory on the GitHub
repository ("Security" → "Report a vulnerability") with the app version,
Android version/device, and reproduction steps. There is no monitored
personal email address for security reports.

Security fixes land in the latest release; older releases are not
supported separately, so stay on the newest GitHub Release.
