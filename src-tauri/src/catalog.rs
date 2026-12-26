//! Spotify, Deezer, Apple Music and Tidal lock their audio, but anyone can see their song lists.
//! TKPlay reads the public list, then finds each song on YouTube.

use crate::copyright::{artist_parts, collect, fold, has_phrase, VARIANT_WORDS};
use crate::models::{MissingSong, PlaylistEntry, SearchResult};
use crate::youtube_fast::{parse_duration_label, search_songs, search_videos, SearchError};
use futures_util::StreamExt;
use regex::Regex;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::{Mutex, OnceLock};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};
use tauri::{AppHandle, Emitter, Url};

const UA: &str = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";
/// Spotify shows visitors only the first 100 songs of a playlist.
const SPOTIFY_LIMIT: usize = 100;
const MAX_SONGS: usize = 2000;
/// Longer lists are searched on YouTube up to here; the rest when they are downloaded or played.
const CHECK_FIRST: usize = 200;
const KEEP_SECS: u64 = 30 * 24 * 3600;

#[derive(Debug, Clone, Default, PartialEq)]
pub struct Song {
    pub title: String,
    pub artist: String,
    pub seconds: Option<f64>,
    /// The song's own page on the service.
    pub url: Option<String>,
}

impl Song {
    pub fn name(&self) -> String {
        if self.artist.is_empty() { self.title.clone() } else { format!("{} - {}", self.artist, self.title) }
    }
}

#[derive(Debug, Default)]
pub struct SongList {
    pub site: String,
    pub title: String,
    pub owner: String,
    pub cover: Option<String>,
    pub songs: Vec<Song>,
    /// The link is one song, not a list.
    pub single: bool,
    /// The service shows only the beginning of this list.
    pub cut: bool,
}

#[derive(Debug, PartialEq)]
enum Link {
    Spotify { kind: String, id: String },
    Deezer { kind: String, id: String },
    AppleSong { country: String, id: String },
    AppleList { url: String },
    TidalSong { id: String },
    TidalList { kind: String, id: String },
    /// A share link that forwards to the real page.
    Short(String),
    /// One of these services, but not a page with public songs (a podcast, "Liked Songs", the home page).
    Other,
}

fn parse_link(url: &str) -> Option<Link> {
    let parsed = Url::parse(url.trim()).ok()?;
    let host = parsed.host_str()?.trim_start_matches("www.").to_ascii_lowercase();
    let segs: Vec<&str> = parsed.path_segments()?.filter(|s| !s.is_empty()).collect();
    let find = |kinds: &[&str], valid: fn(char) -> bool| {
        segs.windows(2)
            .find(|w| kinds.contains(&w[0]) && w[1].chars().all(valid))
            .map(|w| (w[0].to_string(), w[1].to_string()))
    };
    let link = match host.as_str() {
        "open.spotify.com" | "play.spotify.com" => {
            find(&["track", "album", "playlist", "artist"], |c| c.is_ascii_alphanumeric())
                .map(|(kind, id)| Link::Spotify { kind, id })
        }
        "deezer.com" => find(&["track", "album", "playlist", "artist"], |c| c.is_ascii_digit())
            .map(|(kind, id)| Link::Deezer { kind, id }),
        "music.apple.com" | "geo.music.apple.com" => {
            let country = segs.first().filter(|s| s.len() == 2).unwrap_or(&"us").to_string();
            let digits = |s: &str| !s.is_empty() && s.chars().all(|c| c.is_ascii_digit());
            let in_album = parsed.query_pairs().find(|(k, v)| k == "i" && digits(v)).map(|(_, v)| v.to_string());
            let last = segs.last().copied().unwrap_or("");
            if let Some(id) = in_album.or_else(|| (segs.contains(&"song") && digits(last)).then(|| last.to_string())) {
                Some(Link::AppleSong { country, id })
            } else if segs.contains(&"album") || segs.contains(&"playlist") {
                Some(Link::AppleList { url: format!("https://music.apple.com{}", parsed.path()) })
            } else {
                None
            }
        }
        "tidal.com" | "listen.tidal.com" | "embed.tidal.com" => {
            find(&["track", "tracks", "album", "albums", "playlist", "playlists"], |c| {
                c.is_ascii_hexdigit() || c == '-'
            })
            .map(|(kind, id)| match kind.trim_end_matches('s') {
                "track" => Link::TidalSong { id },
                k => Link::TidalList { kind: format!("{k}s"), id },
            })
        }
        "spotify.link" | "spotify.app.link" | "link.deezer.com" | "deezer.page.link" => {
            Some(Link::Short(parsed.to_string()))
        }
        _ => return None,
    };
    Some(link.unwrap_or(Link::Other))
}

fn client() -> &'static reqwest::Client {
    static CLIENT: OnceLock<reqwest::Client> = OnceLock::new();
    CLIENT.get_or_init(|| {
        reqwest::Client::builder()
            .user_agent(UA)
            .timeout(Duration::from_secs(20))
            .build()
            .expect("catalog reqwest client")
    })
}

fn unreachable_site() -> String {
    tx!("The site didn't answer. Check your internet and try again.", "Site cevap vermedi. İnternetini kontrol edip tekrar dene.")
}

fn not_public() -> String {
    tx!(
        "This list or song couldn't be opened. It may be private: make it public on its site and copy the link again.",
        "Bu liste ya da şarkı açılamadı. Gizli olabilir: kendi sitesinde herkese açık yapıp bağlantıyı yeniden kopyala."
    )
}

async fn get_text(url: &str) -> Result<String, String> {
    let resp = client().get(url).send().await.map_err(|_| unreachable_site())?;
    if resp.status().is_client_error() {
        return Err(not_public());
    }
    resp.error_for_status().map_err(|_| unreachable_site())?.text().await.map_err(|_| unreachable_site())
}

async fn get_json(url: &str) -> Result<Value, String> {
    serde_json::from_str(&get_text(url).await?).map_err(|_| unreachable_site())
}

fn text(v: &Value) -> String {
    v.as_str().unwrap_or("").split_whitespace().collect::<Vec<_>>().join(" ")
}

/// Reads the song list behind a link. `None`: the link belongs to another kind of site.
pub async fn read(url: &str) -> Option<Result<SongList, String>> {
    let mut link = parse_link(url)?;
    if let Link::Short(short) = &link {
        link = match follow(short).await {
            Ok(l) => l,
            Err(e) => return Some(Err(e)),
        };
    }
    let list = match link {
        Link::Spotify { kind, id } => spotify(&kind, &id).await,
        Link::Deezer { kind, id } => deezer(&kind, &id).await,
        Link::AppleSong { country, id } => apple_song(&country, &id).await,
        Link::AppleList { url } => get_text(&url).await.and_then(|p| apple_list(&p).ok_or_else(not_public)),
        Link::TidalSong { id } => get_text(&format!("https://tidal.com/track/{id}"))
            .await
            .and_then(|p| json_ld(&p).ok_or_else(not_public))
            .map(|l| SongList { site: "Tidal".into(), ..l }),
        Link::TidalList { kind, id } => get_text(&format!("https://embed.tidal.com/{kind}/{id}"))
            .await
            .and_then(|p| tidal_list(&p).ok_or_else(not_public)),
        Link::Short(_) | Link::Other => Err(tx!(
            "TKPlay can read song, album, artist and public playlist links from this site. Open one of those and copy its link.",
            "TKPlay bu siteden şarkı, albüm, sanatçı ve herkese açık liste bağlantılarını okuyabilir. Bunlardan birini açıp bağlantısını kopyala."
        )),
    };
    Some(list.and_then(|mut l| {
        l.songs.retain(|s| !s.title.is_empty());
        l.songs.truncate(MAX_SONGS);
        if l.songs.is_empty() { Err(not_public()) } else { Ok(l) }
    }))
}

/// Unknown sites: many describe their songs for search engines (schema.org).
pub async fn read_page(url: &str) -> Option<SongList> {
    let mut list = json_ld(&get_text(url).await.ok()?)?;
    list.site = Url::parse(url).ok()?.host_str()?.trim_start_matches("www.").to_string();
    Some(list)
}

async fn follow(short: &str) -> Result<Link, String> {
    let resp = client().get(short).send().await.map_err(|_| unreachable_site())?;
    if let Some(l) = parse_link(resp.url().as_str()).filter(|l| !matches!(l, Link::Short(_) | Link::Other)) {
        return Ok(l);
    }
    let page = resp.text().await.unwrap_or_default();
    static RE: OnceLock<Regex> = OnceLock::new();
    let re = RE.get_or_init(|| {
        Regex::new(r#"https://(?:open\.spotify\.com|www\.deezer\.com)/[A-Za-z0-9/_-]+"#).unwrap()
    });
    re.find_iter(&page)
        .filter_map(|m| parse_link(m.as_str()))
        .find(|l| !matches!(l, Link::Other))
        .ok_or_else(not_public)
}

async fn spotify(kind: &str, id: &str) -> Result<SongList, String> {
    let page = get_text(&format!("https://open.spotify.com/embed/{kind}/{id}")).await?;
    spotify_page(&page).ok_or_else(not_public)
}

fn spotify_page(page: &str) -> Option<SongList> {
    let start = page.find(r#"<script id="__NEXT_DATA__""#)?;
    let body = &page[start + page[start..].find('>')? + 1..];
    let data: Value = serde_json::from_str(&body[..body.find("</script>")?]).ok()?;
    let e = data.pointer("/props/pageProps/state/data/entity")?;
    let page_of = |uri: &Value| {
        uri.as_str()?.strip_prefix("spotify:track:").map(|id| format!("https://open.spotify.com/track/{id}"))
    };
    let seconds = |v: &Value| v["duration"].as_f64().filter(|ms| *ms > 0.0).map(|ms| ms / 1000.0);
    let cover = ["/coverArt/sources", "/visualIdentity/image"]
        .iter()
        .filter_map(|p| e.pointer(p)?.as_array()?.iter().max_by_key(|s| s["maxHeight"].as_u64().or(s["height"].as_u64())))
        .find_map(|s| s["url"].as_str())
        .map(str::to_string);
    let mut list = SongList {
        site: "Spotify".into(),
        title: text(&e["name"]),
        owner: text(&e["subtitle"]),
        cover,
        ..Default::default()
    };
    if e["type"] == "track" {
        let artists: Vec<String> = e["artists"].as_array()?.iter().map(|a| text(&a["name"])).collect();
        list.owner = artists.join(", ");
        list.single = true;
        list.songs = vec![Song {
            title: list.title.clone(),
            artist: list.owner.clone(),
            seconds: seconds(e),
            url: page_of(&e["uri"]),
        }];
    } else {
        let rows = e["trackList"].as_array()?;
        list.cut = e["type"] == "playlist" && rows.len() >= SPOTIFY_LIMIT;
        list.songs = rows
            .iter()
            .filter(|t| t["entityType"] == "track")
            .map(|t| Song { title: text(&t["title"]), artist: text(&t["subtitle"]), seconds: seconds(t), url: page_of(&t["uri"]) })
            .collect();
    }
    Some(list)
}

async fn deezer(kind: &str, id: &str) -> Result<SongList, String> {
    let api = "https://api.deezer.com";
    let info = get_json(&format!("{api}/{kind}/{id}")).await?;
    if info.get("error").is_some() {
        return Err(not_public());
    }
    let song = |t: &Value| Song {
        title: text(&t["title"]),
        artist: text(&t["artist"]["name"]),
        seconds: t["duration"].as_f64().filter(|s| *s > 0.0),
        url: t["id"].as_u64().map(|id| format!("https://www.deezer.com/track/{id}")),
    };
    let mut list = SongList {
        site: "Deezer".into(),
        title: text(if info["title"].is_string() { &info["title"] } else { &info["name"] }),
        owner: [&info["creator"]["name"], &info["artist"]["name"]].into_iter().map(text).find(|s| !s.is_empty()).unwrap_or_default(),
        cover: [&info["picture_big"], &info["cover_big"], &info["album"]["cover_big"]]
            .into_iter()
            .find_map(|v| v.as_str())
            .map(str::to_string),
        ..Default::default()
    };
    if kind == "track" {
        list.single = true;
        list.songs = vec![song(&info)];
        return Ok(list);
    }
    let what = if kind == "artist" { "top" } else { "tracks" };
    let page = if kind == "artist" { 50 } else { 500 };
    loop {
        let part = get_json(&format!("{api}/{kind}/{id}/{what}?limit={page}&index={}", list.songs.len())).await?;
        let rows = part["data"].as_array().ok_or_else(not_public)?;
        list.songs.extend(rows.iter().map(song));
        if kind == "artist" || rows.is_empty() || part["next"].is_null() || list.songs.len() >= MAX_SONGS {
            return Ok(list);
        }
    }
}

async fn apple_song(country: &str, id: &str) -> Result<SongList, String> {
    let found = get_json(&format!("https://itunes.apple.com/lookup?id={id}&entity=song&country={country}")).await?;
    let t = found["results"]
        .as_array()
        .and_then(|r| r.iter().find(|t| t["wrapperType"] == "track"))
        .ok_or_else(not_public)?;
    let song = Song {
        title: text(&t["trackName"]),
        artist: text(&t["artistName"]),
        seconds: t["trackTimeMillis"].as_f64().map(|ms| ms / 1000.0),
        url: Some(format!("https://music.apple.com/{country}/song/{id}")),
    };
    Ok(SongList {
        site: "Apple Music".into(),
        title: song.title.clone(),
        owner: song.artist.clone(),
        cover: t["artworkUrl100"].as_str().map(|u| u.replace("100x100", "600x600")),
        songs: vec![song],
        single: true,
        cut: false,
    })
}

fn apple_list(page: &str) -> Option<SongList> {
    let start = page.find(r#"id="serialized-server-data""#)?;
    let body = &page[start + page[start..].find('>')? + 1..];
    let data: Value = serde_json::from_str(&body[..body.find("</script>")?]).ok()?;
    let mut sections = Vec::new();
    collect(&data, "sections", &mut sections);
    let songs: Vec<Song> = sections
        .iter()
        .filter_map(|v| v.as_array())
        .flatten()
        .filter(|s| s["itemKind"] == "trackLockup")
        .filter_map(|s| s["items"].as_array())
        .flatten()
        .map(|t| Song {
            title: text(&t["title"]),
            artist: text(&t["artistName"]),
            seconds: t["duration"].as_f64().map(|ms| ms / 1000.0),
            url: t["contentDescriptor"]["url"].as_str().map(str::to_string),
        })
        .collect();
    // The page's description for search engines knows the list's name and full length.
    let about = json_ld_nodes(page).into_iter().find(|n| is_list(n)).unwrap_or_default();
    let total = about["numTracks"].as_u64().unwrap_or(0) as usize;
    static COVER: OnceLock<Regex> = OnceLock::new();
    let cover = COVER
        .get_or_init(|| Regex::new(r#"property="og:image" content="([^"]+)""#).unwrap())
        .captures(page)
        .map(|c| c[1].to_string());
    Some(SongList {
        site: "Apple Music".into(),
        title: text(&about["name"]),
        owner: ld_artist(&about),
        cover,
        cut: total > songs.len(),
        songs,
        single: false,
    })
}

fn tidal_list(page: &str) -> Option<SongList> {
    static ROW: OnceLock<[Regex; 5]> = OnceLock::new();
    let [row, title, artist, time, tag] = ROW.get_or_init(|| {
        [
            r#"(?s)<list-item[^>]*product-id="(\d+)"[^>]*product-type="track"[^>]*>(.*?)</list-item>"#,
            r#"(?s)<span slot="title">(.*?)</span>"#,
            r#"(?s)<span slot="artist">(.*?)</span>"#,
            r#"<time slot="duration">([\d:]+)</time>"#,
            r"<[^>]*>",
        ]
        .map(|p| Regex::new(p).unwrap())
    });
    let plain = |re: &Regex, s: &str| {
        // Several artists stand next to each other, each in its own link.
        re.captures(s)
            .map(|c| c[1].replace("</a><a", "</a>, <a"))
            .map(|c| crate::lyrics::decode_html_entities(&tag.replace_all(&c, "")).split_whitespace().collect::<Vec<_>>().join(" "))
            .unwrap_or_default()
    };
    let songs = row
        .captures_iter(page)
        .map(|c| Song {
            title: plain(title, &c[2]),
            artist: plain(artist, &c[2]),
            seconds: time.captures(&c[2]).and_then(|t| parse_duration_label(&t[1])),
            url: Some(format!("https://tidal.com/track/{}", &c[1])),
        })
        .collect();
    static NAME: OnceLock<Regex> = OnceLock::new();
    let name = NAME.get_or_init(|| Regex::new(r#"(?s)<(?:h1|h2)[^>]*>(.*?)</(?:h1|h2)>"#).unwrap());
    Some(SongList { site: "Tidal".into(), title: plain(name, page), songs, ..Default::default() })
}

fn json_ld_nodes(page: &str) -> Vec<Value> {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r#"(?s)<script[^>]*application/ld\+json[^>]*>(.*?)</script>"#).unwrap())
        .captures_iter(page)
        .filter_map(|c| serde_json::from_str::<Value>(&c[1]).ok())
        .flat_map(|v| match v {
            Value::Array(a) => a,
            v if v["@graph"].is_array() => v["@graph"].as_array().cloned().unwrap_or_default(),
            v => vec![v],
        })
        .collect()
}

fn is_list(node: &Value) -> bool {
    matches!(node["@type"].as_str(), Some("MusicPlaylist" | "MusicAlbum"))
}

fn ld_artist(node: &Value) -> String {
    let names = |v: &Value| match v {
        Value::Array(a) => a.iter().map(|x| text(&x["name"])).filter(|n| !n.is_empty()).collect::<Vec<_>>().join(", "),
        v => text(&v["name"]),
    };
    [&node["byArtist"], &node["author"], &node["creator"]].into_iter().map(names).find(|n| !n.is_empty()).unwrap_or_default()
}

/// "PT3M28S" -> 208
fn iso_seconds(v: &Value) -> Option<f64> {
    static RE: OnceLock<Regex> = OnceLock::new();
    let c = RE
        .get_or_init(|| Regex::new(r"^PT(?:(\d+)H)?(?:(\d+)M)?(?:(\d+)(?:\.\d+)?S)?$").unwrap())
        .captures(v.as_str()?)?;
    let n = |i: usize| c.get(i).and_then(|m| m.as_str().parse::<f64>().ok()).unwrap_or(0.0);
    Some(n(1) * 3600.0 + n(2) * 60.0 + n(3)).filter(|s| *s > 0.0)
}

fn json_ld(page: &str) -> Option<SongList> {
    let nodes = json_ld_nodes(page);
    let song = |t: &Value, owner: &str| {
        let own = ld_artist(t);
        Song {
            title: text(&t["name"]),
            artist: if own.is_empty() { owner.to_string() } else { own },
            seconds: iso_seconds(&t["duration"]),
            url: None,
        }
    };
    let image = |n: &Value| n["image"].as_str().or(n["image"][0].as_str()).or(n["image"]["url"].as_str()).map(str::to_string);
    let base = |n: &Value| SongList { title: text(&n["name"]), owner: ld_artist(n), cover: image(n), ..Default::default() };
    for n in nodes.iter().filter(|n| is_list(n)) {
        let rows = [&n["track"], &n["tracks"], &n["track"]["itemListElement"]].into_iter().find_map(|t| t.as_array());
        // Only an album's artist also belongs to its songs; a playlist's author is just whoever made it.
        let owner = if n["@type"] == "MusicAlbum" { ld_artist(n) } else { String::new() };
        let songs: Vec<Song> = rows
            .into_iter()
            .flatten()
            .map(|t| song(if t["item"].is_object() { &t["item"] } else { t }, &owner))
            .filter(|s| !s.title.is_empty() && !s.artist.is_empty())
            .collect();
        if !songs.is_empty() {
            return Some(SongList { songs, ..base(n) });
        }
    }
    let n = nodes.iter().find(|n| n["@type"] == "MusicRecording")?;
    let s = song(n, "");
    (!s.title.is_empty() && !s.artist.is_empty()).then(|| SongList { songs: vec![s], single: true, ..base(n) })
}

/// "Bohemian Rhapsody - Remastered 2011 (Live)" -> "bohemian rhapsody"
fn base_title(title: &str) -> String {
    let cut = title.split(['(', '[']).next().unwrap_or("").split(" - ").next().unwrap_or("");
    let base = fold(cut);
    if base.is_empty() { fold(title) } else { base }
}

/// How well a video fits; `None`: it is another song or another version of it.
fn fit(song: &Song, c: &SearchResult) -> Option<i32> {
    let (want, have) = (fold(&song.title), fold(&c.title));
    let (base, have_base) = (base_title(&song.title), base_title(&c.title));
    let title = if base == have_base {
        30
    } else if has_phrase(&have, &base) || has_phrase(&want, &have_base) {
        15
    } else {
        return None;
    };
    if VARIANT_WORDS.iter().any(|w| has_phrase(&want, w) != has_phrase(&have, w)) {
        return None;
    }
    let by = format!("{} {}", fold(&c.uploader), have);
    let artists = artist_parts(&song.artist);
    if !artists.is_empty() && !artists.iter().any(|a| has_phrase(&by, a)) {
        return None;
    }
    let length = match (song.seconds, c.duration) {
        (Some(a), Some(b)) => match (a - b).abs() {
            d if d <= 3.0 => 30,
            d if d <= 10.0 => 20,
            d if d <= 30.0 => 5,
            _ => return None,
        },
        _ => 0,
    };
    Some(title + length)
}

/// The first of the best-fitting videos (the search already puts the most relevant one first).
fn best(song: &Song, found: Vec<SearchResult>) -> Option<SearchResult> {
    let mut top: Option<(i32, SearchResult)> = None;
    for c in found {
        if let Some(s) = fit(song, &c) {
            if top.as_ref().is_none_or(|(t, _)| s > *t) {
                top = Some((s, c));
            }
        }
    }
    top.map(|(_, c)| c)
}

/// Many quick searches make YouTube refuse this connection for a while, so they wait for their turn.
async fn turn() {
    static GATE: tokio::sync::Mutex<()> = tokio::sync::Mutex::const_new(());
    let _gate = GATE.lock().await;
    tokio::time::sleep(Duration::from_millis(300)).await;
}

/// While YouTube refuses, nothing is asked for this long.
pub const LIMIT_PAUSE: Duration = Duration::from_secs(120);
static LIMITED_AT: Mutex<Option<Instant>> = Mutex::new(None);

pub fn limited() -> bool {
    LIMITED_AT.lock().unwrap().is_some_and(|t| t.elapsed() < LIMIT_PAUSE)
}

#[derive(Clone, Serialize, Deserialize)]
struct Hit {
    /// Unix seconds.
    at: u64,
    video: SearchResult,
}

/// Songs found before: opening a saved list again doesn't search it again.
fn known() -> &'static Mutex<HashMap<String, Hit>> {
    static KNOWN: OnceLock<Mutex<HashMap<String, Hit>>> = OnceLock::new();
    KNOWN.get_or_init(Default::default)
}

static KNOWN_FILE: OnceLock<PathBuf> = OnceLock::new();

fn now() -> u64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map_or(0, |d| d.as_secs())
}

pub fn init(file: PathBuf) {
    if let Some(mut hits) = std::fs::read(&file).ok().and_then(|b| serde_json::from_slice::<HashMap<String, Hit>>(&b).ok()) {
        hits.retain(|_, h| h.at + KEEP_SECS > now());
        *known().lock().unwrap() = hits;
    }
    let _ = KNOWN_FILE.set(file);
}

fn remember() {
    if let (Some(file), Ok(bytes)) = (KNOWN_FILE.get(), serde_json::to_vec(&*known().lock().unwrap())) {
        let _ = std::fs::write(file, bytes);
    }
}

/// `Err`: nothing is known about the song, it may well be on YouTube.
pub async fn find_on_youtube(song: &Song) -> Result<Option<SearchResult>, SearchError> {
    let key = format!("{}|{:.0}", song.name(), song.seconds.unwrap_or(0.0));
    if let Some(hit) = known().lock().unwrap().get(&key) {
        return Ok(Some(hit.video.clone()));
    }
    if limited() {
        return Err(SearchError::Limited);
    }
    let hit = search(song).await;
    match &hit {
        Ok(Some(h)) => {
            known().lock().unwrap().insert(key, Hit { at: now(), video: h.clone() });
        }
        Err(SearchError::Limited) => *LIMITED_AT.lock().unwrap() = Some(Instant::now()),
        _ => {}
    }
    hit
}

async fn search(song: &Song) -> Result<Option<SearchResult>, SearchError> {
    let query = format!("{} {}", song.artist, song.title);
    turn().await;
    // YouTube Music has the original recordings; normal videos are the second choice.
    let mut hit = match search_songs(&query).await {
        Err(SearchError::NoAnswer) => {
            tokio::time::sleep(Duration::from_secs(2)).await;
            search_songs(&query).await
        }
        other => other,
    }
    .map(|found| best(song, found))?;
    if hit.is_none() {
        turn().await;
        hit = best(song, search_videos(&query).await?);
    }
    Ok(hit)
}

fn not_found(song: &Song) -> String {
    let name = song.name();
    tx!(
        "\"{name}\" wasn't found on YouTube, so it couldn't be downloaded. Copy its name and search for it yourself.",
        "\"{name}\" YouTube'da bulunamadığı için indirilemedi. Şarkının adını kopyalayıp kendin arayabilirsin."
    )
}

fn no_answer(e: SearchError) -> String {
    match e {
        SearchError::Limited => tx!(
            "YouTube is limiting searches from your connection for now. Wait a while and try again.",
            "YouTube bağlantından gelen aramaları şimdilik sınırlıyor. Bir süre bekleyip tekrar dene."
        ),
        SearchError::NoAnswer => tx!("YouTube didn't answer. Check your internet and try again.", "YouTube cevap vermedi. İnternetini kontrol edip tekrar dene."),
    }
}

pub async fn youtube_match(song: &Song) -> Result<SearchResult, String> {
    let found = find_on_youtube(song).await.map_err(no_answer)?.ok_or_else(|| not_found(song));
    remember();
    found
}

/// The YouTube version of a song link. `None`: the link can be opened as it is.
pub async fn youtube_link(url: &str) -> Option<Result<String, String>> {
    let list = match read(url).await? {
        Ok(l) => l,
        Err(e) => return Some(Err(e)),
    };
    if !list.single {
        return Some(Err(tx!(
            "This link is a list. Paste it into the Downloader to choose its songs.",
            "Bu bağlantı bir liste. Şarkılarını seçmek için İndirici'ye yapıştır."
        )));
    }
    Some(youtube_match(list.songs.first()?).await.map(|v| v.url))
}

#[derive(Default)]
pub struct Matched {
    pub entries: Vec<PlaylistEntry>,
    pub missing: Vec<MissingSong>,
    /// This many entries still have their own page as the link; they are searched when they are downloaded or played.
    pub unchecked: usize,
}

/// Finds the songs of a list on YouTube, in the list's order.
pub async fn match_all(app: Option<&AppHandle>, songs: Vec<Song>) -> Result<Matched, String> {
    let total = songs.len().min(CHECK_FIRST);
    let refused = OnceLock::new();
    let refused = &refused;
    let mut jobs = futures_util::stream::iter(songs.into_iter().enumerate())
        .map(|(i, song)| async move {
            let found = match refused.get() {
                None if i < CHECK_FIRST => Some(find_on_youtube(&song).await),
                _ => None,
            };
            if let Some(Err(e)) = found {
                let _ = refused.set(e);
            }
            (i, song, found)
        })
        .buffered(4);
    let mut out = Matched::default();
    while let Some((i, song, found)) = jobs.next().await {
        if let Some(app) = app.filter(|_| i < total) {
            let _ = app.emit("song-match-progress", json!({ "done": i + 1, "total": total }));
        }
        let (id, url, duration, thumbnail) = match (found, song.url) {
            (Some(Ok(Some(v))), _) => (v.id, v.url, v.duration.or(song.seconds), v.thumbnail),
            (Some(Ok(None)), url) => {
                out.missing.push(MissingSong { title: song.title, artist: song.artist, url });
                continue;
            }
            (_, Some(url)) => {
                out.unchecked += 1;
                (url.clone(), url, song.seconds, None)
            }
            (_, None) => return Err(no_answer(refused.get().copied().unwrap_or(SearchError::NoAnswer))),
        };
        // Some lists have the same song twice.
        if !out.entries.iter().any(|e| e.id == id) {
            out.entries.push(PlaylistEntry { id, url, title: song.title, uploader: song.artist, duration, thumbnail });
        }
    }
    remember();
    match refused.get() {
        Some(SearchError::NoAnswer) if out.entries.len() == out.unchecked => Err(no_answer(SearchError::NoAnswer)),
        _ => Ok(out),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn song(title: &str, artist: &str, seconds: f64) -> Song {
        Song { title: title.into(), artist: artist.into(), seconds: Some(seconds), url: None }
    }

    fn video(title: &str, artist: &str, seconds: f64) -> SearchResult {
        SearchResult { id: title.into(), url: String::new(), title: title.into(), uploader: artist.into(), duration: Some(seconds), thumbnail: None, view_count: None }
    }

    #[test]
    fn reads_the_links_people_paste() {
        let spotify = |kind: &str, id: &str| Some(Link::Spotify { kind: kind.into(), id: id.into() });
        assert_eq!(parse_link("https://open.spotify.com/intl-tr/track/0VjIjW4GlUZAMYd2vXMi3b?si=abc"), spotify("track", "0VjIjW4GlUZAMYd2vXMi3b"));
        assert_eq!(parse_link("https://open.spotify.com/user/someone/playlist/37i9dQZF1DXcBWIGoYBM5M"), spotify("playlist", "37i9dQZF1DXcBWIGoYBM5M"));
        assert_eq!(parse_link("https://open.spotify.com/collection/tracks"), Some(Link::Other));
        assert_eq!(parse_link("https://www.deezer.com/tr/playlist/3155776842"), Some(Link::Deezer { kind: "playlist".into(), id: "3155776842".into() }));
        assert_eq!(parse_link("https://music.apple.com/tr/album/after-hours/1499378108?i=1499378612"), Some(Link::AppleSong { country: "tr".into(), id: "1499378612".into() }));
        assert_eq!(parse_link("https://music.apple.com/us/playlist/todays-hits/pl.f4d1?l=en"), Some(Link::AppleList { url: "https://music.apple.com/us/playlist/todays-hits/pl.f4d1".into() }));
        assert_eq!(parse_link("https://tidal.com/browse/track/134858527"), Some(Link::TidalSong { id: "134858527".into() }));
        assert_eq!(parse_link("https://listen.tidal.com/album/134858523"), Some(Link::TidalList { kind: "albums".into(), id: "134858523".into() }));
        assert!(matches!(parse_link("https://link.deezer.com/s/abc"), Some(Link::Short(_))));
        // Sites the engine opens by itself, and look-alikes, are left alone.
        for other in ["https://soundcloud.com/forss/flickermood", "https://www.youtube.com/playlist?list=PL1", "https://open.spotify.com.evil.example/track/1", "not a link"] {
            assert_eq!(parse_link(other), None, "{other}");
        }
    }

    #[test]
    fn takes_only_the_same_song_and_version() {
        let s = song("Bohemian Rhapsody - Remastered 2011", "Queen", 354.0);
        assert!(fit(&s, &video("Bohemian Rhapsody", "Queen", 355.0)).is_some());
        assert!(fit(&s, &video("Queen – Bohemian Rhapsody (Official Video Remastered)", "Queen Official", 360.0)).is_some());
        assert!(fit(&s, &video("Bohemian Rhapsody (Live Aid)", "Queen", 354.0)).is_none(), "live");
        assert!(fit(&s, &video("Bohemian Rhapsody", "Panic! At The Disco", 354.0)).is_none(), "another artist");
        assert!(fit(&s, &video("Bohemian Rhapsody", "Queen", 148.0)).is_none(), "part of the song");
        assert!(fit(&s, &video("Somebody to Love", "Queen", 354.0)).is_none(), "another song");
        let live = song("Şımarık - Live", "Tarkan", 230.0);
        assert!(fit(&live, &video("Simarik (Live)", "Tarkan", 231.0)).is_some());
        assert!(fit(&live, &video("Şımarık", "Tarkan", 231.0)).is_none());
        // Some lists write "ğ" as "g" and a separate accent.
        assert!(fit(&song("Bag\u{306}\u{131}s\u{327}la", "Melike Özdemir", 236.0), &video("Bağışla", "Melike Özdemir", 237.0)).is_some());
        // Between two that fit, the one with the right length wins, not the first one.
        let two = vec![video("Bohemian Rhapsody", "Queen", 380.0), video("Bohemian Rhapsody", "Queen", 354.0)];
        assert_eq!(best(&s, two).unwrap().duration, Some(354.0));
    }

    #[test]
    fn reads_tidal_rows() {
        let page = r#"<h1>Pop &amp; Hits</h1><list-item tabindex="1" product-id="5" product-type="track" ><span slot="title">Dai Dai</span>
            <span slot="artist"><a href="a">Shakira</a><a href="b">Burna Boy</a></span><time slot="duration">3:43</time></list-item>"#;
        let list = tidal_list(page).unwrap();
        assert_eq!(list.title, "Pop & Hits");
        assert_eq!(list.songs, vec![Song { url: Some("https://tidal.com/track/5".into()), ..song("Dai Dai", "Shakira, Burna Boy", 223.0) }]);
    }

    #[test]
    fn reads_song_descriptions_of_unknown_sites() {
        let page = r#"<script type="application/ld+json">{"@type":"MusicPlaylist","name":"Mix","author":{"name":"Someone"},"track":[
            {"@type":"MusicRecording","name":"One","byArtist":{"name":"A"},"duration":"PT3M28S"},
            {"@type":"MusicRecording","name":"No artist"}]}</script>"#;
        let list = json_ld(page).unwrap();
        assert_eq!((list.title.as_str(), list.single), ("Mix", false));
        assert_eq!(list.songs, vec![song("One", "A", 208.0)]);
        assert!(json_ld("<html>nothing here</html>").is_none());
    }

    /// Real lists, real YouTube: cargo test --release live_lists -- --ignored --nocapture
    #[tokio::test]
    #[ignore]
    async fn live_lists() {
        let urls = std::env::var("TK_LISTS").unwrap_or_else(|_| "https://open.spotify.com/album/4yP0hdKOZPNshxUOjY0cZj".into());
        for url in urls.split_whitespace() {
            let start = std::time::Instant::now();
            let list = match read(url).await.expect("a known site") {
                Ok(l) => l,
                Err(e) => { println!("\n{url}\n  ERROR {e}"); continue; }
            };
            println!("\n{} | {} | {} | {} songs, single {}, cut {}, cover {}", list.site, list.title, list.owner, list.songs.len(), list.single, list.cut, list.cover.is_some());
            let songs = list.songs.clone();
            let Matched { entries: found, missing, unchecked } = match_all(None, list.songs).await.unwrap();
            println!("  found {} (unchecked {unchecked}) missing {} in {:.1} s", found.len(), missing.len(), start.elapsed().as_secs_f32());
            for m in &missing { println!("  MISSING {} - {} {:?}", m.artist, m.title, songs.iter().find(|s| s.title == m.title).and_then(|s| s.seconds)); }
            if std::env::var("TK_ALL").is_ok() { for f in &found { println!("  {} - {} -> {} {:?}", f.uploader, f.title, f.url, f.duration); } }
        }
    }
}
