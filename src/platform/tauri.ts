/**
 * Tauri adapter: every platform method forwards to an `invoke` command
 * in `src-tauri/src/lib.rs`.
 */
import { listen } from "@tauri-apps/api/event";

import { axesToBytes, errorText } from "./shared";
import type {
  AdbStatus,
  CarScanResult,
  CarStatus,
  ConnectRequest,
  DriveAxes,
  DualEnableResult,
  DualWifiGuidance,
  InvokeFn,
  PairingDiscovery,
  PairingResult,
  Platform,
  RecordingItem,
  RecordingResult,
} from "./types";

/**
 * Bound a native call so the UI can never wait forever on a stuck invoke
 * (its rejection is what the Diagnostics handlers turn into visible text).
 */
function withTimeout<T>(promise: Promise<T>, ms: number, label: string): Promise<T> {
  return new Promise<T>((resolve, reject) => {
    const timer = window.setTimeout(() => {
      reject(
        new Error(
          `${label} timed out after ${Math.round(ms / 1000)}s — the native plugin did not answer. It may be off or busy; retry in a moment.`,
        ),
      );
    }, ms);
    promise.then(
      (v) => {
        window.clearTimeout(timer);
        resolve(v);
      },
      (e) => {
        window.clearTimeout(timer);
        reject(e);
      },
    );
  });
}

export function createTauriPlatform(invoke: InvokeFn): Platform {
  return {
    async getStatus(): Promise<CarStatus> {
      return invoke<CarStatus>("car_status");
    },
    async connectCar(req: ConnectRequest): Promise<CarStatus> {
      return invoke<CarStatus>("car_connect", {
        ssid: req.ssid,
        host: req.host,
        password: req.password ?? "",
        usePrefix: req.usePrefix ?? false,
        prefix: req.prefix ?? "WIFI-UFO-",
      });
    },
    async scanForCar(): Promise<CarScanResult> {
      return invoke<CarScanResult>("car_scan_for_car");
    },
    async disconnectCar(): Promise<void> {
      await invoke("car_disconnect");
    },
    async setDrive(axes: DriveAxes): Promise<void> {
      const { steerByte, throttleByte } = axesToBytes(axes.throttle, axes.steer);
      await invoke("car_set_drive", {
        steer: steerByte,
        throttle: throttleByte,
        buttons: axes.buttons,
      }).catch((e) => console.warn("car_set_drive", errorText(e)));
    },
    async onCarReplyEvent(
      handler: (kind: "photo" | "record") => void,
    ): Promise<() => void> {
      const unlisten = await listen<string>("car-reply-event", (e) => {
        if (e.payload === "photo" || e.payload === "record") handler(e.payload);
      });
      return unlisten;
    },
    async dualWifiGuidance(): Promise<DualWifiGuidance> {
      return invoke<DualWifiGuidance>("dual_wifi_guidance");
    },
    async adbStatus(): Promise<AdbStatus> {
      return withTimeout(invoke<AdbStatus>("adb_status"), 15_000, "ADB status");
    },
    async discoverPairingPort(): Promise<PairingDiscovery> {
      return withTimeout(
        invoke<PairingDiscovery>("adb_discover_pairing_port"),
        110_000,
        "Finding the pairing port",
      );
    },
    async pairAdb(port: number, code: string): Promise<PairingResult> {
      return withTimeout(
        invoke<PairingResult>("adb_pair", { port, code }),
        75_000,
        "Pairing",
      );
    },
    async enableDualWifi(): Promise<DualEnableResult> {
      // The native routine waits on Wi-Fi/adbd (bounded in Kotlin); this cap
      // is only a backstop so the button always comes back with an explanation.
      return withTimeout(
        invoke<DualEnableResult>("adb_enable_dual_now"),
        240_000,
        "Enabling dual Wi-Fi",
      );
    },
    async openWirelessDebuggingSettings(): Promise<void> {
      // Not swallowed: the caller surfaces failures in Diagnostics text.
      await withTimeout(
        invoke("open_wireless_debugging_settings"),
        10_000,
        "Opening Developer options",
      );
    },
    async openNotificationSettings(): Promise<void> {
      await withTimeout(
        invoke("open_notification_settings"),
        10_000,
        "Opening notification settings",
      );
    },
    async startRelay(host: string): Promise<string> {
      return invoke<string>("car_start_relay", { host });
    },
    async stopRelay(): Promise<void> {
      await invoke("car_stop_relay").catch((e) =>
        console.warn("car_stop_relay", errorText(e)),
      );
    },
    async takePhoto(): Promise<RecordingResult> {
      return invoke<RecordingResult>("car_take_photo");
    },
    async startRecording(): Promise<RecordingResult> {
      return invoke<RecordingResult>("car_start_recording");
    },
    async stopRecording(): Promise<RecordingResult> {
      return invoke<RecordingResult>("car_stop_recording");
    },
    async listRecordings(): Promise<RecordingItem[]> {
      return invoke<RecordingItem[]>("car_list_recordings");
    },
    async readRecordingData(path: string): Promise<string> {
      const r = await invoke<{ dataUrl: string }>("car_read_recording_data", { path });
      return r.dataUrl;
    },
    async shareRecording(path: string, kind: "photo" | "video"): Promise<void> {
      await invoke("car_share_recording", { path, kind });
    },
    async ensureMp4(path: string): Promise<string> {
      const r = await invoke<{ path: string; url: string }>("car_ensure_mp4", { path });
      return r.url;
    },
    async videoThumbnail(path: string): Promise<string> {
      const r = await invoke<{ path: string }>("car_video_thumbnail", { path });
      return r.path;
    },
    async deleteRecording(path: string): Promise<void> {
      await invoke("car_delete_recording", { path });
    },
    async diagnosticsText(): Promise<string> {
      return invoke<string>("diagnostics_text");
    },
    async shareDiagnostics(): Promise<void> {
      await withTimeout(invoke("diagnostics_share"), 20_000, "Sharing diagnostics");
    },
    async logDiagnostic(event: string, message: string): Promise<void> {
      await invoke("diagnostics_append", { event, message }).catch(() => undefined);
    },
  };
}
