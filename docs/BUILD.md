# Build

## Host (desktop/browser dev)

Prereqs: Node 20+, Rust (stable, edition 2021 crates), Tauri 2 host
prerequisites for your OS (webkit2gtk-4.1 on Linux).

```bash
npm ci            # or npm install once, then committed lockfile
./scripts/check.sh
npm run dev       # browser mock UI on http://localhost:1420
npm run tauri dev # desktop shell (mock-grade car features)
```

`scripts/check.sh` runs: `cargo test` for `core/`, `tsc --noEmit`,
and the Vite production build. It does not build Android.

## Android (opt-in)

Mirror PocketLibrary's setup: JDK 21, Android SDK + NDK under
`$HOME` (NDK 28.2.13676358), `rustup target add
aarch64-linux-android`, then:

```bash
source scripts/android-env.sh
npm run tauri android build -- --apk --target aarch64 --debug --ci
```

Debug builds use the standard Gradle debug key. Signed release
builds are env-driven (see CI/CD below); never commit a keystore,
and don't hand-assemble release APKs — use `scripts/release.sh`.

## CI/CD

- **Check workflow** (`.github/workflows/check.yml`): on every push
  and pull request — Node 24 + Rust stable, `npm ci`,
  `./scripts/check.sh` (rustfmt --check, clippy `-D warnings` on
  `core/`, core tests, `tsc --noEmit`, Vite build) and an
  aarch64-linux-android cross-check of the Tauri shell. A
  manual-only `android` job (`workflow_dispatch`) builds a debug
  APK artifact with the full SDK/NDK toolchain.
- **Release workflow** (`.github/workflows/release.yml`): on tag
  `v*.*.*` matching the `package.json` version — decodes the
  release keystore from secrets, runs `scripts/release.sh` (gate +
  signed APK + `SHA256SUMS.txt` staged in `dist-release/`), and
  publishes a GitHub Release. Locally, `scripts/release.sh` does
  the same build/stage and prints the `gh release create` command.
- Required repository secrets for releases:
  - `KF32FPV_KEYSTORE_B64` — `base64 -w0 ~/.android-keys/kf32fpv-release.jks`
  - `KF32FPV_KEYSTORE_PASS` — keystore/key password
  - `KF32FPV_KEY_ALIAS` — key alias (e.g. `kf32fpv`)

  Generate a keystore once with:

  ```bash
  keytool -genkeypair -keystore ~/.android-keys/kf32fpv-release.jks \
    -alias kf32fpv -keyalg RSA -keysize 2048 -validity 10000
  ```

  Keep the keystore and password backed up outside the repo —
  losing them means future signed updates cannot install over
  this release.
- Local pushes use a dedicated SSH deploy key
  (`~/.ssh/kf32_control_github`, `Host kf32-control` in
  `~/.ssh/config`): the public half is registered as a deploy key
  (with write access) on the GitHub repo.

## Layout notes

- You may share a `CARGO_TARGET_DIR` across checkouts if you like
  (e.g. point it at a warm target dir on a fast disk); otherwise cargo's
  default per-checkout `target/` is used.
- The identifier is `io.github.yeahitsmeagain.kf32fpv`; changing it later breaks
  update installs, so treat it as permanent once friends install builds.
