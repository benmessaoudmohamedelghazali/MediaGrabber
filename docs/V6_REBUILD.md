# MediaGrabber v6 rebuild

## Objective

Replace the current mixed WebView/native presentation with a maintainable Android application whose navigation, screens, state, and download workflow are native and feature-oriented. Preserve the proven extraction and transfer capabilities while redesigning the experience and eliminating avoidable latency between link intake and download start.

## Product principles

- Link intake must be immediate: paste, share, open-with, and clipboard flows converge on one intake pipeline.
- Metadata preview is non-blocking. A fast preview is shown first; format discovery continues asynchronously and never blocks queue operations.
- Queue state is durable and observable. UI state is derived from one source of truth and survives process death.
- Errors are actionable and explain the failed stage, retryability, and next step.
- UI is native, adaptive, accessible, localized, and consistent in light/dark themes.
- Privacy is explicit: no silent log upload, no credential persistence without user consent, and no analytics by default.

## Target architecture

```text
app/
  navigation/                 App shell, destinations, deep links
  core/
    model/                    Domain entities and result/error types
    designsystem/             Tokens, components, typography, icons
    platform/                 MediaStore, SAF, notifications, clipboard
    diagnostics/              Redaction, local report bundle, consent
  data/
    downloads/                Queue persistence and download repositories
    media/                    Gallery and MediaStore repository
    settings/                 Preferences and credential vault
    support/                   Support configuration
    telegram/                  Secure backend API client (no bot secret)
  domain/
    intake/                   URL normalization and intake use cases
    metadata/                 Fast preview and format discovery
    download/                 Scheduling, resume, retry, cancellation
    reports/                  Bug report preparation/submission
  feature/
    home/                     Paste/share/clipboard intake
    picker/                   Format, quality, audio and trim selection
    queue/                     Active/completed/failed downloads
    gallery/                  Saved media and media actions
    browser/                  In-app browsing
    settings/                 Engine, storage, privacy, credentials
    support/                  Support methods
    community/                Telegram community and report status
  engine/                     Existing yt-dlp/aria2/FFmpeg/Rust adapters
native/
  rust/                       JNI planner and batch parsing
```

The exact module boundaries may initially be Kotlin packages in the existing Android module; Gradle modules are introduced only where they reduce coupling and build cost. The engine is wrapped behind interfaces before any implementation is replaced.

## UI and interaction

- Native edge-to-edge app shell with a clear primary Grab action and persistent bottom navigation.
- Home: one prominent URL field, paste action, clipboard affordance, recent links, and fast preview.
- Preview: title/thumbnail first, source and duration, then a clear format/quality choice; no fabricated formats.
- Queue: compact list with progress, speed, ETA, state, retry reason, and batch actions.
- Gallery: filters for video/audio/photos, search, multi-select, and safe share/delete.
- Settings: grouped searchable preferences, engine health, storage, privacy, support, and diagnostics.
- Design system: semantic colors, spacing/type scales, reusable cards/sheets/buttons, reduced-motion support, and proper touch targets.
- Locales: preserve English, French, and Arabic including RTL validation.

## Implemented UI consistency pass

The first v6 feedback pass keeps the existing XML activities as the visual baseline and applies shared rules before any larger module migration:

- Main and Gallery use one active bottom-navigation treatment, including the same pill geometry, typography, icon tint and selected state.
- Preference sections are grouped by purpose. Behavior and media-option switches share one glass surface with dividers instead of appearing as a stack of unrelated cards.
- Settings row icons use a 40dp rounded tile with a centered 24dp glyph. The glyph set uses rounded 1.8dp outlines; the four primary navigation glyphs use the same 24-unit viewport at a compact 20dp rendered size.
- Brand artwork, notification glyphs, media placeholders and radio-state indicators remain intentional exceptions because they have different visual roles.
- Runtime palette changes cover static XML accent surfaces, theme segments, parallel-download chips, navigation and icon tints.
- Settings category jumps calculate the position of nested controls, so search shortcuts continue to work after preferences are grouped.

## Provider feedback and privacy refinements

- A rejected numeric YouTube itag is classified separately from a network/engine failure. The retry drops the stale itag and uses a semantic quality selector, retaining the chosen maximum height when available.
- Format sizes use exact byte counts first, provider estimates second, then an explicitly marked bitrate × duration estimate. Missing source data remains “size unknown”.
- Public Instagram metadata requests do not forward WebView cookies. Public post-page redirects stay HTTPS and within the same supported platform family.
- Instagram and general inspection diagnostics keep stage/status information but do not store raw post URLs, post paths, shortcode IDs or raw exception messages.
- The existing report path remains opt-in: the user confirms before a redacted report is sent to the configured HTTPS relay. Relay credentials and Telegram bot secrets stay outside the app source and APK.

## Download pipeline

1. Normalize and validate the URL on intake.
2. Start fast metadata probing on IO without holding the UI thread.
3. Display preview as soon as available and launch full format discovery independently.
4. Allow a fast default action when the user enables it; otherwise require a real format choice.
5. Submit a typed download request to the scheduler.
6. Persist state transitions and staging checkpoints; expose progress via Flow.
7. Resume/retry based on an explicit recovery descriptor, not by restarting blindly.
8. Publish through MediaStore/SAF and reconcile interrupted publication.

## Credentials, support and Telegram

- Keep payment/support identifiers in ignored local build configuration or CI secrets; public builds show only configured methods.
- User-specific site credentials/cookies belong in Android Keystore-backed encrypted storage. Never put passwords, cookies, bot tokens, webhook secrets, or private keys in BuildConfig or source control.
- Telegram group/community links are public configuration and may be opened through Android intents.
- Bug reports are opt-in. The app creates a redacted report preview and requires confirmation before submission.
- Telegram bot delivery must go through a small HTTPS backend or serverless function. The bot token is stored only as a backend secret. Backend validates request size, rate limits, rejects arbitrary file/URL forwarding, and logs delivery status without collecting unnecessary personal data.
- Report payload includes app version, Android/API level, device model (coarsened where possible), failure stage/code, and redacted diagnostic excerpt. Raw URLs, auth headers, cookies, filesystem paths, and account identifiers are excluded.
- Credentials required for support/payment integrations are supplied by the maintainer through a private secret channel; they are never requested in public issues or committed to Git.

## Migration plan

1. **Foundation:** document architecture, add native app shell/design tokens, define domain interfaces and state models, establish tests.
2. **Intake and picker:** move all user link intake to native screens and unify fast preview/format discovery.
3. **Queue and recovery:** connect existing scheduler/persistence through repositories; preserve resume, retries, playlists, batch import, and background service.
4. **Media and settings:** native gallery, SAF, credential vault, support configuration, localization, accessibility.
5. **Community and diagnostics:** safe Telegram group entry, consent-first report preview, backend integration contract, retryable submission state.
6. **Hardening:** unit/instrumentation/UI tests, dependency verification, startup/performance profiling, release signing and migration tests.
7. **Cutover:** make the new native activity the launcher only after feature parity and device testing. Keep rollback path until stable release.

## Definition of done

- No WebView is required for core navigation, link intake, picker, queue, gallery, or settings.
- Fast metadata preview is responsive and never blocks queue actions.
- Existing downloads, playlists, batch imports, retries, resume, MediaStore/SAF, and engine updates have regression coverage.
- User credentials are encrypted at rest and never included in reports.
- Bug submission is opt-in, redacted, rate-limited server-side, and has visible success/failure feedback.
- English/French/Arabic and RTL pass UI checks.
- Accessibility, dark mode, rotation/process recreation, and Android 10+ are tested.
- CI builds debug and release variants, runs tests, and verifies dependency checksums.
- README and release notes match shipped capabilities, not planned features.

## Progress and migration record

### Snapshot at 6.0.0-alpha.3 (2026-12-20)

The v6 rebuild is tracked by [issue #44](https://github.com/benmessaoudmohamedelghazali/MediaGrabber/issues/44). The first feedback implementation landed in [PR #45](https://github.com/benmessaoudmohamedelghazali/MediaGrabber/pull/45); the build-identity/debug-preview follow-up landed in [PR #46](https://github.com/benmessaoudmohamedelghazali/MediaGrabber/pull/46). The issue remains open: these changes are an incremental preview, not completion of the rebuild. GitHub reported the Android, Rust, static-compatibility and alpha-preview publication checks passing for #46. That is not physical-device acceptance.

The attempted standalone `V6HomeActivity` was removed before this baseline. `MainActivity` and its established XML shell remain the only launcher. It has native Grab and Downloads surfaces, but Browse is still a WebView; the old `WebHomeActivity`/HTML bridge also remains in source. Most application classes are still in the root `com.mediahub.grabber` package, with only `engine` and `ui` subpackages. Queue, gallery and settings functionality exists, but repositories/use cases and a credential vault/backend have not been migrated to the target architecture. Do not describe alpha.3 as a fully native app or switch the production launcher on this basis.

### Increment completed after the alpha.3 baseline

The first small Phase 1/2 migration step is a shared, Android-independent intake contract in `app/src/main/java/com/mediahub/grabber/domain/intake/LinkIntake.kt`:

- Share, paste, in-app clipboard, clipboard notification, Ask, browser-page Grab and the retained WebView bridge now validate/route through the same parser before starting inspection.
- Only absolute HTTP(S) URLs with a valid host are accepted; embedded credentials, malformed authorities and out-of-range ports are rejected. Text extraction removes unmatched sentence punctuation and handles IDN hosts.
- Playlist classification is based on URL path/query components, not substring matches. A single YouTube video with `list=` remains a video, so the default picker action cannot silently expand to the whole playlist. Collection links use the picker/list flow rather than the clipboard sheet's single-item enqueue path.
- `Playlist.looksLikePlaylist` delegates to this contract. JVM regression tests were added for validation, punctuation, IDN, playlists, and video-in-playlist routing; a source-level test pins the entry-point wiring.

Current-branch checks: all 65 Python source/resource/security tests passed, XML resources parsed, and `git diff --check` passed. The JVM/Android build could not run locally because this workspace has no Java/JDK or Android SDK; the new Kotlin tests still need CI execution. No physical-device acceptance is claimed.

This was intentionally a boundary extraction, not a new screen or launcher cutover. The next Phase 2 step was to move intake/preview state out of Activity globals and make the picker consume an explicit request/state model while preserving the current XML surfaces.

### Explicit media-request handoff (current branch)

The next Phase 2 step is implemented on this branch:

- `MediaRequest` carries the validated link, preview metadata, refinement status, and derived collection/playlist routing as an immutable, serializable handoff. Main, Ask, Browse's retained bridge, and the clipboard sheet attach it to an explicit Activity `Intent`; picker and playlist destinations read it from the `Intent` and restore it from saved instance state.
- Removed the process-wide `Selection` singleton and its shared thumbnail job. Preview thumbnail loading is now owned by the picker lifecycle, and `Enqueuer` lives in its own source file.
- The picker restores its selected tab, format identity, MP3 choice, trim visibility, and latest request metadata after recreation. The playlist screen restores quality and selected item keys when the flat list is refreshed.
- Added JVM coverage for request serialization/routing, playlist-selection restoration and local-path redaction; the existing queue-isolation tests now exercise the repository contract. Source checks pin request handoff, queue-boundary wiring and consent-before-upload. All 68 Python source/resource/security tests pass, XML resources parse, and `git diff --check` is clean. `./gradlew :app:testDebugUnitTest --no-daemon` still cannot start because Java/JDK is absent; the Android SDK is also unavailable.

This removes the cross-Activity mutable handoff; it does not complete Phase 2. Browse still uses WebView, and there has been no device/process-death acceptance yet.

### Queue repository boundary (current branch)

Runtime queue consumers now depend on `data/downloads/DownloadQueueRepository` through `DownloadRepositories.queue`. The existing `JobQueue` AtomicFile/StateFlow implementation supplies the contract, and the Activity, service, coordinator, preferences, gallery, and enqueue paths no longer call that concrete singleton directly. Existing durable-write, recovery, retry and playlist-order behavior is intentionally unchanged. This is a package/API boundary, not a Room migration or a claim of completed recovery acceptance; repository substitution and process-death/device tests remain outstanding.

### Consent-first diagnostics (current branch)

`LogReporter` now separates local report preparation from network submission. Both Settings and the retained WebView bridge use a shared dialog that displays a redacted preview (URLs, Android file paths, credential material and IP addresses are masked); the only submit call is behind an explicit Send button, and cancel sends nothing. The HTTPS relay remains an externally configured dependency, and retryable delivery/status persistence is not implemented.

### Remaining phase status

1. **Foundation — partial.** The target architecture and design direction are documented; the intake rules and queue contract now have package boundaries. No Gradle feature modules, injected repository/use cases, or complete domain/state boundaries yet.
2. **Intake and picker — in progress.** Link parsing/routing is unified and Activity handoff now uses an immutable `MediaRequest`; request, preview and user-choice state survive recreation without a process-wide selection singleton. Browse still uses WebView, and native browse replacement plus end-to-end/device acceptance remain outstanding.
3. **Queue and recovery — partial.** Runtime callers now use the `DownloadQueueRepository` contract; the concrete singleton and AtomicFile persistence remain in the existing implementation. Queue repository/use-case ownership, process-death/device acceptance and broader recovery tests remain pending.
4. **Media and settings — existing screens, architecture/security work pending.** Gallery/SAF and settings remain available, but the Keystore-backed credential vault is not implemented.
5. **Community and diagnostics — partial.** Public Telegram links and a shared redacted report-preview/consent path now exist; secure relay/backend delivery state and retryable submission remain follow-up work.
6. **Hardening — partial.** CI and JVM/source tests exist. Real API 29/34 device, storage-consent, process-death, accessibility and performance acceptance remains outstanding.
7. **Cutover — not ready.** Keep `MainActivity` as launcher until the definition of done and device matrix are satisfied.
