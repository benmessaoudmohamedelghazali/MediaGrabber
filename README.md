<h1 align="center">MediaGrabber</h1>

<p align="center">
  <strong>Download videos, audio, photos and playlists — fast, private, and without ads.</strong><br>
  A modern Android media downloader with link intake, a built-in browser, a resumable download queue,
  a smart gallery, and a YouTube-style player.
</p>

<p align="center">
  <a href="https://github.com/benmessaoudmohamedelghazali/MediaGrabber/releases/latest">
    <img src="https://img.shields.io/github/v/release/benmessaoudmohamedelghazali/MediaGrabber?display_name=tag&label=latest%20release&color=0ea5e9" alt="Latest release">
  </a>
  <a href="https://github.com/benmessaoudmohamedelghazali/MediaGrabber/releases">
    <img src="https://img.shields.io/github/downloads/benmessaoudmohamedelghazali/MediaGrabber/total?label=downloads&color=f59e0b" alt="Total downloads">
  </a>
  <a href="https://github.com/benmessaoudmohamedelghazali/MediaGrabber/stargazers">
    <img src="https://img.shields.io/github/stars/benmessaoudmohamedelghazali/MediaGrabber?label=stars" alt="GitHub stars">
  </a>
  <img src="https://img.shields.io/badge/Android-10%2B-3ddc84?logo=android&logoColor=white" alt="Android 10 or newer">
  <img src="https://img.shields.io/badge/ABI-arm64--v8a-blue" alt="ARM64">
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-MIT-green.svg" alt="MIT License"></a>
</p>

<p align="center">
  <a href="https://github.com/benmessaoudmohamedelghazali/MediaGrabber/releases/latest"><strong>⬇️ Download for Android</strong></a>
  ·
  <a href="https://github.com/benmessaoudmohamedelghazali/MediaGrabber/issues">Report a bug</a>
  ·
  <a href="https://t.me/MediaGrabberN1">Telegram community</a>
</p>

---

## 📱 Screenshots

<table align="center">
  <tr>
    <td align="center">
      <img src="docs/screenshots/grab.jpg" width="210" alt="Grab tab"><br>
      <sub><strong>Grab</strong> — paste a link and choose Video, Audio, Photos or Playlist</sub>
    </td>
    <td align="center">
      <img src="docs/screenshots/browse.jpg" width="210" alt="Browse tab"><br>
      <sub><strong>Browse</strong> — built-in browser with quick shortcuts</sub>
    </td>
    <td align="center">
      <img src="docs/screenshots/gallery.jpg" width="210" alt="Gallery tab"><br>
      <sub><strong>Gallery</strong> — filters, favorites and multi-select</sub>
    </td>
    <td align="center">
      <img src="docs/screenshots/downloads.jpg" width="210" alt="Downloads tab"><br>
      <sub><strong>Downloads</strong> — active, completed and failed queue</sub>
    </td>
  </tr>
</table>

## ✨ Highlights

- 🚀 **Fast link intake** — paste a URL, use Android **Share / Open With**, watch the clipboard, or import a CSV/M3U playlist file.
- 🎬 **Flexible saving** — video, audio-only, photos, and playlists with format/quality selection.
- 🌐 **Browse+ browser** — search or open a URL inside the app and grab media without leaving MediaGrabber.
- 📥 **Resumable queue** — pause, resume, retry and recover downloads; parallel transfers and live speed/status.
- 🖼️ **Smart gallery** — type filters (Video / Audio / Photos / Favorites), search, newest/oldest/name/size sorting, grid or list view, multi-select with batch favorite, share and delete.
- ▶️ **YouTube-style player** — tap to show/hide controls, double-tap left/right to seek ∓10s, press-and-hold for 2× speed, swipe left for brightness and right for volume, plus picture-in-picture.
- ↔️ **Smooth shell** — swipe between Grab · Browse · Gallery · Downloads (same order as the bottom bar), with Settings, search and web-overlay states respected.
- 🕘 **History controls** — keep-history toggle and **Clear history** that removes only finished records/recent links — never your media files, gallery items, or active downloads.
- 🧾 **Real diagnostics** — a persistent 10,000-line log viewer with Copy all and Share, and consent-first bug reports (nothing is sent silently).
- 🌍 **English · Français · العربية** — full resource translations and RTL-aware navigation.
- 🔒 **Private by design** — no ads, no tracking, no account. Downloads run on-device with scoped MediaStore/SAF storage.

## ⬇️ Download

Grab the stable APK from **[GitHub Releases](https://github.com/benmessaoudmohamedelghazali/MediaGrabber/releases/latest)**:

- **File:** `MediaGrabber-6.0.0.apk`
- **Version:** 6.0.0 (`versionCode 96`)
- **Requires:** Android 10 (API 29) or newer · ARM64 (`arm64-v8a`)

> 💡 Developer/debug builds are intentionally separate: they install as
> `com.mediahub.grabber.debug`, are labelled **DEBUG**, and carry a `-debug` version suffix,
> so they can sit next to the stable app without confusion. Public downloads should always use
> the signed release APK from GitHub Releases.

## 🤲 Support the project

MediaGrabber is free, open-source, ad-free and tracker-free. If it is useful to you, tips are
welcome — every feature is already yours.

In **6.0.0** the in-app support section (**Settings → About / Support**) shows the Algerian
bank-transfer methods with one-tap copy:

- **BaridiMob** — copy the 20-digit RIP
- **CCP + clé** — copy the account number with its key

## 🛠️ Build from source

### Requirements

- JDK **17**
- Android SDK **34** (set `sdk.dir` in `local.properties`, or use Android Studio)
- Rust toolchain + Android NDK target `aarch64-linux-android` for the native core:

  ```bash
  ./build.sh --rust-only
  ```

### Debug build (contributors/testers)

```bash
./gradlew :app:assembleDebug
./gradlew :app:testDebugUnitTest
```

The debug APK uses the isolated ID `com.mediahub.grabber.debug` and the **DEBUG** label.

### Release build

```bash
./gradlew :app:assembleRelease
```

Release signing is maintainer-only and is read from gitignored `keystore.properties`
(`storeFile`, `storePassword`, `keyAlias`, `keyPassword`) or CI secrets
(`KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`).
**Never commit keys, passwords, cookies, tokens, or `support.properties`.**

### How GitHub releases are published

Pushing a tag such as **`v6.0.0`** triggers `.github/workflows/release.yml`, which:

1. verifies the tag matches `versionName` in `app/build.gradle.kts`,
2. runs the JVM + Python test suites and the security scan,
3. builds the native core and a signed, minified release APK,
4. publishes **`MediaGrabber-6.0.0.apk`** to GitHub Releases.

## 🔒 Privacy & security

- Downloads and media management run **on-device**.
- Diagnostic upload is **user-triggered and consent-based**, and logs are redacted before sharing.
- The app uses scoped storage (MediaStore/SAF) — no broad storage permissions.
- Support/payment identifiers stay out of public BuildConfig defaults; maintainer values are
  injected only through gitignored `support.properties` or CI secrets.

## 🐛 Reporting bugs

Please include your Android version, app version (**6.0.0**), the steps to reproduce, and —
if relevant — a log from **Settings → Engine details / Log Viewer → Share**.
Remove private URLs, account details, cookies and other secrets before attaching logs.

Open an issue: https://github.com/benmessaoudmohamedelghazali/MediaGrabber/issues

## 📄 License

MIT — see [LICENSE](LICENSE).
