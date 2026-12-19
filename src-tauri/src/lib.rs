//! Tauri shell for KF32 FPV.
//!
//! Commands are thin: encoding/diagnostics live in `kf32_core`, sockets
//! bound to the car network live behind the Android plugin
//! (`NetPlugin`, see `android_net.rs`), and the RTSP→MJPEG relay runs in
//! `relay.rs`. On Android, `car_connect` binds this process to the car
//! network inside the plugin, so the plain UDP/TCP sockets used here
//! (heartbeat probe, relay producer) reach `192.168.1.1` while every
//! other app keeps the system default network.

mod android_net;
mod relay;

use std::io::{BufRead, BufReader, Read, Seek, SeekFrom, Write};
use std::net::{TcpListener, TcpStream, UdpSocket};
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use kf32_core::diagnostics::RollingLog;
use kf32_core::protocol::{
    DrivePacket, ReplyEvent, ReplyTracker, CONTROL_OFF, CONTROL_PORT, HEARTBEAT,
};
use serde_json::{json, Value};
use tauri::{AppHandle, Emitter, Manager, State};

pub struct AppState {
    log: Arc<Mutex<RollingLog>>,
    relay: relay::RelayManager,
    /// Photo/video output directories. On Android these resolve to
    /// the app-specific external Pictures/Movies dirs
    /// (`Android/data/<pkg>/files/Pictures|Movies`, like stock), so
    /// recordings are visible in file managers; MediaStore gallery
    /// export is a follow-up.
    photos_dir: PathBuf,
    videos_dir: PathBuf,
    /// Ephemeral localhost port of the recordings file server used
    /// by the in-app video player (range-streamed MP4 playback).
    file_port: u16,
    /// The one control socket to (car_host, 7099), created at connect
    /// time and shared by drive packets, the 1 s heartbeat, reply
    /// acks and the receiver thread — mirroring the reference app's
    /// single DatagramSocket (s5/q5/r5). On Android the process is
    /// bound to the car network by the plugin, so this plain socket
    /// reaches the car; on desktop it simply sends toward the
    /// configured host (useful on a bench LAN).
    drive_sock: Mutex<Option<Arc<UdpSocket>>>,
    car_host: Mutex<String>,
    /// True between successful connect and disconnect; gates drive
    /// sends so no packet can follow CONTROL_OFF.
    control_open: AtomicBool,
    sock_stop: Arc<AtomicBool>,
    sock_thread: Mutex<Option<std::thread::JoinHandle<()>>>,
    /// MP4 paths with an AVI→MP4 conversion currently running. The
    /// gallery kicks off preview conversions in the background, so a
    /// tap-to-play (or a second refresh) must join the in-flight
    /// conversion instead of transcoding into the same file twice.
    mp4_inflight: Mutex<std::collections::HashSet<PathBuf>>,
}

impl AppState {
    fn drive_socket(&self) -> Result<Arc<UdpSocket>, String> {
        let mut slot = self.drive_sock.lock().unwrap();
        if let Some(sock) = slot.as_ref() {
            return Ok(Arc::clone(sock));
        }
        let host = self.car_host.lock().unwrap().clone();
        let sock = UdpSocket::bind("0.0.0.0:0").map_err(|e| format!("udp bind: {e}"))?;
        sock.connect((host.as_str(), CONTROL_PORT))
            .map_err(|e| format!("udp connect {host}: {e}"))?;
        let arc = Arc::new(sock);
        *slot = Some(Arc::clone(&arc));
        Ok(arc)
    }

    fn send_udp(&self, bytes: &[u8]) -> Result<(), String> {
        if !self.control_open.load(Ordering::Relaxed) {
            return Err("control socket closed".to_string());
        }
        let sock = self.drive_socket()?;
        sock.send(bytes)
            .map(|_| ())
            .map_err(|e| format!("udp send: {e}"))
    }

    /// Start the single control-socket thread: 1 s heartbeat sends
    /// (stock Q4 timer cadence, from the same socket as drive) and
    /// reply receiving — long-form 'M'/'X' events are acked
    /// ({9,1}/{9,2}) and surfaced to the UI as `car-reply-event`
    /// ("photo"/"record"), like stock's car-button self-clicks.
    fn start_control_thread(&self, app: AppHandle) {
        let mut slot = self.sock_thread.lock().unwrap();
        if slot.is_some() {
            return;
        }
        let sock = match self.drive_socket() {
            Ok(s) => s,
            Err(e) => {
                self.note("control_thread_error", &e);
                return;
            }
        };
        let stop = Arc::clone(&self.sock_stop);
        stop.store(false, Ordering::Relaxed);
        let log = Arc::clone(&self.log);
        let handle = std::thread::spawn(move || {
            let _ = sock.set_read_timeout(Some(Duration::from_millis(250)));
            let mut tracker = ReplyTracker::new();
            let mut last_hb = Instant::now();
            let _ = sock.send(&HEARTBEAT);
            let mut buf = [0u8; 128];
            while !stop.load(Ordering::Relaxed) {
                if last_hb.elapsed() >= Duration::from_secs(1) {
                    let _ = sock.send(&HEARTBEAT);
                    last_hb = Instant::now();
                }
                match sock.recv(&mut buf) {
                    Ok(n) => {
                        let decision = tracker.on_reply(&buf[..n]);
                        if let Some(ack) = decision.ack {
                            let _ = sock.send(&ack);
                        }
                        if let Some(ev) = decision.event {
                            let kind = match ev {
                                ReplyEvent::Photo => "photo",
                                ReplyEvent::Record => "record",
                            };
                            let secs = SystemTime::now()
                                .duration_since(UNIX_EPOCH)
                                .map(|d| d.as_secs())
                                .unwrap_or(0);
                            if let Ok(log) = log.lock() {
                                let _ =
                                    log.append(&format!("[unix:{secs}] car_reply_event {kind}"));
                            }
                            let _ = app.emit("car-reply-event", kind);
                        }
                    }
                    Err(e)
                        if e.kind() == std::io::ErrorKind::WouldBlock
                            || e.kind() == std::io::ErrorKind::TimedOut =>
                    {
                        continue;
                    }
                    Err(_) => {
                        if stop.load(Ordering::Relaxed) {
                            break;
                        }
                        std::thread::sleep(Duration::from_millis(50));
                    }
                }
            }
        });
        *slot = Some(handle);
    }

    fn stop_control_thread(&self) {
        self.sock_stop.store(true, Ordering::Relaxed);
        if let Some(h) = self.sock_thread.lock().unwrap().take() {
            let _ = h.join();
        }
    }
}

impl AppState {
    fn note(&self, event: &str, message: &str) {
        let secs = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map(|d| d.as_secs())
            .unwrap_or(0);
        let line = format!("[unix:{secs}] {event} {message}");
        if let Ok(log) = self.log.lock() {
            let _ = log.append(&line);
        }
    }
}

fn status_json(detail: &str) -> Value {
    json!({
        "connected": false,
        "androidPlugin": false,
        "dualWifi": Value::Null,
        "defaultPreserved": Value::Null,
        "moduleId": Value::Null,
        "platform": std::env::consts::OS,
        "detail": detail,
    })
}

/// Send one heartbeat on the shared control socket and read the
/// car's status reply (module id byte). Best-effort diagnostics
/// used right after connecting, before the control thread starts.
fn probe_module_id(state: &AppState) -> Option<u16> {
    let sock = state.drive_socket().ok()?;
    sock.set_read_timeout(Some(Duration::from_secs(2))).ok()?;
    sock.send(&HEARTBEAT).ok()?;
    let mut buf = [0u8; 64];
    let n = sock.recv(&mut buf).ok()?;
    if n >= 1 {
        Some(buf[0] as u16)
    } else {
        None
    }
}

#[tauri::command]
fn car_status(state: State<'_, AppState>) -> Value {
    state.note("car_status", "queried");
    let mut v = status_json("Not connected. Use Connect to join the car hotspot.");
    if let Some(url) = state.relay.current_url() {
        v["relayUrl"] = json!(url);
    }
    v["relayInfo"] = json!(state.relay.info_string());
    v
}

#[tauri::command]
async fn car_connect(
    app: AppHandle,
    state: State<'_, AppState>,
    ssid: String,
    host: String,
    password: Option<String>,
    use_prefix: Option<bool>,
    prefix: Option<String>,
) -> Result<Value, String> {
    state.note("car_connect", &format!("ssid={ssid} host={host}"));
    state.stop_control_thread();
    state.control_open.store(false, Ordering::Relaxed);
    *state.car_host.lock().unwrap() = host.clone();
    *state.drive_sock.lock().unwrap() = None; // reconnect socket to the new host
    #[cfg(target_os = "android")]
    {
        let payload = json!({
            "ssid": ssid,
            "password": password.unwrap_or_default(),
            "usePrefix": use_prefix.unwrap_or(false),
            "prefix": prefix.unwrap_or_default(),
        });
        match android_net::android::call::<Value>(&app, "connectCar", payload).await {
            Ok(mut v) => {
                if v.get("connected").and_then(|c| c.as_bool()) == Some(true) {
                    if let Some(id) = probe_module_id(&state) {
                        v["moduleId"] = json!(id);
                        let info = kf32_core::protocol::interpret_module_id(id as u8);
                        if let Some(d) = v.get("detail").and_then(|d| d.as_str()) {
                            v["detail"] = json!(format!("{d} Module {}: {}.", id, info.label));
                        }
                    }
                    state.control_open.store(true, Ordering::Relaxed);
                    state.start_control_thread(app.clone());
                    match state.relay.start(&host) {
                        Ok(url) => v["relayUrl"] = json!(url),
                        Err(e) => v["relayError"] = json!(e),
                    }
                }
                Ok(v)
            }
            Err(e) => Ok(status_json(&format!("Android plugin call failed: {e}"))),
        }
    }
    #[cfg(not(target_os = "android"))]
    {
        let _ = (password, use_prefix, prefix);
        Ok(status_json(
            "Wi-Fi specifier connection is Android-only. On desktop, use the relay against a car on the same LAN (car_start_relay), or run the Android build.",
        ))
    }
}

#[tauri::command]
async fn car_scan_for_car(app: AppHandle) -> Result<Value, String> {
    #[cfg(target_os = "android")]
    {
        match android_net::android::call::<Value>(&app, "scanForCar", json!({})).await {
            Ok(v) => Ok(v),
            Err(e) => Ok(json!({
                "found": false, "ssid": "", "detail": format!("scan plugin error: {e}"),
            })),
        }
    }
    #[cfg(not(target_os = "android"))]
    {
        let _ = app;
        Ok(json!({ "found": false, "ssid": "", "detail": "Android-only feature." }))
    }
}

#[tauri::command]
async fn car_disconnect(app: AppHandle, state: State<'_, AppState>) -> Result<Value, String> {
    state.note("car_disconnect", "requested");
    // Leave control mode while still bound to the car network,
    // before the relay/plugin teardown below. CONTROL_OFF is the
    // last packet: close the gate right after sending it so a
    // trailing UI drive tick cannot emit after it, then stop the
    // control (heartbeat/receiver) thread.
    if state.control_open.load(Ordering::Relaxed) {
        if let Err(e) = state.send_udp(&CONTROL_OFF) {
            state.note("car_disconnect_control_off_error", &e);
        }
    }
    state.control_open.store(false, Ordering::Relaxed);
    state.stop_control_thread();
    state.relay.stop();
    #[cfg(target_os = "android")]
    {
        let _ = android_net::android::call::<Value>(&app, "disconnectCar", json!({})).await;
    }
    Ok(status_json("Disconnected."))
}

#[tauri::command]
fn car_set_drive(
    state: State<'_, AppState>,
    steer: u8,
    throttle: u8,
    buttons: u8,
) -> Result<String, String> {
    let packet = DrivePacket::new(steer, throttle, buttons);
    let hex = packet.hex();
    if let Err(e) = state.send_udp(&packet.encode()) {
        state.note("car_set_drive_send_error", &e);
    }
    state.note("car_set_drive", &hex);
    Ok(hex)
}

#[tauri::command]
fn car_start_relay(
    app: AppHandle,
    state: State<'_, AppState>,
    host: String,
) -> Result<String, String> {
    // Desktop/bench path: the control thread owns heartbeat + reply
    // handling on the shared socket, exactly as after a Wi-Fi connect.
    *state.car_host.lock().unwrap() = host.clone();
    state.control_open.store(true, Ordering::Relaxed);
    state.start_control_thread(app);
    let url = state.relay.start(&host)?;
    state.note("car_start_relay", &format!("host={host} url={url}"));
    Ok(url)
}

#[tauri::command]
fn car_stop_relay(state: State<'_, AppState>) -> Result<Value, String> {
    state.relay.stop();
    state.note("car_stop_relay", "stopped");
    Ok(json!({ "ok": true }))
}

// Recordings land in the app-specific external Pictures/Movies
// dirs (like stock), visible in file managers; MediaStore gallery
// export is a follow-up.

#[tauri::command]
fn car_take_photo(state: State<'_, AppState>) -> Result<Value, String> {
    let frame = state
        .relay
        .latest_jpeg()
        .ok_or_else(|| "no frame yet (relay not running / no signal)".to_string())?;
    std::fs::create_dir_all(&state.photos_dir)
        .map_err(|e| format!("create photos dir {}: {e}", state.photos_dir.display()))?;
    let millis = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis())
        .unwrap_or(0);
    let path = state.photos_dir.join(format!("JPG_{millis}.jpg"));
    std::fs::write(&path, &frame).map_err(|e| format!("write photo {}: {e}", path.display()))?;
    state.note(
        "car_take_photo",
        &format!("path={} bytes={}", path.display(), frame.len()),
    );
    Ok(json!({ "path": path.display().to_string(), "bytes": frame.len() }))
}

#[tauri::command]
fn car_start_recording(state: State<'_, AppState>) -> Result<Value, String> {
    let path = state.relay.start_recording(state.videos_dir.clone())?;
    state.note("car_start_recording", &format!("path={}", path.display()));
    Ok(json!({ "path": path.display().to_string() }))
}

#[tauri::command]
fn car_stop_recording(state: State<'_, AppState>) -> Result<Value, String> {
    let (path, frames, bytes) = state
        .relay
        .stop_recording()
        .ok_or_else(|| "not recording".to_string())?;
    state.note(
        "car_stop_recording",
        &format!("path={} frames={frames} bytes={bytes}", path.display()),
    );
    Ok(json!({
        "path": path.display().to_string(),
        "frames": frames,
        "bytes": bytes,
    }))
}

/// Tiny localhost HTTP server for recording playback: the WebView
/// media stack can't reliably play base64 data-URL MP4s, so the
/// gallery player streams from here with Range support instead.
/// Serves only plain basenames from the photos/videos dirs.
fn start_recording_server(photos: PathBuf, videos: PathBuf) -> u16 {
    let listener = TcpListener::bind("127.0.0.1:0").expect("recordings server bind");
    let port = listener
        .local_addr()
        .expect("recordings server addr")
        .port();
    std::thread::spawn(move || {
        for stream in listener.incoming().flatten() {
            let photos = photos.clone();
            let videos = videos.clone();
            std::thread::spawn(move || serve_recording_conn(stream, photos, videos));
        }
    });
    port
}

fn parse_range_header(value: &str) -> Option<(u64, u64)> {
    // bytes=start-end or bytes=start- (single range; suffix ranges
    // fall back to a full 200 response).
    let spec = value.strip_prefix("bytes=")?;
    let (start_s, end_s) = spec.split_once('-')?;
    let start: u64 = start_s.trim().parse().ok()?;
    let end: u64 = if end_s.trim().is_empty() {
        u64::MAX
    } else {
        end_s.trim().parse().ok()?
    };
    Some((start, end))
}

fn serve_recording_conn(mut stream: TcpStream, photos: PathBuf, videos: PathBuf) {
    let _ = stream.set_nodelay(true);
    let _ = stream.set_read_timeout(Some(Duration::from_secs(10)));
    let mut reader = match stream.try_clone() {
        Ok(s) => BufReader::new(s),
        Err(_) => return,
    };
    let mut first = String::new();
    if reader.read_line(&mut first).is_err() {
        return;
    }
    let mut range: Option<(u64, u64)> = None;
    loop {
        let mut line = String::new();
        match reader.read_line(&mut line) {
            Ok(0) | Err(_) => break,
            Ok(_) => {
                if line == "\r\n" || line == "\n" {
                    break;
                }
                if let Some((k, v)) = line.split_once(':') {
                    if k.trim().eq_ignore_ascii_case("range") {
                        range = parse_range_header(v.trim());
                    }
                }
            }
        }
    }
    let mut parts = first.split_whitespace();
    let method = parts.next().unwrap_or("");
    let raw_path = parts.next().unwrap_or("").trim_start_matches('/');
    // CORS + Private Network Access headers: the app page (secure
    // tauri.localhost origin) fetching loopback media needs an
    // explicit preflight approval or Chromium blocks the load
    // ("resource is in more-private address space loopback").
    const CORS: &str = "Access-Control-Allow-Origin: *\r\n\
        Access-Control-Allow-Methods: GET, HEAD, OPTIONS\r\n\
        Access-Control-Allow-Headers: Range, Content-Type\r\n\
        Access-Control-Allow-Private-Network: true\r\n\
        Access-Control-Expose-Headers: Content-Length, Content-Range, Accept-Ranges\r\n";
    let respond = |stream: &mut TcpStream, status: &str, headers: &str| {
        let _ = write!(
            stream,
            "HTTP/1.1 {status}\r\n{CORS}{headers}Connection: close\r\n\r\n"
        );
        let _ = stream.flush();
    };
    if method == "OPTIONS" {
        respond(&mut stream, "204 No Content", "Content-Length: 0\r\n");
        return;
    }
    if method != "GET" && method != "HEAD" {
        respond(
            &mut stream,
            "405 Method Not Allowed",
            "Content-Length: 0\r\n",
        );
        return;
    }
    // Plain basenames only (JPG_<millis>.jpg / REC_<millis>.mp4).
    if raw_path.contains('/') || raw_path.contains('\\') || raw_path.contains("..") {
        respond(&mut stream, "404 Not Found", "Content-Length: 0\r\n");
        return;
    }
    let mut found: Option<PathBuf> = None;
    for dir in [&photos, &videos] {
        let candidate = dir.join(raw_path);
        if let (Ok(canon), Ok(dir_canon)) = (
            std::fs::canonicalize(&candidate),
            std::fs::canonicalize(dir),
        ) {
            if canon.parent() == Some(dir_canon.as_path()) && canon.is_file() {
                found = Some(canon);
                break;
            }
        }
    }
    let Some(file) = found else {
        respond(&mut stream, "404 Not Found", "Content-Length: 0\r\n");
        return;
    };
    let ext = file
        .extension()
        .and_then(|e| e.to_str())
        .unwrap_or("")
        .to_ascii_lowercase();
    let mime = match ext.as_str() {
        "jpg" => "image/jpeg",
        "mp4" => "video/mp4",
        "avi" => "video/x-msvideo",
        _ => {
            respond(&mut stream, "404 Not Found", "Content-Length: 0\r\n");
            return;
        }
    };
    let Ok(meta) = file.metadata() else {
        respond(
            &mut stream,
            "500 Internal Server Error",
            "Content-Length: 0\r\n",
        );
        return;
    };
    let size = meta.len();
    let (start, end, status) = match range {
        Some((a, b)) if a < size => (a, b.min(size - 1), "206 Partial Content"),
        Some(_) => {
            respond(
                &mut stream,
                "416 Range Not Satisfiable",
                &format!("Content-Range: bytes */{size}\r\nContent-Length: 0\r\n"),
            );
            return;
        }
        None => (0, size.saturating_sub(1), "200 OK"),
    };
    let length = if size == 0 { 0 } else { end + 1 - start };
    let range_header = if status.starts_with("206") {
        format!("Content-Range: bytes {start}-{end}/{size}\r\n")
    } else {
        String::new()
    };
    let headers = format!(
        "Content-Type: {mime}\r\nContent-Length: {length}\r\nAccept-Ranges: bytes\r\n{range_header}"
    );
    respond(&mut stream, status, &headers);
    if method == "HEAD" || length == 0 {
        return;
    }
    let Ok(mut f) = std::fs::File::open(&file) else {
        return;
    };
    if f.seek(SeekFrom::Start(start)).is_err() {
        return;
    }
    let mut remaining = length;
    let mut buf = [0u8; 65536];
    while remaining > 0 {
        let want = remaining.min(buf.len() as u64) as usize;
        match f.read(&mut buf[..want]) {
            Ok(0) => break,
            Ok(n) => {
                if stream.write_all(&buf[..n]).is_err() {
                    break;
                }
                remaining -= n as u64;
            }
            Err(_) => break,
        }
    }
    let _ = stream.flush();
}

/// Resolve a UI-supplied recording path to a real file directly
/// inside the photos/videos dirs (no traversal out of them).
fn recording_file(state: &AppState, raw_path: &str) -> Result<PathBuf, String> {
    let requested =
        std::fs::canonicalize(raw_path).map_err(|e| format!("recording not found: {e}"))?;
    for dir in [&state.photos_dir, &state.videos_dir] {
        let dir = std::fs::canonicalize(dir).map_err(|e| format!("recordings dir: {e}"))?;
        if requested.parent() == Some(dir.as_path()) {
            return Ok(requested);
        }
    }
    Err("recording is outside the recordings folders".to_string())
}

fn base64_encode(data: &[u8]) -> String {
    const TABLE: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    let mut out = String::with_capacity(data.len().div_ceil(3) * 4);
    for chunk in data.chunks(3) {
        let b = [
            chunk[0],
            *chunk.get(1).unwrap_or(&0),
            *chunk.get(2).unwrap_or(&0),
        ];
        let n = ((b[0] as u32) << 16) | ((b[1] as u32) << 8) | b[2] as u32;
        out.push(TABLE[(n >> 18) as usize & 63] as char);
        out.push(TABLE[(n >> 12) as usize & 63] as char);
        out.push(if chunk.len() > 1 {
            TABLE[(n >> 6) as usize & 63] as char
        } else {
            '='
        });
        out.push(if chunk.len() > 2 {
            TABLE[n as usize & 63] as char
        } else {
            '='
        });
    }
    out
}

#[tauri::command]
fn car_list_recordings(state: State<'_, AppState>) -> Result<Value, String> {
    let mut items: Vec<(i64, Value)> = Vec::new();
    for (dir, kind) in [(&state.photos_dir, "photo"), (&state.videos_dir, "video")] {
        let _ = std::fs::create_dir_all(dir);
        let Ok(entries) = std::fs::read_dir(dir) else {
            continue;
        };
        for entry in entries.flatten() {
            let path = entry.path();
            let ext = path
                .extension()
                .and_then(|e| e.to_str())
                .unwrap_or("")
                .to_ascii_lowercase();
            if (kind == "photo" && ext != "jpg")
                || (kind == "video" && ext != "avi" && ext != "mp4")
            {
                continue;
            }
            let Ok(meta) = entry.metadata() else {
                continue;
            };
            if !meta.is_file() {
                continue;
            }
            let modified_ms = meta
                .modified()
                .ok()
                .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
                .map(|d| d.as_millis() as i64)
                .unwrap_or(0);
            items.push((
                modified_ms,
                json!({
                    "path": path.display().to_string(),
                    "name": path.file_name().and_then(|n| n.to_str()).unwrap_or_default(),
                    "kind": kind,
                    "bytes": meta.len(),
                    "modifiedMs": modified_ms,
                }),
            ));
        }
    }
    // When an MP4 sibling exists for an AVI, list only the MP4.
    let mp4_stems: std::collections::HashSet<String> = items
        .iter()
        .filter(|(_, v)| {
            v["name"]
                .as_str()
                .is_some_and(|n| n.to_ascii_lowercase().ends_with(".mp4"))
        })
        .map(|(_, v)| {
            v["name"]
                .as_str()
                .unwrap_or_default()
                .to_ascii_lowercase()
                .trim_end_matches(".mp4")
                .to_string()
        })
        .collect();
    items.retain(|(_, v)| {
        let n = v["name"].as_str().unwrap_or_default().to_ascii_lowercase();
        !(n.ends_with(".avi") && mp4_stems.contains(n.trim_end_matches(".avi")))
    });
    items.sort_by(|a, b| b.0.cmp(&a.0));
    Ok(Value::Array(items.into_iter().map(|(_, v)| v).collect()))
}

#[tauri::command]
fn car_read_recording_data(state: State<'_, AppState>, path: String) -> Result<Value, String> {
    let file = recording_file(&state, &path)?;
    let ext = file
        .extension()
        .and_then(|e| e.to_str())
        .unwrap_or("")
        .to_ascii_lowercase();
    let mime = match ext.as_str() {
        "jpg" => "image/jpeg",
        "mp4" => "video/mp4",
        _ => return Err("only photos and MP4 videos can be previewed".to_string()),
    };
    let bytes = std::fs::read(&file).map_err(|e| format!("read recording: {e}"))?;
    Ok(json!({
        "dataUrl": format!("data:{mime};base64,{}", base64_encode(&bytes)),
        "bytes": bytes.len(),
    }))
}

/// Resolve a recording to its MP4: AVI inputs are transcoded once
/// (cached as a sibling .mp4) via the Android MediaCodec transcoder;
/// MP4 inputs pass through. Android-only conversion.
async fn ensure_mp4_file(
    app: &AppHandle,
    state: &AppState,
    file: &PathBuf,
) -> Result<PathBuf, String> {
    let ext = file
        .extension()
        .and_then(|e| e.to_str())
        .unwrap_or("")
        .to_ascii_lowercase();
    if ext == "mp4" {
        return Ok(file.clone());
    }
    if ext != "avi" {
        return Err("only AVI/MP4 recordings can be shared as video".to_string());
    }
    let mp4 = file.with_extension("mp4");
    if mp4.exists() {
        return Ok(mp4);
    }
    state.note(
        "car_convert_mp4",
        &format!("avi={} mp4={}", file.display(), mp4.display()),
    );
    // Single-flight: claim this MP4 path, or wait for whoever claimed it.
    let deadline = Instant::now() + Duration::from_secs(180);
    loop {
        if mp4.exists() {
            return Ok(mp4);
        }
        let claimed = {
            let mut set = state.mp4_inflight.lock().unwrap();
            set.insert(mp4.clone())
        };
        if claimed {
            break;
        }
        if Instant::now() >= deadline {
            return Err(format!(
                "MP4 conversion timed out waiting for the in-flight conversion of {}",
                mp4.display()
            ));
        }
        tokio::time::sleep(Duration::from_millis(250)).await;
    }
    let result: Result<PathBuf, String> = {
        #[cfg(target_os = "android")]
        {
            match android_net::android::call::<Value>(
                app,
                "convertAviToMp4",
                json!({
                    "aviPath": file.display().to_string(),
                    "mp4Path": mp4.display().to_string(),
                }),
            )
            .await
            {
                Ok(_) if mp4.exists() => Ok(mp4.clone()),
                Ok(_) => Err("MP4 conversion produced no file".to_string()),
                Err(e) => Err(format!("MP4 conversion failed: {e}")),
            }
        }
        #[cfg(not(target_os = "android"))]
        {
            let _ = &mp4;
            Err("MP4 conversion is Android-only.".to_string())
        }
    };
    if let Ok(mut set) = state.mp4_inflight.lock() {
        set.remove(&mp4);
    }
    result
}

#[tauri::command]
async fn car_ensure_mp4(
    app: AppHandle,
    state: State<'_, AppState>,
    path: String,
) -> Result<Value, String> {
    let file = recording_file(&state, &path)?;
    let mp4 = ensure_mp4_file(&app, &state, &file).await?;
    let name = mp4.file_name().and_then(|n| n.to_str()).unwrap_or_default();
    Ok(json!({
        "path": mp4.display().to_string(),
        "url": format!("http://127.0.0.1:{}/{name}", state.file_port),
    }))
}

#[tauri::command]
async fn car_video_thumbnail(
    app: AppHandle,
    state: State<'_, AppState>,
    path: String,
) -> Result<Value, String> {
    let file = recording_file(&state, &path)?;
    let mp4 = ensure_mp4_file(&app, &state, &file).await?;
    let thumb = mp4.with_extension("thumb.jpg");
    if thumb.exists() {
        return Ok(json!({ "path": thumb.display().to_string() }));
    }
    state.note(
        "car_video_thumbnail",
        &format!("mp4={} thumb={}", mp4.display(), thumb.display()),
    );
    #[cfg(target_os = "android")]
    {
        android_net::android::call::<Value>(
            &app,
            "getVideoThumbnail",
            json!({
                "path": mp4.display().to_string(),
                "thumbPath": thumb.display().to_string(),
            }),
        )
        .await
        .map_err(|e| format!("thumbnail failed: {e}"))?;
        if thumb.exists() {
            return Ok(json!({ "path": thumb.display().to_string() }));
        }
        return Err("thumbnail extraction produced no file".to_string());
    }
    #[cfg(not(target_os = "android"))]
    {
        Err("Video thumbnails are Android-only.".to_string())
    }
}

#[tauri::command]
fn car_delete_recording(state: State<'_, AppState>, path: String) -> Result<Value, String> {
    let file = recording_file(&state, &path)?;
    let ext = file
        .extension()
        .and_then(|e| e.to_str())
        .unwrap_or("")
        .to_ascii_lowercase();
    // Delete the file plus its conversion siblings (AVI <-> MP4 pair
    // and the extracted thumbnail), all inside the recordings dirs.
    let mut candidates = vec![file.clone(), file.with_extension("thumb.jpg")];
    if ext == "avi" {
        candidates.push(file.with_extension("mp4"));
    } else if ext == "mp4" {
        candidates.push(file.with_extension("avi"));
    }
    let mut removed = 0u32;
    for cand in candidates {
        if cand.exists() && recording_file(&state, &cand.to_string_lossy()).is_ok() {
            if std::fs::remove_file(&cand).is_ok() {
                removed += 1;
            }
        }
    }
    state.note(
        "car_delete_recording",
        &format!("path={} removed={removed}", file.display()),
    );
    Ok(json!({ "path": file.display().to_string(), "removed": removed }))
}

#[tauri::command]
async fn car_share_recording(
    app: AppHandle,
    state: State<'_, AppState>,
    path: String,
    kind: String,
) -> Result<Value, String> {
    let file = recording_file(&state, &path)?;
    state.note(
        "car_share_recording",
        &format!("path={} kind={kind}", file.display()),
    );
    #[cfg(target_os = "android")]
    {
        // Videos are shared as MP4 (WhatsApp et al. reject AVI):
        // transcode once (cached sibling .mp4), then share that.
        let share_file = if kind == "photo" {
            file.clone()
        } else {
            ensure_mp4_file(&app, &state, &file).await?
        };
        let mime = if kind == "photo" {
            "image/jpeg"
        } else {
            "video/mp4"
        };
        return match android_net::android::call::<Value>(
            &app,
            "shareFile",
            json!({ "path": share_file.display().to_string(), "mime": mime }),
        )
        .await
        {
            Ok(mut v) => {
                v["path"] = json!(share_file.display().to_string());
                Ok(v)
            }
            Err(e) => Err(format!("share failed: {e}")),
        };
    }
    #[cfg(not(target_os = "android"))]
    {
        Err("Sharing is Android-only (desktop has no share sheet).".to_string())
    }
}

/// Cap a plugin detail string before it goes into the rolling diagnostics
/// log (the UI still receives the full text via the command result).
fn short_detail(s: &str) -> String {
    s.chars().take(300).collect()
}

#[tauri::command]
async fn adb_status(app: AppHandle, state: State<'_, AppState>) -> Result<Value, String> {
    #[cfg(target_os = "android")]
    {
        match android_net::android::call_with_timeout::<Value>(&app, "adbStatus", json!({}), 20)
            .await
        {
            Ok(v) => Ok(v),
            Err(e) => {
                // Status is polled on every Diagnostics open; only failures
                // go to the rolling log, successes would drown out the trace.
                state.note("adb_status_error", &short_detail(&e));
                Ok(json!({
                    "pairedKeys": false, "secureSettingsGranted": false,
                    "wirelessDebuggingOn": false, "detail": format!("plugin error: {e}"),
                }))
            }
        }
    }
    #[cfg(not(target_os = "android"))]
    {
        let _ = (app, state);
        Ok(json!({
            "pairedKeys": false, "secureSettingsGranted": false,
            "wirelessDebuggingOn": false, "detail": "Android-only feature.",
        }))
    }
}

#[tauri::command]
async fn adb_discover_pairing_port(
    app: AppHandle,
    state: State<'_, AppState>,
) -> Result<Value, String> {
    #[cfg(target_os = "android")]
    {
        match android_net::android::call_with_timeout::<Value>(
            &app,
            "discoverPairingPort",
            json!({}),
            120,
        )
        .await
        {
            Ok(v) => {
                let port = v.get("port").and_then(|p| p.as_i64()).unwrap_or(-1);
                let detail = v.get("detail").and_then(|d| d.as_str()).unwrap_or("");
                state.note(
                    "adb_discover_pairing_port",
                    &format!("port={port} {}", short_detail(detail)),
                );
                Ok(v)
            }
            Err(e) => {
                state.note("adb_discover_pairing_port_error", &short_detail(&e));
                Ok(json!({ "port": -1, "detail": format!("plugin error: {e}") }))
            }
        }
    }
    #[cfg(not(target_os = "android"))]
    {
        let _ = (app, state);
        Ok(json!({ "port": -1, "detail": "Android-only feature." }))
    }
}

#[tauri::command]
async fn adb_pair(
    app: AppHandle,
    state: State<'_, AppState>,
    port: u16,
    code: String,
) -> Result<Value, String> {
    state.note("adb_pair", &format!("port={port}"));
    #[cfg(target_os = "android")]
    {
        match android_net::android::call_with_timeout::<Value>(
            &app,
            "pairAdb",
            json!({ "port": port, "code": code }),
            90,
        )
        .await
        {
            Ok(v) => {
                // The code itself is never logged; outcome + detail only.
                let paired = v.get("paired").and_then(|p| p.as_bool()).unwrap_or(false);
                let granted = v.get("granted").and_then(|g| g.as_bool()).unwrap_or(false);
                let detail = v.get("detail").and_then(|d| d.as_str()).unwrap_or("");
                state.note(
                    "adb_pair_result",
                    &format!("paired={paired} granted={granted} {}", short_detail(detail)),
                );
                Ok(v)
            }
            Err(e) => {
                state.note(
                    "adb_pair_result",
                    &format!("plugin error: {}", short_detail(&e)),
                );
                Ok(json!({
                    "paired": false, "granted": false, "detail": format!("plugin error: {e}"),
                }))
            }
        }
    }
    #[cfg(not(target_os = "android"))]
    {
        let _ = (app, port, code);
        Ok(json!({
            "paired": false, "granted": false, "detail": "Android-only feature.",
        }))
    }
}

#[tauri::command]
async fn adb_enable_dual_now(app: AppHandle, state: State<'_, AppState>) -> Result<Value, String> {
    state.note("adb_enable_dual_now", "requested");
    #[cfg(target_os = "android")]
    {
        // The routine legitimately waits on Wi-Fi/adbd for a while (bounded
        // in Kotlin); 300s caps a truly stuck native call.
        match android_net::android::call_with_timeout::<Value>(
            &app,
            "enableDualWifiNow",
            json!({}),
            300,
        )
        .await
        {
            Ok(v) => {
                let applied = v
                    .get("overlayApplied")
                    .and_then(|a| a.as_bool())
                    .unwrap_or(false);
                let detail = v.get("detail").and_then(|d| d.as_str()).unwrap_or("");
                state.note(
                    "adb_enable_dual_now_result",
                    &format!("overlayApplied={applied} {}", short_detail(detail)),
                );
                Ok(v)
            }
            Err(e) => {
                state.note(
                    "adb_enable_dual_now_result",
                    &format!("plugin error: {}", short_detail(&e)),
                );
                Ok(json!({
                    "overlayApplied": false, "paired": false,
                    "secureSettingsGranted": false, "detail": format!("plugin error: {e}"),
                }))
            }
        }
    }
    #[cfg(not(target_os = "android"))]
    {
        let _ = app;
        Ok(json!({
            "overlayApplied": false, "paired": false,
            "secureSettingsGranted": false, "detail": "Android-only feature.",
        }))
    }
}

#[tauri::command]
async fn open_wireless_debugging_settings(app: AppHandle) -> Result<Value, String> {
    #[cfg(target_os = "android")]
    {
        match android_net::android::call::<Value>(&app, "openWirelessDebuggingSettings", json!({}))
            .await
        {
            Ok(v) => Ok(v),
            Err(e) => Err(format!("plugin error: {e}")),
        }
    }
    #[cfg(not(target_os = "android"))]
    {
        let _ = app;
        Err("Android-only feature.".to_string())
    }
}

#[tauri::command]
async fn open_notification_settings(app: AppHandle) -> Result<Value, String> {
    #[cfg(target_os = "android")]
    {
        match android_net::android::call::<Value>(&app, "openNotificationSettings", json!({})).await
        {
            Ok(v) => Ok(v),
            Err(e) => Err(format!("plugin error: {e}")),
        }
    }
    #[cfg(not(target_os = "android"))]
    {
        let _ = app;
        Err("Android-only feature.".to_string())
    }
}

#[tauri::command]
fn dual_wifi_guidance() -> Value {
    json!({
        "command": "adb shell cmd wifi force-overlay-config-value bool config_wifiMultiStaLocalOnlyConcurrencyEnabled enabled true",
        "detail": "On devices where dual Wi-Fi is overlay-disabled \
                   (verified on POCO X8 Pro/HyperOS) the runtime overlay \
                   must be flipped once after each reboot via adb shell \
                   (AOSP-based builds that expose it; the command above); \
                   the car then lands on a secondary wlan1 while home Wi-Fi \
                   stays default on wlan0. In-app automation: pair once via \
                   libadb-android (Diagnostics), self-grant WRITE_SECURE_SETTINGS, \
                   then Enable dual Wi-Fi runs automatically after reboot \
                   (see docs/ANDROID_PLATFORM.md).",
    })
}

#[tauri::command]
fn diagnostics_text(state: State<'_, AppState>) -> String {
    let text = match state.log.lock() {
        Ok(log) => log.read_all(),
        Err(_) => String::new(),
    };
    if text.trim().is_empty() {
        "(no diagnostics recorded yet)".to_string()
    } else {
        text
    }
}

/// Export the rolling diagnostics log to a cache text file and open the
/// Android share sheet for it (`text/plain`), so a bug report carries the
/// log without copy-paste. Cache dir is covered by the FileProvider
/// `cache-path`. The log never contains secrets (see RollingLog rules);
/// the pairing code in particular is never logged.
#[tauri::command]
async fn diagnostics_share(app: AppHandle, state: State<'_, AppState>) -> Result<Value, String> {
    state.note("diagnostics_share", "requested");
    let body = match state.log.lock() {
        Ok(log) => log.read_all(),
        Err(_) => String::new(),
    };
    let body = if body.trim().is_empty() {
        "(no diagnostics recorded yet)\n".to_string()
    } else {
        body
    };
    let exported = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0);
    let text = format!(
        "KF32 FPV diagnostics (app v{}, exported_unix={})\n---\n{}",
        env!("CARGO_PKG_VERSION"),
        exported,
        body
    );
    let dir = app
        .path()
        .cache_dir()
        .unwrap_or_else(|_| std::env::temp_dir());
    std::fs::create_dir_all(&dir).map_err(|e| format!("diagnostics share dir: {e}"))?;
    let file = dir.join("kf32-diagnostics.txt");
    std::fs::write(&file, &text).map_err(|e| format!("diagnostics share write: {e}"))?;
    #[cfg(target_os = "android")]
    {
        return match android_net::android::call::<Value>(
            &app,
            "shareFile",
            json!({ "path": file.display().to_string(), "mime": "text/plain" }),
        )
        .await
        {
            Ok(mut v) => {
                v["path"] = json!(file.display().to_string());
                Ok(v)
            }
            Err(e) => Err(format!("diagnostics share failed: {e}")),
        };
    }
    #[cfg(not(target_os = "android"))]
    {
        let _ = &file;
        Err(
            "Sharing is Android-only (no share sheet on desktop). Use Copy log instead."
                .to_string(),
        )
    }
}

#[tauri::command]
fn diagnostics_append(
    state: State<'_, AppState>,
    event: String,
    message: String,
) -> Result<Value, String> {
    state.note(&event, &message);
    Ok(json!({ "ok": true }))
}

#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    let builder = tauri::Builder::default();
    #[cfg(target_os = "android")]
    let builder = builder.plugin(android_net::android::plugin());
    builder
        .setup(|app| {
            let log_path = app
                .path()
                .app_log_dir()
                .map(|d| d.join("kf32-diagnostics.log"))
                .unwrap_or_else(|_| std::env::temp_dir().join("kf32-diagnostics.log"));
            // External app-specific Pictures/Movies (like stock):
            // visible under Android/data/<pkg>/files/ in file managers.
            let photos_dir = app
                .path()
                .picture_dir()
                .unwrap_or_else(|_| std::env::temp_dir().join("kf32-recordings/Pictures"));
            let videos_dir = app
                .path()
                .video_dir()
                .unwrap_or_else(|_| std::env::temp_dir().join("kf32-recordings/Movies"));
            let file_port = start_recording_server(photos_dir.clone(), videos_dir.clone());
            let state = AppState {
                log: Arc::new(Mutex::new(RollingLog::new(log_path))),
                relay: relay::RelayManager::new(),
                photos_dir,
                videos_dir,
                file_port,
                drive_sock: Mutex::new(None),
                car_host: Mutex::new(kf32_core::protocol::CAR_IP.to_string()),
                control_open: AtomicBool::new(false),
                sock_stop: Arc::new(AtomicBool::new(false)),
                sock_thread: Mutex::new(None),
                mp4_inflight: Mutex::new(std::collections::HashSet::new()),
            };
            state.note("app_start", "KF32 FPV shell started");
            app.manage(state);
            Ok(())
        })
        .invoke_handler(tauri::generate_handler![
            car_status,
            car_connect,
            car_scan_for_car,
            car_disconnect,
            car_set_drive,
            car_start_relay,
            car_stop_relay,
            car_take_photo,
            car_start_recording,
            car_stop_recording,
            car_list_recordings,
            car_read_recording_data,
            car_share_recording,
            car_ensure_mp4,
            car_video_thumbnail,
            car_delete_recording,
            adb_status,
            adb_discover_pairing_port,
            adb_pair,
            adb_enable_dual_now,
            open_wireless_debugging_settings,
            open_notification_settings,
            dual_wifi_guidance,
            diagnostics_text,
            diagnostics_share,
            diagnostics_append,
        ])
        .run(tauri::generate_context!())
        .expect("error while running KF32 FPV");
}

#[cfg(test)]
mod tests {
    use super::base64_encode;

    #[test]
    fn base64_vectors() {
        assert_eq!(base64_encode(b""), "");
        assert_eq!(base64_encode(b"f"), "Zg==");
        assert_eq!(base64_encode(b"fo"), "Zm8=");
        assert_eq!(base64_encode(b"foo"), "Zm9v");
        assert_eq!(base64_encode(b"foobar"), "Zm9vYmFy");
        assert_eq!(base64_encode(&[0xFF, 0xD8, 0xFF]), "/9j/");
    }
}
