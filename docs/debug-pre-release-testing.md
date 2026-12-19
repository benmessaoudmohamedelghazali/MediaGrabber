# MediaGrabber 6.0.0-alpha.1 — preview tester guide

This is an early v6 preview build (**versionCode 86**). It introduces the new native home and download-queue experience while reusing the existing extraction engine and established media screens.

The preview package is **`com.mediahub.grabber.debug`**. It is separate from the production package and is intended for side-by-side testing, not as a production update.

## Get the APK

Download **`MediaGrabber-6.0.0-alpha.1-debug.apk`** from the GitHub pre-release named **MediaGrabber 6.0.0-alpha.1 — Debug Pre-release**, or download the `MediaGrabber-debug-pre-release-apk` artifact from its successful Actions run.

## Install safely

1. Download the APK to your Android device.
2. Allow installation from your browser or file manager when Android asks.
3. Install without uninstalling the production MediaGrabber app. The preview uses the separate `.debug` application ID.
4. Launch **Media Grabber** and verify that the Home and Queue tabs open.

Removing the preview app later will not remove the production app. Do not use this alpha for your only copy of important media or download history.

## What to test

### Native home and link intake
- Paste a valid HTTP(S) media link and tap **Find media**.
- Share a supported link from another app into Media Grabber.
- Use Android **Open with** for a supported media link.
- Check that the metadata preview leads into the existing format picker, rather than immediately queuing a made-up format.
- Try a normal single video, an audio source, a public photo post, and a playlist/collection where available.

### Download queue
- Queue a download and confirm that it appears in Queue.
- Check progress, status and speed while it is running.
- Pause and resume a running download.
- Cancel a queued or active download.
- Retry a failed job and remove finished history.
- Navigate Home → Queue → Home and confirm the summary stays current.

### Existing media screens
- Open Library and verify that saved media is visible.
- Open Settings and confirm theme, destination and existing preferences still work.
- Verify a completed download can be opened or shared from the existing media screens.
- Test a custom Storage Access Framework destination only with files you can safely replace or delete.

### Community and bug reports
- Open the Telegram community link.
- Use **Report a bug** and read the consent text carefully.
- A diagnostic report is sent only after you explicitly confirm. The report path uses the current redaction routine; do not attach private URLs, cookies, account credentials or personal media links in a public issue.

The preview workflow reads optional support/report configuration from the repository's `SUPPORT_PROPERTIES` Actions secret. If that secret is not configured for the workflow, optional integrations will remain disabled in the build.

## How to report a problem

Please include:
- preview version shown in Settings;
- Android version/API level and device model;
- exact steps to reproduce;
- expected result and what happened instead;
- whether the issue happened on Home, Queue, format selection, download, Library or Settings.

Never include passwords, cookies, Telegram bot tokens, payment secrets, signing keys, or private media URLs in a report.

## Current alpha limitations

- This milestone replaces the launcher/home and adds the first native queue surface; the format picker, playlist screen, gallery, settings and browser still reuse existing implementations.
- The full v6 package/module migration and encrypted credential vault are not complete.
- Telegram community access and the existing consent-based report relay are present; a dedicated Telegram bot/backend workflow is still being completed.
- This is an early preview. Site availability and extraction behaviour depend on the source platforms, and real-device testing is still required before a stable release.

Please report regressions rather than assuming that a feature is ready for production use.
