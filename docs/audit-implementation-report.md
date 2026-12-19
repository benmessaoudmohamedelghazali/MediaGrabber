# MediaGrabber repository audit and remediation report

**Audit baseline:** `main` at `055e3448bc5c7ab416ae3c316f8c6861857f1b6f`  
**Remediation branch:** `audit/secure-debug-pre-release`  
**Audit date:** 2026-12-19  
**App baseline reported by Gradle:** 5.9.1 (versionCode 81)  
**Latest published test pre-release observed:** `v5.9.5` (the app Gradle version did not match the tag)

## Executive summary

MediaGrabber is a substantial Android application with a Kotlin/Android UI, a local HTML/JavaScript WebView home screen, a download service built around yt-dlp/FFmpeg/aria2, a Rust JNI planning core, and MediaStore/SAF publication. The repository also contains a meaningful amount of CI, security scanning, dependency-verification metadata, and regression tests.

The repository's latest main-branch Android/Rust CI run was green at the audit baseline. Recent earlier runs had failed in Rust planner/security-scanner tests, and the immediately following commits corrected fixtures and test assumptions. A successful CI run is useful evidence, but does not replace device testing for Android storage, installer/signature, foreground-service, notification, and WebView behaviour.

The audit identified five actionable findings and created GitHub issues #36–#40. Remediation is being developed on an isolated branch; no changes are made directly to `main`.

## Scope and method

The audit inventoried the recursive repository tree (119 Kotlin source/test/debug/release files at the audited revision), Android resources and manifest, HTML WebView UI, Gradle configuration and wrapper, Rust crate manifest/core, build script, CI and release workflows, dependency inventory/verification file, README, existing audit documents, open issues/PRs, recent commits, and current workflow/release history.

The deeper source review concentrated on the app's user-critical and trust-boundary paths:
- WebView JavaScript bridge and HTML rendering.
- URL intake, format selection and enqueueing.
- Queue persistence and Room integration.
- MediaStore catalog, filesystem path handling and FileProvider exposure.
- Release version/signature/updater policy.
- Debug signing, diagnostics and build artifacts.
- Gradle dependency verification and CI security scans.

This is a static source/configuration audit. It does not claim full line-by-line formal verification of every Kotlin source file, live network extraction tests against all supported sites, physical Android-device testing, or production-keystore validation.

## Findings

### F-01 — WebView content-to-native trust boundary (P1)

**GitHub issue:** [#36](https://github.com/benmessaoudmohamedelghazali/MediaGrabber/issues/36)

The WebView is intentionally local and has a restrictive navigation policy, but its JavaScript bridge exposes privileged native operations. The download renderer previously interpolated metadata such as title, source, quality, job ID and file path into `innerHTML` and inline JavaScript handlers. Those values originate in externally extracted/persisted media metadata. This creates an injection boundary into a WebView that can call native file and download bridge methods.

The native file bridge also accepted arbitrary paths for open/share. The delete prefix check used a plain string prefix, which does not provide a path-segment boundary. The FileProvider configuration exposed the entire external-storage root as a configured path.

**Remediation on branch:** HTML-escape metadata and attributes, remove data-derived inline JavaScript handlers, delegate clicks from static listeners, require canonical regular files registered in the completed queue/catalog before native open/share/delete, enforce a separator-aware child check for deletion, and remove the broad external-storage FileProvider root.

**Remaining validation:** run the WebView regression tests and verify real Gallery/playback/share/delete paths on Android 10+ and a recent Android release, including a custom SAF destination.

### F-02 — WebView format picker displayed fictitious options and ignored selection (P1)

**GitHub issue:** [#37](https://github.com/benmessaoudmohamedelghazali/MediaGrabber/issues/37)

The HTML quality sheet presented fixed example formats and estimated sizes, while selection only changed CSS. The JavaScript bridge sent only the URL, and the native handler always enqueued a best-video preset. Consequently an apparent Audio/MP3/Photo/720p selection did not control the actual output.

The native app already has a real metadata-driven picker and playlist route. The WebView screen should reuse that tested pipeline rather than implement a second format-selection engine.

**Remediation on branch:** remove the fictional format ladder and route a validated HTTP(S) URL through metadata inspection into the existing `PickActivity` or `PlaylistActivity`. The existing native picker owns format selection and queue creation.

**Remaining validation:** test video, audio-only, MP3, photo, direct-media URL and playlist selection against representative supported providers.

### F-03 — App version regressed behind an already published test build (P1)

**GitHub issue:** [#38](https://github.com/benmessaoudmohamedelghazali/MediaGrabber/issues/38)

The inspected Gradle source declared versionName 5.9.1/versionCode 81, while an earlier published test commit had versionName 5.9.4/versionCode 84 and the latest pre-release tag was v5.9.5. The app updater explicitly rejects any APK whose versionCode is not greater than the installed code. An installation of the already published 84 build therefore cannot accept a new 81 build as an upgrade. The WebView Settings/About/footer also showed hard-coded v5.0.0.

**Remediation on branch:** bump to 5.9.6/versionCode 85, source displayed version labels from generated build metadata, and add release preflight that rejects tag/Gradle version mismatches and version codes at or below the last published test baseline.

**Remaining validation:** confirm the generated version shown in a built debug APK and verify in-place production update compatibility only with the real production signer.

### F-04 — Room persistence was an unused write-only mirror; Gradle verification had been disabled (P1/P2)

**GitHub issue:** [#39](https://github.com/benmessaoudmohamedelghazali/MediaGrabber/issues/39)

The queue's load path still restored jobs from AtomicFile-backed `history.json`. Saves also launched asynchronous Room writes and a one-time JSON-to-Room copy, but subsequent startup did not read Room. This introduced a second persistence layer without making it authoritative; the Room database additionally used destructive fallback migration.

The active Gradle dependency verification file had been renamed to `verification-metadata.xml.disabled`, meaning Gradle no longer loaded the repository's 384-component checksum inventory. OSV advisory scans are valuable, but do not replace artifact checksum verification.

**Remediation on branch:** retain the established AtomicFile JSON implementation as the single queue source of truth, remove the unused Room classes/dependencies/Kapt configuration, restore the reviewed metadata at Gradle's active `gradle/verification-metadata.xml` filename, and remove the disabled copy.

**Remaining validation:** strict dependency verification must succeed in CI after resolution of the complete debug/test/release graph. Any new dependency must have its checksum reviewed and committed with the dependency change.

### F-05 — Debug build was not isolated and developer diagnostics were not reachable (P2)

**GitHub issue:** [#40](https://github.com/benmessaoudmohamedelghazali/MediaGrabber/issues/40)

The repo contained a committed debug keystore configured with the known Android debug password/alias. Debug and production builds shared the same application ID, and the debug build could even use the release key when configured. This makes it too easy to distribute a test build that collides with a production installation or is mistaken for a production update.

A useful `DeveloperDiagnostics` implementation already existed only in `src/debug`, but the WebView Settings UI did not expose it.

**Remediation on branch:** give debug builds a `.debug` application ID suffix and `-debug` version suffix; let Gradle use its normal local debug signing identity; remove the committed debug keystore; expose a debug-only Settings entry that runs the local diagnostics and allows the tester to copy the redacted report. CI debug artifacts are renamed to make their pre-release status explicit.

**Remaining validation:** install the tester APK side-by-side with a production build; confirm debug diagnostics are visible only in debug; inspect the copied report for redaction and exercise the existing self-checks.

## Other reviewed areas and observations

- **Download execution:** recent commits corrected a missing aria2 fixture path and a playlist-height selector early-return bug. Latest main CI passed the Rust and Android build/test jobs; retain these regression tests.
- **Release workflow:** signing material is loaded from GitHub secrets after test/security steps and removed at job end. Add the new tag/version preflight before any signing/publishing step.
- **Static API/lint:** current lint job is report-only/continue-on-error. This is an intentional baseline policy in the existing workflow, not a demonstrated compile defect; use the uploaded lint report to decide which findings can safely become blocking.
- **Android compatibility:** minSdk 29 and arm64-v8a are explicit. Real API 29 and modern device smoke tests remain necessary for storage/SAF, WebView, foreground service, notifications and package installation.
- **Documentation:** README and HTML contained stale version references; HTML labels are now build-derived. README still needs a fuller version/current-pre-release refresh as a follow-up.
- **Open dependency PRs:** several Dependabot PRs remain open. They should be merged only with strict checksum verification and green CI; do not batch-merge without reviewing the resolved artifact graph.
- **Existing closed audit:** issue #35 covered prior v5.1.0 launcher, clipboard, queue, and UI defects. Those historical findings are not blindly reopened; this audit focuses on current source that remains actionable.

## Implementation sequence

1. **Security boundary:** safe HTML renderer, static event delegation, canonical app-owned file policy, reduced FileProvider paths, regression tests.
2. **Functional correctness:** route WebView URL intake to existing real extraction and picker activities; remove fabricated format data.
3. **Release consistency:** bump versionName/versionCode, bind UI labels to the build, validate tag/version/code before release.
4. **Data and supply chain:** select AtomicFile JSON as the single queue store for now, remove unused Room, restore strict checksum verification.
5. **Tester experience:** isolate debug package/signing, expose debug diagnostics, publish a clearly named CI debug artifact.
6. **Validation:** Python regression suite, Rust `cargo test --locked`, Gradle JVM tests, dependency verification/OSV scan, APK assembly and device smoke tests.

## Acceptance / release gate

A tester build is ready for broader device testing only after the draft PR's CI succeeds. A stable release remains gated on:
- full Python/Rust/JVM checks and strict Gradle dependency verification;
- resolved dependency OSV scan;
- a debug APK with the isolated `.debug` package ID;
- physical device checks covering real video/audio/MP3/photo/playlist choices, pause/cancel/retry, gallery/open/share/delete, app update identity and Android 10+ storage;
- production signing verification with the real release keystore;
- exact tag/Gradle version match.

No stable release should be published from the audit branch before those gates pass.
