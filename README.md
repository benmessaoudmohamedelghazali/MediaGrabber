# MediaGrabber

A privacy-focused Android media downloader with fast link intake, format selection, resumable downloads, playlists, batch import, and local media management.

**Current stable baseline:** 5.9.6

**Latest v6 preview:** 6.0.0-alpha.4 (Debug test build; not a stable release).

**Rebuild track:** v6 — a staged native/UI and download-reliability migration (in progress).

**Current project status:** [Implementation snapshot, verification results, and prioritized next steps](docs/PROJECT_STATUS.md).

[Download latest stable](https://github.com/benmessaoudmohamedelghazali/MediaGrabber/releases/latest) · [Download v6 alpha 4 Debug APK](https://github.com/benmessaoudmohamedelghazali/MediaGrabber/releases/download/debug-v6.0.0-alpha.4/MediaGrabber-6.0.0-alpha.4-debug.apk) · [Alpha 4 tester guide](https://github.com/benmessaoudmohamedelghazali/MediaGrabber/releases/tag/debug-v6.0.0-alpha.4) · [Telegram community](https://t.me/MediaGrabberN1) · [Report a bug](https://github.com/benmessaoudmohamedelghazali/MediaGrabber/issues)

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

## v6 preview — alpha 4

The latest tester build is **6.0.0-alpha.4 (versionCode 89)**. Its Debug variant is **`6.0.0-alpha.4-debug`** with application ID **`com.mediahub.grabber.debug`**. It is published as a side-by-side **debug-only GitHub pre-release**, not a stable production update. Download the APK from the [alpha 4 release page](https://github.com/benmessaoudmohamedelghazali/MediaGrabber/releases/tag/debug-v6.0.0-alpha.4).

### Alpha 4 changes

- Paste, share/Open With, clipboard, Ask, browser and the retained WebView bridge now route URL validation through the shared `LinkIntake` contract.
- A serializable `MediaRequest` carries the validated URL, preview metadata and routing through Activity Intents; picker and playlist selections are restored from saved state.
- Runtime queue consumers use the `DownloadQueueRepository` boundary while the existing AtomicFile/StateFlow queue implementation remains in place.
- Bug-report submission shows a redacted preview and requires explicit user confirmation before sending.
- Settings continues to show the build version, version code and source commit. `MainActivity` remains the only launcher; Browse still uses a WebView.
- The debug pre-release workflow verifies the APK package, version name, version code and signature before publishing the alpha 4 asset.

### Functionality carried forward from alpha 3

- The debug app is labelled **Media Grabber DEBUG** (English/French/Arabic) to distinguish it from the stable install.
- Gallery navigation matches the main app; accent-palette changes apply live across Main, Gallery, Picker and Settings.
- YouTube format fallback, bounded Instagram metadata probes, independent Photos-tab discovery, and server-reported Instagram video size when available.
- Public-media provider responses can change; private or login-gated posts may fail, and missing size information remains unknown rather than estimated.

**Testing note:** CI is not a substitute for real-device testing. Use the checklist in the [alpha 4 tester guide](docs/debug-pre-release-testing.md) and report the exact device/API, provider/post type, steps, expected result and actual result. Never include private URLs, cookies, credentials or tokens in public reports.

The alpha uses **`com.mediahub.grabber.debug`**, so it can be installed alongside the stable app. It does not replace the production release. Most existing Activity/XML surfaces are intentionally retained; Browse still uses a WebView while the feature-oriented migration is in progress.

The v6 rebuild remains in progress and is tracked by [issue #44](https://github.com/benmessaoudmohamedelghazali/MediaGrabber/issues/44). Remaining goals include:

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
