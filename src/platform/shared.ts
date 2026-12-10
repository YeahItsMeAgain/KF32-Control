/**
 * Shared helpers for the platform adapters. The packet encoder here
 * mirrors `core/src/protocol.rs` (golden vectors in docs/PROTOCOL.md)
 * so the browser mock speaks exactly what the car would receive.
 *
 * Drive bytes are OFFSET-BINARY (reference app): neutral is 128 for
 * both steer and throttle, full-scale is 255, and there are no
 * sign/magnitude encodings. Emergency stop is a bit-7 (0x80) pulse
 * inside an otherwise neutral packet, not a separate packet shape.
 */

export function clamp(v: number, lo: number, hi: number): number {
  return Math.min(hi, Math.max(lo, v));
}

/**
 * Map normalized axes (-1..=1) to wire bytes, mirroring
 * `DrivePacket::from_axes` in the Rust core:
 * - steerByte: `128 + trunc(steer*127)`, clamped to 1..=255.
 * - throttleByte: `128 + trunc(throttle*127)`, mapped `<=1 -> 0`,
 *   `>255 -> 255` (so full reverse encodes as 0, neutral as 128).
 */
export function axesToBytes(
  throttle: number,
  steer: number,
): { steerByte: number; throttleByte: number } {
  const t = clamp(throttle, -1, 1);
  const s = clamp(steer, -1, 1);
  const steerByte = clamp(128 + Math.trunc(s * 127), 1, 255);
  const throttleRaw = 128 + Math.trunc(t * 127);
  const throttleByte = throttleRaw <= 1 ? 0 : Math.min(255, throttleRaw);
  return { steerByte, throttleByte };
}

/** Encode `[3, 51, steer, throttle, buttons, 136]` in wire order. */
export function encodeWifiCarPacket(steer: number, throttle: number, buttons: number): number[] {
  const s = Math.min(255, Math.max(1, Math.round(steer)));
  const t = Math.min(255, Math.max(0, Math.round(throttle)));
  const b = Math.min(255, Math.max(0, Math.round(buttons)));
  return [3, 51, s, t, b, 136];
}

export function packetHex(bytes: number[]): string {
  return bytes.map((b) => b.toString(16).padStart(2, "0").toUpperCase()).join(" ");
}

export function errorText(err: unknown): string {
  if (err instanceof Error) return err.message;
  return String(err);
}
