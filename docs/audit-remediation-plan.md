# MediaGrabber audit remediation — implementation plan

Date: 2026-12-02. Baseline: a719725f1955ea03e3f9ac033554c3e953e59685.
Authorization: implement all audit bugs and the security maintenance identified in the audit. No release/tag replacement until validation. No Play/AAB, R8, ABI expansion, SDK increases, broad dependency/UI upgrades.

## Decisions resolving audit ambiguities
- Selecting the MP3 row always requests MP3; the separate conversion toggle remains useful for other audio rows.
- Ask-before-download ON opens the confirmation screen for incoming shared/viewed links; OFF preserves the full picker (never an unsolicited download).
- Offer-copied-links governs both the foreground clipboard sheet and notification. A preference change takes effect on return from Settings.
- Preserve the user's semantic quality choice during metadata updates. If no exact replacement exists, retain the selected preset rather than silently choosing a different format.
- YouTube keeps instant presets, with an explicit Load exact qualities action; generic pages continue automatic refinement. Direct-file links never promise an exact list is loading.
- Persist queued/running/paused jobs; restore interrupted RUNNING as QUEUED when the app/service next loads. No boot receiver or automatic force-stop bypass. Cap finished history only. Keep-finished OFF removes terminal rows, not active/paused work.
- Benchmark the existing public video for a bounded time/byte target using a per-execution process and measured downloaded bytes; never treat a skipped/empty run as success, never overwrite a valid prior engine on total failure. Do not introduce a new telemetry/test-asset host.

## Milestone 1 — output correctness and UI controls
1. Add explicit audio-format intent to FormatRow and resolve conversion centrally in Enqueuer (BUG-01). Cover original audio and MP3 in tests.
2. Extract semantic selection restoration; use it on both picker surfaces (BUG-06). Preserve unavailable choices explicitly.
3. Wire incoming-link confirmation, clipboard resume/preference handling, finished-history pruning, and correct direct-link text (BUG-02/03/04/12).
4. Remove rather than detach the service notification on exit (BUG-09).
Acceptance: MP3 generates conversion arguments in both planners; original audio is unchanged. Refinement cannot silently replace the user's choice. Toggles have immediate documented effects. No orphan foreground notification.

## Milestone 2 — metadata, benchmark, fallback
1. Replace global metadata PID/cancel flag with caller-owned request sessions, local watchdog state and targeted cancellation (BUG-08).
2. Add an honest explicit exact-format request for YouTube; only mark real metadata as refined (BUG-05).
3. Bound speed measurements and report unsuccessful measurement without a winner (BUG-07); serialize benchmark runs and clean files/processes in finally.
4. Match Rust merge, MP3, and list pagination rules in Kotlin fallback (BUG-11); add argument tests.
Acceptance: overlapping sessions cannot cancel each other; cancel affects only the caller. No false refined state. Empty/failed benchmarks preserve prior settings. Fallback has matching contract behavior.

## Milestone 3 — durable queue
1. Extract a backward-compatible JSON codec that persists the full job plan, selectors, playlist/clip parameters and existing history fields (BUG-10).
2. Atomic, serialized writes on structural transitions; progress ticks do not cause disk writes. Preserve all active jobs and cap only finished history.
3. Restore stale RUNNING jobs once, on load; reset transient speed/ETA. Resume when user opens app, not on reboot.
Acceptance: round-trip all planning fields; read old history; interrupted work survives, paused jobs stay paused; keep-finished OFF removes only terminal jobs. Existing output/security paths unchanged.

## Milestone 4 — isolated security maintenance
1. Re-query advisories and verify available patched releases. Update url/idna and test-only org.json minimally; regenerate Cargo.lock and run URL/IDN/credential rejection tests. No unnecessary new app dependency.
2. Redact URL-like values centrally in diagnostic messages; test token/query/credential cases.
3. Verify APK package/version/signing identity before offering installation, in addition to Android installer enforcement; preserve scoped FileProvider and HTTPS. Document engine-updater trust boundary.
4. SHA-pin existing Actions using upstream-resolved commits; keep Dependabot. Add a fail-closed OSV scan in CI for locked Rust/direct Maven dependencies and resolved Gradle artifacts where obtainable. Add Gradle SHA-256 verification only from actually resolved artifacts, never invented hashes; if resolution unavailable document the blocked step rather than accepting unverified metadata.
Acceptance: changed coordinates have no OSV matches; Rust tests pass; no URLs/secrets in diagnostic exports; invalid APK identity rejected; security checks fail on known advisories/network scan failure. No signing secrets requested or committed.

## Milestone 5 — validation and handoff
- Run Rust suite, Kotlin/JVM tests, source checks, YAML/XML parsing, shell syntax, git diff --check, dependency scans, and Android debug build if SDK/toolchain can be provisioned safely outside source.
- Save machine-readable test/security logs outside repository. Test coverage reports are not fabricated; unavailable Android/emulator checks listed explicitly.
- Device matrix still required: API 29/34, share/clipboard settings, MP3 and original audio, YouTube exact action, non-YouTube/direct links, notifications, concurrent metadata cancel, queue process death, default MediaStore and SAF destinations, speed test offline/online.
- Deliver code and a completion report mapping BUG-01..12/security work to changes, checks and remaining limitations. Do not publish a replacement signed release before checks pass. GitHub push requires fresh user-granted authorization if unavailable.

## Dependencies / sequencing / rollback
Output-intent and selection helpers precede UI wiring; request sessions precede exact loading; codec precedes queue transition persistence; security dependency changes isolated from behavior changes. Changes are localized and reviewable; existing history JSON remains readable by old versions (additional fields ignored). Roll back individual changes or restore the baseline; preserve history.json and the previous release APK. Never roll back a security patch silently. No automatic release/tag movement in this work.

## Scope refinement during implementation
After JDK 17 and the Android SDK became available locally, a resolved graph scan exposed additional vulnerable transitive runtime components that were outside the audit's direct-only Maven scan. The security phase therefore also aligns Jackson using the 2.18.11 BOM and constrains Guava Android 33.7.2, Commons IO 2.15.1 and Commons Compress 1.26.0, subject to a clean resolved-graph re-scan. Same-major constraints were chosen over a broad engine/UI upgrade or a new runtime security library. Regression checks exercise Jackson's VideoInfo mapping and existing archive/IO entry points.

Version 3.0.1 / code 31 is the candidate version; no release tag is moved automatically. Local release builds are unsigned without the maintainer's private CI signing configuration. Gradle dependency metadata is generated from actually resolved artifacts, then validated in strict read-only mode; its trust-on-first-use limitation is documented in SECURITY.md. Existing release secrets are passed via environment variables rather than injected into shell source, and temporary signing files are cleaned even on failure.

A second resolved scan found GHSA-j288-q9x7-2f5v in Commons Lang 3.14.0 introduced transitively by the patched archive library. Constrain it to verified-fixed 3.18.0 as well. Patched Commons Compress brings required transitive IO/Lang/codec support; these are justified by repairing archive-parser advisories. The alternative (removing/replacing the download engine's archive extraction) would be substantially more behavior-changing and was rejected.
