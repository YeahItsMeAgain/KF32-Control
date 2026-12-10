<p align="center">
  <img src="https://raw.githubusercontent.com/YeahItsMeAgain/KF32-Control/master/docs/assets/logo.png" width="140" alt="KF32 FPV logo">
</p>

## KF32 FPV 0.6.0

First public release of the open-source Android driving app for the
KF32 MAX 1:64 mini climbing camera car
([product page](https://vehiclelights.site/products/new-kf32-max-1-64-rc-mini-climbing-alloy-video-car-with-led-light-hd-camera-radio-remote-control-vehicle-toy-for-kids-best-gifts)).

![Driving view](https://raw.githubusercontent.com/YeahItsMeAgain/KF32-Control/master/docs/assets/screenshots/driving.png)

![Recordings gallery](https://raw.githubusercontent.com/YeahItsMeAgain/KF32-Control/master/docs/assets/screenshots/gallery.png)

### Highlights

- **Dual Wi-Fi:** stay on home Wi-Fi while connected to the car
  hotspot, with a self-ADB enablement flow for phones that need the
  multi-STA overlay flipped.
- **FPV video:** RTSP MJPEG relayed into the WebView with full
  RFC 2435 reconstruction (Type 65 restart markers + dynamic Q=255
  quant tables), UDP-first with TCP fallback, and in-app relay
  diagnostics.
- **Driving:** big sticks, speed slider, collapsible controls menu
  (the view stays clear), flip video.
- **Recordings:** JPG photos + MJPEG AVI videos saved to
  `Pictures`/`Movies`, with an in-app gallery and Android share
  sheet. Car-button photo/record replies are handled and acked.
- **Clean-room protocol core:** wire format audit-corrected against
  the reference app; see `docs/PROTOCOL.md` in the repository.

### Install

Download `KF32FPV-0.6.0.apk` below (arm64-v8a, Android 8.0/API 24+),
verify with `sha256sum -c SHA256SUMS.txt`, allow installs from
unknown sources, and sideload. If your phone needs the dual-Wi-Fi
overlay flipped, use the pairing flow in the app's Diagnostics
panel (Wireless Debugging must be on).

### Known limitations

- Recorded videos are MJPEG AVI — share them to a player that
  handles AVI; the gallery previews photos only.
- This module family has no LED/light wire command in its protocol
  (the stock app's light tab toggles phone music), so there is no
  light toggle.
- Gravity tilt driving and the stock snake/left/right momentary
  buttons were removed after on-device testing found them useless
  on this car.
