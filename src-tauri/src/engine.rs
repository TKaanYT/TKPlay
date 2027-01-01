use crate::catalog::{Matched, SongList};
use crate::i18n::{pick, turkish_rank};
use crate::models::{
    AudioPresetOption, EngineStatus, EngineUpdateProgress, FolderTrack, LibraryItem, MediaInfo,
    PlaylistEntry, ResolvedStream, SearchResult, StreamOption, SubtitleTrack, VideoFormatOption,
};
use crate::proxy::MediaProxy;
use chrono::Utc;
use futures_util::StreamExt;
use regex::Regex;
use serde_json::Value;
use std::collections::{BTreeMap, HashMap, HashSet};
use std::path::{Path, PathBuf};
use std::process::Output;
use std::sync::{Arc, OnceLock};
use std::time::{Duration, Instant};
use tauri::{AppHandle, Emitter, Manager};
use tokio::io::AsyncWriteExt;
use tokio::process::Command;
use tokio::sync::RwLock;
use uuid::Uuid;

static STREAM_JSON_CACHE: OnceLock<RwLock<HashMap<String, (Instant, Value)>>> = OnceLock::new();
static JS_RUNTIME_CACHE: OnceLock<Option<String>> = OnceLock::new();
static ENGINE_VERSION_CACHE: OnceLock<RwLock<Option<(Option<String>, Option<String>)>>> =
    OnceLock::new();

fn stream_cache() -> &'static RwLock<HashMap<String, (Instant, Value)>> {
    STREAM_JSON_CACHE.get_or_init(|| RwLock::new(HashMap::new()))
}

fn engine_ver_cache() -> &'static RwLock<Option<(Option<String>, Option<String>)>> {
    ENGINE_VERSION_CACHE.get_or_init(|| RwLock::new(None))
}

#[cfg(windows)]
const CREATE_NO_WINDOW: u32 = 0x0800_0000;

pub fn configure_command(cmd: &mut Command) {
    // Force UTF-8 across Python/yt-dlp stdio on Windows Turkish/non-UTF-8 locales
    cmd.env("PYTHONUTF8", "1")
        .env("PYTHONIOENCODING", "utf-8:replace");
    #[cfg(windows)]
    {
        cmd.creation_flags(CREATE_NO_WINDOW);
    }
}

pub fn app_bin_dir(app: &AppHandle) -> PathBuf {
    app.path()
        .app_local_data_dir()
        .unwrap_or_else(|_| PathBuf::from("."))
        .join("bin")
}

fn find_in_path(binary_name: &str) -> Option<PathBuf> {
    if let Ok(path_var) = std::env::var("PATH") {
        for dir in std::env::split_paths(&path_var) {
            let candidate = dir.join(binary_name);
            if candidate.is_file() {
                return Some(candidate);
            }
        }
    }
    None
}

pub fn locate_js_runtime() -> Option<String> {
    JS_RUNTIME_CACHE
        .get_or_init(|| {
            let deno_name = if cfg!(windows) { "deno.exe" } else { "deno" };
            if let Some(p) = find_in_path(deno_name) {
                return Some(format!("deno:{}", p.to_string_lossy()));
            }

            let node_name = if cfg!(windows) { "node.exe" } else { "node" };
            if let Some(p) = find_in_path(node_name) {
                return Some(format!("node:{}", p.to_string_lossy()));
            }

            #[cfg(windows)]
            {
                let std_node = PathBuf::from(r"C:\Program Files\nodejs\node.exe");
                if std_node.is_file() {
                    return Some(format!("node:{}", std_node.to_string_lossy()));
                }
            }

            None
        })
        .clone()
}

/// Second try after a certificate error: yt-dlp uses the Windows certificate store instead of its own list.
pub const SYSTEM_CERT_ARGS: [&str; 2] = ["--compat-options", "no-certifi"];

pub fn is_certificate_error(stderr: &str) -> bool {
    let lower = stderr.to_ascii_lowercase();
    lower.contains("certificate_verify_failed") || lower.contains("certificate verify failed")
}

/// The target always goes after "--": text coming from a website is never treated as a yt-dlp option.
pub fn push_target(args: &mut Vec<String>, target: &str) {
    args.extend(["--".to_string(), target.to_string()]);
}

/// Runs yt-dlp; if an antivirus scanning HTTPS makes the certificate fail, tries once more.
pub async fn run_yt_dlp(
    yt_dlp: &Path,
    mut args: Vec<String>,
    target: &str,
) -> std::io::Result<Output> {
    push_target(&mut args, target);
    let command = |extra: &[&str]| {
        let mut cmd = Command::new(yt_dlp);
        configure_command(&mut cmd);
        cmd.args(extra).args(&args).kill_on_drop(true);
        cmd
    };
    let output = command(&[]).output().await?;
    if !output.status.success() && is_certificate_error(&String::from_utf8_lossy(&output.stderr)) {
        return command(&SYSTEM_CERT_ARGS).output().await;
    }
    Ok(output)
}

pub fn append_js_runtime_arg(args: &mut Vec<String>) {
    if let Some(rt) = locate_js_runtime() {
        args.push("--js-runtimes".into());
        args.push(rt);
    }
}

/// yt-dlp isn't bundled in the setup file (which is ~20 MB smaller that way). The latest version is
/// downloaded from GitHub the first time it is needed; never more than one download at a time.
pub async fn ensure_yt_dlp(app: &AppHandle) -> Option<PathBuf> {
    if let Some(p) = locate_yt_dlp(app) {
        return Some(p);
    }
    static LOCK: OnceLock<tokio::sync::Mutex<()>> = OnceLock::new();
    let _guard = LOCK.get_or_init(|| tokio::sync::Mutex::new(())).lock().await;
    if let Some(p) = locate_yt_dlp(app) {
        return Some(p);
    }
    if let Err(msg) = update_yt_dlp(app).await {
        let _ = app.emit(
            "engine-update-progress",
            EngineUpdateProgress {
                stage: "error".into(),
                progress: 0.0,
                message: tx!("Couldn't download yt-dlp: {msg}", "yt-dlp indirilemedi: {msg}"),
            },
        );
    }
    locate_yt_dlp(app)
}

pub fn locate_yt_dlp(app: &AppHandle) -> Option<PathBuf> {
    let exe_name = if cfg!(windows) { "yt-dlp.exe" } else { "yt-dlp" };

    // 1. User-updated managed binary in AppLocalData/bin
    let managed = app_bin_dir(app).join(exe_name);
    if managed.is_file() {
        return Some(managed);
    }

    // 2. Bundled resource dir
    if let Ok(res_dir) = app.path().resource_dir() {
        let bundled = res_dir.join("bin").join(exe_name);
        if bundled.is_file() {
            return Some(bundled);
        }
    }

    // 3. Same folder as executable
    if let Ok(exe_path) = std::env::current_exe() {
        if let Some(exe_dir) = exe_path.parent() {
            let sibling = exe_dir.join(exe_name);
            if sibling.is_file() {
                return Some(sibling);
            }
            let bin_sibling = exe_dir.join("bin").join(exe_name);
            if bin_sibling.is_file() {
                return Some(bin_sibling);
            }
        }
    }

    // 4. WinGet Links folder on Windows
    #[cfg(windows)]
    if let Ok(local_app_data) = std::env::var("LOCALAPPDATA") {
        let winget = PathBuf::from(local_app_data)
            .join("Microsoft")
            .join("WinGet")
            .join("Links")
            .join(exe_name);
        if winget.is_file() {
            return Some(winget);
        }
    }

    // 5. System PATH
    find_in_path(exe_name)
}

pub fn locate_ffmpeg(app: &AppHandle) -> Option<PathBuf> {
    let exe_name = if cfg!(windows) { "ffmpeg.exe" } else { "ffmpeg" };

    let managed = app_bin_dir(app).join(exe_name);
    if managed.is_file() {
        return Some(managed);
    }

    if let Ok(res_dir) = app.path().resource_dir() {
        let bundled = res_dir.join("bin").join(exe_name);
        if bundled.is_file() {
            return Some(bundled);
        }
    }

    #[cfg(windows)]
    if let Ok(local_app_data) = std::env::var("LOCALAPPDATA") {
        let base = PathBuf::from(&local_app_data).join("Microsoft").join("WinGet");
        let winget_link = base.join("Links").join(exe_name);
        if winget_link.is_file() {
            return Some(winget_link);
        }
        // Fallback into WinGet Packages directory if link wasn't created
        let pkgs = base.join("Packages");
        if let Ok(entries) = std::fs::read_dir(&pkgs) {
            for entry in entries.flatten() {
                let name = entry.file_name().to_string_lossy().to_string();
                if name.contains("FFmpeg") {
                    if let Ok(sub) = std::fs::read_dir(entry.path()) {
                        for s in sub.flatten() {
                            let cand = s.path().join("bin").join(exe_name);
                            if cand.is_file() {
                                return Some(cand);
                            }
                        }
                    }
                }
            }
        }
    }

    find_in_path(exe_name)
}

async fn get_binary_version(path: &Path, arg: &str) -> Option<String> {
    let mut cmd = Command::new(path);
    configure_command(&mut cmd);
    let output = cmd.arg(arg).output().await.ok()?;
    if !output.status.success() {
        return None;
    }
    let text = String::from_utf8_lossy(&output.stdout);
    text.lines().next().map(|l| l.trim().to_string())
}

pub async fn get_engine_status(
    app: &AppHandle,
    proxy_port: u16,
    default_download_dir: String,
) -> EngineStatus {
    let yt_path = locate_yt_dlp(app);
    let ff_path = locate_ffmpeg(app);

    let cached = engine_ver_cache().read().await.clone();
    let (yt_version, ff_version) = if let Some((yt_v, ff_v)) = cached {
        (
            if yt_path.is_some() { yt_v } else { None },
            if ff_path.is_some() { ff_v } else { None },
        )
    } else {
        let yt_fut = async {
            match &yt_path {
                Some(p) => get_binary_version(p, "--version").await,
                None => None,
            }
        };
        let ff_fut = async {
            match &ff_path {
                Some(p) => get_binary_version(p, "-version").await.map(|v| {
                    v.split_whitespace()
                        .take(3)
                        .collect::<Vec<_>>()
                        .join(" ")
                }),
                None => None,
            }
        };
        let (yv, fv) = tokio::join!(yt_fut, ff_fut);
        *engine_ver_cache().write().await = Some((yv.clone(), fv.clone()));
        (yv, fv)
    };

    EngineStatus {
        yt_dlp_available: yt_path.is_some(),
        yt_dlp_version: yt_version,
        yt_dlp_path: yt_path.map(|p| p.to_string_lossy().to_string()),
        ffmpeg_available: ff_path.is_some(),
        ffmpeg_version: ff_version,
        ffmpeg_path: ff_path.map(|p| p.to_string_lossy().to_string()),
        proxy_port,
        default_download_dir,
    }
}

pub async fn update_yt_dlp(app: &AppHandle) -> Result<String, String> {
    let bin_dir = app_bin_dir(app);
    tokio::fs::create_dir_all(&bin_dir)
        .await
        .map_err(|e| tx!("Couldn't create the engine folder: {e}", "Motor dizini oluşturulamadı: {e}"))?;

    let (download_url, file_name) = if cfg!(windows) {
        (
            "https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp.exe",
            "yt-dlp.exe",
        )
    } else if cfg!(target_os = "macos") {
        (
            "https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp_macos",
            "yt-dlp",
        )
    } else {
        (
            "https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp",
            "yt-dlp",
        )
    };

    let _ = app.emit(
        "engine-update-progress",
        EngineUpdateProgress {
            stage: "connecting".into(),
            progress: 5.0,
            message: tx!("Ciel: Downloading the latest yt-dlp engine from GitHub...", "Ciel: En güncel yt-dlp motoru GitHub üzerinden indiriliyor..."),
        },
    );

    let client = reqwest::Client::builder()
        .user_agent("TKPlay/1.1")
        .connect_timeout(Duration::from_secs(20))
        .read_timeout(Duration::from_secs(60))
        .build()
        .map_err(|e| e.to_string())?;

    let resp = client
        .get(download_url)
        .send()
        .await
        .map_err(|e| tx!("Couldn't connect for the download: {e}", "İndirme bağlantısı kurulamadı: {e}"))?;

    if !resp.status().is_success() {
        return Err(tx!("GitHub answered with an error: HTTP {}", "GitHub yanıt hatası: HTTP {}", resp.status()));
    }

    let total = resp.content_length().unwrap_or(0);
    let tmp_path = bin_dir.join(format!("{file_name}.tmp"));
    let final_path = bin_dir.join(file_name);

    let mut file = tokio::fs::File::create(&tmp_path)
        .await
        .map_err(|e| tx!("Couldn't create a temporary file: {e}", "Geçici dosya oluşturulamadı: {e}"))?;

    let mut downloaded: u64 = 0;
    let mut last_emit = Instant::now();
    let mut stream = resp.bytes_stream();
    while let Some(chunk) = stream.next().await {
        let bytes = chunk.map_err(|e| tx!("The download was cut off: {e}", "İndirme kesildi: {e}"))?;
        file.write_all(&bytes)
            .await
            .map_err(|e| tx!("Couldn't write the file: {e}", "Dosya yazma hatası: {e}"))?;
        downloaded += bytes.len() as u64;
        if total > 0 && last_emit.elapsed() >= Duration::from_millis(150) {
            last_emit = Instant::now();
            let pct = ((downloaded as f64 / total as f64) * 90.0) + 5.0;
            let _ = app.emit(
                "engine-update-progress",
                EngineUpdateProgress {
                    stage: "downloading".into(),
                    progress: pct,
                    message: tx!(
                        "Downloading the engine... {:.1} / {:.1} MB", "Motor indiriliyor... {:.1} / {:.1} MB",
                        downloaded as f64 / 1_048_576.0,
                        total as f64 / 1_048_576.0
                    ),
                },
            );
        }
    }
    file.flush().await.map_err(|e| e.to_string())?;
    drop(file);
    if total > 0 && downloaded != total {
        let _ = tokio::fs::remove_file(&tmp_path).await;
        return Err(tx!("The download was cut off; the current engine was kept. Try again.", "İndirme yarıda kesildi; mevcut motor korundu. Tekrar deneyin."));
    }

    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        let _ = std::fs::set_permissions(&tmp_path, std::fs::Permissions::from_mode(0o755));
    }

    tokio::fs::rename(&tmp_path, &final_path)
        .await
        .map_err(|e| tx!("Couldn't move the file while updating the engine: {e}", "Motor güncellenirken dosya taşınamadı: {e}"))?;

    let ver = get_binary_version(&final_path, "--version")
        .await
        .unwrap_or_else(|| tx!("Unknown version", "Bilinmeyen sürüm"));
    *engine_ver_cache().write().await = None;

    let _ = app.emit(
        "engine-update-progress",
        EngineUpdateProgress {
            stage: "done".into(),
            progress: 100.0,
            message: tx!("Report · Ciel: the yt-dlp engine was updated to v{ver}.", "Rapor · Ciel: yt-dlp motoru v{ver} sürümüne güncellendi."),
        },
    );

    Ok(ver)
}

fn default_video_formats() -> Vec<VideoFormatOption> {
    [2160u32, 1080, 720, 480, 360]
        .map(|h| VideoFormatOption {
            format_id: format!("bestvideo[height<={h}]+bestaudio/best[height<={h}]"),
            quality_label: quality_name_for_height(h),
            height: h,
            width: (h * 16) / 9,
            fps: None,
            ext: "mp4".into(),
            vcodec: "auto".into(),
            acodec: "auto".into(),
            has_audio: true,
            filesize_approx: None,
            tbr: None,
        })
        .to_vec()
}

pub fn default_audio_presets() -> Vec<AudioPresetOption> {
    vec![
        AudioPresetOption {
            id: "mp3-320".into(),
            label: "MP3 · 320 kbps".into(),
            description: tx!("Studio quality, works on every device", "Stüdyo kalitesi, tüm cihazlarla tam uyumlu"),
            format: "mp3".into(),
            bitrate: "320".into(),
        },
        AudioPresetOption {
            id: "mp3-192".into(),
            label: "MP3 · 192 kbps".into(),
            description: tx!("High quality with a balanced file size", "Yüksek kalite ve dengeli dosya boyutu"),
            format: "mp3".into(),
            bitrate: "192".into(),
        },
        AudioPresetOption {
            id: "mp3-128".into(),
            label: "MP3 · 128 kbps".into(),
            description: tx!("Small files, good for phones", "Kompakt boyut, mobil arşiv için ideal"),
            format: "mp3".into(),
            bitrate: "128".into(),
        },
        AudioPresetOption {
            id: "m4a-best".into(),
            label: tx!("M4A · AAC Original", "M4A · AAC Orijinal"),
            description: tx!("Fast and clean, not compressed again", "Yeniden sıkıştırmasız hızlı ve temiz ses"),
            format: "m4a".into(),
            bitrate: "0".into(),
        },
        AudioPresetOption {
            id: "opus-best".into(),
            label: tx!("OPUS · Most Efficient", "OPUS · Maksimum Verim"),
            description: tx!("Clear, modern sound in a small file", "Düşük boyutta kristal netliğinde modern ses"),
            format: "opus".into(),
            bitrate: "0".into(),
        },
        AudioPresetOption {
            id: "flac-lossless".into(),
            label: tx!("FLAC · Lossless Hi-Fi", "FLAC · Kayıpsız Hi-Fi"),
            description: tx!("Lossless archive for audiophiles", "Odyofil düzeyinde kayıpsız ses arşivi"),
            format: "flac".into(),
            bitrate: "0".into(),
        },
        AudioPresetOption {
            id: "wav-raw".into(),
            label: tx!("WAV · Uncompressed", "WAV · Sıkıştırmasız"),
            description: tx!("Raw audio for editing and production", "Kurgu ve prodüksiyon için ham ses dosyası"),
            format: "wav".into(),
            bitrate: "0".into(),
        },
    ]
}

fn quality_name_for_height(h: u32) -> String {
    match h {
        2160.. => format!("{h}p · 4K Ultra HD"),
        1440..=2159 => format!("{h}p · 2K QHD"),
        1080..=1439 => format!("{h}p · Full HD"),
        720..=1079 => format!("{h}p · HD"),
        480..=719 => format!("{h}p · SD"),
        _ => format!("{h}p"),
    }
}

fn pick_best_thumbnail(v: &Value) -> Option<String> {
    if let Some(t) = v.get("thumbnail").and_then(|x| x.as_str()) {
        if !t.is_empty() {
            return Some(t.to_string());
        }
    }
    if let Some(arr) = v.get("thumbnails").and_then(|x| x.as_array()) {
        for item in arr.iter().rev() {
            if let Some(u) = item.get("url").and_then(|x| x.as_str()) {
                if !u.is_empty() {
                    return Some(u.to_string());
                }
            }
        }
    }
    None
}

fn is_explicit_playlist_url(url: &str) -> bool {
    let lower = url.to_ascii_lowercase();
    (lower.contains("/playlist") && lower.contains("list="))
        || (lower.contains("list=") && !lower.contains("/watch"))
        || lower.contains("/sets/")
        || lower.contains("/album/")
        || lower.contains("/videos")
}

fn friendly_lang_name(code: &str, raw_name: Option<&str>) -> String {
    if let Some(n) = raw_name {
        if !n.trim().is_empty() {
            return n.trim().to_string();
        }
    }
    match code {
        "tr" => tx!("Turkish", "Türkçe"),
        "en" | "en-US" | "en-GB" => tx!("English", "İngilizce"),
        "ja" => tx!("Japanese", "Japonca"),
        "de" => tx!("German", "Almanca"),
        "fr" => tx!("French", "Fransızca"),
        "es" => tx!("Spanish", "İspanyolca"),
        "ru" => tx!("Russian", "Rusça"),
        "ar" => tx!("Arabic", "Arapça"),
        "ko" => tx!("Korean", "Korece"),
        "pt" | "pt-BR" => tx!("Portuguese", "Portekizce"),
        "it" => tx!("Italian", "İtalyanca"),
        "zh-Hans" | "zh-CN" => tx!("Chinese (Simplified)", "Çince (Basitleştirilmiş)"),
        _ => code.to_uppercase(),
    }
}

fn parse_subtitles(json: &Value) -> Vec<SubtitleTrack> {
    let mut tracks = Vec::new();
    let mut seen = HashSet::new();

    // 1. Official YouTube / creator subtitles first
    if let Some(obj) = json.get("subtitles").and_then(|v| v.as_object()) {
        for (lang, arr_val) in obj {
            if lang == "live_chat" {
                continue;
            }
            let raw_name = arr_val
                .as_array()
                .and_then(|arr| arr.first())
                .and_then(|item| item.get("name"))
                .and_then(|v| v.as_str());
            seen.insert((lang.clone(), false));
            tracks.push(SubtitleTrack {
                lang: lang.clone(),
                name: friendly_lang_name(lang, raw_name),
                is_auto: false,
            });
        }
    }

    // Prioritize common languages for official tracks (the interface language first)
    let tr = turkish_rank();
    tracks.sort_by_key(|t| match t.lang.as_str() {
        "tr" => tr,
        "en" | "en-US" | "en-GB" => 1 - tr,
        "ja" => 2,
        _ => 3,
    });

    // 2. Automatic captions (filtered to useful languages + video's original language)
    let priority_langs = [
        "tr", "en", "en-orig", "ja", "ja-orig", "de", "fr", "es", "ru", "ar", "ko", "pt", "it",
        "zh-Hans",
    ];
    if let Some(obj) = json.get("automatic_captions").and_then(|v| v.as_object()) {
        let mut auto_tracks = Vec::new();
        for (lang, arr_val) in obj {
            let is_priority = priority_langs.contains(&lang.as_str()) || lang.ends_with("-orig");
            if !is_priority {
                continue;
            }
            if seen.contains(&(lang.clone(), true)) {
                continue;
            }
            let raw_name = arr_val
                .as_array()
                .and_then(|arr| arr.first())
                .and_then(|item| item.get("name"))
                .and_then(|v| v.as_str());
            auto_tracks.push(SubtitleTrack {
                lang: lang.clone(),
                name: friendly_lang_name(lang, raw_name),
                is_auto: true,
            });
        }
        auto_tracks.sort_by_key(|t| match t.lang.as_str() {
            "tr" => tr,
            "en" => 1 - tr,
            l if l.ends_with("-orig") => 2,
            "ja" => 3,
            _ => 4,
        });
        tracks.extend(auto_tracks);
    }

    tracks
}

fn collect_playlist_entries(node: &Value, fallback_url: &str, out: &mut Vec<PlaylistEntry>) {
    let Some(arr) = node.get("entries").and_then(|v| v.as_array()) else {
        return;
    };
    for entry in arr {
        if entry.is_null() {
            continue;
        }
        // Flatten nested playlists / channel tabs recursively
        if entry.get("entries").and_then(|v| v.as_array()).is_some() {
            collect_playlist_entries(entry, fallback_url, out);
            continue;
        }
        let eid = entry
            .get("id")
            .and_then(|v| v.as_str())
            .unwrap_or_default()
            .to_string();
        let eurl = entry
            .get("url")
            .and_then(|v| v.as_str())
            .or_else(|| entry.get("webpage_url").and_then(|v| v.as_str()))
            .map(|u| {
                if u.starts_with("http") {
                    u.to_string()
                } else if !eid.is_empty() {
                    format!("https://www.youtube.com/watch?v={eid}")
                } else {
                    fallback_url.to_string()
                }
            })
            .unwrap_or_else(|| {
                if !eid.is_empty() {
                    format!("https://www.youtube.com/watch?v={eid}")
                } else {
                    fallback_url.to_string()
                }
            });

        let etitle = entry
            .get("title")
            .and_then(|v| v.as_str())
            .unwrap_or(pick("Untitled Media", "İsimsiz Medya"))
            .to_string();
        if etitle == "[Deleted video]" || etitle == "[Private video]" || etitle == "[Unavailable video]" {
            continue;
        }
        let euploader = entry
            .get("uploader")
            .or_else(|| entry.get("channel"))
            .or_else(|| entry.get("artist"))
            .and_then(|v| v.as_str())
            .unwrap_or(pick("Unknown Channel", "Bilinmeyen Kanal"))
            .to_string();
        let eduration = entry.get("duration").and_then(|v| v.as_f64());
        let ethumb = pick_best_thumbnail(entry).or_else(|| {
            if !eid.is_empty() && (eurl.contains("youtube.com") || eurl.contains("youtu.be")) {
                Some(format!("https://i.ytimg.com/vi/{eid}/hqdefault.jpg"))
            } else {
                None
            }
        });

        out.push(PlaylistEntry {
            id: if eid.is_empty() {
                format!("item-{}", out.len() + 1)
            } else {
                eid
            },
            url: eurl,
            title: etitle,
            uploader: euploader,
            duration: eduration,
            thumbnail: ethumb,
        });
    }
}

pub fn append_cookies_arg(args: &mut Vec<String>, cookies_browser: &str) {
    let b = cookies_browser.trim();
    if !b.is_empty() && b != "none" {
        args.push("--cookies-from-browser".into());
        args.push(b.to_string());
    }
}

const CHROME_UA: &str = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

fn strip_trailing_id_bracket(title: &str) -> String {
    static RE: OnceLock<Regex> = OnceLock::new();
    let re = RE.get_or_init(|| Regex::new(r"\s*\[[A-Za-z0-9_-]{6,18}\]\s*$").unwrap());
    let cleaned = re.replace(title, "").trim().to_string();
    if cleaned.is_empty() {
        title.to_string()
    } else {
        cleaned
    }
}

/// Fallback universal HTML media extractor when yt-dlp doesn't have a built-in extractor
/// for a site. Scans og:video, <video>/<source>, and inline HLS (.m3u8) / DASH (.mpd) / MP4 URLs.
async fn fallback_html_media_probe(page_url: &str) -> Option<(String, String, Option<String>)> {
    let client = reqwest::Client::builder()
        .user_agent(CHROME_UA)
        .timeout(Duration::from_secs(12))
        .redirect(reqwest::redirect::Policy::limited(6))
        .build()
        .ok()?;

    let resp = client
        .get(page_url)
        .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
        .header("Accept-Language", pick("en-US,en;q=0.9", "tr-TR,tr;q=0.9,en-US;q=0.8,en;q=0.7"))
        .send()
        .await
        .ok()?;
    if !resp.status().is_success() {
        return None;
    }

    let ctype = resp
        .headers()
        .get(reqwest::header::CONTENT_TYPE)
        .and_then(|v| v.to_str().ok())
        .unwrap_or("")
        .to_ascii_lowercase();

    // If the URL itself IS a direct media stream
    if ctype.starts_with("video/")
        || ctype.starts_with("audio/")
        || ctype.contains("mpegurl")
        || ctype.contains("dash+xml")
    {
        return Some((page_url.to_string(), tx!("Direct Media Stream", "Doğrudan Medya Akışı"), None));
    }

    let html = resp.text().await.ok()?;
    let title = Regex::new(r"(?is)<title[^>]*>(.*?)</title>")
        .ok()
        .and_then(|re| re.captures(&html))
        .and_then(|c| c.get(1))
        .map(|m| m.as_str().trim().replace('\n', " "))
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| tx!("Web Media", "Web Medyası"));

    let thumb = Regex::new(r#"(?i)property=["']og:image["'][^>]*content=["']([^"']+)["']"#)
        .ok()
        .and_then(|re| re.captures(&html))
        .and_then(|c| c.get(1))
        .map(|m| m.as_str().to_string());

    // Priority patterns: og:video -> .m3u8 -> .mpd -> .mp4 / .webm / .mp3
    let patterns = [
        r#"(?i)property=["']og:video(?::secure_url|:url)?["'][^>]*content=["'](https?://[^"']+)["']"#,
        r#"(?i)name=["']twitter:player:stream["'][^>]*content=["'](https?://[^"']+)["']"#,
        r#"(?i)(https?://[^\s"'<>\\]+\.m3u8(?:\?[^\s"'<>\\]*)?)"#,
        r#"(?i)(https?://[^\s"'<>\\]+\.mpd(?:\?[^\s"'<>\\]*)?)"#,
        r#"(?i)(https?://[^\s"'<>\\]+\.mp4(?:\?[^\s"'<>\\]*)?)"#,
        r#"(?i)(https?://[^\s"'<>\\]+\.webm(?:\?[^\s"'<>\\]*)?)"#,
        r#"(?i)(https?://[^\s"'<>\\]+\.mp3(?:\?[^\s"'<>\\]*)?)"#,
    ];

    // Also unescape JSON-escaped slashes (`https:\/\/...`) found in inline player scripts
    let unescaped = html.replace(r"\/", "/");
    for pat in patterns {
        if let Ok(re) = Regex::new(pat) {
            for cap in re.captures_iter(&unescaped) {
                if let Some(m) = cap.get(1) {
                    let candidate = m.as_str().replace("&amp;", "&");
                    let low = candidate.to_ascii_lowercase();
                    if low.contains("preview") && low.contains("thumb") {
                        continue;
                    }
                    return Some((candidate, title, thumb));
                }
            }
        }
    }

    None
}

pub async fn inspect_url(
    app: &AppHandle,
    url: &str,
    allow_playlist: bool,
    cookies_browser: &str,
    referer: Option<&str>,
) -> Result<MediaInfo, String> {
    inspect_url_inner(app, url, allow_playlist, cookies_browser, referer, 0).await
}

fn inspect_url_inner<'a>(
    app: &'a AppHandle,
    url: &'a str,
    allow_playlist: bool,
    cookies_browser: &'a str,
    referer: Option<&'a str>,
    depth: u8,
) -> std::pin::Pin<Box<dyn std::future::Future<Output = Result<MediaInfo, String>> + Send + 'a>> {
    Box::pin(async move {
    if depth == 0 {
        if let Some(list) = crate::catalog::read(url).await {
            return inspect_song_list(app, url, list?, cookies_browser).await;
        }
    }
    let yt_dlp = ensure_yt_dlp(app)
        .await
        .ok_or_else(|| tx!("Couldn't download the yt-dlp engine. Check your internet connection and try again, or download it in Settings > Ciel Engine.", "yt-dlp motoru indirilemedi. İnternet bağlantını kontrol edip tekrar dene ya da Ayarlar > Motor'dan indir."))?;

    let playlist_mode = allow_playlist || is_explicit_playlist_url(url);

    let build_args = |use_cookies: bool| -> Vec<String> {
        let mut args: Vec<String> = vec![
            "--dump-single-json".into(),
            "--no-warnings".into(),
            "--geo-bypass".into(),
            "--user-agent".into(),
            CHROME_UA.into(),
            "--socket-timeout".into(),
            "30".into(),
        ];
        if let Some(rf) = referer.map(str::trim).filter(|s| !s.is_empty()) {
            args.push("--referer".into());
            args.push(rf.to_string());
        }
        append_js_runtime_arg(&mut args);
        if use_cookies {
            append_cookies_arg(&mut args, cookies_browser);
        }

        if playlist_mode {
            args.push("--yes-playlist".into());
            args.push("--flat-playlist".into());
            args.push("--ignore-errors".into());
        } else {
            args.push("--no-playlist".into());
        }
        args
    };

    let has_cookies = !cookies_browser.trim().is_empty() && cookies_browser.trim() != "none";
    let mut output = run_yt_dlp(&yt_dlp, build_args(has_cookies), url)
        .await
        .map_err(|e| tx!("Couldn't run the media engine: {e}", "Medya analiz motoru çalıştırılamadı: {e}"))?;

    // If cookies failed (e.g. locked browser profile) and stdout is empty, retry cleanly without cookies
    if !output.status.success() && has_cookies && output.stdout.is_empty() {
        output = run_yt_dlp(&yt_dlp, build_args(false), url)
            .await
            .map_err(|e| tx!("Couldn't run the media engine: {e}", "Medya analiz motoru çalıştırılamadı: {e}"))?;
    }

    // Universal HTML Media Fallback when yt-dlp doesn't support a site directly!
    if output.stdout.is_empty() && !output.status.success() {
        if depth == 0 {
            if let Some(list) = crate::catalog::read_page(url).await {
                return inspect_song_list(app, url, list, cookies_browser).await;
            }
            if let Some((direct_media, fallback_title, fallback_thumb)) =
                fallback_html_media_probe(url).await
            {
                if direct_media != url {
                    if let Ok(mut info) = inspect_url_inner(
                        app,
                        &direct_media,
                        false,
                        cookies_browser,
                        Some(url),
                        1,
                    )
                    .await
                    {
                        if info.title == pick("Untitled Media", "İsimsiz Medya") || info.title.is_empty() {
                            info.title = fallback_title;
                        }
                        if info.thumbnail.is_none() {
                            info.thumbnail = fallback_thumb;
                        }
                        info.referer = Some(url.to_string());
                        return Ok(info);
                    }
                }
                // Even if yt-dlp couldn't inspect the raw stream metadata, return a direct downloadable MediaInfo!
                let host = tauri::Url::parse(url)
                    .ok()
                    .and_then(|u| u.host_str().map(|h| h.to_string()))
                    .unwrap_or_else(|| "Web".to_string());
                return Ok(MediaInfo {
                    id: Uuid::new_v4().to_string(),
                    url: direct_media,
                    title: fallback_title,
                    uploader: host,
                    duration: None,
                    thumbnail: fallback_thumb,
                    view_count: None,
                    upload_date: None,
                    description: None,
                    extractor: tx!("Universal Web Catcher", "Evrensel Web Yakalayıcı"),
                    is_playlist: false,
                    playlist_count: 0,
                    entries: vec![],
                    video_formats: vec![VideoFormatOption {
                        format_id: "best".into(),
                        quality_label: tx!("Best Available Quality", "En İyi Mevcut Kalite"),
                        height: 1080,
                        width: 1920,
                        fps: None,
                        ext: "mp4".into(),
                        vcodec: "auto".into(),
                        acodec: "auto".into(),
                        has_audio: true,
                        filesize_approx: None,
                        tbr: None,
                    }],
                    audio_presets: default_audio_presets(),
                    subtitles: vec![],
                    referer: Some(url.to_string()),
                    missing: vec![],
                    list_cut: false,
                    unchecked: 0,
                });
            }
        }
        let stderr = String::from_utf8_lossy(&output.stderr).trim().to_string();
        return Err(humanize_yt_dlp_error(&stderr));
    }

    let raw = String::from_utf8_lossy(&output.stdout);
    let json: Value = serde_json::from_str(&raw)
        .map_err(|e| tx!("Couldn't read the media data: {e}", "Medya verisi ayrıştırılamadı: {e}"))?;

    let is_playlist = json.get("_type").and_then(|v| v.as_str()) == Some("playlist")
        && json.get("entries").and_then(|v| v.as_array()).is_some();

    let mut entries = Vec::new();
    if is_playlist {
        collect_playlist_entries(&json, url, &mut entries);
        // Unwrap single-video generic / Facebook / news page wrappers so quality picker shows!
        if !allow_playlist && depth == 0 && entries.len() == 1 {
            let inner_url = entries[0].url.clone();
            if inner_url != url && (inner_url.starts_with("http://") || inner_url.starts_with("https://")) {
                if let Ok(inner_info) =
                    inspect_url_inner(app, &inner_url, false, cookies_browser, Some(url), 1).await
                {
                    return Ok(inner_info);
                }
            }
        }
    }

    // Estimate best audio filesize so video-only formats show realistic merged file sizes
    let mut best_audio_size: u64 = 0;
    let mut best_audio_tbr: f64 = 0.0;
    if let Some(formats) = json.get("formats").and_then(|v| v.as_array()) {
        for f in formats {
            let vcodec = f.get("vcodec").and_then(|v| v.as_str()).unwrap_or("none");
            let acodec = f.get("acodec").and_then(|v| v.as_str()).unwrap_or("none");
            if vcodec == "none" && acodec != "none" {
                let abr = f
                    .get("abr")
                    .or_else(|| f.get("tbr"))
                    .and_then(|v| v.as_f64())
                    .unwrap_or(0.0);
                if abr >= best_audio_tbr {
                    best_audio_tbr = abr;
                    best_audio_size = f
                        .get("filesize")
                        .or_else(|| f.get("filesize_approx"))
                        .and_then(|v| v.as_u64())
                        .unwrap_or(best_audio_size);
                }
            }
        }
    }

    let duration_secs = json.get("duration").and_then(|v| v.as_f64());

    // Group video formats by height, picking cleanest codec / highest fps
    let mut by_height: BTreeMap<u32, VideoFormatOption> = BTreeMap::new();
    if let Some(formats) = json.get("formats").and_then(|v| v.as_array()) {
        for f in formats {
            let vcodec = f.get("vcodec").and_then(|v| v.as_str()).unwrap_or("none");
            if vcodec == "none" {
                continue;
            }
            let height = f.get("height").and_then(|v| v.as_u64()).unwrap_or(0) as u32;
            if height < 144 {
                continue;
            }
            let width = f.get("width").and_then(|v| v.as_u64()).unwrap_or(0) as u32;
            let acodec = f.get("acodec").and_then(|v| v.as_str()).unwrap_or("none");
            let has_audio = acodec != "none";
            let ext = f
                .get("ext")
                .and_then(|v| v.as_str())
                .unwrap_or("mp4")
                .to_string();
            let fps = f.get("fps").and_then(|v| v.as_f64());
            let tbr = f
                .get("vbr")
                .or_else(|| f.get("tbr"))
                .and_then(|v| v.as_f64());
            let format_id = f
                .get("format_id")
                .and_then(|v| v.as_str())
                .unwrap_or("")
                .to_string();

            let raw_size = f
                .get("filesize")
                .or_else(|| f.get("filesize_approx"))
                .and_then(|v| v.as_u64())
                .or_else(|| match (tbr, duration_secs) {
                    (Some(b), Some(d)) if b > 0.0 && d > 0.0 => Some(((b * 1000.0 / 8.0) * d) as u64),
                    _ => None,
                });

            let estimated_total = raw_size.map(|sz| {
                if has_audio {
                    sz
                } else {
                    sz.saturating_add(best_audio_size)
                }
            });

            let candidate = VideoFormatOption {
                format_id,
                quality_label: quality_name_for_height(height),
                height,
                width,
                fps,
                ext: ext.clone(),
                vcodec: vcodec.to_string(),
                acodec: acodec.to_string(),
                has_audio,
                filesize_approx: estimated_total,
                tbr,
            };

            let should_replace = match by_height.get(&height) {
                None => true,
                Some(existing) => {
                    let cand_score = (if candidate.ext == "mp4" { 20 } else { 0 })
                        + (if candidate.vcodec.starts_with("avc") { 15 } else { 0 })
                        + (if candidate.fps.unwrap_or(30.0) >= 50.0 { 10 } else { 0 })
                        + (if candidate.tbr.unwrap_or(0.0) > existing.tbr.unwrap_or(0.0) {
                            5
                        } else {
                            0
                        });
                    let exist_score = (if existing.ext == "mp4" { 20 } else { 0 })
                        + (if existing.vcodec.starts_with("avc") { 15 } else { 0 })
                        + (if existing.fps.unwrap_or(30.0) >= 50.0 { 10 } else { 0 });
                    cand_score > exist_score
                }
            };

            if should_replace {
                by_height.insert(height, candidate);
            }
        }
    }

    let mut video_formats: Vec<VideoFormatOption> = by_height.into_values().collect();
    video_formats.sort_by(|a, b| b.height.cmp(&a.height));

    if video_formats.is_empty() {
        video_formats = default_video_formats();
    }

    let subtitles = if is_playlist {
        vec![]
    } else {
        parse_subtitles(&json)
    };

    let title = json
        .get("title")
        .and_then(|v| v.as_str())
        .unwrap_or(pick("Untitled Media", "İsimsiz Medya"))
        .to_string();
    let uploader = json
        .get("uploader")
        .or_else(|| json.get("channel"))
        .or_else(|| json.get("extractor_key"))
        .and_then(|v| v.as_str())
        .unwrap_or(pick("Unknown Source", "Bilinmeyen Kaynak"))
        .to_string();
    let id = json
        .get("id")
        .and_then(|v| v.as_str())
        .unwrap_or("media")
        .to_string();
    let extractor = json
        .get("extractor_key")
        .or_else(|| json.get("extractor"))
        .and_then(|v| v.as_str())
        .unwrap_or("Web")
        .to_string();

    let thumbnail = pick_best_thumbnail(&json)
        .or_else(|| entries.first().and_then(|e| e.thumbnail.clone()));

    Ok(MediaInfo {
        id,
        url: json
            .get("webpage_url")
            .and_then(|v| v.as_str())
            .unwrap_or(url)
            .to_string(),
        title,
        uploader,
        duration: duration_secs,
        thumbnail,
        view_count: json.get("view_count").and_then(|v| v.as_u64()),
        upload_date: json
            .get("upload_date")
            .and_then(|v| v.as_str())
            .map(|s| s.to_string()),
        description: json
            .get("description")
            .and_then(|v| v.as_str())
            .map(|s| s.chars().take(420).collect()),
        extractor,
        is_playlist,
        playlist_count: entries.len(),
        entries,
        video_formats,
        audio_presets: default_audio_presets(),
        subtitles,
        referer: referer.map(|s| s.to_string()),
        missing: vec![],
        list_cut: false,
        unchecked: 0,
    })
    })
}

/// A song or list from a site that locks its audio, with the YouTube version of each song.
async fn inspect_song_list(
    app: &AppHandle,
    url: &str,
    list: SongList,
    cookies_browser: &str,
) -> Result<MediaInfo, String> {
    if list.single {
        let song = list.songs.into_iter().next().expect("a single song");
        let video = crate::catalog::youtube_match(&song).await?;
        let mut info = inspect_url_inner(app, &video.url, false, cookies_browser, None, 1).await?;
        info.title = song.title;
        info.uploader = song.artist;
        info.thumbnail = list.cover.or(info.thumbnail);
        return Ok(info);
    }
    let Matched { entries, missing, unchecked } = crate::catalog::match_all(Some(app), list.songs).await?;
    Ok(MediaInfo {
        id: Uuid::new_v4().to_string(),
        url: url.to_string(),
        title: if list.title.is_empty() { list.site.clone() } else { list.title },
        uploader: if list.owner.is_empty() { list.site.clone() } else { list.owner },
        duration: None,
        thumbnail: list.cover.or_else(|| entries.first().and_then(|e| e.thumbnail.clone())),
        view_count: None,
        upload_date: None,
        description: None,
        extractor: format!("{} → YouTube", list.site),
        is_playlist: true,
        playlist_count: entries.len(),
        entries,
        video_formats: default_video_formats(),
        audio_presets: default_audio_presets(),
        subtitles: vec![],
        referer: None,
        missing,
        list_cut: list.cut,
        unchecked,
    })
}

pub async fn fetch_subtitle_content(
    app: &AppHandle,
    url: &str,
    lang: &str,
    is_auto: bool,
    format: &str,
) -> Result<String, String> {
    let yt_dlp = ensure_yt_dlp(app)
        .await
        .ok_or_else(|| tx!("Couldn't download the yt-dlp engine. Check your internet connection and try again, or download it in Settings > Ciel Engine.", "yt-dlp motoru indirilemedi. İnternet bağlantını kontrol edip tekrar dene ya da Ayarlar > Motor'dan indir."))?;
    let ffmpeg = locate_ffmpeg(app);

    let tmp_dir = std::env::temp_dir().join(format!("tkplay-subs-{}", Uuid::new_v4()));
    tokio::fs::create_dir_all(&tmp_dir)
        .await
        .map_err(|e| tx!("Couldn't create a temporary subtitle folder: {e}", "Geçici altyazı klasörü oluşturulamadı: {e}"))?;

    let convert_target = if format.eq_ignore_ascii_case("vtt") {
        "vtt"
    } else {
        "srt"
    };

    let mut args: Vec<String> = vec![
        "--skip-download".into(),
        "--no-playlist".into(),
        "--no-warnings".into(),
        "--sub-langs".into(),
        lang.to_string(),
        "--convert-subs".into(),
        convert_target.into(),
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

    if is_auto {
        args.push("--write-auto-subs".into());
    } else {
        args.push("--write-subs".into());
    }

    let output = run_yt_dlp(&yt_dlp, args, url)
        .await
        .map_err(|e| tx!("Couldn't get the subtitles: {e}", "Altyazı çekilemedi: {e}"))?;

    let mut found_content: Option<String> = None;
    if let Ok(mut rd) = tokio::fs::read_dir(&tmp_dir).await {
        while let Ok(Some(entry)) = rd.next_entry().await {
            let path = entry.path();
            if path.is_file() {
                if let Ok(bytes) = tokio::fs::read(&path).await {
                    found_content = Some(String::from_utf8_lossy(&bytes).to_string());
                    break;
                }
            }
        }
    }

    let _ = tokio::fs::remove_dir_all(&tmp_dir).await;

    let raw_sub = match found_content {
        Some(text) if !text.trim().is_empty() => text,
        _ => {
            let stderr = String::from_utf8_lossy(&output.stderr).trim().to_string();
            return Err(if stderr.is_empty() {
                tx!("No subtitles to download in '{lang}'.", "'{lang}' dilinde indirilebilir altyazı bulunamadı.")
            } else {
                humanize_yt_dlp_error(&stderr)
            });
        }
    };

    let cues = crate::lyrics::parse_srt_or_vtt(&raw_sub);
    if !cues.is_empty() {
        return if format.eq_ignore_ascii_case("txt") {
            Ok(crate::lyrics::cues_to_plain_text(&cues))
        } else if format.eq_ignore_ascii_case("vtt") {
            Ok(crate::lyrics::cues_to_vtt(&cues))
        } else {
            Ok(crate::lyrics::cues_to_srt(&cues))
        };
    }

    if format.eq_ignore_ascii_case("txt") {
        Ok(srt_to_plain_text(&raw_sub))
    } else {
        Ok(raw_sub)
    }
}

fn srt_to_plain_text(raw: &str) -> String {
    let tag_re = Regex::new(r"<[^>]+>").unwrap();
    let mut lines_out: Vec<String> = Vec::new();
    for line in raw.lines() {
        let trimmed = line.trim();
        if trimmed.is_empty()
            || trimmed == "WEBVTT"
            || trimmed.starts_with("Kind:")
            || trimmed.starts_with("Language:")
            || trimmed.contains("-->")
            || trimmed.chars().all(|c| c.is_ascii_digit())
        {
            continue;
        }
        let cleaned = tag_re.replace_all(trimmed, "").trim().to_string();
        if cleaned.is_empty() {
            continue;
        }
        if lines_out.last().map(|s| s.as_str()) == Some(cleaned.as_str()) {
            continue;
        }
        lines_out.push(cleaned);
    }
    lines_out.join("\n")
}

pub async fn save_subtitle_file(
    title: &str,
    lang: &str,
    format: &str,
    content: &str,
    output_dir: &str,
) -> Result<String, String> {
    tokio::fs::create_dir_all(output_dir)
        .await
        .map_err(|e| tx!("Couldn't create the subtitle folder: {e}", "Altyazı klasörü oluşturulamadı: {e}"))?;

    let safe_title: String = title
        .chars()
        .map(|c| {
            if matches!(c, '<' | '>' | ':' | '"' | '/' | '\\' | '|' | '?' | '*') {
                '_'
            } else {
                c
            }
        })
        .take(120)
        .collect();
    let safe_title = safe_title.trim();
    let safe_title = if safe_title.is_empty() {
        "altyazi"
    } else {
        safe_title
    };

    let ext = match format.to_ascii_lowercase().as_str() {
        "vtt" => "vtt",
        "txt" => "txt",
        _ => "srt",
    };

    let out_path = PathBuf::from(output_dir).join(format!("{safe_title} [{lang}].{ext}"));
    tokio::fs::write(&out_path, content.as_bytes())
        .await
        .map_err(|e| tx!("Couldn't write the subtitle file: {e}", "Altyazı dosyası yazılamadı: {e}"))?;

    Ok(out_path.to_string_lossy().to_string())
}

pub async fn search_media(
    app: &AppHandle,
    query: &str,
    limit: u32,
) -> Result<Vec<SearchResult>, String> {
    let capped = limit.clamp(1, 24);
    if let Some(fast) = crate::youtube_fast::fast_search_youtube(query, capped).await {
        if !fast.is_empty() {
            return Ok(fast);
        }
    }

    let yt_dlp = ensure_yt_dlp(app)
        .await
        .ok_or_else(|| tx!("Couldn't download the yt-dlp engine. Check your internet connection and try again, or download it in Settings > Ciel Engine.", "yt-dlp motoru indirilemedi. İnternet bağlantını kontrol edip tekrar dene ya da Ayarlar > Motor'dan indir."))?;

    let search_spec = format!("ytsearch{capped}:{query}");

    let mut args: Vec<String> = vec![
        "--dump-single-json".into(),
        "--flat-playlist".into(),
        "--no-warnings".into(),
        "--socket-timeout".into(),
        "20".into(),
    ];
    append_js_runtime_arg(&mut args);

    let output = run_yt_dlp(&yt_dlp, args, &search_spec)
        .await
        .map_err(|e| tx!("Couldn't start the search: {e}", "Arama başlatılamadı: {e}"))?;

    if !output.status.success() {
        let stderr = String::from_utf8_lossy(&output.stderr).trim().to_string();
        return Err(humanize_yt_dlp_error(&stderr));
    }

    let raw = String::from_utf8_lossy(&output.stdout);
    let json: Value = serde_json::from_str(&raw)
        .map_err(|e| tx!("Couldn't read the search results: {e}", "Arama sonuçları ayrıştırılamadı: {e}"))?;

    let mut results = Vec::new();
    if let Some(entries) = json.get("entries").and_then(|v| v.as_array()) {
        for item in entries {
            let id = item
                .get("id")
                .and_then(|v| v.as_str())
                .unwrap_or_default()
                .to_string();
            if id.is_empty() {
                continue;
            }
            let url = item
                .get("url")
                .and_then(|v| v.as_str())
                .map(|u| {
                    if u.starts_with("http") {
                        u.to_string()
                    } else {
                        format!("https://www.youtube.com/watch?v={id}")
                    }
                })
                .unwrap_or_else(|| format!("https://www.youtube.com/watch?v={id}"));

            let title = item
                .get("title")
                .and_then(|v| v.as_str())
                .unwrap_or(pick("Untitled Video", "İsimsiz Video"))
                .to_string();
            let uploader = item
                .get("uploader")
                .or_else(|| item.get("channel"))
                .and_then(|v| v.as_str())
                .unwrap_or("YouTube")
                .to_string();
            let duration = item.get("duration").and_then(|v| v.as_f64());
            let view_count = item.get("view_count").and_then(|v| v.as_u64());
            let thumbnail = pick_best_thumbnail(item)
                .or_else(|| Some(format!("https://i.ytimg.com/vi/{id}/hqdefault.jpg")));

            results.push(SearchResult {
                id,
                url,
                title,
                uploader,
                duration,
                thumbnail,
                view_count,
            });
        }
    }

    Ok(results)
}

async fn cached_stream_json(key: &str) -> Option<Value> {
    let cache = stream_cache().read().await;
    let (ts, val) = cache.get(key)?;
    (ts.elapsed() < Duration::from_secs(480)).then(|| val.clone())
}

type StreamGates = tokio::sync::Mutex<HashMap<String, Arc<tokio::sync::Mutex<()>>>>;

async fn fetch_stream_json_cached(
    app: &AppHandle,
    url: &str,
    cookies_browser: &str,
) -> Result<Value, String> {
    let cache_key = format!("{}|{}", url.trim(), cookies_browser.trim());
    if let Some(hit) = cached_stream_json(&cache_key).await {
        return Ok(hit);
    }

    // If a track is clicked while it is being preloaded, the link isn't resolved twice; the first result is awaited.
    static IN_FLIGHT: OnceLock<StreamGates> = OnceLock::new();
    let gate = {
        let mut gates = IN_FLIGHT.get_or_init(Default::default).lock().await;
        gates.retain(|_, g| Arc::strong_count(g) > 1);
        gates.entry(cache_key.clone()).or_default().clone()
    };
    let _guard = gate.lock().await;
    if let Some(hit) = cached_stream_json(&cache_key).await {
        return Ok(hit);
    }

    let yt_dlp = ensure_yt_dlp(app)
        .await
        .ok_or_else(|| tx!("Couldn't download the yt-dlp engine. Check your internet connection and try again, or download it in Settings > Ciel Engine.", "yt-dlp motoru indirilemedi. İnternet bağlantını kontrol edip tekrar dene ya da Ayarlar > Motor'dan indir."))?;

    // For YouTube, the way without a JavaScript engine (about twice as fast) is tried first; if the address is
    // of the kind that gets cut off, or there is an error, the slower but reliable way is used.
    if cookies_browser.trim().is_empty()
        && crate::youtube_fast::extract_youtube_video_id(url).is_some()
    {
        if let Ok(json) = dump_stream_json(&yt_dlp, url, cookies_browser, false).await {
            if streams_past_first_chunk(&json).await {
                store_stream_json(cache_key, &json).await;
                return Ok(json);
            }
        }
    }

    let json = dump_stream_json(&yt_dlp, url, cookies_browser, true).await?;
    store_stream_json(cache_key, &json).await;
    Ok(json)
}

async fn store_stream_json(key: String, json: &Value) {
    let mut cache = stream_cache().write().await;
    if cache.len() > 40 {
        cache.retain(|_, (ts, _)| ts.elapsed() < Duration::from_secs(480));
    }
    cache.insert(key, (Instant::now(), json.clone()));
}

async fn dump_stream_json(
    yt_dlp: &Path,
    url: &str,
    cookies_browser: &str,
    with_js: bool,
) -> Result<Value, String> {
    let mut args: Vec<String> = vec![
        "--dump-single-json".into(),
        "--no-playlist".into(),
        "--no-warnings".into(),
        "--skip-download".into(),
        "--extractor-args".into(),
        "youtube:skip=translated_subs,hls".into(),
        "--socket-timeout".into(),
        "15".into(),
    ];
    if with_js {
        append_js_runtime_arg(&mut args);
    }
    append_cookies_arg(&mut args, cookies_browser);

    let output = run_yt_dlp(yt_dlp, args, url)
        .await
        .map_err(|e| tx!("Couldn't resolve the stream: {e}", "Akış çözümlenemedi: {e}"))?;

    if !output.status.success() {
        let stderr = String::from_utf8_lossy(&output.stderr).trim().to_string();
        return Err(humanize_yt_dlp_error(&stderr));
    }

    serde_json::from_slice(&output.stdout).map_err(|e| tx!("Couldn't read the stream info: {e}", "Akış bilgisi okunamadı: {e}"))
}

/// For some addresses YouTube serves only the first 1 MB (then 403): the song goes silent after a minute.
async fn streams_past_first_chunk(json: &Value) -> bool {
    static CLIENT: OnceLock<reqwest::Client> = OnceLock::new();
    let formats = json.get("formats").and_then(|v| v.as_array());
    let Some(audio) = formats.and_then(|f| best_audio_format(f)) else {
        return false;
    };
    let mut req = CLIENT
        .get_or_init(reqwest::Client::new)
        .get(audio["url"].as_str().unwrap_or_default())
        .timeout(Duration::from_secs(6));
    for (k, v) in format_headers(audio) {
        req = req.header(k, v);
    }
    match req.header("Range", "bytes=1048576-1048576").send().await {
        Ok(resp) => resp.status() != reqwest::StatusCode::FORBIDDEN,
        Err(_) => false,
    }
}

fn format_headers(f: &Value) -> HashMap<String, String> {
    f.get("http_headers")
        .and_then(|x| x.as_object())
        .into_iter()
        .flatten()
        .filter_map(|(k, v)| Some((k.clone(), v.as_str()?.to_string())))
        .collect()
}

fn best_audio_format(formats: &[Value]) -> Option<&Value> {
    formats
        .iter()
        .filter(|f| {
            let vcodec = f.get("vcodec").and_then(|v| v.as_str()).unwrap_or("none");
            let acodec = f.get("acodec").and_then(|v| v.as_str()).unwrap_or("none");
            let proto = f.get("protocol").and_then(|v| v.as_str()).unwrap_or("");
            let has_url = f.get("url").and_then(|v| v.as_str()).is_some();
            vcodec == "none"
                && acodec != "none"
                && has_url
                && !proto.contains("m3u8")
                && !proto.contains("dash")
        })
        .max_by(|a, b| {
            let score = |f: &Value| -> f64 {
                let abr = f.get("abr").or_else(|| f.get("tbr")).and_then(|v| v.as_f64()).unwrap_or(0.0);
                let ext = f.get("ext").and_then(|v| v.as_str()).unwrap_or("");
                let bonus = if ext == "m4a" { 100.0 } else if ext == "webm" { 50.0 } else { 0.0 };
                abr + bonus
            };
            score(a).total_cmp(&score(b))
        })
}

pub async fn prefetch_stream(app: &AppHandle, url: &str, cookies_browser: &str) {
    let _ = fetch_stream_json_cached(app, url, cookies_browser).await;
}

pub async fn resolve_stream(
    app: &AppHandle,
    proxy: &MediaProxy,
    url: &str,
    mode: &str,
    preferred_height: Option<u32>,
    cookies_browser: &str,
) -> Result<ResolvedStream, String> {
    let on_youtube = crate::catalog::youtube_link(url).await.transpose()?;
    let url = on_youtube.as_deref().unwrap_or(url);
    let json = fetch_stream_json_cached(app, url, cookies_browser).await?;

    let title = json
        .get("title")
        .and_then(|v| v.as_str())
        .unwrap_or(pick("Media Stream", "Medya Akışı"))
        .to_string();
    let uploader = json
        .get("uploader")
        .or_else(|| json.get("channel"))
        .and_then(|v| v.as_str())
        .unwrap_or(pick("Unknown", "Bilinmeyen"))
        .to_string();
    let thumbnail = pick_best_thumbnail(&json);
    let duration = json.get("duration").and_then(|v| v.as_f64());

    let formats = json
        .get("formats")
        .and_then(|v| v.as_array())
        .cloned()
        .unwrap_or_default();

    let best_audio = best_audio_format(&formats);

    let mut quality_map: BTreeMap<u32, (&Value, StreamOption)> = BTreeMap::new();
    for f in &formats {
        let vcodec = f.get("vcodec").and_then(|v| v.as_str()).unwrap_or("none");
        let acodec = f.get("acodec").and_then(|v| v.as_str()).unwrap_or("none");
        let ext = f.get("ext").and_then(|v| v.as_str()).unwrap_or("");
        let proto = f.get("protocol").and_then(|v| v.as_str()).unwrap_or("");
        let height = f.get("height").and_then(|v| v.as_u64()).unwrap_or(0) as u32;
        if vcodec == "none"
            || height < 144
            || (ext != "mp4" && ext != "webm")
            || proto.contains("m3u8")
            || f.get("url").and_then(|v| v.as_str()).is_none()
        {
            continue;
        }
        let has_audio = acodec != "none";
        if !has_audio && best_audio.is_none() {
            continue;
        }
        let opt = StreamOption {
            quality_label: format!("{height}p"),
            height,
            ext: ext.to_string(),
            format_id: f
                .get("format_id")
                .and_then(|v| v.as_str())
                .unwrap_or("")
                .to_string(),
            has_audio,
        };

        let replace = match quality_map.get(&height) {
            None => true,
            Some((existing_val, existing_opt)) => {
                let cand_score = (if opt.has_audio { 100 } else { 0 })
                    + (if opt.ext == "mp4" { 30 } else { 0 })
                    + (if vcodec.starts_with("avc") { 20 } else { 0 });
                let ex_vc = existing_val
                    .get("vcodec")
                    .and_then(|v| v.as_str())
                    .unwrap_or("");
                let exist_score = (if existing_opt.has_audio { 100 } else { 0 })
                    + (if existing_opt.ext == "mp4" { 30 } else { 0 })
                    + (if ex_vc.starts_with("avc") { 20 } else { 0 });
                cand_score > exist_score
            }
        };
        if replace {
            quality_map.insert(height, (f, opt));
        }
    }

    let mut available_qualities: Vec<StreamOption> =
        quality_map.values().map(|(_, o)| o.clone()).collect();
    available_qualities.sort_by(|a, b| a.height.cmp(&b.height));

    if mode == "audio" {
        if let Some(af) = best_audio {
            let direct_url = af.get("url").and_then(|v| v.as_str()).unwrap().to_string();
            let headers = format_headers(af);
            let proxy_url = proxy.register_remote(direct_url, headers).await;
            let abr = af.get("abr").and_then(|v| v.as_f64()).unwrap_or(128.0) as u32;
            let ext = af.get("ext").and_then(|v| v.as_str()).unwrap_or("audio");
            return Ok(ResolvedStream {
                title,
                uploader,
                thumbnail,
                duration,
                source_url: url.to_string(),
                quality_label: tx!("Audio Stream · {} {} kbps", "Ses Akışı · {} {} kbps", ext.to_uppercase(), abr),
                media_type: "audio".into(),
                proxy_url,
                audio_proxy_url: None,
                available_qualities,
            });
        }
    }

    // Default: the lowest combined (audio + video) stream, which opens fast; otherwise the best one up to 480p.
    // The user can switch to 720p/1080p/4K with one click (it comes from the cache at once).
    let chosen = if let Some(target_h) = preferred_height {
        quality_map
            .iter()
            .filter(|(h, _)| **h <= target_h)
            .max_by_key(|(h, _)| **h)
            .or_else(|| quality_map.iter().min_by_key(|(h, _)| **h))
            .map(|(_, pair)| pair)
    } else {
        quality_map
            .iter()
            .filter(|(_, (_, opt))| opt.has_audio)
            .min_by_key(|(h, _)| **h)
            .or_else(|| quality_map.range(..=480).next_back())
            .or_else(|| quality_map.iter().next())
            .map(|(_, pair)| pair)
    };

    if let Some((vf, opt)) = chosen {
        let video_url = vf.get("url").and_then(|v| v.as_str()).unwrap().to_string();
        let v_headers = format_headers(vf);
        let proxy_url = proxy.register_remote(video_url, v_headers).await;

        let audio_proxy_url = if !opt.has_audio {
            if let Some(af) = best_audio {
                let a_url = af.get("url").and_then(|v| v.as_str()).unwrap().to_string();
                let a_headers = format_headers(af);
                Some(proxy.register_remote(a_url, a_headers).await)
            } else {
                None
            }
        } else {
            None
        };

        return Ok(ResolvedStream {
            title,
            uploader,
            thumbnail,
            duration,
            source_url: url.to_string(),
            quality_label: opt.quality_label.clone(),
            media_type: "video".into(),
            proxy_url,
            audio_proxy_url,
            available_qualities,
        });
    }

    if let Some(direct) = json.get("url").and_then(|v| v.as_str()) {
        let headers = format_headers(&json);
        let proxy_url = proxy.register_remote(direct.to_string(), headers).await;
        return Ok(ResolvedStream {
            title,
            uploader,
            thumbnail,
            duration,
            source_url: url.to_string(),
            quality_label: tx!("Auto", "Otomatik"),
            media_type: if mode == "audio" { "audio" } else { "video" }.into(),
            proxy_url,
            audio_proxy_url: None,
            available_qualities,
        });
    }

    Err(tx!("No directly playable stream was found for this link. You can download it and play it offline.", "Bu bağlantı için doğrudan oynatılabilir akış bulunamadı. İndirip çevrimdışı oynatmayı deneyebilirsiniz."))
}

pub async fn convert_local_to_audio(
    app: &AppHandle,
    input_path: &str,
    audio_format: &str,
    audio_bitrate: &str,
    output_dir: &str,
) -> Result<LibraryItem, String> {
    let ffmpeg = locate_ffmpeg(app)
        .ok_or_else(|| tx!("FFmpeg wasn't found. It is needed to convert files. To install it, run this in a terminal: winget install Gyan.FFmpeg", "FFmpeg bulunamadı. Dönüştürme işlemi için FFmpeg gereklidir."))?;

    let in_path = PathBuf::from(input_path);
    if !in_path.is_file() {
        return Err(tx!("The chosen file wasn't found.", "Seçilen kaynak dosya bulunamadı."));
    }

    tokio::fs::create_dir_all(output_dir)
        .await
        .map_err(|e| tx!("Couldn't create the target folder: {e}", "Hedef klasör oluşturulamadı: {e}"))?;

    let stem = in_path
        .file_stem()
        .and_then(|s| s.to_str())
        .unwrap_or("converted")
        .to_string();
    let fmt = audio_format.to_ascii_lowercase();
    // If a file with the same name exists, it isn't overwritten; "(1)" is added.
    let out_path =
        crate::browser::unique_download_path(Path::new(output_dir), &format!("{stem}.{fmt}"));

    let mut args: Vec<String> = vec![
        "-y".into(),
        "-i".into(),
        input_path.to_string(),
        "-vn".into(),
    ];

    let bitrate_num = if audio_bitrate == "0" || audio_bitrate.trim().is_empty() {
        "320"
    } else {
        audio_bitrate.trim()
    };

    match fmt.as_str() {
        "mp3" => {
            args.extend([
                "-c:a".into(),
                "libmp3lame".into(),
                "-b:a".into(),
                format!("{bitrate_num}k"),
            ]);
        }
        "m4a" => {
            args.extend([
                "-c:a".into(),
                "aac".into(),
                "-b:a".into(),
                "256k".into(),
            ]);
        }
        "opus" => {
            args.extend([
                "-c:a".into(),
                "libopus".into(),
                "-b:a".into(),
                "192k".into(),
            ]);
        }
        "flac" => {
            args.extend(["-c:a".into(), "flac".into()]);
        }
        "wav" => {
            args.extend(["-c:a".into(), "pcm_s16le".into()]);
        }
        _ => {
            args.extend(["-c:a".into(), "libmp3lame".into(), "-b:a".into(), "320k".into()]);
        }
    }

    args.push(out_path.to_string_lossy().to_string());

    let mut cmd = Command::new(&ffmpeg);
    configure_command(&mut cmd);
    let output = cmd
        .args(&args)
        .output()
        .await
        .map_err(|e| tx!("Couldn't start the FFmpeg conversion: {e}", "FFmpeg dönüştürme başlatılamadı: {e}"))?;

    if !output.status.success() {
        let _ = tokio::fs::remove_file(&out_path).await;
        let stderr = String::from_utf8_lossy(&output.stderr);
        return Err(tx!("Audio conversion failed: {}", "Ses dönüştürme başarısız: {}", stderr.lines().last().unwrap_or("")));
    }

    let file_size = tokio::fs::metadata(&out_path)
        .await
        .map(|m| m.len())
        .unwrap_or(0);

    let quality_label = match fmt.as_str() {
        "flac" => tx!("FLAC · Lossless Hi-Fi", "FLAC · Kayıpsız Hi-Fi"),
        "wav" => tx!("WAV · Uncompressed", "WAV · Sıkıştırmasız"),
        "m4a" => "M4A · 256 kbps".into(),
        "opus" => "OPUS · 192 kbps".into(),
        _ => format!("MP3 · {bitrate_num} kbps"),
    };

    Ok(LibraryItem {
        id: Uuid::new_v4().to_string(),
        title: stem,
        uploader: tx!("Local Converter", "Yerel Dönüştürücü"),
        source_url: String::new(),
        thumbnail: None,
        file_path: out_path.to_string_lossy().to_string(),
        media_type: "audio".into(),
        format: fmt.to_ascii_uppercase(),
        quality_label,
        duration: None,
        file_size,
        is_favorite: false,
        play_count: 0,
        added_at: Utc::now().to_rfc3339(),
    })
}

pub fn humanize_yt_dlp_error(raw: &str) -> String {
    let lower = raw.to_ascii_lowercase();
    if lower.contains("private video") {
        return tx!("This video is private and can't be opened.", "Bu video gizli (Private) olarak ayarlanmış, erişilemiyor.");
    }
    if lower.contains("unable to download video subtitles")
        || (lower.contains("subtitles") && lower.contains("429"))
    {
        return tx!("YouTube is limiting subtitle requests for now (429). You can download without subtitles, or try again later.", "YouTube altyazı isteğini geçici olarak sınırladı (429). Medya altyazısız indirilebilir; biraz sonra tekrar dene.");
    }
    if lower.contains("requested format is not available")
        || lower.contains("only images are available")
    {
        return tx!("YouTube gave no downloadable stream this time. Update yt-dlp in Settings > Ciel Engine and try again.", "YouTube bu oturumda indirilebilir ses/görüntü akışı vermedi. Ayarlar > Motor'dan yt-dlp'yi güncelleyip tekrar dene.");
    }
    if lower.contains("video unavailable")
        || lower.contains("this video is not available")
        || lower.contains("not available in your country")
        || lower.contains("has been removed")
    {
        return tx!("This video was removed or isn't available in your region.", "Bu video kaldırılmış veya bölgenizde kullanılamıyor.");
    }
    if lower.contains("sign in to confirm your age") || lower.contains("age-restricted") {
        return tx!("This content is age-restricted and needs a sign-in, so it couldn't be opened.", "Bu içerik yaş kısıtlamalı, giriş gerektirdiği için doğrudan çekilemedi.");
    }
    if lower.contains("unsupported url") {
        return tx!("This kind of link isn't supported. Paste a valid video or music link.", "Bu bağlantı formatı desteklenmiyor. Geçerli bir video/müzik linki yapıştırın.");
    }
    if is_certificate_error(raw) {
        return tx!("The site's security certificate couldn't be verified. Check your PC's date and time and your antivirus's HTTPS scanning, then try again.", "Sitenin güvenlik sertifikası doğrulanamadı. Bilgisayarın tarih/saatini ve antivirüsün HTTPS taramasını kontrol edip tekrar dene.");
    }
    if lower.contains("timed out") || lower.contains("connection") || lower.contains("getaddrinfo") {
        return tx!("The connection timed out. Check your internet and try again.", "İnternet bağlantısı zaman aşımına uğradı. Bağlantınızı kontrol edip tekrar deneyin.");
    }
    if lower.contains("http error 403") || lower.contains("returned 403") || lower.contains("429") {
        return tx!("The site is blocking access for now (403/429). Update the yt-dlp engine in Settings and try again.", "Site geçici erişim kısıtlaması (403/429) uyguladı. Ayarlar'dan yt-dlp motorunu güncelleyip tekrar deneyin.");
    }
    let clean = raw
        .lines()
        .filter(|l| l.contains("ERROR:"))
        .last()
        .unwrap_or(raw)
        .replace("ERROR:", "")
        .trim()
        .to_string();
    if clean.is_empty() {
        tx!("An unknown media engine error occurred.", "Bilinmeyen bir medya motoru hatası oluştu.")
    } else {
        clean
    }
}

pub fn scan_folder_media(folder_path: &str) -> Result<Vec<FolderTrack>, String> {
    let root = PathBuf::from(folder_path);
    if !root.is_dir() {
        return Err(tx!("The chosen folder wasn't found or can't be opened.", "Seçilen klasör bulunamadı veya erişilemiyor."));
    }
    let folder_name = root
        .file_name()
        .and_then(|n| n.to_str())
        .unwrap_or(pick("Folder", "Klasör"))
        .to_string();

    let mut tracks = Vec::new();
    collect_folder_tracks(&root, &folder_name, &mut tracks, 0);
    tracks.sort_by_cached_key(|t| t.title.to_lowercase());
    Ok(tracks)
}

pub fn scan_folder_media_with_label(
    folder_path: &str,
    folder_label: &str,
) -> Result<Vec<FolderTrack>, String> {
    let root = PathBuf::from(folder_path);
    if !root.is_dir() {
        return Ok(Vec::new());
    }
    let mut tracks = Vec::new();
    collect_folder_tracks(&root, folder_label, &mut tracks, 0);
    tracks.sort_by_cached_key(|t| t.title.to_lowercase());
    Ok(tracks)
}

fn collect_folder_tracks(
    dir: &Path,
    folder_label: &str,
    out: &mut Vec<FolderTrack>,
    depth: usize,
) {
    if depth > 4 {
        return;
    }
    let Ok(entries) = std::fs::read_dir(dir) else {
        return;
    };
    for entry in entries.flatten() {
        let path = entry.path();
        // The folder listing already has the type; the disk is only checked again for shortcuts.
        let Ok(kind) = entry.file_type() else {
            continue;
        };
        if kind.is_dir() || (kind.is_symlink() && path.is_dir()) {
            collect_folder_tracks(&path, folder_label, out, depth + 1);
            continue;
        }
        let ext = path
            .extension()
            .and_then(|e| e.to_str())
            .map(|s| s.to_ascii_lowercase())
            .unwrap_or_default();

        let media_type = match ext.as_str() {
            "mp3" | "m4a" | "flac" | "wav" | "ogg" | "opus" | "aac" => "audio",
            "mp4" | "mkv" | "webm" | "mov" | "m4v" => "video",
            _ => continue,
        };

        let file_name = path
            .file_name()
            .and_then(|n| n.to_str())
            .unwrap_or(pick("Media", "Medya"))
            .to_string();
        let raw_title = path
            .file_stem()
            .and_then(|s| s.to_str())
            .unwrap_or(&file_name);
        let title = strip_trailing_id_bracket(raw_title);
        let file_size = entry.metadata().map(|m| m.len()).unwrap_or(0);
        let full_path = path.to_string_lossy().to_string();

        out.push(FolderTrack {
            id: full_path.clone(),
            title,
            file_path: full_path,
            file_name,
            ext: ext.to_ascii_uppercase(),
            media_type: media_type.to_string(),
            file_size,
            folder_name: folder_label.to_string(),
        });
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[tokio::test]
    async fn a_stream_cut_after_the_first_megabyte_is_rejected() {
        let app = axum::Router::new()
            .route("/cut", axum::routing::get(|| async { axum::http::StatusCode::FORBIDDEN }))
            .route("/full", axum::routing::get(|| async { axum::http::StatusCode::PARTIAL_CONTENT }))
            // A song shorter than 1 MB: the server says 416, but the stream is complete anyway.
            .route("/short", axum::routing::get(|| async { axum::http::StatusCode::RANGE_NOT_SATISFIABLE }));
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let base = format!("http://{}", listener.local_addr().unwrap());
        tokio::spawn(async move { axum::serve(listener, app).await });

        for (path, playable) in [("cut", false), ("full", true), ("short", true)] {
            let json = json!({ "formats": [{
                "url": format!("{base}/{path}"), "vcodec": "none", "acodec": "mp4a", "protocol": "https"
            }] });
            assert_eq!(streams_past_first_chunk(&json).await, playable, "{path}");
        }
        assert!(!streams_past_first_chunk(&json!({ "formats": [] })).await);
    }
}
