# Contributing to Media Grabber

Contributions, bug reports, and pull requests are welcome!

## Development Setup

1. Install **JDK 17**, **Android SDK (API 34)**, **NDK 27**, and **Rust** with `aarch64-linux-android`.
2. Run `cd rustlib && cargo test` to verify the Rust core.
3. Run `gradle :app:testDebugUnitTest` to verify the Kotlin unit tests.
4. Keep `keystore.properties`, `support.properties`, and `*.jks` out of version control.

## Code Style

- Keep UI components responsive and non-blocking; run all network, extraction, and disk I/O off the main thread.
- Any new `aria2c` or `yt-dlp` planner flags belong in `rustlib/src/lib.rs` (with unit tests) and must stay mirrored in `Native.kt`.
- Never add ads, analytics, or tracking SDKs.
