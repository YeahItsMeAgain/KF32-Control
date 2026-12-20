import { useEffect, useRef, useState } from "react";

import { Joystick, type JoyVec } from "./components/Joystick";
import {
  platform,
  type AdbStatus,
  type CarStatus,
  type DualWifiGuidance,
  type RecordingItem,
} from "./platform";

const ZERO: JoyVec = { x: 0, y: 0 };

function fmtBytes(n: number): string {
  if (n < 1024) return `${n} B`;
  if (n < 1024 * 1024) return `${(n / 1024).toFixed(1)} KB`;
  return `${(n / (1024 * 1024)).toFixed(1)} MB`;
}

function fmtTime(ms: number): string {
  return ms > 0 ? new Date(ms).toLocaleString() : "";
}

function fmtClock(sec: number): string {
  if (!Number.isFinite(sec) || sec < 0) sec = 0;
  const m = Math.floor(sec / 60);
  const s = Math.floor(sec % 60);
  return `${m}:${String(s).padStart(2, "0")}`;
}

export default function App() {
  const [status, setStatus] = useState<CarStatus | null>(null);
  const [busy, setBusy] = useState(false);
  const [ssid, setSsid] = useState(""); // blank = auto-find by WIFI-UFO- prefix
  const [host, setHost] = useState("192.168.1.1");
  const [leftJoy, setLeftJoy] = useState<JoyVec>(ZERO);
  const [rightJoy, setRightJoy] = useState<JoyVec>(ZERO);
  const [twinMode, setTwinMode] = useState(false);
  const [speedScale, setSpeedScale] = useState(0.7);
  // (No LED control: this module family has no LED wire command —
  // the stock "light" tab toggles phone music. Verified by audit.)
  const [flip, setFlip] = useState(false);
  const [recording, setRecording] = useState(false);
  const [recSecs, setRecSecs] = useState(0);
  const [savedMsg, setSavedMsg] = useState("");
  const [showDiag, setShowDiag] = useState(false);
  const [showSettings, setShowSettings] = useState(false);
  const [diagText, setDiagText] = useState("");
  const [guidance, setGuidance] = useState<DualWifiGuidance | null>(null);
  const [relayUrl, setRelayUrl] = useState("");
  const [showMenu, setShowMenu] = useState(false);
  const [showGallery, setShowGallery] = useState(false);
  const [galleryItems, setGalleryItems] = useState<RecordingItem[]>([]);
  const [galleryThumbs, setGalleryThumbs] = useState<Record<string, string>>({});
  // Videos whose preview frame is still converting (spinner tiles).
  const [thumbLoading, setThumbLoading] = useState<Record<string, boolean>>({});
  const thumbInFlight = useRef<Set<string>>(new Set());
  const [galleryView, setGalleryView] = useState<string | null>(null);
  const [videoUrl, setVideoUrl] = useState<string | null>(null);
  const videoObjectRef = useRef<string | null>(null);
  const [deleteArmed, setDeleteArmed] = useState<string | null>(null);
  const videoRef = useRef<HTMLVideoElement | null>(null);
  const playerWrapRef = useRef<HTMLDivElement | null>(null);
  const [playing, setPlaying] = useState(false);
  const [curTime, setCurTime] = useState(0);
  const [duration, setDuration] = useState(0);
  const [expanded, setExpanded] = useState(false);
  const [relayInfo, setRelayInfo] = useState("");
  const [adbStatus, setAdbStatus] = useState<AdbStatus | null>(null);
  const [pairPort, setPairPort] = useState<number | null>(null);
  const [pairCode, setPairCode] = useState("");
  const [dualMsg, setDualMsg] = useState("");
  // One self-ADB operation at a time: the native plugin serializes on a
  // single executor, and stacked taps would queue minutes-long retries.
  const [adbBusy, setAdbBusy] = useState<string | null>(null);
  const [notifBlocked, setNotifBlocked] = useState(false);
  const [sharingDiag, setSharingDiag] = useState(false);

  const axesRef = useRef({ throttle: 0, steer: 0, buttons: 0 });
  // (Gravity tilt driving, snake/left/right pulse buttons, and the
  // STOP button were removed at the owner's request: useless on
  // this car in practice. Releasing the sticks centres the axes,
  // which stops the car; Disconnect leaves control mode.)
  const connected = status?.connected ?? false;

  // --- status / guidance on mount ---
  useEffect(() => {
    let alive = true;
    platform
      .getStatus()
      .then((s) => alive && setStatus(s))
      .catch(() => undefined);
    platform
      .dualWifiGuidance()
      .then((g) => alive && setGuidance(g))
      .catch(() => undefined);
    platform
      .scanForCar()
      .then((r) => {
        if (!alive || !r.found || !r.ssid) return;
        setSsid(r.ssid);
        setStatus((prev) =>
          prev ? { ...prev, detail: `Found car Wi-Fi: ${r.ssid} (${r.level} dBm)` } : prev,
        );
      })
      .catch(() => undefined);
    return () => {
      alive = false;
    };
  }, []);

  // --- derive drive axes from sticks (single source for the loop) ---
  // Offset-binary wire semantics: the Speed slider is the reference
  // "power" gain and scales ONLY the throttle axis (not steer).
  // Twin mode: throttle = average of both sticks' vertical, steer =
  // right stick horizontal (reference GAS-left / steering-right
  // rockers); this mapping is bench-verified later.
  useEffect(() => {
    let throttle: number;
    let steer: number;
    if (twinMode) {
      throttle = -(leftJoy.y + rightJoy.y) / 2;
      steer = rightJoy.x;
    } else {
      throttle = -rightJoy.y;
      steer = leftJoy.x;
    }
    axesRef.current = {
      throttle: Math.max(-1, Math.min(1, throttle)) * speedScale,
      steer: Math.max(-1, Math.min(1, steer)),
      buttons: 0,
    };
  }, [leftJoy, rightJoy, twinMode, speedScale]);

  // --- 50 ms drive loop (matches the reference app's stick timer) ---
  useEffect(() => {
    if (!connected) return;
    const id = window.setInterval(() => {
      void platform.setDrive(axesRef.current).catch(() => undefined);
    }, 50);
    return () => window.clearInterval(id);
  }, [connected]);

  // --- recording timer (runs only while `recording` mirrors the backend) ---
  useEffect(() => {
    if (!recording) return;
    const id = window.setInterval(() => setRecSecs((s) => s + 1), 1000);
    return () => {
      window.clearInterval(id);
      setRecSecs(0);
    };
  }, [recording]);

  const refreshDiag = async () => {
    try {
      setDiagText(await platform.diagnosticsText());
    } catch {
      setDiagText("(diagnostics unavailable on this platform build)");
    }
    try {
      setAdbStatus(await platform.adbStatus());
    } catch (e) {
      // Surface it (desktop/mock fail too): a silent catch here makes a dead
      // plugin indistinguishable from "not paired, no grant".
      const text = `ADB status unavailable: ${String(e)}`;
      setAdbStatus({
        pairedKeys: false,
        secureSettingsGranted: false,
        wirelessDebuggingOn: false,
        detail: text,
      });
      void platform.logDiagnostic("adb_status_error", text).catch(() => undefined);
    }
  };

  // Refresh paired/grant status when returning from Settings after pairing
  // via the notification (the app is paused while the Settings dialog is up).
  useEffect(() => {
    if (!showDiag) return;
    const onVisible = () => {
      if (document.visibilityState === "visible") void refreshDiag();
    };
    document.addEventListener("visibilitychange", onVisible);
    window.addEventListener("focus", onVisible);
    return () => {
      document.removeEventListener("visibilitychange", onVisible);
      window.removeEventListener("focus", onVisible);
    };
  }, [showDiag]);

  // --- self-ADB Diagnostics actions: every path ends in visible text + a
  // diagnostics-log line, and busy always resets (adapter calls are bounded). ---
  const adbFail = (label: string, e: unknown) => {
    const text = `${label} failed: ${String(e)}`;
    setDualMsg(text);
    void platform.logDiagnostic("adb_error", text).catch(() => undefined);
  };

  const runAdbDiscover = async () => {
    if (adbBusy) return;
    setAdbBusy("discover");
    try {
      const d = await platform.discoverPairingPort();
      setPairPort(d.port > 0 ? d.port : null);
      if (d.port > 0) setPairCode(""); // a fresh dialog means a fresh code
      setNotifBlocked(d.notificationsBlocked === true);
      setDualMsg(d.detail);
      void platform
        .logDiagnostic(
          "adb_discover",
          `port=${d.port} notificationPosted=${d.notificationPosted === true} notificationsBlocked=${d.notificationsBlocked === true}`,
        )
        .catch(() => undefined);
    } catch (e) {
      setPairPort(null);
      setNotifBlocked(false);
      adbFail("Finding the pairing port", e);
    } finally {
      setAdbBusy(null);
    }
  };

  const runAdbPair = async () => {
    if (!pairPort || adbBusy) return;
    setAdbBusy("pair");
    try {
      const r = await platform.pairAdb(pairPort, pairCode);
      setPairCode(""); // never retain the code after an attempt
      setDualMsg(
        r.paired
          ? r.detail
          : `${r.detail} Tap Find pairing port again for a fresh port and code.`,
      );
      void platform
        .logDiagnostic("adb_pair_result", `paired=${r.paired} granted=${r.granted}`)
        .catch(() => undefined);
      if (!r.paired) setPairPort(null); // pairing ports are single-use-ish; do not retry stale
      await refreshDiag();
    } catch (e) {
      setPairCode("");
      setPairPort(null);
      adbFail("Pairing", e);
      setDualMsg((m) => `${m} Tap Find pairing port again for a fresh port and code.`);
    } finally {
      setAdbBusy(null);
    }
  };

  const runAdbEnable = async () => {
    if (adbBusy) return;
    setAdbBusy("enable");
    try {
      const r = await platform.enableDualWifi();
      setDualMsg(`${r.detail}${r.overlayApplied ? " ✓ dual Wi-Fi overlay is ON." : ""}`);
      void platform
        .logDiagnostic(
          "adb_enable_result",
          `overlayApplied=${r.overlayApplied} paired=${r.paired} granted=${r.secureSettingsGranted}`,
        )
        .catch(() => undefined);
      await refreshDiag();
    } catch (e) {
      adbFail("Enabling dual Wi-Fi", e);
    } finally {
      setAdbBusy(null);
    }
  };

  const shareDiag = async () => {
    if (sharingDiag) return;
    setSharingDiag(true);
    try {
      await platform.shareDiagnostics();
      setDualMsg("Diagnostics share sheet opened.");
      void platform
        .logDiagnostic("diagnostics_share", "share sheet opened")
        .catch(() => undefined);
      await refreshDiag();
    } catch (e) {
      const text = `Sharing diagnostics failed: ${String(e)}`;
      setDualMsg(text);
      void platform.logDiagnostic("diagnostics_share_error", text).catch(() => undefined);
    } finally {
      setSharingDiag(false);
    }
  };

  const openDevOptions = async () => {
    try {
      await platform.openWirelessDebuggingSettings();
    } catch (e) {
      adbFail("Opening Developer options", e);
    }
  };

  const openNotifSettings = async () => {
    try {
      await platform.openNotificationSettings();
      setDualMsg(
        "Notification settings opened. Allow notifications for KF32 FPV, then return and tap Find pairing port again.",
      );
      void platform
        .logDiagnostic("adb_open_notification_settings", "opened")
        .catch(() => undefined);
    } catch (e) {
      adbFail("Opening notification settings", e);
    }
  };

  const toggleConnect = async () => {
    setBusy(true);
    try {
      if (connected) {
        if (recording) {
          setRecording(false);
          try {
            const r = await platform.stopRecording();
            const name = r.path.split(/[\\/]/).pop() ?? r.path;
            setSavedMsg(
              `Saved ${name} (${r.frames ?? "?"} frames, ${r.bytes ?? "?"} bytes)`,
            );
          } catch {
            /* backend already stopped recording (e.g. relay down) */
          }
        }
        await platform.disconnectCar();
        setRelayUrl("");
        setStatus(await platform.getStatus());
      } else {
        const trimmed = ssid.trim();
        const s = await platform.connectCar(
          trimmed
            ? { ssid: trimmed, host }
            : { ssid: "", host, usePrefix: true, prefix: "WIFI-UFO-" },
        );
        setStatus(s);
        if (s.connected && s.relayUrl) {
          setRelayUrl(s.relayUrl);
        } else if (s.connected && s.androidPlugin) {
          try {
            setRelayUrl(await platform.startRelay(host));
          } catch {
            /* relay optional; placeholder stays */
          }
        }
      }
      await refreshDiag();
    } catch (e) {
      setStatus((prev) =>
        prev ? { ...prev, detail: `Error: ${String(e)}` } : prev,
      );
    } finally {
      setBusy(false);
    }
  };

  const toggleRecording = async () => {
    if (recording) {
      try {
        const r = await platform.stopRecording();
        setRecording(false);
        const name = r.path.split(/[\\/]/).pop() ?? r.path;
        setSavedMsg(`Saved ${name} (${r.frames ?? "?"} frames, ${r.bytes ?? "?"} bytes)`);
      } catch (e) {
        setRecording(false);
        setSavedMsg(`Stop recording failed: ${String(e)}`);
      }
    } else {
      try {
        const r = await platform.startRecording();
        setRecording(true);
        setRecSecs(0);
        const name = r.path.split(/[\\/]/).pop() ?? r.path;
        setSavedMsg(`Recording ${name}…`);
      } catch (e) {
        setRecording(false);
        setSavedMsg(`Start recording failed: ${String(e)}`);
      }
    }
  };

  const takePhoto = async () => {
    try {
      const r = await platform.takePhoto();
      const name = r.path.split(/[\\/]/).pop() ?? r.path;
      setSavedMsg(`Saved photo ${name} (${r.bytes ?? "?"} bytes)`);
    } catch (e) {
      setSavedMsg(`Photo failed: ${String(e)}`);
    }
  };

  // Relay diagnostics (transport / frame count / last error /
  // first RTP header) refreshed while connected, so video problems
  // are visible in-app without adb.
  useEffect(() => {
    if (!connected) {
      setRelayInfo("");
      return;
    }
    let alive = true;
    const poll = () => {
      platform
        .getStatus()
        .then((s) => {
          if (alive && s.relayInfo) setRelayInfo(s.relayInfo);
        })
        .catch(() => undefined);
    };
    poll();
    const id = window.setInterval(poll, 2000);
    return () => {
      alive = false;
      window.clearInterval(id);
    };
  }, [connected]);

  // --- recordings gallery ---
  const refreshGallery = async () => {
    try {
      const items = await platform.listRecordings();
      setGalleryItems(items);
      const photoThumbs: Record<string, string> = {};
      await Promise.all(
        items
          .filter((item) => item.kind === "photo")
          .map(async (item) => {
            try {
              photoThumbs[item.path] = await platform.readRecordingData(item.path);
            } catch {
              // Thumbnail fetch failed; the item still lists by name.
            }
          }),
      );
      // Publish photos (and any already-extracted video previews) now;
      // videos still converting keep their spinner tiles below.
      setGalleryThumbs((prev) => {
        const next: Record<string, string> = { ...photoThumbs };
        for (const item of items) {
          if (item.kind === "video" && prev[item.path]) next[item.path] = prev[item.path];
        }
        return next;
      });
      // Convert each remaining video preview in the background: the tile
      // shows a spinner (thumbLoading) and flips to the frame the moment
      // its own conversion lands, instead of the whole gallery waiting
      // on every conversion sequentially.
      const loading: Record<string, boolean> = {};
      for (const item of items) {
        if (item.kind !== "video" || galleryThumbs[item.path]) continue;
        loading[item.path] = true;
        if (thumbInFlight.current.has(item.path)) continue;
        thumbInFlight.current.add(item.path);
        void (async () => {
          try {
            const thumbPath = await platform.videoThumbnail(item.path);
            const data = await platform.readRecordingData(thumbPath);
            setGalleryThumbs((prev) => ({ ...prev, [item.path]: data }));
          } catch {
            // Preview failed; tile falls back to the VIDEO label.
          } finally {
            thumbInFlight.current.delete(item.path);
            setThumbLoading((prev) => {
              const next = { ...prev };
              delete next[item.path];
              return next;
            });
          }
        })();
      }
      setThumbLoading(loading);
    } catch (e) {
      setSavedMsg(`Gallery failed: ${String(e)}`);
    }
  };

  useEffect(() => {
    if (showGallery) void refreshGallery();
  }, [showGallery]);

  const shareItem = async (item: RecordingItem) => {
    try {
      if (item.kind === "video") setSavedMsg("Converting to MP4 for sharing…");
      await platform.shareRecording(item.path, item.kind);
      if (item.kind === "video") setSavedMsg("");
    } catch (e) {
      setSavedMsg(`Share failed: ${String(e)}`);
    }
  };

  const deleteItem = async (item: RecordingItem) => {
    if (deleteArmed !== item.path) {
      setDeleteArmed(item.path);
      window.setTimeout(
        () => setDeleteArmed((cur) => (cur === item.path ? null : cur)),
        3000,
      );
      return;
    }
    try {
      await platform.deleteRecording(item.path);
      setDeleteArmed(null);
      if (galleryView === item.path) {
        setGalleryView(null);
        setVideoUrl(null);
        setExpanded(false);
      }
      await refreshGallery();
    } catch (e) {
      setSavedMsg(`Delete failed: ${String(e)}`);
    }
  };

  const openVideo = async (item: RecordingItem) => {
    setGalleryView(item.path);
    setVideoUrl(null);
    setPlaying(false);
    setCurTime(0);
    setDuration(0);
    setExpanded(false);
    try {
      setSavedMsg("Preparing video (converting to MP4 if needed)…");
      const url = await platform.ensureMp4(item.path);
      if (url.startsWith("http")) {
        // Play via an object URL: WebView's media URL safety check
        // rejects direct http://127.0.0.1 <video> loads, while a
        // same-origin blob (fetched with our CORS/PNA-approved
        // localhost server) plays reliably.
        const resp = await fetch(url);
        if (!resp.ok) throw new Error(`HTTP ${resp.status}`);
        const blob = await resp.blob();
        if (videoObjectRef.current) URL.revokeObjectURL(videoObjectRef.current);
        const objectUrl = URL.createObjectURL(blob);
        videoObjectRef.current = objectUrl;
        setVideoUrl(objectUrl);
      } else {
        setVideoUrl(url);
      }
      setSavedMsg("");
    } catch (e) {
      setSavedMsg(`Could not prepare video: ${String(e)}`);
    }
  };

  const togglePlay = () => {
    const v = videoRef.current;
    if (!v) return;
    if (v.paused) void v.play().catch(() => undefined);
    else v.pause();
  };

  const seekTo = (value: number) => {
    const v = videoRef.current;
    if (v) v.currentTime = value;
    setCurTime(value);
  };

  // Expanded theater mode is pure CSS (fixed inset + contained
  // video): Android WebView mishandles element.requestFullscreen()
  // on arbitrary divs (lost controls / black / stretched picture),
  // so we never call the Fullscreen API here.
  const toggleFullscreen = () => setExpanded((v) => !v);

  // Car-button events from the module ('M' photo / 'X' record
  // replies): act like stock, which self-clicks its photo/record
  // buttons on these (acks are handled in Rust on the same socket).
  useEffect(() => {
    let unsub: (() => void) | undefined;
    let cancelled = false;
    platform
      .onCarReplyEvent((kind) => {
        if (kind === "photo") void takePhoto();
        else void toggleRecording();
      })
      .then((u) => {
        if (cancelled) u();
        else unsub = u;
      })
      .catch(() => undefined);
    return () => {
      cancelled = true;
      unsub?.();
    };
  }, []);

  const fmtRec = `${String(Math.floor(recSecs / 60)).padStart(2, "0")}:${String(recSecs % 60).padStart(2, "0")}`;

  return (
    <div className="app">
      <header className="topbar">
        <div className="brand">
          <img className="brand-logo" src="/logo.png" alt="" />
          <span className="brand-mark">KF32</span>
          <span className="brand-sub">FPV</span>
        </div>
        <div className={`status-pill ${connected ? "on" : "off"}`}>
          {connected ? "● CONNECTED" : "○ NOT CONNECTED"}
          {status?.moduleId != null && connected ? ` · module ${status.moduleId}` : ""}
        </div>
        <div className="top-actions">
          <button
            className="chip-btn"
            onClick={() => {
              setShowSettings((v) => !v);
              setShowDiag(false);
              setShowGallery(false);
            }}
          >
            Settings
          </button>
          <button
            className="chip-btn"
            onClick={() => {
              setShowGallery((v) => !v);
              setShowSettings(false);
              setShowDiag(false);
            }}
          >
            Gallery
          </button>
          <button
            className="chip-btn"
            onClick={() => {
              setShowDiag((v) => !v);
              setShowSettings(false);
              setShowGallery(false);
              void refreshDiag();
            }}
          >
            Diagnostics
          </button>
        </div>
      </header>

      {status?.detail && <div className="detail-line">{status.detail}</div>}
      {savedMsg && <div className="detail-line">{savedMsg}</div>}
      {relayInfo && <div className="detail-line">{relayInfo}</div>}

      {!showDiag && !showSettings && !showGallery ? (
      <main className="stage">
        <section className="video-box">
          {relayUrl ? (
            <img
              className={`video-img ${flip ? "flipped" : ""}`}
              src={relayUrl}
              alt="Car camera feed"
            />
          ) : (
            <div className={`video-placeholder ${flip ? "flipped" : ""}`}>
              <img
                className="vp-watermark"
                src="/climb.png"
                alt=""
                aria-hidden="true"
              />
              <div className="vp-title">NO SIGNAL</div>
              <div className="vp-sub">
                {connected
                  ? "Camera relay not wired yet — see docs/ANDROID_PLATFORM.md"
                  : "Connect to the car to see its camera"}
              </div>
            </div>
          )}
          {connected && <div className="vp-crosshair" aria-hidden="true" />}
          {recording && <div className="rec-badge">● REC {fmtRec}</div>}
          <div className="vp-meta">
            480p MJPEG · {host}:7070 · module {status?.moduleId ?? "?"}
          </div>
        </section>

        <section className="controls">
          <Joystick
            label={twinMode ? "LEFT WHEEL" : "STEER"}
            value={leftJoy}
            onChange={setLeftJoy}
          />
          <div className="control-mid">
            {showMenu && (
            <div className="dock-menu">
            <button
              className={`big-btn connect ${connected ? "connected" : ""}`}
              disabled={busy}
              onClick={() => void toggleConnect()}
            >
              {busy ? "…" : connected ? "Disconnect" : ssid.trim() ? "Connect to car" : "Find & connect car"}
            </button>
            <label className="speed">
              <span>Speed {Math.round(speedScale * 100)}%</span>
              <input
                type="range"
                min={20}
                max={100}
                value={Math.round(speedScale * 100)}
                onChange={(e) => setSpeedScale(Number(e.target.value) / 100)}
              />
            </label>
            <div className="toggle-row">
              <button
                className={`tgl ${twinMode ? "on" : ""}`}
                onClick={() => setTwinMode((v) => !v)}
              >
                {twinMode ? "Twin sticks" : "Car sticks"}
              </button>
            </div>
            <div className="toggle-row">
              <button className={`tgl ${flip ? "on" : ""}`} onClick={() => setFlip((v) => !v)}>
                Flip video
              </button>
              <button
                className={`tgl ${recording ? "on red" : ""}`}
                onClick={() => void toggleRecording()}
              >
                ● Rec
              </button>
              <button className="tgl" onClick={() => void takePhoto()}>
                Photo
              </button>
            </div>
            </div>
            )}
            <div className="dock-bar">
              <button
                className={`tgl dock-menu-btn ${showMenu ? "on" : ""}`}
                aria-expanded={showMenu}
                onClick={() => setShowMenu((v) => !v)}
              >
                {showMenu ? "Close" : "Menu"}
              </button>
            </div>
          </div>
          <Joystick
            label={twinMode ? "RIGHT WHEEL" : "THROTTLE"}
            value={rightJoy}
            onChange={setRightJoy}
            accent="#B48A4C"
          />
        </section>
      </main>
      ) : null}

      {showGallery && (
        <section className="panel panel-page">
          <h2>Recordings</h2>
          {galleryView ? (
            <>
              <button
                className="chip-btn"
                onClick={() => {
                  setGalleryView(null);
                  setVideoUrl(null);
                  setExpanded(false);
                  if (videoObjectRef.current) {
                    URL.revokeObjectURL(videoObjectRef.current);
                    videoObjectRef.current = null;
                  }
                }}
              >
                ← Back to gallery
              </button>
              {galleryItems.find((i) => i.path === galleryView)?.kind === "video" ? (
                videoUrl ? (
                  <>
                  <div className={expanded ? "player expanded" : "player"} ref={playerWrapRef}>
                    <div className="player-stage">
                      <video
                        ref={videoRef}
                        src={videoUrl}
                        playsInline
                        autoPlay
                        onClick={togglePlay}
                        onPlay={() => setPlaying(true)}
                        onPause={() => setPlaying(false)}
                        onLoadedMetadata={(e) => setDuration(e.currentTarget.duration || 0)}
                        onTimeUpdate={(e) => setCurTime(e.currentTarget.currentTime)}
                        onEnded={() => setPlaying(false)}
                        onError={(e) => {
                          const err = e.currentTarget.error;
                          setSavedMsg(
                            `Video error ${err ? err.code : "?"}: ${err ? err.message : ""}`,
                          );
                        }}
                      />
                      {!playing && (
                        <button
                          className="player-bigplay"
                          onClick={togglePlay}
                          aria-label="Play video"
                        >
                          <span>▶</span>
                        </button>
                      )}
                      <div className="gallery-actions player-actions">
                        <button
                          className="tgl"
                          onClick={() => {
                            const it = galleryItems.find((i) => i.path === galleryView);
                            if (it) void shareItem(it);
                          }}
                        >
                          Share
                        </button>
                        <button
                          className={`tgl ${deleteArmed === galleryView ? "on red" : ""}`}
                          onClick={() => {
                            const it = galleryItems.find((i) => i.path === galleryView);
                            if (it) void deleteItem(it);
                          }}
                        >
                          {deleteArmed === galleryView ? "Confirm delete?" : "Delete"}
                        </button>
                      </div>
                    </div>
                    <div className="player-bar">
                      <button
                        className="player-btn"
                        onClick={togglePlay}
                        aria-label={playing ? "Pause" : "Play"}
                      >
                        {playing ? "❚❚" : "▶"}
                      </button>
                      <input
                        className="player-seek"
                        type="range"
                        min={0}
                        max={duration || 0}
                        step={0.1}
                        value={curTime}
                        onChange={(e) => seekTo(parseFloat(e.target.value))}
                        aria-label="Seek"
                      />
                      <span className="player-time">
                        {fmtClock(curTime)} / {fmtClock(duration)}
                      </span>
                      <button
                        className="player-btn"
                        onClick={toggleFullscreen}
                        aria-label={expanded ? "Exit expanded view" : "Expand video"}
                      >
                        {expanded ? "✕" : "⛶"}
                      </button>
                    </div>
                  </div>
                  </>
                ) : (
                  <p className="gallery-empty">Preparing video… converting to MP4 if needed.</p>
                )
              ) : (
                galleryThumbs[galleryView] && (
                  <img className="gallery-full" src={galleryThumbs[galleryView]} alt="" />
                )
              )}
            </>
          ) : (
            <>
              <div className="gallery-bar">
                <button className="chip-btn" onClick={() => void refreshGallery()}>
                  Refresh
                </button>
                <span className="gallery-count">
                  {galleryItems.length} item{galleryItems.length === 1 ? "" : "s"}
                </span>
              </div>
              {galleryItems.length === 0 ? (
                <p className="gallery-empty">
                  No recordings yet. Take a photo or start recording from the driving screen —
                  photos land in Pictures, videos in Movies
                  (Android/data/io.github.yeahitsmeagain.kf32fpv/files/).
                </p>
              ) : (
                <div className="gallery-grid">
                  {galleryItems.map((item) => (
                    <div className="gallery-item" key={item.path}>
                      {item.kind === "photo" && galleryThumbs[item.path] ? (
                        <img
                          className="gallery-thumb"
                          src={galleryThumbs[item.path]}
                          alt=""
                          onClick={() => setGalleryView(item.path)}
                        />
                      ) : item.kind === "video" && galleryThumbs[item.path] ? (
                        <div
                          className="gallery-thumb-wrap"
                          onClick={() => void openVideo(item)}
                        >
                          <img className="gallery-thumb" src={galleryThumbs[item.path]} alt="" />
                          <span className="gallery-play">▶</span>
                        </div>
                      ) : item.kind === "video" && thumbLoading[item.path] ? (
                        <div
                          className="gallery-thumb gallery-thumb-video gallery-openable gallery-converting"
                          onClick={() => void openVideo(item)}
                        >
                          <span className="gallery-spinner" aria-hidden="true" />
                          <span className="gallery-converting-label">Converting…</span>
                        </div>
                      ) : (
                        <div
                          className={`gallery-thumb gallery-thumb-video${
                            item.kind === "video" ? " gallery-openable" : ""
                          }`}
                          onClick={
                            item.kind === "video" ? () => void openVideo(item) : undefined
                          }
                        >
                          {item.kind === "video" ? "VIDEO" : "…"}
                        </div>
                      )}
                      <div className="gallery-name">{item.name}</div>
                      <div className="gallery-meta">
                        {fmtBytes(item.bytes)} · {fmtTime(item.modifiedMs)}
                      </div>
                      <div className="gallery-actions">
                        <button className="tgl" onClick={() => void shareItem(item)}>
                          Share
                        </button>
                        <button
                          className={`tgl ${deleteArmed === item.path ? "on red" : ""}`}
                          onClick={() => void deleteItem(item)}
                        >
                          {deleteArmed === item.path ? "Confirm?" : "Delete"}
                        </button>
                      </div>
                    </div>
                  ))}
                </div>
              )}
            </>
          )}
        </section>
      )}

      {showSettings && (
        <section className="panel panel-page">
          <h2>Car settings</h2>
          <label>
            Hotspot SSID (blank = auto-find WIFI-UFO-*)
            <input
              value={ssid}
              onChange={(e) => setSsid(e.target.value)}
              placeholder="Auto — WIFI-UFO-…"
            />
          </label>
          <label>
            Car IP
            <input value={host} onChange={(e) => setHost(e.target.value)} inputMode="url" />
          </label>
          <label>
            Video relay URL (optional, MJPEG stream for the preview)
            <input
              value={relayUrl}
              onChange={(e) => setRelayUrl(e.target.value)}
              placeholder="http://127.0.0.1:8070/stream"
            />
          </label>
          <p className="hint">
            Leave SSID blank and Connect auto-finds any <code>WIFI-UFO-*</code>{" "}
            hotspot (system picker). Car IP <code>192.168.1.1</code>.
          </p>
        </section>
      )}

      {showDiag && (
        <section className="panel panel-page">
          <h2>Diagnostics &amp; dual Wi-Fi</h2>
          {guidance && (
            <>
              <p className="hint">{guidance.detail}</p>
              <div className="cmd-row">
                <code>{guidance.command}</code>
                <button
                  className="chip-btn"
                  onClick={() =>
                    void navigator.clipboard?.writeText(guidance.command).catch(() => undefined)
                  }
                >
                  Copy
                </button>
              </div>
            </>
          )}
          <div className="dual-box">
            <strong>Dual Wi-Fi self-setup (Android)</strong>
            <div className="hint">
              Paired keys: {adbStatus ? (adbStatus.pairedKeys ? "yes" : "no") : "…"} ·
              Secure-settings grant:{" "}
              {adbStatus ? (adbStatus.secureSettingsGranted ? "granted" : "missing") : "…"} ·
              Wireless debugging:{" "}
              {adbStatus ? (adbStatus.wirelessDebuggingOn ? "on" : "off") : "…"}
            </div>
            {adbStatus && adbStatus.detail !== "ready" && (
              <div className="hint">{adbStatus.detail}</div>
            )}
            <div className="cmd-row">
              <button
                className="chip-btn"
                disabled={adbBusy !== null}
                onClick={() => void runAdbDiscover()}
              >
                {adbBusy === "discover"
                  ? "Finding… (90s)"
                  : `1. Find pairing port${pairPort ? ` (${pairPort})` : ""}`}
              </button>
              <button className="chip-btn" onClick={() => void openDevOptions()}>
                Developer options
              </button>
              {notifBlocked && (
                <button className="chip-btn" onClick={() => void openNotifSettings()}>
                  Allow notifications
                </button>
              )}
            </div>
            <p className="hint">
              Tap <strong>Find pairing port</strong> — it opens{" "}
              <strong>Developer options</strong> automatically, posts a
              guidance notification right away and searches for 90 s. Open{" "}
              <strong>Wireless debugging → “Pair device with pairing code”</strong>,
              keep that dialog open, pull down the notification shade and tap{" "}
              <strong>Enter port &amp; code</strong> in the “KF32 FPV pairing”
              notification — enter the port from <strong>IP address &amp; Port</strong>{" "}
              followed by the 6-digit <strong>Wi-Fi pairing code</strong> (e.g.{" "}
              <code>38287 646596</code>) to pair without waiting for discovery
              or leaving Settings (once the port is found, just the 6-digit
              code is enough). The port/code fields below are the split-screen
              fallback:
            </p>
            <div className="cmd-row">
              <input
                className="code-input"
                inputMode="numeric"
                maxLength={6}
                placeholder="123456"
                value={pairCode}
                disabled={adbBusy !== null}
                onChange={(e) => setPairCode(e.target.value.replace(/\D/g, ""))}
              />
              <button
                className="chip-btn"
                disabled={!pairPort || pairCode.length !== 6 || adbBusy !== null}
                onClick={() => void runAdbPair()}
              >
                {adbBusy === "pair" ? "Pairing…" : "2. Pair & grant"}
              </button>
              <button
                className="chip-btn"
                disabled={adbBusy !== null}
                onClick={() => void runAdbEnable()}
              >
                {adbBusy === "enable" ? "Enabling… (can take a minute)" : "3. Enable dual Wi-Fi now"}
              </button>
            </div>
            {dualMsg && <p className="hint">{dualMsg}</p>}
          </div>
          <div className="cmd-row">
            <button className="chip-btn" onClick={() => void refreshDiag()}>
              Refresh log
            </button>
            <button
              className="chip-btn"
              onClick={() =>
                void navigator.clipboard?.writeText(diagText).catch(() => undefined)
              }
            >
              Copy log
            </button>
            <button
              className="chip-btn"
              disabled={sharingDiag}
              onClick={() => void shareDiag()}
            >
              {sharingDiag ? "Sharing…" : "Share log"}
            </button>
          </div>
          <pre className="diag-log">{diagText || "(empty)"}</pre>
        </section>
      )}

      <footer className="footer">
        KF32 FPV v0.6.3 · open-source driving app · see docs/PROTOCOL.md
      </footer>
    </div>
  );
}
