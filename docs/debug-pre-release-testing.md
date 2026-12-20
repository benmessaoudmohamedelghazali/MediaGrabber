# MediaGrabber 6.0.0-alpha.4 — preview tester guide

This is a **fresh tester build: 6.0.0-alpha.4 (versionCode 89)**, advancing from alpha 3 / code 88 because alpha 3 has already been released. It keeps the established XML-based Main screen as the only launcher and adds explicit link-intake, media-request, queue-repository and diagnostics-consent boundaries. This is a Debug preview, not a stable production update.

The package is **`com.mediahub.grabber.debug`**, separate from the production app. If Android reports a signing mismatch with an older debug preview, uninstall only the older **debug** app before installing alpha 4. Never uninstall the production MediaGrabber app.

## Get the APK

Open [PR #48](https://github.com/benmessaoudmohamedelghazali/MediaGrabber/pull/48), follow the latest successful Android CI run, and download the **`MediaGrabber-debug-pre-release-apk`** artifact. Extract `app-debug.apk` from the downloaded artifact archive. This is an Actions artifact, not a published GitHub Release.

Before installation, verify package `com.mediahub.grabber.debug`, version code `89`, version name `6.0.0-alpha.4-debug`, and the Debug APK signature with Android build tools. The Android CI job compiles and uploads the APK; it does not run the dedicated pre-release `aapt`/`apksigner` verification step.

## What changed in alpha 4

- Paste, share/Open With, clipboard, Ask, browser and the retained WebView bridge route URL validation through the shared `LinkIntake` contract.
- A serializable `MediaRequest` explicitly carries the validated link, preview metadata and collection routing through Activity Intents. Picker and playlist choices restore from saved state.
- Runtime queue consumers use the `DownloadQueueRepository` boundary. The existing AtomicFile/StateFlow `JobQueue` implementation remains; this is not a Room migration or a claim of completed process-death acceptance.
- Bug-report submission displays a redacted preview and requires explicit user confirmation before sending.
- Settings displays version, version code and source commit. `MainActivity` remains the sole launcher; Browse still uses a WebView.

## Focused test checklist

### Link intake and restoration
- Try paste, Android share/Open With, clipboard, Ask and browser-page Grab. Confirm each path reaches the expected picker or collection flow.
- Try malformed URLs, embedded credentials, invalid authorities and punctuation around a copied link. Confirm unsupported input is rejected cleanly.
- Open a YouTube video URL containing a playlist parameter and verify it remains a single video; open a true collection URL and verify collection routing.
- Select a quality/audio option, rotate or recreate the Activity, and confirm the selected tab, format identity and MP3 intent remain correct.
- Open a playlist, refresh its rows, and confirm selected items and quality survive.

### Queue and recovery boundary
- Queue video, audio, playlist, clip and MP3 work; pause and resume selected jobs.
- Confirm queue views and actions still behave normally through Main, Downloads, Gallery and Settings.
- Where test equipment allows, kill the process during a job, relaunch, and record whether interrupted RUNNING work is re-queued and paused work remains paused. Do not infer process-death or exactly-once publication guarantees from the interface boundary alone.
- Record partial-file, retry and MediaStore/SAF publication behavior. Use the [device validation matrix](device-validation-matrix.md) for full acceptance steps.

### Consent-first diagnostics
- Open the bug-report dialog and inspect the preview. Confirm private URLs, paths, IPs and credential-like values are redacted as expected.
- Cancel and verify nothing is submitted. Send only with explicit consent; do not include private URLs, cookies, account credentials, payment secrets or tokens in public reports.

### UI consistency
- Launch the app and confirm the Main screen matches the current XML layout.
- Navigate between Main, Browse, Gallery and Downloads. Check that bottom navigation keeps the same shape, size, spacing and icon style.
- Change accent palettes in Settings and verify live updates across Main, Gallery, Picker and Settings.
- Open Picker after pasting a link. Confirm the title, preview, quality rows, icons and controls stay legible.
- Verify dark/light theme switching, English/French/Arabic labels, RTL layout and reduced-motion behavior.

### YouTube downloads
- Inspect a public YouTube video; confirm metadata and thumbnail load.
- Try one video quality and one audio format.
- Confirm a failed exact native itag does not immediately fail the whole job; the downloader should try the corresponding yt-dlp fallback.
- Check the queue error message if all available fallback formats fail.
- Pause and resume a download and verify the partial data is preserved.

### Instagram video and photos
- Inspect a public Instagram video/reel and confirm link intake returns quickly. Check thumbnail, quality list and server-reported size where available; missing size should remain unknown rather than estimated.
- Download, pause and resume a video.
- Open public single-photo and carousel posts. Select Photos; if the first metadata response omitted image rows, verify the independent photo lookup.
- Download one image and, for a carousel, try both one individual image and the all-photos row.
- Private/login-gated posts or changed provider pages may return no data; record the exact public post type and visible error.

### Existing screens and support
- Check Gallery filters, selection, sharing and deletion.
- Check Settings destination-folder and download preferences.
- Open the Telegram community link and verify no unexpected reporting or background upload occurs.

## What to include in a bug report

- Alpha version shown in Settings.
- Android version/API level and device model.
- Provider and post type (public video, reel, single photo, carousel, playlist).
- Exact steps, expected behavior and actual result.
- If a download fails, include the redacted diagnostic excerpt around metadata, selected format, engine selection and final error.

## Known limitations

- This is an early debug preview, not a stable signed production update.
- The XML picker and existing screens are intentionally retained; Browse still uses a WebView.
- The queue repository is currently an interface over the existing AtomicFile implementation; physical process-death acceptance is still pending.
- YouTube may reject formats or require provider-side authentication/availability changes. Instagram public metadata may omit sizes/thumbnails or block unauthenticated photo extraction.
- The dedicated Telegram bot/backend and encrypted credential vault are follow-up work. The current public group link and consent-based diagnostic report flow remain in place.
- CI build success is not a substitute for real-device testing or verification of the APK identity/signature after download.

Please report regressions rather than assuming that every provider or private post is supported.

## Verifying that you are running alpha 4

The app installs as a separate **`com.mediahub.grabber.debug`** application and is labelled **Media Grabber DEBUG**. Opening the stable "Media Grabber" icon will not show this preview.

Open **Settings** and scroll to the bottom. The footer must read `Media Grabber v6.0.0-alpha.4-debug (89) · <commit>`. If it shows a lower version code, you are running an older debug build.
