#!/bin/bash
# Build libptts_ffi.so (Gradium Phonon C interface) for arm64-v8a + x86_64 and
# copy it into app/src/main/jniLibs/. Needs: Rust stable, cargo-ndk, Android NDK.
# Upstream: https://github.com/gradium-ai/xn-ptts (MIT OR Apache-2.0) — see NOTICE.md.
set -euo pipefail
XN_VERSION="${XN_VERSION:-v0.9.0}"
WORK="${1:-/tmp/xn-ptts-build}"
export ANDROID_NDK_HOME="${ANDROID_NDK_HOME:?set ANDROID_NDK_HOME to your NDK dir}"
export PATH="$HOME/.cargo/bin:$PATH"

if [ ! -d "$WORK/.git" ]; then
  git clone --filter=blob:none https://github.com/gradium-ai/xn-ptts "$WORK"
fi
cd "$WORK"
git fetch --tags --depth 1 origin tag "$XN_VERSION" || git fetch --tags origin
git checkout "$XN_VERSION"
bash android/build.sh
DEST="$(cd "$(dirname "$0")/.." && pwd)/app/src/main/jniLibs"
mkdir -p "$DEST/arm64-v8a" "$DEST/x86_64"
cp android/jniLibs/arm64-v8a/libptts_ffi.so "$DEST/arm64-v8a/"
cp android/jniLibs/x86_64/libptts_ffi.so "$DEST/x86_64/"
ls -lh "$DEST"/*/libptts_ffi.so
echo "Copied Phonon libs to $DEST"
