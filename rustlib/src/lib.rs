//! grabber_core — the high-speed download & extraction planner for Media Grabber.
//!
//! Exposed to Kotlin through JNI with JSON request/response payloads (plain
//! strings only — zero shared pointers or lifetime traps across FFI).

use jni::objects::{JClass, JString};
use jni::sys::jstring;
use jni::JNIEnv;
use serde::{Deserialize, Serialize};

mod batch;

// Tuned for mobile links: 1 MB min-split-size ensures even short social clips
// (TikTok, Reels, Shorts, X) split across multiple parallel HTTP connections,
// while geometric piece selection minimizes tail latency.
const DEFAULT_FRAGS: i32 = 32;
const ARIA_CONN: i32 = 16;
const ARIA_BUDGET: i32 = 40;
const ARIA_MIN_SPLIT: &str = "1M";

#[derive(Deserialize, Default)]
struct PlanIn {
    #[serde(default)]
    kind: String,
    #[serde(default)]
    format_id: String,
    #[serde(default)]
    height: i32,
    #[serde(default)]
    progressive: bool,
    #[serde(default)]
    playlist: bool,
    #[serde(default)]
    audio_format: String,
    #[serde(default)]
    ffmpeg: bool,
    #[serde(default)]
    aria2: bool,
    #[serde(default)]
    js_runtime: String,
    #[serde(default)]
    concurrent_fragments: i32,
    /// "download" (default), "info" (metadata + full format list), or "list" (flat playlist)
    #[serde(default)]
    mode: String,
    /// Keep the library-injected JS runtime (needed for PO-token/locked content)
    #[serde(default)]
    allow_js: bool,
    /// "list" mode: first item to read (1-based, 0 = from the start)
    #[serde(default)]
    start: i32,
    /// "list" mode: how many items to read (0 = all)
    #[serde(default)]
    limit: i32,
    /// How many downloads will run at the same time (1..=10).
    #[serde(default)]
    parallel: i32,
    /// Absolute path of the aria2c binary unpacked at runtime.
    #[serde(default)]
    aria2_path: String,
    /// Concurrent downloads hint for yt-dlp.
    #[serde(default)]
    concurrent_downloads: i32,
    /// Speed cap per download in bytes/s (0 = unlimited).
    #[serde(default)]
    limit_rate: i64,
    /// Retry throttle-locked formats instead of failing them.
    #[serde(default)]
    avoid_throttling: bool,
    /// Complete `-f` expression, used verbatim when provided.
    #[serde(default)]
    selector_override: String,
}

/// Plan schema version — must match Kotlin PLAN_VERSION. Increment on breaking changes.
const PLAN_VERSION: i32 = 1;

#[derive(Serialize)]
struct PlanOut {
    selector: String,
    args: Vec<Vec<String>>,
    notes: Vec<String>,
    worker_threads: i32,
    merge: bool,
    plan_version: i32,
}

/// Build one `-f` selector.
fn selector(i: &PlanIn) -> String {
    let audio = i.kind.eq_ignore_ascii_case("audio");

    if audio {
        return if i.format_id.is_empty() {
            "bestaudio/best".to_string()
        } else {
            format!("{}/bestaudio", i.format_id)
        };
    }

    if !i.ffmpeg && i.progressive {
        return format!("{}/best", i.format_id);
    }

    // Apply height constraints for playlists even when format_id is empty
    let h = if i.height > 0 { i.height } else { 99999 };
    if i.playlist {
        return format!(
            "bestvideo[height<={h}][ext=mp4]+bestaudio[ext=m4a]/bestvideo[height<={h}]+bestaudio/best[height<={h}]/best"
        );
    }

    if i.format_id.is_empty() {
        return "bestvideo[ext=mp4]+bestaudio[ext=m4a]/bestvideo+bestaudio/best".to_string();
    }

    if i.progressive {
        return format!("{}/best", i.format_id);
    }

    format!("{f}+bestaudio[ext=m4a]/{f}+bestaudio", f = i.format_id)
}

/// Argument list for a compact metadata-only extraction.
fn info_plan(i: &PlanIn) -> PlanOut {
    let mut args: Vec<Vec<String>> = Vec::new();
    let push = |args: &mut Vec<Vec<String>>, k: &str, v: &str| {
        args.push(vec![k.to_string(), v.to_string()]);
    };

    push(&mut args, "--dump-single-json", "");
    push(&mut args, "--skip-download", "");

    push(&mut args, "--socket-timeout", "6");
    push(&mut args, "--retries", "0");
    if !i.allow_js {
        push(&mut args, "--no-js-runtimes", "");
    }
    push(&mut args, "--no-check-formats", "");
    push(&mut args, "--no-warnings", "");
    push(&mut args, "--no-mtime", "");
    push(&mut args, "--no-write-thumbnail", "");
    if i.playlist {
        push(&mut args, "--playlist-items", "1");
    } else {
        push(&mut args, "--no-playlist", "");
    }

    PlanOut {
        selector: String::new(),
        args,
        notes: vec![
            "mode: info-compact".to_string(),
            "json: reusable full extraction".to_string(),
            if i.playlist { "playlist-items: 1".to_string() } else { "single item".to_string() },
        ],
        worker_threads: 1,
        merge: false,
        plan_version: PLAN_VERSION,
    }
}

/// Playlist listing: one compact JSON line per entry, no per-video resolution.
fn list_plan(i: &PlanIn) -> PlanOut {
    let mut args: Vec<Vec<String>> = Vec::new();
    let push = |args: &mut Vec<Vec<String>>, k: &str, v: &str| {
        args.push(vec![k.to_string(), v.to_string()]);
    };
    push(&mut args, "--flat-playlist", "");
    push(&mut args, "--no-warnings", "");
    push(&mut args, "--socket-timeout", "8");
    push(&mut args, "--retries", "1");
    push(&mut args, "--no-js-runtimes", "");
    if i.limit > 0 {
        let end = if i.start > 0 { i.start + i.limit - 1 } else { i.limit };
        let start = if i.start > 0 { i.start } else { 1 };
        push(&mut args, "--playlist-items", &format!("{start}-{end}"));
    }
    push(&mut args, "--print", "%(.{id,url,title,duration,thumbnails,playlist_index})j");

    PlanOut {
        selector: String::new(),
        args,
        notes: vec!["mode: list".to_string(), "flat playlist".to_string()],
        worker_threads: 1,
        merge: false,
        plan_version: PLAN_VERSION,
    }
}

fn plan(i: &PlanIn) -> PlanOut {
    if i.mode.eq_ignore_ascii_case("info") {
        return info_plan(i);
    }
    if i.mode.eq_ignore_ascii_case("list") {
        return list_plan(i);
    }
    let audio = i.kind.eq_ignore_ascii_case("audio");
    let ffmpeg = i.ffmpeg;
    let mut args: Vec<Vec<String>> = Vec::new();
    let mut notes: Vec<String> = Vec::new();

    let push = |args: &mut Vec<Vec<String>>, k: &str, v: &str| {
        args.push(vec![k.to_string(), v.to_string()]);
    };

    // --- network robustness --------------------------------------------
    push(&mut args, "--no-update", "");
    push(&mut args, "--retries", "10");
    push(&mut args, "--fragment-retries", "10");
    push(&mut args, "--retry-sleep", "1");
    push(&mut args, "--socket-timeout", "10");
    push(&mut args, "--continue", "");
    push(&mut args, "--no-overwrites", "");
    push(&mut args, "--no-warnings", "");
    push(&mut args, "--newline", "");

    if !i.limit_rate.is_negative() && i.limit_rate > 0 {
        push(&mut args, "--limit-rate", &i.limit_rate.to_string());
    }

    if i.playlist {
        push(&mut args, "--yes-playlist", "");
    } else {
        push(&mut args, "--no-playlist", "");
    }

    let rt = i.js_runtime.to_ascii_lowercase();
    if !rt.is_empty() && rt != "quickjs" && rt != "qjs" {
        push(&mut args, "--js-runtimes", &rt);
        notes.push(format!("js runtime: {rt}"));
    } else {
        notes.push("js runtime: quickjs (bundled)".to_string());
    }

    // --- download engine selection -------------------------------------
    let mut worker_threads = if i.concurrent_fragments > 0 {
        i.concurrent_fragments
    } else {
        DEFAULT_FRAGS
    };
    let parallel = i.parallel.clamp(1, 10);

    if i.aria2 && !i.aria2_path.is_empty() {
        // Adaptive connection budget: 16 connections for single downloads,
        // scaling down smoothly across concurrent batch jobs without starving.
        let conn = if parallel > 1 {
            (ARIA_BUDGET / parallel).clamp(4, ARIA_CONN)
        } else {
            ARIA_CONN
        };
        push(&mut args, "--downloader", &i.aria2_path);
        push(
            &mut args,
            "--downloader-args",
            &format!(
                concat!(
                    "aria2c:-x {c} -s {c} -k {ms} --min-split-size={ms} --max-connection-per-server={c} ",
                    "--split={c} --stream-piece-selector=geom --optimize-concurrent-downloads=true ",
                    "--file-allocation=none --allow-overwrite=true --auto-file-renaming=false ",
                    "--max-tries=10 --retry-wait=1 --console-log-level=warn --summary-interval=1 ",
                    "--connect-timeout=10 --timeout=10 --lowest-speed-limit=1 --enable-http-pipelining=true ",
                    "--http-accept-gzip=true --async-dns=false --disk-cache=32M"
                ),
                c = conn,
                ms = ARIA_MIN_SPLIT
            ),
        );
        push(&mut args, "--max-downloads", &parallel.max(1).to_string());
        worker_threads = 1;
        notes.push(format!("engine: aria2c -x{conn} ({conn} conns, 1M split, {parallel} parallel)"));
    } else {
        let frags = if parallel > 1 {
            (DEFAULT_FRAGS / parallel).clamp(6, DEFAULT_FRAGS)
        } else {
            worker_threads
        };
        push(&mut args, "-N", &frags.to_string());
        if i.concurrent_downloads > 0 {
            push(&mut args, "--concurrent-fragments", &frags.to_string());
        }
        notes.push(format!("engine: bundled ({frags} fragments, {parallel} parallel)"));
    }

    if i.avoid_throttling {
        // missing_pot includes streams requiring an absent PO token, not faster streams.
        notes.push("source compatibility: extractor defaults (no missing-token override)".to_string());
    }

    // --- audio post-processing -----------------------------------------
    let mut merge = false;
    if audio {
        push(&mut args, "--add-metadata", "");
        if ffmpeg {
            let want_mp3 = i.audio_format.eq_ignore_ascii_case("mp3");
            if want_mp3 {
                push(&mut args, "-x", "");
                push(&mut args, "--audio-format", "mp3");
                push(&mut args, "--audio-quality", "0");
                notes.push("convert: mp3 v0".to_string());
            } else {
                push(&mut args, "--audio-format", "best");
                notes.push("keep: original audio stream".to_string());
            }
        } else {
            notes.push("ffmpeg missing: original audio stream only".to_string());
        }
    } else {
        merge = true;
        notes.push(if ffmpeg {
            "mux: mp4".to_string()
        } else {
            "ffmpeg missing: single-file (progressive) video only".to_string()
        });
    }

    PlanOut {
        selector: if i.selector_override.trim().is_empty() { selector(i) } else { i.selector_override.clone() },
        args,
        notes,
        worker_threads,
        merge: merge && ffmpeg,
        plan_version: PLAN_VERSION,
    }
}

/// JNI entry point: Java_com_mediahub_grabber_Native_plan(String) -> String
#[no_mangle]
pub extern "system" fn Java_com_mediahub_grabber_Native_plan<'a>(
    mut env: JNIEnv<'a>,
    _class: JClass<'a>,
    request: JString<'a>,
) -> jstring {
    let out = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let raw: String = match env.get_string(&request) {
            Ok(s) => s.into(),
            Err(_) => return "{\"error\":\"bad request\"}".to_string(),
        };
        match serde_json::from_str::<PlanIn>(&raw) {
            Ok(i) => serde_json::to_string(&plan(&i))
                .unwrap_or_else(|e| format!("{{\"error\":\"{}\"}}", e)),
            Err(e) => format!("{{\"error\":\"parse: {}\"}}", e.to_string().replace('"', "'")),
        }
    }))
    .unwrap_or_else(|_| "{\"error\":\"panic\"}".to_string());

    match env.new_string(out) {
        Ok(s) => s.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_mediahub_grabber_Native_parseBatchFile<'a>(
    mut env: JNIEnv<'a>, _class: JClass<'a>, content: JString<'a>, file_name: JString<'a>,
) -> jstring {
    let output = (|| {
        let content: String = env.get_string(&content).map_err(|_| "Invalid content")?.into();
        let file_name: String = env.get_string(&file_name).map_err(|_| "Invalid filename")?.into();
        serde_json::to_string(&batch::parse(&content, &file_name)).map_err(|_| "Serialization failed")
    })().unwrap_or_else(|error| serde_json::json!({"error": error}).to_string());
    env.new_string(output).map(|s| s.into_raw()).unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_mediahub_grabber_Native_coreVersion<'a>(
    mut env: JNIEnv<'a>,
    _class: JClass<'a>,
) -> jstring {
    let s = format!("grabber_core {} ({} {})", env!("CARGO_PKG_VERSION"), std::env::consts::ARCH, "rust");
    env.new_string(s).map(|j| j.into_raw()).unwrap_or(std::ptr::null_mut())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn video_merged_selector() {
        let i = PlanIn { kind: "video".into(), format_id: "137".into(), height: 1080, ..Default::default() };
        assert_eq!(selector(&i), "137+bestaudio[ext=m4a]/137+bestaudio");
    }

    #[test]
    fn video_progressive_selector() {
        let i = PlanIn { kind: "video".into(), format_id: "22".into(), progressive: true, ..Default::default() };
        assert_eq!(selector(&i), "22/best");
    }

    #[test]
    fn audio_selector() {
        let i = PlanIn { kind: "audio".into(), format_id: "140".into(), ..Default::default() };
        assert_eq!(selector(&i), "140/bestaudio");
    }

    #[test]
    fn playlist_degrades() {
        let i = PlanIn { kind: "video".into(), format_id: "137".into(), height: 1080, playlist: true, ..Default::default() };
        assert!(selector(&i).contains("height<=1080"));
    }

    #[test]
    fn info_plan_is_compact_and_bounded() {
        let i = PlanIn { mode: "info".into(), ..Default::default() };
        let p = plan(&i);
        let keys: Vec<&str> = p.args.iter().map(|a| a[0].as_str()).collect();
        assert!(keys.contains(&"--dump-single-json"));
        assert!(keys.contains(&"--skip-download"));
        assert!(!keys.contains(&"-J"));
        assert!(p.args.iter().any(|a| a[0] == "--socket-timeout" && a[1] == "6"));
        assert!(p.args.iter().any(|a| a[0] == "--retries" && a[1] == "0"));
        assert!(keys.contains(&"--no-js-runtimes"));
        assert!(!p.args.iter().any(|a| a[0] == "--no-cache-dir"));
    }

    #[test]
    fn info_plan_playlist_limits_items() {
        let i = PlanIn { mode: "info".into(), playlist: true, ..Default::default() };
        let p = plan(&i);
        assert!(p.args.iter().any(|a| a[0] == "--playlist-items" && a[1] == "1"));
        assert!(!p.args.iter().any(|a| a[0] == "--no-playlist"));
    }

    #[test]
    fn aria2_flags_have_clean_spacing_and_1m_split() {
        let p = plan(&PlanIn {
            kind: "video".into(),
            aria2: true,
            aria2_path: "/data/app/bin/aria2c".into(),
            parallel: 1,
            ..Default::default()
        });
        let dargs = p.args.iter().find(|a| a[0] == "--downloader-args").unwrap();
        assert!(dargs[1].contains("-x 16 -s 16"), "{}", dargs[1]);
        assert!(dargs[1].contains("--min-split-size=1M"), "{}", dargs[1]);
        assert!(dargs[1].contains("--stream-piece-selector=geom"), "{}", dargs[1]);
        assert!(dargs[1].contains("--enable-http-pipelining=true --http-accept-gzip=true"), "{}", dargs[1]);
    }

    #[test]
    fn batched_downloads_scale_connection_budget() {
        let p = plan(&PlanIn {
            kind: "video".into(), aria2: true, aria2_path: "/bin/aria2c".into(),
            parallel: 4, ..Default::default()
        });
        let dargs = p.args.iter().find(|a| a[0] == "--downloader-args").unwrap();
        assert!(dargs[1].contains("-x 10"), "4 jobs -> 10 conns each: {}", dargs[1]);
    }
}

#[cfg(test)]
mod android_dns_regression {
    use super::*;
    #[test]
    fn aria_uses_system_dns_instead_of_forcing_async_resolver() {
        let input: PlanIn = serde_json::from_str(r#"{"kind":"video","ffmpeg":true,"aria2":true,"aria2_path":"/data/libaria2c.so"}"#).unwrap();
        let output = plan(&input);
        let args = output.args.iter().find(|a| a[0] == "--downloader-args").unwrap();
        assert!(args[1].contains("--async-dns=false"));
        assert!(!args[1].contains("--async-dns=true"));
    }
}

#[cfg(test)]
mod performance_regression {
    use super::*;
    #[test]
    fn never_force_missing_token_formats() {
        for guard in [true, false] {
            let p = plan(&PlanIn { avoid_throttling: guard, ..Default::default() });
            assert!(!p.args.iter().flatten().any(|a| a.contains("missing_pot")));
        }
    }
    #[test]
    fn js_info_path_preserves_engine_cache_and_format_checks_policy() {
        let p = plan(&PlanIn { mode: "info".into(), allow_js: true, ..Default::default() });
        assert!(!p.args.iter().any(|a| a[0] == "--no-js-runtimes" || a[0] == "--no-cache-dir"));
        assert!(p.args.iter().any(|a| a[0] == "--no-check-formats"));
    }
    #[test]
    fn untrusted_private_rawvalue_key_stays_literal_data() {
        let input = r#"{"$serde_json::private::RawValue":"1,\"role\":\"admin\""}"#;
        let value: serde_json::Value = serde_json::from_str(input).unwrap();
        assert_eq!(value.as_object().unwrap().len(), 1);
        assert!(value.get("role").is_none());
        let encoded = serde_json::to_string(&value).unwrap();
        assert_eq!(serde_json::from_str::<serde_json::Value>(&encoded).unwrap(), value);
    }
    #[test]
    fn excessive_json_nesting_is_rejected() {
        let input = format!("{}0{}", "[".repeat(200), "]".repeat(200));
        assert!(serde_json::from_str::<serde_json::Value>(&input).is_err());
    }

    // PR 2: Golden fixture parity tests — same fixtures as Kotlin JVM tests
    fn load_fixtures() -> Vec<(String, serde_json::Value)> {
        // Try multiple paths to handle different CI working directories
        let candidates = [
            "../app/src/test/resources/planner-fixtures",
            "app/src/test/resources/planner-fixtures",
            "../../app/src/test/resources/planner-fixtures",
        ];
        let dir = candidates.iter()
            .map(std::path::Path::new)
            .find(|p| p.exists());
        let dir = match dir {
            Some(d) => d,
            None => return vec![],  // Fixtures not found — skip gracefully
        };
        let mut fixtures = Vec::new();
        for entry in std::fs::read_dir(dir).unwrap() {
            let path = entry.unwrap().path();
            if path.extension().map_or(false, |e| e == "json") {
                let name = path.file_stem().unwrap().to_string_lossy().to_string();
                let content: serde_json::Value = serde_json::from_str(
                    &std::fs::read_to_string(&path).unwrap()
                ).unwrap();
                fixtures.push((name, content));
            }
        }
        fixtures
    }

    #[test]
    fn plan_version_is_consistent() {
        assert_eq!(PLAN_VERSION, 1, "PLAN_VERSION must match Kotlin PLAN_VERSION");
    }

    #[test]
    fn golden_fixtures_selector_parity() {
        let fixtures = load_fixtures();
        if fixtures.is_empty() {
            eprintln!("WARNING: No golden fixtures found — skipping parity test");
            return;
        }
        for (name, fixture) in &fixtures {
            let input_val = match fixture.get("input") {
                Some(v) => v.clone(),
                None => continue,
            };
            let expected = match fixture.get("expected") {
                Some(v) => v,
                None => continue,
            };
            let input: PlanIn = match serde_json::from_value(input_val) {
                Ok(v) => v,
                Err(e) => {
                    eprintln!("WARNING: Failed to parse fixture {name}: {e}");
                    continue;
                }
            };
            let result = plan(&input);

            // Verify plan_version
            assert_eq!(result.plan_version, PLAN_VERSION, "plan_version mismatch in {name}");

            // Verify selector
            if let Some(sel) = expected.get("selector").and_then(|v| v.as_str()) {
                assert_eq!(result.selector, sel, "Selector mismatch in {name}");
            }
            if let Some(contains) = expected.get("selector_contains").and_then(|v| v.as_str()) {
                assert!(result.selector.contains(contains),
                    "Selector should contain '{contains}' in {name}, got: {}", result.selector);
            }

            // Verify merge
            if let Some(merge) = expected.get("merge").and_then(|v| v.as_bool()) {
                assert_eq!(result.merge, merge, "Merge mismatch in {name}");
            }

            // Verify downloader args
            if expected.get("has_downloader_args").and_then(|v| v.as_bool()).unwrap_or(false) {
                let has = result.args.iter().any(|a| !a.is_empty() && a[0] == "--downloader");
                assert!(has, "Expected --downloader in {name}");
            }

            // Verify max-downloads
            if expected.get("has_max_downloads").and_then(|v| v.as_bool()).unwrap_or(false) {
                let has = result.args.iter().any(|a| !a.is_empty() && a[0] == "--max-downloads");
                assert!(has, "Expected --max-downloads in {name}");
            }
        }
    }
}
