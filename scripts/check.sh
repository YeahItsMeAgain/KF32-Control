#!/usr/bin/env bash
# The one gate for host builds (Android build is opt-in, see docs/BUILD.md).
set -euo pipefail
cd "$(dirname "$0")/.."

echo "== Rust fmt =="
cargo fmt --manifest-path core/Cargo.toml --check
cargo fmt --manifest-path src-tauri/Cargo.toml --check

echo "== Rust clippy (core) =="
cargo clippy --manifest-path core/Cargo.toml --all-targets -- -D warnings

echo "== Rust core tests =="
cargo test --manifest-path core/Cargo.toml

echo "== TypeScript =="
./node_modules/.bin/tsc --noEmit

echo "== Frontend build =="
npm run build

echo "check: OK"
