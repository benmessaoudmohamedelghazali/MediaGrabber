# MediaGrabber — project status and next steps

> **Review date:** 2026-12-20 · **Reviewed source snapshot:** `arena/67267cef-mediagrabber` at `1c91bd6` (`refactor(v6): make intake and queue state explicit`) · **Product status:** v6 migration in progress; alpha preview only; not cleared for a stable v6 release.

## Executive summary

MediaGrabber is an Android 10+ (API 29+) ARM64 media downloader. The current app retains its established XML-based Android screens and download engine while incrementally introducing clearer intake, request-state, queue, and diagnostics boundaries. The v6 work is a migration, not a completed rewrite: `MainActivity` remains the launcher, Browse still uses a WebView, and several target architecture/security pieces are not implemented.

The README identifies **5.9.6** as the stable baseline and **6.0.0-alpha.3** (version code **88**) as the latest v6 debug preview. The debug variant installs as `com.mediahub.grabber.debug`; it is not a production update. Keep `MainActivity` as launcher until feature parity, the definition of done in [V6_REBUILD.md](V6_REBUILD.md), and device acceptance have all been met.

**A fresh Debug APK was built by GitHub Actions for the follow-up PR.** The local Gradle attempt remained blocked by missing Java/JDK, Android SDK/NDK and Rust tools; CI run [50660238317](https://github.com/benmessaoudmohamedelghazali/MediaGrabber/actions/runs/50660238317) passed and uploaded the artifact. This sandbox could not retrieve the binary because the artifact download redirects to a storage host outside its network allowlist. See [Verification and build status](#verification-and-build-status).

### Repository/PR status note

At the start of the review, Arena metadata described PR #47 as `pr_open`, while a live `gh pr view 47` query returned `MERGED`. This cleanup/status update was pushed on the same branch and opened as follow-up PR #48, which is currently open. No branch switch or merge of PR #48 was performed; the checked-out branch and source snapshot above are the basis of this report.

## Current app and architecture

### Platform and build identity

- One Android Gradle application module (`:app`); Kotlin/Java target 17, compile/target SDK 34, minimum SDK 29.
- ARM64 (`arm64-v8a`) is the configured app ABI. The Rust core is built for `aarch64-linux-android` and copied into generated JNI output.
- The production application ID is `com.mediahub.grabber`. The Debug variant adds `.debug` and `-debug`, allowing a side-by-side tester install.
- Current Gradle version is `6.0.0-alpha.3`, version code `88`. Settings exposes the build version and source commit for tester traceability.
- Build prerequisites documented by the repository are JDK 17, Android SDK API 34, NDK 27, Rust, and the Rust Android target. The Gradle wrapper is pinned to Gradle 8.7.

### Implemented capabilities

| Area | Present in the reviewed source | Remaining / qualification |
|---|---|---|
| Link intake and picker handoff | `domain/intake/LinkIntake.kt` centralizes URL validation and routing for paste, share/Open With, clipboard, Ask, browser and retained WebView bridge entry points. Serializable `MediaRequest` state is passed explicitly by Intent and restored with saved state. | Browse is still WebView-backed. Native Browse replacement and end-to-end device/process-recreation acceptance are outstanding. |
| Main UI and navigation | `MainActivity` is still the launcher. Existing XML-based Main, Ask, Picker, Playlist, Gallery, Settings and player surfaces remain. Palette, localization, RTL and reduced-motion support are present in parts of the UI. | The separate experimental V6 home screen was removed. Most classes remain in the root app package; this is not yet the target feature-oriented architecture. |
| Extraction and downloads | The app uses the yt-dlp Android engine and its bundled Python/JavaScript, FFmpeg and aria2 components, alongside Kotlin/native extraction paths and a Rust JNI planner/batch parser. Video/audio selection, playlists, batch import, pause/resume/retry, direct transfers, MP3 conversion and photo paths are represented in the app. | Provider-side changes, private/login-gated media and incomplete server metadata can still prevent extraction. Feature presence is not universal provider support. |
| Queue and recovery | Runtime queue users depend on `data/downloads/DownloadQueueRepository`; the current implementation remains `JobQueue` with AtomicFile persistence and StateFlow. Recovery descriptors/checkpoints and queue-isolation tests exist. | This is an interface boundary, not a Room migration or completed process-death guarantee. Device validation, broader repository tests and publication-boundary recovery remain. |
| Local media | MediaStore/SAF saving, a Gallery catalog, filters/actions and photo-specific handling are implemented. | API 29/34 storage and permission behavior still needs execution on devices; publication after process death is not claimed to be exactly-once. |
| Privacy and diagnostics | Diagnostic preparation/redaction is separated from submission; the user sees a redacted preview and must explicitly confirm sending. Support values are optional local/CI configuration, not hardcoded credentials. | There is no Android Keystore-backed user credential vault, dedicated Telegram bot backend, persistent report-delivery status, or retryable report submission flow. The relay is externally configured. |
| Security and updates | Gradle dependency verification, a pinned wrapper checksum, locked Rust dependencies, OSV scanning for locked Rust and resolved app Maven components, and APK package/version/signer preflight are present. CI actions are pinned to commit hashes. | The security policy notes that build-tool/plugin coordinates and bundled upstream Python/FFmpeg/aria2/QuickJS components are not fully covered by the app Maven OSV inventory. Static API compatibility is report-only; lint is not a blocking gate. |

### v6 migration phase status

| Phase | Status | Evidence / remaining work |
|---|---|---|
| 1. Foundation | **Partial** | Architecture is documented; intake and queue interfaces are introduced. No feature Gradle modules, dependency injection setup, or complete domain/data separation. |
| 2. Intake and picker | **In progress** | Shared `LinkIntake`, explicit serializable `MediaRequest`, and lifecycle-owned picker state are in place. Native Browse and full device acceptance remain. |
| 3. Queue and recovery | **Partial** | Repository contract wraps the existing AtomicFile/StateFlow queue. Prove process-death, force-stop/manual-reopen, paused/running restoration and publication behavior on devices. |
| 4. Media and settings | **Existing functionality; migration incomplete** | Gallery/SAF and settings exist. Keystore-backed credentials and a fuller platform/data boundary remain. |
| 5. Community and diagnostics | **Partial** | Public community link and consent-first redacted report preview exist. Secure backend delivery, result state and retry are pending. |
| 6. Hardening | **Partial** | CI and host/JVM/Rust test suites exist, but this review host could not run Android/Rust tests and no real-device acceptance is recorded here. |
| 7. Cutover | **Not ready** | Keep `MainActivity` as launcher until feature parity, device testing and the v6 definition of done are satisfied. |

## Verification and build status

### Results from this review

- **Python source/resource/security suite:** 68 tests passed after the cleanup with `python3 -m unittest discover -s scripts -p '*_test.py' -v`.
- **Gradle Debug build attempt:** `./gradlew :app:assembleDebug --no-daemon` exited before Gradle started with `JAVA_HOME is not set and no 'java' command could be found in your PATH`.
- **Environment check:** `java`, `javac`, `adb`, `sdkmanager`, `cargo` and `rustc` were not found; `JAVA_HOME`, `ANDROID_HOME` and `ANDROID_SDK_ROOT` were unset. No local Android SDK/NDK was found.
- **Not run locally:** Kotlin/JVM tests, Rust tests, Android resource compilation, APK signing/package verification, and device tests. The APK artifact was not downloaded into this workspace.
- **Fresh CI APK:** follow-up PR #48 run [50660238317](https://github.com/benmessaoudmohamedelghazali/MediaGrabber/actions/runs/50660238317) passed `android-build` (2m30s), `rust-core` (23s), and the report-only static API compatibility job (1m7s). Actions uploaded the `MediaGrabber-debug-pre-release-apk` artifact (not expired at review time; 68,800,653-byte archive). The workflow built the Debug APK but did not run the separate pre-release `aapt`/`apksigner` verification step.
- **Artifact retrieval:** `gh run download` found the artifact but could not retrieve its archive because GitHub redirected to `productionresultssa14.blob.core.windows.net`, which is outside this sandbox's network allowlist. Download the artifact from the [Actions run page](https://github.com/benmessaoudmohamedelghazali/MediaGrabber/actions/runs/50660238317). This remote build is not device acceptance.
- **Device gate:** [device-validation-matrix.md](device-validation-matrix.md) explicitly marks device checks pending. It calls for API 29 and API 34 ARM64 coverage and, where available, a 16 KB-page device/emulator. No physical-device results are claimed here.

To reproduce the CI build locally on a provisioned machine, follow the repository sequence: run Rust tests (`cd rustlib && cargo test --locked`), build/copy the native core (`./build.sh --rust-only`), run `./gradlew :app:testDebugUnitTest --no-daemon`, then `./gradlew :app:assembleDebug --no-daemon`. Verify the resulting `app/build/outputs/apk/debug/app-debug.apk` signature, package `com.mediahub.grabber.debug`, version code and `6.0.0-alpha.3-debug` version name as in [debug-prerelease.yml](../.github/workflows/debug-prerelease.yml). The current host cannot reproduce these steps until JDK 17, SDK 34, NDK 27 and Rust tooling are available.

## Repository hygiene review

The cleanup removed only items whose generated or unreferenced status was verified:

- Removed tracked `MediaGrabber-tracker.xlsx`: it was a generated workbook; all OOXML archive entries matched a fresh output from `scripts/tracker_gen.py`, and the script contains the workbook data while describing the Google Sheet as the tracker source of truth. The generator remains. `.gitignore` now excludes its default output as well as `tracker_upload.xlsx`.
- Removed `docs/assets/hero.png` (2,209,746 bytes): a tracked-reference search found no documentation, application, or build use.
- Removed `app/src/main/res/drawable/glass_cta.xml` and `ill_empty_grab.xml`: no current Kotlin/Java/XML resource reference or dynamic resource lookup was found. The referenced `glass_cta_mint.xml` remains. `ill_empty_grab` is still mentioned in the historical changelog as an asset from an earlier design pass; that history was not rewritten.
- Removed ignored generated `scripts/__pycache__/` bytecode. The existing ignore rule remains.
- Added `app/src/main/jniLibs/` to `.gitignore`, because `build.sh` generates the Rust JNI library there and the source library is not tracked.
- Kept historical release/audit documentation and the HTML preview files: they retain history or are referenced by the v3.9.3 refactor brief. The device matrix is also retained, but its heading still names the old Candidate 3.0.1 and should be refreshed for the next v6 device run.

No Android/Kotlin behavior was intentionally changed during the cleanup. The Android resource compiler could not be run in this environment, so the removed resource references are supported by the source scan and Python resource tests—not a fresh AAPT/Gradle build.

## Prioritized next work

### P0 — Retrieve the Debug APK and execute device acceptance

1. Download the fresh `MediaGrabber-debug-pre-release-apk` artifact from [Actions run 50660238317](https://github.com/benmessaoudmohamedelghazali/MediaGrabber/actions/runs/50660238317). The sandbox could not download the artifact directly.
2. Before installation, verify the APK signature, package `com.mediahub.grabber.debug`, version code `88`, and version name `6.0.0-alpha.3-debug` with Android build tools. The Android CI job built and uploaded the APK but did not run the separate pre-release badging/signature-verification step. If Android reports a debug signing mismatch, uninstall only the older debug app—never the production app.
3. Refresh the heading/setup details in `device-validation-matrix.md` for the actual v6 candidate, then record device model/API, date, exact steps and outcome for each completed row. Prioritize MP3 codec correctness, format-selection stability, queue recovery/process death, notification/storage permissions, SAF/MediaStore publication, cancellation and updater signature checks.
4. Keep the release gate **HOLD** until the required API 29/API 34 ARM64 checks are evidenced. CI, compilation and JVM tests are not device acceptance.

### P1 — Finish the user-flow and recovery migration

1. Replace Browse's WebView dependency only after equivalent link navigation, download routing, bridge/report behavior and failure handling are covered. Preserve feature parity; do not replace working XML screens just to satisfy a visual rewrite.
2. Add integration/process-recreation tests around `MediaRequest`, picker selections and playlist plans, then exercise them on a device.
3. Test queue persistence across process death and force-stop/manual reopen, including paused jobs, interrupted RUNNING jobs, playlist/clip/MP3 intent, partial files and the download-to-publication boundary. Document any guarantee the JSON/AtomicFile design cannot provide; do not claim exactly-once publication without evidence.
4. Continue repository/use-case extraction behind the current interfaces. Keep `JobQueue` behavior stable while adding substitution and recovery coverage; consider Room or additional Gradle modules only when they reduce demonstrated coupling or risk.

### P1 — Complete privacy-sensitive integrations

1. Implement a user credential vault backed by Android Keystore encryption before persisting site credentials; define deletion, backup and migration behavior.
2. If Telegram bot/report delivery is pursued, use a small HTTPS backend with secrets held server-side, request-size/rate limits, minimal retention, and visible success/failure/retry status. Keep the report opt-in and redacted; never place bot or webhook secrets in the APK.
3. Re-review updater and engine-update assumptions against [SECURITY.md](../SECURITY.md), especially signing-key rotation policy and bundled upstream runtime components.

### P2 — Improve architecture, accessibility and release confidence

1. Keep moving feature boundaries out of the root package incrementally; avoid broad rewrites without tests or a measurable maintenance/build benefit.
2. Validate EN/FR/AR parity, RTL, keyboard/screen-reader behavior, touch targets, dark/light themes, reduced motion, low-RAM behavior, rotation and process recreation.
3. Establish and then enforce a static API/lint baseline. The current static API job is explicitly report-only and must not be described as a blocking compatibility gate.
4. Keep dependency verification and OSV coverage current; review checksum metadata changes and monitor the separately bundled engine/toolchain components identified in the security policy.

## Stable-release cutover criteria

Do not promote the v6 preview or change the launcher until all of the following are demonstrated:

- Core intake, picker, queue, gallery and settings work without requiring the retained WebView path, or an explicit product decision documents an accepted exception.
- Existing downloads, playlists, batch import, retry/resume, MediaStore/SAF, engine updates and privacy flows have regression coverage and device evidence.
- Process-death, storage/permission, accessibility, localization/RTL, Android 10+ and performance checks have recorded results.
- User credentials are encrypted at rest; diagnostic submission is consent-first and redacted; backend secrets are not in the app.
- CI builds Debug and signed Release variants, tests pass, dependency verification/security scans are reviewed, and release notes describe only shipped behavior.
- `MainActivity` remains the launcher until these gates pass; stable distribution uses the established production application ID and signing identity. Debug builds stay isolated and are never presented as production updates.

## Reference documents

- [README and build instructions](../README.md)
- [V6 architecture, progress record and definition of done](V6_REBUILD.md)
- [Debug pre-release tester guide](debug-pre-release-testing.md)
- [Device validation matrix](device-validation-matrix.md)
- [Security and update-integrity policy](../SECURITY.md)
- [Changelog](../CHANGELOG.md)
