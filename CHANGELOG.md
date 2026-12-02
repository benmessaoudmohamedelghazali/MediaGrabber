# Changelog

## v2.0.0 — Liquid Glass & Turbo Engine (Open-Source Release)
- **Liquid Glass UI/UX**: Redesigned Home, Quality Picker, Playlist, and Settings screens with obsidian-aurora ambient backdrop, frosted translucent cards with specular rim strokes, API 31+ GPU `RenderEffect` backdrop blur, edge-to-edge `WindowInsets`, and tactile spring press physics.
- **Download Speed Enhancements**:
  - Fixed `aria2c` flag concatenation bug in `rustlib/src/lib.rs` (`--enable-http-pipelining=true --max-http-request-headers=0`).
  - Lowered `--min-split-size` from `4M` to `1M` and enabled `--stream-piece-selector=geom`, `--optimize-concurrent-downloads=true`, `--http-accept-gzip=true`, `--async-dns=true`, and `--disk-cache=32M` so short social media clips (TikTok, Reels, Shorts, X) saturate parallel connections immediately.
  - Added `FastMetaProbe` for ~250 ms oEmbed/OpenGraph metadata previews and platform badges on non-YouTube links.
  - Throttled foreground notification updates (450 ms) and moved `JobQueue` history persistence to async `Dispatchers.IO`.
  - Restored a valid progressive-stream `SpeedTest` benchmark in Settings.
- **UX Polish**: Added Smart Clipboard detection banner and wired the Rust-powered `.m3u`/`.csv`/`.txt` Batch Importer on the Home screen.
- **Open-Source Readiness**: Removed hardcoded signing passwords and personal donation identifiers; added `keystore.properties.example`, `support.properties.example`, `LICENSE`, `CONTRIBUTING.md`, and GitHub Actions CI.

## v1.6.5
- Fixed native executable discovery (`libaria2c.so`, `libffmpeg.so`) and aria2 connection cap.

## v1.6.4
- Isolated simultaneous downloads per job directory, improved error handling, history retention, cancellation, and speed parsing.
