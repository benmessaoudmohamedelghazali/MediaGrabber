# MediaGrabber

A privacy-focused Android media downloader with fast link intake, format selection, resumable downloads, playlists, batch import, and local media management.

**Current stable baseline:** 5.9.6  
**Latest v6 preview:** 6.0.0-alpha.2 (debug build; not a stable release).  
**Rebuild track:** v6 — consistent XML-based Android UI and download reliability improvements (in progress).

[Download latest stable](https://github.com/benmessaoudmohamedelghazali/MediaGrabber/releases/latest) · [Download v6 alpha APK](https://github.com/benmessaoudmohamedelghazali/MediaGrabber/releases/download/debug-v6.0.0-alpha.2/MediaGrabber-6.0.0-alpha.2-debug.apk) · [v6 tester guide](https://github.com/benmessaoudmohamedelghazali/MediaGrabber/releases/tag/debug-v6.0.0-alpha.2) · [Telegram community](https://t.me/MediaGrabberN1) · [Report a bug](https://github.com/benmessaoudmohamedelghazali/MediaGrabber/issues)

## Current capabilities

- Link intake through paste, Android share sheet, supported Open With links, and clipboard detection.
- Metadata preview and format selection for supported sites through the download engine.
- Video and audio downloads, playlists, batch imports, and configurable download queue.
- Pause/resume, retry, recovery, progress reporting, and parallel transfers.
- MediaStore/SAF output, gallery management, and media actions.
- Built-in browser, engine updates, speed test, and diagnostics.
- English, French, and Arabic resources.
- Optional support methods configured by the maintainer.
- User-initiated, redacted diagnostic submission. Reports are not sent silently.

## v6 preview — alpha 2

Alpha 2 returns to the app's established XML-based main screen and keeps the existing link picker and download screens in the same visual system. It removes the separate, hand-built preview home screen.

This preview includes:

- The existing Main screen as the single launcher and share/Open With entry point.
- Gallery navigation sized and styled to match the main app navigation.
- Live accent-palette application across Main, Gallery, Picker, and Settings.
- YouTube download format fallback when a native itag is unavailable to the yt-dlp extractor used for the download.
- Faster Instagram link intake using bounded native metadata probes and preset qualities when a full extraction is slow.
- Independent photo discovery when the Photos tab is selected.
- Server-reported Instagram video size when the CDN exposes a content length; otherwise size remains unknown.

**Testing note:** The Instagram photo and metadata paths depend on public page/CDN responses. Private, login-gated, or changed provider pages may still fail. The reported video size is populated only when the server exposes a reliable length; no estimated size is invented.

- [Download the v6 alpha 2 APK](https://github.com/benmessaoudmohamedelghazali/MediaGrabber/releases/download/debug-v6.0.0-alpha.2/MediaGrabber-6.0.0-alpha.2-debug.apk)
- [Read the alpha 2 tester guide](https://github.com/benmessaoudmohamedelghazali/MediaGrabber/releases/tag/debug-v6.0.0-alpha.2)

The alpha uses **`com.mediahub.grabber.debug`**, so it can be installed alongside the stable app. It is an early test build and does not replace the production release. The format picker, playlist screen, gallery, settings, and browser remain based on the existing Android UI and activity structure.

The v6 work continues on the `rebuild/v6-modern-foundation` branch. Remaining goals include:

- Complete the native migration only where it improves consistency and maintainability; do not replace working XML screens without feature and design parity.
- Organize the code around core platform services, data repositories, domain use cases, and focused feature packages.
- Make fast metadata preview and full format discovery independent so slow extraction does not freeze the user flow.
- Improve queue observability, failure explanations, retry/recovery, and process-death handling.
- Add a secure credential vault for user-provided site credentials.
- Improve Telegram community integration and consent-first bug reporting through a backend that keeps bot secrets off-device.
- Preserve existing engine functionality and validate feature parity before promoting v6 to the stable track.

See [the v6 architecture and migration plan](docs/V6_REBUILD.md). Features listed there are planned until implemented and tested.

## Build from source

Requirements:

- Android Studio with JDK 17
- Android SDK 34
- Android NDK and Rust toolchain for the native library
- Rust Android target `aarch64-linux-android`

Build a debug APK:

```bash
./gradlew :app:assembleDebug
```

Run JVM tests:

```bash
./gradlew :app:testDebugUnitTest
```

The debug build uses the isolated application ID `com.mediahub.grabber.debug` and can be installed alongside the production app.

## Local configuration and secrets

Copy the relevant example properties file if one is provided by the maintainer. Local configuration files such as `support.properties` and `keystore.properties` must remain untracked.

- Never commit signing keys, passwords, cookies, access tokens, payment account secrets, or Telegram bot tokens.
- User site credentials must be stored using Android Keystore-backed encryption.
- Telegram bot tokens and report-webhook secrets belong only in backend/CI secret storage, never in the APK.
- Support/payment values are optional and should remain blank in public builds unless the maintainer explicitly configures them.
- Bug reports must be reviewed by the user before sending and must redact credentials, cookies, private URLs, and personal identifiers.

## Privacy

Downloads and media management run on-device. Diagnostic upload is user-triggered and consent-based. No bug report should contain authentication material or raw private URLs. Network integrations must be documented and use HTTPS.

## Contributing

Open an issue with reproduction steps, Android version, app version, and expected/actual behavior. Remove private URLs, account details, cookies, and other secrets before sharing logs. Pull requests should include tests for behavior changes and update documentation when user-visible behavior changes.

## License

MIT. See [LICENSE](LICENSE).
