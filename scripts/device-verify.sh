#!/usr/bin/env bash
# KF32 FPV on-device verification harness (host side, drives ADB).
#
# Usage:
#   scripts/device-verify.sh [path-to-apk]
#
# Default APK:
#   src-tauri/gen/android/app/build/outputs/apk/universal/debug/app-universal-debug.apk
# This script never builds Android itself (a parallel session may be
# editing Rust/TS and building concurrently). It installs an existing
# APK, launches the app, captures screenshots of the main / Diagnostics /
# Settings screens, dumps a filtered logcat, and (best-effort) pulls the
# app diagnostics log. It does NOT attempt car connection or pairing
# flows that need the physical car or system dialogs.
#
# Outputs go to verification/<timestamp>-*.png|txt (gitignored).
#
# Environment overrides:
#   ADB                       path to adb binary
#                             (default: $HOME/Android/Sdk/platform-tools/adb
#                              if present, else `adb` from PATH)
#   APK                       APK path (arg 1 wins over this)
#   VERIFY_DIR                output dir (default: verification/)
#   KF32_PACKAGE              app id (default: io.github.yeahitsmeagain.kf32fpv)
#   KF32_WAIT_SEC             seconds to poll for a device (default: 30)
#   KF32_LAUNCH_WAIT        seconds to wait after launch (default: 4)
#   KF32_TAP_DIAGNOSTICS      absolute "x,y" tap override for Diagnostics
#   KF32_TAP_SETTINGS         absolute "x,y" tap override for Settings
#
# Exit code: 0 = all required steps passed, 1 = a required step failed
# (the failing step prints the exact next action). Log-pull failures are
# warnings only.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

PACKAGE="${KF32_PACKAGE:-io.github.yeahitsmeagain.kf32fpv}"
DEFAULT_APK="src-tauri/gen/android/app/build/outputs/apk/universal/debug/app-universal-debug.apk"
VERIFY_DIR="${VERIFY_DIR:-verification}"
WAIT_SEC="${KF32_WAIT_SEC:-30}"
LAUNCH_WAIT="${KF32_LAUNCH_WAIT:-4}"
TS="$(date +%Y%m%d-%H%M%S)"
FAILURES=0

usage() {
  sed -n '2,40p' "$0" | sed 's/^# \{0,1\}//'
}

pass() { printf 'PASS  %s\n' "$1"; }
warn() { printf 'WARN  %s\n' "$1"; }
fail() {
  printf 'FAIL  %s\n' "$1"
  FAILURES=$((FAILURES + 1))
}

APK_ARG=""
for arg in "$@"; do
  case "$arg" in
    -h|--help) usage; exit 0 ;;
    *) [ -z "$APK_ARG" ] && APK_ARG="$arg" ;;
  esac
done
APK="${APK_ARG:-${APK:-$DEFAULT_APK}}"

# ---- Resolve adb ---------------------------------------------------------
pick_adb() {
  if [ -n "${ADB:-}" ]; then printf '%s' "$ADB"; return; fi
  if [ -x "$HOME/Android/Sdk/platform-tools/adb" ]; then
    printf '%s' "$HOME/Android/Sdk/platform-tools/adb"; return
  fi
  command -v adb 2>/dev/null || true
}
ADB_BIN="$(pick_adb)"
if [ -z "$ADB_BIN" ] || [ ! -x "$ADB_BIN" ]; then
  echo "FAIL  adb not found (set ADB=<path-to-adb>)" >&2
  exit 1
fi
pass "adb: $ADB_BIN"

adb() { "$ADB_BIN" "$@"; }

# ---- Helpers -------------------------------------------------------------
any_device() {
  # Echo first attached device serial (state=device), or nothing.
  adb devices 2>/dev/null | awk '$2=="device" {print $1; exit}'
}

mdns_connect_addr() {
  # Echo first _adb-tls-connect host:port from `adb mdns services`, or nothing.
  adb mdns services 2>/dev/null \
    | awk '$0 ~ /_adb-tls-connect/ {print $NF; exit}'
}

blocked_instructions() {
  cat <<'EOF'
BLOCKED: no device found via ADB.
On the phone, turn Wireless debugging ON:
  Settings -> About phone -> tap "MIUI version"/build number 7 times
  (Developer options enabled) -> Settings -> Additional settings ->
  Developer options -> Wireless debugging -> ON.
Then re-run this script. Pairing persists from the first pairing, so no
pairing code is needed; this script discovers the _adb-tls-connect
address via `adb mdns services` and connects automatically.
EOF
}

# Centre tap for a UI label via uiautomator dump ("x,y" on stdout), or nothing.
# May come up empty on WebView-only screens; caller falls back to fractions.
tap_for_label() {
  local label="$1" dump="/sdcard/kf32-window-dump.xml" tmp
  tmp="$(mktemp)"
  if adb shell uiautomator dump "$dump" >/dev/null 2>&1 \
     && adb exec-out cat "$dump" >"$tmp" 2>/dev/null \
     && [ -s "$tmp" ] && command -v python3 >/dev/null 2>&1; then
    python3 - "$tmp" "$label" <<'PY'
import re, sys
data = open(sys.argv[1], encoding="utf-8", errors="replace").read()
label = sys.argv[2]
m = re.search(
    r'(?:text|content-desc)="' + re.escape(label) + r'"[^>]*?'
    r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', data)
if m:
    x1, y1, x2, y2 = (int(v) for v in m.groups())
    print(f"{(x1 + x2) // 2},{(y1 + y2) // 2}")
PY
  fi
  rm -f "$tmp"
}

# Fractional fallback (fx,fy of wm size). Top-right chip buttons:
# Settings is left of Diagnostics, both in the top bar.
tap_frac() {
  local fx="$1" fy="$2" size w h
  size="$(adb shell wm size 2>/dev/null | tail -n1 | tr -d '\r')"
  w="${size##*:}"; w="${w%%x*}"
  h="${size##*x}"
  if [ -n "$w" ] && [ -n "$h" ]; then
    awk -v w="$w" -v h="$h" -v fx="$fx" -v fy="$fy" \
      'BEGIN {printf "%d,%d", w*fx, h*fy}'
  fi
}

resolve_tap() {
  # resolve_tap <label> <env-override> <fx> <fy>
  local label="$1" override="$2" fx="$3" fy="$4" coords=""
  if [ -n "$override" ]; then
    printf '%s' "$override"; return
  fi
  coords="$(tap_for_label "$label")"
  if [ -z "$coords" ]; then
    coords="$(tap_frac "$fx" "$fy")"
    warn "no uiautomator bounds for '$label'; using fractional tap $coords (override with KF32_TAP_${label^^} if wrong)"
  fi
  printf '%s' "$coords"
}

screencap() {
  local out="$1"
  if adb exec-out screencap -p >"$out" 2>/dev/null && [ -s "$out" ]; then
    pass "screenshot: $out"
  else
    fail "screencap to $out (device screen locked/off?). Unlock the phone and re-run."
    return 1
  fi
}

# ---- 1. APK exists + badging ---------------------------------------------
if [ ! -f "$APK" ]; then
  fail "APK not found: $APK"
  echo "      Build it first (do not race a parallel session), e.g.:"
  echo "      source scripts/android-env.sh && npm run tauri android build -- --apk --target aarch64 --debug" >&2
  exit 1
fi
pass "APK exists: $APK ($(du -h "$APK" | cut -f1))"

AAPT=""
for cand in "$HOME/Android/Sdk/build-tools/36.0.0/aapt" "$HOME/Android/Sdk/build-tools"/*/aapt; do
  [ -x "$cand" ] && { AAPT="$cand"; break; }
done
if [ -n "$AAPT" ]; then
  pkg_line="$("$AAPT" dump badging "$APK" 2>/dev/null | head -n1 || true)"
  case "$pkg_line" in
    *"name='$PACKAGE'"*)
      pass "APK badging applicationId = $PACKAGE" ;;
    *)
      fail "APK badging mismatch, expected name='$PACKAGE', got: ${pkg_line:-<aapt failed>}"
      echo "      Rebuild the APK for package $PACKAGE and re-run." >&2
      exit 1 ;;
  esac
else
  warn "aapt not found under ~/Android/Sdk/build-tools; skipping badging check"
fi

# ---- 2. Discover device (poll mdns + devices) -----------------------------
mkdir -p "$VERIFY_DIR"
DEVICE=""
deadline=$(( $(date +%s) + WAIT_SEC ))
while :; do
  DEVICE="$(any_device)"
  [ -n "$DEVICE" ] && break
  addr="$(mdns_connect_addr)"
  if [ -n "$addr" ]; then
    printf 'INFO  found _adb-tls-connect service at %s; connecting...\n' "$addr"
    adb connect "$addr" >/dev/null 2>&1 || true
    sleep 2
    DEVICE="$(any_device)"
    [ -n "$DEVICE" ] && break
  fi
  [ "$(date +%s)" -ge "$deadline" ] && break
  printf 'INFO  no device yet; polling again in 5s (mdns + devices)...\n'
  sleep 5
done

if [ -z "$DEVICE" ]; then
  fail "no ADB device found after ${WAIT_SEC}s (try KF32_WAIT_SEC=120)"
  blocked_instructions >&2
  exit 1
fi
pass "device connected: $DEVICE"
adb devices -l | sed 's/^/      /'

# ---- 3. Install + launch ---------------------------------------------------
if adb install -r "$APK" >"$VERIFY_DIR/$TS-install.txt" 2>&1; then
  pass "adb install -r (log: $VERIFY_DIR/$TS-install.txt)"
else
  fail "adb install -r failed (see $VERIFY_DIR/$TS-install.txt)"
  cat "$VERIFY_DIR/$TS-install.txt" >&2
  exit 1
fi

adb logcat -c >/dev/null 2>&1 || true
if adb shell am start -n "$PACKAGE/.MainActivity" >/dev/null 2>&1; then
  pass "launched $PACKAGE/.MainActivity"
else
  fail "am start -n $PACKAGE/.MainActivity failed"
  exit 1
fi
sleep "$LAUNCH_WAIT"

# ---- 4. Screenshots: main -> Diagnostics -> Settings ----------------------
screencap "$VERIFY_DIR/$TS-main.png" || true

coords="$(resolve_tap Diagnostics "${KF32_TAP_DIAGNOSTICS:-}" 0.96 0.045)"
if [ -n "$coords" ]; then
  adb shell input tap "${coords%%,*}" "${coords##*,}" >/dev/null 2>&1 || true
  pass "tapped Diagnostics at $coords"
else
  warn "could not resolve a Diagnostics tap point; skipping (set KF32_TAP_DIAGNOSTICS=x,y)"
fi
sleep 2
screencap "$VERIFY_DIR/$TS-diagnostics.png" || true

coords="$(resolve_tap Settings "${KF32_TAP_SETTINGS:-}" 0.875 0.045)"
if [ -n "$coords" ]; then
  adb shell input tap "${coords%%,*}" "${coords##*,}" >/dev/null 2>&1 || true
  pass "tapped Settings at $coords"
else
  warn "could not resolve a Settings tap point; skipping (set KF32_TAP_SETTINGS=x,y)"
fi
sleep 2
screencap "$VERIFY_DIR/$TS-settings.png" || true

# ---- 5. Logcat ---------------------------------------------------------------
LOG_OUT="$VERIFY_DIR/$TS-logcat.txt"
if adb logcat -d 2>/dev/null | grep -E 'KF32|kf32|AndroidRuntime|chromium|FATAL EXCEPTION|tauri' >"$LOG_OUT"; then
  pass "logcat filtered -> $LOG_OUT ($(wc -l <"$LOG_OUT") lines)"
else
  warn "logcat filter matched nothing; saving raw tail instead"
  adb logcat -d 2>/dev/null | tail -n 300 >"$LOG_OUT" || true
  pass "logcat raw tail -> $LOG_OUT ($(wc -l <"$LOG_OUT") lines)"
fi

# ---- 6. Pull diagnostics logs (best effort) ----------------------------------
PULL_DIR="$VERIFY_DIR/$TS-app-files"
mkdir -p "$PULL_DIR"
pulled_any=0
for rel in "files/logs/kf32-diagnostics.log" "files/kf32-diagnostics.log" \
           "files/logs/kf32.log" "files/kf32.log"; do
  base="$(basename "$rel")"
  if adb exec-out run-as "$PACKAGE" cat "$rel" >"$PULL_DIR/$base" 2>/dev/null \
     && [ -s "$PULL_DIR/$base" ]; then
    pass "pulled $rel -> $PULL_DIR/$base"
    pulled_any=1
  else
    rm -f "$PULL_DIR/$base"
  fi
done
ext="/sdcard/Android/data/$PACKAGE/files"
if adb shell "ls -d $ext >/dev/null 2>&1"; then
  if adb pull "$ext" "$PULL_DIR/external-files" >/dev/null 2>&1; then
    pass "pulled external files $ext -> $PULL_DIR/external-files"
    pulled_any=1
  fi
fi
if [ "$pulled_any" -eq 0 ]; then
  warn "no app diagnostics log pulled (debuggable build should allow run-as; checked files/ layouts + external files). Listing files/ for the record:"
  adb shell run-as "$PACKAGE" ls -R files 2>&1 | sed 's/^/      /' || true
  rmdir "$PULL_DIR" 2>/dev/null || true
fi

# ---- Summary -------------------------------------------------------------------
echo "=================================================================="
if [ "$FAILURES" -eq 0 ]; then
  echo "device-verify: PASS (artifacts in $VERIFY_DIR/, prefix $TS-)"
  echo "Next: open the *-main/-diagnostics/-settings.png screenshots and"
  echo "check for overlap/clipping/text under system bars, then read $LOG_OUT."
else
  echo "device-verify: FAIL ($FAILURES step(s) failed; artifacts in $VERIFY_DIR/, prefix $TS-)"
  exit 1
fi
