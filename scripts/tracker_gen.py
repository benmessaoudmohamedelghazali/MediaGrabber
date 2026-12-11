"""Build the MediaGrabber tracker workbook (three fixed tabs) as .xlsx.

The tracker lives in the Google Sheet `MediaGrabber tracker`
(1...N-4). There is no Sheets API connector in this workspace, so the workbook is
regenerated here with a minimal, dependency-free OOXML writer and pushed to Drive
as a spreadsheet.

Schema is fixed by the owner — do not add, drop or rename columns:
  Task Board            : Task ID, Role, Task Description, Priority,
                          Status (Backlog / In Progress / In Review / Blocked / Done),
                          Assigned Date, Due Date, GitHub Branch / PR (7rover), Notes
  Daily Check Log       : Date, Active Role, Completed Since Last Check,
                          Next 24h Plan, Blockers, Manager Action
  Release Sign-Off Gate : Gate Criteria, Owner, Verified (Yes/No),
                          Evidence / Test Result,
                          Final Release Decision (HOLD / APPROVED FOR RELEASE)

Usage: python3 scripts/tracker_gen.py --output <path.xlsx>
"""
from __future__ import annotations

import argparse
import zipfile
from xml.sax.saxutils import escape

COLUMNS = {
    'Task Board': ['Task ID', 'Role', 'Task Description', 'Priority',
                   'Status (Backlog / In Progress / In Review / Blocked / Done)',
                   'Assigned Date', 'Due Date', 'GitHub Branch / PR (7rover)', 'Notes'],
    'Daily Check Log': ['Date', 'Active Role', 'Completed Since Last Check',
                        'Next 24h Plan', 'Blockers', 'Manager Action'],
    'Release Sign-Off Gate': ['Gate Criteria', 'Owner', 'Verified (Yes/No)',
                              'Evidence / Test Result',
                              'Final Release Decision (HOLD / APPROVED FOR RELEASE)'],
}

BRANCH = 'arena/27d97d54-mediagrabber'
D = '2026-12-10'

TASK_BOARD = [
    ['MG-001', 'Manager', 'Run daily check-in, audit v3.9.1 deliverables, cut release decision', 'P0', 'Done', D, D, BRANCH,
     'Audit found 4 P1 UI defects + 2 documentation/repo defects; gate held.'],
    ['MG-002', 'UI/UX Designer', 'Remove RenderEffect from Settings search field (UI-01) and confirm search stays legible in light/dark', 'P1', 'Done', D, D, BRANCH,
     'Shipped in v3.9.2: no RenderEffect on settingsSearch; glass depth from the aurora backdrop. Guarded by liquid_glass_test.'],
    ['MG-003', 'UI/UX Designer', 'Remove RenderEffect from Pick tab strip (UI-02) and poster card (UI-03)', 'P1', 'Done', D, D, BRANCH,
     'Shipped in v3.9.2; both surfaces are sharp, no decorative blur substituted.'],
    ['MG-004', 'UI/UX Designer', 'Fix Gallery nav capsule blur (UI-04)', 'P1', 'Done', D, D, BRANCH,
     'Shipped in v3.9.2; Gallery root is flat @color/bg so the effect was pure loss.'],
    ['MG-005', 'Backend Developer', 'Encode the blur contract in LiquidGlass.applyBackdropBlur (runtime subtree guard)', 'P1', 'Done', D, D, BRANCH,
     'hostsTextualContent() runs before setRenderEffect; refuses and logs instead of smearing.'],
    ['MG-006', 'Tester', 'Add scripts/liquid_glass_test.py regression suite', 'P1', 'Done', D, D, BRANCH,
     '4 tests; matcher reproduces tabs/settingsSearch offenders on the prior commit.'],
    ['MG-007', 'Manager', 'Restore release traceability: CHANGELOG v3.9.0/v3.9.1 + docs/v3.9.2-blur-audit.md', 'P1', 'Done', D, D, BRANCH,
     'Extended for the release: CHANGELOG v3.9.2 section + docs/v3.9.2-design-refresh.md.'],
    ['MG-008', 'Manager', 'Repository hygiene: untrack .DS_Store x2 and scripts/__pycache__, add ignore rules', 'P2', 'Done', D, D, BRANCH,
     'git rm --cached; .gitignore extended.'],
    ['MG-009', 'Backend Developer', 'Triage 11 open Dependabot PRs into isolated same-major PRs', 'P1', 'In Progress', '2026-12-11', '2026-12-17', 'main (Dependabot branches)',
     'Triage run 2026-12-11 (docs/dependency-triage-2026-12.md): merged #6/#7/#9/#12 (CI-exercised action bumps; #12 flagged as tag-only validation). #10 rebased then FAILED at JVM tests: strict verification rejects the Kotlin plugin marker POM under setup-gradle v6 -> parked until the metadata refresh. Root cause of the red library PRs is strict dependency verification, proven: bumped versions have 0 checksum rows. #1/#2/#4 blocked on metadata; #3 material 1.14 parked until the UI freeze; #5 Gradle 9 and #11 jni 0.22 need migration plans.'],
    ['MG-010', 'Tester', 'Execute docs/device-validation-matrix.md on API 29 and API 34 ARM64', 'P0', 'Backlog', D, '2026-12-19', 'none yet',
     'REL-01: never executed since 3.0.1. The single reason the gate is still HOLD.'],
    ['MG-011', 'Tester', 'Branch CI green after the blur fixes', 'P1', 'Done', D, D, 'PR #15',
     'Run 48558222470 success; final release commit 8d94088 green in run 48572534795 (android-build 2m50s, rust-core 16s).'],
    ['MG-012', 'Backend Developer', 'Device-verify MP3 vs original audio output after 3.9.x UI work', 'P2', 'Backlog', D, '2026-12-19', 'none yet',
     'Folded into REL-01 block B1 (docs/rel-01-run-sheet-v3.9.2.md); needs hardware.'],
    ['MG-013', 'UI/UX Designer', 'Sweep remaining glass surfaces for the same blur defect class', 'P2', 'Done', D, D, BRANCH,
     'Swept: blur call sites are auroraBackdrop only (Home + Settings). No further misuse.'],
    ['MG-014', 'Manager', 'Cut v3.9.2 (versionCode 52) only after #15+#16 merge and CI is green', 'P0', 'Done', D, D, BRANCH,
     'Cut as 8d94088 (versionCode 52, versionName 3.9.2), tag v3.9.2, release run 48573968675.'],
    ['MG-015', 'UI/UX Designer', 'B-01: move color_switch_thumb/track selectors from res/values/ to res/color/ (AAPT link error)', 'P0', 'Done', D, D, BRANCH,
     'Landed in 7f9dad2; 4 layouts resolve @color/color_switch_*.'],
    ['MG-016', 'UI/UX Designer', 'B-02: remove non-local return wasDragging in LiquidNavBar.setOnTouchListener (Kotlin compile error)', 'P0', 'Done', D, D, BRANCH,
     'LiquidNavBar rewritten in 7f9dad2: drag -> scale feedback + section snap, no non-local return.'],
    ['MG-017', 'UI/UX Designer', 'Restore the deleted rowTransferInfo settings row (or update the test with justification)', 'P1', 'Done', D, D, BRANCH,
     'rowTransferInfo restored in activity_settings.xml:318 and wired in SettingsActivity (shows transfer_details with connections/parallel).'],
    ['MG-018', 'UI/UX Designer', 'Rebase PR #16 onto PR #15 and drop applyBackdropBlur on the Settings search EditText', 'P1', 'Done', D, D, 'PR #15 / PR #16',
     'PR #16 content absorbed into #15 with the blur removed from the search field; #16 closed as superseded.'],
    ['MG-019', 'UI/UX Designer', 'Add light/dark accent variants per palette + automated AA test over Palettes.ALL', 'P1', 'Done', D, D, BRANCH,
     'Light + dark pairs for all six palettes; palette_contrast_test.py (5 tests) recomputes WCAG ratios. Dark: #FF453A, #666AFA, #6C7D96 lifted to clear 4.5:1.'],
    ['MG-020', 'Backend Developer', 'Unregister AppColors listener in onDestroy + cancel the 420ms animators (activity leak)', 'P1', 'Done', D, D, BRANCH,
     'accentListener field registered at MainActivity.kt:121, unregistered in onDestroy; AppColors.release cancels animators.'],
    ['MG-021', 'UI/UX Designer', 'Gate LiquidNavBar motion on LiquidGlass.motionAllowed (reduced-motion / low-RAM / battery saver)', 'P1', 'Done', D, D, BRANCH,
     'Shipped: drag/entrance motion gated; capsule no longer translates off-screen.'],
    ['MG-022', 'UI/UX Designer', 'Localize 7 new strings to fr/ar; remove scripts/commit-push.sh (--no-verify) from the PR', 'P2', 'Done', D, D, BRANCH,
     'fr/ar keys added and EN/FR/AR parity enforced by scripts/strings_test.py; scripts/commit-push.sh is not in the tree.'],
    ['MG-023', 'Manager', 'Re-review PR #16 after B-01/B-02 fixes and green CI, then merge #15 first', 'P0', 'Done', D, D, 'PR #15 / PR #16',
     '#15 merged as 3ff1f63 (merge commit); #16 closed with the reconciliation comment issuecomment-7590249572.'],
    ['MG-024', 'Manager', 'Lock the owner-approved release vehicle: #15 -> #16 -> one release commit v3.9.2/code 52, tagged from main', 'P0', 'Done', D, D, 'PR #15 + PR #16',
     'Honoured with one deviation: the #16 design refresh shipped inside #15 rather than as a second merge, because merging #16 afterwards re-introduces the fixed defects.'],
    ['MG-025', 'UI/UX Designer', 'B-02: duplicate string resource appearance_heading in the default config (values/strings.xml:125 + values/redesign.xml:4)', 'P0', 'Done', D, D, BRANCH,
     'Duplicate removed in 7f9dad2 (kept the redesign.xml definition); strings_test.py now fails on duplicate names.'],
    ['MG-026', 'UI/UX Designer', 'B-03: SettingsActivity.kt:263 calls PalettePrefs.key(this), which does not exist (object has selected/setSelected only)', 'P0', 'Done', D, D, BRANCH,
     'Fixed in 7f9dad2: uses AppColors.currentAccent2() instead of a non-existent key lookup.'],
    ['MG-027', 'UI/UX Designer', 'Wire the per-setting icons: rowIcon is never given a drawable; ic_history/ic_image/ic_shield/ic_sponsor/ic_subs/ic_wifi and anim_donate_pulse are referenced nowhere', 'P1', 'Done', D, D, BRANCH,
     'applyToggle sets rowIcon + tint per state for all eight toggle rows; dead drawables ic_sponsor/anim_donate_pulse/bg_donate_glow deleted.'],
    ['MG-028', 'UI/UX Designer', 'Toggle switch taps do not persist: no setOnCheckedChangeListener and SwitchMaterial consumes the tap; only the row background works', 'P1', 'Done', D, D, BRANCH,
     'item_toggle.xml: clickable=false, focusable=false, duplicateParentState; the row owns the tap and render() re-syncs state.'],
    ['MG-029', 'Backend Developer', 'AAPT2 build break: raw apostrophes in values-fr/strings.xml (palette_title, palette_subtitle, donate_message)', 'P0', 'Done', D, D, BRANCH,
     'Found by CI run 48571372574 (mergeDebugResources: Invalid unicode escape sequence). Fixed in 3af56f7; scripts/strings_test.py (3 tests) guards escapes, duplicates and EN/FR/AR parity.'],
    ['MG-030', 'Backend Developer', 'Kotlin build break: the eight item_toggle <include>s are ItemToggleBinding, used as View in SettingsActivity (16 sites)', 'P0', 'Done', D, D, BRANCH,
     'Fixed in 806e932 by passing .root and typing applyToggle on the binding. scripts/viewbinding_test.py reproduces all 16 sites on the previous revision.'],
    ['MG-031', 'Manager', 'Make android-build failures diagnosable when the job-log host is unreachable', 'P1', 'Done', D, D, BRANCH,
     'Commits b563426..acdbceb: the JVM step captures the Gradle tail and mirrors it onto the PR; this is how MG-029/MG-030 were found.'],
    ['MG-032', 'Manager', 'Release v3.9.2 / code 52: release commit, annotated tag, signed APK', 'P0', 'Done', D, D, BRANCH,
     'Commit 8d94088 (code 51 -> 52), tag v3.9.2, release run 48573968675 published app-release.apk (79,686,915 bytes).'],
    ['MG-033', 'Manager', 'Reconcile PR #16: document the absorbed work and the three repaired defects, then close as superseded', 'P1', 'Done', D, D, 'PR #16',
     'Comment issuecomment-7590249572 + closed. Every file accounted for against v3.9.2.'],
    ['MG-034', 'Tester', 'Re-run REL-01 on hardware against the v3.9.2 APK (palette switch, blur, switch taps, transfer row)', 'P0', 'Backlog', D, '2026-12-19', 'none yet',
     'Blocking the gate. Run sheet: docs/rel-01-run-sheet-v3.9.2.md; evidence goes in issue #19. Test the released v3.9.2 APK, not a local build.'],
    ['MG-035', 'UI/UX Designer', 'v3.9.3 refactor: tactile cards + micro-interactions, fix the inverted bottom-nav swipe, nav bar alignment/clipping audit', 'P1', 'In Review', D, '2026-12-17', 'arena/2b0152dc-mediagrabber',
     'Dispatched to Xenos as issue #18 at owner request (owner rejected the v3.9.2 look). Root cause supplied: LiquidGlass.kt:203 computes steps from +dx, so dragging right advances instead of reversing; no RTL handling; Gallery is not a pager page; roundToInt allows multi-jumps. Owner screenshots audited on 2026-12-11: 12 defects V1-V12 in issuecomment-7623759111 (V7/V8/ V9-V12 belong to this row).'],
    ['MG-036', 'Tester', 'Verify the v3.9.3 refactor on hardware: swipe direction LTR + RTL, nav clipping at fontScale 2.0 and 320dp, card edges on AMOLED and light, then fold into REL-01', 'P1', 'Backlog', D, '2026-12-19', 'none yet',
     'Cannot be closed by screenshots alone; needs a device. Rolls into MG-034 (REL-01).'],
    ['MG-037', 'Backend Developer', 'V1 (WITHDRAWN, no code change): the left-edge volume panel on Grab/Browse is an OEM system overlay, not an app surface', 'P2', 'Done', D, '2026-12-11', 'n/a',
     'Retracted 2026-12-11 (issuecomment-7623829721): manifest has no SYSTEM_ALERT_WINDOW, and no WindowManager/AudioManager/overlay or volume UI exists in the tree, so the app cannot draw it. The apparent clipping of Import CSV/Browse & Grab was occlusion by that panel. No owner, no fix.'],
    ['MG-038', 'UI/UX Designer', 'V2/V3: nothing owns the bottom edge - the nav paints over the Gallery grid and its Share bar, and Browse stacks two nav bars with the Grab-this-page FAB overlapping', 'P1', 'Backlog', D, '2026-12-15', 'arena/2b0152dc-mediagrabber',
     'Rule to implement: nav owns the bottom safe area, all content is inset by 68dp + s4, selection bars sit above the nav. WebView height must end above the nav.'],
    ['MG-039', 'UI/UX Designer', 'V5/V6: blurred placeholder glyph, floating blue X over a grid cell, chip rows cut with no fade (V4 closed separately as MG-040)', 'P1', 'Backlog', D, '2026-12-15', 'arena/2b0152dc-mediagrabber',
     'No child clipped by parent bounds; legible sharp placeholders (no RenderEffect); overlays anchored inside their owner; edge-to-edge chip rows with clipToPadding=false plus a peek/fade.'],
    ['MG-040', 'Manager', 'V4: Home quick pills (Saving to ... / + MP3) were 12dp tall because a radius token was used as a height; caption clipped', 'P1', 'Done', D, D, BRANCH,
     'Fixed in activity_main.xml (wrap_content + minHeight s7 + s2 padding). scripts/layout_token_test.py now fails CI if any r_* radius token is used as layout_width/height; it reproduces the defect on the pre-fix layout.'],
    ['MG-041', 'Backend Developer', 'E1/E2 (issue #20, rescoped): review the designer PR #21 gesture integration (2 filed bugs) + audit nav_reserve on every bottom surface + land the dependency bumps once PR #22 ships', 'P1', 'In Progress', '2026-12-11', '2026-12-15', 'branch from main',
     'Rescoped 2026-12-11: the designer implemented navDragStep + nav_reserve first (PR #21), so this is now review + audit + dependency close-out instead of parallel implementation.'],
    ['MG-042', 'Manager', 'Dependency-verification refresh workflow so library bumps can be unblocked without a local JDK', 'P1', 'Done', '2026-12-11', '2026-12-11', BRANCH,
     '.github/workflows/refresh-dependency-verification.yml: workflow_dispatch regenerates gradle/verification-metadata.xml and uploads it as an artifact, never commits. Human reviews the checksum diff and lands it with the version bump.'],
]

DAILY_LOG = [
    ['2026-12-09', 'UI/UX Designer',
     'PR #13 merged: design tokens, icon set, Home refresh; invalid #EFFFFFF colour corrected in follow-up.',
     'Ship v3.9.0 release build and verify the nav blur.',
     'First v3.9.0 tagged build failed before the colour fix.',
     'Accepted PR #13 after a green tagged run.'],
    ['2026-12-09', 'Tester',
     'Local Python resource suite green (26 tests) after the colour correction.',
     'Re-run Android CI on main.',
     'No device available for visual checks.',
     'Held release until CI green.'],
    ['2026-12-10', 'UI/UX Designer',
     'PR #14 merged: blur moved from the nav capsule to the aurora backdrop on Home.',
     'Verify other screens for the same blur misuse.',
     'Fix applied to one screen only.',
     'PM audit found four more misuse sites (UI-01..UI-04).'],
    ['2026-12-10', 'Manager',
     'Audited v3.9.1; fixed UI-01..UI-04 + doc/repo defects; 4 regression tests; commit 3b8c89c; PR #15 opened.',
     'Drive PR #15 CI green and get designer sign-off.',
     'REL-01 matrix unexecuted; no JDK/Android SDK in the PM workspace.',
     'HOLD. MG-011 closed on CI evidence (run 48558222470).'],
    ['2026-12-10', 'UI/UX Designer',
     'Opened PR #16 (arena/2b0152dc-mediagrabber, 40 files, +1847/-438): fluid nav, 6 accent palettes, glass Settings, new icons, HTML preview.',
     'Address the PR review and get CI green.',
     'Both CI jobs red: rust-core (Python resource suite) and android-build (JVM unit tests).',
     'Audit: 2 build-breaking defects + 5 P1 regressions; review comment posted; no merge, no release.'],
    ['2026-12-10', 'Manager',
     'Owner instruction "so do it your self" recorded: the Manager implements the #16 fixes instead of dispatching to the Designer.',
     'Repair every audited defect in the Manager workspace and force both CI jobs green.',
     'No JDK/Android SDK locally; CI is the only compiler.',
     'Designer prompts downgraded to informational. Gate stays HOLD.'],
    ['2026-12-10', 'Manager',
     'Implemented the whole refresh + repairs in 7f9dad2 (41 files, +2070/-439): six AA-safe palettes with light pairs, blur contract kept, settings rebuild, motion gating, leak fix, transfer row restored.',
     'Get android-build past resource merging and the Kotlin compiler.',
     'android-build red at "Run JVM unit tests" with an unreadable log.',
     'Added CI failure mirroring to the PR; it exposed the AAPT2 apostrophes (run 48571372574).'],
    ['2026-12-10', 'Backend Developer',
     'Fixed 3af56f7 (escaped French apostrophes + strings_test.py) and 806e932 (item_toggle bindings + viewbinding_test.py).',
     'Confirm both jobs green, then cut the release.',
     'None after 806e932.',
     'Suite 39/39; android-build green in run 48571822299.'],
    ['2026-12-10', 'Manager',
     'Cut v3.9.2/code 52 as 8d94088, merged PR #15 as 3ff1f63 (main green in run 48573209732), tagged v3.9.2, release run 48573968675 published the signed APK.',
     'Reconcile PR #16, then hand REL-01 to the Tester against the published APK.',
     'REL-01 device matrix unexecuted — the only remaining gate blocker.',
     'Gate HOLD: 8 of 13 gates verified. No APPROVED FOR RELEASE without hardware evidence.'],
    ['2026-12-10', 'Manager',
     'Owner rejected the shipped v3.9.2 visual result and asked for a designer pass: tactile cards/micro-interactions, inverted swipe fix, nav alignment audit. Dispatching to Xenos instead of implementing it in-house.',
     'Get Xenos to open a rebased v3.9.3 PR against main with tests for the swipe direction; verify on device (MG-036).',
     'Xenos works from arena/2b0152dc-mediagrabber, which is +40 commits stale; the owner reference screenshots did not reach the Manager workspace.',
     'Brief filed as issue #18 with root causes and acceptance criteria; MG-035/MG-036 added. Release gate unchanged: HOLD, 8 of 13.'],
]

GATE = [
    ['All P0/P1 tasks Done', 'Manager', 'No',
     'MG-010/MG-034 (REL-01, issue #19) are P0 Backlog; MG-035 is In Review (PR #21, 2 blocking bugs filed), MG-036/MG-038/MG-039/MG-041 are P1, MG-009 P1 In Progress (MG-037 withdrawn; MG-040/MG-042 closed). Everything else is Done.',
     'HOLD'],
    ['Static/resource test suite green', 'Tester', 'Yes',
     '39 tests OK (26 baseline + 4 blur + 5 palette + 3 strings + 1 view-binding) on 8d94088.',
     'HOLD'],
    ['Android build + JVM unit tests green on branch', 'Tester', 'Yes',
     'Run 48572534795 on 8d94088: android-build success (JVM tests, dependency scan, Debug APK) 2m50s; rust-core success 16s. Main at 3ff1f63 green in run 48573209732.',
     'HOLD'],
    ['PR #16 (design refresh) buildable', 'Manager', 'Yes',
     'Absorbed into #15 and passing; the two compile blockers plus the apostrophe/AAPT break are fixed and pinned by tests. #16 closed as superseded.',
     'HOLD'],
    ['Signed release APK workflow green (previous tag)', 'Manager', 'Yes',
     'Release run 48573968675 for tag v3.9.2: JVM tests, security checks, keystore decode, assembleRelease, apksigner verify, publish — all success. Asset app-release.apk 79,686,915 bytes.',
     'HOLD'],
    ['Device validation matrix executed (API 29 + API 34)', 'Tester', 'No',
     'No execution evidence since 3.0.1 (REL-01). The v3.9.2 APK is now the artifact to test (MG-034).',
     'HOLD'],
    ['Zero critical bugs open', 'Tester', 'No',
     'All audited defects are fixed and test-guarded, but none is confirmed on hardware; UI-01..UI-04 acceptance needs a device.',
     'HOLD'],
    ['Release traceability complete (CHANGELOG + version note)', 'Manager', 'Yes',
     'CHANGELOG v3.9.2 section (dated), docs/v3.9.2-blur-audit.md and docs/v3.9.2-design-refresh.md; versionCode 52 / versionName 3.9.2 in the release commit only.',
     'HOLD'],
    ['Repository hygiene clean', 'Manager', 'Yes',
     '.DS_Store x2 and scripts/__pycache__ untracked; ignore rules in place; no build artifacts or credentials in the diff.',
     'HOLD'],
    ['Dependency security posture re-verified', 'Backend Developer', 'Yes',
     'OSV scan of the locked Rust + Maven coordinates green in run 48572534795 and again in the release run 48573968675. Dependabot triage (MG-009) still open.',
     'HOLD'],
    ['Code committed under 7rover', 'Manager', 'Yes',
     '8 commits 3b8c89c..8d94088 all authored by 7rover; merge commit 3ff1f63 on main; annotated tag v3.9.2 on 8d94088.',
     'HOLD'],
    ['Owner sign-off to ship without the device matrix', 'Manager', 'No',
     'Owner approved shipping the build; nobody has waived REL-01, so the gate cannot flip.',
     'HOLD'],
    ['FINAL RELEASE DECISION', 'Manager', 'No',
     '8 of 13 gates verified. v3.9.2 (code 52) is built and published; the gate stays HOLD until REL-01 is executed on API 29 + API 34 and reports zero critical bugs.',
     'HOLD'],
]

SHEETS = [
    ('Task Board', COLUMNS['Task Board'], TASK_BOARD, [10, 16, 60, 8, 20, 12, 12, 30, 70]),
    ('Daily Check Log', COLUMNS['Daily Check Log'], DAILY_LOG, [12, 18, 70, 50, 45, 55]),
    ('Release Sign-Off Gate', COLUMNS['Release Sign-Off Gate'], GATE, [46, 18, 12, 90, 30]),
]


def column_letter(index: int) -> str:
    letters = ''
    index += 1
    while index:
        index, remainder = divmod(index - 1, 26)
        letters = chr(65 + remainder) + letters
    return letters


def cell(row_number: int, column_index: int, value, style: int) -> str:
    ref = f'{column_letter(column_index)}{row_number}'
    text = escape(str(value))
    return (f'<c r="{ref}" s="{style}" t="inlineStr">'
            f'<is><t xml:space="preserve">{text}</t></is></c>')


def sheet_xml(columns, rows, widths) -> str:
    parts = ['<?xml version="1.0" encoding="UTF-8" standalone="yes"?>',
             '<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">']
    parts.append('<sheetViews><sheetView workbookViewId="0">'
                 '<pane ySplit="1" topLeftCell="A2" activePane="bottomLeft" state="frozen"/>'
                 '</sheetView></sheetViews>')
    parts.append('<cols>' + ''.join(
        f'<col min="{i + 1}" max="{i + 1}" width="{w}" customWidth="1"/>' for i, w in enumerate(widths)) + '</cols>')
    parts.append('<sheetData>')
    header = ''.join(cell(1, i, name, 1) for i, name in enumerate(columns))
    parts.append(f'<row r="1" ht="32" customHeight="1">{header}</row>')
    for r, row in enumerate(rows, start=2):
        body = ''.join(cell(r, i, value, 2) for i, value in enumerate(row))
        parts.append(f'<row r="{r}">{body}</row>')
    parts.append('</sheetData>')
    last = f'{column_letter(len(columns) - 1)}{len(rows) + 1}'
    parts.append(f'<autoFilter ref="A1:{last}"/>')
    parts.append('</worksheet>')
    return ''.join(parts)


STYLES = '''<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
<fonts count="2">
<font><sz val="11"/><name val="Calibri"/></font>
<font><b/><sz val="11"/><color rgb="FFFFFFFF"/><name val="Calibri"/></font>
</fonts>
<fills count="3">
<fill><patternFill patternType="none"/></fill>
<fill><patternFill patternType="gray125"/></fill>
<fill><patternFill patternType="solid"><fgColor rgb="FF1F2937"/><bgColor indexed="64"/></patternFill></fill>
</fills>
<borders count="1"><border><left/><right/><top/><bottom/><diagonal/></border></borders>
<cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs>
<cellXfs count="3">
<xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/>
<xf numFmtId="0" fontId="1" fillId="2" borderId="0" xfId="0" applyFont="1" applyFill="1" applyAlignment="1"><alignment vertical="center" wrapText="1"/></xf>
<xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0" applyAlignment="1"><alignment vertical="top" wrapText="1"/></xf>
</cellXfs>
<cellStyles count="1"><cellStyle name="Normal" xfId="0" builtinId="0"/></cellStyles>
</styleSheet>'''


def build(path: str) -> None:
    content_types = ['<?xml version="1.0" encoding="UTF-8" standalone="yes"?>',
                     '<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">',
                     '<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>',
                     '<Default Extension="xml" ContentType="application/xml"/>',
                     '<Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>',
                     '<Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>']
    for index in range(len(SHEETS)):
        content_types.append(
            f'<Override PartName="/xl/worksheets/sheet{index + 1}.xml" '
            'ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>')
    content_types.append('</Types>')

    workbook = ['<?xml version="1.0" encoding="UTF-8" standalone="yes"?>',
                '<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" '
                'xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets>']
    for index, (name, _, _, _) in enumerate(SHEETS, start=1):
        workbook.append(f'<sheet name="{escape(name)}" sheetId="{index}" r:id="rId{index}"/>')
    workbook.append('</sheets></workbook>')

    rels = ['<?xml version="1.0" encoding="UTF-8" standalone="yes"?>',
            '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">']
    for index in range(len(SHEETS)):
        rels.append(
            f'<Relationship Id="rId{index + 1}" '
            'Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" '
            f'Target="worksheets/sheet{index + 1}.xml"/>')
    rels.append(f'<Relationship Id="rId{len(SHEETS) + 1}" '
                'Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" '
                'Target="styles.xml"/>')
    rels.append('</Relationships>')

    package_rels = ('<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
                    '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">'
                    '<Relationship Id="rId1" '
                    'Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" '
                    'Target="xl/workbook.xml"/></Relationships>')

    with zipfile.ZipFile(path, 'w', zipfile.ZIP_DEFLATED) as archive:
        archive.writestr('[Content_Types].xml', ''.join(content_types))
        archive.writestr('_rels/.rels', package_rels)
        archive.writestr('xl/workbook.xml', ''.join(workbook))
        archive.writestr('xl/_rels/workbook.xml.rels', ''.join(rels))
        archive.writestr('xl/styles.xml', STYLES)
        for index, (_, columns, rows, widths) in enumerate(SHEETS, start=1):
            archive.writestr(f'xl/worksheets/sheet{index}.xml', sheet_xml(columns, rows, widths))


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output', default='MediaGrabber-tracker.xlsx')
    arguments = parser.parse_args()
    build(arguments.output)
    for name, columns, rows, _ in SHEETS:
        print(f'{name}: {len(rows)} rows, {len(columns)} columns')


if __name__ == '__main__':
    main()
