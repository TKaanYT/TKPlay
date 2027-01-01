use crate::i18n::{pick, turkish_rank};
use crate::engine::{append_js_runtime_arg, ensure_yt_dlp, locate_ffmpeg, run_yt_dlp};
use crate::models::{LyricCue, TrackLyrics};
use regex::Regex;
use serde::Deserialize;
use std::path::{Path, PathBuf};
use std::sync::OnceLock;
use tauri::AppHandle;
use uuid::Uuid;

fn lrc_tag_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"\[(\d{1,2}):(\d{2})(?:[.:](\d{1,3}))?\]").unwrap())
}

fn clean_noise_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            r"(?i)(\s*\[[^\]]*\]|\s*\((?:official\s*(?:music\s*)?video|official\s*audio|lyric\s*video|lyrics?|hd|4k|hq|mv|audio|video|visualizer|live|remix|full\s*ver\.?)\))",
        )
        .unwrap()
    })
}

pub fn html_tag_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"<[^>]+>|\{\\[^}]+\}").unwrap())
}

pub(crate) fn decode_html_entities(s: &str) -> String {
    s.replace("&amp;", "&")
        .replace("&nbsp;", " ")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&apos;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
}

fn clean_subtitle_line(raw_line: &str) -> String {
    let no_tags = html_tag_regex().replace_all(raw_line.trim(), "");
    let decoded = decode_html_entities(&no_tags);
    decoded.split_whitespace().collect::<Vec<_>>().join(" ")
}

fn normalize_cmp_key(s: &str) -> String {
    let lowered = s.to_lowercase();
    let compacted: String = lowered.split_whitespace().collect::<Vec<_>>().join(" ");
    compacted
        .trim_matches(|c: char| c.is_whitespace() || matches!(c, ',' | '.' | '!' | '?' | ';' | ':' | '"' | '\''))
        .to_string()
}

/// Returns the non-overlapping suffix of `curr` if a trailing word sequence of `prev`
/// (at least 2 words and >= 10 chars) matches a leading word sequence of `curr`.
fn trim_word_overlap<'a>(prev: &str, curr: &'a str) -> &'a str {
    let prev_words: Vec<&str> = prev.split_whitespace().collect();
    let curr_words: Vec<&str> = curr.split_whitespace().collect();
    if prev_words.len() < 2 || curr_words.len() < 2 {
        return curr;
    }

    let max_k = prev_words.len().min(curr_words.len());
    for k in (2..=max_k).rev() {
        let p_slice = &prev_words[prev_words.len() - k..];
        let c_slice = &curr_words[..k];
        let joined_len: usize = c_slice.iter().map(|w| w.len()).sum::<usize>() + (k - 1);
        if joined_len < 10 {
            continue;
        }
        let matches = p_slice
            .iter()
            .zip(c_slice.iter())
            .all(|(a, b)| a.eq_ignore_ascii_case(b));
        if matches {
            // Find byte offset after the first `k` words in `curr`
            let mut idx = 0;
            let mut seen = 0;
            let bytes = curr.as_bytes();
            while idx < bytes.len() && seen < k {
                while idx < bytes.len() && bytes[idx].is_ascii_whitespace() {
                    idx += 1;
                }
                while idx < bytes.len() && !bytes[idx].is_ascii_whitespace() {
                    idx += 1;
                }
                seen += 1;
            }
            return curr[idx..].trim();
        }
    }
    curr
}

pub fn clean_song_query(title: &str, artist: &str) -> String {
    let mut cleaned = clean_noise_regex().replace_all(title, " ").to_string();
    cleaned = cleaned.replace('|', " ").replace('_', " ");
    let compact: String = cleaned.split_whitespace().collect::<Vec<_>>().join(" ");
    let artist_clean = artist.trim();
    let ignore_artist = artist_clean.is_empty()
        || artist_clean.eq_ignore_ascii_case("yerel klasör")
        || ["local folder", "local file", "local converter", "unknown", "unknown source", "unknown channel"]
            .contains(&artist_clean.to_lowercase().as_str())
        || artist_clean.eq_ignore_ascii_case("bilinmeyen")
        || artist_clean.eq_ignore_ascii_case("bilinmeyen kaynak")
        || artist_clean.eq_ignore_ascii_case("bilinmeyen kanal")
        || artist_clean.eq_ignore_ascii_case("yerel dönüştürücü")
        || compact.to_lowercase().contains(&artist_clean.to_lowercase())
        || compact.contains(" - ");

    if ignore_artist {
        compact
    } else {
        format!("{artist_clean} {compact}")
    }
}

pub fn parse_lrc(raw: &str) -> Vec<LyricCue> {
    let re = lrc_tag_regex();
    let mut cues: Vec<LyricCue> = Vec::new();
    for line in raw.lines() {
        let mut times: Vec<f64> = Vec::new();
        for cap in re.captures_iter(line) {
            let mins: f64 = cap.get(1).and_then(|m| m.as_str().parse().ok()).unwrap_or(0.0);
            let secs: f64 = cap.get(2).and_then(|m| m.as_str().parse().ok()).unwrap_or(0.0);
            let frac: f64 = match cap.get(3).map(|m| m.as_str()) {
                Some(s) if s.len() == 1 => s.parse::<f64>().unwrap_or(0.0) / 10.0,
                Some(s) if s.len() == 2 => s.parse::<f64>().unwrap_or(0.0) / 100.0,
                Some(s) => s.parse::<f64>().unwrap_or(0.0) / 1000.0,
                None => 0.0,
            };
            times.push(mins * 60.0 + secs + frac);
        }
        if times.is_empty() {
            continue;
        }
        let text = re.replace_all(line, "").trim().to_string();
        if text.is_empty() {
            continue;
        }
        for t in times {
            cues.push(LyricCue {
                start_sec: t,
                end_sec: None,
                text: text.clone(),
            });
        }
    }
    cues.sort_by(|a, b| a.start_sec.total_cmp(&b.start_sec));
    for i in 0..cues.len() {
        if i + 1 < cues.len() {
            cues[i].end_sec = Some(cues[i + 1].start_sec);
        }
    }
    cues
}

fn parse_timestamp_secs(ts: &str) -> Option<f64> {
    let clean = ts.trim().split_whitespace().next()?.replace(',', ".");
    let parts: Vec<&str> = clean.split(':').collect();
    match parts.len() {
        3 => {
            let h: f64 = parts[0].parse().ok()?;
            let m: f64 = parts[1].parse().ok()?;
            let s: f64 = parts[2].parse().ok()?;
            Some(h * 3600.0 + m * 60.0 + s)
        }
        2 => {
            let m: f64 = parts[0].parse().ok()?;
            let s: f64 = parts[1].parse().ok()?;
            Some(m * 60.0 + s)
        }
        _ => None,
    }
}

pub fn parse_srt_or_vtt(raw: &str) -> Vec<LyricCue> {
    let mut cues: Vec<LyricCue> = Vec::new();
    let lines: Vec<&str> = raw.lines().collect();
    let mut i = 0;

    let mut prev_raw_lines: Vec<String> = Vec::new();
    let mut prev_raw_joined = String::new();

    while i < lines.len() {
        let line = lines[i].trim();
        if let Some((start_s, end_s)) = line.split_once("-->") {
            let start = parse_timestamp_secs(start_s);
            let end = parse_timestamp_secs(end_s);
            i += 1;
            let mut raw_text_lines = Vec::new();
            while i < lines.len() && !lines[i].trim().is_empty() {
                let cleaned = clean_subtitle_line(lines[i]);
                if !cleaned.is_empty() {
                    raw_text_lines.push(cleaned);
                }
                i += 1;
            }

            if let Some(st) = start {
                if raw_text_lines.is_empty() {
                    continue;
                }
                let current_raw_joined = raw_text_lines.join(" ");
                let dur = end.map(|e| e - st).unwrap_or(1.0);

                // 1. Skip YouTube scroll-bridge flicker cues (<= 0.15s) whose lines already appeared
                let all_seen = raw_text_lines.iter().all(|l| {
                    let lk = normalize_cmp_key(l);
                    prev_raw_lines.iter().any(|pl| normalize_cmp_key(pl) == lk)
                        || (!prev_raw_joined.is_empty()
                            && normalize_cmp_key(&prev_raw_joined).contains(&lk))
                });
                if dur <= 0.15 && all_seen {
                    prev_raw_lines = raw_text_lines;
                    prev_raw_joined = current_raw_joined;
                    continue;
                }

                // 2. Strip repeated leading line(s) from YouTube rolling 2-line captions
                let mut trimmed_lines = raw_text_lines.clone();
                let mut dropped_by_line = false;
                while let Some(first) = trimmed_lines.first() {
                    let fk = normalize_cmp_key(first);
                    let prev_joined_key = normalize_cmp_key(&prev_raw_joined);
                    let matches_prev_line = prev_raw_lines
                        .iter()
                        .any(|pl| normalize_cmp_key(pl) == fk);
                    let is_prev_suffix = !fk.is_empty()
                        && !prev_joined_key.is_empty()
                        && prev_joined_key.ends_with(&fk);
                    if matches_prev_line || is_prev_suffix {
                        trimmed_lines.remove(0);
                        dropped_by_line = true;
                    } else {
                        break;
                    }
                }

                let mut text = trimmed_lines.join(" ").trim().to_string();

                // 3. Single-line suffix/prefix word overlap trim (skip if this cue is a progressive growth of the previous cue)
                let is_progressive_growth = cues
                    .last()
                    .map(|last| {
                        let lk = normalize_cmp_key(&last.text);
                        let tk = normalize_cmp_key(&text);
                        !lk.is_empty() && tk.starts_with(&lk) && (st - last.start_sec).abs() < 4.5
                    })
                    .unwrap_or(false);
                if !dropped_by_line
                    && !is_progressive_growth
                    && !text.is_empty()
                    && !prev_raw_joined.is_empty()
                {
                    text = trim_word_overlap(&prev_raw_joined, &text).to_string();
                }

                if text.is_empty() {
                    prev_raw_lines = raw_text_lines;
                    prev_raw_joined = current_raw_joined;
                    continue;
                }

                let text_key = normalize_cmp_key(&text);
                if text_key.is_empty() {
                    prev_raw_lines = raw_text_lines;
                    prev_raw_joined = current_raw_joined;
                    continue;
                }

                // 4. Merge progressive word-by-word growth or skip exact duplicates
                let mut merged = false;
                if let Some(last) = cues.last_mut() {
                    let last_key = normalize_cmp_key(&last.text);
                    if last_key == text_key && (st - last.start_sec).abs() < 3.0 {
                        if let Some(e) = end {
                            last.end_sec = Some(last.end_sec.map_or(e, |le| le.max(e)));
                        }
                        merged = true;
                    } else if !last_key.is_empty()
                        && text_key.starts_with(&last_key)
                        && (st - last.start_sec).abs() < 4.5
                    {
                        last.text = text.clone();
                        if let Some(e) = end {
                            last.end_sec = Some(last.end_sec.map_or(e, |le| le.max(e)));
                        }
                        merged = true;
                    }
                }

                if !merged {
                    cues.push(LyricCue {
                        start_sec: st,
                        end_sec: end,
                        text,
                    });
                }

                prev_raw_lines = raw_text_lines;
                prev_raw_joined = current_raw_joined;
            }
        } else {
            i += 1;
        }
    }

    normalize_cue_timings(&mut cues);
    cues
}

fn normalize_cue_timings(cues: &mut Vec<LyricCue>) {
    cues.sort_by(|a, b| a.start_sec.total_cmp(&b.start_sec));
    let len = cues.len();
    for i in 0..len {
        let start = cues[i].start_sec.max(0.0);
        cues[i].start_sec = start;
        let next_start = if i + 1 < len {
            Some(cues[i + 1].start_sec.max(start))
        } else {
            None
        };
        let mut end = match cues[i].end_sec {
            Some(e) if e > start => match next_start {
                Some(ns) => e.min(ns),
                None => e,
            },
            _ => match next_start {
                Some(ns) => ns.min(start + 5.5),
                None => start + 4.5,
            },
        };
        if end - start > 8.0 {
            end = start + 7.0;
        }
        cues[i].end_sec = Some(end);
    }
    cues.retain(|c| c.end_sec.map(|e| e > c.start_sec + 0.05).unwrap_or(false));
}

fn format_srt_timestamp(secs: f64) -> String {
    let total_ms = (secs.max(0.0) * 1000.0).round() as u64;
    let ms = total_ms % 1000;
    let total_s = total_ms / 1000;
    let s = total_s % 60;
    let m = (total_s / 60) % 60;
    let h = total_s / 3600;
    format!("{:02}:{:02}:{:02},{:03}", h, m, s, ms)
}

fn format_vtt_timestamp(secs: f64) -> String {
    let total_ms = (secs.max(0.0) * 1000.0).round() as u64;
    let ms = total_ms % 1000;
    let total_s = total_ms / 1000;
    let s = total_s % 60;
    let m = (total_s / 60) % 60;
    let h = total_s / 3600;
    format!("{:02}:{:02}:{:02}.{:03}", h, m, s, ms)
}

pub fn cues_to_srt(cues: &[LyricCue]) -> String {
    let mut out = String::new();
    for (idx, cue) in cues.iter().enumerate() {
        let start = cue.start_sec.max(0.0);
        let end = cue.end_sec.unwrap_or(start + 3.5).max(start + 0.2);
        out.push_str(&format!(
            "{}\n{} --> {}\n{}\n\n",
            idx + 1,
            format_srt_timestamp(start),
            format_srt_timestamp(end),
            cue.text
        ));
    }
    out
}

pub fn cues_to_vtt(cues: &[LyricCue]) -> String {
    let mut out = String::from("WEBVTT\n\n");
    for cue in cues {
        let start = cue.start_sec.max(0.0);
        let end = cue.end_sec.unwrap_or(start + 3.5).max(start + 0.2);
        out.push_str(&format!(
            "{} --> {}\n{}\n\n",
            format_vtt_timestamp(start),
            format_vtt_timestamp(end),
            cue.text
        ));
    }
    out
}

pub fn cues_to_plain_text(cues: &[LyricCue]) -> String {
    let mut out: Vec<&str> = Vec::new();
    for cue in cues {
        let t = cue.text.trim();
        if t.is_empty() {
            continue;
        }
        if out.last().copied() != Some(t) {
            out.push(t);
        }
    }
    out.join("\n")
}

pub fn sanitize_sidecar_subtitles_for_media(media_file_path: &str) {
    let media = Path::new(media_file_path);
    let Some(parent) = media.parent() else { return };
    let Some(stem) = media.file_stem().and_then(|s| s.to_str()) else { return };
    let prefix = format!("{stem}.");

    let Ok(rd) = std::fs::read_dir(parent) else { return };
    for entry in rd.flatten() {
        let p = entry.path();
        if !p.is_file() {
            continue;
        }
        let Some(fname) = p.file_name().and_then(|n| n.to_str()) else { continue };
        if !fname.starts_with(&prefix) {
            continue;
        }
        let lower = fname.to_ascii_lowercase();
        let is_srt = lower.ends_with(".srt");
        let is_vtt = lower.ends_with(".vtt");
        if !is_srt && !is_vtt {
            continue;
        }
        let Ok(raw) = std::fs::read_to_string(&p) else { continue };
        let cues = parse_srt_or_vtt(&raw);
        if cues.is_empty() {
            continue;
        }
        let cleaned = if is_vtt {
            cues_to_vtt(&cues)
        } else {
            cues_to_srt(&cues)
        };
        if cleaned != raw {
            let _ = std::fs::write(&p, cleaned.as_bytes());
        }
    }
}

pub fn cues_to_lrc(cues: &[LyricCue]) -> String {
    let mut out = String::new();
    for cue in cues {
        let total = cue.start_sec.max(0.0);
        let mins = (total / 60.0).floor() as u64;
        let secs = total - (mins as f64) * 60.0;
        out.push_str(&format!("[{:02}:{:05.2}] {}\n", mins, secs, cue.text));
    }
    out
}

pub fn find_local_sidecar_lyrics(file_path: &str) -> Option<TrackLyrics> {
    let media = Path::new(file_path);
    let parent = media.parent()?;
    let stem = media.file_stem()?.to_str()?;

    // Priority 1: exact <stem>.lrc / <stem>.srt / <stem>.vtt
    let mut candidates: Vec<(i32, PathBuf, String)> = Vec::new();
    for (prio, ext) in [(0, "lrc"), (1, "srt"), (2, "vtt")] {
        let p = parent.join(format!("{stem}.{ext}"));
        if p.is_file() {
            candidates.push((prio, p, "yerel".to_string()));
        }
    }

    // Priority 2: yt-dlp language sidecars like <stem>.tr.srt, <stem>.en.srt, <stem>.tr.vtt
    let tr = turkish_rank();
    if let Ok(rd) = std::fs::read_dir(parent) {
        let prefix = format!("{stem}.");
        for entry in rd.flatten() {
            let p = entry.path();
            if !p.is_file() {
                continue;
            }
            let Some(fname) = p.file_name().and_then(|n| n.to_str()) else {
                continue;
            };
            if !fname.starts_with(&prefix) {
                continue;
            }
            let lower = fname.to_ascii_lowercase();
            if !(lower.ends_with(".lrc") || lower.ends_with(".srt") || lower.ends_with(".vtt")) {
                continue;
            }
            if candidates.iter().any(|(_, existing, _)| existing == &p) {
                continue;
            }
            let lang = fname
                .strip_prefix(&prefix)
                .and_then(|rest| rest.split('.').next())
                .unwrap_or(pick("subtitles", "altyazı"))
                .to_string();
            let prio = match lang.as_str() {
                "tr" => 3 + tr,
                "en" => 4 - tr,
                "ja" => 5,
                _ => 6,
            };
            candidates.push((prio, p, lang));
        }
    }

    candidates.sort_by_key(|(prio, _, _)| *prio);

    for (_, path, lang) in candidates {
        let Ok(raw) = std::fs::read_to_string(&path) else {
            continue;
        };
        let ext = path
            .extension()
            .and_then(|e| e.to_str())
            .unwrap_or("")
            .to_ascii_lowercase();
        let cues = if ext == "lrc" {
            parse_lrc(&raw)
        } else {
            parse_srt_or_vtt(&raw)
        };
        if !cues.is_empty() {
            let raw_lrc = if ext == "lrc" { raw } else { cues_to_lrc(&cues) };
            return Some(TrackLyrics {
                source: "local".into(),
                synced: true,
                language: lang,
                raw_lrc,
                cues,
                saved_path: Some(path.to_string_lossy().to_string()),
            });
        }
        // Plain text fallback if .lrc had no timestamps
        let plain: Vec<LyricCue> = raw
            .lines()
            .map(str::trim)
            .filter(|l| !l.is_empty())
            .map(|l| LyricCue {
                start_sec: 0.0,
                end_sec: None,
                text: l.to_string(),
            })
            .collect();
        if !plain.is_empty() {
            return Some(TrackLyrics {
                source: "local".into(),
                synced: false,
                language: lang,
                raw_lrc: raw,
                cues: plain,
                saved_path: Some(path.to_string_lossy().to_string()),
            });
        }
    }

    None
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct LrcLibItem {
    duration: Option<f64>,
    synced_lyrics: Option<String>,
    plain_lyrics: Option<String>,
}

pub async fn fetch_from_lrclib(query: &str, duration: Option<f64>) -> Option<TrackLyrics> {
    let trimmed = query.trim();
    if trimmed.is_empty() {
        return None;
    }

    let client = reqwest::Client::builder()
        .user_agent("TKPlay/1.6.0 (https://tkplay.local)")
        .timeout(std::time::Duration::from_secs(8))
        .build()
        .ok()?;

    let resp = client
        .get("https://lrclib.net/api/search")
        .query(&[("q", trimmed)])
        .send()
        .await
        .ok()?;
    if !resp.status().is_success() {
        return None;
    }

    let items: Vec<LrcLibItem> = resp.json().await.ok()?;
    if items.is_empty() {
        return None;
    }

    // Score: strongly prefer synced lyrics + matching duration
    let best = items.into_iter().max_by(|a, b| {
        let score = |it: &LrcLibItem| -> f64 {
            let has_synced = it
                .synced_lyrics
                .as_deref()
                .map(|s| !s.trim().is_empty())
                .unwrap_or(false);
            let has_plain = it
                .plain_lyrics
                .as_deref()
                .map(|s| !s.trim().is_empty())
                .unwrap_or(false);
            let base = if has_synced {
                1000.0
            } else if has_plain {
                200.0
            } else {
                0.0
            };
            let dur_bonus = match (duration, it.duration) {
                (Some(d1), Some(d2)) => {
                    let diff = (d1 - d2).abs();
                    if diff <= 3.0 {
                        150.0
                    } else if diff <= 8.0 {
                        80.0
                    } else {
                        -diff.min(100.0)
                    }
                }
                _ => 0.0,
            };
            base + dur_bonus
        };
        score(a).total_cmp(&score(b))
    })?;

    if let Some(synced) = best.synced_lyrics.filter(|s| !s.trim().is_empty()) {
        let cues = parse_lrc(&synced);
        if !cues.is_empty() {
            return Some(TrackLyrics {
                source: "lrclib".into(),
                synced: true,
                language: tx!("Synced Lyrics", "Senkron Söz"),
                raw_lrc: synced,
                cues,
                saved_path: None,
            });
        }
    }

    if let Some(plain) = best.plain_lyrics.filter(|s| !s.trim().is_empty()) {
        let cues: Vec<LyricCue> = plain
            .lines()
            .map(str::trim)
            .filter(|l| !l.is_empty())
            .map(|l| LyricCue {
                start_sec: 0.0,
                end_sec: None,
                text: l.to_string(),
            })
            .collect();
        if !cues.is_empty() {
            return Some(TrackLyrics {
                source: "lrclib".into(),
                synced: false,
                language: tx!("Lyrics", "Şarkı Sözü"),
                raw_lrc: plain,
                cues,
                saved_path: None,
            });
        }
    }

    None
}

pub async fn fetch_from_youtube_subs(app: &AppHandle, url: &str) -> Option<TrackLyrics> {
    let trimmed = url.trim();
    if !(trimmed.starts_with("http://") || trimmed.starts_with("https://")) {
        return None;
    }
    let yt_dlp = ensure_yt_dlp(app).await?;
    let ffmpeg = locate_ffmpeg(app);

    let tmp_dir = std::env::temp_dir().join(format!("tkplay-live-sub-{}", Uuid::new_v4()));
    tokio::fs::create_dir_all(&tmp_dir).await.ok()?;

    let mut args: Vec<String> = vec![
        "--skip-download".into(),
        "--no-playlist".into(),
        "--no-warnings".into(),
        "--write-subs".into(),
        "--write-auto-subs".into(),
        "--sub-langs".into(),
        pick("en,tr,ja,en-orig,tr-orig", "tr,en,ja,tr-orig,en-orig").into(),
        "--convert-subs".into(),
        "srt".into(),
        "--socket-timeout".into(),
        "15".into(),
        "-P".into(),
        tmp_dir.to_string_lossy().to_string(),
        "-o".into(),
        "sub.%(ext)s".into(),
    ];
    append_js_runtime_arg(&mut args);
    if let Some(ff) = ffmpeg {
        if let Some(parent) = ff.parent() {
            args.push("--ffmpeg-location".into());
            args.push(parent.to_string_lossy().to_string());
        }
    }
    let _ = run_yt_dlp(&yt_dlp, args, trimmed).await;

    let tr = turkish_rank();
    let mut found: Vec<(i32, PathBuf, String)> = Vec::new();
    if let Ok(mut rd) = tokio::fs::read_dir(&tmp_dir).await {
        while let Ok(Some(entry)) = rd.next_entry().await {
            let p = entry.path();
            if !p.is_file() {
                continue;
            }
            let fname = p
                .file_name()
                .and_then(|n| n.to_str())
                .unwrap_or("")
                .to_ascii_lowercase();
            if !(fname.ends_with(".srt") || fname.ends_with(".vtt")) {
                continue;
            }
            let (prio, lang) = if fname.contains(".tr.") || fname.contains(".tr-") {
                (tr, "TR")
            } else if fname.contains(".en.") || fname.contains(".en-") {
                (1 - tr, "EN")
            } else if fname.contains(".ja.") {
                (2, "JA")
            } else {
                (3, "SUB")
            };
            found.push((prio, p, lang.to_string()));
        }
    }
    found.sort_by_key(|(prio, _, _)| *prio);

    let mut result: Option<TrackLyrics> = None;
    for (_, p, lang) in found {
        if let Ok(bytes) = tokio::fs::read(&p).await {
            let raw = String::from_utf8_lossy(&bytes).to_string();
            let cues = parse_srt_or_vtt(&raw);
            if !cues.is_empty() {
                let raw_lrc = cues_to_lrc(&cues);
                result = Some(TrackLyrics {
                    source: "youtube".into(),
                    synced: true,
                    language: format!("YouTube ({lang})"),
                    raw_lrc,
                    cues,
                    saved_path: None,
                });
                break;
            }
        }
    }

    let _ = tokio::fs::remove_dir_all(&tmp_dir).await;
    result
}

pub async fn save_sidecar_lrc(media_file_path: &str, raw_lrc: &str) -> Result<String, String> {
    let media = Path::new(media_file_path);
    let parent = media
        .parent()
        .ok_or_else(|| tx!("Invalid media file path.", "Geçersiz medya dosya yolu."))?;
    let stem = media
        .file_stem()
        .and_then(|s| s.to_str())
        .ok_or_else(|| tx!("Couldn't read the file name.", "Dosya adı okunamadı."))?;
    let lrc_path = parent.join(format!("{stem}.lrc"));
    tokio::fs::write(&lrc_path, raw_lrc.as_bytes())
        .await
        .map_err(|e| tx!("Couldn't save the lyrics (.lrc): {e}", "Altyazı (.lrc) kaydedilemedi: {e}"))?;
    Ok(lrc_path.to_string_lossy().to_string())
}

pub async fn fetch_track_lyrics(
    app: &AppHandle,
    file_path: Option<&str>,
    source_url: Option<&str>,
    title: &str,
    artist: &str,
    duration: Option<f64>,
    force_online: bool,
    custom_query: Option<&str>,
) -> Result<TrackLyrics, String> {
    // 1. Check local sidecar (.lrc / .srt / .vtt) first unless forcing fresh online lookup
    if !force_online {
        if let Some(fp) = file_path.filter(|s| !s.trim().is_empty()) {
            let fp_owned = fp.to_string();
            if let Ok(Some(local)) =
                tokio::task::spawn_blocking(move || find_local_sidecar_lyrics(&fp_owned)).await
            {
                return Ok(local);
            }
        }
    }

    // The times of the whole song's lyrics don't fit a clip.
    if custom_query.is_none() && source_url.is_some_and(crate::models::is_clip_url) {
        return Err(tx!("Lyrics aren't shown for clips, because their times belong to the whole song.", "Kliplerde söz gösterilmez, çünkü zamanlar şarkının tamamına göre."));
    }

    // 2. Try fast synced lyrics directly from the internet (LRCLIB)
    let query = custom_query
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(|s| s.to_string())
        .unwrap_or_else(|| clean_song_query(title, artist));

    if let Some(lrc) = fetch_from_lrclib(&query, duration).await {
        return Ok(lrc);
    }

    // 3. Fallback: try title-only on LRCLIB if artist+title had no hit
    let title_only = clean_song_query(title, "");
    if title_only != query && !title_only.is_empty() {
        if let Some(lrc) = fetch_from_lrclib(&title_only, duration).await {
            return Ok(lrc);
        }
    }

    // 4. Fallback: YouTube subtitles (for YouTube streams or downloaded YouTube tracks)
    if let Some(url) = source_url.filter(|s| !s.trim().is_empty()) {
        if let Some(yt) = fetch_from_youtube_subs(app, url).await {
            return Ok(yt);
        }
    }

    Err(tx!("No synced lyrics or subtitles were found for this track. Try different search words.", "Bu parça için senkronize şarkı sözü veya altyazı bulunamadı. Farklı bir arama kelimesiyle tekrar deneyebilirsin."))
}

/// Called after downloading a track when `download_subtitles` is enabled.
/// Sanitizes any yt-dlp `.srt`/`.vtt` sidecar subtitles on disk, and fetches clean
/// human-synced `.lrc` from LRCLIB for music tracks (or when no sidecar exists).
pub async fn ensure_downloaded_sidecar_lyrics(
    file_path: &str,
    title: &str,
    artist: &str,
    duration: Option<f64>,
    is_audio: bool,
) {
    let fp_sanitize = file_path.to_string();
    let _ = tokio::task::spawn_blocking(move || sanitize_sidecar_subtitles_for_media(&fp_sanitize)).await;

    let media = Path::new(file_path);
    let has_exact_lrc = media
        .parent()
        .and_then(|p| media.file_stem().and_then(|s| s.to_str()).map(|st| p.join(format!("{st}.lrc"))))
        .map(|p| p.is_file())
        .unwrap_or(false);

    if has_exact_lrc {
        return;
    }

    let fp_check = file_path.to_string();
    let has_any_sidecar = tokio::task::spawn_blocking(move || find_local_sidecar_lyrics(&fp_check).is_some())
        .await
        .unwrap_or(false);

    if !is_audio && has_any_sidecar {
        return;
    }

    let query = clean_song_query(title, artist);
    let mut found = fetch_from_lrclib(&query, duration).await;
    if found.is_none() {
        let title_only = clean_song_query(title, "");
        if title_only != query {
            found = fetch_from_lrclib(&title_only, duration).await;
        }
    }
    if let Some(lrc) = found {
        let _ = save_sidecar_lrc(file_path, &lrc.raw_lrc).await;
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn youtube_rolling_two_line_srt_is_deduplicated() {
        let raw = "\
1
00:00:01,000 --> 00:00:03,000
First line of the song

2
00:00:03,000 --> 00:00:03,020
First line of the song

3
00:00:03,020 --> 00:00:05,500
First line of the song
Second line comes next

4
00:00:05,500 --> 00:00:05,510
Second line comes next

5
00:00:05,510 --> 00:00:08,000
Second line comes next
Third line &amp; chorus
";
        let cues = parse_srt_or_vtt(raw);
        assert_eq!(cues.len(), 3, "cues: {:?}", cues);
        assert_eq!(cues[0].text, "First line of the song");
        assert_eq!(cues[1].text, "Second line comes next");
        assert_eq!(cues[2].text, "Third line & chorus");
        assert!(cues[0].end_sec.unwrap() <= cues[1].start_sec + 0.001);
        assert!(cues[1].end_sec.unwrap() <= cues[2].start_sec + 0.001);
    }

    #[test]
    fn progressive_vtt_growth_merges_cleanly() {
        let raw = "WEBVTT

00:00:10.000 --> 00:00:10.800
<c>Hello</c> world

00:00:10.800 --> 00:00:12.500
Hello world again tonight
";
        let cues = parse_srt_or_vtt(raw);
        assert_eq!(cues.len(), 1);
        assert_eq!(cues[0].text, "Hello world again tonight");
        assert!((cues[0].start_sec - 10.0).abs() < 0.01);
        assert!((cues[0].end_sec.unwrap() - 12.5).abs() < 0.01);
    }

    #[test]
    fn manual_two_line_srt_is_preserved_and_round_trips() {
        let raw = "\
1
00:00:01,000 --> 00:00:04,000
Line one
Line two

2
00:00:04,500 --> 00:00:07,000
Completely new line
";
        let cues = parse_srt_or_vtt(raw);
        assert_eq!(cues.len(), 2);
        assert_eq!(cues[0].text, "Line one Line two");
        assert_eq!(cues[1].text, "Completely new line");

        let srt = cues_to_srt(&cues);
        let round = parse_srt_or_vtt(&srt);
        assert_eq!(round.len(), 2);
        assert_eq!(round[0].text, cues[0].text);
    }
}
