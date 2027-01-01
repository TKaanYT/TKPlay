use serde::{Deserialize, Serialize};

fn default_true() -> bool {
    true
}

fn default_language() -> String {
    "auto".to_string()
}

fn default_theme_id() -> String {
    "ciel-tempest".to_string()
}

fn default_bg_mode() -> String {
    "tensura".to_string()
}

fn default_card_opacity() -> u32 {
    80
}

fn default_ui_radius() -> String {
    "balanced".to_string()
}

fn default_ui_density() -> String {
    "normal".to_string()
}

fn default_bg_color() -> String {
    "#050a14".to_string()
}

fn default_bg_blur() -> u32 {
    6
}

fn default_bg_dim() -> u32 {
    65
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct VideoFormatOption {
    pub format_id: String,
    pub quality_label: String,
    pub height: u32,
    pub width: u32,
    pub fps: Option<f64>,
    pub ext: String,
    pub vcodec: String,
    pub acodec: String,
    pub has_audio: bool,
    pub filesize_approx: Option<u64>,
    pub tbr: Option<f64>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AudioPresetOption {
    pub id: String,
    pub label: String,
    pub description: String,
    pub format: String,
    pub bitrate: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SubtitleTrack {
    pub lang: String,
    pub name: String,
    pub is_auto: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct LyricCue {
    pub start_sec: f64,
    pub end_sec: Option<f64>,
    pub text: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TrackLyrics {
    pub source: String, // "local" | "lrclib" | "youtube"
    pub synced: bool,
    pub language: String,
    pub raw_lrc: String,
    pub cues: Vec<LyricCue>,
    pub saved_path: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PlaylistEntry {
    pub id: String,
    pub url: String,
    pub title: String,
    pub uploader: String,
    pub duration: Option<f64>,
    pub thumbnail: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MediaInfo {
    pub id: String,
    pub url: String,
    pub title: String,
    pub uploader: String,
    pub duration: Option<f64>,
    pub thumbnail: Option<String>,
    pub view_count: Option<u64>,
    pub upload_date: Option<String>,
    pub description: Option<String>,
    pub extractor: String,
    pub is_playlist: bool,
    pub playlist_count: usize,
    pub entries: Vec<PlaylistEntry>,
    pub video_formats: Vec<VideoFormatOption>,
    pub audio_presets: Vec<AudioPresetOption>,
    #[serde(default)]
    pub subtitles: Vec<SubtitleTrack>,
    #[serde(default)]
    pub referer: Option<String>,
    /// Songs of a Spotify-like list that aren't on YouTube.
    #[serde(default)]
    pub missing: Vec<MissingSong>,
    /// The site shows only the beginning of this list.
    #[serde(default)]
    pub list_cut: bool,
    /// Songs at the end of the list that are searched on YouTube only when they are downloaded or played.
    #[serde(default)]
    pub unchecked: usize,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MissingSong {
    pub title: String,
    pub artist: String,
    /// The song's page on the service it came from.
    pub url: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SearchResult {
    pub id: String,
    pub url: String,
    pub title: String,
    pub uploader: String,
    pub duration: Option<f64>,
    pub thumbnail: Option<String>,
    pub view_count: Option<u64>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct StreamOption {
    pub quality_label: String,
    pub height: u32,
    pub ext: String,
    pub format_id: String,
    pub has_audio: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ResolvedStream {
    pub title: String,
    pub uploader: String,
    pub thumbnail: Option<String>,
    pub duration: Option<f64>,
    pub source_url: String,
    pub quality_label: String,
    pub media_type: String, // "video" | "audio"
    pub proxy_url: String,
    pub audio_proxy_url: Option<String>,
    pub available_qualities: Vec<StreamOption>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DownloadRequest {
    pub url: String,
    pub title: String,
    pub uploader: String,
    pub thumbnail: Option<String>,
    pub duration: Option<f64>,
    pub mode: String, // "video" | "audio"
    pub format_id: Option<String>,
    pub max_height: Option<u32>,
    pub container: Option<String>, // "mp4" | "mkv" | "webm"
    pub audio_format: Option<String>, // "mp3" | "m4a" | "opus" | "flac" | "wav"
    pub audio_bitrate: Option<String>, // "320" | "256" | "192" | "128" | "0"
    pub quality_label: String,
    pub embed_thumbnail: bool,
    pub embed_metadata: bool,
    pub output_dir: Option<String>,
    #[serde(default)]
    pub aspect_ratio: Option<String>, // "original" | "16:9" | "9:16" | "4:3" | "1:1" | "21:9" | "custom"
    #[serde(default)]
    pub custom_width: Option<u32>,
    #[serde(default)]
    pub custom_height: Option<u32>,
    #[serde(default)]
    pub fit_mode: Option<String>, // "crop" | "pad" | "stretch"
    #[serde(default)]
    pub playlist_name: Option<String>,
    #[serde(default)]
    pub playlist_id: Option<String>,
    #[serde(default)]
    pub download_subtitles: bool,
    #[serde(default)]
    pub speed_limit: Option<String>,
    #[serde(default)]
    pub referer: Option<String>,
    /// Only this part is downloaded: start and end in seconds.
    #[serde(default)]
    pub clip: Option<(f64, f64)>,
    /// The codecs inside a video; none: as the site gives them.
    #[serde(default)]
    pub video_codec: Option<String>, // "h264" | "h265" | "vp9" | "av1"
    #[serde(default)]
    pub sound_codec: Option<String>, // "aac" | "opus" | "mp3"
}

impl DownloadRequest {
    /// The link the queue and the library keep. A clip carries its times, so it isn't taken for the whole video.
    pub fn saved_url(&self) -> String {
        match self.clip {
            Some((from, to)) => format!("{}#t={from:.1},{to:.1}", self.url),
            None => self.url.clone(),
        }
    }
}

/// Is this the saved link of a clip (see `DownloadRequest::saved_url`)?
pub fn is_clip_url(url: &str) -> bool {
    url.rsplit_once("#t=").is_some_and(|(_, t)| t.contains(','))
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DownloadTask {
    pub id: String,
    pub url: String,
    pub title: String,
    pub uploader: String,
    pub thumbnail: Option<String>,
    pub duration: Option<f64>,
    pub mode: String,
    pub quality_label: String,
    pub status: String, // "queued" | "downloading" | "merging" | "paused" | "completed" | "failed" | "cancelled"
    pub progress: f64,
    pub speed: String,
    pub eta: String,
    pub total_size: String,
    pub file_path: Option<String>,
    pub error_message: Option<String>,
    pub retries: u32,
    pub created_at: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct LibraryItem {
    pub id: String,
    pub title: String,
    pub uploader: String,
    pub source_url: String,
    pub thumbnail: Option<String>,
    pub file_path: String,
    pub media_type: String, // "audio" | "video"
    pub format: String,
    pub quality_label: String,
    pub duration: Option<f64>,
    pub file_size: u64,
    pub is_favorite: bool,
    pub play_count: u64,
    pub added_at: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Playlist {
    pub id: String,
    pub name: String,
    pub description: String,
    pub item_count: usize,
    pub cover_thumbnail: Option<String>,
    pub created_at: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct LinkedFolder {
    pub id: String,
    pub name: String,
    pub folder_path: String,
    pub track_count: usize,
    pub added_at: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct FolderTrack {
    pub id: String,
    pub title: String,
    pub file_path: String,
    pub file_name: String,
    pub ext: String,
    pub media_type: String, // "audio" | "video"
    pub file_size: u64,
    #[serde(default)]
    pub folder_name: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CustomFolderPlaylist {
    pub id: String,
    pub name: String,
    pub track_count: usize,
    pub created_at: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct OnlinePlaylist {
    pub id: String,
    pub name: String,
    pub url: String,
    pub thumbnail: Option<String>,
    pub track_count: usize,
    pub added_at: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DownloadQueueSnapshot {
    pub tasks: Vec<DownloadTask>,
    pub global_paused: bool,
    pub max_concurrent: usize,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct BrowserExtension {
    pub id: String,
    pub name: String,
    pub description: String,
    pub version: String,
    pub author: String,
    pub match_pattern: String, // "*" or comma-separated host/url patterns
    pub js_code: String,
    pub css_code: String,
    pub enabled: bool,
    pub is_builtin: bool,
    pub created_at: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct BrowserTabInfo {
    pub id: String,
    pub title: String,
    pub url: String,
    pub incognito: bool,
    pub loading: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct BrowserFileDownload {
    pub id: String,
    pub file_name: String,
    pub url: String,
    pub file_path: String,
    pub status: String, // "downloading" | "completed" | "failed"
    pub started_at: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct BrowserStateSnapshot {
    pub tabs: Vec<BrowserTabInfo>,
    pub active_tab_id: Option<String>,
    pub blocked_ads_count: u64,
    pub browser_download_dir: String,
    pub browser_downloads: Vec<BrowserFileDownload>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct EngineStatus {
    pub yt_dlp_available: bool,
    pub yt_dlp_version: Option<String>,
    pub yt_dlp_path: Option<String>,
    pub ffmpeg_available: bool,
    pub ffmpeg_version: Option<String>,
    pub ffmpeg_path: Option<String>,
    pub proxy_port: u16,
    pub default_download_dir: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct EngineUpdateProgress {
    pub stage: String,
    pub progress: f64,
    pub message: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct AppSettings {
    /// "auto" (Windows language), "en" or "tr".
    #[serde(default = "default_language")]
    pub language: String,
    pub download_dir: String,
    pub max_concurrent_downloads: u32,
    pub default_mode: String,
    pub default_video_height: u32,
    pub default_audio_format: String,
    pub default_audio_bitrate: String,
    pub embed_thumbnail: bool,
    pub embed_metadata: bool,
    pub auto_retry_count: u32,
    pub ambient_effects: bool,
    #[serde(default = "default_true", alias = "raphaelNotifications")]
    pub ciel_notifications: bool,
    #[serde(default = "default_true")]
    pub clipboard_watcher: bool,
    #[serde(default)]
    pub speed_limit: String,
    #[serde(default)]
    pub cookies_browser: String,
    #[serde(default = "default_theme_id")]
    pub theme_id: String,
    #[serde(default)]
    pub amoled_mode: bool,
    #[serde(default = "default_bg_mode")]
    pub bg_mode: String,
    #[serde(default = "default_bg_color")]
    pub bg_color: String,
    #[serde(default)]
    pub bg_image_path: String,
    #[serde(default = "default_bg_blur")]
    pub bg_blur: u32,
    #[serde(default = "default_bg_dim")]
    pub bg_dim: u32,
    #[serde(default = "default_card_opacity")]
    pub card_opacity: u32,
    #[serde(default = "default_ui_radius")]
    pub ui_radius: String,
    #[serde(default = "default_ui_density")]
    pub ui_density: String,
    #[serde(default = "default_true")]
    pub show_player_thumbnail: bool,
    /// Closing the window (X) doesn't quit the app; it goes to the system tray.
    #[serde(default = "default_true")]
    pub close_to_tray: bool,
    /// Minimizing goes to the system tray instead of the taskbar.
    #[serde(default)]
    pub minimize_to_tray: bool,
    /// New TKPlay versions are looked for and downloaded by themselves.
    #[serde(default = "default_true")]
    pub auto_update: bool,
    /// Remote control from a phone on the same Wi-Fi (off by default).
    #[serde(default)]
    pub remote_enabled: bool,
    #[serde(default = "default_remote_port")]
    pub remote_port: u16,
    #[serde(default)]
    pub mic_device_id: String,
    #[serde(default = "default_mic_gain")]
    pub mic_gain: f32,
    #[serde(default = "default_mic_threshold_db")]
    pub mic_threshold_db: f32,
    #[serde(default)]
    pub audio_output_device_id: String,
    #[serde(default)]
    pub audio_output_label: String,
}

fn default_remote_port() -> u16 {
    47821
}

fn default_mic_gain() -> f32 {
    1.0
}

fn default_mic_threshold_db() -> f32 {
    -50.0
}

impl Default for AppSettings {
    fn default() -> Self {
        let download_dir = dirs::audio_dir()
            .or_else(dirs::download_dir)
            .unwrap_or_else(|| std::path::PathBuf::from("."))
            .join("TKPlay")
            .to_string_lossy()
            .to_string();

        Self {
            language: default_language(),
            download_dir,
            max_concurrent_downloads: 1,
            default_mode: "audio".to_string(),
            default_video_height: 1080,
            default_audio_format: "mp3".to_string(),
            default_audio_bitrate: "320".to_string(),
            embed_thumbnail: true,
            embed_metadata: true,
            auto_retry_count: 2,
            ambient_effects: true,
            ciel_notifications: true,
            clipboard_watcher: true,
            speed_limit: String::new(),
            cookies_browser: String::new(),
            theme_id: default_theme_id(),
            amoled_mode: false,
            bg_mode: default_bg_mode(),
            bg_color: default_bg_color(),
            bg_image_path: String::new(),
            bg_blur: default_bg_blur(),
            bg_dim: default_bg_dim(),
            card_opacity: default_card_opacity(),
            ui_radius: default_ui_radius(),
            ui_density: default_ui_density(),
            show_player_thumbnail: true,
            close_to_tray: true,
            minimize_to_tray: false,
            auto_update: true,
            remote_enabled: false,
            remote_port: default_remote_port(),
            mic_device_id: String::new(),
            mic_gain: default_mic_gain(),
            mic_threshold_db: default_mic_threshold_db(),
            audio_output_device_id: String::new(),
            audio_output_label: String::new(),
        }
    }
}
