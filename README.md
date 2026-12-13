<div align="center">

<img src="docs/assets/hero.png" alt="Media Grabber — Liquid Glass media downloader" width="100%" />

# Media Grabber

**Grab anything. Keep everything. Own your media.**

An open-source, ad-free, zero-tracking Android downloader powered by **yt-dlp**, **aria2c**, **FFmpeg**, and a **Rust JNI core** — wrapped in a modern **Liquid Glass** UI.

[![CI](https://img.shields.io/github/actions/workflow/status/benmessaoudmohamedelghazali/MediaGrabber/android-ci.yml?branch=main&style=flat-square&logo=githubactions&logoColor=white&label=CI)](https://github.com/benmessaoudmohamedelghazali/MediaGrabber/actions/workflows/android-ci.yml)
[![Release](https://img.shields.io/github/v/release/benmessaoudmohamedelghazali/MediaGrabber?style=flat-square&logo=github&label=release)](https://github.com/benmessaoudmohamedelghazali/MediaGrabber/releases/latest)
[![Downloads](https://img.shields.io/github/downloads/benmessaoudmohamedelghazali/MediaGrabber/total?style=flat-square&logo=github&label=downloads)](https://github.com/benmessaoudmohamedelghazali/MediaGrabber/releases)
[![Android 10+](https://img.shields.io/badge/Android-10%2B-34D399?style=flat-square&logo=android&logoColor=white)](#install)
[![Kotlin](https://img.shields.io/badge/Kotlin-1.9-4F8CFF?style=flat-square&logo=kotlin&logoColor=white)](#tech-stack)
[![Rust](https://img.shields.io/badge/Rust-JNI-DEA584?style=flat-square&logo=rust&logoColor=white)](#tech-stack)
[![License: MIT](https://img.shields.io/github/license/benmessaoudmohamedelghazali/MediaGrabber?style=flat-square&color=34D399)](LICENSE)

<br/>

[![Download APK](https://img.shields.io/badge/Download-APK-38BDF8?style=for-the-badge&logo=android&logoColor=white)](https://github.com/benmessaoudmohamedelghazali/MediaGrabber/releases/latest/download/app-release.apk)
[![Release notes](https://img.shields.io/badge/Release_notes-121826?style=for-the-badge&logo=github&logoColor=white)](https://github.com/benmessaoudmohamedelghazali/MediaGrabber/releases/latest)

<br/>

[Features](#-highlights) · [Install](#-install) · [Build from source](#-build-from-source) · [Architecture](#-how-it-works) · [Contributing](#-contributing)

</div>

---

## Current source — 4.4.1 test5 (version code 69)

The source includes the Liquid Glass redesign and the bottom-navigation sizing fix. The
`v4.4.1-test5` release workflow still requires approval; do not treat that tag as a published
APK unless its signed workflow artifact is available. The next planned stable release is
**4.4.2 Xenon**; accessibility, service recovery, update lifecycle, and localization changes
are being validated before publication.

- Retry a retained failed download, or retry all failures, without restarting paused/completed jobs.
- Select multiple queue cards for pause/resume/retry/cancel/history actions.
- Select saved Gallery media for sharing, favorites and confirmed device deletion.
- Illustrated bottom tabs and swipe navigation, with browser and system gestures protected.
- Searchable Settings with category shortcuts; English, French and Arabic labels.
- Save-stage checkpoints reuse staging rather than blindly re-downloading partially published jobs.
- Accessible 48dp controls and TalkBack state descriptions are being added to the player, quality picker, playlist, and queue surfaces.
- A service-start refusal leaves jobs queued and offers a retry; APK updates now report lifecycle-safe progress and preserve signer checks.

See [the guide, recovery boundaries and phone checklist](docs/v3.7.0-navigation-and-recovery.md).

## Post pictures (v3.6.0)

Use the **Photos** tab after sharing/pasting a post, then choose one image or
**Detected photos** to queue the available set. Pictures save to `Pictures/MediaGrabber`
(or your chosen folder) and appear in My Gallery → Photos. Supported public structured
post data includes Instagram, Facebook and TikTok; direct HTTPS JPEG/PNG/WebP/etc.
links are also accepted. Private/login-walled posts and changing site layouts may
not expose downloadable images, and detection does not guarantee a complete album.
Photo downloads use their own path, not video thumbnails or MP3 cover files.
See [photo support and limitations](docs/v3.6.0-photos.md).

## ✨ Highlights

<table>
<tr>
<td width="33%" valign="top">

### ⚡ Turbo engine
Rust-planned downloads with **aria2c** multi-connection transfers, 1–10 parallel jobs, resume, and a built-in speed test.

</td>
<td width="33%" valign="top">

### 🧊 Liquid Glass
Edge-to-edge glassmorphism, real-time blur on Android 12+, spring physics, and a frosted fallback on Android 10/11.

</td>
<td width="33%" valign="top">

### 🕵️ Private by design
No servers, no ads, no analytics, no tracking SDKs. Everything runs on your device.

</td>
</tr>
</table>

## 📥 Downloading, without limits

- **1,800+ sites** — YouTube, TikTok, Instagram, X, Facebook, Reddit, Vimeo, SoundCloud, Twitch, direct URLs, and anything else yt-dlp supports.
- **Instant quality picker** — `FastMetaProbe` shows title and thumbnail in ~200–350 ms while supported links load their format ladder; YouTube keeps instant presets with a tap-to-load exact qualities action.
- **Your format, your rules** — video or audio-only, MP3 extraction, clip trimming, embedded subtitles, cover art, and SponsorBlock.
- **Playlists & batch files** — flat playlist listing, bulk selection, per-item quality, and `.m3u` / `.m3u8` / `.csv` / `.txt` import parsed by Rust.
- **A queue that behaves** — pause/resume from the exact byte, parallel downloads, Wi-Fi-only mode, speed limits, and clear-finished.
- **Grab from anywhere** — share sheet, "Open with", built-in browser, or the smart clipboard banner.
- **Always up to date** — in-app yt-dlp engine updates and one-tap app updates from GitHub Releases.

## 📱 Screens at a glance

| Screen | What it does |
|---|---|
| 🏠 **Home** | Paste, share, or browse — smart clipboard detection and one-tap Grab. |
| 🎚️ **Quality picker** | Instant preview, full format ladder, audio-only, trim, and per-item playlist quality. |
| 📥 **Queue** | Live progress, speed/ETA, pause/resume, cancel, and parallel downloads. |
| ⚙️ **Settings** | Destination folder (SAF), parallelism, speed limit, engine update, speed test, and more. |

## 🧠 How it works

```text
Share / paste a link
        │
        ▼
FastMetaProbe ───────── instant title + thumbnail (oEmbed / OpenGraph)
        │
        ▼
yt-dlp + QuickJS ────── full format ladder, playlists, subtitles
        │
        ▼
Rust JNI planner ────── picks the format selector + connection budget
        │
        ▼
aria2c / yt-dlp ─────── parallel download, resume, merge, post-process
        │
        ▼
MediaStore / SAF ────── Gallery, Music, or your chosen folder
```

## 🧰 Tech stack

| Layer | Technology |
|---|---|
| **UI** | Kotlin, Material 3, ViewBinding, Liquid Glass (`RenderEffect` + frosted fallback) |
| **Engine** | yt-dlp (bundled CPython + QuickJS), FFmpeg, aria2c |
| **Native core** | Rust JNI planner (`jni`, `serde`, `csv`, `url`) with a pure-Kotlin fallback |
| **Playback** | AndroidX Media3 ExoPlayer + Picture-in-Picture |
| **Storage** | MediaStore on Android 10+, Storage Access Framework for custom folders |
| **Async** | Kotlin coroutines, StateFlow, foreground `dataSync` service |

## 📲 Install

1. Download the latest **[app-release.apk](https://github.com/benmessaoudmohamedelghazali/MediaGrabber/releases/latest/download/app-release.apk)**.
2. Open it and allow **Install unknown apps** for your browser or file manager if prompted.
3. Paste or share a link, pick a quality, and tap **Grab**.

**Requirements:** Android 10+ (API 29) · ARM64 (`arm64-v8a`) device.

Updates are delivered in-app — you'll be notified when a new release is available.

## 🛠️ Build from source

### Prerequisites

- **JDK 17**
- **Android SDK** Platform 34 + NDK
- **Rust** with the Android target: `rustup target add aarch64-linux-android`
- No Gradle install needed — the repo ships the **Gradle 8.7 wrapper**

### Quick build

```bash
export JAVA_HOME=/path/to/jdk-17
export ANDROID_HOME=/path/to/android-sdk
export CARGO_HOME=~/.cargo

./build.sh
```

Without a keystore, this builds a debug APK into `dist/`. With a keystore, it produces a signed v1/v2/v3 release APK.

### Signed release

```bash
cp keystore.properties.example keystore.properties   # then fill it in
cp support.properties.example support.properties     # optional
./build.sh
```

`keystore.properties`, `support.properties`, and `*.jks` are gitignored — never commit them.

### Tests

```bash
./gradlew :app:testDebugUnitTest   # Android JVM tests
cd rustlib && cargo test           # Rust core tests
```

<details>
<summary><strong>Project structure</strong></summary>

```text
app/src/main/java/com/mediahub/grabber/
├── MainActivity.kt              # Home, clipboard banner, batch importer, queue tabs
├── PickActivity.kt              # Instant quality picker + background refine
├── PlaylistActivity.kt          # Flat playlist viewer + bulk selection
├── SettingsActivity.kt          # Destination, parallelism, speed test, engine update
├── DownloadService.kt           # Foreground service, throttled notifications, retry
├── JobQueue.kt                  # StateFlow queue + AtomicFile persistence
├── Ytdlp.kt                     # Split core/media init for CPython/yt-dlp
├── Native.kt                    # Rust JNI bridge + Kotlin fallback
├── engine/FastMetaProbe.kt      # oEmbed / OpenGraph instant previews
└── ui/LiquidGlass.kt            # Edge-to-edge, RenderEffect blur, spring physics

rustlib/src/
├── lib.rs                       # JNI download/info/list planner + tests
└── batch.rs                     # M3U / M3U8 / CSV / TXT parser + tests
```

</details>

## 🔒 Privacy & security

- 100% on-device processing — no backend, no account, no telemetry.
- Network calls go only to the sites you download from and GitHub Releases for update checks.
- Release APKs are signed with the maintainer's key and verified with `apksigner` in CI.
- Found a vulnerability? Open a private security advisory instead of a public issue.

### Import playlists from your phone
On the Grab screen, tap **Import CSV / M3U playlist**, then choose a document from Android’s file picker. Preview the links, select all or individual items, choose Best video / up to 1080p / up to 720p / original audio / MP3, and tap **Queue**. The app uses your existing parallel-download and destination settings.

- Supported: `.csv`, `.m3u`, `.m3u8` playlist lists, and `.txt`; UTF-8 (optional BOM) or UTF-16 with BOM.
- Music-export CSVs may use `YouTube Video ID` (also `youtube_video_id`, `youtube_id`, or `video_id`) instead of full URLs. Valid 11-character IDs are converted to YouTube watch links; titles are retained.
- CSV header aliases include `url`/`link`/`href`/`source`/`uri`, `title`/`name`, and `folder`/`group`. Comma-separated CSV supports quoted titles and optional headers. Headerless CSV uses the first valid URL column.
- Duplicate links are removed within the imported file; invalid entries are counted before you confirm. The selected output mode overrides CSV quality fields for this import.
- Limits: **2 MiB per file**, **1,000 valid unique links per import**. Split larger files. Preview does not start network downloads; only Queue confirms them.
- Import HTTP(S) media/page URLs. Local filesystem paths and HLS segment manifests are not downloadable batch lists. A playlist may contain an HTTP(S) `.m3u8` stream URL as an individual entry.
- Example file structures: [CSV](docs/examples/playlist.csv) and [M3U](docs/examples/playlist.m3u). Replace their reserved example URLs with media you have permission to download.

### Appearance and fresh extraction reuse
Choose **Settings → App theme → Follow system / Light / Dark** for the blue/slate design. A newly inspected, eligible single-media result can be reused for up to two minutes to avoid another page extraction; expired or failed handoffs fall back to the original link. Signed stream URLs are not saved in queue/history or the persistent quality cache. Preset-only imports still need their initial extraction.

**Settings → Parallel transfer** explains adaptive HTTP range splitting and concurrent stream fragments. A controlled 32 MiB host test observed 10 simultaneous HTTP responses and matching hashes, including interrupted/resumed transfers; real-source phone throughput is not implied. Details and test scope: [v3.1.0 design and extraction update](docs/v3.1.0-design-extraction.md).

## 🤝 Contributing

Contributions are welcome — bug fixes, translations, UI polish, and new features. Please read [CONTRIBUTING.md](CONTRIBUTING.md), keep PRs focused, and make sure `./gradlew :app:testDebugUnitTest` and `cargo test` pass.

If Media Grabber saves you time, a ⭐ on the repo is the best way to say thanks.

## 🙏 Acknowledgements

[yt-dlp](https://github.com/yt-dlp/yt-dlp) · [youtubedl-android](https://github.com/yausername/youtubedl-android) · [FFmpeg](https://ffmpeg.org/) · [aria2](https://aria2.github.io/) · [QuickJS](https://bellard.org/quickjs/) · [Material Components](https://material.io/) · [AndroidX](https://developer.android.com/jetpack/androidx)

## ⚖️ License & disclaimer

Released under the [MIT License](LICENSE).

Media Grabber is a tool for media you own or have permission to save. Respect copyright and the terms of the platforms you use.

<div align="center">
<br/>
<sub>Built with Kotlin, Rust, and an unreasonable amount of coffee.</sub>
<br/><br/>

[![Star this repo](https://img.shields.io/github/stars/benmessaoudmohamedelghazali/MediaGrabber?style=social)](https://github.com/benmessaoudmohamedelghazali/MediaGrabber)

</div>
