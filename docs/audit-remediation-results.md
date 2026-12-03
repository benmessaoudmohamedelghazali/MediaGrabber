# Audit remediation results — candidate 3.0.1 (version code 31)

Implementation baseline: `a719725f1955ea03e3f9ac033554c3e953e59685`. Scope: the 12 audit bugs and related security maintenance. See [implementation plan](audit-remediation-plan.md), [security policy](../SECURITY.md), and [pending device matrix](device-validation-matrix.md).

## Bug-to-change traceability

Kotlin paths below are relative to `app/src/main/java/com/mediahub/grabber/`.

| Audit ID | Implemented correction | Verification / limitation |
|---|---|---|
| BUG-01 | `Model.kt` carries explicit audio-format intent; `Selection.kt:41` resolves it centrally for every enqueue surface. The MP3 preset forces conversion. Fallback adds audio postprocessing arguments. `DownloadService` fails explicitly if MP3 needs unavailable FFmpeg. | MP3/original planner regression tests pass. Actual output codec on a phone still needs validation. |
| BUG-02 | `Prefs.setKeepHistory`, `JobQueue`, and `JobPersistence.retained` prune terminal jobs when history is disabled, preserving active/paused work. | Retention, history cap and legacy decoding tests pass. Settings UI needs device check. |
| BUG-03 | `MainActivity.handleShareIntent` routes incoming links to AskActivity when enabled; otherwise preserves normal picker. | Compiled both variants. Incoming-intent UI check pending. No unsolicited automatic download introduced. |
| BUG-04 | `MainActivity.onResume` refreshes clipboard watching; both popup and watcher honor preference; disabling dismisses an old offer. | Compiled; clipboard/permission lifecycle device tests pending. |
| BUG-05 | `Ytdlp.inspect` no longer returns fake-refined YouTube presets. Full picker explicitly offers tap-to-load exact qualities; clipboard quick sheet remains honest presets for YouTube. Direct links skip extraction. | Compact fallback argument tests pass; real YouTube extraction remains site/network-dependent. |
| BUG-06 | `QualitySelection` restores stable identity or matching preset height/fps. If unavailable, the original selector stays available instead of silently choosing row zero. Both picker surfaces use this; media-kind tab changes reset independently. | Reordered/renamed/exact/missing/MP3/tab-selection tests pass. Device timing tests pending. |
| BUG-07 | Removed misuse of `--max-filesize`. `BenchmarkSample` uses a byte target / timed sample and wall deadline, `BenchmarkTelemetry` reads received-byte reports instead of sparse file length. Each run has unique PID and cleanup. No winner for two failed/zero runs; prior settings stay unchanged. | Sampling, timeout, telemetry and no-winner tests pass. Real engine throughput/cancellation pending. Polling can overshoot the target; this is not a strict data quota. |
| BUG-08 | `MetadataRequest` owns each caller's process and watchdog; cancel targets only that session. Picker, clipboard and playlist close their own sessions. JS retry uses the same session with a fresh process. | Overlapping sessions, timeout and pre-cancel regression tests pass. Real Android subprocess lifecycle still pending. |
| BUG-09 | Foreground notification uses `STOP_FOREGROUND_REMOVE`, including service destruction. | Compiled; Android notification appearance/removal must be checked on API 29/34. |
| BUG-10 | Complete queue planning data is persisted through AtomicFile on structural transitions. Decode restores interrupted RUNNING as QUEUED, preserves PAUSED and reads old history. Opening app resumes queued work. Recovery copy is kept on invalid history. | Full round-trip, legacy, restart status and retention tests pass. No boot receiver; exactly-once publication across a kill during MediaStore/SAF copying is not guaranteed. Writes remain synchronous on structural mutations (not progress ticks); large-batch latency needs device testing. |
| BUG-11 | Kotlin fallback now includes merge intent, MP3 processing, compact metadata prints and playlist start/limit pagination. Service uses current plan merge capability. | Fallback contract tests pass. This is not a claim of exhaustive byte-for-byte equality of every Rust/Kotlin tuning flag. |
| BUG-12 | Direct-media quick metadata no longer claims an exact list is loading. | Direct MP3 status regression test passes; UI check pending. |

## Security changes

- `url 2.4.1 → 2.5.9`, transitive `idna 0.4.0 → 1.1.0`; `org.json` test library `20240303 → 20260719`. Cargo.lock regenerated; HTTP/IDN/credential rejection tests added.
- Resolved Maven scanning exposed additional runtime advisories not visible in the audit's direct-only graph. Targeted same-major fixes: Jackson family via `2.18.11` BOM; Guava `33.7.2-android`; Commons IO `2.15.1`; Commons Compress `1.26.0`; its transitive Commons Lang constrained to `3.18.0`. No broad AndroidX/engine upgrade.
- Compatibility tests exercise Jackson VideoInfo mapping and archive/IO APIs. On-device engine unpack and all download paths remain release gates.
- Central diagnostics redaction removes full URLs and common credential/header values before in-memory storage.
- APK updater enforces HTTPS, random cache filename, 250 MiB bound, transfer completeness, same package, strictly higher version code and exact installed signer set before installer handoff. Android installer is the final cryptographic authority; signing-key rotation deliberately rejected until lineage policy exists.
- Existing Actions pinned to actual upstream SHAs, with Dependabot retained. Release secrets passed via environment variables rather than interpolated shell source; signing files cleaned with `if: always()`.
- Official Gradle wrapper archive SHA-256 pinned. Dependency-verification metadata generated from real resolved HTTPS artifacts, including fetched macOS/Windows aapt2 hashes; strict verification run without automatic regeneration. Bootstrap is trust-on-first-use, not independent proof of upstream integrity.
- Standard-library OSV scanner runs against Cargo.lock/direct Maven and resolved Maven graph. Advisory, service/network failure and incomplete results fail closed; 4 scanner tests cover this behavior. OSV does not cover every embedded Python/native package or all Gradle plugin dependencies.
- `build.sh` uses locked Cargo resolution and respects external `CARGO_TARGET_DIR`. Native ARM64 binary rebuilt from patched sources, with ELF LOAD alignment `0x4000` (16 KiB).

## Checks and evidence

- **80 JVM tests**, 14 classes, **0 failures, 0 errors, 0 skipped** (50 existing + 30 added).
- **23 Rust tests**, **0 failures** (20 existing + 3 added).
- **4 Python security-scanner tests**, all passed.
- Debug and unsigned release APK compilation succeeded; strict SHA-256 dependency verification succeeded. A final source-frozen rerun is recorded in the external evidence folder.
- OSV full inventory: **163 coordinates, 0 affected** at implementation scan time. This is time-sensitive and does not guarantee absence of vulnerabilities.
- Gitleaks v8.30.1 source-snapshot scan: **no leaks found**. Does not claim complete historical Git secret scanning.
- Android XML, workflow YAML, shell syntax and `git diff --check` validated.
- APK configuration inspected: application `com.mediahub.grabber`, version `3.0.1` / code `31`, min SDK `29`, target/compile SDK `34`, ARM64 only. Rebuilt native library verified inside APKs; debug signature verified. Local release is **unsigned**, not a production update.
- Non-fatal existing warnings remain: unused parameters, manifest `extractNativeLibs`, and libraries not stripped by Android tooling. R8 and resource shrinking remain disabled.

Machine-readable evidence and build logs are retained outside source in `/home/user/MediaGrabber-remediation/evidence/`. No credentials or private signing material are included. The plan and pending device matrix are committed with these changes.

## Not claimed / release gate

No emulator or physical-device acceptance run, real network benchmark, production update installation, MediaStore/SAF lifecycle test, or signed production release was performed here. Compilation and unit tests are not substitutes. Follow the pending matrix before publishing. Existing `v3.0.0` and its signed APK are left untouched; no tag is moved. Optional audit features (batch-quality import expansion, thumbnails, UI rewrite, reboot scheduler) are not included in this correctness/security batch.

GitHub CI status must be checked separately after pushing; local results above are not presented as remote CI results. Keep the previous signed release as rollback and preserve history/recovery files.

## First remote CI correction

The first remote run stopped during dependency verification, before JVM tests: Maven Central exposed JUnit BOM 5.9.2/5.9.3 `.module` variants not present in the local cached graph. Their actual upstream HTTPS files were fetched, parsed, SHA-256 hashed and added explicitly; verification was not disabled or regenerated blindly. Remote CI is rerun on the follow-up commit.
