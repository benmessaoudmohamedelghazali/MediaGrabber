# Changelog

## v6.0.0-alpha.4 — Explicit intake and queue boundaries (version code 89, debug test build)

- Advances the side-by-side tester build from alpha 3 / version code 88 to **alpha 4 / version code 89** because alpha 3 is already published; this is still a debug preview, not a stable release.
- Consolidates paste, share/Open With, clipboard, Ask, browser and retained WebView-bridge URL validation/routing in the shared `LinkIntake` contract.
- Replaces process-wide picker selection handoff with an explicit serializable `MediaRequest`; picker and playlist selections restore through saved state.
- Adds the `DownloadQueueRepository` boundary while retaining the existing AtomicFile/StateFlow `JobQueue` implementation and persistence behavior.
- Bug reports now share a redacted preview and require explicit user confirmation before sending.
- Published as the debug-only GitHub pre-release `debug-v6.0.0-alpha.4`; the release workflow verifies package, version and signature before attaching the APK. No stable release or production tag is created.

## v6.0.0-alpha.3 — Build identity (version code 88, debug pre-release)

- **Why alpha.1 looked unchanged:** the debug build installs as `com.mediahub.grabber.debug` beside the stable app
  but shared its name and icon, so testers kept opening the stable app. Debug builds are now labelled
  **Media Grabber DEBUG** (en/fr/ar).
- Settings footer now shows `version (code) · commit` from `BuildConfig`, so an installed build can be matched to
  the exact source commit it was built from (`BUILD_COMMIT`, from `GITHUB_SHA` or `git rev-parse`).
- Debug pre-release CI now checks the built APK's `versionCode` and `versionName` with `aapt`, not just its package
  name, and the published-version floor is raised to 87 (alpha.2).
- Version bumped from 6.0.0-alpha.2 (87) to 6.0.0-alpha.3 (88). Published as the debug-only pre-release `debug-v6.0.0-alpha.3`; no stable release or production tag was created.

## v3.9.3 — Design pass + settings repair (version code 53)

Two things ship together: the designer's v3.9.3 pass (issue #18) and the settings defects reported from
a phone running 3.9.2. The design work arrived uncompiled — its first real build produced eight errors —
so it was repaired and reviewed here, not merged on trust.

### Design pass
- Tactile cards: radius-masked ripple on tappable cards, press-spring on nav tabs, motion-gated throughout.
- **Swipe direction corrected and unit-tested.** `TabNavigation.navDragStep` is a pure function: rightward ⇒
  previous section, RTL mirrored, one section per gesture, threshold at 20% of a tab width, Gallery excluded
  from drag targets (tap only). `resolveNearestTarget` and `stepTarget` join it, so an excluded index is
  stepped *over* rather than treated as a neighbour — Browse ↔ Downloads was unreachable while they were not.
- **Nav bar alignment.** A single sliding glass indicator (`navIndicator`) travels to the active tab on every
  switch, both directions; tab backgrounds are transparent so the pill stays visible as it moves. Content
  slides in from the destination's side (`slideContentTo`), mirrored in RTL. Reduced motion keeps the state
  change and drops the movement.
- Insets: one `nav_reserve` token (88dp = nav height 68dp + s4) consumed by Home and Gallery, so nothing is
  drawn under the bar.
- Gallery: sharp placeholder art and icon instead of the blurred glyph, edge-faded chip rows, header aligned
  with the rest of the app.

### Settings repair (reported from the shipped 3.9.2)

- **Every settings toggle row had no label.** `applyToggle()` set the switch state, the title *colour* and the icon, but never the title or subtitle text, and `item_toggle.xml` carries no default `android:text`. All eight rows rendered as an icon and a switch with a blank middle — for every user. Titles and subtitles are now passed per row, in English, Arabic and French.
- **Three settings icons rendered as solid accent blobs.** `ic_image`, `ic_subs` and `ic_history` were built as a full-bleed plate in `@color/muted` with a hardcoded `#FFFFFF` glyph. The rows tint their icon, so the plate took the accent colour and the white glyph survived only as a notch. Redrawn as stroke outlines with transparent fills.
- **Accent colours did not change.** Selecting a swatch called `PalettePrefs.setSelected()` and rebuilt the swatch row only: no palette application, no re-render, so the accent appeared after a restart at best. The picker now applies the palette to the process and rebuilds the screen.
- **Guards, not claims.** `scripts/settings_row_test.py` holds four assertions — every toggle call passes a title and a subtitle, the referenced strings exist, no tinted icon uses plate-plus-white-glyph construction, and the swatch click re-themes. All four fail on the 3.9.2 tree. The 3.9.2 entry below claimed the switch rows and per-setting icons were finished; the code did not agree, which is exactly why this class of defect is now pinned by tests.
- **Version code 53**, so this installs over an existing 3.9.2 instead of being refused as the same version.

## v3.9.2 — Blur audit + design refresh (version code 52)
- Backdrop blur is contract-bound: `LiquidGlass.applyBackdropBlur` refuses any view that hosts text or icons and logs instead of smearing content. `scripts/liquid_glass_test.py` fails CI if a text-bearing binding is passed.
- Removed RenderEffect from the Settings search field, the Pick Video/Audio/Photos tabs, the Pick poster card and the Gallery nav capsule (v3.9.1 fixed only Home).
- Design refresh folded in from the `feat(ui)` branch, with the build blockers repaired before merge:
  - six live accent palettes with animated 420 ms transitions, now shipping **separate light-theme pairs** so every accent clears WCAG AA on both backgrounds (`scripts/palette_contrast_test.py` enforces it);
  - glass Settings screen: rotating-gradient search bar, palette picker, animated switch rows, restored transfer-engine row, per-setting icons actually wired;
  - fluid nav drag gesture, now motion-gated (reduced motion / low-RAM / battery-saver) and no longer translating the whole capsule off-screen;
  - designed Telegram-join and donation cards, new launcher mark, dedicated notification icon, standalone `docs/preview/settings.html`;
  - browser section swipes now switch tabs instead of being swallowed by the WebView.
- Two build blockers only surfaced once the merged resources actually compiled; both are fixed and pinned by tests: unescaped French apostrophes broke AAPT2 `mergeDebugResources` (`scripts/strings_test.py`), and the eight `item_toggle` includes were treated as `View`s instead of `ItemToggleBinding`s (`scripts/viewbinding_test.py`).
- CI now mirrors the tail of a failed Gradle run onto the pull request, so a compile failure is diagnosable even when the job log host is unreachable.
- `AppColors` listeners are unregistered on `onDestroy` and its animators are cancelled, so rotating the app no longer leaks the Activity.
- Repository hygiene: stopped tracking `.DS_Store` files and `scripts/__pycache__`; ignore rules added.
- CI: Android & Rust CI green on the release commit; signed Release APK published from the annotated `v3.9.2` tag.
- Release gate stays `HOLD`: the device validation matrix in `docs/device-validation-matrix.md` has not been executed on physical hardware.

## v3.9.1 — Blur fix (version code 51)
- PR #14: the GPU backdrop blur now targets the ambient aurora layer on Home instead of the floating navigation capsule, so nav icons and labels stay sharp.
- Repairs the v3.9.0 follow-up colour fix path; `versionCode 51`, `versionName 3.9.1`, package/signer and R8-off policy unchanged.
- CI: Android & Rust CI green; Release APK workflow published `v3.9.1` from the signed tag.

## v3.9.0 — Design tokens, icon set & Home refresh (version code 50)
- PR #13: refreshed design tokens (colour, spacing, type), new inline SVG-derived drawable icon set (`ic_nav_*`, `ic_import`, `ic_paste`, `ic_spark`, `ill_empty_grab`), and a rebuilt Grab/Home screen.
- Adaptive and monochrome launcher icons packaged for API 26+/33; `ui_resource_test.py` checks monochrome packaging and AA contrast.
- Follow-up fix: invalid `#EFFFFFF` colour in the light glass card drawable corrected to `#E6FFFFFF`; the first tagged build failed, the corrected build passed.
- Known defect carried forward: RenderEffect applied to text-bearing surfaces on Settings, Pick and Gallery (fixed in v3.9.2 above).

## v3.8.0 — Liquid Glass redesign & photo diagnostics
- MeetTube-inspired liquid glass UI: AMOLED black dark theme (#0B0B0E) with red accent (#FF453A), floating glass navigation capsule with GPU backdrop blur (API 31+), frosted glass cards across all screens.
- Instagram photo extraction diagnostics: detailed logging throughout the photo detection pipeline, plus oEmbed API fallback for public single-photo posts when HTML/GraphQL extraction fails.
- All 26 Python resource tests, 222 JVM tests and 34 Rust tests pass. WCAG AA contrast compliance verified. OSV: 163 coordinates scanned, zero affected.
- Same package/signer, version code 48. Android 10+ / ARM64 only, R8 off.

## v3.7.0 — Find, select, recover
- Retry failed downloads: same-ID retry on FAILED jobs only, preserving media plan.
- Multi-select Queue and Gallery: bulk pause/resume/retry/cancel/share/favorite/delete.
- Illustrated swipe tabs: Grab → Browse → Gallery → Downloads with RTL support.
- Searchable Settings with category chips and EN/FR/AR labels.
- Save-stage recovery: durable checkpoints before publication.

## v3.6.0 — Post photos
- First-class Photos choices in picker, clipboard sheet and Ask; direct HTTPS images and supported public structured Instagram/Facebook/TikTok photo posts. Single-photo and detected-carousel saving, largest exposed variants, mixed-post video path retained.
- Logged-out Instagram public-data fallback; no passwords, account-cookie forwarding or third-party proxy. Restricted, redirected or changed-layout pages can still fail; complete-album detection is not guaranteed.
- Photo-specific bounded/signature-checked native transfers; independent persistent queue jobs for detected images; no FFmpeg/MP3/clip processing. Incomplete photos restart on resume.
- Pictures/MediaGrabber (or chosen SAF folder), per-file catalog, Gallery Photos filter and scoped open/share/delete. AV artwork sidecars remain excluded.
- Android10+/ARM64, package/signer and R8-off policy preserved. See docs/v3.6.0-photos.md for precise coverage and pending phone/live-post acceptance.

## v3.5.0 — My Gallery & reliable audio
- Dedicated app-only Gallery with persistent per-file catalog independent of history retention; date grouping, video/audio/favorites filters, search, four sorts, grid/list, local thumbnails, play/share/details. Preferences are remembered.
- Separate remove-history-only and confirmed device-delete actions. Exact saved content URIs; SAF/MediaStore permission consent; records retained on denial/error; no broad media-read permission or device-wide scan. Legacy migration covers retained known URIs only.
- Automatic real-format refinement in picker, popup and confirmation screen, shared work/native result reuse, correct source codecs, preserved selection. Presets stay usable without waiting.
- Pause-aware silent-engine stop guard and canceled-library classification. Post-processing errors do not trigger downloader switching/redownload.
- Enforced MP3 request arguments plus local conversion safety net. Optional cover art is embedded locally after conversion; failed artwork retains media with a warning, never triggers another network download. Covers/sidecars/hidden intermediates are not published.
- Short bounded transitions and reduced-motion setting; honors system animations, low-RAM and battery-saver modes.
- Android6 expansion canceled: min29/target34/ARM64, package/signer and R8-off policy unchanged. Phone acceptance and measured speed/frame-rate comparisons remain pending.

## v3.4.0 — Bounded extraction and reliable direct transfers
- Expiry-aware bounded direct-stream cache with conservative exact-quality routing; unsupported selectors retain yt-dlp fallback.
- Supervised aria2/FFmpeg processes, pause-preserved staging, identity-checked partials and intermediate publication filtering.
- Bounded native requests, preferred-client reuse and coalesced inspections with independent consumer cancellation.
- HTTPS/header/cookie restrictions, response limits, IP redaction and localized stage/timing diagnostics.
- Telegram community link changed to https://t.me/MediaGrabberN1; deferred popup and safe intent failure handling.
- Targeted serde_json 1.0.157 security fix with regression tests; ARM64 prebuilt refreshed from green CI.
- CI: 153 JVM, 34 Rust and 12 Python tests passed; OSV inventories 87/163 coordinates, zero affected.
- Android 10+ / ARM64 retained, R8 off. Phone acceptance and measured performance comparisons remain pending.

## v2.0.0 — Liquid Glass & Turbo Engine (Open-Source Release)
- **Liquid Glass UI/UX**: Redesigned Home, Quality Picker, Playlist, and Settings screens with obsidian-aurora ambient backdrop, frosted translucent cards with specular rim strokes, API 31+ GPU `RenderEffect` backdrop blur, edge-to-edge `WindowInsets`, and tactile spring press physics.
- **Download Speed Enhancements**:
  - Fixed `aria2c` flag concatenation bug in `rustlib/src/lib.rs` (`--enable-http-pipelining=true --max-http-request-headers=0`).
  - Lowered `--min-split-size` from `4M` to `1M` and enabled `--stream-piece-selector=geom`, `--optimize-concurrent-downloads=true`, `--http-accept-gzip=true`, `--async-dns=true`, and `--disk-cache=32M` so short social media clips (TikTok, Reels, Shorts, X) saturate parallel connections immediately.
  - Added `FastMetaProbe` for ~250 ms oEmbed/OpenGraph metadata previews and platform badges on non-YouTube links.
  - Throttled foreground notification updates (450 ms) and moved `JobQueue` history persistence to async `Dispatchers.IO`.
  - Restored a valid progressive-stream `SpeedTest` benchmark in Settings.
- **UX Polish**: Added Smart Clipboard detection banner and wired the Rust-powered `.m3u`/`.csv`/`.txt` Batch Importer on the Home screen.
- **Open-Source Readiness**: Removed hardcoded signing passwords and personal donation identifiers; added `keystore.properties.example`, `support.properties.example`, `LICENSE`, `CONTRIBUTING.md`, and GitHub Actions CI.

## v1.6.5
- Fixed native executable discovery (`libaria2c.so`, `libffmpeg.so`) and aria2 connection cap.

## v1.6.4
- Isolated simultaneous downloads per job directory, improved error handling, history retention, cancellation, and speed parsing.
