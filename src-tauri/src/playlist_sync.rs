//! Compares a playlist with what is on disk, to download only the missing tracks.
//! A track counts as "already here" when:
//!   1. The library has a record of the same video and its file is still on disk,
//!   2. The playlist folder (or the main download folder) has a media file with the same title,
//!   3. It is in the download queue right now (waiting / downloading / paused).

use std::collections::HashSet;
use std::path::{Path, PathBuf};

use serde::{Deserialize, Serialize};

use crate::models::{DownloadTask, LibraryItem};

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SyncEntry {
    pub id: String,
    pub url: String,
    pub title: String,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct SyncStatus {
    /// The entry's key (id, otherwise url), the same as the selection key in the interface.
    pub key: String,
    /// "library" | "file" | "queued" | "missing"
    pub state: String,
    pub file_path: Option<String>,
}

const AUDIO_EXTS: &[&str] = &["mp3", "m4a", "opus", "ogg", "flac", "wav", "aac", "webm"];
const VIDEO_EXTS: &[&str] = &["mp4", "mkv", "webm", "mov", "avi"];

/// Drops everything except letters and digits and lowercases the rest, to compare titles without
/// being affected by the characters yt-dlp/Windows change in file names.
fn fold(s: &str) -> String {
    s.chars()
        .flat_map(|c| c.to_lowercase())
        .filter(|c| c.is_alphanumeric())
        .collect()
}

/// The yt-dlp template cuts the title at 140 characters (%(title).140s).
fn folded_title(title: &str) -> String {
    let cut: String = title.chars().take(140).collect();
    fold(&cut)
}

/// Takes the video id out of a link (YouTube watch?v=, youtu.be/, shorts/ ...).
fn video_id_from_url(url: &str) -> Option<String> {
    let u = url.trim();
    if let Some(pos) = u.find("v=") {
        let rest = &u[pos + 2..];
        let id: String = rest
            .chars()
            .take_while(|c| c.is_ascii_alphanumeric() || *c == '-' || *c == '_')
            .collect();
        if id.len() >= 6 {
            return Some(id);
        }
    }
    for marker in ["youtu.be/", "/shorts/", "/embed/", "/live/"] {
        if let Some(pos) = u.find(marker) {
            let rest = &u[pos + marker.len()..];
            let id: String = rest
                .chars()
                .take_while(|c| c.is_ascii_alphanumeric() || *c == '-' || *c == '_')
                .collect();
            if id.len() >= 6 {
                return Some(id);
            }
        }
    }
    None
}

fn normalize_url(url: &str) -> String {
    url.trim()
        .trim_end_matches('/')
        .replace("://www.", "://")
        .replace("://m.", "://")
        .replace("http://", "https://")
}

fn media_files_in(dir: &Path, exts: &[&str]) -> Vec<(String, PathBuf)> {
    let Ok(rd) = std::fs::read_dir(dir) else {
        return Vec::new();
    };
    rd.filter_map(|e| e.ok())
        .map(|e| e.path())
        .filter(|p| p.is_file())
        .filter(|p| {
            p.extension()
                .and_then(|x| x.to_str())
                .map(|x| exts.contains(&x.to_ascii_lowercase().as_str()))
                .unwrap_or(false)
        })
        .filter_map(|p| {
            let stem = p.file_stem()?.to_string_lossy().to_string();
            Some((fold(&stem), p))
        })
        .collect()
}

pub fn compare(
    entries: &[SyncEntry],
    mode: &str,
    folders: &[PathBuf],
    library: &[LibraryItem],
    tasks: &[DownloadTask],
) -> Vec<SyncStatus> {
    let want_media = if mode == "video" { "video" } else { "audio" };
    let exts = if mode == "video" { VIDEO_EXTS } else { AUDIO_EXTS };

    // Library: video id / link -> file path (only those still on disk).
    let mut lib_by_id: std::collections::HashMap<String, String> = Default::default();
    let mut lib_by_url: std::collections::HashMap<String, String> = Default::default();
    for item in library {
        // A clip is only a part of the song.
        if item.media_type != want_media || crate::models::is_clip_url(&item.source_url) || !Path::new(&item.file_path).is_file() {
            continue;
        }
        if let Some(id) = video_id_from_url(&item.source_url) {
            lib_by_id.insert(id, item.file_path.clone());
        }
        lib_by_url.insert(normalize_url(&item.source_url), item.file_path.clone());
    }

    let mut files: Vec<(String, PathBuf)> = Vec::new();
    for f in folders {
        files.extend(media_files_in(f, exts));
    }

    let active: HashSet<String> = tasks
        .iter()
        .filter(|t| matches!(t.status.as_str(), "queued" | "downloading" | "merging" | "paused"))
        .map(|t| normalize_url(&t.url))
        .collect();

    entries
        .iter()
        .map(|e| {
            let key = if e.id.is_empty() { e.url.clone() } else { e.id.clone() };
            let nurl = normalize_url(&e.url);
            let vid = video_id_from_url(&e.url).or_else(|| {
                (e.id.len() >= 6 && !e.id.contains('/')).then(|| e.id.clone())
            });

            if active.contains(&nurl) {
                return SyncStatus { key, state: "queued".into(), file_path: None };
            }
            let lib_hit = vid
                .as_ref()
                .and_then(|v| lib_by_id.get(v))
                .or_else(|| lib_by_url.get(&nurl));
            if let Some(p) = lib_hit {
                return SyncStatus { key, state: "library".into(), file_path: Some(p.clone()) };
            }
            let ft = folded_title(&e.title);
            if ft.chars().count() >= 3 {
                if let Some((_, p)) = files.iter().find(|(stem, _)| *stem == ft) {
                    return SyncStatus {
                        key,
                        state: "file".into(),
                        file_path: Some(p.to_string_lossy().to_string()),
                    };
                }
            }
            SyncStatus { key, state: "missing".into(), file_path: None }
        })
        .collect()
}
