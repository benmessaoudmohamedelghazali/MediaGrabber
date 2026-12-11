# Dependency triage — 2026-12-11 (MG-009)

Eleven Dependabot PRs had been open since before the v3.9.2 release; the "All P0/P1 tasks Done" gate
row cannot be satisfied while they rot. This is the decision record: what was merged, what is parked,
and the mechanism that was blocking the rest.

## Root cause of the red library PRs (evidence, not a guess)

`gradle/verification-metadata.xml` runs with `verify-metadata=true` in Gradle's **default strict** mode
(no override in `gradle.properties`). Every resolved artifact must have a recorded checksum. Measured:

| Artifact | Current version in `app/build.gradle.kts` | Checksums present | Bumped version | Checksums present |
|---|---|---|---|---|
| `commons-io:commons-io` | 2.15.1 | 1 | 2.22.0 | **0** |
| `org.apache.commons:commons-lang3` | 3.18.0 | 1 | 3.22.0 | **0** |
| `com.google.android.material:material` | 1.12.0 | 1 | 1.14.0 | **0** |
| `org.json:json` | 20260719 | 1 | 20260814 | **0** |

So `android-build` fails at **dependency resolution**, before compiling anything — the version bump itself
is not the problem. The fix is a metadata regeneration, which needs a JDK + Android SDK + the native core
(none of which exist in the manager workspace), hence
`.github/workflows/refresh-dependency-verification.yml`: it regenerates and publishes the file as an
artifact, never commits, and a human reviews the checksum diff before applying it.

## Decisions

| PR | Change | Type | CI | Decision | Rationale |
|---|---|---|---|---|---|
| **#6** | `gradle/actions/wrapper-validation` 4.4.3 → 6.4.1 | CI action | pass | **Merged** | Exercised by CI on the PR; `wrapper-validation` 6 still validates the wrapper checksum. |
| **#7** | `actions/setup-java` 4.9.1 → 6.3.0 | CI action | pass | **Merged** | Runs in both jobs; Node 24 line, `distribution`/`java-version` inputs unchanged. |
| **#9** | `actions/upload-artifact` 4.6.2 → 7.0.2 | CI action | pass | **Merged** | Runs in `android-build`; artifact upload verified by the job itself. |
| **#12** | `softprops/action-gh-release` 2.6.2 → 3.0.5 | CI action | pass | **Merged, flagged** | v3.0.0 is only a Node 20 → 24 runtime move, no input changes — but the step **only executes on a tag push**, so PR CI cannot prove it. First real test is the next release. Rollback: revert this merge to restore the v2.6.2 SHA. |
| **#10** | `gradle/actions/setup-gradle` 4.4.3 → 6.4.1 | CI action | **fail after rebase** | **Parked pending #MG-042** | First CI result looked green, but after rebasing onto main it fails at `Run JVM unit tests` with `Dependency verification failed … org.jetbrains.kotlin.android.gradle.plugin-1.9.24.pom … Gradle Central Plugin Repository`. main passes the same build with setup-gradle v4, so v6 changes how the plugin graph is resolved/warmed and trips strict verification on the plugin marker POM. Retry only after the metadata refresh; keep v4 elsewhere until then. |
| **#1** | `commons-io` 2.15.1 → 2.22.0 | runtime (patch line) | fail | **Blocked on metadata** | Minor/patch bump, low risk; needs checksum rows. Apply with the regenerated metadata in one commit. |
| **#2** | `commons-lang3` 3.18.0 → 3.22.0 | runtime (patch line) | fail | **Blocked on metadata** | Same. No API surface we use beyond string helpers; still gets a full CI run. |
| **#4** | `org.json` 20260719 → 20260814 | runtime (test scope) | fail | **Blocked on metadata** | `testImplementation` only — zero production risk; the cheapest one to land first. |
| **#3** | `material` 1.12.0 → 1.14.0 | runtime (**major-minor UI**) | fail | **Parked until the UI freeze** | Beyond checksums, this changes theme attribute defaults and widget internals — landing it during the v3.9.3 redesign would move the ground under the designer, and any visual regression would be untraceable to either change. Revisit after the redesign merges. |
| **#5** | Gradle wrapper 8.7 → 9.9.3 | build tool (**major**) | fail | **Parked, needs a plan** | A major Gradle upgrade requires AGP/Kotlin compatibility work and a full `verification-metadata.xml` regeneration; not a drive-by bump. Owned plan needed before it moves. |
| **#11** | `jni` 0.21.1 → 0.22.4 | native (**major**) | fail (rust-core) | **Parked, needs a migration** | `rust-core` fails: the 0.22 line changes `JNIEnv` lifetimes/API, so the JNI bridge needs code changes plus Android-side retest. Must not be bundled with anything else. |

## Policy going forward

1. **Actions bumps**: merge when PR CI exercises the step. If a step only runs on tag or schedule, say so in
   the merge commit and record the rollback.
2. **Runtime bumps**: one commit contains *both* the version change and the regenerated checksum rows.
   A dependency PR with metadata changes but no version change (or vice versa) is rejected.
3. **Majors** (`material`, `gradle`, `jni`, AGP, Kotlin): never auto-merge. Each needs an owner, a plan issue,
   and a dedicated validation pass.
4. **Never** solve a checksum failure with `-Dorg.gradle.dependency.verification=off` in normal CI. The
   flag exists in exactly one place: the manual refresh workflow, operating on the file being regenerated.

## Remaining work to close MG-009

- [ ] Retry #10 **after** the metadata refresh (it currently trips strict verification on the Kotlin plugin
      marker POM under setup-gradle v6). Until then every workflow — including the refresh one — stays on
      setup-gradle v4 (`ed408507…`).
- [ ] Dispatch `Refresh dependency verification metadata`, review the diff, and land #1 / #2 / #4 in one
      metadata-bump commit each.
- [ ] File the Gradle 9 and jni 0.22 plan issues so they are tracked rather than silently parked.
- [ ] Revisit `material` 1.14 after the v3.9.3 UI work merges.
