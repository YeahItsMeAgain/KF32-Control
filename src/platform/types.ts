/**
 * The platform seam contract — the only place UI talks to native.
 * Mirrors PocketLibrary: types here, Tauri adapter in `tauri.ts`,
 * browser mock in `mock/`.
 */

export type InvokeFn = <T>(cmd: string, args?: Record<string, unknown>) => Promise<T>;

/** Normalized drive axes, -1..=1. `throttle` forward+, `steer` right+. */
export interface DriveAxes {
  throttle: number;
  steer: number;
  /** Raw button bitmask passed through to the packet (bench-mapped later). */
  buttons: number;
}

export interface ConnectRequest {
  ssid: string;
  host: string;
  /** Blank = open network (usual for WIFI-UFO-*). */
  password?: string;
  /** Auto-discovery: match any AP whose SSID starts with `prefix`. */
  usePrefix?: boolean;
  prefix?: string;
}

export interface CarScanResult {
  found: boolean;
  ssid: string;
  bssid?: string;
  level?: number;
  frequency?: number;
  capabilities?: string;
  totalResults?: number;
  detail: string;
}

export interface CarStatus {
  connected: boolean;
  /** True when the Android plugin is live (vs desktop/mock). */
  androidPlugin: boolean;
  /** Empirical dual-Wi-Fi result; null = unknown/not tested yet. */
  dualWifi: boolean | null;
  /** Whether the previous default network (home) stayed default. */
  defaultPreserved: boolean | null;
  moduleId: number | null;
  platform: string;
  detail: string;
  relayUrl?: string | null;
  relayInfo?: string;
  interfaceName?: string | null;
}

export interface AdbStatus {
  pairedKeys: boolean;
  secureSettingsGranted: boolean;
  wirelessDebuggingOn: boolean;
  detail: string;
}

export interface PairingDiscovery {
  port: number;
  detail: string;
  /** True when the high-priority pairing prompt notification was posted. */
  notificationPosted?: boolean;
  /** True when notifications/permission blocked posting the prompt. */
  notificationsBlocked?: boolean;
}

export interface PairingResult {
  paired: boolean;
  granted: boolean;
  detail: string;
}

export interface DualEnableResult {
  overlayApplied: boolean;
  paired: boolean;
  secureSettingsGranted: boolean;
  detail: string;
}

export interface DualWifiGuidance {
  command: string;
  detail: string;
}

/** Result of a photo capture or a recording start/stop. */
export interface RecordingResult {
  path: string;
  frames?: number;
  bytes?: number;
}

export interface RecordingItem {
  path: string;
  name: string;
  kind: "photo" | "video";
  bytes: number;
  modifiedMs: number;
}

export interface Platform {
  getStatus(): Promise<CarStatus>;
  connectCar(req: ConnectRequest): Promise<CarStatus>;
  /** Best-effort scan for known car-AP SSID prefixes (WIFI-UFO-*, …). */
  scanForCar(): Promise<CarScanResult>;
  disconnectCar(): Promise<void>;
  /** Send one drive state (already rate-limited by the caller loop). */
  setDrive(axes: DriveAxes): Promise<void>;
  /**
   * Subscribe to car-button reply events (`'M'` photo / `'X'` record
   * from the module). Resolves to an unsubscribe function.
   */
  onCarReplyEvent(handler: (kind: "photo" | "record") => void): Promise<() => void>;
  dualWifiGuidance(): Promise<DualWifiGuidance>;
  // --- self-ADB dual-Wi-Fi enablement (Android plugin; simulated in mock) ---
  adbStatus(): Promise<AdbStatus>;
  discoverPairingPort(): Promise<PairingDiscovery>;
  pairAdb(port: number, code: string): Promise<PairingResult>;
  enableDualWifi(): Promise<DualEnableResult>;
  openWirelessDebuggingSettings(): Promise<void>;
  openNotificationSettings(): Promise<void>;
  // --- video relay ---
  startRelay(host: string): Promise<string>;
  stopRelay(): Promise<void>;
  // --- recording (relay JPEG frames: JPG photos, MJPEG AVI video) ---
  takePhoto(): Promise<RecordingResult>;
  startRecording(): Promise<RecordingResult>;
  stopRecording(): Promise<RecordingResult>;
  listRecordings(): Promise<RecordingItem[]>;
  /** Data URL for a photo preview (photos only). */
  readRecordingData(path: string): Promise<string>;
  shareRecording(path: string, kind: "photo" | "video"): Promise<void>;
  /** Resolve a recording to a playable MP4 URL (converting AVI once, cached). */
  ensureMp4(path: string): Promise<string>;
  /** Extract (once, cached) a JPEG preview frame for a video. Returns its path. */
  videoThumbnail(path: string): Promise<string>;
  deleteRecording(path: string): Promise<void>;
  diagnosticsText(): Promise<string>;
  /** Open the Android share sheet with the diagnostics log as a text file. */
  shareDiagnostics(): Promise<void>;
  logDiagnostic(event: string, message: string): Promise<void>;
}
