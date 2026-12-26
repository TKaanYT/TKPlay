//! Estimates how risky the recognized track is to use in a video, from public sources.
//! YouTube's Content ID policies are not public, so the result is an estimate based on
//! evidence, not a final verdict.

use crate::i18n::pick;
use crate::lyrics::html_tag_regex;
use crate::shazam::RecognizedTrack;
use crate::youtube_fast::innertube_raw;
use serde::Serialize;
use serde_json::{json, Value};
use std::time::Duration;

#[derive(Debug, Clone, Copy, PartialEq, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum Level {
    /// The owner allows use.
    Allowed,
    /// Allowed, except for commercial use (earning money).
    AllowedNonCommercial,
    /// Probably a Content ID claim: the video stays up, the earnings go to the owner.
    Claim,
    /// High risk of blocking or a copyright strike.
    Block,
    Unknown,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum Tone {
    Good,
    Bad,
    Info,
}

#[derive(Debug, Clone, Serialize)]
pub struct Evidence {
    pub tone: Tone,
    pub text: String,
    pub url: Option<String>,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct CopyrightReport {
    pub track: RecognizedTrack,
    pub level: Level,
    pub evidence: Vec<Evidence>,
    /// Credit text to paste into the video description as a condition of use.
    pub credit_text: Option<String>,
}

#[derive(Debug, Default)]
struct Signals {
    /// A record label or distributor was found.
    commercial: bool,
    major: bool,
    permitted: bool,
    non_commercial: bool,
    denied: bool,
    third_party_uploads: usize,
    /// YouTube search answered (without an answer, "no uploads" is not evidence).
    search_ok: bool,
}

fn decide(s: &Signals) -> Level {
    if s.denied {
        Level::Block
    } else if s.permitted && !s.major {
        if s.non_commercial {
            Level::AllowedNonCommercial
        } else {
            Level::Allowed
        }
    } else if s.major && s.search_ok && s.third_party_uploads < 2 {
        Level::Block
    } else if s.commercial {
        Level::Claim
    } else {
        Level::Unknown
    }
}

/// Lowercase, plain Latin, letters and digits only: "Şımarık (Live)" -> "simarik live".
pub(crate) fn fold(s: &str) -> String {
    let mapped: String = s
        .to_lowercase()
        .chars()
        .filter(|c| !('\u{300}'..='\u{36f}').contains(c) && *c != '\'' && *c != '’')
        .map(|c| match c {
            'ı' | 'í' | 'î' => 'i',
            'ş' => 's',
            'ğ' => 'g',
            'ü' | 'ú' | 'û' => 'u',
            'ö' | 'ó' | 'ô' => 'o',
            'ç' => 'c',
            'á' | 'â' | 'à' | 'ä' => 'a',
            'é' | 'è' | 'ê' | 'ë' => 'e',
            'ñ' => 'n',
            c if c.is_alphanumeric() => c,
            _ => ' ',
        })
        .collect();
    mapped.split_whitespace().collect::<Vec<_>>().join(" ")
}

/// Both texts must already be `fold`ed; matches whole words only.
pub(crate) fn has_phrase(hay: &str, needle: &str) -> bool {
    !needle.is_empty() && format!(" {hay} ").contains(&format!(" {needle} "))
}

fn has_any(hay: &str, needles: &[&str]) -> bool {
    needles.iter().any(|n| has_phrase(hay, n))
}

pub(crate) const VARIANT_WORDS: [&str; 12] = [
    "remix", "cover", "live", "slowed", "sped", "nightcore", "instrumental", "karaoke",
    "acoustic", "mashup", "hardstyle", "reverb",
];

/// Permission for a remix, cover or live version doesn't cover the original recording; the version must match.
fn same_song(track_title: &str, candidate: &str) -> bool {
    let base = track_title.split(['(', '[']).next().unwrap_or("");
    let base = if fold(base).is_empty() { track_title } else { base };
    let (full, cand) = (fold(track_title), fold(candidate));
    has_phrase(&cand, &fold(base))
        && VARIANT_WORDS
            .iter()
            .all(|w| has_phrase(&full, w) == has_phrase(&cand, w))
}

pub(crate) fn artist_parts(artist: &str) -> Vec<String> {
    let lower = artist.to_lowercase();
    let mut parts = vec![fold(artist)];
    let mut rest = vec![lower];
    for sep in [",", "&", " feat. ", " ft. ", " x ", " / "] {
        rest = rest
            .iter()
            .flat_map(|p| p.split(sep).map(str::to_string).collect::<Vec<_>>())
            .collect();
    }
    parts.extend(rest.iter().map(|p| fold(p)));
    parts.retain(|p| !p.is_empty());
    parts.dedup();
    parts
}

const MAJORS: [&str; 28] = [
    "sony music", "universal music", "umg", "umg recordings", "warner music", "warner records",
    "wmg", "wea", "columbia records", "rca", "rca records", "atlantic records", "atlantic recording",
    "capitol records", "interscope", "republic records", "def jam", "epic records",
    "island records", "parlophone", "polydor", "geffen", "emi", "elektra", "motown", "arista",
    "decca", "virgin records",
];

#[derive(Debug, Default, PartialEq)]
struct Terms {
    /// The original line that shows the permission.
    permission: Option<String>,
    non_commercial: bool,
    denied: Option<String>,
}

/// Reads the terms of use in the owner's own description.
fn read_terms(description: &str) -> Terms {
    const ALLOW: [&str; 15] = [
        "free to use", "free for use", "creative commons", "cc by", "cc0", "you can use this song",
        "you can use this track", "you can use this music", "you can use this in your", "you can use my music",
        "can be used monetized", "use this song in your videos", "use this track in your videos",
        "use this music in your videos", "videolarinizda kullanabilirsiniz",
    ];
    const DENY: [&str; 15] = [
        "not free to use", "not copyright free", "do not use this", "dont use this",
        "you cannot use", "you can not use", "you may not use", "without permission",
        "without my permission", "not allowed to use", "izinsiz kullan",
        // Syncing music to a video counts as an adaptation; an ND (no derivatives) license doesn't allow it.
        "cc by nd", "cc by nc nd", "no derivatives", "noderivatives",
    ];
    const NON_COMMERCIAL: [&str; 7] = [
        "non commercial", "noncommercial", "cc by nc", "personal use only", "non profit",
        "not for commercial", "do not monetize",
    ];
    // These lines are about the artwork or a sponsoring music library, not about the track.
    const OFF_TOPIC: [&str; 13] = [
        "image", "photo", "picture", "artwork", "footage", "wallpaper", "font", "epidemic",
        "artlist", "uppbeat", "soundstripe", "sound effects", "template",
    ];

    let mut terms = Terms::default();
    for line in description.lines() {
        let f = fold(line);
        if f.is_empty() || has_any(&f, &OFF_TOPIC) {
            continue;
        }
        let quote = || line.trim().chars().take(180).collect::<String>();
        if has_any(&f, &DENY) {
            // A ban on "reuploading without permission" doesn't restrict using the track in a video.
            if terms.denied.is_none() && !f.contains("upload") {
                terms.denied = Some(quote());
            }
        } else if terms.permission.is_none() && has_any(&f, &ALLOW) {
            terms.permission = Some(quote());
        }
        terms.non_commercial |= has_any(&f, &NON_COMMERCIAL);
    }
    terms
}

/// The "Provided to YouTube by X" and "℗ 2019 Y" lines: distributor and rights holder.
fn read_owner(description: &str) -> (Option<String>, Option<String>) {
    let mut provider = None;
    let mut holder = None;
    for line in description.lines().map(str::trim) {
        if let Some(rest) = line.strip_prefix("Provided to YouTube by ") {
            provider = Some(rest.trim().to_string());
        } else if let Some(rest) = line.strip_prefix('℗') {
            let name = rest.trim().trim_start_matches(|c: char| c.is_ascii_digit()).trim();
            if !name.is_empty() {
                holder = Some(name.to_string());
            }
        }
    }
    (provider, holder)
}

pub(crate) fn collect<'a>(node: &'a Value, key: &str, out: &mut Vec<&'a Value>) {
    match node {
        Value::Object(map) => {
            for (k, v) in map {
                if k == key {
                    out.push(v);
                } else {
                    collect(v, key, out);
                }
            }
        }
        Value::Array(arr) => arr.iter().for_each(|v| collect(v, key, out)),
        _ => {}
    }
}

#[derive(Debug)]
struct Upload {
    id: String,
    title: String,
    owner: String,
    verified: bool,
}

impl Upload {
    fn url(&self) -> String {
        format!("https://www.youtube.com/watch?v={}", self.id)
    }

    /// YouTube itself creates the "Artist - Topic" and "Release - Topic" channels.
    fn auto_generated(&self) -> bool {
        self.owner.ends_with(" - Topic")
    }

    fn owned_by(&self, names: &[String]) -> bool {
        let owner = fold(self.owner.trim_end_matches(" - Topic"));
        (self.verified || self.auto_generated()) && names.contains(&owner)
    }
}

async fn search_uploads(query: String) -> Option<Vec<Upload>> {
    let raw = innertube_raw("search", json!({ "query": query })).await?;
    let mut nodes = Vec::new();
    collect(&raw, "videoRenderer", &mut nodes);
    Some(
        nodes
            .iter()
            .filter_map(|v| {
                let title = v.pointer("/title/runs")?.as_array()?;
                Some(Upload {
                    id: v.get("videoId")?.as_str()?.to_string(),
                    title: title.iter().filter_map(|r| r["text"].as_str()).collect(),
                    owner: v.pointer("/ownerText/runs/0/text")?.as_str()?.to_string(),
                    verified: v
                        .get("ownerBadges")
                        .is_some_and(|b| b.to_string().contains("BADGE_STYLE_TYPE_VERIFIED")),
                })
            })
            .collect(),
    )
}

async fn fetch_description(id: &str) -> Option<String> {
    let raw = innertube_raw("next", json!({ "videoId": id })).await?;
    let mut nodes = Vec::new();
    collect(&raw, "attributedDescription", &mut nodes);
    Some(nodes.first()?.get("content")?.as_str()?.to_string())
}

struct OpenLicense {
    name: String,
    url: String,
}

/// Wikimedia Commons only hosts freely licensed files; the artist and track must match
/// exactly. `Err`: the service didn't answer (that doesn't mean there is no record).
async fn find_open_license(
    track: &RecognizedTrack,
    artists: &[String],
) -> Result<Option<OpenLicense>, ()> {
    let client = reqwest::Client::builder()
        .timeout(Duration::from_secs(6))
        .user_agent(concat!("TKPlay/", env!("CARGO_PKG_VERSION")))
        .build()
        .map_err(|_| ())?;
    let search = format!("{} {}", track.title, track.artist);
    // Commons search often returns "too busy" under load; it is retried after a short pause.
    for attempt in 0..4 {
        if attempt > 0 {
            tokio::time::sleep(Duration::from_millis(1200)).await;
        }
        let Ok(resp) = client
            .get("https://commons.wikimedia.org/w/api.php")
            .query(&[
                ("action", "query"),
                ("format", "json"),
                ("generator", "search"),
                ("gsrnamespace", "6"),
                ("gsrlimit", "10"),
                ("gsrsearch", search.as_str()),
                ("prop", "imageinfo"),
                ("iiprop", "extmetadata|url|mediatype"),
                ("iiextmetadatafilter", "Artist|LicenseShortName"),
            ])
            .send()
            .await
        else {
            continue;
        };
        let Ok(raw) = resp.json::<Value>().await else {
            continue;
        };
        if raw.get("error").is_some() {
            continue;
        }
        return Ok(pick_open_license(&raw, track, artists));
    }
    Err(())
}

fn pick_open_license(
    raw: &Value,
    track: &RecognizedTrack,
    artists: &[String],
) -> Option<OpenLicense> {
    raw.pointer("/query/pages")?.as_object()?.values().find_map(|page| {
        let info = page.pointer("/imageinfo/0")?;
        let creator = info.pointer("/extmetadata/Artist/value")?.as_str()?;
        let creator = fold(&html_tag_regex().replace_all(creator, " "));
        if info["mediatype"] != "AUDIO"
            || !artists.contains(&creator)
            || !same_song(&track.title, page["title"].as_str()?)
        {
            return None;
        }
        Some(OpenLicense {
            name: info.pointer("/extmetadata/LicenseShortName/value")?.as_str()?.to_string(),
            url: info["descriptionurl"].as_str()?.to_string(),
        })
    })
}

pub async fn analyze(track: RecognizedTrack) -> CopyrightReport {
    let mut report = CopyrightReport {
        level: Level::Unknown,
        evidence: Vec::new(),
        credit_text: None,
        track,
    };
    if !report.track.matched {
        return report;
    }
    let track = &report.track;
    let query = format!("{} {}", track.artist, track.title);
    let mut owners = artist_parts(&track.artist);

    let (general, provided, open) = tokio::join!(
        search_uploads(query.clone()),
        search_uploads(format!("{query} \"Provided to YouTube by\"")),
        find_open_license(track, &owners),
    );

    let mut signals = Signals {
        search_ok: general.is_some(),
        ..Default::default()
    };
    let mut ev: Vec<Evidence> = Vec::new();
    let mut push = |tone: Tone, text: String, url: Option<String>| {
        ev.push(Evidence { tone, text, url })
    };

    let mut uploads: Vec<Upload> = general.unwrap_or_default();
    for up in provided.unwrap_or_default() {
        if !uploads.iter().any(|u| u.id == up.id) {
            uploads.push(up);
        }
    }
    uploads.retain(|u| same_song(&track.title, &u.title));

    // A record label's own channel is a rights holder too (e.g. NoCopyrightSounds).
    owners.push("nocopyrightsounds".into());
    owners.extend(track.label.as_deref().map(fold));

    // Official upload first, then YouTube's automatic "Topic" record: at most 5 descriptions.
    let candidates: Vec<&Upload> = uploads
        .iter()
        .filter(|u| u.owned_by(&owners))
        .take(5)
        .collect();
    let descriptions =
        futures_util::future::join_all(candidates.iter().map(|u| fetch_description(&u.id))).await;

    let mut rights: Vec<String> = track.label.iter().cloned().collect();
    let mut rights_url = None;
    let mut permission: Option<(String, String, String)> = None;
    for (up, desc) in candidates.iter().zip(&descriptions) {
        let Some(desc) = desc else { continue };
        let (provider, holder) = read_owner(desc);
        if provider.is_some() || holder.is_some() {
            if rights_url.is_none() {
                rights_url = Some(up.url());
            }
            for name in [provider, holder].into_iter().flatten() {
                if !rights.iter().any(|r| fold(r) == fold(&name)) {
                    rights.push(name);
                }
            }
        }
        if up.auto_generated() {
            continue;
        }
        let terms = read_terms(desc);
        if let Some(quote) = terms.denied {
            signals.denied = true;
            push(
                Tone::Bad,
                tx!("{} restricts use: “{quote}”", "{} kullanımı kısıtlıyor: “{quote}”", up.owner),
                Some(up.url()),
            );
        } else if let (Some(quote), None) = (terms.permission, &permission) {
            signals.non_commercial |= terms.non_commercial;
            permission = Some((up.owner.clone(), quote, up.url()));
        }
    }

    if let Some((owner, quote, url)) = &permission {
        signals.permitted = true;
        push(
            Tone::Good,
            tx!("{owner} allows use: “{quote}”", "{owner} kullanıma izin veriyor: “{quote}”"),
            Some(url.clone()),
        );
    }
    if let Ok(Some(lic)) = &open {
        signals.permitted = true;
        push(
            Tone::Good,
            tx!("Open license record (Wikimedia Commons): {}", "Açık lisans kaydı (Wikimedia Commons): {}", lic.name),
            Some(lic.url.clone()),
        );
    } else if open.is_err() && permission.is_none() {
        push(
            Tone::Info,
            tx!("The open license database didn't answer, so that check couldn't be done. Try again.", "Açık lisans veritabanı yanıt vermedi; o kontrol yapılamadı, tekrar dene."),
            None,
        );
    }

    if !rights.is_empty() {
        signals.commercial = true;
        signals.major = rights.iter().any(|r| has_any(&fold(r), &MAJORS));
        rights.truncate(4);
        push(
            if signals.major { Tone::Bad } else { Tone::Info },
            tx!(
                "Rights holder / distributor: {}{}", "Kayıt sahibi / dağıtımcı: {}{}",
                rights.join(" · "),
                if signals.major { pick(" (major record label)", " (büyük plak şirketi)") } else { "" }
            ),
            rights_url,
        );
    }

    let mut others: Vec<String> = uploads
        .iter()
        .filter(|u| !u.auto_generated() && !u.owned_by(&owners))
        .map(|u| fold(&u.owner))
        .collect();
    others.sort();
    others.dedup();
    signals.third_party_uploads = others.len();
    if !signals.search_ok {
        push(
            Tone::Info,
            tx!("YouTube search didn't answer; the result may be incomplete. Try again.", "YouTube araması yanıt vermedi; sonuç eksik olabilir, tekrar dene."),
            None,
        );
    } else if others.len() >= 2 {
        push(
            Tone::Info,
            tx!(
                "Videos with this track are online on at least {} other channels, so it is probably not fully blocked.", "En az {} başka kanalda bu parçayı içeren video yayında; büyük olasılıkla tamamen engellenmiyor.",
                others.len()
            ),
            Some(format!(
                "https://www.youtube.com/results?search_query={}",
                urlencoding::encode(&query)
            )),
        );
    }

    report.level = decide(&signals);
    if matches!(report.level, Level::Allowed | Level::AllowedNonCommercial) {
        let source = permission
            .map(|(_, _, url)| url)
            .or_else(|| open.ok().flatten().map(|l| l.url))
            .unwrap_or_default();
        report.credit_text = Some(format!("Music: {} - {}\n{source}", track.artist, track.title));
    }
    report.evidence = ev;
    report
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn matches_same_version_only() {
        assert!(same_song("Şımarık", "TARKAN - Şımarık (Official Music Video)"));
        assert!(same_song("Fade (feat. X)", "Alan Walker - Fade [NCS Release]"));
        assert!(!same_song("Fade", "Alan Walker - Faded"));
        assert!(!same_song("Better Days", "LAKEY INSPIRED - Better Days (Remix)"));
        assert!(same_song("Sky High (Remix)", "Elektronomia - Sky High (Carpe Remix)"));
    }

    #[test]
    fn only_verified_owner_channel_counts() {
        let names = artist_parts("Cartoon, Jéja & Daniel Levi");
        assert!(names.contains(&"jeja".to_string()));
        let up = |owner: &str, verified| Upload {
            id: String::new(),
            title: String::new(),
            owner: owner.into(),
            verified,
        };
        assert!(up("Cartoon", true).owned_by(&names));
        assert!(up("Cartoon - Topic", false).owned_by(&names));
        assert!(!up("Cartoon", false).owned_by(&names));
        assert!(!up("7clouds", true).owned_by(&names));
    }

    #[test]
    fn reads_terms_from_real_descriptions() {
        let rat = read_terms("\"Unity\" is 👉 FREE-to-use on YouTube, Twitch and other social media channels if you credit properly in your video description.");
        assert!(rat.permission.is_some() && !rat.non_commercial && rat.denied.is_none());

        let ncs = read_terms("Free to use in your videos. No fees, no sign-up.\nNeed music for an ad? License NCS tracks for commercial use.");
        assert!(ncs.permission.is_some() && !ncs.non_commercial);

        assert!(read_terms("License: CC BY-NC 4.0").non_commercial);
        assert!(read_terms("License: CC BY-NC-ND 4.0").denied.is_some());
        let reupload = read_terms("Free to use with credit.\nDo not reupload without permission.");
        assert!(reupload.permission.is_some() && reupload.denied.is_none());
        assert!(read_terms("This song is not free to use.").denied.is_some());
        // Copyright disclaimers, free downloads and sponsor lines are not permission.
        for s in [
            "No copyright infringement intended",
            "FREE DOWNLOAD: soundcloud.com/x",
            "Get royalty free music, free to use, at Epidemic Sound",
            "Artwork: Creative Commons",
        ] {
            assert_eq!(read_terms(s), Terms::default(), "{s}");
        }
    }

    #[test]
    fn open_license_needs_exact_artist() {
        let track: RecognizedTrack = serde_json::from_value(json!({
            "matched": true, "title": "Fade", "artist": "Alan Walker", "youtubeQuery": "",
            "lyricsSnippet": [], "recognizedAt": ""
        }))
        .unwrap();
        let page = |creator: &str| {
            json!({"query": {"pages": {"1": {"title": "File:Alan Walker - Fade.ogg", "imageinfo": [{
                "mediatype": "AUDIO", "descriptionurl": "u",
                "extmetadata": {"Artist": {"value": creator}, "LicenseShortName": {"value": "CC BY 3.0"}}
            }]}}}})
        };
        let names = artist_parts(&track.artist);
        assert!(pick_open_license(&page("<bdi><a href=\"x\">Alan Walker</a></bdi>"), &track, &names).is_some());
        assert!(pick_open_license(&page("Dj_Zakat"), &track, &names).is_none());
    }

    #[test]
    fn reads_owner_lines() {
        let (p, h) = read_owner("Provided to YouTube by Universal Music Group\n\nBlinding Lights · The Weeknd\n\n℗ 2019 The Weeknd XO, Inc.");
        assert_eq!(p.as_deref(), Some("Universal Music Group"));
        assert_eq!(h.as_deref(), Some("The Weeknd XO, Inc."));
    }

    #[test]
    fn decides_level() {
        let base = || Signals { search_ok: true, ..Default::default() };
        assert_eq!(decide(&base()), Level::Unknown);
        assert_eq!(decide(&Signals { permitted: true, commercial: true, ..base() }), Level::Allowed);
        assert_eq!(
            decide(&Signals { permitted: true, non_commercial: true, ..base() }),
            Level::AllowedNonCommercial
        );
        assert_eq!(decide(&Signals { permitted: true, denied: true, ..base() }), Level::Block);
        let major = || Signals { commercial: true, major: true, ..base() };
        assert_eq!(decide(&Signals { permitted: true, third_party_uploads: 5, ..major() }), Level::Claim);
        assert_eq!(decide(&major()), Level::Block);
        // If the search failed, "no other uploads" can't be concluded.
        assert_eq!(decide(&Signals { search_ok: false, ..major() }), Level::Claim);
    }

    /// Needs the internet: cargo test live_ -- --ignored
    #[tokio::test]
    #[ignore]
    async fn live_known_songs() {
        for (artist, title, want) in [
            ("Kevin MacLeod", "Monkeys Spinning Monkeys", Level::Allowed),
            ("Elektronomia", "Sky High", Level::Allowed),
            ("Tarkan", "Şımarık", Level::Claim),
        ] {
            let track = serde_json::from_value(json!({
                "matched": true, "title": title, "artist": artist, "youtubeQuery": "",
                "lyricsSnippet": [], "recognizedAt": ""
            }))
            .unwrap();
            let r = analyze(track).await;
            assert_eq!(r.level, want, "{title}: {:#?}", r.evidence);
        }
    }

    /// Live end-to-end try: TKPLAY_FILES="a.mp3|b.mp3" cargo test live_ -- --ignored --nocapture
    #[tokio::test]
    #[ignore]
    async fn live_analyze_files() {
        for f in std::env::var("TKPLAY_FILES").unwrap().split('|') {
            let found = crate::shazam::recognize_file_with(std::path::Path::new("ffmpeg"), f).await;
            let Ok(track) = found else {
                println!("\n## {f}\n{found:?}");
                continue;
            };
            let r = analyze(track).await;
            println!(
                "\n## {f}\n{} - {} [{:?}] => {:?}",
                r.track.artist, r.track.title, r.track.label, r.level
            );
            for e in &r.evidence {
                println!("  {:?} {} {:?}", e.tone, e.text, e.url);
            }
        }
    }
}
