#!/usr/bin/env bash
# ---------------------------------------------------------------------------
#  Media Grabber — reproducible build script (Debug or Signed Release)
#  Rust core -> JNI .so -> Gradle APK
#
#  usage:  ./build.sh
#  env:    JAVA_HOME, ANDROID_HOME (+ optional NDK_DIR, CARGO_HOME)
# ---------------------------------------------------------------------------
set -euo pipefail
cd "$(dirname "$0")"

: "${JAVA_HOME:?set JAVA_HOME to a JDK 17}"
: "${ANDROID_HOME:?set ANDROID_HOME to your Android SDK}"
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:${CARGO_HOME:-$HOME/.cargo}/bin:$PATH"

NDK_DIR=${NDK_DIR:-$(ls -d "$ANDROID_HOME"/ndk/* 2>/dev/null | tail -1)}
TOOLCHAIN="$NDK_DIR/toolchains/llvm/prebuilt/linux-x86_64"
ABI_TARGET=aarch64-linux-android

# ---- 1. rust core: tests, then cross-compile -------------------------------
echo "==> [1/4] Rust core"
mkdir -p rustlib/.cargo
cat > rustlib/.cargo/config.toml <<EOF
[target.$ABI_TARGET]
ar = "$TOOLCHAIN/bin/llvm-ar"
linker = "$TOOLCHAIN/bin/aarch64-linux-android30-clang"
rustflags = ["-C", "link-arg=-Wl,-z,max-page-size=16384"]
EOF
( cd rustlib && cargo test --release && cargo build --release --target "$ABI_TARGET" )

mkdir -p app/src/main/jniLibs/arm64-v8a
cp rustlib/target/$ABI_TARGET/release/libgrabber_core.so app/src/main/jniLibs/arm64-v8a/
echo "    libgrabber_core.so $(du -h app/src/main/jniLibs/arm64-v8a/libgrabber_core.so | cut -f1)"

# ---- 2. gradle build -------------------------------------------------------
GRADLE=${GRADLE:-gradle}
VERSION=$(grep -oP 'versionName = "\K[^"]+' app/build.gradle.kts)
CODE=$(grep -oP 'versionCode = \K\d+' app/build.gradle.kts)
mkdir -p dist

if [ -f grabber-release.jks ] && [ -f keystore.properties ]; then
  echo "==> [2/4] Gradle assembleRelease (signed)"
  $GRADLE :app:assembleRelease --no-daemon
  APK=app/build/outputs/apk/release/app-release.apk
  BT=$(ls -d "$ANDROID_HOME"/build-tools/* | tail -1)
  echo "==> [3/4] Verifying signature"
  "$BT/apksigner" verify --print-certs "$APK" | grep -E "SHA-256 digest|Verified using v3" || true
  OUT="dist/MediaGrabber-${VERSION}-vc${CODE}-release.apk"
else
  echo "==> [2/4] Gradle assembleDebug (open-source contributor build)"
  $GRADLE :app:assembleDebug --no-daemon
  APK=app/build/outputs/apk/debug/app-debug.apk
  echo "==> [3/4] Debug APK built (no release keystore configured)"
  OUT="dist/MediaGrabber-${VERSION}-vc${CODE}-debug.apk"
fi

# ---- 4. publish ------------------------------------------------------------
cp "$APK" "$OUT"
echo "==> [4/4] $OUT  ($(du -h "$OUT" | cut -f1))"
echo "    install with: adb install -r \"$OUT\""
