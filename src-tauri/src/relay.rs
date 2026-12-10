//! RTSP → localhost MJPEG relay.
//!
//! The WebView cannot play RTSP, so this thread pair pulls the car's
//! MJPEG-over-RTP stream and re-serves it as `multipart/x-mixed-replace`
//! on `http://127.0.0.1:<ephemeral>/stream`, which an `<img>` can show.
//!
//! Transport: UDP first, then TCP-interleaved (the reference
//! player's order), cycling until one delivers frames; a transport
//! that produces no complete frame within a few seconds of PLAY is
//! abandoned for the next. The :7099 heartbeat is owned by lib.rs's
//! control-socket thread, not by the relay.
//!
//! Socket routing to the car is the Android plugin's job: on Android the
//! process is bound to the car network while connected, so these plain
//! sockets reach `192.168.1.1` either way.

use std::collections::HashMap;
use std::fs::File;
use std::io::{BufRead, BufReader, Read, Write};
use std::net::{SocketAddr, TcpListener, TcpStream, ToSocketAddrs, UdpSocket};
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::mpsc::{sync_channel, Receiver, SyncSender};
use std::sync::{Arc, Condvar, Mutex};
use std::thread::JoinHandle;
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use kf32_core::avi::{jpeg_dimensions, AviWriter};
use kf32_core::protocol::{parse_sdp, rtsp_url, CompletedFrame, MjpegDepacketizer, RTSP_PORT};

/// Wire-shape evidence: frames without SOI are scan-only streams
/// whose JPEG header the depacketizer reconstructed (RFC 2435).
/// Logged per such frame via stderr (throttled by frame rate in
/// practice only by log volume — kept for bench diagnosis).
fn log_frame_shape(done: &CompletedFrame) {
    if !done.had_soi {
        static ONCE: std::sync::Once = std::sync::Once::new();
        ONCE.call_once(|| {
            eprintln!(
                "[kf32-relay] scan-only frame, header reconstructed (first len {})",
                done.jpeg.len()
            );
        });
    }
}

// ---------------------------------------------------------------- frames

#[derive(Default)]
struct FrameInner {
    seq: u64,
    latest: Option<Arc<Vec<u8>>>,
}

pub struct FrameHub {
    inner: Mutex<FrameInner>,
    cv: Condvar,
    /// Optional recorder subscription. Kept in its own mutex so
    /// `publish` can clone the sender *before* taking the frame lock
    /// and never holds the frame mutex across a (try_)send.
    recorder: Mutex<Option<SyncSender<Vec<u8>>>>,
    // Diagnostics surfaced to the UI (see info_string).
    frames: std::sync::atomic::AtomicU64,
    transport: Mutex<String>,
    last_error: Mutex<String>,
    first_wire: Mutex<String>,
}

impl FrameHub {
    fn new() -> Self {
        Self {
            inner: Mutex::new(FrameInner::default()),
            cv: Condvar::new(),
            recorder: Mutex::new(None),
            frames: std::sync::atomic::AtomicU64::new(0),
            transport: Mutex::new(String::new()),
            last_error: Mutex::new(String::new()),
            first_wire: Mutex::new(String::new()),
        }
    }

    fn publish(&self, frame: Vec<u8>) {
        self.frames
            .fetch_add(1, std::sync::atomic::Ordering::Relaxed);
        // (SOI-shape diagnostics live at the depacketizer call sites via
        //  `log_frame_shape`, since finish_frame wraps a missing SOI.)
        // Tap for the recorder before taking the frame mutex; frames
        // are dropped (not back-pressured) when the channel is full.
        let recorder = self.recorder.lock().unwrap().clone();
        if let Some(tx) = &recorder {
            let _ = tx.try_send(frame.clone());
        }
        let mut g = self.inner.lock().unwrap();
        g.seq += 1;
        g.latest = Some(Arc::new(frame));
        self.cv.notify_all();
    }

    /// Register (or clear, with `None`) the recorder subscription.
    /// The manager uses a bounded `sync_channel(8)` sender.
    fn set_recorder(&self, sender: Option<SyncSender<Vec<u8>>>) {
        *self.recorder.lock().unwrap() = sender;
    }

    /// Latest complete JPEG frame, if any has been published.
    pub fn latest_frame(&self) -> Option<Arc<Vec<u8>>> {
        self.inner.lock().unwrap().latest.clone()
    }

    /// Latest complete JPEG frame as an owned copy (photo capture).
    pub fn latest_jpeg(&self) -> Option<Vec<u8>> {
        self.latest_frame().map(|f| (*f).clone())
    }

    fn record_transport(&self, transport: &str) {
        if let Ok(mut g) = self.transport.lock() {
            *g = transport.to_string();
        }
        if let Ok(mut g) = self.last_error.lock() {
            g.clear();
        }
    }

    fn record_error(&self, error: &str) {
        if let Ok(mut g) = self.last_error.lock() {
            *g = error.to_string();
        }
    }

    fn record_wire(&self, wire: &str) {
        if let Ok(mut g) = self.first_wire.lock() {
            if g.is_empty() {
                *g = wire.to_string();
            }
        }
    }

    /// One-line relay diagnostics for the UI detail line.
    pub fn info_string(&self) -> String {
        let transport = self.transport.lock().map(|g| g.clone()).unwrap_or_default();
        let wire = self
            .first_wire
            .lock()
            .map(|g| g.clone())
            .unwrap_or_default();
        let error = self
            .last_error
            .lock()
            .map(|g| g.clone())
            .unwrap_or_default();
        let frames = self.frames.load(std::sync::atomic::Ordering::Relaxed);
        let mut s = format!(
            "relay {} · {frames} frames · RTP [{}]",
            if transport.is_empty() {
                "starting"
            } else {
                &transport
            },
            if wire.is_empty() {
                "no packets yet"
            } else {
                &wire
            }
        );
        if !error.is_empty() {
            s.push_str(&format!(" · last: {error}"));
        }
        s
    }

    fn wait_next(&self, last: u64, stop: &AtomicBool) -> Option<(u64, Arc<Vec<u8>>)> {
        let mut g = self.inner.lock().unwrap();
        loop {
            if stop.load(Ordering::Relaxed) {
                return None;
            }
            if g.seq > last {
                return g.latest.clone().map(|f| (g.seq, f));
            }
            let (guard, _timeout) = self.cv.wait_timeout(g, Duration::from_millis(200)).unwrap();
            g = guard;
        }
    }
}

// ---------------------------------------------------------------- manager

struct RelayHandle {
    url: String,
    stop: Arc<AtomicBool>,
    hub: Arc<FrameHub>,
    serve: Option<JoinHandle<()>>,
    producer: Option<JoinHandle<()>>,
}

/// Frames/bytes counted by the recorder thread (bytes = JPEG payload
/// bytes written; AVI container overhead is not included).
#[derive(Debug, Default)]
struct RecStats {
    frames: u64,
    bytes: u64,
}

struct RecordingHandle {
    path: PathBuf,
    sender: Option<SyncSender<Vec<u8>>>,
    thread: Option<JoinHandle<()>>,
    stats: Arc<Mutex<RecStats>>,
}

pub struct RelayManager {
    handle: Mutex<Option<RelayHandle>>,
    recording: Mutex<Option<RecordingHandle>>,
}

impl RelayManager {
    pub fn new() -> Self {
        Self {
            handle: Mutex::new(None),
            recording: Mutex::new(None),
        }
    }

    fn hub(&self) -> Option<Arc<FrameHub>> {
        self.handle
            .lock()
            .unwrap()
            .as_ref()
            .map(|h| Arc::clone(&h.hub))
    }

    pub fn start(&self, host: &str) -> Result<String, String> {
        self.stop();
        let listener =
            TcpListener::bind("127.0.0.1:0").map_err(|e| format!("relay bind failed: {e}"))?;
        listener
            .set_nonblocking(true)
            .map_err(|e| format!("relay nonblocking failed: {e}"))?;
        let port = listener
            .local_addr()
            .map_err(|e| format!("relay local_addr failed: {e}"))?
            .port();
        let url = format!("http://127.0.0.1:{port}/stream");
        let stop = Arc::new(AtomicBool::new(false));
        let hub = Arc::new(FrameHub::new());

        let producer_stop = Arc::clone(&stop);
        let producer_hub = Arc::clone(&hub);
        let producer_host = host.to_string();
        let producer = std::thread::spawn(move || {
            producer_loop(&producer_host, producer_hub, producer_stop);
        });

        let serve_stop = Arc::clone(&stop);
        let serve_hub = Arc::clone(&hub);
        let serve = std::thread::spawn(move || serve_loop(listener, serve_hub, serve_stop));

        let mut slot = self.handle.lock().unwrap();
        *slot = Some(RelayHandle {
            url: url.clone(),
            stop,
            hub: Arc::clone(&hub),
            serve: Some(serve),
            producer: Some(producer),
        });
        Ok(url)
    }

    pub fn stop(&self) {
        // Finalize any in-progress recording against the current hub
        // before tearing the relay (and its FrameHub) down.
        let _ = self.stop_recording();
        let mut slot = self.handle.lock().unwrap();
        if let Some(mut h) = slot.take() {
            h.stop.store(true, Ordering::Relaxed);
            if let Some(j) = h.serve.take() {
                let _ = j.join();
            }
            if let Some(j) = h.producer.take() {
                let _ = j.join();
            }
        }
    }

    pub fn info_string(&self) -> String {
        self.hub()
            .map(|h| h.info_string())
            .unwrap_or_else(|| "relay stopped".to_string())
    }

    pub fn current_url(&self) -> Option<String> {
        self.handle.lock().unwrap().as_ref().map(|h| h.url.clone())
    }

    /// Latest complete JPEG frame from the relay hub (photo capture).
    pub fn latest_jpeg(&self) -> Option<Vec<u8>> {
        self.hub()?.latest_jpeg()
    }

    #[allow(dead_code)] // part of the manager's recording-state API
    pub fn is_recording(&self) -> bool {
        self.recording.lock().unwrap().is_some()
    }

    /// Start recording relay JPEG frames as an MJPEG AVI file in
    /// `dir`. Spawns the recorder thread, which owns the receiver
    /// and the `AviWriter<File>`; dimensions come from the first
    /// frame that parses (default 640x480), nominal rate 20 fps.
    /// Returns the recording file path.
    pub fn start_recording(&self, dir: PathBuf) -> Result<PathBuf, String> {
        let mut slot = self.recording.lock().unwrap();
        if slot.is_some() {
            return Err("already recording".to_string());
        }
        let hub = self
            .hub()
            .ok_or_else(|| "relay not running (start the relay / connect first)".to_string())?;
        std::fs::create_dir_all(&dir)
            .map_err(|e| format!("create recordings dir {}: {e}", dir.display()))?;
        let path = dir.join(format!("REC_{}.avi", unix_millis()));
        let file =
            File::create(&path).map_err(|e| format!("create recording {}: {e}", path.display()))?;
        let (tx, rx) = sync_channel::<Vec<u8>>(8);
        let stats = Arc::new(Mutex::new(RecStats::default()));
        let thread_stats = Arc::clone(&stats);
        let thread = std::thread::spawn(move || recorder_loop(rx, file, thread_stats));
        hub.set_recorder(Some(tx.clone()));
        *slot = Some(RecordingHandle {
            path: path.clone(),
            sender: Some(tx),
            thread: Some(thread),
            stats,
        });
        Ok(path)
    }

    /// Stop recording: unsubscribe from the hub, drop the sender so
    /// the recorder thread sees the channel close, join it (the
    /// thread finishes/patches the AVI inside), and return the path
    /// plus counted frames/bytes. `None` when not recording.
    pub fn stop_recording(&self) -> Option<(PathBuf, u64, u64)> {
        let mut rec = {
            let mut slot = self.recording.lock().unwrap();
            slot.take()?
        };
        if let Some(hub) = self.hub() {
            hub.set_recorder(None);
        }
        rec.sender.take(); // drop our sender; hub clone already cleared
        if let Some(t) = rec.thread.take() {
            let _ = t.join();
        }
        let (frames, bytes) = {
            let s = rec.stats.lock().unwrap();
            (s.frames, s.bytes)
        };
        Some((rec.path, frames, bytes))
    }
}

fn unix_millis() -> u128 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis())
        .unwrap_or(0)
}

/// Write one frame and count it; returns false on write error.
fn counted_write(writer: &mut AviWriter<File>, frame: &[u8], stats: &Arc<Mutex<RecStats>>) -> bool {
    match writer.write_frame(frame) {
        Ok(_) => {
            let mut s = stats.lock().unwrap();
            s.frames += 1;
            s.bytes += frame.len() as u64;
            true
        }
        Err(e) => {
            eprintln!("[kf32-relay] recording write failed: {e}");
            false
        }
    }
}

/// Recorder thread: buffers the first frame(s) until dimensions are
/// known (parsed via `jpeg_dimensions`, or the 640x480 default once
/// enough frames arrived without a parseable SOF / at channel close),
/// then streams frames into the AVI writer until every sender drops.
fn recorder_loop(rx: Receiver<Vec<u8>>, file: File, stats: Arc<Mutex<RecStats>>) {
    let mut file = Some(file);
    let mut writer: Option<AviWriter<File>> = None;
    let mut pending: Vec<Vec<u8>> = Vec::new();

    while let Ok(frame) = rx.recv() {
        if writer.is_none() {
            pending.push(frame);
            let dims = pending.iter().find_map(|f| jpeg_dimensions(f));
            let dims = match dims {
                Some(d) => Some(d),
                // No parseable SOF yet: keep buffering a few frames in
                // case a later one carries it, then fall back to the
                // default size (also applied at channel close below).
                None if pending.len() < 8 => continue,
                None => Some((640, 480)),
            };
            let (w, h) = dims.unwrap();
            let f = file.take().expect("file held until writer creation");
            match AviWriter::new(f, w as u32, h as u32, 20, 1) {
                Ok(mut wtr) => {
                    let mut ok = true;
                    for pf in pending.drain(..) {
                        if !counted_write(&mut wtr, &pf, &stats) {
                            ok = false;
                            break;
                        }
                    }
                    writer = Some(wtr);
                    if !ok {
                        break;
                    }
                }
                Err(e) => {
                    eprintln!("[kf32-relay] recording header write failed: {e}");
                    break;
                }
            }
        } else {
            let wtr = writer.as_mut().unwrap();
            if !counted_write(wtr, &frame, &stats) {
                break;
            }
        }
    }

    // Channel closed (stop_recording / relay stop) or a write failed.
    if writer.is_none() {
        if let Some(f) = file.take() {
            // No frame ever parsed (or none arrived): still produce a
            // valid AVI, flushing any buffered frames at default size.
            let (w, h) = pending
                .iter()
                .find_map(|f| jpeg_dimensions(f))
                .unwrap_or((640, 480));
            match AviWriter::new(f, w as u32, h as u32, 20, 1) {
                Ok(mut wtr) => {
                    for pf in pending.drain(..) {
                        if !counted_write(&mut wtr, &pf, &stats) {
                            break;
                        }
                    }
                    writer = Some(wtr);
                }
                Err(e) => eprintln!("[kf32-relay] recording header write failed: {e}"),
            }
        }
    }
    if let Some(wtr) = writer {
        if let Err(e) = wtr.finish() {
            eprintln!("[kf32-relay] recording finish failed: {e}");
        }
    }
}

// ---------------------------------------------------------------- producer

/// How long a transport gets after PLAY to deliver its first
/// complete frame before the session is abandoned and the next
/// transport is tried. (Some module firmware accepts a SETUP it
/// never streams on; without this the relay would sit blank.)
const FIRST_FRAME_TIMEOUT: Duration = Duration::from_secs(4);

fn producer_loop(host: &str, hub: Arc<FrameHub>, stop: Arc<AtomicBool>) {
    // Mirror the reference player's order: UDP first, then TCP.
    // A session that ends or times out falls through to the next
    // transport, then the cycle repeats while the relay runs.
    while !stop.load(Ordering::Relaxed) {
        for transport in ["udp", "tcp"] {
            if stop.load(Ordering::Relaxed) {
                return;
            }
            match run_session(host, &hub, &stop, transport) {
                Ok(()) => {
                    hub.record_error("session ended");
                    eprintln!("[kf32-relay] {transport} session ended");
                }
                Err(e) => {
                    hub.record_error(&e);
                    eprintln!("[kf32-relay] {transport} session error (retrying): {e}");
                }
            }
            // brief pause between attempts, still responsive to stop
            for _ in 0..5 {
                if stop.load(Ordering::Relaxed) {
                    return;
                }
                std::thread::sleep(Duration::from_millis(100));
            }
        }
    }
}

struct RtspConn {
    reader: BufReader<TcpStream>,
    writer: TcpStream,
}

fn rtsp_send(writer: &mut TcpStream, req: &str) -> Result<(), String> {
    writer
        .write_all(req.as_bytes())
        .and_then(|_| writer.flush())
        .map_err(|e| format!("rtsp send: {e}"))
}

fn rtsp_read_headers(
    reader: &mut BufReader<TcpStream>,
) -> Result<(String, HashMap<String, String>), String> {
    let mut status = String::new();
    let mut headers: HashMap<String, String> = HashMap::new();
    loop {
        let mut line = String::new();
        let n = reader
            .read_line(&mut line)
            .map_err(|e| format!("rtsp read: {e}"))?;
        if n == 0 {
            return Err("rtsp connection closed".to_string());
        }
        let line = line.trim_end_matches(['\r', '\n']);
        if line.is_empty() {
            break;
        }
        if status.is_empty() {
            status = line.to_string();
        } else if let Some((k, v)) = line.split_once(':') {
            headers.insert(k.trim().to_ascii_lowercase(), v.trim().to_string());
        }
    }
    Ok((status, headers))
}

fn header<'a>(headers: &'a HashMap<String, String>, key: &str) -> Option<&'a str> {
    headers.get(&key.to_ascii_lowercase()).map(|s| s.as_str())
}

fn connect_rtsp(host: &str) -> Result<(RtspConn, String), String> {
    let addr: SocketAddr = (host, RTSP_PORT)
        .to_socket_addrs()
        .map_err(|e| format!("resolve {host}: {e}"))?
        .next()
        .ok_or_else(|| format!("no address for {host}"))?;
    let tcp = TcpStream::connect_timeout(&addr, Duration::from_secs(5))
        .map_err(|e| format!("rtsp connect {addr}: {e}"))?;
    tcp.set_read_timeout(Some(Duration::from_secs(3))).ok();
    tcp.set_nodelay(true).ok();
    let writer = tcp.try_clone().map_err(|e| format!("rtsp clone: {e}"))?;
    let mut conn = RtspConn {
        reader: BufReader::new(tcp),
        writer,
    };
    let base = rtsp_url(host);

    rtsp_send(
        &mut conn.writer,
        &format!("OPTIONS {base} RTSP/1.0\r\nCSeq: 1\r\n\r\n"),
    )?;
    let (status, _) = rtsp_read_headers(&mut conn.reader)?;
    if !status.contains(" 200") {
        return Err(format!("OPTIONS failed: {status}"));
    }

    rtsp_send(
        &mut conn.writer,
        &format!("DESCRIBE {base} RTSP/1.0\r\nCSeq: 2\r\nAccept: application/sdp\r\n\r\n"),
    )?;
    let (status, headers) = rtsp_read_headers(&mut conn.reader)?;
    if !status.contains(" 200") {
        return Err(format!("DESCRIBE failed: {status}"));
    }
    let len: usize = header(&headers, "Content-Length")
        .and_then(|v| v.parse().ok())
        .unwrap_or(0);
    let mut body = vec![0u8; len];
    if len > 0 {
        conn.reader
            .read_exact(&mut body)
            .map_err(|e| format!("DESCRIBE body: {e}"))?;
    }
    let sdp = String::from_utf8_lossy(&body);
    let control = parse_sdp(&sdp)
        .and_then(|i| i.control)
        .unwrap_or_else(|| "track0".to_string());
    let setup_url = if control.starts_with("rtsp://") {
        control
    } else {
        format!("{base}/{control}")
    };
    Ok((conn, setup_url))
}

fn session_id(headers: &HashMap<String, String>) -> Option<String> {
    header(headers, "Session").map(|v| v.split(';').next().unwrap_or(v).trim().to_string())
}

fn run_session(
    host: &str,
    hub: &FrameHub,
    stop: &Arc<AtomicBool>,
    transport: &str,
) -> Result<(), String> {
    let (mut conn, setup_url) = connect_rtsp(host)?;
    let base = rtsp_url(host);

    if transport == "tcp" {
        rtsp_send(
            &mut conn.writer,
            &format!(
                "SETUP {setup_url} RTSP/1.0\r\nCSeq: 3\r\nTransport: RTP/AVP/TCP;interleaved=0-1\r\n\r\n"
            ),
        )?;
        let (status, headers) = rtsp_read_headers(&mut conn.reader)?;
        if !status.contains(" 200") {
            return Err(format!("SETUP/TCP refused: {status}"));
        }
        let session = session_id(&headers);
        play(&mut conn, &base, session.as_deref())?;
        let play_at = Instant::now();
        run_tcp_interleaved(&mut conn, hub, stop, play_at)
    } else {
        // UDP media socket must bind the wildcard address: the car
        // sends RTP to this phone's wlan address, which a socket
        // bound to 127.0.0.1 would never receive.
        let udp = UdpSocket::bind("0.0.0.0:0").map_err(|e| format!("udp bind: {e}"))?;
        let port = udp
            .local_addr()
            .map_err(|e| format!("udp local_addr: {e}"))?
            .port();
        rtsp_send(
            &mut conn.writer,
            &format!(
                "SETUP {setup_url} RTSP/1.0\r\nCSeq: 3\r\nTransport: RTP/AVP;unicast;client_port={port}-{}\r\n\r\n",
                port + 1
            ),
        )?;
        let (status, headers) = rtsp_read_headers(&mut conn.reader)?;
        if !status.contains(" 200") {
            return Err(format!("SETUP/UDP failed: {status}"));
        }
        let session = session_id(&headers);
        play(&mut conn, &base, session.as_deref())?;
        let play_at = Instant::now();
        run_udp_stream(udp, hub, stop, play_at)
    }
}

fn play(conn: &mut RtspConn, base: &str, session: Option<&str>) -> Result<(), String> {
    let sess = match session {
        Some(s) => format!("Session: {s}\r\n"),
        None => String::new(),
    };
    rtsp_send(
        &mut conn.writer,
        &format!("PLAY {base} RTSP/1.0\r\nCSeq: 4\r\n{sess}\r\n"),
    )?;
    let (status, _) = rtsp_read_headers(&mut conn.reader)?;
    if !status.contains(" 200") {
        return Err(format!("PLAY failed: {status}"));
    }
    Ok(())
}

fn run_tcp_interleaved(
    conn: &mut RtspConn,
    hub: &FrameHub,
    stop: &Arc<AtomicBool>,
    play_at: Instant,
) -> Result<(), String> {
    conn.reader
        .get_ref()
        .set_read_timeout(Some(Duration::from_millis(250)))
        .ok();
    let mut depack = MjpegDepacketizer::new();
    let mut buf: Vec<u8> = Vec::with_capacity(64 * 1024);
    let mut tmp = [0u8; 8192];
    let mut got_frame = false;
    while !stop.load(Ordering::Relaxed) {
        if !got_frame && play_at.elapsed() > FIRST_FRAME_TIMEOUT {
            return Err("no frame via TCP within timeout".to_string());
        }
        match conn.reader.read(&mut tmp) {
            Ok(0) => return Err("rtsp tcp closed".to_string()),
            Ok(n) => {
                buf.extend_from_slice(&tmp[..n]);
                loop {
                    if buf.len() < 4 {
                        break;
                    }
                    if buf[0] != b'$' {
                        // resync to the next interleaved frame marker
                        match buf.iter().position(|b| *b == b'$') {
                            Some(pos) => {
                                buf.drain(..pos);
                            }
                            None => {
                                buf.clear();
                                break;
                            }
                        }
                        continue;
                    }
                    let channel = buf[1];
                    let len = ((buf[2] as usize) << 8) | buf[3] as usize;
                    if buf.len() < 4 + len {
                        break;
                    }
                    let packet: Vec<u8> = buf.drain(..4 + len).collect();
                    if channel == 0 {
                        if let Some(done) = depack.feed_rtp_packet(&packet[4..]) {
                            log_frame_shape(&done);
                            if !got_frame {
                                got_frame = true;
                                hub.record_transport("tcp");
                                hub.record_wire(&done.wire);
                                eprintln!(
                                    "[kf32-relay] first frame via TCP ({} bytes)",
                                    done.jpeg.len()
                                );
                            }
                            hub.publish(done.jpeg);
                        }
                    }
                }
            }
            Err(e)
                if e.kind() == std::io::ErrorKind::WouldBlock
                    || e.kind() == std::io::ErrorKind::TimedOut =>
            {
                continue;
            }
            Err(e) => return Err(format!("rtsp read: {e}")),
        }
    }
    Ok(())
}

fn run_udp_stream(
    udp: UdpSocket,
    hub: &FrameHub,
    stop: &Arc<AtomicBool>,
    play_at: Instant,
) -> Result<(), String> {
    udp.set_read_timeout(Some(Duration::from_millis(250))).ok();
    let mut depack = MjpegDepacketizer::new();
    let mut buf = [0u8; 65536];
    let mut got_frame = false;
    while !stop.load(Ordering::Relaxed) {
        if !got_frame && play_at.elapsed() > FIRST_FRAME_TIMEOUT {
            return Err("no frame via UDP within timeout".to_string());
        }
        match udp.recv(&mut buf) {
            Ok(n) => {
                if let Some(done) = depack.feed_rtp_packet(&buf[..n]) {
                    log_frame_shape(&done);
                    if !got_frame {
                        got_frame = true;
                        hub.record_transport("udp");
                        hub.record_wire(&done.wire);
                        eprintln!(
                            "[kf32-relay] first frame via UDP ({} bytes)",
                            done.jpeg.len()
                        );
                    }
                    hub.publish(done.jpeg);
                }
            }
            Err(e)
                if e.kind() == std::io::ErrorKind::WouldBlock
                    || e.kind() == std::io::ErrorKind::TimedOut =>
            {
                continue;
            }
            Err(e) => return Err(format!("udp recv: {e}")),
        }
    }
    Ok(())
}

// ---------------------------------------------------------------- serving

fn serve_loop(listener: TcpListener, hub: Arc<FrameHub>, stop: Arc<AtomicBool>) {
    while !stop.load(Ordering::Relaxed) {
        match listener.accept() {
            Ok((stream, _)) => {
                let hub = Arc::clone(&hub);
                let stop = Arc::clone(&stop);
                std::thread::spawn(move || handle_client(stream, hub, stop));
            }
            Err(e) if e.kind() == std::io::ErrorKind::WouldBlock => {
                std::thread::sleep(Duration::from_millis(100));
            }
            Err(_) => std::thread::sleep(Duration::from_millis(100)),
        }
    }
}

fn handle_client(mut stream: TcpStream, hub: Arc<FrameHub>, stop: Arc<AtomicBool>) {
    stream.set_nodelay(true).ok();
    stream.set_read_timeout(Some(Duration::from_secs(3))).ok();
    let mut reader = BufReader::new(match stream.try_clone() {
        Ok(s) => s,
        Err(_) => return,
    });
    let mut first = String::new();
    if reader.read_line(&mut first).is_err() {
        return;
    }
    // drain remaining request headers
    loop {
        let mut line = String::new();
        match reader.read_line(&mut line) {
            Ok(0) | Err(_) => break,
            Ok(_) => {
                if line == "\r\n" || line == "\n" {
                    break;
                }
            }
        }
    }
    if first.contains("/health") {
        let _ = stream.write_all(
            b"HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: 3\r\nConnection: close\r\n\r\nok\n",
        );
        return;
    }
    let head = "HTTP/1.1 200 OK\r\nContent-Type: multipart/x-mixed-replace; boundary=frame\r\n\
                Cache-Control: no-cache\r\nConnection: close\r\n\r\n";
    if stream.write_all(head.as_bytes()).is_err() {
        return;
    }
    let mut last: u64 = 0;
    while !stop.load(Ordering::Relaxed) {
        let Some((seq, frame)) = hub.wait_next(last, &stop) else {
            break;
        };
        last = seq;
        let part_head = format!(
            "--frame\r\nContent-Type: image/jpeg\r\nContent-Length: {}\r\n\r\n",
            frame.len()
        );
        if stream.write_all(part_head.as_bytes()).is_err()
            || stream.write_all(&frame).is_err()
            || stream.write_all(b"\r\n").is_err()
            || stream.flush().is_err()
        {
            break;
        }
    }
}
