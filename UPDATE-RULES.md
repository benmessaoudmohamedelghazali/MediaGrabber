# How to ship the next version without install errors

1. `versionCode += 1` (must always grow) and set `versionName`.
2. Keep `applicationId = com.mediahub.grabber`.
3. Keep `app/src/main/jniLibs/arm64-v8a/libgrabber_core.so` filename unchanged
   (the JNI symbol names in rustlib/src/lib.rs are bound to
   `com.mediahub.grabber.Native`).
4. Build with the flagged keystore: `./build.sh` (it refuses to run without it).
5. Install over the top — never uninstall. Data and history are preserved.

If Android still complains:
| Message | Cause | Fix |
|---|---|---|
| INSTALL_FAILED_UPDATE_INCOMPATIBLE | different signing key | restore grabber-release.jks from Drive |
| INSTALL_FAILED_VERSION_DOWNGRADE | versionCode not increased | bump versionCode |
| App not installed / corrupt package | APK copy corrupted | re-copy, check SHA-256 |
| INSTALL_FAILED_NO_MATCHING_ABIS | x86 device/emulator | use an arm64 phone or build an x86_64 variant |
