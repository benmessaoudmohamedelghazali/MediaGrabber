# MediaGrabber

A privacy-focused Android media downloader with fast link intake, format selection, resumable downloads, playlists, batch import, and local media management.

**Current stable baseline:** 5.9.6  
**Latest v6 preview:** 6.0.0-alpha.1 (debug build; not a stable release).  
**Rebuild track:** v6 — native-first UI and modular architecture (in progress).

[Download latest stable](https://github.com/benmessaoudmohamedelghazali/MediaGrabber/releases/latest) · [Download v6 alpha APK](https://github.com/benmessaoudmohamedelghazali/MediaGrabber/releases/download/debug-v6.0.0-alpha.1/MediaGrabber-6.0.0-alpha.1-debug.apk) · [v6 tester guide](https://github.com/benmessaoudmohamedelghazali/MediaGrabber/releases/tag/debug-v6.0.0-alpha.1) · [Telegram community](https://t.me/MediaGrabberN1) · [Report a bug](https://github.com/benmessaoudmohamedelghazali/MediaGrabber/issues)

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

## v6 rebuild

The first preview, **6.0.0-alpha.1**, is now available for testing. It adds a native Home screen and a native Queue screen, with paste/share/Open With link intake routed into the existing metadata and format picker. The existing download engine is retained.

- [Download the v6 alpha APK](https://github.com/benmessaoudmohamedelghazali/MediaGrabber/releases/download/debug-v6.0.0-alpha.1/MediaGrabber-6.0.0-alpha.1-debug.apk)
- [Read the alpha tester guide](https://github.com/benmessaoudmohamedelghazali/MediaGrabber/releases/tag/debug-v6.0.0-alpha.1)

The alpha uses **`com.mediahub.grabber.debug`**, so it can be installed alongside the stable app. It is an early test build and does not replace the production release. The format picker, playlist screen, gallery, settings and browser still reuse existing implementations.

The v6 work continues on the `rebuild/v6-modern-foundation` branch. Remaining goals include:

- Complete the native migration of remaining screens and navigation with accessible UI and localization.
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
