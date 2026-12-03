# Security and update integrity

## Supported distribution
MediaGrabber distributes signed ARM64 Android 10+ APKs through this repository's GitHub Releases only. No Play Store, AAB, legacy storage, or minification is required.

## Dependency and build safeguards
- Cargo.lock is committed and CI/build.sh use `--locked`.
- Existing GitHub Actions are pinned to immutable upstream commit IDs; Dependabot maintains updates.
- The Gradle wrapper archive has an official SHA-256 pin. Gradle dependency verification checks SHA-256 values for plugins, metadata, runtime and test artifacts.
- Verification metadata was bootstrapped from artifacts actually resolved from configured HTTPS repositories. This is **trust on first use**, not independent proof that upstream artifacts were uncompromised. Changes to it require review; do not regenerate it merely to silence a mismatch. Checksums are intentionally not auto-regenerated in CI.
- The engine's transitive Jackson family is aligned to the patched 2.18.x BOM; Guava Android, Commons IO, Commons Lang and Commons Compress use targeted same-major security constraints rather than upgrading the entire engine/UI stack.
- CI queries OSV for every locked crates.io dependency and resolved app Maven runtime/test components. It fails on advisories and incomplete scans. No automatic CVE suppression is configured. OSV results are time-sensitive and not proof of absence of vulnerabilities.
- Gradle plugin/build-tool coordinates are checksum-verified but are not all included in the app Maven OSV inventory. Android system JSON and bundled Python/FFmpeg/aria2c/QuickJS binaries require separate upstream/mobile-runtime monitoring; a clean Maven scan does not cover their embedded packages.

## APK updater
The APK is fetched using HTTPS, saved to a randomly named private cache file, bounded to 250 MiB, and checked for download completeness. Before handing it to Android's installer, MediaGrabber checks the archive's application ID, increasing version code, and the exact set of current installed signing certificates. Wrong-package, unsigned, older/same-version and differently signed APKs are rejected. The Android package installer independently validates APK signatures/content and remains the final installation authority.

Signing-key rotation is deliberately not accepted by the preflight check until an explicit signing-lineage policy is implemented. Debug APKs cannot update a production-signed installation. Never distribute a debug build as an official update. The FileProvider is non-exported and exposes only the updates cache directory. The updater does not introduce a new signing key or ask users to provide one.

## Download-engine updates
Engine updates remain delegated to youtubedl-android's stable `updateYoutubeDL` implementation over its upstream update path. This work does not claim independent verification of every Python package/archive or establish a new root of trust for those updates. Upstream yt-dlp/youtubedl-android release infrastructure remains trusted. No custom updater or new update host was added. Monitor those projects' security advisories before release.

## Local privacy and network behavior
Backups and cleartext traffic remain disabled. Downloads use scoped MediaStore/SAF access. Diagnostic log entries redact complete HTTP/HTTPS/FTP URLs (including credential, path, query and fragment values) and common secret assignments before storage; diagnostics are in-memory and not automatically transmitted. Content titles, device information and non-URL text can still appear: review diagnostics before sharing.

User-provided HTTP(S) media URLs intentionally cause network requests, including possible local-network destinations. This is a personal downloader, not a hardened untrusted-URL proxy or browsing sandbox. Do not import untrusted links on networks where local destinations must never be contacted.

## Reporting
Do not post credentials, private media URLs, keystores or passwords in public issues. Report security concerns privately to the repository maintainer through an available private security-reporting channel; if none is enabled, first ask for a private contact without posting exploit details or secrets.
