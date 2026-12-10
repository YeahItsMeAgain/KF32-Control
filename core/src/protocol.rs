//! KF32 MAX camera-module protocol (cooingdv "wifi-car" family).
//!
//! Verified on hardware 2026-12-09 (POCO X8 Pro diagnostic):
//! - Car AP: `WIFI-UFO-<hex>` (open), car IP `192.168.1.1`,
//!   phone gets `192.168.1.100/24`.
//! - Video: RTSP `rtsp://192.168.1.1:7070/webcam`, MJPEG (RTP payload 26),
//!   minimal SDP (`m=video 0 RTP/AVP 26`, `a=control:track0`).
//!   In the reference app the ~1 Hz heartbeat starts after RTSP is
//!   prepared; it is not a precondition for PLAY, and sending an early
//!   wake-up heartbeat is harmless.
//! - Control: UDP `192.168.1.1:7099`. Car replies ~5 bytes; byte 0 is
//!   the module id. This unit replies `05 02 00 00 00` → module-id 5
//!   (wifi-car family, 480p). Byte 1 has no evidenced meaning in the
//!   reference app (loaded and discarded).
//!
//! Packet shapes below are from static analysis of the reference
//! `com.cooingdv.wificar` app (v4.6.6) — see `docs/PROTOCOL.md` for the
//! golden vectors. Drive axes are offset-binary (`128` = centred):
//! there are no per-wheel magnitudes and no direction bits.

/// Default car address (also the DHCP gateway of the car's AP).
pub const CAR_IP: &str = "192.168.1.1";
pub const RTSP_PORT: u16 = 7070;
pub const RTSP_PATH: &str = "/webcam";
pub const CONTROL_PORT: u16 = 7099;

pub fn rtsp_url(host: &str) -> String {
    format!("rtsp://{host}:{RTSP_PORT}{RTSP_PATH}")
}

/// Heartbeat `{01 01}`, sent every 1000 ms. In the reference app it
/// starts after RTSP is prepared; it is not a precondition for PLAY
/// (sending an early wake-up heartbeat is harmless). The car replies
/// with the ~5-byte status (module id first).
pub const HEARTBEAT: [u8; 2] = [0x01, 0x01];

/// Leave control mode (`{08 01}`, UDP path). Sent only when leaving
/// control mode / on disconnect — NOT on stick release (release
/// recentres the axes to 128 and the 50 ms loop keeps sending neutral
/// packets) and NOT as the emergency-stop action.
pub const CONTROL_OFF: [u8; 2] = [0x08, 0x01];

/// Button/action bits for the drive packet's `buttons` byte. Core is a
/// raw passthrough: the caller owns pulse timing (the reference app
/// holds the 1 s / 5 s bits inside its continuing 50 ms send loop).
///
/// - `0x01` [`BTN_SNAKE_FORWARD`] — snake-forward, 5 s pulse
/// - `0x02` [`BTN_SNAKE_BACKWARD`] — snake-backward, 5 s pulse
/// - `0x04` [`BTN_RIGHT_FORWARD`] — right-forward, 1 s pulse
/// - `0x08` [`BTN_LEFT_FORWARD`] — left-forward, 1 s pulse
/// - `0x10` [`BTN_CAMERA_RISE`] — camera-rise; camera-control modules
///   (ids 14–18) only, unreachable in the stock UI on module 5
/// - `0x20` [`BTN_CAMERA_DROP`] — camera-drop; camera-control modules
///   (ids 14–18) only, unreachable in the stock UI on module 5
/// - `0x40` [`BTN_DRIFT`] — drift-type only
/// - `0x80` [`BTN_EMERGENCY_STOP`] — emergency stop, 1 s pulse inside
///   the continuing 50 ms loop; NOT a disconnect (no [`CONTROL_OFF`])
///
/// Deliberately NOT wire commands in the reference Java layer (do not
/// invent packets for them): LED/light has no wire command (the stock
/// "light" tab toggles phone music); speed/power is a local throttle
/// gain only (127 default, 60 low) with no packet — the frontend
/// scales the throttle axis before calling [`DrivePacket::from_axes`];
/// photo/video are phone-local; there is no cruise control. The
/// camera-switch packets `{6, 1}` / `{6, 2}` were NOT found in the
/// wifi-car app (native-lib symbol only) — do not send them.
pub const BTN_SNAKE_FORWARD: u8 = 0x01;
pub const BTN_SNAKE_BACKWARD: u8 = 0x02;
pub const BTN_RIGHT_FORWARD: u8 = 0x04;
pub const BTN_LEFT_FORWARD: u8 = 0x08;
pub const BTN_CAMERA_RISE: u8 = 0x10;
pub const BTN_CAMERA_DROP: u8 = 0x20;
pub const BTN_DRIFT: u8 = 0x40;
pub const BTN_EMERGENCY_STOP: u8 = 0x80;

/// One stick packet sent to UDP `192.168.1.1:7099`:
/// `[3, 51, steerByte, throttleByte, buttons, 136]`
///
/// Offset-binary axes, no magnitudes and no direction bits:
/// `128` is centred. Steer is right(+)/left(-), throttle is
/// forward(+)/reverse(-), both normalised to -1.0..=1.0 before
/// conversion. Encode clamps mirror the reference app's send loop:
/// the steer byte clamps to 1..=255; the throttle byte is capped at
/// 255 and any value <= 1 encodes as 0 (full reverse is therefore 0,
/// reached from the offset value 1).
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct DrivePacket {
    /// Raw steer byte in wire order (128 = centred, before the
    /// 1..=255 encode clamp).
    pub steer: u8,
    /// Raw throttle byte in wire order (128 = centred, before the
    /// <= 1 -> 0 encode clamp-map).
    pub throttle: u8,
    /// Button/action bitmask, passed through verbatim; see the
    /// `BTN_*` constants above and docs/PROTOCOL.md.
    pub buttons: u8,
}

impl DrivePacket {
    /// Wire order: `(steer, throttle, buttons)`.
    pub fn new(steer: u8, throttle: u8, buttons: u8) -> Self {
        Self {
            steer,
            throttle,
            buttons,
        }
    }

    /// Neutral sticks, no buttons: steer 128, throttle 128, buttons 0.
    /// Encodes to `[3, 51, 128, 128, 0, 136]`.
    pub fn neutral() -> Self {
        Self {
            steer: 128,
            throttle: 128,
            buttons: 0,
        }
    }

    /// Offset-binary drive packet from normalized axes, in
    /// `(throttle, steer, buttons)` parameter order (kept for existing
    /// callers; the struct fields / wire order are steer-first):
    /// `throttle` forward(+)/reverse(-), `steer` right(+)/left(-),
    /// both in -1.0..=1.0. Each axis byte is
    /// `128 + trunc(axis * 127)` (`as i32` truncation toward zero,
    /// matching the reference `(int)(f * 127)`), so e.g. throttle 0.5
    /// gives 128 + 63 = 191. There is no abs() folding and no speed
    /// gain in core — the frontend scales the throttle axis before
    /// calling.
    pub fn from_axes(throttle: f32, steer: f32, buttons: u8) -> Self {
        /// `128 + trunc(axis * 127)`, axis clamped to -1.0..=1.0 first.
        fn offset_byte(axis: f32) -> u8 {
            let axis = axis.clamp(-1.0, 1.0);
            (128 + (axis * 127.0) as i32).clamp(0, 255) as u8
        }
        Self {
            steer: offset_byte(steer),
            throttle: offset_byte(throttle),
            buttons,
        }
    }

    /// Encode to the 6 UDP bytes sent to :7099.
    /// Steer clamps to 1..=255; throttle values <= 1 encode as 0.
    pub fn encode(&self) -> [u8; 6] {
        let steer = self.steer.clamp(1, 255);
        let throttle = if self.throttle <= 1 { 0 } else { self.throttle };
        [3, 51, steer, throttle, self.buttons, 136]
    }

    /// Human-readable hex, e.g. `03 33 80 80 00 88` (neutral).
    pub fn hex(&self) -> String {
        self.encode()
            .iter()
            .map(|b| format!("{b:02X}"))
            .collect::<Vec<_>>()
            .join(" ")
    }
}

/// Interpretation of byte 0 of the car's ~5-byte UDP status reply
/// (see [`parse_reply`]).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ModuleFamily {
    /// cooingdv wifi-car modules (5=480p, 29=`SKIING_480`, 9=720p,
    /// 12=1080p, 19=4K, 24=double-4K, 14–18 camera-control, …).
    WifiCar,
    /// cooingdv RC-UFO modules (83=`SPI_KL42_8K`, 63–72 SPI, 80–105
    /// FLOW/GL; ranges approximate, ids 80–82/85/88 are password-change
    /// variants).
    RcUfo,
    Unknown,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct ModuleInfo {
    pub id: u8,
    pub family: ModuleFamily,
    /// Marketing resolution label from the reference app's id table
    /// (`WifiIdUtils`); camera-control ids carry their per-id
    /// resolution (14=360, 15=480, 16=720, 17=1080, 18=4K).
    pub label: &'static str,
}

pub fn interpret_module_id(id: u8) -> ModuleInfo {
    let (family, label) = match id {
        5 | 175 => (ModuleFamily::WifiCar, "480p (wifi-car)"),
        29 => (ModuleFamily::WifiCar, "480p SKIING_480 (wifi-car)"),
        14 => (ModuleFamily::WifiCar, "360p camera-control (wifi-car)"),
        15 => (ModuleFamily::WifiCar, "480p camera-control (wifi-car)"),
        16 => (ModuleFamily::WifiCar, "720p camera-control (wifi-car)"),
        17 => (ModuleFamily::WifiCar, "1080p camera-control (wifi-car)"),
        18 => (ModuleFamily::WifiCar, "4K camera-control (wifi-car)"),
        19 => (ModuleFamily::WifiCar, "4K (wifi-car)"),
        24 => (ModuleFamily::WifiCar, "double-4K (wifi-car)"),
        9 | 21 | 25 | 26 | 27 | 28 | 30 => (ModuleFamily::WifiCar, "720p (wifi-car)"),
        12 | 23 => (ModuleFamily::WifiCar, "1080p (wifi-car)"),
        83 => (ModuleFamily::RcUfo, "SPI_KL42_8K (RC UFO)"),
        84 | 86 | 87 => (ModuleFamily::RcUfo, "KL41/KL42 8K (RC UFO)"),
        63..=72 => (ModuleFamily::RcUfo, "SPI resolution variant (RC UFO)"),
        // Ids 80–82/85/88 are password-change variants of this range.
        80..=82 | 85 | 88 => (
            ModuleFamily::RcUfo,
            "FLOW/GL password-change variant (RC UFO)",
        ),
        90..=101 | 103 | 105 => (ModuleFamily::RcUfo, "FLOW/GL variant (RC UFO)"),
        _ => (ModuleFamily::Unknown, "unknown module"),
    };
    ModuleInfo { id, family, label }
}

/// Photo/record event tag carried in byte 2 of a status reply.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ReplyEvent {
    /// Byte 2 = `'M'` (77).
    Photo,
    /// Byte 2 = `'X'` (88).
    Record,
}

/// Parsed fields of the car's ~5-byte UDP status reply:
///
/// - byte 0: module id (see [`interpret_module_id`]);
/// - byte 1: no evidenced meaning in the reference app (loaded and
///   discarded) — not surfaced here;
/// - byte 2: `'M'` (77) / `'X'` (88) photo/record event tag, when an
///   event is present;
/// - bytes 3–4: the two dedup counters, carried only by the long
///   form (> 4 bytes). The reference app keeps per-event dedup state
///   from them and, for long-form events only, replies with an ack
///   (`{9, 1}` photo / `{9, 2}` record); the short form (3–4 bytes)
///   carries no counters and gets no ack.
///
/// This is a documented parser only; core implements no reply
/// handling / ack sending beyond it.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct ReplyInfo {
    /// Byte 0: module id.
    pub module_id: u8,
    /// Byte 2 event tag, if present (`'M'` = photo, `'X'` = record).
    pub event: Option<ReplyEvent>,
    /// Byte 3 dedup counter (long form only; 0 for short/no-event).
    pub counter: u8,
    /// Byte 4 dedup counter (long form only; 0 for short/no-event).
    pub counter2: u8,
}

/// Ack for a long-form photo-event reply: `{9, 1}`.
pub const REPLY_ACK_PHOTO: [u8; 2] = [9, 1];
/// Ack for a long-form record-event reply: `{9, 2}`.
pub const REPLY_ACK_RECORD: [u8; 2] = [9, 2];

/// Parse a status reply. Returns `None` only for an empty packet.
/// Counters are surfaced only for the long form (> 4 bytes); short
/// 3–4-byte replies still expose their byte-2 event tag but report
/// zero counters, and per the reference they receive no ack
/// ([`REPLY_ACK_PHOTO`] / [`REPLY_ACK_RECORD`] are for long form).
pub fn parse_reply(bytes: &[u8]) -> Option<ReplyInfo> {
    let module_id = *bytes.first()?;
    let event = match bytes.get(2) {
        Some(b'M') => Some(ReplyEvent::Photo),
        Some(b'X') => Some(ReplyEvent::Record),
        _ => None,
    };
    let (counter, counter2) = if bytes.len() > 4 {
        (bytes[3], bytes[4])
    } else {
        (0, 0)
    };
    Some(ReplyInfo {
        module_id,
        event,
        counter,
        counter2,
    })
}

/// One reply-handling decision: an optional car-button event to act
/// on (photo/record) and an optional ack packet to send back.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct ReplyDecision {
    pub event: Option<ReplyEvent>,
    pub ack: Option<[u8; 2]>,
}

/// Stateful reply tracker mirroring the reference receiver (`q5`):
/// long-form (>4 byte) replies carry dedup counters at bytes 3/4 —
/// an event fires, with its ack, only when its counter strictly
/// increases or wraps from 255. Short-form (3-4 byte) replies fire
/// without an ack; they carry no counter, so we transition-dedup
/// them (fire on entering the event state, reset when a reply
/// carries no event) instead of stock's fire-on-every-reply, which
/// its UI click debounces absorb.
#[derive(Debug, Default)]
pub struct ReplyTracker {
    photo_counter: u8,
    record_counter: u8,
    prev_short_event: Option<ReplyEvent>,
}

impl ReplyTracker {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn on_reply(&mut self, bytes: &[u8]) -> ReplyDecision {
        let none = ReplyDecision {
            event: None,
            ack: None,
        };
        let Some(info) = parse_reply(bytes) else {
            return none;
        };
        if bytes.len() > 4 {
            self.prev_short_event = None;
            return match info.event {
                Some(ReplyEvent::Photo) => {
                    let c = bytes[3];
                    if c > self.photo_counter
                        || (self.photo_counter == 255 && c < self.photo_counter)
                    {
                        self.photo_counter = c;
                        ReplyDecision {
                            event: Some(ReplyEvent::Photo),
                            ack: Some(REPLY_ACK_PHOTO),
                        }
                    } else {
                        none
                    }
                }
                Some(ReplyEvent::Record) => {
                    let c = bytes[4];
                    if c > self.record_counter
                        || (self.record_counter == 255 && c < self.record_counter)
                    {
                        self.record_counter = c;
                        ReplyDecision {
                            event: Some(ReplyEvent::Record),
                            ack: Some(REPLY_ACK_RECORD),
                        }
                    } else {
                        none
                    }
                }
                None => none,
            };
        }
        if bytes.len() >= 3 {
            return match info.event {
                Some(e) => {
                    if self.prev_short_event == Some(e) {
                        none
                    } else {
                        self.prev_short_event = Some(e);
                        ReplyDecision {
                            event: Some(e),
                            ack: None,
                        }
                    }
                }
                None => {
                    self.prev_short_event = None;
                    none
                }
            };
        }
        self.prev_short_event = None;
        none
    }
}

/// Minimal RTSP SDP facts we need: media line + control attribute.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct StreamInfo {
    /// RTP payload type from `m=video 0 RTP/AVP <pt>` (26 = MJPEG).
    pub payload_type: u32,
    /// `a=control:` value, e.g. `track0`.
    pub control: Option<String>,
    pub is_mjpeg: bool,
}

/// Parse the tiny SDP this module family serves. Tolerant of CRLF/LF.
pub fn parse_sdp(sdp: &str) -> Option<StreamInfo> {
    let mut payload_type: Option<u32> = None;
    let mut control: Option<String> = None;
    for line in sdp.lines() {
        let line = line.trim();
        if let Some(rest) = line.strip_prefix("m=video") {
            // m=video 0 RTP/AVP 26
            if let Some(pt) = rest.split_whitespace().last() {
                payload_type = pt.parse::<u32>().ok();
            }
        } else if let Some(rest) = line.strip_prefix("a=control:") {
            control = Some(rest.trim().to_string());
        }
    }
    payload_type.map(|pt| StreamInfo {
        payload_type: pt,
        control,
        is_mjpeg: pt == 26,
    })
}

/// Reassembles MJPEG frames from RTP payloads (RFC 2435).
///
/// This module family strips JPEG headers: RTP payloads behind the
/// 8-byte MJPEG header carry entropy-coded scan data only (proven
/// against the reference app's `libmjpeg_jni.so`, which prepends a
/// 605-byte header template selected by the packet's Q value,
/// patches in width/height, and appends EOI). This depacketizer
/// therefore reconstructs a decodable JPEG per frame, mirroring
/// FFmpeg's rtpdec_jpeg: wire quantisation tables when Q > 127
/// (Q=255: dynamic tables in every first packet, after the restart
/// header on Type 64/65 packets), otherwise DQT generated from the
/// Q quality byte (libjpeg scaling, verified byte-for-byte against
/// the native templates — see [`crate::jpeg_header`]), SOF0 sampling
/// from the Type (1/65 = 4:2:0), DRI from the restart header,
/// standard DHT/SOS segments, scan data, and EOI. Streams that do
/// carry complete JPEGs (SOI-first fragments) pass through as-is.
///
/// A completed frame plus evidence about its wire shape:
/// `had_soi == false` means the fragments carried scan data only and
/// the header was reconstructed.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct CompletedFrame {
    pub jpeg: Vec<u8>,
    pub had_soi: bool,
    /// First-packet wire facts for diagnostics, e.g.
    /// `typ=65 q=255 640x352 quant=wire dri=32 soi=false hex=[...]`.
    pub wire: String,
}

#[derive(Debug, Default)]
pub struct MjpegDepacketizer {
    /// Entropy-coded scan data assembled so far (or a complete JPEG
    /// when the stream sends SOI-first fragments).
    frame: Vec<u8>,
    started: bool,
    /// Q byte from the current frame's first packet (JPEG quality
    /// for Type 1 packets).
    quality: u8,
    /// Type byte from the current frame's first packet.
    frame_type: u8,
    /// Hex of the current frame's first payload bytes (diagnostics).
    first_hex: String,
    /// Restart interval from the current frame's restart header.
    frame_dri: u16,
    /// Cached wire quant tables for Q in 128..254 (first-seen wins).
    quant_cache: std::collections::HashMap<u8, Vec<crate::jpeg_header::QuantTable>>,
    /// Frame dimensions from the first packet's width/height bytes
    /// (each is dimension/8); 0 = unknown, fall back to 640x360.
    width: u16,
    height: u16,
    /// Quantisation tables carried by the current frame's first packet.
    quant: Option<Vec<crate::jpeg_header::QuantTable>>,
}

impl MjpegDepacketizer {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn reset(&mut self) {
        self.frame.clear();
        self.started = false;
        self.quality = 0;
        self.frame_type = 0;
        self.first_hex.clear();
        self.frame_dri = 0;
        self.width = 0;
        self.height = 0;
        self.quant = None;
    }

    /// Feed one RTP packet. Returns a completed frame when a frame ends
    /// (marker bit set, or superseded by a new frame start).
    pub fn feed_rtp_packet(&mut self, packet: &[u8]) -> Option<CompletedFrame> {
        let (payload, marker) = parse_rtp_payload(packet)?;
        if payload.len() < 8 {
            return None;
        }
        // RFC 2435 MJPEG header: type-specific, u24 fragment offset,
        // Type, Q, width/8, height/8. Types 64/65 add a 4-byte
        // restart header ([interval][flags|count]) after the main
        // header in EVERY packet; Q > 127 means a quantisation-table
        // header follows in the first packet (Q=255: dynamic, sent
        // every frame). Mirrors FFmpeg's rtpdec_jpeg.c.
        let frag_offset =
            ((payload[1] as usize) << 16) | ((payload[2] as usize) << 8) | payload[3] as usize;
        let typ = payload[4];
        let q = payload[5];
        if typ & !0x40 > 1 {
            return None; // unsupported sampling type (only 0/1 defined)
        }
        let mut data_start = 8usize;
        let mut dri_this: u16 = 0;
        if typ & 0x40 != 0 {
            if payload.len() < 12 {
                return None;
            }
            dri_this = u16::from_be_bytes([payload[8], payload[9]]);
            data_start = 12;
        }
        let mut wire_quant: Option<Vec<crate::jpeg_header::QuantTable>> = None;
        if frag_offset == 0 && q > 127 {
            // Quantisation-table header: [MBZ][precision][length u16],
            // then raw tables (64B each, 8-bit; 128B if precision=1).
            if payload.len() < data_start + 4 {
                return None;
            }
            let precision = payload[data_start + 1];
            let qlen =
                u16::from_be_bytes([payload[data_start + 2], payload[data_start + 3]]) as usize;
            let qstart = data_start + 4;
            if qlen == 0 {
                if q == 255 {
                    return None; // dynamic tables promised but absent
                }
                wire_quant = Some(self.quant_cache.get(&(q - 128))?.clone());
            } else {
                let entry = if precision == 0 { 64 } else { 128 };
                if !qlen.is_multiple_of(entry) || qstart + qlen > payload.len() {
                    return None;
                }
                let mut tables = Vec::new();
                let mut i = qstart;
                while i < qstart + qlen {
                    tables.push(crate::jpeg_header::QuantTable {
                        id: tables.len() as u8,
                        precision,
                        values: payload[i..i + entry].to_vec(),
                    });
                    i += entry;
                }
                if q < 255 {
                    self.quant_cache
                        .entry(q - 128)
                        .or_insert_with(|| tables.clone());
                }
                wire_quant = Some(tables);
                data_start = qstart + qlen;
            }
        }
        let data = &payload[data_start..];
        let mut completed: Option<CompletedFrame> = None;
        if frag_offset == 0 {
            if self.started && !self.frame.is_empty() {
                completed = self.take_frame(false);
            }
            self.frame.clear();
            self.frame.extend_from_slice(data);
            self.started = true;
            self.quality = q;
            self.frame_type = typ;
            self.frame_dri = dri_this;
            self.quant = wire_quant;
            self.first_hex = payload[..payload.len().min(24)]
                .iter()
                .map(|b| format!("{b:02x}"))
                .collect::<Vec<_>>()
                .join(" ");
            self.width = u16::from(payload[6]) * 8;
            self.height = u16::from(payload[7]) * 8;
        } else if self.started {
            self.frame.extend_from_slice(data);
        } else {
            return None;
        }
        if marker {
            if let Some(done) = self.take_frame(true) {
                return Some(done);
            }
        }
        completed
    }

    fn take_frame(&mut self, _marker: bool) -> Option<CompletedFrame> {
        if self.frame.is_empty() {
            return None;
        }
        self.started = false;
        let had_soi = self.frame.starts_with(&[0xFF, 0xD8]);
        let wire = format!(
            "typ={} q={} {}x{} quant={} dri={} soi={} hex=[{}]",
            self.frame_type,
            self.quality,
            self.width,
            self.height,
            if self.quant.is_some() { "wire" } else { "gen" },
            self.frame_dri,
            had_soi,
            self.first_hex
        );
        Some(CompletedFrame {
            jpeg: self.finish_frame(),
            had_soi,
            wire,
        })
    }

    fn finish_frame(&mut self) -> Vec<u8> {
        let scan = std::mem::take(&mut self.frame);
        self.started = false;
        let mut f = if scan.starts_with(&[0xFF, 0xD8]) {
            // Complete JPEG already (some modules send SOI-first).
            scan
        } else {
            // Header-stripped scan data: reconstruct the JPEG header
            // (SOI/DQT/SOF0/DHT/SOS) the way the reference native
            // library does, then the scan.
            let width = if self.width > 0 { self.width } else { 640 };
            let height = if self.height > 0 { self.height } else { 360 };
            // Q=0/100/255 sentinel values would clamp to all-ones
            // DQT and decode as flat grey; fall back to the base
            // (quality 50) tables instead.
            let quality = if self.quality == 0 || self.quality >= 100 {
                50
            } else {
                self.quality
            };
            // RFC 2435 sampling: Type 1/65 is 4:2:0 (Y 2x2 = 0x22);
            // Type 0/64 is 1x1 (0x11). Restart interval becomes DRI.
            let y_sampling = if self.frame_type & !0x40 != 0 {
                0x22
            } else {
                0x11
            };
            let mut jpeg = crate::jpeg_header::build_jpeg_header(
                quality,
                self.quant.as_deref(),
                width,
                height,
                y_sampling,
                self.frame_dri,
            );
            jpeg.extend_from_slice(&scan);
            jpeg
        };
        self.quant = None;
        if !f.ends_with(&[0xFF, 0xD9]) {
            f.extend_from_slice(&[0xFF, 0xD9]);
        }
        f
    }
}

/// Strip the RTP fixed header (with padding/CSRC/extension handling).
/// Returns (payload, marker_bit).
fn parse_rtp_payload(packet: &[u8]) -> Option<(&[u8], bool)> {
    if packet.len() < 12 {
        return None;
    }
    let b0 = packet[0];
    if b0 >> 6 != 2 {
        return None;
    }
    let marker = packet[1] >> 7 == 1;
    let has_padding = b0 & 0x20 != 0;
    let has_extension = b0 & 0x10 != 0;
    let cc = (b0 & 0x0F) as usize;
    let mut start = 12 + cc * 4;
    if has_extension {
        if packet.len() < start + 4 {
            return None;
        }
        let ext_words = ((packet[start + 2] as usize) << 8) | packet[start + 3] as usize;
        start += 4 + ext_words * 4;
    }
    if start > packet.len() {
        return None;
    }
    let mut payload = &packet[start..];
    if has_padding {
        if payload.is_empty() {
            return None;
        }
        let pad = *payload.last().unwrap() as usize;
        if pad > 0 && pad <= payload.len() {
            payload = &payload[..payload.len() - pad];
        }
    }
    Some((payload, marker))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn neutral_packet_matches_reference() {
        assert_eq!(
            DrivePacket::neutral(),
            DrivePacket {
                steer: 128,
                throttle: 128,
                buttons: 0
            }
        );
        assert_eq!(DrivePacket::neutral().encode(), [3, 51, 128, 128, 0, 136]);
        assert_eq!(DrivePacket::neutral().hex(), "03 33 80 80 00 88");
    }

    #[test]
    fn golden_vectors() {
        // neutral
        assert_eq!(DrivePacket::neutral().encode(), [3, 51, 128, 128, 0, 136]);
        // full forward
        assert_eq!(
            DrivePacket::from_axes(1.0, 0.0, 0).encode(),
            [3, 51, 128, 255, 0, 136]
        );
        // full reverse (offset value 1 encodes as 0)
        assert_eq!(
            DrivePacket::from_axes(-1.0, 0.0, 0).encode(),
            [3, 51, 128, 0, 0, 136]
        );
        // full steer right / left
        assert_eq!(
            DrivePacket::from_axes(0.0, 1.0, 0).encode(),
            [3, 51, 255, 128, 0, 136]
        );
        assert_eq!(
            DrivePacket::from_axes(0.0, -1.0, 0).encode(),
            [3, 51, 1, 128, 0, 136]
        );
        // half forward: 0.5 * 127 = 63.5 truncates to 63 -> 128 + 63 = 191
        assert_eq!(
            DrivePacket::from_axes(0.5, 0.0, 0).encode(),
            [3, 51, 128, 191, 0, 136]
        );
    }

    #[test]
    fn axes_mapping() {
        // from_axes keeps (throttle, steer, buttons) parameter order;
        // fields/wire order are steer-first, offset-binary, no abs().
        let p = DrivePacket::from_axes(1.0, 0.0, 0);
        assert_eq!((p.steer, p.throttle), (128, 255));
        let p = DrivePacket::from_axes(0.0, 1.0, 0);
        assert_eq!((p.steer, p.throttle), (255, 128));
        let p = DrivePacket::from_axes(-1.0, -1.0, 0);
        assert_eq!((p.steer, p.throttle), (1, 1));
        // truncation toward zero, not rounding/floor: -63.5 -> -63 -> 65
        let p = DrivePacket::from_axes(-0.5, 0.5, 0);
        assert_eq!((p.steer, p.throttle), (191, 65));
        // out-of-range axes clamp to -1.0..=1.0
        let p = DrivePacket::from_axes(2.0, -2.0, 0);
        assert_eq!(p.encode(), [3, 51, 1, 255, 0, 136]);
    }

    #[test]
    fn full_packet_and_clamps() {
        assert_eq!(
            DrivePacket::new(255, 255, 0xFF).encode(),
            [3, 51, 255, 255, 255, 136]
        );
        // new() is wire order (steer, throttle, buttons)
        assert_eq!(
            DrivePacket::new(10, 20, 0).encode(),
            [3, 51, 10, 20, 0, 136]
        );
        // steer byte clamps to 1..=255 (reference-loop behaviour)
        assert_eq!(DrivePacket::new(0, 7, 0).encode()[2], 1);
        assert_eq!(DrivePacket::new(0, 7, 0).encode()[3], 7);
        // throttle byte: values <= 1 encode as 0, capped at 255
        assert_eq!(DrivePacket::new(128, 0, 0).encode()[3], 0);
        assert_eq!(DrivePacket::new(128, 1, 0).encode()[3], 0);
        assert_eq!(DrivePacket::new(128, 2, 0).encode()[3], 2);
    }

    #[test]
    fn button_constants() {
        assert_eq!(BTN_SNAKE_FORWARD, 0x01);
        assert_eq!(BTN_SNAKE_BACKWARD, 0x02);
        assert_eq!(BTN_RIGHT_FORWARD, 0x04);
        assert_eq!(BTN_LEFT_FORWARD, 0x08);
        assert_eq!(BTN_CAMERA_RISE, 0x10);
        assert_eq!(BTN_CAMERA_DROP, 0x20);
        assert_eq!(BTN_DRIFT, 0x40);
        assert_eq!(BTN_EMERGENCY_STOP, 0x80);
        // buttons are raw passthrough in core
        let p = DrivePacket::from_axes(0.0, 0.0, BTN_EMERGENCY_STOP);
        assert_eq!(p.encode(), [3, 51, 128, 128, 0x80, 136]);
    }

    #[test]
    fn module_ids() {
        assert_eq!(interpret_module_id(5).family, ModuleFamily::WifiCar);
        assert_eq!(interpret_module_id(5).label, "480p (wifi-car)");
        // 29 is SKIING_480, not 720p
        assert_eq!(interpret_module_id(29).family, ModuleFamily::WifiCar);
        assert!(interpret_module_id(29).label.contains("480"));
        assert!(interpret_module_id(29).label.contains("SKIING_480"));
        // camera-control ids 14-18 carry per-id resolutions
        assert!(interpret_module_id(14)
            .label
            .starts_with("360p camera-control"));
        assert!(interpret_module_id(15)
            .label
            .starts_with("480p camera-control"));
        assert!(interpret_module_id(16)
            .label
            .starts_with("720p camera-control"));
        assert!(interpret_module_id(17)
            .label
            .starts_with("1080p camera-control"));
        assert!(interpret_module_id(18)
            .label
            .starts_with("4K camera-control"));
        for id in 14..=18 {
            assert_eq!(interpret_module_id(id).family, ModuleFamily::WifiCar);
        }
        // 19 = 4K, 24 = double-4K (no longer camera-control lumped)
        assert!(interpret_module_id(19).label.starts_with("4K ("));
        assert!(interpret_module_id(24).label.starts_with("double-4K"));
        assert_eq!(interpret_module_id(83).family, ModuleFamily::RcUfo);
        assert_eq!(interpret_module_id(83).label, "SPI_KL42_8K (RC UFO)");
        // 80-82/85/88 are password-change variants
        assert_eq!(interpret_module_id(80).family, ModuleFamily::RcUfo);
        assert!(interpret_module_id(85).label.contains("password-change"));
        assert_eq!(interpret_module_id(200).family, ModuleFamily::Unknown);
    }

    #[test]
    fn reply_parsing() {
        // plain status reply: module id only, no event
        let r = parse_reply(&[5, 2, 0, 0, 0]).expect("status parses");
        assert_eq!(r.module_id, 5);
        assert_eq!(r.event, None);
        assert_eq!((r.counter, r.counter2), (0, 0));
        // long form (>4 bytes): event tag + both dedup counters
        let r = parse_reply(&[5, 0, b'M', 7, 9]).expect("photo event parses");
        assert_eq!(r.event, Some(ReplyEvent::Photo));
        assert_eq!((r.counter, r.counter2), (7, 9));
        let r = parse_reply(&[5, 0, b'X', 3, 4]).expect("record event parses");
        assert_eq!(r.event, Some(ReplyEvent::Record));
        assert_eq!((r.counter, r.counter2), (3, 4));
        // short form (3-4 bytes): event tag present, no counters/ack
        let r = parse_reply(&[5, 0, b'M']).expect("short photo parses");
        assert_eq!(r.event, Some(ReplyEvent::Photo));
        assert_eq!((r.counter, r.counter2), (0, 0));
        let r = parse_reply(&[5, 0, b'X', 7]).expect("short record parses");
        assert_eq!(r.event, Some(ReplyEvent::Record));
        assert_eq!((r.counter, r.counter2), (0, 0));
        // ack shapes for long-form events
        assert_eq!(REPLY_ACK_PHOTO, [9, 1]);
        assert_eq!(REPLY_ACK_RECORD, [9, 2]);
        // empty packet has no module id
        assert!(parse_reply(&[]).is_none());
    }

    #[test]
    fn reply_tracker_dedups_and_acks() {
        let mut t = ReplyTracker::new();
        // Long-form photo: counter 5 advances from 0 -> fire + ack.
        let d = t.on_reply(&[5, 0, b'M', 5, 0]);
        assert_eq!(d.event, Some(ReplyEvent::Photo));
        assert_eq!(d.ack, Some(REPLY_ACK_PHOTO));
        // Same counter again -> nothing.
        let d = t.on_reply(&[5, 0, b'M', 5, 0]);
        assert_eq!(
            d,
            ReplyDecision {
                event: None,
                ack: None
            }
        );
        // Lower counter without wrap -> nothing, stored counter unchanged.
        let d = t.on_reply(&[5, 0, b'M', 3, 0]);
        assert_eq!(d.event, None);
        // Advance to 255, then wrap to 0 -> fires again (stock rule).
        assert!(t.on_reply(&[5, 0, b'M', 255, 0]).event.is_some());
        let d = t.on_reply(&[5, 0, b'M', 0, 0]);
        assert_eq!(d.event, Some(ReplyEvent::Photo));
        // Record uses the byte-4 counter, ack {9,2}.
        let d = t.on_reply(&[5, 0, b'X', 0, 7]);
        assert_eq!(d.event, Some(ReplyEvent::Record));
        assert_eq!(d.ack, Some(REPLY_ACK_RECORD));
        // Short form: transition fires once (no ack), repeats suppressed
        // until a reply with no event resets the transition.
        let d = t.on_reply(&[5, 0, b'M']);
        assert_eq!((d.event, d.ack), (Some(ReplyEvent::Photo), None));
        let d = t.on_reply(&[5, 0, b'M']);
        assert_eq!(d.event, None);
        assert!(t.on_reply(&[5, 0, 0]).event.is_none());
        let d = t.on_reply(&[5, 0, b'M']);
        assert_eq!(d.event, Some(ReplyEvent::Photo));
    }

    #[test]
    fn parses_captured_sdp() {
        let sdp = "v=0\r\no=- 1 1 IN IP4 127.0.0.1\r\ns=Test\r\na=type:broadcast\r\n\
                   t=0 0\r\nc=IN IP4 0.0.0.0\r\nm=video 0 RTP/AVP 26\r\na=control:track0\r\n";
        let info = parse_sdp(sdp).expect("sdp parses");
        assert_eq!(info.payload_type, 26);
        assert!(info.is_mjpeg);
        assert_eq!(info.control.as_deref(), Some("track0"));
    }

    fn rtp_packet(marker: bool, frag_offset: usize, chunk: &[u8]) -> Vec<u8> {
        let mut p = vec![0x80u8, ((marker as u8) << 7) | 26, 0, 1];
        p.extend_from_slice(&[0, 0, 0, 0]); // timestamp
        p.extend_from_slice(&[0xAA, 0xBB, 0xCC, 0xDD]); // SSRC
                                                        // MJPEG header: type-specific=0, fragment offset u24, type=1, Q=10, w=80*8, h=60*8
        p.push(0);
        p.push(((frag_offset >> 16) & 0xFF) as u8);
        p.push(((frag_offset >> 8) & 0xFF) as u8);
        p.push((frag_offset & 0xFF) as u8);
        p.push(1);
        p.push(10);
        p.push(80);
        p.push(60);
        p.extend_from_slice(chunk);
        p
    }

    #[test]
    fn depacketizes_fragmented_jpeg() {
        let jpeg: Vec<u8> = vec![0xFF, 0xD8, 1, 2, 3, 4, 5, 0xFF, 0xD9];
        let mut d = MjpegDepacketizer::new();
        assert!(d
            .feed_rtp_packet(&rtp_packet(false, 0, &jpeg[..4]))
            .is_none());
        let frame = d
            .feed_rtp_packet(&rtp_packet(true, 4, &jpeg[4..]))
            .expect("frame completes on marker");
        assert_eq!(frame.jpeg, jpeg);
        assert!(frame.had_soi);
    }

    #[test]
    fn depacketizer_reports_missing_soi() {
        // Header-less scan fragments: no FFD8 at a frame start.
        let raw: Vec<u8> = vec![0x11, 0x22, 0x33, 0x44];
        let mut d = MjpegDepacketizer::new();
        let frame = d
            .feed_rtp_packet(&rtp_packet(true, 0, &raw))
            .expect("frame completes on marker");
        assert!(!frame.had_soi);
    }

    #[test]
    fn depacketizer_reconstructs_header_for_scan_only_stream() {
        // rtp_packet uses Type 1, Q=10, width 80*8=640, height 60*8=480.
        let scan: Vec<u8> = vec![0x11, 0x22, 0x33, 0x44];
        let mut d = MjpegDepacketizer::new();
        assert!(d
            .feed_rtp_packet(&rtp_packet(false, 0, &scan[..2]))
            .is_none());
        let frame = d
            .feed_rtp_packet(&rtp_packet(true, 2, &scan[2..]))
            .expect("frame completes on marker");
        assert!(!frame.had_soi);
        let j = &frame.jpeg;
        // SOI + DQT(luminance, id 0) with Q10-scaled base values.
        assert_eq!(&j[..7], &[0xFF, 0xD8, 0xFF, 0xDB, 0x00, 0x43, 0x00]);
        assert_eq!(&j[7..10], &[80, 55, 60]);
        // SOF0 patched with 640x480.
        let pos = j
            .windows(2)
            .position(|w| w == [0xFF, 0xC0])
            .expect("SOF0 present");
        assert_eq!(&j[pos + 5..pos + 9], &[0x01, 0xE0, 0x02, 0x80]);
        // Scan bytes followed by appended EOI.
        assert!(j.ends_with(&[0x11, 0x22, 0x33, 0x44, 0xFF, 0xD9]));
    }

    #[test]
    fn depacketizer_type0_uses_wire_quant_tables() {
        // Type 0, Q=255: quant tables (id0 all 7s, id1 all 9s) then scan.
        let mut p = vec![0x80u8, (1u8 << 7) | 26, 0, 1];
        p.extend_from_slice(&[0, 0, 0, 0]);
        p.extend_from_slice(&[0xAA, 0xBB, 0xCC, 0xDD]);
        p.push(0); // type-specific
        p.extend_from_slice(&[0, 0, 0]); // fragment offset 0
        p.push(0); // Type 0
        p.push(255); // Q=255
        p.push(80); // width 640
        p.push(45); // height 360
                    // RFC2435 quant header [MBZ][precision=0][length=128] + raw tables.
        p.extend_from_slice(&[0x00, 0x00, 0x00, 0x80]);
        p.extend_from_slice(&[7u8; 64]);
        p.extend_from_slice(&[9u8; 64]);
        p.extend_from_slice(&[0xAB, 0xCD]);
        let mut d = MjpegDepacketizer::new();
        let frame = d.feed_rtp_packet(&p).expect("frame completes on marker");
        assert!(!frame.had_soi);
        let j = &frame.jpeg;
        assert_eq!(&j[..7], &[0xFF, 0xD8, 0xFF, 0xDB, 0x00, 0x43, 0x00]);
        assert!(j[7..71].iter().all(|&b| b == 7));
        // Second DQT carries table id 1 with all 9s.
        let first = j.windows(2).position(|w| w == [0xFF, 0xDB]).unwrap();
        let pos = first
            + 2
            + j[first + 2..]
                .windows(2)
                .position(|w| w == [0xFF, 0xDB])
                .unwrap();
        assert_eq!(j[pos + 4], 0x01);
        assert!(j[pos + 5..pos + 69].iter().all(|&b| b == 9));
        assert!(j.ends_with(&[0xAB, 0xCD, 0xFF, 0xD9]));
    }

    #[test]
    fn depacketizer_q255_any_type_uses_wire_quant_when_parseable() {
        // Observed on device: typ=65 q=255, quant tables after the
        // 8-byte header (u16 length + id-prefixed tables), then scan.
        let mut p = vec![0x80u8, (1u8 << 7) | 26, 0, 1];
        p.extend_from_slice(&[0, 0, 0, 0]);
        p.extend_from_slice(&[0xAA, 0xBB, 0xCC, 0xDD]);
        p.push(0); // type-specific
        p.extend_from_slice(&[0, 0, 0]); // fragment offset 0
        p.push(65); // Type byte as observed on this firmware
        p.push(255); // Q=255
        p.push(80); // width 640
        p.push(44); // height 352
                    // Restart header (Type 65): interval 32, flags/count FFFF.
        p.extend_from_slice(&[0x00, 0x20, 0xFF, 0xFF]);
        // Quant header [MBZ][precision=0][length=128] + raw tables.
        p.extend_from_slice(&[0x00, 0x00, 0x00, 0x80]);
        p.extend_from_slice(&[7u8; 64]);
        p.extend_from_slice(&[9u8; 64]);
        p.extend_from_slice(&[0xAB, 0xCD]);
        let mut d = MjpegDepacketizer::new();
        let frame = d.feed_rtp_packet(&p).expect("frame completes on marker");
        assert!(!frame.had_soi);
        assert!(
            frame.wire.contains("typ=65 q=255 640x352 quant=wire"),
            "wire: {}",
            frame.wire
        );
        let j = &frame.jpeg;
        assert!(j[7..71].iter().all(|&b| b == 7));
        // DRI segment present (restart interval 32); SOF Y sampling 0x22.
        assert!(j.windows(2).any(|w| w == [0xFF, 0xDD]));
        let sof = j.windows(2).position(|w| w == [0xFF, 0xC0]).unwrap();
        assert_eq!(j[sof + 11], 0x22);
        assert!(j.ends_with(&[0xAB, 0xCD, 0xFF, 0xD9]));
    }

    #[test]
    fn constants() {
        assert_eq!(HEARTBEAT, [1, 1]);
        assert_eq!(CONTROL_OFF, [8, 1]);
        assert_eq!(rtsp_url(CAR_IP), "rtsp://192.168.1.1:7070/webcam");
    }
}
