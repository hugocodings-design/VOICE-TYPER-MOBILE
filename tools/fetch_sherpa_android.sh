#!/usr/bin/env bash
# Natural voices on the phone (Supertonic 3, « Lecture » tab) run on sherpa-onnx. Its Android native libraries are
# not in the repo: this script downloads the official release (Apache-2.0) and copies the .so files for our two ABIs
# into app/src/main/jniLibs (ignored by git). Run by CI before the APK; run it once before a local build too.
# The Kotlin API (app/src/main/java/com/k2fsa/sherpa/onnx/Tts.kt) is the same version's file, unchanged.
set -euo pipefail
VERSION="1.13.8"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OUT="$ROOT/app/src/main/jniLibs"
if [ -f "$OUT/arm64-v8a/libsherpa-onnx-jni.so" ] && [ -f "$OUT/.sherpa-$VERSION" ]; then
  echo "sherpa-onnx $VERSION already there"; exit 0
fi
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
URL="https://github.com/k2-fsa/sherpa-onnx/releases/download/v$VERSION/sherpa-onnx-v$VERSION-android.tar.bz2"
echo "Downloading $URL"
curl -fsSL --retry 3 -o "$TMP/sherpa.tar.bz2" "$URL"
tar -xjf "$TMP/sherpa.tar.bz2" -C "$TMP"
for ABI in arm64-v8a armeabi-v7a; do
  SRC="$(find "$TMP" -type d -name "$ABI" | head -1)"
  [ -n "$SRC" ] || { echo "no $ABI in the archive"; exit 1; }
  mkdir -p "$OUT/$ABI"
  # libc++_shared.so comes from the NDK with Whisper's build: never two copies
  find "$SRC" -maxdepth 1 -name '*.so' ! -name 'libc++_shared.so' -exec cp {} "$OUT/$ABI/" \;
  ls -1 "$OUT/$ABI"
done
[ -f "$OUT/arm64-v8a/libsherpa-onnx-jni.so" ] || { echo "libsherpa-onnx-jni.so missing"; exit 1; }
touch "$OUT/.sherpa-$VERSION"
