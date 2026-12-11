# REL-01 run sheet — v3.9.2 (versionCode 52)

Purpose: close the only gate row that is still unverified. `docs/device-validation-matrix.md` is the
canonical matrix, but it was written for candidate 3.0.1 and takes hours. This sheet is the **executable
subset for the shipped v3.9.2 APK**: what that build changed, plus the gate-critical rows from the matrix.

Target: **API 34 (physical, ARM64)**, plus **static API 29 compatibility** where no Android 10 hardware is
available. Budget: ~30 minutes on the phone.

> **Amended 2026-12-11** — the original sheet asked for one API 29 *and* one API 34 device. The owner has a
> single Android 14 phone, no desktop for an arm64 emulator, and no second device to borrow; the app is
> `arm64-v8a`-only, so an x86_64 emulator cannot stand in either. What that changes:
>
> - **A1–A9, B1–B7 run on the API 34 phone.** This is the whole visual/behavioural matrix and it is unaffected.
> - **A2 cannot be executed.** API 29 blur behaviour (`minSdk 29`, blur needs API 31+) is covered instead by
>   Android Lint's `NewApi` check at `minSdk 29`, which fails when code calls an API newer than 29 without a
>   guard. That catches the dominant API-29 crash class; it does **not** prove runtime rendering, OEM behaviour
>   or MediaStore quirks on Android 10.
> - **The gap is recorded, not hidden.** The gate row reads `PARTIAL — API 29 runtime unverified (waiver
>   <date>)` and needs the owner's explicit sign-off. It must never read plain `Yes`.

Artifact under test — do not substitute a local debug build:

| | |
|---|---|
| APK | `app-release.apk` on the `v3.9.2` release (79,686,915 bytes) |
| Tag / commit | annotated `v3.9.2` → `8d94088` |
| Signer | production keystore from CI secrets (`apksigner verify` green in run `48573968675`) |
| Evidence | one results row per check: device, API, date, expected, actual, pass/fail, screenshot name |

Do not move the tag, re-upload the APK, or mark anything complete without a screenshot or recording.

---

## Block A — what v3.9.2 changed (10 min, must all pass)

| # | Check | Steps | Expected |
|---|---|---|---|
| A1 | Blur contract | Settings: tap the search field and type. Pick: switch Video/Audio/Photos tabs, open a poster card. Gallery: look at the nav capsule. | Text and icons are **sharp** everywhere. `RenderEffect` only ever touches the decorative aurora backdrop — if the search hint or tab labels look smeared, fail. |
| A2 | API 29 behaviour | **Not executable on the current hardware** — substituted by Lint `NewApi` at `minSdk 29` (see amendment above). | No blur at all (the effect needs API 31+), flat glass only, nothing smeared or blacked out. |
| A3 | Live palettes, dark | Settings → Accent colour → cycle all six. | Colour animates ~0.4 s and applies to nav icons, labels, switch tints and CTAs together. No flash of the previous colour, no stuck surface. |
| A4 | Live palettes, light | Same with system light theme. | Every accent stays legible on `#F5F5F7` — labels and CTA text readable at arm's length. Expected pairs: crimson `#CE3427`, aurora `#0A7B7A`, sunset `#B3520F`, indigo `#5C5EE0`, mint `#0A7D57`, graphite `#617086`. |
| A5 | Switch rows persist | Settings: toggle "Ask before downloading", "Watch clipboard", "Keep finished", "MP3 by default". Then rotate the device and leave/re-enter Settings. | The switch reflects the new value immediately, survives rotation and re-entry, and the row's title tint updates. A switch that flicks back is a fail. |
| A6 | Per-setting icons | Settings: scan every row. | Each toggle row has its own icon (link, paste, history, music, wifi, subs, image, shield). No empty 24dp gap. |
| A7 | Transfer row | Settings → Transfer engine → tap the row. | Dialog shows connection count (4–16) and parallel downloads. Row is not missing. |
| A8 | Motion gating | Enable "Remove animations" in Accessibility, reopen the app, switch sections and open Settings. | No scale/slide/snap animation; section changes still work. Repeat with battery saver on. Nothing animates when it must not. |
| A9 | Rotation leak | Rotate on Home, Settings, and while a download runs. Repeat 5×. | No crash, no duplicated nav, download continues, no visible lag growth. |

## Block B — gate-critical rows from the canonical matrix (20 min)

Run the full procedure in `docs/device-validation-matrix.md` for these; record pass/fail here.

| # | Area (matrix row) | Why it is in the smoke set |
|---|---|---|
| B1 | MP3 / BUG-01 | The single most-likely-to-be-wrong output path; verify MP3 selections produce a real MP3 container and originals stay original. |
| B2 | Incoming links / BUG-03 | Share a link with Ask ON and OFF; nothing may download without a user action. |
| B3 | Queue survival / BUG-10 | Kill the process mid-download, reopen: interrupted RUNNING must return as QUEUED with selector/MP3/clip fields intact. |
| B4 | Storage / SAF | Default MediaStore + a custom SAF folder; revoke tree permission mid-download; verify no duplicate on publish. |
| B5 | Notification / BUG-09 | Complete, fail and cancel a download; the foreground progress notification must be removed. |
| B6 | Exact formats / BUG-05 | Open a YouTube item: presets must not claim to be a fetched ladder; the exact action either extracts or says it cannot. |
| B7 | Updater security | Install the newer signed APK path only; confirm a wrong-signer or older APK is rejected before the installer. |

## Known defects — record, do not fail the build for these

1. **Bottom-nav drag is inverted** (finger right advances instead of reversing), with no RTL handling and
   Gallery reachable mid-drag. Root cause in `LiquidGlass.kt:199`, fix in flight with the designer pass
   (issue #18). Note which direction you observed so the fix can be checked against it.
2. **Gallery/Browse bottom-edge overlap** — the nav paints over grid content and the selection bar, and
   Browse stacks its own bottom bar against ours (V2/V3). Same owner, same issue.
3. **Nav reads as four bordered boxes** with a double outline on the active tab (V7/V8). Cosmetic.
4. **Quick pills on Home** (`Saving to …`, `+ MP3`) were 12dp tall and clipped their caption. **Fixed** in
   the manager branch (commit with `scripts/layout_token_test.py`), so a v3.9.2 APK still shows the clip —
   verify it on the next build, not this one.

---

## Results

| # | Device / API | Date | Expected | Actual | Pass? | Evidence |
|---|---|---|---|---|---|---|
| A1 | | | | | | |
| A2 | | | | | | |
| A3 | | | | | | |
| A4 | | | | | | |
| A5 | | | | | | |
| A6 | | | | | | |
| A7 | | | | | | |
| A8 | | | | | | |
| A9 | | | | | | |
| B1 | | | | | | |
| B2 | | | | | | |
| B3 | | | | | | |
| B4 | | | | | | |
| B5 | | | | | | |
| B6 | | | | | | |
| B7 | | | | | | |

## Gate consequence

REL-01 flips from `No` to `Yes` only when both devices have a row for every check above and every row is
pass (or has a defect filed with an owner and an accepted workaround). With REL-01 green, the remaining
open gate rows at v3.9.2 were: all P0/P1 Done (Dependabot triage MG-009), zero critical bugs confirmed,
and owner sign-off — the release decision stays `HOLD` until those are addressed too.
