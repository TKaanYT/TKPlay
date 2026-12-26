use crate::models::SearchResult;
use serde_json::{json, Value};
use std::sync::OnceLock;
use std::time::Duration;

const WEB_UA: &str = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

fn shared_client() -> &'static reqwest::Client {
    static CLIENT: OnceLock<reqwest::Client> = OnceLock::new();
    CLIENT.get_or_init(|| {
        reqwest::Client::builder()
            .tcp_nodelay(true)
            .pool_max_idle_per_host(8)
            .timeout(Duration::from_secs(8))
            .build()
            .expect("youtube_fast reqwest client")
    })
}

fn is_valid_video_id(id: &str) -> bool {
    id.len() == 11
        && id
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b == b'_' || b == b'-')
}

pub fn extract_youtube_video_id(url: &str) -> Option<String> {
    let trimmed = url.trim();
    let lower = trimmed.to_ascii_lowercase();
    if !(lower.contains("youtube.com") || lower.contains("youtu.be")) {
        return None;
    }

    // youtu.be/<id>
    if let Some(pos) = lower.find("youtu.be/") {
        let rest = &trimmed[pos + "youtu.be/".len()..];
        let cand = rest.split(['?', '&', '#', '/']).next().unwrap_or("");
        if is_valid_video_id(cand) {
            return Some(cand.to_string());
        }
    }

    // youtube.com/shorts/<id> or /embed/<id>
    for marker in ["/shorts/", "/embed/", "/live/"] {
        if let Some(pos) = lower.find(marker) {
            let rest = &trimmed[pos + marker.len()..];
            let cand = rest.split(['?', '&', '#', '/']).next().unwrap_or("");
            if is_valid_video_id(cand) {
                return Some(cand.to_string());
            }
        }
    }

    // ?v=<id> or &v=<id> (ignore pure playlist URLs without a video id)
    if let Some(q_idx) = trimmed.find('?') {
        let query = &trimmed[q_idx + 1..];
        for pair in query.split('&') {
            if let Some(val) = pair.strip_prefix("v=") {
                let cand = val.split('#').next().unwrap_or("");
                if is_valid_video_id(cand) {
                    return Some(cand.to_string());
                }
            }
        }
    }

    None
}

pub(crate) fn parse_duration_label(label: &str) -> Option<f64> {
    let parts: Vec<&str> = label.trim().split(':').collect();
    match parts.len() {
        2 => {
            let m: f64 = parts[0].parse().ok()?;
            let s: f64 = parts[1].parse().ok()?;
            Some(m * 60.0 + s)
        }
        3 => {
            let h: f64 = parts[0].parse().ok()?;
            let m: f64 = parts[1].parse().ok()?;
            let s: f64 = parts[2].parse().ok()?;
            Some(h * 3600.0 + m * 60.0 + s)
        }
        _ => None,
    }
}

fn collect_video_renderers(node: &Value, out: &mut Vec<SearchResult>, limit: usize) {
    if out.len() >= limit {
        return;
    }
    match node {
        Value::Object(map) => {
            if let Some(v) = map.get("videoRenderer").and_then(|x| x.as_object()) {
                if let Some(id) = v.get("videoId").and_then(|x| x.as_str()) {
                    if is_valid_video_id(id) && !out.iter().any(|r| r.id == id) {
                        let title = v
                            .get("title")
                            .and_then(|t| t.get("runs"))
                            .and_then(|r| r.as_array())
                            .map(|arr| {
                                arr.iter()
                                    .filter_map(|it| it.get("text").and_then(|s| s.as_str()))
                                    .collect::<Vec<_>>()
                                    .join("")
                            })
                            .filter(|s| !s.is_empty())
                            .unwrap_or_else(|| tx!("Untitled Video", "İsimsiz Video"));

                        let uploader = v
                            .get("ownerText")
                            .or_else(|| v.get("longBylineText"))
                            .and_then(|t| t.get("runs"))
                            .and_then(|r| r.as_array())
                            .and_then(|arr| arr.first())
                            .and_then(|it| it.get("text"))
                            .and_then(|s| s.as_str())
                            .unwrap_or("YouTube")
                            .to_string();

                        let duration = v
                            .get("lengthText")
                            .and_then(|l| l.get("simpleText"))
                            .and_then(|s| s.as_str())
                            .and_then(parse_duration_label);

                        out.push(SearchResult {
                            id: id.to_string(),
                            url: format!("https://www.youtube.com/watch?v={id}"),
                            title,
                            uploader,
                            duration,
                            thumbnail: Some(format!("https://i.ytimg.com/vi/{id}/hqdefault.jpg")),
                            view_count: None,
                        });
                    }
                }
                return;
            }
            for val in map.values() {
                if out.len() >= limit {
                    break;
                }
                collect_video_renderers(val, out, limit);
            }
        }
        Value::Array(arr) => {
            for val in arr {
                if out.len() >= limit {
                    break;
                }
                collect_video_renderers(val, out, limit);
            }
        }
        _ => {}
    }
}

/// Without a region, YouTube uses the country of the connection.
fn web_context(language: &str) -> Value {
    let mut client = json!({ "clientName": "WEB", "clientVersion": "2.20250101.00.00", "hl": language });
    if crate::i18n::is_turkish() {
        client["gl"] = "TR".into();
    }
    json!({ "client": client })
}

/// The raw innertube response of the search and watch pages (with English labels, for the copyright analysis).
pub async fn innertube_raw(endpoint: &str, mut params: Value) -> Option<Value> {
    params["context"] = web_context("en");
    let resp = shared_client()
        .post(format!(
            "https://www.youtube.com/youtubei/v1/{endpoint}?prettyPrint=false"
        ))
        .header("User-Agent", WEB_UA)
        .json(&params)
        .send()
        .await
        .ok()?
        .error_for_status()
        .ok()?;
    resp.json().await.ok()
}

pub async fn fast_search_youtube(query: &str, limit: u32) -> Option<Vec<SearchResult>> {
    let capped = limit.clamp(1, 24) as usize;
    let body = json!({
        "query": query,
        "context": web_context(crate::i18n::pick("en", "tr"))
    });

    let resp = shared_client()
        .post("https://www.youtube.com/youtubei/v1/search?prettyPrint=false")
        .header("User-Agent", WEB_UA)
        .json(&body)
        .send()
        .await
        .ok()?;
    if !resp.status().is_success() {
        return None;
    }
    let json: Value = resp.json().await.ok()?;
    let mut results = Vec::new();
    collect_video_renderers(&json, &mut results, capped);
    if results.is_empty() {
        None
    } else {
        Some(results)
    }
}

#[derive(Debug, Clone, Copy, PartialEq)]
pub enum SearchError {
    /// YouTube refuses more searches from this connection for a while.
    Limited,
    NoAnswer,
}

async fn post_search(host: &str, body: Value) -> Result<Value, SearchError> {
    let resp = shared_client()
        .post(format!("https://{host}/youtubei/v1/search?prettyPrint=false"))
        .header("User-Agent", WEB_UA)
        // A refusal can take longer than an answer.
        .timeout(Duration::from_secs(15))
        .json(&body)
        .send()
        .await
        .map_err(|_| SearchError::NoAnswer)?;
    match resp.status().as_u16() {
        403 | 429 => Err(SearchError::Limited),
        200 => resp.json().await.map_err(|_| SearchError::NoAnswer),
        _ => Err(SearchError::NoAnswer),
    }
}

/// Songs from YouTube Music: the original recordings, with their artists and exact lengths.
pub async fn search_songs(query: &str) -> Result<Vec<SearchResult>, SearchError> {
    let body = json!({
        "context": { "client": { "clientName": "WEB_REMIX", "clientVersion": "1.20250101.01.00", "hl": "en" } },
        "query": query,
        // The "Songs" filter of the search page.
        "params": "EgWKAQIIAWoKEAkQBRAKEAMQBA==",
    });
    let json = post_search("music.youtube.com", body).await?;
    let mut rows = Vec::new();
    crate::copyright::collect(&json, "musicResponsiveListItemRenderer", &mut rows);
    Ok(rows.into_iter().filter_map(music_row).collect())
}

pub async fn search_videos(query: &str) -> Result<Vec<SearchResult>, SearchError> {
    let json = post_search("www.youtube.com", json!({ "query": query, "context": web_context("en") })).await?;
    let mut found = Vec::new();
    collect_video_renderers(&json, &mut found, 15);
    Ok(found)
}

fn music_row(row: &Value) -> Option<SearchResult> {
    let id = row.pointer("/playlistItemData/videoId")?.as_str().filter(|id| is_valid_video_id(id))?;
    let column = |i: usize| -> Option<String> {
        let runs = row.pointer(&format!("/flexColumns/{i}/musicResponsiveListItemFlexColumnRenderer/text/runs"))?;
        Some(runs.as_array()?.iter().filter_map(|r| r["text"].as_str()).collect())
    };
    // "Artist & Artist • Album • 3:22"
    let details = column(1)?;
    let parts: Vec<&str> = details.split(" • ").collect();
    let cover = row
        .pointer("/thumbnail/musicThumbnailRenderer/thumbnail/thumbnails")
        .and_then(|t| t.as_array()?.last()?.get("url")?.as_str())
        .map(|u| match u.rfind("=w") {
            Some(size) => format!("{}=w544-h544-l90-rj", &u[..size]),
            None => u.to_string(),
        });
    Some(SearchResult {
        id: id.to_string(),
        url: format!("https://www.youtube.com/watch?v={id}"),
        title: column(0)?,
        uploader: parts.first()?.to_string(),
        duration: parts.last().and_then(|d| parse_duration_label(d)),
        thumbnail: cover,
        view_count: None,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn extracts_video_ids_from_all_youtube_url_forms() {
        assert_eq!(
            extract_youtube_video_id("https://www.youtube.com/watch?v=dQw4w9WgXcQ"),
            Some("dQw4w9WgXcQ".into())
        );
        assert_eq!(
            extract_youtube_video_id("https://music.youtube.com/watch?v=dQw4w9WgXcQ&list=RD123"),
            Some("dQw4w9WgXcQ".into())
        );
        assert_eq!(
            extract_youtube_video_id("https://youtu.be/dQw4w9WgXcQ?t=12"),
            Some("dQw4w9WgXcQ".into())
        );
        assert_eq!(
            extract_youtube_video_id("https://www.youtube.com/shorts/dQw4w9WgXcQ"),
            Some("dQw4w9WgXcQ".into())
        );
        assert_eq!(
            extract_youtube_video_id("https://www.youtube.com/playlist?list=PL123456"),
            None
        );
    }

    #[test]
    fn parses_duration_labels() {
        assert_eq!(parse_duration_label("3:34"), Some(214.0));
        assert_eq!(parse_duration_label("1:02:05"), Some(3725.0));
        assert_eq!(parse_duration_label("LIVE"), None);
    }
}
