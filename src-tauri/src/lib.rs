#[macro_use]
mod i18n;
mod browser;
mod catalog;
mod copyright;
mod covers;
mod db;
mod downloader;
mod engine;
mod extensions;
mod lyrics;
mod models;
mod proxy;
mod remote;
pub mod remote_crypto;
mod playlist_sync;
mod shazam;
mod studio;
mod tray;
mod updates;
mod youtube_fast;

use crate::i18n::pick;
use browser::EmbeddedBrowserManager;
use db::Database;
use downloader::DownloadManager;
use models::{
    AppSettings, BrowserExtension, BrowserStateSnapshot, CustomFolderPlaylist,
    DownloadQueueSnapshot, DownloadRequest, DownloadTask, EngineStatus, FolderTrack, LibraryItem,
    LinkedFolder, MediaInfo, OnlinePlaylist, Playlist, ResolvedStream, SearchResult, TrackLyrics,
};
use proxy::MediaProxy;
use std::path::PathBuf;
use std::sync::Arc;
use tauri::{AppHandle, Emitter, Manager, State};

pub struct AppState {
    pub db: Arc<Database>,
    pub downloads: Arc<DownloadManager>,
    pub proxy: MediaProxy,
    pub browser: Arc<EmbeddedBrowserManager>,
}

struct PendingOpenFiles(std::sync::Mutex<Vec<String>>);

fn is_supported_media_file(path: &std::path::Path) -> bool {
    let Some(ext) = path.extension().and_then(|e| e.to_str()) else {
        return false;
    };
    let is_media_ext = matches!(
        ext.to_ascii_lowercase().as_str(),
        "mp4" | "mkv" | "webm" | "mov" | "m4v" | "avi" | "mp3" | "m4a" | "flac" | "wav" | "ogg" | "opus" | "aac"
    );
    is_media_ext && path.is_file()
}

fn extract_media_file_args(args: &[String], cwd: Option<&str>) -> Vec<String> {
    let mut out: Vec<String> = Vec::new();
    for raw in args.iter().skip(1) {
        let trimmed = raw.trim().trim_matches('"');
        if trimmed.is_empty() || trimmed.starts_with('-') {
            continue;
        }
        let mut cand = PathBuf::from(trimmed);
        if !cand.is_absolute() {
            if let Some(base) = cwd.filter(|s| !s.trim().is_empty()) {
                cand = PathBuf::from(base).join(cand);
            }
        }
        if is_supported_media_file(&cand) {
            let final_path = std::fs::canonicalize(&cand)
                .map(|p| {
                    let s = p.to_string_lossy().to_string();
                    s.strip_prefix(r"\\?\").unwrap_or(&s).to_string()
                })
                .unwrap_or_else(|_| cand.to_string_lossy().to_string());
            if !out.contains(&final_path) {
                out.push(final_path);
            }
        }
    }
    out
}

#[tauri::command]
async fn get_engine_status(
    app: AppHandle,
    state: State<'_, AppState>,
) -> Result<EngineStatus, String> {
    let settings = state.db.load_settings();
    Ok(engine::get_engine_status(&app, state.proxy.port, settings.download_dir).await)
}

#[tauri::command]
async fn update_yt_dlp_engine(app: AppHandle) -> Result<String, String> {
    engine::update_yt_dlp(&app).await
}

#[tauri::command]
async fn inspect_url(
    app: AppHandle,
    state: State<'_, AppState>,
    url: String,
    allow_playlist: Option<bool>,
    referer: Option<String>,
) -> Result<MediaInfo, String> {
    let trimmed = url.trim();
    if trimmed.is_empty() {
        return Err(tx!("Enter a valid video or music link.", "Lütfen geçerli bir video veya müzik bağlantısı girin."));
    }
    let settings = state.db.load_settings();
    engine::inspect_url(
        &app,
        trimmed,
        allow_playlist.unwrap_or(false),
        &settings.cookies_browser,
        referer.as_deref(),
    )
    .await
}

#[tauri::command]
async fn search_media(
    app: AppHandle,
    query: String,
    limit: Option<u32>,
) -> Result<Vec<SearchResult>, String> {
    let trimmed = query.trim();
    if trimmed.is_empty() {
        return Ok(vec![]);
    }
    engine::search_media(&app, trimmed, limit.unwrap_or(12)).await
}

#[tauri::command]
async fn resolve_stream(
    app: AppHandle,
    state: State<'_, AppState>,
    url: String,
    mode: String,
    preferred_height: Option<u32>,
) -> Result<ResolvedStream, String> {
    let settings = state.db.load_settings();
    engine::resolve_stream(
        &app,
        &state.proxy,
        url.trim(),
        &mode,
        preferred_height,
        &settings.cookies_browser,
    )
    .await
}

#[tauri::command]
async fn prefetch_stream(app: AppHandle, state: State<'_, AppState>, url: String) -> Result<(), String> {
    let trimmed = url.trim().to_string();
    if trimmed.is_empty() {
        return Ok(());
    }
    let settings = state.db.load_settings();
    tokio::spawn(async move {
        engine::prefetch_stream(&app, &trimmed, &settings.cookies_browser).await;
    });
    Ok(())
}

/// The root, with its secret key, for the addresses of local files and covers.
#[tauri::command]
fn get_media_base(state: State<'_, AppState>) -> String {
    state.proxy.base.clone()
}

#[tauri::command]
fn get_local_media_url(state: State<'_, AppState>, file_path: String) -> String {
    state.proxy.local_url(&file_path)
}

#[tauri::command]
async fn launch_installer_upgrade(
    app: AppHandle,
    installer_path: String,
) -> Result<(), String> {
    let p = PathBuf::from(installer_path.trim());
    if !p.is_file() {
        return Err(tx!("The chosen setup file wasn't found.", "Seçilen kurulum dosyası bulunamadı."));
    }
    let ext = p
        .extension()
        .and_then(|e| e.to_str())
        .unwrap_or("")
        .to_ascii_lowercase();
    if ext != "exe" {
        return Err(tx!("Choose a valid TKPlay setup (.exe) file.", "Lütfen geçerli bir TKPlay kurulum (.exe) dosyası seçin."));
    }
    std::process::Command::new(&p)
        .spawn()
        .map_err(|e| tx!("Couldn't start the update: {e}", "Güncelleme kurulumu başlatılamadı: {e}"))?;

    // Give the installer a brief moment to spawn, then close running TKPlay so files update cleanly
    let app_clone = app.clone();
    tokio::spawn(async move {
        tokio::time::sleep(std::time::Duration::from_millis(450)).await;
        app_clone.exit(0);
    });
    Ok(())
}

#[tauri::command]
async fn backup_database(state: State<'_, AppState>, target_dir: String) -> Result<String, String> {
    let dest_dir = PathBuf::from(target_dir.trim());
    if !dest_dir.is_dir() {
        return Err(tx!("Choose a valid target folder.", "Geçerli bir hedef klasör seçin."));
    }
    let stamp = chrono::Local::now().format("%Y%m%d-%H%M%S");
    let dest = dest_dir.join(format!("tkplay-yedek-{stamp}.db"));
    state.db.backup_to(&dest)?;
    Ok(dest.to_string_lossy().to_string())
}

#[tauri::command]
async fn start_download(
    app: AppHandle,
    state: State<'_, AppState>,
    request: DownloadRequest,
) -> Result<DownloadTask, String> {
    state.downloads.enqueue(app, state.db.clone(), request).await
}

#[tauri::command]
async fn get_download_snapshot(
    state: State<'_, AppState>,
) -> Result<DownloadQueueSnapshot, String> {
    Ok(state.downloads.snapshot().await)
}

#[tauri::command]
async fn list_downloads(state: State<'_, AppState>) -> Result<Vec<DownloadTask>, String> {
    Ok(state.downloads.list_tasks().await)
}

#[tauri::command]
async fn pause_download(
    app: AppHandle,
    state: State<'_, AppState>,
    task_id: String,
) -> Result<(), String> {
    state.downloads.pause_task(&app, &task_id).await
}

#[tauri::command]
async fn resume_download(
    app: AppHandle,
    state: State<'_, AppState>,
    task_id: String,
) -> Result<(), String> {
    let settings = state.db.load_settings();
    state
        .downloads
        .resume_task(
            app,
            state.db.clone(),
            &task_id,
            settings.max_concurrent_downloads as usize,
        )
        .await
}

#[tauri::command]
async fn retry_download(
    app: AppHandle,
    state: State<'_, AppState>,
    task_id: String,
) -> Result<(), String> {
    state.downloads.retry_task(app, state.db.clone(), &task_id).await
}

#[tauri::command]
async fn pause_all_downloads(
    app: AppHandle,
    state: State<'_, AppState>,
) -> Result<DownloadQueueSnapshot, String> {
    state.downloads.pause_all(&app).await
}

#[tauri::command]
async fn resume_all_downloads(
    app: AppHandle,
    state: State<'_, AppState>,
) -> Result<DownloadQueueSnapshot, String> {
    let settings = state.db.load_settings();
    state
        .downloads
        .resume_all(app, state.db.clone(), settings.max_concurrent_downloads as usize)
        .await
}

#[tauri::command]
async fn cancel_download(
    app: AppHandle,
    state: State<'_, AppState>,
    task_id: String,
) -> Result<DownloadQueueSnapshot, String> {
    state
        .downloads
        .remove_tasks(&app, state.db.clone(), vec![task_id])
        .await
}

#[tauri::command]
async fn remove_downloads(
    app: AppHandle,
    state: State<'_, AppState>,
    task_ids: Vec<String>,
) -> Result<DownloadQueueSnapshot, String> {
    state
        .downloads
        .remove_tasks(&app, state.db.clone(), task_ids)
        .await
}

#[tauri::command]
async fn clear_finished_downloads(
    app: AppHandle,
    state: State<'_, AppState>,
) -> Result<DownloadQueueSnapshot, String> {
    Ok(state.downloads.clear_finished(&app).await)
}

#[tauri::command]
async fn convert_local_to_audio(
    app: AppHandle,
    state: State<'_, AppState>,
    input_path: String,
    audio_format: String,
    audio_bitrate: String,
    output_dir: Option<String>,
) -> Result<LibraryItem, String> {
    let settings = state.db.load_settings();
    let target_dir = output_dir
        .filter(|s| !s.trim().is_empty())
        .unwrap_or(settings.download_dir);
    let item = engine::convert_local_to_audio(
        &app,
        input_path.trim(),
        audio_format.trim(),
        audio_bitrate.trim(),
        &target_dir,
    )
    .await?;
    let _ = state.db.upsert_library_item(&item);
    let _ = app.emit("library-updated", &item);
    Ok(item)
}

#[tauri::command]
async fn fetch_subtitle_content(
    app: AppHandle,
    url: String,
    lang: String,
    is_auto: bool,
    format: String,
) -> Result<String, String> {
    engine::fetch_subtitle_content(&app, url.trim(), lang.trim(), is_auto, format.trim()).await
}

#[tauri::command]
async fn export_subtitle_file(
    state: State<'_, AppState>,
    title: String,
    lang: String,
    format: String,
    content: String,
    output_dir: Option<String>,
) -> Result<String, String> {
    let settings = state.db.load_settings();
    let dir = output_dir
        .filter(|s| !s.trim().is_empty())
        .unwrap_or(settings.download_dir);
    engine::save_subtitle_file(&title, &lang, &format, &content, &dir).await
}

#[tauri::command]
async fn save_covers(
    app: AppHandle,
    state: State<'_, AppState>,
    items: Vec<covers::CoverRequest>,
    list_name: Option<String>,
) -> Result<covers::CoverResult, String> {
    let settings = state.db.load_settings();
    covers::save(&app, items, &settings.download_dir, list_name.as_deref(), &settings.cookies_browser).await
}

#[tauri::command]
async fn fetch_track_lyrics(
    app: AppHandle,
    file_path: Option<String>,
    source_url: Option<String>,
    title: String,
    artist: String,
    duration: Option<f64>,
    force_online: Option<bool>,
    custom_query: Option<String>,
) -> Result<TrackLyrics, String> {
    lyrics::fetch_track_lyrics(
        &app,
        file_path.as_deref(),
        source_url.as_deref(),
        &title,
        &artist,
        duration,
        force_online.unwrap_or(false),
        custom_query.as_deref(),
    )
    .await
}

#[tauri::command]
async fn save_track_lyrics_sidecar(
    file_path: String,
    raw_lrc: String,
) -> Result<String, String> {
    lyrics::save_sidecar_lrc(file_path.trim(), &raw_lrc).await
}

#[tauri::command]
async fn browser_create_tab(
    app: AppHandle,
    state: State<'_, AppState>,
    url: String,
    incognito: Option<bool>,
    search_engine: Option<String>,
) -> Result<BrowserStateSnapshot, String> {
    let browser = state.browser.clone();
    let db = state.db.clone();
    let inc = incognito.unwrap_or(false);
    let eng = search_engine.unwrap_or_else(|| "google".to_string());
    tokio::task::spawn_blocking(move || browser.create_tab(&app, &db, &url, inc, &eng))
        .await
        .map_err(|e| e.to_string())?
}

#[tauri::command]
async fn browser_switch_tab(
    app: AppHandle,
    state: State<'_, AppState>,
    tab_id: String,
) -> Result<BrowserStateSnapshot, String> {
    let browser = state.browser.clone();
    tokio::task::spawn_blocking(move || browser.switch_tab(&app, &tab_id))
        .await
        .map_err(|e| e.to_string())?
}

#[tauri::command]
async fn browser_close_tab(
    app: AppHandle,
    state: State<'_, AppState>,
    tab_id: String,
) -> Result<BrowserStateSnapshot, String> {
    let browser = state.browser.clone();
    tokio::task::spawn_blocking(move || browser.close_tab(&app, &tab_id))
        .await
        .map_err(|e| e.to_string())?
}

#[tauri::command]
async fn browser_navigate_tab(
    app: AppHandle,
    state: State<'_, AppState>,
    tab_id: String,
    url: String,
    search_engine: Option<String>,
) -> Result<BrowserStateSnapshot, String> {
    let browser = state.browser.clone();
    let db = state.db.clone();
    let eng = search_engine.unwrap_or_else(|| "google".to_string());
    tokio::task::spawn_blocking(move || browser.navigate_tab(&app, &db, &tab_id, &url, &eng))
        .await
        .map_err(|e| e.to_string())?
}

#[tauri::command]
async fn browser_tab_control(
    app: AppHandle,
    state: State<'_, AppState>,
    tab_id: String,
    action: String,
) -> Result<(), String> {
    let browser = state.browser.clone();
    tokio::task::spawn_blocking(move || browser.tab_control(&app, &tab_id, &action))
        .await
        .map_err(|e| e.to_string())?
}

#[tauri::command]
async fn browser_set_bounds(
    app: AppHandle,
    state: State<'_, AppState>,
    x: f64,
    y: f64,
    width: f64,
    height: f64,
    visible: bool,
) -> Result<(), String> {
    let browser = state.browser.clone();
    tokio::task::spawn_blocking(move || browser.set_bounds(&app, x, y, width, height, visible))
        .await
        .map_err(|e| e.to_string())?
}

#[tauri::command]
async fn browser_get_state(state: State<'_, AppState>) -> Result<BrowserStateSnapshot, String> {
    Ok(state.browser.snapshot())
}

#[tauri::command]
async fn browser_get_active_url(
    app: AppHandle,
    state: State<'_, AppState>,
) -> Result<Option<String>, String> {
    let browser = state.browser.clone();
    tokio::task::spawn_blocking(move || browser.get_active_live_url(&app))
        .await
        .map_err(|e| e.to_string())
}

#[tauri::command]
async fn browser_set_download_dir(
    app: AppHandle,
    state: State<'_, AppState>,
    dir: String,
) -> Result<BrowserStateSnapshot, String> {
    let browser = state.browser.clone();
    let db = state.db.clone();
    tokio::task::spawn_blocking(move || {
        let snap = browser.set_download_dir(&app, &dir)?;
        let _ = db.set_pref("browser_download_dir", dir.trim());
        Ok(snap)
    })
    .await
    .map_err(|e| e.to_string())?
}

#[tauri::command]
async fn browser_clear_file_downloads(
    app: AppHandle,
    state: State<'_, AppState>,
) -> Result<BrowserStateSnapshot, String> {
    let browser = state.browser.clone();
    tokio::task::spawn_blocking(move || browser.clear_browser_downloads(&app))
        .await
        .map_err(|e| e.to_string())
}

#[tauri::command]
async fn browser_reload_with_extensions(
    app: AppHandle,
    state: State<'_, AppState>,
) -> Result<BrowserStateSnapshot, String> {
    let browser = state.browser.clone();
    let db = state.db.clone();
    tokio::task::spawn_blocking(move || browser.reload_active_tab_with_extensions(&app, &db))
        .await
        .map_err(|e| e.to_string())?
}

#[tauri::command]
async fn list_extensions(state: State<'_, AppState>) -> Result<Vec<BrowserExtension>, String> {
    let db = state.db.clone();
    tokio::task::spawn_blocking(move || db.list_extensions())
        .await
        .map_err(|e| e.to_string())?
}

#[tauri::command]
async fn save_custom_extension(
    state: State<'_, AppState>,
    extension: BrowserExtension,
) -> Result<BrowserExtension, String> {
    let db = state.db.clone();
    let browser = state.browser.clone();
    tokio::task::spawn_blocking(move || {
        let saved = db.upsert_extension(&extension)?;
        if saved.id == "ciel-adshield" {
            browser.set_adblock_enabled(saved.enabled);
        }
        Ok(saved)
    })
    .await
    .map_err(|e| e.to_string())?
}

#[tauri::command]
async fn toggle_extension(
    state: State<'_, AppState>,
    id: String,
    enabled: bool,
) -> Result<(), String> {
    let db = state.db.clone();
    let browser = state.browser.clone();
    tokio::task::spawn_blocking(move || {
        db.toggle_extension(&id, enabled)?;
        if id == "ciel-adshield" {
            browser.set_adblock_enabled(enabled);
        }
        Ok(())
    })
    .await
    .map_err(|e| e.to_string())?
}

#[tauri::command]
async fn delete_extension(state: State<'_, AppState>, id: String) -> Result<(), String> {
    let db = state.db.clone();
    tokio::task::spawn_blocking(move || db.delete_extension(&id))
        .await
        .map_err(|e| e.to_string())?
}

#[tauri::command]
async fn import_extension_file(
    state: State<'_, AppState>,
    file_path: String,
) -> Result<BrowserExtension, String> {
    let db = state.db.clone();
    tokio::task::spawn_blocking(move || {
        let ext = extensions::import_extension_file(file_path.trim())?;
        db.upsert_extension(&ext)
    })
    .await
    .map_err(|e| e.to_string())?
}

#[tauri::command]
async fn import_extension_folder(
    state: State<'_, AppState>,
    folder_path: String,
) -> Result<BrowserExtension, String> {
    let db = state.db.clone();
    tokio::task::spawn_blocking(move || {
        let ext = extensions::import_extension_folder(folder_path.trim())?;
        db.upsert_extension(&ext)
    })
    .await
    .map_err(|e| e.to_string())?
}

#[tauri::command]
async fn install_extension_url(
    state: State<'_, AppState>,
    url: String,
) -> Result<BrowserExtension, String> {
    let ext = extensions::install_extension_from_url(url.trim()).await?;
    let db = state.db.clone();
    tokio::task::spawn_blocking(move || db.upsert_extension(&ext))
        .await
        .map_err(|e| e.to_string())?
}

#[tauri::command]
async fn add_linked_folder(
    state: State<'_, AppState>,
    folder_path: String,
    custom_name: Option<String>,
) -> Result<LinkedFolder, String> {
    let db = state.db.clone();
    tokio::task::spawn_blocking(move || {
        let p = PathBuf::from(folder_path.trim());
        if !p.is_dir() {
            return Err(tx!("Choose a valid folder.", "Geçerli bir klasör seçin."));
        }
        let name = custom_name
            .filter(|s| !s.trim().is_empty())
            .unwrap_or_else(|| {
                p.file_name()
                    .and_then(|n| n.to_str())
                    .unwrap_or(pick("Folder", "Klasör"))
                    .to_string()
            });
        let mut folder = db.add_linked_folder(&name, folder_path.trim())?;
        folder.track_count = engine::scan_folder_media(&folder.folder_path)
            .map(|v| v.len())
            .unwrap_or(0);
        Ok(folder)
    })
    .await
    .map_err(|e| e.to_string())?
}

#[tauri::command]
async fn list_linked_folders(state: State<'_, AppState>) -> Result<Vec<LinkedFolder>, String> {
    let db = state.db.clone();
    tokio::task::spawn_blocking(move || {
        let mut folders = db.list_linked_folders()?;
        for f in &mut folders {
            f.track_count = engine::scan_folder_media(&f.folder_path)
                .map(|v| v.len())
                .unwrap_or(0);
        }
        Ok(folders)
    })
    .await
    .map_err(|e| e.to_string())?
}

#[tauri::command]
async fn remove_linked_folder(state: State<'_, AppState>, id: String) -> Result<(), String> {
    let db = state.db.clone();
    tokio::task::spawn_blocking(move || db.remove_linked_folder(&id))
        .await
        .map_err(|e| e.to_string())?
}

#[tauri::command]
async fn scan_folder_media(folder_path: String) -> Result<Vec<FolderTrack>, String> {
    tokio::task::spawn_blocking(move || engine::scan_folder_media(folder_path.trim()))
        .await
        .map_err(|e| e.to_string())?
}

#[tauri::command]
async fn scan_all_linked_folders(state: State<'_, AppState>) -> Result<Vec<FolderTrack>, String> {
    let db = state.db.clone();
    tokio::task::spawn_blocking(move || {
        let folders = db.list_linked_folders()?;
        let mut all = Vec::new();
        let mut seen = std::collections::HashSet::new();
        for f in folders {
            if let Ok(tracks) = engine::scan_folder_media_with_label(&f.folder_path, &f.name) {
                for t in tracks {
                    if seen.insert(t.file_path.to_lowercase()) {
                        all.push(t);
                    }
                }
            }
        }
        all.sort_by_cached_key(|t| t.title.to_lowercase());
        Ok(all)
    })
    .await
    .map_err(|e| e.to_string())?
}

#[tauri::command]
async fn list_custom_playlists(
    state: State<'_, AppState>,
) -> Result<Vec<CustomFolderPlaylist>, String> {
    let db = state.db.clone();
    tokio::task::spawn_blocking(move || db.list_custom_playlists())
        .await
        .map_err(|e| e.to_string())?
}

#[tauri::command]
async fn create_custom_playlist(
    state: State<'_, AppState>,
    name: String,
) -> Result<CustomFolderPlaylist, String> {
    let db = state.db.clone();
    tokio::task::spawn_blocking(move || db.create_custom_playlist(&name))
        .await
        .map_err(|e| e.to_string())?
}

#[tauri::command]
async fn delete_custom_playlist(state: State<'_, AppState>, id: String) -> Result<(), String> {
    let db = state.db.clone();
    tokio::task::spawn_blocking(move || db.delete_custom_playlist(&id))
        .await
        .map_err(|e| e.to_string())?
}

#[tauri::command]
async fn add_tracks_to_custom_playlist(
    state: State<'_, AppState>,
    playlist_id: String,
    tracks: Vec<FolderTrack>,
) -> Result<usize, String> {
    let db = state.db.clone();
    tokio::task::spawn_blocking(move || db.add_tracks_to_custom_playlist(&playlist_id, &tracks))
        .await
        .map_err(|e| e.to_string())?
}

#[tauri::command]
async fn remove_track_from_custom_playlist(
    state: State<'_, AppState>,
    playlist_id: String,
    file_path: String,
) -> Result<(), String> {
    let db = state.db.clone();
    tokio::task::spawn_blocking(move || db.remove_track_from_custom_playlist(&playlist_id, &file_path))
        .await
        .map_err(|e| e.to_string())?
}

#[tauri::command]
async fn get_custom_playlist_tracks(
    state: State<'_, AppState>,
    playlist_id: String,
) -> Result<Vec<FolderTrack>, String> {
    let db = state.db.clone();
    tokio::task::spawn_blocking(move || db.get_custom_playlist_tracks(&playlist_id))
        .await
        .map_err(|e| e.to_string())?
}

#[tauri::command(async)]
fn save_online_playlist(
    state: State<'_, AppState>,
    name: String,
    url: String,
    thumbnail: Option<String>,
    track_count: usize,
) -> Result<OnlinePlaylist, String> {
    state
        .db
        .save_online_playlist(name.trim(), url.trim(), thumbnail.as_deref(), track_count)
}

#[tauri::command(async)]
fn list_online_playlists(state: State<'_, AppState>) -> Result<Vec<OnlinePlaylist>, String> {
    state.db.list_online_playlists()
}

#[tauri::command(async)]
fn delete_online_playlist(state: State<'_, AppState>, id: String) -> Result<(), String> {
    state.db.delete_online_playlist(&id)
}

#[tauri::command(async)]
fn list_library(state: State<'_, AppState>) -> Result<Vec<LibraryItem>, String> {
    state.db.list_library()
}

#[tauri::command(async)]
fn toggle_favorite(state: State<'_, AppState>, id: String) -> Result<bool, String> {
    state.db.toggle_favorite(&id)
}

#[tauri::command(async)]
fn increment_play_count(state: State<'_, AppState>, id: String) -> Result<(), String> {
    state.db.increment_play_count(&id)
}

#[tauri::command(async)]
fn delete_library_item(
    state: State<'_, AppState>,
    id: String,
    delete_file: bool,
) -> Result<(), String> {
    state.db.delete_library_item(&id, delete_file)
}

#[tauri::command(async)]
fn list_playlists(state: State<'_, AppState>) -> Result<Vec<Playlist>, String> {
    state.db.list_playlists()
}

#[tauri::command(async)]
fn create_playlist(
    state: State<'_, AppState>,
    name: String,
    description: Option<String>,
) -> Result<Playlist, String> {
    let clean = name.trim();
    if clean.is_empty() {
        return Err(tx!("The playlist name can't be empty.", "Çalma listesi adı boş olamaz."));
    }
    state
        .db
        .create_playlist(clean, description.as_deref().unwrap_or(""))
}

#[tauri::command(async)]
fn add_to_playlist(
    state: State<'_, AppState>,
    playlist_id: String,
    library_id: String,
) -> Result<(), String> {
    state.db.add_to_playlist(&playlist_id, &library_id)
}

#[tauri::command(async)]
fn remove_from_playlist(
    state: State<'_, AppState>,
    playlist_id: String,
    library_id: String,
) -> Result<(), String> {
    state.db.remove_from_playlist(&playlist_id, &library_id)
}

#[tauri::command(async)]
fn delete_playlist(state: State<'_, AppState>, playlist_id: String) -> Result<(), String> {
    state.db.delete_playlist(&playlist_id)
}

#[tauri::command(async)]
fn get_playlist_items(
    state: State<'_, AppState>,
    playlist_id: String,
) -> Result<Vec<LibraryItem>, String> {
    state.db.get_playlist_items(&playlist_id)
}

/// Finds which tracks of a playlist are already downloaded, so that only the
/// missing ones are queued when the playlist is downloaded again.
#[tauri::command]
async fn check_playlist_downloads(
    state: State<'_, AppState>,
    entries: Vec<playlist_sync::SyncEntry>,
    mode: String,
    playlist_name: Option<String>,
    output_dir: Option<String>,
) -> Result<Vec<playlist_sync::SyncStatus>, String> {
    let settings = state.db.load_settings();
    let base = output_dir
        .filter(|s| !s.trim().is_empty())
        .unwrap_or(settings.download_dir);
    let base = PathBuf::from(base);
    let mut folders = vec![base.clone()];
    if let Some(name) = playlist_name.as_deref().map(str::trim).filter(|s| !s.is_empty()) {
        folders.insert(0, base.join(downloader::sanitize_folder_name(name)));
    }
    let library = state.db.list_library().unwrap_or_default();
    let tasks = state.downloads.snapshot().await.tasks;
    tauri::async_runtime::spawn_blocking(move || {
        playlist_sync::compare(&entries, &mode, &folders, &library, &tasks)
    })
    .await
    .map_err(|e| e.to_string())
}

#[tauri::command]
async fn remote_update_state(
    remote: State<'_, Arc<remote::RemoteControl>>,
    state: serde_json::Value,
) -> Result<(), String> {
    remote.update_now_playing(state).await;
    Ok(())
}

#[tauri::command]
async fn remote_get_status(
    remote: State<'_, Arc<remote::RemoteControl>>,
) -> Result<remote::RemoteStatus, String> {
    Ok(remote.status().await)
}

/// Sets the connection password (only a value derived with Argon2id is stored).
#[tauri::command]
async fn remote_set_password(
    app: AppHandle,
    remote: State<'_, Arc<remote::RemoteControl>>,
    password: String,
) -> Result<(), String> {
    remote.set_password(password).await?;
    // If this is the first password and the remote control is on, start the server now.
    let settings = app.state::<AppState>().db.load_settings();
    remote.apply(settings.remote_enabled, settings.remote_port).await;
    Ok(())
}

#[tauri::command]
async fn remote_revoke_device(
    remote: State<'_, Arc<remote::RemoteControl>>,
    id: String,
) -> Result<(), String> {
    remote.revoke_device(&id).await;
    Ok(())
}

#[tauri::command]
async fn remote_revoke_all(remote: State<'_, Arc<remote::RemoteControl>>) -> Result<(), String> {
    remote.revoke_all().await;
    Ok(())
}

#[tauri::command(async)]
fn get_settings(state: State<'_, AppState>) -> AppSettings {
    state.db.load_settings()
}

/// "en" or "tr": what the interface should use right now.
#[tauri::command]
fn get_language() -> &'static str {
    i18n::pick("en", "tr")
}

#[tauri::command]
async fn save_settings(
    app: AppHandle,
    state: State<'_, AppState>,
    settings: AppSettings,
) -> Result<(), String> {
    state.db.save_settings(&settings)?;
    let was_turkish = i18n::is_turkish();
    i18n::set_language(&settings.language);
    if i18n::is_turkish() != was_turkish {
        state.db.seed_builtin_extensions(&extensions::builtin_extensions())?;
        let _ = tray::translate_menu(&app);
    }
    if let Some(prefs) = app.try_state::<tray::TrayPrefs>() {
        prefs.update(settings.close_to_tray, settings.minimize_to_tray);
    }
    if let Some(remote) = app.try_state::<Arc<remote::RemoteControl>>() {
        remote.apply(settings.remote_enabled, settings.remote_port).await;
    }
    state
        .downloads
        .set_max_concurrent(&app, state.db.clone(), settings.max_concurrent_downloads as usize)
        .await;
    Ok(())
}

#[tauri::command(async)]
fn reveal_in_folder(path: String) -> Result<(), String> {
    let p = PathBuf::from(&path);
    #[cfg(windows)]
    {
        if p.is_file() {
            std::process::Command::new("explorer")
                .args(["/select,", &path])
                .spawn()
                .map_err(|e| e.to_string())?;
        } else if p.is_dir() {
            std::process::Command::new("explorer")
                .arg(&path)
                .spawn()
                .map_err(|e| e.to_string())?;
        }
    }
    #[cfg(not(windows))]
    {
        let target = if p.is_file() {
            p.parent().unwrap_or(&p).to_path_buf()
        } else {
            p
        };
        let _ = std::process::Command::new("xdg-open").arg(target).spawn();
    }
    Ok(())
}

#[tauri::command]
async fn recognize_audio_pcm(
    pcm_base64: String,
    sample_rate: Option<u32>,
    session_id: Option<String>,
) -> Result<shazam::RecognizedTrack, String> {
    shazam::recognize_pcm_base64(&pcm_base64, sample_rate, session_id.as_deref()).await
}

#[tauri::command]
async fn recognize_system_audio() -> Result<shazam::RecognizedTrack, String> {
    shazam::recognize_system_audio().await
}

#[tauri::command]
async fn recognize_media_file(
    app: AppHandle,
    file_path: String,
) -> Result<shazam::RecognizedTrack, String> {
    shazam::recognize_file(&app, &file_path).await
}

#[tauri::command]
async fn analyze_copyright(
    app: AppHandle,
    file_path: String,
) -> Result<copyright::CopyrightReport, String> {
    let track = shazam::recognize_file(&app, &file_path).await?;
    Ok(copyright::analyze(track).await)
}

#[tauri::command]
async fn studio_open(app: AppHandle, file_path: String) -> Result<studio::StudioAnalysis, String> {
    studio::open(&app, &file_path).await
}

#[tauri::command]
async fn studio_preview(
    app: AppHandle,
    params: Option<studio::StudioParams>,
    start: f32,
    length: f32,
) -> Result<String, String> {
    studio::preview(&app, params, start, length).await
}

#[tauri::command]
async fn studio_export(
    app: AppHandle,
    params: studio::StudioParams,
    output_path: String,
) -> Result<(), String> {
    studio::export(&app, params, &output_path).await
}

#[tauri::command]
fn take_pending_open_files(state: State<'_, PendingOpenFiles>) -> Vec<String> {
    state
        .0
        .lock()
        .map(|mut guard| std::mem::take(&mut *guard))
        .unwrap_or_default()
}

#[tauri::command]
fn open_windows_default_apps() -> Result<(), String> {
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        const CREATE_NO_WINDOW: u32 = 0x0800_0000;
        std::process::Command::new("cmd")
            .args(["/C", "start", "ms-settings:defaultapps"])
            .creation_flags(CREATE_NO_WINDOW)
            .spawn()
            .map_err(|e| tx!("Couldn't open the Windows settings: {e}", "Windows ayarları açılamadı: {e}"))?;
    }
    Ok(())
}

#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    tauri::Builder::default()
        // Single instance: clicking the shortcut or a media file while TKPlay is in the tray doesn't open a second copy;
        // the window comes back from the tray and the newly opened media file goes to the player.
        .plugin(tauri_plugin_single_instance::init(|app, args, cwd| {
            tray::show_from_tray(app);
            let files = extract_media_file_args(&args, Some(&cwd));
            if !files.is_empty() {
                let _ = app.emit("open-media-files", files);
            }
        }))
        .plugin(tauri_plugin_dialog::init())
        .plugin(tauri_plugin_opener::init())
        .setup(|app| {
            let data_dir = app
                .path()
                .app_local_data_dir()
                .unwrap_or_else(|_| PathBuf::from("."));
            catalog::init(data_dir.join("songs.json"));
            app.manage(updates::Updates::new(data_dir.join("updates")));
            let db_path = data_dir.join("tkplay.db");
            let db = Arc::new(Database::new(&db_path).expect("could not open the TKPlay database"));
            db.record_version_and_backup(&db_path, app.package_info().version.to_string().as_str());
            let adblock_on = db
                .list_extensions()
                .unwrap_or_default()
                .iter()
                .any(|e| e.id == "ciel-adshield" && e.enabled);
            let _ = std::fs::remove_dir_all(studio::work_dir(app.handle()));
            let settings = db.load_settings();
            i18n::set_language(&settings.language);
            let _ = db.seed_builtin_extensions(&extensions::builtin_extensions());
            let _ = std::fs::create_dir_all(&settings.download_dir);

            let ffmpeg_path = engine::locate_ffmpeg(app.handle());
            let proxy = tauri::async_runtime::block_on(MediaProxy::start(ffmpeg_path))
                .expect("could not start the TKPlay media server");

            let downloads = Arc::new(DownloadManager::new(
                settings.max_concurrent_downloads as usize,
            ));

            let saved_browser_dl = db.get_pref("browser_download_dir");
            let browser = Arc::new(EmbeddedBrowserManager::new(adblock_on, saved_browser_dl));

            app.manage(tray::TrayPrefs::new(
                settings.close_to_tray,
                settings.minimize_to_tray,
            ));
            let cli_args: Vec<String> = std::env::args().collect();
            let initial_files = extract_media_file_args(&cli_args, None);
            app.manage(PendingOpenFiles(std::sync::Mutex::new(initial_files)));
            app.manage(AppState {
                db,
                downloads,
                proxy,
                browser,
            });

            let remote = remote::RemoteControl::new(
                app.handle().clone(),
                app.state::<AppState>().db.clone(),
                app.state::<AppState>().proxy.clone(),
            );
            app.manage(remote.clone());
            let (remote_on, remote_port) = (settings.remote_enabled, settings.remote_port);
            tauri::async_runtime::spawn(async move {
                remote.apply(remote_on, remote_port).await;
            });

            if let Err(e) = tray::setup(app.handle()) {
                eprintln!("could not create the tray icon: {e}");
            }

            #[cfg(windows)]
            if let Some(main_win) = app.get_webview_window(tray::MAIN_WINDOW) {
                let _ = main_win.with_webview(|pw| {
                    use webview2_com::Microsoft::Web::WebView2::Win32::{
                        COREWEBVIEW2_PERMISSION_KIND_MICROPHONE,
                        COREWEBVIEW2_PERMISSION_STATE_ALLOW,
                    };
                    use webview2_com::PermissionRequestedEventHandler;
                    let controller = pw.controller();
                    unsafe {
                        if let Ok(core) = controller.CoreWebView2() {
                            let mut token: i64 = 0;
                            let handler = PermissionRequestedEventHandler::create(Box::new(
                                |_sender, args| {
                                    if let Some(args) = args {
                                        let mut kind = Default::default();
                                        if args.PermissionKind(&mut kind).is_ok()
                                            && kind == COREWEBVIEW2_PERMISSION_KIND_MICROPHONE
                                        {
                                            let _ = args.SetState(COREWEBVIEW2_PERMISSION_STATE_ALLOW);
                                        }
                                    }
                                    Ok(())
                                },
                            ));
                            let _ = core.add_PermissionRequested(&handler, &mut token);
                        }
                    }
                });
            }

            updates::watch(app.handle().clone());

            // yt-dlp is no longer bundled: if it is missing, download it in the background right away.
            let handle = app.handle().clone();
            tauri::async_runtime::spawn(async move {
                let _ = engine::ensure_yt_dlp(&handle).await;
            });

            Ok(())
        })
        .on_window_event(|window, event| {
            if window.label() != tray::MAIN_WINDOW {
                return;
            }
            let app = window.app_handle();
            let Some(prefs) = app.try_state::<tray::TrayPrefs>() else {
                return;
            };
            use std::sync::atomic::Ordering;
            match event {
                tauri::WindowEvent::CloseRequested { api, .. } => {
                    if prefs.close_to_tray.load(Ordering::Relaxed) {
                        api.prevent_close();
                        tray::hide_to_tray(app);
                    }
                }
                tauri::WindowEvent::Resized(_) => {
                    if !prefs.hidden.load(Ordering::Relaxed) {
                        let minimized = window.is_minimized().unwrap_or(false);
                        if minimized && prefs.minimize_to_tray.load(Ordering::Relaxed) {
                            tray::hide_to_tray(app);
                        } else {
                            tray::set_background_mode(app, minimized);
                        }
                    }
                }
                tauri::WindowEvent::Focused(true) => tray::focused(app),
                _ => {}
            }
        })
        .invoke_handler(tauri::generate_handler![
            get_engine_status,
            update_yt_dlp_engine,
            inspect_url,
            search_media,
            resolve_stream,
            prefetch_stream,
            get_media_base,
            get_local_media_url,
            launch_installer_upgrade,
            updates::get_app_update,
            updates::check_app_update,
            updates::install_app_update,
            backup_database,
            start_download,
            get_download_snapshot,
            list_downloads,
            pause_download,
            resume_download,
            retry_download,
            pause_all_downloads,
            resume_all_downloads,
            cancel_download,
            remove_downloads,
            clear_finished_downloads,
            convert_local_to_audio,
            fetch_subtitle_content,
            export_subtitle_file,
            save_covers,
            fetch_track_lyrics,
            save_track_lyrics_sidecar,
            browser_create_tab,
            browser_switch_tab,
            browser_close_tab,
            browser_navigate_tab,
            browser_tab_control,
            browser_set_bounds,
            browser_get_state,
            browser_get_active_url,
            browser_set_download_dir,
            browser_clear_file_downloads,
            browser_reload_with_extensions,
            list_extensions,
            save_custom_extension,
            toggle_extension,
            delete_extension,
            import_extension_file,
            import_extension_folder,
            install_extension_url,
            add_linked_folder,
            list_linked_folders,
            remove_linked_folder,
            scan_folder_media,
            scan_all_linked_folders,
            list_custom_playlists,
            create_custom_playlist,
            delete_custom_playlist,
            add_tracks_to_custom_playlist,
            remove_track_from_custom_playlist,
            get_custom_playlist_tracks,
            save_online_playlist,
            list_online_playlists,
            delete_online_playlist,
            list_library,
            toggle_favorite,
            increment_play_count,
            delete_library_item,
            list_playlists,
            create_playlist,
            add_to_playlist,
            remove_from_playlist,
            delete_playlist,
            get_playlist_items,
            get_settings,
            save_settings,
            check_playlist_downloads,
            remote_update_state,
            remote_get_status,
            get_language,
            remote_set_password,
            remote_revoke_device,
            remote_revoke_all,
            recognize_audio_pcm,
            recognize_system_audio,
            studio_open,
            studio_preview,
            studio_export,
            recognize_media_file,
            analyze_copyright,
            take_pending_open_files,
            open_windows_default_apps,
            reveal_in_folder,
        ])
        .run(tauri::generate_context!())
        .expect("error while running TKPlay");
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn extract_media_args_filters_flags_and_non_media_files() {
        let tmp = std::env::temp_dir().join(format!("tkplay-arg-test-{}", uuid::Uuid::new_v4()));
        std::fs::create_dir_all(&tmp).unwrap();
        let mp4 = tmp.join("video.MP4");
        let txt = tmp.join("notes.txt");
        std::fs::write(&mp4, b"x").unwrap();
        std::fs::write(&txt, b"x").unwrap();

        let args = vec![
            "tkplay.exe".to_string(),
            "--minimized".to_string(),
            txt.to_string_lossy().to_string(),
            mp4.to_string_lossy().to_string(),
            mp4.to_string_lossy().to_string(),
        ];
        let parsed = extract_media_file_args(&args, None);
        assert_eq!(parsed.len(), 1);
        assert!(parsed[0].to_ascii_lowercase().ends_with("video.mp4"));

        let _ = std::fs::remove_dir_all(&tmp);
    }
}
