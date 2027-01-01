//! Saves only the cover picture of a video: the largest one the site has, without downloading the video.
use crate::{browser::unique_download_path, downloader::sanitize_folder_name, engine, youtube_fast::extract_youtube_video_id};
use futures_util::StreamExt;
use std::path::{Path, PathBuf};
use std::sync::OnceLock;
use std::time::Duration;
use tauri::AppHandle;

#[derive(serde::Deserialize)]
pub struct CoverRequest {
    url: String,
    title: String,
    thumbnail: Option<String>,
}

#[derive(serde::Serialize)]
pub struct CoverResult {
    saved: Vec<String>,
    failed: usize,
    folder: String,
}

const MAX_BYTES: usize = 25 * 1024 * 1024;

fn client() -> &'static reqwest::Client {
    static CLIENT: OnceLock<reqwest::Client> = OnceLock::new();
    CLIENT.get_or_init(|| reqwest::Client::builder().timeout(Duration::from_secs(20)).build().expect("cover client"))
}

/// The addresses to try, the best first. Shorts have a full-height picture ("oardefault"); old videos only have the small ones.
fn addresses(url: &str, thumbnail: Option<&str>) -> Vec<String> {
    let mut list: Vec<String> = extract_youtube_video_id(url)
        .map(|id| ["oardefault", "maxresdefault", "sddefault", "hqdefault"].map(|n| format!("https://i.ytimg.com/vi/{id}/{n}.jpg")).into())
        .unwrap_or_default();
    list.extend(thumbnail.filter(|t| t.starts_with("http")).map(String::from));
    list
}

/// The file type from the picture itself; anything that isn't a picture is refused.
fn extension(b: &[u8]) -> Option<&'static str> {
    match b {
        [0xFF, 0xD8, 0xFF, ..] => Some("jpg"),
        [0x89, b'P', b'N', b'G', ..] => Some("png"),
        [b'G', b'I', b'F', b'8', ..] => Some("gif"),
        [b'R', b'I', b'F', b'F', _, _, _, _, b'W', b'E', b'B', b'P', ..] => Some("webp"),
        [_, _, _, _, b'f', b't', b'y', b'p', b'a', b'v', b'i', b'f', ..] => Some("avif"),
        _ => None,
    }
}

async fn fetch(address: &str) -> Option<(Vec<u8>, &'static str)> {
    let resp = client().get(address).header("Accept", "image/jpeg,image/png,image/webp,image/*;q=0.8").send().await.ok()?.error_for_status().ok()?;
    let mut bytes = Vec::new();
    let mut parts = resp.bytes_stream();
    while let Some(part) = parts.next().await {
        bytes.extend_from_slice(&part.ok()?);
        if bytes.len() > MAX_BYTES {
            return None;
        }
    }
    let ext = extension(&bytes)?;
    Some((bytes, ext))
}

async fn best(addresses: Vec<String>) -> Option<(Vec<u8>, &'static str)> {
    for a in addresses {
        if let Some(found) = fetch(&a).await {
            return Some(found);
        }
    }
    None
}

/// The same picture isn't written twice; another video with the same title gets a number.
fn write(dir: &Path, title: &str, ext: &str, bytes: &[u8]) -> std::io::Result<PathBuf> {
    let name: String = title.chars().take(120).map(|c| if c.is_control() || "<>:\"/\\|?*".contains(c) { '_' } else { c }).collect();
    let name = format!("{}.{ext}", if name.trim().is_empty() { "cover" } else { name.trim() });
    let same = dir.join(&name);
    if std::fs::read(&same).is_ok_and(|b| b == bytes) {
        return Ok(same);
    }
    let path = unique_download_path(dir, &name);
    std::fs::write(&path, bytes)?;
    Ok(path)
}

pub async fn save(app: &AppHandle, items: Vec<CoverRequest>, download_dir: &str, list_name: Option<&str>, cookies: &str) -> Result<CoverResult, String> {
    let mut dir = PathBuf::from(download_dir).join("Covers");
    if let Some(name) = list_name {
        dir.push(sanitize_folder_name(name));
    }
    std::fs::create_dir_all(&dir).map_err(|e| tx!("Couldn't create the folder: {e}", "Klasör oluşturulamadı: {e}"))?;
    let total = items.len();
    let mut found = futures_util::stream::iter(items)
        .map(|item| async move {
            let mut cover = best(addresses(&item.url, item.thumbnail.as_deref())).await;
            if cover.is_none() {
                // Some lists come without pictures; the video's own page has it.
                let info = engine::inspect_url(app, &item.url, false, cookies, None).await.ok();
                cover = best(info.and_then(|i| i.thumbnail).into_iter().collect()).await;
            }
            cover.map(|(bytes, ext)| (item.title, bytes, ext))
        })
        .buffered(5);
    let mut saved = Vec::new();
    while let Some(cover) = found.next().await {
        if let Some((title, bytes, ext)) = cover {
            let path = write(&dir, &title, ext, &bytes).map_err(|e| tx!("Couldn't save the cover: {e}", "Kapak kaydedilemedi: {e}"))?;
            saved.push(path.to_string_lossy().to_string());
        }
    }
    if saved.is_empty() {
        return Err(tx!("No cover picture was found. Check your internet connection and try again.", "Kapak fotoğrafı bulunamadı. İnternet bağlantını kontrol edip tekrar dene."));
    }
    Ok(CoverResult { failed: total - saved.len(), saved, folder: dir.to_string_lossy().to_string() })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn tries_the_largest_first() {
        let a = addresses("https://youtu.be/dQw4w9WgXcQ?t=3", Some("https://x/small.jpg"));
        assert_eq!(a.len(), 5);
        assert!(a[0].ends_with("/dQw4w9WgXcQ/oardefault.jpg") && a[1].ends_with("/maxresdefault.jpg") && a[4] == "https://x/small.jpg");
        assert_eq!(addresses("https://vimeo.com/1", Some("https://x/a.jpg")), ["https://x/a.jpg"]);
        assert!(addresses("https://vimeo.com/1", Some("file:///c:/secret")).is_empty());
    }

    #[test]
    fn writes_each_picture_once_and_refuses_pages() {
        assert_eq!(extension(b"<!DOCTYPE html>"), None);
        assert_eq!(extension(b"RIFF1234WEBPVP8 "), Some("webp"));
        let dir = std::env::temp_dir().join(format!("tkplay_covers_{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let (a, b) = ([0xFF, 0xD8, 0xFF, 1], [0xFF, 0xD8, 0xFF, 2]);
        let first = write(&dir, "A/B: \"Song\"?", "jpg", &a).unwrap();
        assert_eq!(first.file_name().unwrap(), "A_B_ _Song__.jpg");
        assert_eq!(write(&dir, "A/B: \"Song\"?", "jpg", &a).unwrap(), first);
        assert_ne!(write(&dir, "A/B: \"Song\"?", "jpg", &b).unwrap(), first);
        assert_eq!(std::fs::read_dir(&dir).unwrap().count(), 2);
        std::fs::remove_dir_all(&dir).unwrap();
    }

    /// Uses the internet: a normal video gives 1280 pixels, a first-year video still gives its small one.
    #[tokio::test]
    #[ignore]
    async fn live_covers() {
        for (url, at_least) in [("https://www.youtube.com/watch?v=dQw4w9WgXcQ", 50_000), ("https://www.youtube.com/watch?v=jNQXAC9IVRw", 10_000)] {
            let (bytes, ext) = best(addresses(url, None)).await.expect("a cover");
            println!("{url}: {} bytes {ext}", bytes.len());
            assert!(ext == "jpg" && bytes.len() > at_least);
        }
    }
}
