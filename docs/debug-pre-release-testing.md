# MediaGrabber 5.9.6 debug pre-release — tester guide

This branch prepares version **5.9.6 (versionCode 85)**. Debug builds are isolated as **`com.mediahub.grabber.debug`** and show the **MediaGrabber Dev** label. They are not production upgrades and use the machine/CI-local Android debug signing identity.

## Obtain the build

The audit is delivered as a draft pull request. Download the CI artifact named **`MediaGrabber-debug-pre-release-apk`** from the PR's successful **Android & Rust CI** run. Do not install an old APK from a prior stable/test release and assume it contains these changes.

## Install safely

1. Download and extract the workflow artifact ZIP.
2. Install the APK on an ARM64 Android 10+ device.
3. Keep the production MediaGrabber app installed. The `.debug` application ID permits side-by-side installation.
4. Open **Settings → About → Developer self-checks** and run the checks.
5. Use **Copy report** to copy the diagnostic output when reporting a failure.

The debug build has a different application ID and is not intended to update or replace `com.mediahub.grabber`.

## Focused test checklist

- Paste a supported HTTP(S) link and verify the actual native quality picker opens.
- Select video qualities and verify the selected format is used.
- Select original audio and MP3 conversion; verify the resulting output type.
- Test a public photo post and a playlist/collection.
- Start a download, pause it, resume it, cancel it, and inspect the queue after app/process restart.
- Open, share and delete a completed item from Gallery/Downloads; verify other device files cannot be selected through the WebView bridge.
- Use a metadata title containing characters such as `< > " ' &` and verify it appears as plain text.
- Change the destination folder with the Storage Access Framework and verify saved media remains visible/openable.
- Confirm Settings/About shows the version from the built APK and the diagnostics action is present only in debug builds.

## Report failures

Include:
- exact Android version/API level and device ABI;
- app version shown in Settings;
- the copied self-check report;
- exact steps to reproduce and expected/actual result;
- whether the test used a standard MediaStore destination or a custom SAF folder.

Remove private URLs, account credentials, tokens and personal media links before sharing logs. The self-check report identifies checks that it does not run; a green self-check is not equivalent to a full device acceptance test.

## Known limitations of this pre-release

- The diagnostics do not perform real internet extraction or downloads, codec conversions, MediaStore/SAF publishing, installer upgrades, notification delivery, or process-death UI testing.
- Provider availability and site extraction behaviour can change independently of the app.
- The pre-release is for testing only and must not be treated as a stable signed production update.
