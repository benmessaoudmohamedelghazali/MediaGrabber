# Media Grabber

An open-source, ad-free, zero-tracking Android media downloader powered by **yt-dlp**, **aria2c**, **FFmpeg**, and a **Rust JNI core** — wrapped in a modern **Liquid Glass** UI.

## Features

- **1,800+ Supported Platforms**: YouTube, TikTok, Instagram, X (Twitter), Facebook, Reddit, Vimeo, SoundCloud, Twitch, and direct media URLs.
- **Liquid Glass UI & UX**:
  - Edge-to-edge translucent system bars over a subtle ambient aurora backdrop.
  - GPU `RenderEffect` backdrop blur on Android 12+ (API 31+) with graceful frosted glass fallback on Android 10/11 (API 29/30).
  - Tactile spring press physics (`OvershootInterpolator`) and haptic feedback on all interactive pills and cards.
  - Smart clipboard detection banner ("Link detected on clipboard · Grab →") and one-tap Share Sheet / "Open with" integration.
- **Turbo Download Engine (Rust + aria2c)**:
  - Rust JNI planner (`grabber_core`) dynamically splits the connection budget across 1–10 parallel downloads.
  - `aria2c` configured with `1M` min-split-size, up to 16 parallel HTTP connections per server, geometric piece selection (`--stream-piece-selector=geom`), HTTP pipelining, and async DNS.
  - Instant metadata previews via `FastMetaProbe` (oEmbed + OpenGraph) in ~200–350 ms while `yt-dlp` extracts full format ladders in the background.
  - Built-in Engine Speed Test (`Settings → Speed test`) to benchmark `aria2c` vs. `yt-dlp` native fragmented downloading.
- **Batch & Playlist Power Tools**:
  - Flat playlist listing with bulk selection, per-item quality, or one-tap batch download.
  - Local batch file importer (`.m3u`, `.m3u8`, `.csv`, `.txt`) parsed by the Rust core.
- **100% On-Device & Private**: No external servers, no ads, no analytics, no tracking SDKs.

## Architecture

```
app/src/main/java/com/mediahub/grabber/
├── MainActivity.kt              # Home, smart clipboard banner, batch importer, queue tabs
├── PickActivity.kt              # Instant quality picker with FastMetaProbe + background refine
├── PlaylistActivity.kt          # Flat playlist viewer + bulk selection
├── SettingsActivity.kt          # Destination folder (SAF), parallelism (1–10), speed test
├── DownloadService.kt           # Foreground service with throttled notifications & retry
├── JobQueue.kt                  # Reactive StateFlow queue + async AtomicFile persistence
├── Ytdlp.kt                     # Split core/media initialization for bundled CPython/yt-dlp
├── Native.kt                    # JNI bridge to Rust core + Kotlin fallback
├── engine/
│   └── FastMetaProbe.kt         # Platform detection + lightweight oEmbed/OpenGraph probe
└── ui/
    └── LiquidGlass.kt           # Edge-to-edge insets, API 31+ RenderEffect blur, spring physics

rustlib/src/
├── lib.rs                       # Rust JNI download/info/list planner + unit tests
└── batch.rs                     # M3U / CSV / TXT batch playlist parser + unit tests
```

## Building from Source

### Prerequisites

- **JDK 17**
- **Android SDK** (Platform 34, Build-Tools 34.0.0, NDK 27)
- **Rust** (`rustup target add aarch64-linux-android`)
- **Gradle 8.7+**

### Quick Build (Debug)

```bash
export JAVA_HOME=/path/to/jdk-17
export ANDROID_HOME=/path/to/android-sdk
export CARGO_HOME=~/.cargo

chmod +x build.sh
./build.sh
```

Without a release keystore, `./build.sh` automatically builds a debug APK at `dist/MediaGrabber-2.0.0-vc21-debug.apk`.

### Signed Release Build

1. Copy `keystore.properties.example` to `keystore.properties` and fill in your keystore path and passwords (never commit `keystore.properties` or `*.jks`).
2. Optionally copy `support.properties.example` to `support.properties` if you want to configure maintainer support links.
3. Run `./build.sh` to produce a signed v1/v2/v3 release APK in `dist/`.

## Running Tests

```bash
# Rust core unit tests
cd rustlib && cargo test

# Android JVM unit tests
gradle :app:testDebugUnitTest
```

## License

Released under the [MIT License](LICENSE).
