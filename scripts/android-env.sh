#!/usr/bin/env bash
# KF32 FPV Android build environment (adapted from PocketLibrary's).
#
# Usage:
#   source scripts/android-env.sh
#   npm run tauri android build -- --apk --target aarch64 --debug
#
# Everything under $HOME (no sudo):
#   JDK 21 (Temurin)  $HOME/tools/jdk-21
#   Android SDK       $HOME/Android/Sdk
#   NDK               $HOME/Android/Sdk/ndk/28.2.13676358
export JAVA_HOME="${JAVA_HOME:-$HOME/tools/jdk-21}"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
export NDK_HOME="${NDK_HOME:-$ANDROID_HOME/ndk/28.2.13676358}"
export ANDROID_NDK_HOME="$NDK_HOME"

ANDROID_CC="$NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android24-clang"
export CC_aarch64_linux_android="${CC_aarch64_linux_android:-$ANDROID_CC}"
export CXX_aarch64_linux_android="${CXX_aarch64_linux_android:-$ANDROID_CC}"
export AR_aarch64_linux_android="${AR_aarch64_linux_android:-$NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-ar}"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="${CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER:-$ANDROID_CC}"
# CARGO_TARGET_DIR is left alone: the env var is respected if set,
# otherwise cargo uses its default per-checkout target dir.
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools:$PATH"

# Release signing (added with the first signed release; debug builds use
# the standard Gradle debug key). Keep keystore + passwords OUTSIDE the repo:
#   KF32FPV_KEYSTORE, KF32FPV_KEYSTORE_PASS, KF32FPV_KEY_ALIAS
