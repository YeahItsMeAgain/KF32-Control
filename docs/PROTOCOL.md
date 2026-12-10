# KF32 MAX wire protocol (verified on hardware)

Target device: KF32 MAX 1:64 mini climbing car whose detachable camera
module broadcasts an open hotspot such as `WIFI-UFO-<hex>`.
Reference app family: cooingdv `wifi car` (`com.cooingdv.wificar` v4.6.6).
This is a clean-room description from packet captures/diagnostics and
static analysis of the reference app; no reference code is included.

## Network

| Item | Value |
|---|---|
| Car SSID | `WIFI-UFO-<hex>` (open, no password on this unit) |
| Car IP / gateway | `192.168.1.1` |
| Phone DHCP address | `192.168.1.100/24`, DNS = car |

## Video

- URL: `rtsp://192.168.1.1:7070/webcam`
- Server answers `OPTIONS 200` with `Public: DESCRIBE, SETUP, TEARDOWN, PLAY, PAUSE`
- SDP (122 bytes): `m=video 0 RTP/AVP 26`, `a=control:track0` — RTP payload
  type 26 = MJPEG, broadcast, no `rtpmap`/`framesize` attributes.
- **Sequencing:** in the stock app the `{01 01}` heartbeat every 1000 ms
  starts after RTSP is prepared; it is not a precondition for PLAY.
  Sending an early wake-up heartbeat is harmless.
- Transport: the relay tries UDP SETUP first (the reference player's
  order), then TCP-interleaved, abandoning a transport that delivers
  no complete frame within a few seconds of PLAY.
- **MJPEG header (verified on device):** Type=65 (`0x41`), Q=255,
  640x352 — i.e. RFC 2435 Type 1 (4:2:0, Y sampling 0x22) **plus
  restart markers**, with **dynamic quantisation tables in every
  frame**. Payload layout: 8-byte main header, a 4-byte restart
  header (`[interval][flags|count]`) in *every* packet, and in the
  first packet a quant header (`[MBZ][precision][length=128]`)
  followed by 64-byte luma + 64-byte chroma tables (zigzag, no id
  bytes); entropy scan data (with restart markers) starts after
  that. Reconstruction mirrors FFmpeg's `rtpdec_jpeg`: wire DQT
  tables split 64/64, DRI = restart interval, SOF0 sampling from
  Type, standard DHT/SOS, scan, EOI. (Q in 1..99 generated-table
  path and Q 128–254 cached-table path are also handled.)

## Control (UDP `192.168.1.1:7099`)

- Heartbeat: `{01 01}` every 1000 ms, starting after RTSP is prepared
  in stock (not a precondition for PLAY; an early wake-up heartbeat
  is harmless).
- Drive packet (6 bytes): `[03, 51, steerByte, throttleByte, buttons, 136]`
  - Offset-binary axes, no magnitudes and no direction bits:
    `steerByte = clamp(128 + steer*127, 1, 255)` (steer -1..1, right+)
    and `throttleByte = clamp-map(128 + throttle*127)` with
    `<=1 -> 0`, `>255 -> 255` (throttle -1..1, forward+). The
    conversion truncates toward zero — `(int)(axis * 127)` in the
    reference, `as i32` in Rust — so throttle 0.5 gives byte 191
    (128 + 63; 0.5*127 = 63.5 truncates to 63).
  - No speed gain in core: the frontend scales the throttle axis
    before calling `DrivePacket::from_axes(throttle, steer, buttons)`
    (parameter order is throttle-first; the struct fields and the
    wire order are steer-first, `DrivePacket::new(steer, throttle,
    buttons)`).
  - Stick release recentres both axes to 128; the 50 ms loop keeps
    sending neutral packets.
  - Golden vectors (buttons 0):
    neutral → `03 33 80 80 00 88` (`[3,51,128,128,0,136]`);
    full forward → `[3,51,128,255,0,136]`;
    full reverse → `[3,51,128,0,0,136]`;
    steer right → `[3,51,255,128,0,136]`;
    steer left → `[3,51,1,128,0,136]`;
    half forward (throttle 0.5) → throttle byte 191 (`[3,51,128,191,0,136]`).
- Button bits (byte 4; raw passthrough `u8` in core, pulse timing is
  the caller's, inside the continuing 50 ms loop):

  | Bit | Meaning | Pulse |
  |---|---|---|
  | `0x01` | snake-forward | 5 s |
  | `0x02` | snake-backward | 5 s |
  | `0x04` | right-forward | 1 s |
  | `0x08` | left-forward | 1 s |
  | `0x10` | camera-rise — camera-control modules (14–18) only, unreachable in stock UI on module 5 | — |
  | `0x20` | camera-drop — camera-control modules (14–18) only, unreachable in stock UI on module 5 | — |
  | `0x40` | drift | drift-type modules only |
  | `0x80` | emergency-stop (inside the continuing 50 ms loop, NOT a disconnect) | 1 s |

  In core these are the `BTN_*` constants in `core/src/protocol.rs`
  (`BTN_SNAKE_FORWARD`, `BTN_SNAKE_BACKWARD`, `BTN_RIGHT_FORWARD`,
  `BTN_LEFT_FORWARD`, `BTN_CAMERA_RISE`, `BTN_CAMERA_DROP`,
  `BTN_DRIFT`, `BTN_EMERGENCY_STOP`).

  Explicitly **not** wire commands in the reference Java layer — do
  not invent packets for them:

  - LED/light: no wire command (the stock "light" tab toggles phone
    music).
  - Speed/power: local throttle gain only (127 default, 60 low),
    no packet.
  - Photo/video: phone-local.
  - Cruise control: none.
  - Camera-switch `{6, 1}` / `{6, 2}`: NOT found in wifi-car
    (native-lib symbol only) — do not send.

- Leave control mode: `{08 01}` (`CONTROL_OFF`), sent only when
  leaving control mode / on disconnect (UDP path) — NOT on stick
  release and NOT as the emergency-stop action.
- Native MJPEG path in the reference app uses a 1-byte stop `{101}` —
  not used by this clean-room client.

### Status reply

~5-byte reply to UDP traffic. This unit replies `05 02 00 00 00`.

- Byte 0: module id (table below; module 5 here).
- Byte 1: no evidenced meaning in the reference app (loaded and
  discarded) — there is no "camera-switch mode 2 = restart RTSP"
  semantics.
- Byte 2: `'M'` (77, photo) / `'X'` (88, record) event tag when an
  event is present.
- Bytes 3–4: dedup counters, long form (> 4 bytes) only. Long-form
  events are acked `{9, 1}` (photo) / `{9, 2}` (record); the short
  form (3–4 bytes) carries no counters and gets no ack.
- Handling: the app reads replies on its single control socket
  (`ReplyTracker` in core, mirroring the reference receiver): a
  long-form event fires — and is acked — only when its counter
  strictly increases or wraps from 255; short-form events fire
  without an ack (transition-deduped). `'M'` takes a photo, `'X'`
  toggles recording, as the stock app self-clicks its buttons.

### Buttons (module 5)

Momentary bits are pulses inside the continuing 50 ms drive loop
(axes unchanged): snake-forward
`0x01` and snake-backward `0x02` for 5 s, right-forward `0x04` and
left-forward `0x08` for 1 s, emergency stop `0x80` for 1 s. Camera
rise/drop (`0x10`/`0x20`) exist only on camera-control modules
(14–18) and drift `0x40` only on drift types — unreachable here.
There is **no LED/light wire command** on this module family: the
stock app's "light control" tab toggles phone music/sound effects,
and the complete stock send set is the drive packet, `{1, 1}`,
`{8, 1}`, `{9, 1}`, `{9, 2}`. Flip video is a 180° rotation
(stock turn-180), not a mirror.

### Module ids (reference `WifiIdUtils`)

Wifi-car family:

| Id(s) | Meaning |
|---|---|
| 5 (and 175) | 480p wifi-car (this unit) |
| 29 | 480 — `SKIING_480` |
| 9, 21, 25, 26, 27, 28, 30 | 720p |
| 12, 23 | 1080p |
| 19 | 4K |
| 24 | double-4K |
| 14–18 | camera-control, per-id resolution: 14=360p, 15=480p, 16=720p (also in the 720p list), 17=1080p (also in the 1080p list), 18=4K |

RC-UFO family (ranges approximate):

| Id(s) | Meaning |
|---|---|
| 83 | `SPI_KL42_8K` |
| 84, 86, 87 | KL41/KL42 8K |
| 63–72 | SPI resolution variants |
| 80–82, 85, 88 | FLOW/GL password-change variants |
| 90–101, 103, 105 | FLOW/GL variants |

## Dual Wi-Fi (phone side)

On devices where dual Wi-Fi is overlay-disabled (verified on POCO X8
Pro, klee, Android 16/HyperOS) the car hotspot must be requested as a
**local-only**
`WifiNetworkSpecifier` network. By default that replaces home Wi-Fi
(single STA). Forcing the runtime overlay
`config_wifiMultiStaLocalOnlyConcurrencyEnabled=true` (see
`docs/ANDROID_PLATFORM.md`) makes the car land on secondary `wlan1`
while home stays default on `wlan0`. The public supported-API still
reports `false` after forcing (cached feature bit) — detect empirically:
request the car, then check the previous default network object is
still the default.
