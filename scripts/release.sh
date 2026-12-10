#!/usr/bin/env bash
# Build a signed KF32 FPV release APK and stage it for GitHub Releases.
#
# Simpler than PocketLibrary's release flow adapted here: no updater
# (no latest.json / minisign), no tag/push performed by this script. It
# builds, stages dist-release/KF32FPV-<version>.apk + SHA256SUMS.txt, and
# prints the exact `gh release create` command for a human to run.
#
# Usage:
#   KF32FPV_KEYSTORE=$HOME/.android-keys/kf32fpv-release.jks \
#   KF32FPV_KEYSTORE_PASS=... KF32FPV_KEY_ALIAS=kf32fpv \
#     ./scripts/release.sh
#
# Required environment (the script fails loudly listing anything missing):
#   KF32FPV_KEYSTORE       path to the release keystore; MUST live outside
#                          this repository (never commit a keystore)
#   KF32FPV_KEYSTORE_PASS  store/key password (PKCS12: one password)
#   KF32FPV_KEY_ALIAS      key alias inside the keystore
#
# Gradle release signing is wired in build.gradle.kts (env-driven
# signingConfigs block below the TODO-free surface); debug builds use
# the standard debug key and need none of the variables above.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

die() {
  printf 'release: %s\n' "$*" >&2
  exit 1
}
info() {
  printf '==> %s\n' "$*"
}

# Android toolchain env (JDK/SDK/NDK paths + cross-compile CC/LINKER vars).
# shellcheck source=scripts/android-env.sh
source scripts/android-env.sh

# ---- signing environment ---------------------------------------------------
MISSING=()
for VAR in KF32FPV_KEYSTORE KF32FPV_KEYSTORE_PASS KF32FPV_KEY_ALIAS; do
  [[ -n "${!VAR:-}" ]] || MISSING+=("$VAR")
done
if [[ ${#MISSING[@]} -gt 0 ]]; then
  printf 'release: missing required environment variable(s): %s\n' "${MISSING[*]}" >&2
  printf 'release: set KF32FPV_KEYSTORE, KF32FPV_KEYSTORE_PASS and KF32FPV_KEY_ALIAS;\n' >&2
  printf 'release: the keystore must live OUTSIDE this repository.\n' >&2
  exit 1
fi
export KF32FPV_KEYSTORE KF32FPV_KEYSTORE_PASS KF32FPV_KEY_ALIAS

KEYSTORE_ABS="$(python3 -c 'import os, sys; print(os.path.abspath(sys.argv[1]))' "$KF32FPV_KEYSTORE")"
case "$KEYSTORE_ABS" in
  "$ROOT" | "$ROOT"/*)
    die "keystore is inside the repository ($KEYSTORE_ABS); release keystores must live outside the repo"
    ;;
esac
[[ -f "$KF32FPV_KEYSTORE" ]] || die "keystore not found or not a file: $KF32FPV_KEYSTORE"

GRADLE="src-tauri/gen/android/app/build.gradle.kts"
if ! grep -q 'KF32FPV_KEYSTORE' "$GRADLE" || ! grep -q 'signingConfigs' "$GRADLE"; then
  die "release signing is not wired in $GRADLE (no env-driven signingConfigs block yet); see the header of this script for the block to apply"
fi

for CMD in node npm python3 sha256sum; do
  command -v "$CMD" >/dev/null || die "required command not found: $CMD"
done

# ---- version ---------------------------------------------------------------
VERSION="$(python3 -c 'import json; print(json.load(open("src-tauri/tauri.conf.json"))["version"])')"
[[ "$VERSION" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] \
  || die "src-tauri/tauri.conf.json version $VERSION is not x.y.z"
TAG="v$VERSION"
ASSET="KF32FPV-$VERSION.apk"

info "KF32 FPV $VERSION ($TAG)"

# ---- gate + build ----------------------------------------------------------
info "Running the check gate"
./scripts/check.sh

info "Building the signed release APK"
npm run tauri android build -- --apk --target aarch64 --ci

BUILT_APK="src-tauri/gen/android/app/build/outputs/apk/universal/release/app-universal-release.apk"
if [[ ! -f "$BUILT_APK" ]]; then
  CANDIDATE="$(find src-tauri/gen/android/app/build/outputs/apk/universal/release \
    -maxdepth 1 -name '*-release.apk' ! -name '*-unsigned.apk' -printf '%T@ %p\n' 2>/dev/null \
    | sort -nr | head -n1 | cut -d' ' -f2)"
  [[ -n "$CANDIDATE" && -f "$CANDIDATE" ]] \
    || die "release APK not found at $BUILT_APK (and no other signed *-release.apk nearby); refusing to stage an unsigned APK"
  BUILT_APK="$CANDIDATE"
fi

# ---- stage + checksum --------------------------------------------------------
mkdir -p dist-release
cp "$BUILT_APK" "dist-release/$ASSET"
(cd dist-release && sha256sum "$ASSET" > SHA256SUMS.txt)

info "Staged dist-release/$ASSET ($(stat -c%s "dist-release/$ASSET") bytes)"
info "Wrote dist-release/SHA256SUMS.txt"
cat dist-release/SHA256SUMS.txt

# ---- publish command (printed only; a human runs it) -------------------------
printf '\nTo publish, run this yourself (this script does not call gh, git tag or git push):\n\n'
cat <<EOF
gh release create $TAG \\
  dist-release/$ASSET \\
  dist-release/SHA256SUMS.txt \\
  --title "KF32 FPV $VERSION" \\
  --latest
EOF
