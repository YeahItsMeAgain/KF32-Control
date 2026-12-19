/**
 * Browser mock: a simulated car so the driving UI develops and demos
 * with no phone/car attached. Mimics the wifi-car module (id 5, 480p)
 * and logs every packet it would have sent.
 */
import { axesToBytes, encodeWifiCarPacket, packetHex } from "../shared";
import type {
  AdbStatus,
  CarScanResult,
  CarStatus,
  ConnectRequest,
  DriveAxes,
  DualEnableResult,
  DualWifiGuidance,
  PairingDiscovery,
  PairingResult,
  Platform,
  RecordingItem,
  RecordingResult,
} from "../types";

const DUAL_WIFI_COMMAND =
  "adb shell cmd wifi force-overlay-config-value bool config_wifiMultiStaLocalOnlyConcurrencyEnabled enabled true";

export function createMockPlatform(): Platform {
  let connected = false;
  let paired = false;
  let granted = false;
  let lastPacket = "";
  let mockRecording = false;
  let recPath = "";
  let recStartedAt = 0;
  let photoSeq = 0;
  const lines: string[] = [
    "[mock] KF32 FPV mock platform ready (browser). Connect to simulate a car.",
  ];

  const note = (msg: string) => {
    const line = `[mock] ${msg}`;
    lines.push(line);
    if (lines.length > 4000) lines.splice(0, lines.length - 4000);
  };

  const status = (detail: string): CarStatus => ({
    connected,
    androidPlugin: false,
    dualWifi: connected ? true : null,
    defaultPreserved: connected ? true : null,
    moduleId: connected ? 5 : null,
    platform: "mock",
    detail,
  });

  return {
    async getStatus(): Promise<CarStatus> {
      return status(connected ? "Mock car connected (simulated)." : "Mock: not connected.");
    },
    async connectCar(req: ConnectRequest): Promise<CarStatus> {
      connected = true;
      note(`connect ssid=${req.ssid} host=${req.host} (simulated)`);
      note("heartbeat 01 01 -> module reply 05 02 00 00 00 (id 5, wifi-car 480p)");
      return status(`Mock-connected to ${req.ssid} @ ${req.host}`);
    },
    async scanForCar(): Promise<CarScanResult> {
      note("scanForCar (simulated) -> WIFI-UFO-123456");
      return {
        found: true,
        ssid: "WIFI-UFO-123456",
        bssid: "02:00:00:00:00:00",
        level: -40,
        frequency: 2412,
        capabilities: "[ESS]",
        totalResults: 12,
        detail: "Mock: found WIFI-UFO-123456 (-40 dBm)",
      };
    },
    async disconnectCar(): Promise<void> {
      connected = false;
      mockRecording = false;
      note("disconnect (simulated): sent CONTROL_OFF 08 01");
    },
    async setDrive(axes: DriveAxes): Promise<void> {
      if (!connected) return;
      const { steerByte, throttleByte } = axesToBytes(axes.throttle, axes.steer);
      const hex = packetHex(encodeWifiCarPacket(steerByte, throttleByte, axes.buttons));
      if (hex !== lastPacket) {
        lastPacket = hex;
        note(`drive ${hex}`);
      }
    },
    async onCarReplyEvent(): Promise<() => void> {
      // Simulated platform never emits car-button events.
      return () => undefined;
    },
    async dualWifiGuidance(): Promise<DualWifiGuidance> {
      return {
        command: DUAL_WIFI_COMMAND,
        detail:
          "On devices where dual Wi-Fi is overlay-disabled (verified on POCO X8 Pro/HyperOS), " +
          "run the command once after each reboot via adb shell. " +
          "The car then lands on secondary wlan1 while home Wi-Fi stays default. " +
          "In-app self-ADB automation is documented in docs/ANDROID_PLATFORM.md.",
      };
    },
    async adbStatus(): Promise<AdbStatus> {
      return {
        pairedKeys: paired,
        secureSettingsGranted: granted,
        wirelessDebuggingOn: paired,
        detail: "mock",
      };
    },
    async discoverPairingPort(): Promise<PairingDiscovery> {
      note("discoverPairingPort (simulated) -> 43421");
      return {
        port: 43421,
        detail: "Mock pairing port found. Keep the Settings pairing dialog open and enter its code below.",
        notificationPosted: true,
        notificationsBlocked: false,
      };
    },
    async pairAdb(port: number, code: string): Promise<PairingResult> {
      paired = code.trim().length === 6;
      granted = paired;
      note(`pairAdb port=${port} paired=${paired} granted=${granted} (simulated)`);
      return {
        paired,
        granted,
        detail: paired
          ? "Mock-paired and self-granted."
          : "Mock pairing failed: code must be 6 digits.",
      };
    },
    async enableDualWifi(): Promise<DualEnableResult> {
      note("enableDualWifi (simulated) overlay applied");
      return {
        overlayApplied: paired,
        paired,
        secureSettingsGranted: granted,
        detail: paired
          ? "Mock: dual Wi-Fi overlay applied."
          : "Mock: pair first, then enable.",
      };
    },
    async openWirelessDebuggingSettings(): Promise<void> {
      note("openWirelessDebuggingSettings (simulated no-op in browser)");
    },
    async openNotificationSettings(): Promise<void> {
      note("openNotificationSettings (simulated no-op in browser)");
    },
    async startRelay(_host: string): Promise<string> {
      note(`startRelay host=${_host} (simulated, no video)`);
      return "";
    },
    async stopRelay(): Promise<void> {
      note("stopRelay (simulated)");
    },
    async takePhoto(): Promise<RecordingResult> {
      photoSeq += 1;
      const path = `/mock/recordings/JPG_${Date.now()}_${photoSeq}.jpg`;
      const bytes = 18432 + photoSeq * 512;
      note(`takePhoto (simulated) -> ${path} (${bytes} bytes)`);
      return { path, bytes };
    },
    async startRecording(): Promise<RecordingResult> {
      mockRecording = true;
      recStartedAt = Date.now();
      recPath = `/mock/recordings/REC_${recStartedAt}.avi`;
      note(`startRecording (simulated) -> ${recPath}`);
      return { path: recPath };
    },
    async stopRecording(): Promise<RecordingResult> {
      const secs = mockRecording ? Math.max(0, (Date.now() - recStartedAt) / 1000) : 0;
      const frames = mockRecording ? Math.max(1, Math.round(secs * 20)) : 0;
      const bytes = frames * 15000;
      const path = recPath || `/mock/recordings/REC_${Date.now()}.avi`;
      note(`stopRecording (simulated) -> ${path} (${frames} frames, ${bytes} bytes)`);
      mockRecording = false;
      recPath = "";
      return { path, frames, bytes };
    },
    async listRecordings(): Promise<RecordingItem[]> {
      note("listRecordings (simulated)");
      const now = Date.now();
      return [
        {
          path: "/mock/recordings/REC_1.avi",
          name: "REC_1.avi",
          kind: "video",
          bytes: 512000,
          modifiedMs: now - 60000,
        },
        {
          path: "/mock/recordings/JPG_1.jpg",
          name: "JPG_1.jpg",
          kind: "photo",
          bytes: 18432,
          modifiedMs: now - 120000,
        },
      ];
    },
    async readRecordingData(_path: string): Promise<string> {
      // Gradient stand-in frame for simulated thumbnails.
      return "data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' width='640' height='352'%3E%3Cdefs%3E%3ClinearGradient id='g' x1='0' y1='0' x2='1' y2='1'%3E%3Cstop offset='0' stop-color='%235FA88F'/%3E%3Cstop offset='1' stop-color='%23B48A4C'/%3E%3C/linearGradient%3E%3C/defs%3E%3Crect width='640' height='352' fill='url(%23g)'/%3E%3C/svg%3E";
    },
    async shareRecording(path: string, kind: "photo" | "video"): Promise<void> {
      note(`shareRecording (simulated) ${kind} ${path}`);
    },
    async ensureMp4(path: string): Promise<string> {
      const mp4 = path.replace(/\.avi$/i, ".mp4");
      note(`ensureMp4 (simulated) ${path} -> ${mp4}`);
      return mp4;
    },
    async videoThumbnail(path: string): Promise<string> {
      const thumb = path.replace(/\.(avi|mp4)$/i, ".thumb.jpg");
      note(`videoThumbnail (simulated) ${path} -> ${thumb}`);
      return thumb;
    },
    async deleteRecording(path: string): Promise<void> {
      note(`deleteRecording (simulated) ${path}`);
    },
    async diagnosticsText(): Promise<string> {
      return lines.join("\n");
    },
    async shareDiagnostics(): Promise<void> {
      note("shareDiagnostics (simulated) diagnostics log as text");
    },
    async logDiagnostic(event: string, message: string): Promise<void> {
      note(`${event} ${message}`);
    },
  };
}
