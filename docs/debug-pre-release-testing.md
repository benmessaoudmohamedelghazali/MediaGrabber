# MediaGrabber 6.0.0-alpha.3 — preview tester guide

This preview is **6.0.0-alpha.3 (versionCode 88)**. It keeps the established XML-based Main screen as the only launcher, carries forward the alpha 2 UI/download feedback work, and adds a clear build identity for testers.

The preview package is **`com.mediahub.grabber.debug`**. It is separate from the production package and can be installed alongside the stable app. If Android reports a signing mismatch with an earlier debug preview, uninstall only the older **debug** app and then install alpha 3. Never uninstall the production MediaGrabber app.

## Get the APK

Download **`MediaGrabber-6.0.0-alpha.3-debug.apk`** from the GitHub pre-release named **MediaGrabber 6.0.0-alpha.3 — Debug Pre-release**.

## What changed in alpha 3

- The debug app is visibly labelled **Media Grabber DEBUG** in English, French, and Arabic so it is not mistaken for the production app.
- Settings shows the build version, version code, and source commit, making the installed APK traceable to its source.
- Debug pre-release CI verifies APK package identity, version name, version code, and signature before publication.

## Preview functionality carried forward from alpha 2

- The separate handcrafted V6 home screen has been removed. MainActivity and its existing XML layout are the only launcher and share/Open With entry point.
- Gallery navigation now uses the same background, height, margins, typography, and icon drawables as Main.
- Accent palette changes are applied live through Main, Gallery, Picker, and Settings rather than leaving old static tints behind.
- Numeric YouTube format IDs keep the exact selected itag first, then fall back to a height-aware yt-dlp selector when that itag is not available to yt-dlp's download extractor.
- Instagram link inspection now uses bounded native probes and returns usable presets rather than waiting indefinitely for a full format crawl.
- The Photos tab can independently fetch public post images when the first metadata response did not include image rows.
- Instagram video rows display server-reported byte size when the CDN exposes a reliable Content-Length or Content-Range. If the server does not expose one, the UI correctly reports size as unknown.

## Focused test checklist

### UI consistency
- Launch the app and confirm the Main screen matches the current XML layout.
- Navigate between Main, Browse, Gallery, and Downloads. Check that the bottom navigation keeps the same floating shape, size, spacing, and icon style.
- Open Settings, change accent palettes several times, and verify the selected colors update without closing/reopening the app.
- Open Picker after pasting a link. Confirm the title, preview, quality rows, icons, and controls stay legible and use the same accent palette.
- Verify dark/light theme switching still works.

### YouTube downloads
- Inspect a public YouTube video; confirm metadata and thumbnail load.
- Try one video quality and one audio format.
- Confirm a failed exact native itag does not immediately fail the whole job; the downloader should try the corresponding yt-dlp fallback.
- Check the queue error message if all available fallback formats fail.
- Pause and resume a download and verify the partial data is preserved.

### Instagram video
- Inspect a public Instagram video/reel and confirm link intake returns quickly.
- Confirm a usable preset is available even when exact format refinement is slow.
- Check the thumbnail and quality list.
- Check the size label. It should display a real server-reported size when available, otherwise show that size is unknown rather than inventing an estimate.
- Download, pause, and resume a video.

### Instagram photos
- Open a public single-photo post and a carousel post.
- Select Photos in the picker. If no image rows were returned during the initial probe, the picker should perform an independent photo lookup and populate them.
- Download one image and, for a carousel, try one individual image and the all-photos row.
- Login-gated or private posts may return no photos; report the exact public post type and visible error.

### Existing screens and support
- Check that Gallery filters, selection, sharing and deletion still work.
- Check Settings destination-folder and download preferences.
- Open the Telegram community link and the bug-report consent dialog.
- Diagnostic reports remain opt-in. Never include private URLs, cookies, account credentials, payment secrets, or tokens in public reports.

## What to include in a bug report

- Alpha version shown in Settings.
- Android version/API level and device model.
- Provider and post type (public video, reel, single photo, carousel, playlist).
- Exact steps, expected behaviour, actual result.
- If a download fails, include the redacted diagnostic excerpt around metadata, selected format, engine selection, and final error.

## Known limitations

- This is an early debug prerelease, not a stable signed production update.
- The XML picker and some existing screens are intentionally retained while the design and flow are made consistent.
- YouTube may reject formats or require provider-side authentication/availability changes. The new fallback improves resilience but cannot guarantee every video can be downloaded.
- Instagram's public page/CDN metadata may omit video size or thumbnails and may block unauthenticated photo extraction.
- The dedicated Telegram bot/backend and encrypted credential vault are still follow-up work. The current public group link and consent-based diagnostic report flow remain in place.
- CI verification is not a substitute for testing on real devices and real public media links.

Please report regressions rather than assuming that every provider or private post is supported.

## Verifying that you are running this build

The debug build installs as a **separate app** (`com.mediahub.grabber.debug`) next to any stable install and is labelled **Media Grabber DEBUG**. Opening the stable "Media Grabber" icon will therefore never show debug-build changes.

Open **Settings** and scroll to the bottom. The footer must read `Media Grabber v6.0.0-alpha.3-debug (88) · <commit>`. If it shows a lower versionCode, you are running an older install.
