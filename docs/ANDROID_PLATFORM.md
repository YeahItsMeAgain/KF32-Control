# Android platform plan

Status: **plugin implemented, debug APK builds; on-device verification
pending** (pairing flow, dual connect, relay transport). Implemented in
`gen/android/.../io/github/yeahitsmeagain/kf32fpv/` (`NetPlugin`, `AdbSelfClient`,
`AdbMdnsDiscover`, `DualWifiBootService`/`Receiver`) with process
binding as the socket-routing strategy: the plugin binds the whole app
process to the car `Network`, so the Rust UDP/RTSP sockets reach the car
unbound while other apps keep the system default network. This doc is
the spec those components were built against.

## Connection modes (detect empirically, in this order)

The public `WifiManager.isStaConcurrencyForLocalOnlyConnectionsSupported()`
is unreliable after the overlay trick below (cached feature bit), so the
app always verifies behaviorally: snapshot `ConnectivityManager.activeNetwork`
before requesting the car, request, then check the snapshot is still default.

1. **Dual Wi-Fi** — `WifiNetworkSpecifier` local-only request
   (`removeCapability(INTERNET)`) lands the car on a secondary interface
   (`wlan1`) while home stays default. Requires the overlay enabled (below).
2. **Replacement + bound sockets** — same request without the overlay:
   the car replaces home on `wlan0`. App sockets bound to the car
   `Network` still work; internet during driving comes from cellular
   (enable “Mobile data always active” / HyperOS network acceleration).
3. **Already joined in Settings** — monitor-only fallback (the reference
   app's approach): register a callback for a Wi-Fi network without the
   INTERNET capability and bind the process to it.

## Enabling dual Wi-Fi (overlay-disabled devices; verified on POCO X8 Pro)

**Tested device:** POCO X8 Pro (klee, Android 16/HyperOS). On devices
where dual Wi-Fi is overlay-disabled by default, the runtime overlay
value must be flipped after each reboot. Verified on the tested
device: after each reboot, from `adb shell` (uid 2000):

```bash
adb shell cmd wifi force-overlay-config-value bool config_wifiMultiStaLocalOnlyConcurrencyEnabled enabled true
adb shell cmd wifi get-overlay-config-values | grep LocalOnly   # expect true
```

The car then connects on `wlan1` (2.4 GHz) while home stays on `wlan0`
(5 GHz). The multi-internet setter (`set-multi-internet-mode`) is denied
to shell (`SecurityException: Uid 2000 does not have access …`) and is a
separate feature for two *internet* APs anyway.

### Self-ADB automation — researched, libadb-android recommended

Goal: the app itself runs the command above after reboot, no PC.
Two research agents (project survey + AOSP platform survey, Dec 2026)
converged on the same design. The user-recalled project is
**tytydraco/LADB** ("an app connects to itself over ADB"); its technique
is proven, but we implement it with a library instead of copying it:

- **Adopt `MuntashirAkon/libadb-android` (3.1.1)** in the Kotlin plugin,
  under its Apache-2.0 grant (keep the LGPL-3.0 `spake2-android`
  notices/source link in-repo). Pure-Java ADB client: SPAKE2 pairing,
  TLS connect, mDNS discovery of `_adb-tls-pairing._tcp` /
  `_adb-tls-connect._tcp` filtering to this device's own IPs, and
  `openStream("shell:")`. Add `org.conscrypt:conscrypt-android:2.5.3`
  (same-device pairing on Android 15/16 needs the Conscrypt TLS
  exporter — libadb issue #40), and generate the self-signed cert with
  BouncyCastle rather than hidden `android.sun.security.x509` classes.
- **Pair once, in-app:** tapping **Find pairing port** asks for
  notification permission (Android 13+), then deep-links straight to
  Developer options (`ACTION_APPLICATION_DEVELOPMENT_SETTINGS`) while
  discovering the pairing port via mDNS (`resolveService`, with fast
  retries on failure), validating that the advertised
  port actually accepts loopback connections (stale records are ignored).
  A guidance notification is posted before leaving the app with an
  **Enter port & code** action containing one RemoteInput field (some
  OEM shades like HyperOS render only one inline field per action), so
  the pairing port and 6-digit code are entered together, e.g.
  `38287 646596` (or paste `192.168.31.80:38287 646596`), letting the
  user pair immediately with the values shown in the Settings dialog
  without waiting for discovery. Auto-discovery keeps running and
  replaces the notification text with the discovered port; then just
  the 6-digit code is enough, or a different port can be typed before
  it. The user opens “Pair device with pairing code” in Settings
  (dialog dies if Settings is left), pulls down the high-importance
  “KF32 FPV pairing” notification and enters the values into its
  RemoteInput field, so pairing happens without leaving Settings. The
  in-app port/code fields remain the split-screen fallback. No public API
  can trigger the pairing dialog or return the code (`MANAGE_DEBUGGING`
  is signature|privileged; verified in AOSP `AdbService`).
- **Persist + self-grant:** store the generated RSA keypair/cert in
  app-private storage (keyed at generation; `adbd` remembers the public
  key, so later connects need no code). From the first shell session
  run `pm grant <pkg> android.permission.WRITE_SECURE_SETTINGS`
  (LADB/Shizuku technique) so the app can later write
  `Settings.Global adb_wifi_enabled=1` itself.
- **After reboot:** `BOOT_COMPLETED` receiver → foreground service
  (copy mouldybread/adb-auto-enable's sequencing, MIT — not Shizuku's
  3-second latch): re-enable Wireless Debugging if granted, wait for
  Wi-Fi, mDNS-discover the connect port, TLS-connect to
  `127.0.0.1:<port>`, run the overlay command, disconnect, and turn
  Wireless Debugging back off. Also retry on app launch / Wi-Fi-connected
  callbacks (Wireless Debugging dies on BSSID change and untrusted networks).
- **Expiry:** paired keys expire after 7 days without a connection
  (`adb_allowed_connection_time`) unless the user enables “Disable adb
  authorization timeout” — surface that tradeoff; regular use refreshes it.
- **Why not Shizuku:** its API is MIT and v13.6 auto-starts on Android 13+,
  but open HyperOS 3 issues (#2724, #2680: server starts, client never
  sees it) put our exact target at risk, and its pairing notification
  hits a known MIUI notification-style bug. libadb loopback is the
  simpler stack (reports of Termux/libadb pairing working on HyperOS 3).
  LADB itself is BSD-3 + a no-Play clause and bundles a host `adb`
  binary — technique reference only, don't vendor it.
- **Verify on the tested device before building UI around it:**
  self-pairing via libadb+conscrypt on Android 16,
  `WRITE_SECURE_SETTINGS` self-grant under HyperOS (may need “USB
  debugging (Security settings)” on), NSD discovery under HyperOS
  battery rules (connect to loopback, never the Wi-Fi IP), and 16 KB
  page-size alignment of the bundled native libs.
- **Future risk (monitor):** a Jul-2026 AOSP proposal to bind adbd to
  `wlan0` only would kill loopback ADB for every approach above.
  Not shipped; the manual fallback remains the hedge.

**Fallback (ship in-app regardless):** Manual setup screen with the
USB one-liner above, cellular replacement mode, and the external
bridge option below.

## Socket binding design (why a Kotlin plugin is needed)

Rust sockets created normally follow the *default* network (home), so
traffic to `192.168.1.1` would never reach the car in dual mode.
Implemented approach (**process binding**, same trick as the reference
app): the Kotlin plugin requests the car network, then calls
`ConnectivityManager.bindProcessToNetwork(carNetwork)` for the driving
session and `bindProcessToNetwork(null)` on disconnect. Only this
process is pinned — other apps keep the system default (home Wi-Fi in
dual mode) — and the WebView/localhost relay are unaffected (loopback
is never process-bound away). Per-socket `Network.bindSocket` + FD
handoff to Rust remains an upgrade path if the app ever needs its own
internet during a session.

Video relay (implemented in `src-tauri/src/relay.rs`): Rust pulls the
RTSP stream (TCP-interleaved SETUP first, UDP fallback), depacketizes
MJPEG (`kf32_core::protocol::MjpegDepacketizer`), sends the UDP
heartbeat before PLAY and every ~900 ms, and serves
`multipart/x-mixed-replace` on `http://127.0.0.1:<ephemeral>/stream`
for the WebView `<img>`. The depacketizer handles the common
complete-JPEG-fragment shape; if on-device capture shows stripped
JPEG headers, RFC 2435 header reconstruction gets added then.

## Permissions (planned manifest additions in the Android plugin)

- `INTERNET`, `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE`,
  `CHANGE_NETWORK_STATE`, `CHANGE_WIFI_STATE` (existing Tauri baseline)
- `NEARBY_WIFI_DEVICES` with `neverForLocation` (Android 13+)
- `ACCESS_FINE_LOCATION` only if scan results/SSID are needed on
  Android ≤12 fallbacks; on 33+ the neverForLocation nearby permission
  is preferred (note: HyperOS redacted SSIDs without location in tests)

## Bridge mode (no-PC alternative)

If a phone can’t do dual Wi-Fi at all, an external dual-radio bridge
(travel router joining the car on 2.4 GHz and home on 5 GHz/LAN, SNAT +
static route `192.168.1.0/24` via the bridge) lets the phone stay on
home Wi-Fi while this app still targets `192.168.1.1`. The app’s host
setting already allows pointing at a bridge/DNAT address if needed.
