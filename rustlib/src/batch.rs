//! Local playlist parser. Parsing does not fetch URLs or touch the filesystem.
use serde::Serialize;
use std::collections::HashSet;
use url::Url;

#[derive(Debug, Serialize)]
pub struct BatchEntry {
    pub url: String,
    pub title: String,
    pub quality: Option<String>,
    pub group: Option<String>,
    pub duration: Option<f64>,
    pub source_kind: &'static str,
    pub line: u64,
}
#[derive(Debug, Serialize)]
pub struct SkippedItem { pub line: u64, pub reason: String }
#[derive(Debug, Serialize)]
pub struct BatchParseResult {
    pub format: &'static str,
    pub title: Option<String>,
    pub entries: Vec<BatchEntry>,
    pub duplicate_count: usize,
    pub skipped_items: Vec<SkippedItem>,
}

fn clean_title(s: &str) -> String {
    let value: String = s.chars().map(|c| if c.is_control() || "<>:\"/\\|?*".contains(c) { '_' } else { c }).collect();
    let trimmed = value.trim().trim_end_matches('.').trim();
    if trimmed == "." || trimmed == ".." { String::new() } else { trimmed.to_owned() }
}
fn quality(s: &str) -> Option<String> {
    let s = s.trim().to_lowercase();
    let normalized = match s.as_str() {
        "best" | "best video" | "mp4" | "best_mp4" => "best_mp4",
        "1080" | "1080p" | "full hd" => "1080p",
        "720" | "720p" | "hd" => "720p",
        "480" | "480p" => "480p",
        "mp3" | "audio_mp3" => "audio_mp3",
        "m4a" | "audio_m4a" => "audio_m4a",
        "flac" | "audio_flac" => "audio_flac",
        _ => return None,
    };
    Some(normalized.to_string())
}
fn parse_url(s: &str) -> Option<Url> {
    let u = Url::parse(s.trim()).ok()?;
    if !matches!(u.scheme(), "http" | "https") || u.host_str().is_none() || !u.username().is_empty() || u.password().is_some() { return None; }
    Some(u)
}
fn kind(u: &Url) -> &'static str {
    let path = u.path().to_ascii_lowercase();
    if [".m3u8", ".mpd", ".mp4", ".mp3", ".m4a", ".webm", ".opus", ".flac"].iter().any(|ext| path.ends_with(ext)) { "DIRECT_STREAM" } else { "SOCIAL_PAGE" }
}
fn skip(out: &mut BatchParseResult, line: u64, reason: &str) { out.skipped_items.push(SkippedItem { line, reason: reason.to_owned() }); }
fn add(out: &mut BatchParseResult, seen: &mut HashSet<String>, line: u64, url: &str, title: &str, group: Option<String>, q: Option<String>, duration: Option<f64>) {
    let url = url.trim();
    let Some(parsed) = parse_url(url) else { skip(out, line, "Expected a valid HTTP or HTTPS URL"); return; };
    if !seen.insert(url.to_owned()) { out.duplicate_count += 1; return; }
    out.entries.push(BatchEntry { url: url.to_owned(), title: clean_title(title), group: group.map(|s| clean_title(&s)).filter(|s| !s.is_empty()), quality: q, duration, source_kind: kind(&parsed), line });
}
fn extension(name: &str) -> &str { name.rsplit('.').next().unwrap_or("") }
fn detect(content: &str, name: &str) -> &'static str {
    match extension(name).to_ascii_lowercase().as_str() {
        "m3u" | "m3u8" => "M3U", "csv" => "CSV", "txt" => "TXT",
        _ => {
            let content = content.trim_start();
            if content.starts_with("#EXTM3U") { "M3U" }
            else if content.lines().take(3).any(|line| line.contains(',') && (line.to_ascii_lowercase().contains("url") || line.contains("http://") || line.contains("https://"))) { "CSV" }
            else if csv::ReaderBuilder::new().has_headers(false).from_reader(content.as_bytes())
                .records().next().and_then(Result::ok)
                .is_some_and(|row| column(&row, YOUTUBE_ID_HEADERS).is_some()) { "CSV" }
            else { "TXT" }
        }
    }
}
fn attr(info: &str, key: &str) -> Option<String> {
    let lower = info.to_ascii_lowercase();
    let needle = format!("{}=\"", key);
    let start = lower.find(&needle)? + needle.len();
    let end = info[start..].find('"')? + start;
    Some(info[start..end].to_owned())
}
fn parse_m3u(content: &str, out: &mut BatchParseResult, seen: &mut HashSet<String>) {
    // HLS manifests contain media segments, not a user playlist; never enqueue them as independent downloads.
    if content.lines().any(|l| l.trim_start().starts_with("#EXT-X-")) {
        skip(out, 1, "This is an HLS manifest, not a list of downloadable URLs"); return;
    }
    let (mut title, mut group, mut duration) = (String::new(), None, None);
    for (i, line) in content.lines().enumerate() {
        let line = line.trim(); let n = i as u64 + 1;
        if line.is_empty() { continue; }
        if let Some(s) = line.strip_prefix("#PLAYLIST:") { out.title = Some(clean_title(s)); }
        else if let Some(s) = line.strip_prefix("#EXTINF:") {
            let (metadata, name) = s.split_once(',').unwrap_or((s, ""));
            title = name.trim().to_owned();
            duration = metadata.split_whitespace().next().and_then(|s| s.parse::<f64>().ok()).filter(|d| d.is_finite() && *d >= 0.0);
            group = attr(metadata, "group-title");
        } else if let Some(s) = line.strip_prefix("#EXTGRP:") { group = Some(s.trim().to_owned()); }
        else if !line.starts_with('#') {
            add(out, seen, n, line, &title, group.take(), None, duration.take()); title.clear();
        }
    }
}
fn parse_txt(content: &str, out: &mut BatchParseResult, seen: &mut HashSet<String>) {
    for (i, line) in content.lines().enumerate() {
        let line = line.trim();
        if line.is_empty() || line.starts_with('#') || line.starts_with("//") { continue; }
        let (url, title) = line.split_once('|').unwrap_or((line, ""));
        add(out, seen, i as u64 + 1, url, title.trim(), None, None, None);
    }
}
const CSV_URL_HEADERS: &[&str] = &["url", "link", "href", "source", "uri"];
const YOUTUBE_ID_HEADERS: &[&str] = &[
    "youtube video id", "youtube_video_id", "youtube id", "youtube_id", "video id", "video_id",
];

fn youtube_url(id: &str) -> Option<String> {
    let id = id.trim();
    // IDs are identifiers, never URLs or arbitrary text to interpolate into a URL.
    (id.len() == 11 && id.bytes().all(|c| c.is_ascii_alphanumeric() || c == b'_' || c == b'-'))
        .then(|| format!("https://www.youtube.com/watch?v={id}"))
}
fn column(headers: &csv::StringRecord, names: &[&str]) -> Option<usize> {
    headers.iter().position(|field| names.iter().any(|name| field.trim().eq_ignore_ascii_case(name)))
}
fn parse_csv(content: &str, out: &mut BatchParseResult, seen: &mut HashSet<String>) {
    let mut reader = csv::ReaderBuilder::new().has_headers(false).flexible(true).from_reader(content.as_bytes());
    let mut records = reader.records();
    let Some(first) = records.next() else { return; };
    let first = match first { Ok(row) => row, Err(e) => { skip(out, e.position().map_or(1, |p| p.line()), "Malformed CSV record"); return; } };
    let header_url = column(&first, CSV_URL_HEADERS);
    let header_id = column(&first, YOUTUBE_ID_HEADERS);
    let has_header = header_url.is_some() || header_id.is_some();
    let url_col = header_url.or_else(|| if has_header { None } else { first.iter().position(|s| parse_url(s).is_some()) });
    if url_col.is_none() && header_id.is_none() {
        skip(out, 1, "No URL or YouTube Video ID column found in CSV"); return;
    }
    let title_col = has_header.then(|| column(&first, &["title", "name", "filename", "label"])).flatten();
    let quality_col = has_header.then(|| column(&first, &["quality", "format", "resolution", "type"])).flatten();
    let group_col = has_header.then(|| column(&first, &["folder", "group", "playlist", "category"])).flatten();
    let mut handle = |row: csv::StringRecord| {
        let line = row.position().map_or(1, |p| p.line());
        let get = |c: Option<usize>| c.and_then(|i| row.get(i)).unwrap_or("");
        let raw_url = get(url_col).trim();
        let generated;
        let url = if raw_url.is_empty() && header_id.is_some() {
            let Some(url) = youtube_url(get(header_id)) else {
                skip(out, line, "Expected an 11-character YouTube video ID"); return;
            };
            generated = url;
            generated.as_str()
        } else { raw_url };
        add(out, seen, line, url, get(title_col), group_col.map(|_| get(group_col).to_owned()), quality_col.and_then(|_| quality(get(quality_col))), None);
    };
    if !has_header { handle(first); }
    let mut error_line = None;
    for record in records {
        match record { Ok(row) => handle(row), Err(e) => { error_line = Some(e.position().map_or(1, |p| p.line())); break; } }
    }
    if let Some(line) = error_line { skip(out, line, "Malformed CSV record"); }
}
pub fn parse(content: &str, filename: &str) -> BatchParseResult {
    let content = content.strip_prefix('\u{feff}').unwrap_or(content);
    let format = detect(content, filename);
    let mut out = BatchParseResult { format, title: None, entries: Vec::new(), duplicate_count: 0, skipped_items: Vec::new() };
    let mut seen = HashSet::new();
    match format { "M3U" => parse_m3u(content, &mut out, &mut seen), "CSV" => parse_csv(content, &mut out, &mut seen), _ => parse_txt(content, &mut out, &mut seen) }
    out
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test] fn extended_m3u() { let p = parse("#EXTM3U\n#PLAYLIST:Music\n#EXTINF:12 group-title=\"Pop\",Song\nhttps://example.com/a.mp3\n", "a.m3u8"); assert_eq!(p.title.as_deref(),Some("Music")); assert_eq!(p.entries[0].title,"Song"); assert_eq!(p.entries[0].group.as_deref(),Some("Pop")); assert_eq!(p.entries[0].duration,Some(12.0)); }
    #[test] fn extgrp() { let p = parse("#EXTINF:-1,One\n#EXTGRP:Rock\nhttps://example.com/1\n", "a.m3u"); assert_eq!(p.entries[0].group.as_deref(), Some("Rock")); assert_eq!(p.entries[0].duration,None); }
    #[test] fn stream_vs_social() { let p = parse("https://example.com/index.m3u8?token=x\nhttps://youtube.com/watch?v=1", "a.txt"); assert_eq!(p.entries[0].source_kind,"DIRECT_STREAM"); assert_eq!(p.entries[1].source_kind,"SOCIAL_PAGE"); }
    #[test] fn csv_quoted() { let p = parse("URL,Title\r\nhttps://a.example,\"Hello, \"\"world\"\"\"\r\n", "a.csv"); assert_eq!(p.entries[0].title, "Hello, _world_"); }
    #[test] fn csv_multiline() { let p = parse("url,title\nhttps://a.example,\"first\nsecond\"\ninvalid,hi", "a.csv"); assert_eq!(p.entries[0].title,"first_second"); assert_eq!(p.skipped_items[0].line,4); }
    #[test] fn headerless() { let p = parse("one,https://a.example\ntwo,https://b.example", "a.csv"); assert_eq!(p.entries.len(),2); }
    #[test] fn csv_quality() { let p = parse("link,quality,folder\nhttps://a.example,MP3,Music", "a.csv"); assert_eq!(p.entries[0].quality.as_deref(),Some("audio_mp3")); assert_eq!(p.entries[0].group.as_deref(),Some("Music")); }
    #[test] fn text_titles_comments() { let p = parse("#hi\n//hello\nhttps://a.example | My Song", "a.txt"); assert_eq!(p.entries[0].title,"My Song"); assert_eq!(p.entries[0].line,3); }
    #[test] fn bom_sniff() { let p = parse("\u{feff}#EXTM3U\nhttps://a.example", "playlist"); assert_eq!(p.format,"M3U"); assert_eq!(p.entries.len(),1); }
    #[test] fn duplicate_count() { let p = parse("https://a.example\nhttps://a.example\nhttps://b.example", "a.txt"); assert_eq!(p.duplicate_count,1); assert_eq!(p.entries.len(),2); }
    #[test] fn invalid_line() { let p = parse("not a url\nhttps://a.example\nfile:///tmp/x", "a.txt"); assert_eq!(p.skipped_items.len(),2); assert_eq!(p.skipped_items[1].line,3); }
    #[test] fn hls_not_a_batch() { let p = parse("#EXTM3U\n#EXT-X-TARGETDURATION:10\nhttps://a.example/segment.mp4", "a.m3u8"); assert!(p.entries.is_empty()); assert_eq!(p.skipped_items.len(),1); }
}

#[cfg(test)]
mod security_regression_tests {
    use super::parse_url;

    #[test]
    fn url_update_preserves_http_and_unicode_hosts() {
        assert!(parse_url("https://example.org/video?id=1").is_some());
        let idn = parse_url("https://bücher.example/video").unwrap();
        assert_eq!(idn.host_str(), Some("xn--bcher-kva.example"));
    }

    #[test]
    fn embedded_credentials_and_non_web_schemes_stay_rejected() {
        for input in ["https://user:password@example.org/video", "https://user@example.org/",
                      "file:///etc/passwd", "javascript:alert(1)", "blob:https://example.org/id"] {
            assert!(parse_url(input).is_none(), "accepted {input}");
        }
    }

    #[test]
    fn malformed_batch_urls_do_not_become_hosts() {
        for input in ["https://", "not a url", "https://exa mple.org/", "https://[::invalid]/"] {
            assert!(parse_url(input).is_none(), "accepted {input}");
        }
    }
}

#[cfg(test)]
mod youtube_csv_tests {
    use super::parse;

    #[test]
    fn exported_music_csv_with_id_column() {
        // Synthetic fixture matching the user's schema; no uploaded playlist is committed.
        let p = parse("Title,Artist,Album,YouTube Video ID\r\n\"A song, live\",Artist,Album,abcdefgh_-1\r\nأغنية,فنان,,ABCDEFGH123\r\n", "songs.csv");
        assert_eq!(p.entries.len(), 2);
        assert_eq!(p.entries[0].url, "https://www.youtube.com/watch?v=abcdefgh_-1");
        assert_eq!(p.entries[0].title, "A song, live");
        assert_eq!(p.entries[1].title, "أغنية");
        assert!(p.skipped_items.is_empty());
    }

    #[test]
    fn rejects_invalid_ids_without_generating_download_urls() {
        let p = parse("YouTube Video ID,title\nshort,one\nabcdefghij!,two\nabcdefghijk?x=1,three\nhttps://example.org,four\n,empty", "songs.csv");
        assert!(p.entries.is_empty());
        assert_eq!(p.skipped_items.len(), 5);
        assert_eq!(p.skipped_items[0].line, 2);
    }

    #[test]
    fn explicit_urls_win_and_blank_urls_can_use_ids() {
        let p = parse("url,youtube_video_id,title\nhttps://example.org/a,abcdefghijk,URL\n,ABCDEFGHIJK,ID\nfile:///tmp/media,abcdefghijk,Unsafe URL", "a.csv");
        assert_eq!(p.entries.len(), 2);
        assert_eq!(p.entries[0].url, "https://example.org/a");
        assert_eq!(p.entries[1].url, "https://www.youtube.com/watch?v=ABCDEFGHIJK");
        assert_eq!(p.skipped_items.len(), 1);
    }

    #[test]
    fn duplicate_generated_and_explicit_links_are_removed() {
        let p = parse("link,video_id\n,abcdefghijk\n,abcdefghijk\nhttps://www.youtube.com/watch?v=abcdefghijk,", "a.csv");
        assert_eq!(p.entries.len(), 1);
        assert_eq!(p.duplicate_count, 2);
    }

    #[test]
    fn id_headers_are_case_insensitive_and_detected_without_extension() {
        let p = parse(" Title , YOUTUBE VIDEO ID \nSong,abcdefghijk", "document");
        assert_eq!(p.format, "CSV");
        assert_eq!(p.entries.len(), 1);
        assert_eq!(p.entries[0].title, "Song");
    }

    #[test]
    fn arbitrary_id_columns_are_not_assumed_to_be_youtube() {
        let p = parse("Title,Artist,id\nSong,Artist,abcdefghijk", "a.csv");
        assert!(p.entries.is_empty());
        assert_eq!(p.skipped_items.len(), 1);
    }
}
