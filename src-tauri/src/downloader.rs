use crate::i18n::pick;
use crate::db::Database;
use crate::engine::{
    append_cookies_arg, append_js_runtime_arg, configure_command, ensure_yt_dlp,
    humanize_yt_dlp_error, is_certificate_error, locate_ffmpeg, push_target, run_yt_dlp,
    SYSTEM_CERT_ARGS,
};
use crate::browser::unique_download_path;
use crate::models::{DownloadQueueSnapshot, DownloadRequest, DownloadTask, LibraryItem};
use chrono::Utc;
use regex::Regex;
use std::collections::{HashMap, HashSet};
use std::future::Future;
use std::path::{Path, PathBuf};
use std::pin::Pin;
use std::process::Stdio;
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
use std::sync::{Arc, OnceLock};
use tauri::{AppHandle, Emitter};
use tokio::io::{AsyncBufReadExt, BufReader};
use tokio::process::Command;
use tokio::sync::{watch, Mutex, RwLock};
use uuid::Uuid;

static PCT_REGEX: OnceLock<Regex> = OnceLock::new();

fn progress_regex() -> &'static Regex {
    PCT_REGEX.get_or_init(|| {
        Regex::new(
            r"\[download\]\s+(\d+(?:\.\d+)?)%\s+of\s+~?(\S+)(?:\s+at\s+(\S+))?(?:\s+ETA\s+(\S+))?",
        )
        .unwrap()
    })
}

pub struct DownloadManager {
    tasks: Arc<RwLock<Vec<DownloadTask>>>,
    requests: Arc<RwLock<HashMap<String, DownloadRequest>>>,
    cancels: Arc<RwLock<HashMap<String, watch::Sender<bool>>>>,
    global_paused: Arc<AtomicBool>,
    max_concurrent: Arc<AtomicUsize>,
    active_count: Arc<AtomicUsize>,
    dispatch_lock: Arc<Mutex<()>>,
}

impl DownloadManager {
    pub fn new(max_concurrent: usize) -> Self {
        Self {
            tasks: Arc::new(RwLock::new(Vec::new())),
            requests: Arc::new(RwLock::new(HashMap::new())),
            cancels: Arc::new(RwLock::new(HashMap::new())),
            global_paused: Arc::new(AtomicBool::new(false)),
            max_concurrent: Arc::new(AtomicUsize::new(max_concurrent.clamp(1, 6))),
            active_count: Arc::new(AtomicUsize::new(0)),
            dispatch_lock: Arc::new(Mutex::new(())),
        }
    }

    pub async fn snapshot(&self) -> DownloadQueueSnapshot {
        DownloadQueueSnapshot {
            tasks: self.tasks.read().await.clone(),
            global_paused: self.global_paused.load(Ordering::SeqCst),
            max_concurrent: self.max_concurrent.load(Ordering::SeqCst),
        }
    }

    async fn emit_snapshot(&self, app: &AppHandle) {
        let snap = self.snapshot().await;
        let _ = app.emit("downloads-snapshot", &snap);
    }

    pub async fn list_tasks(&self) -> Vec<DownloadTask> {
        self.tasks.read().await.clone()
    }

    pub async fn set_max_concurrent(
        self: &Arc<Self>,
        app: &AppHandle,
        db: Arc<Database>,
        max_concurrent: usize,
    ) {
        self.max_concurrent
            .store(max_concurrent.clamp(1, 6), Ordering::SeqCst);
        self.emit_snapshot(app).await;
        if !self.global_paused.load(Ordering::SeqCst) {
            self.dispatch_pending(app.clone(), db).await;
        }
    }

    pub async fn clear_finished(&self, app: &AppHandle) -> DownloadQueueSnapshot {
        let mut removed = Vec::new();
        {
            let mut tasks = self.tasks.write().await;
            tasks.retain(|t| {
                let keep = matches!(t.status.as_str(), "queued" | "downloading" | "merging" | "paused");
                if !keep {
                    removed.push(t.id.clone());
                }
                keep
            });
        }
        {
            let mut reqs = self.requests.write().await;
            for id in removed {
                reqs.remove(&id);
            }
        }
        self.emit_snapshot(app).await;
        self.snapshot().await
    }

    /// Immediately cancels running tasks AND removes them completely from the queue/list.
    pub async fn remove_tasks(
        self: &Arc<Self>,
        app: &AppHandle,
        db: Arc<Database>,
        task_ids: Vec<String>,
    ) -> Result<DownloadQueueSnapshot, String> {
        if task_ids.is_empty() {
            return Ok(self.snapshot().await);
        }
        let id_set: HashSet<String> = task_ids.into_iter().collect();

        self.tasks
            .write()
            .await
            .retain(|t| !id_set.contains(&t.id));
        self.cancel_runs(|id| id_set.contains(id)).await;
        {
            let mut reqs = self.requests.write().await;
            for id in &id_set {
                reqs.remove(id);
            }
        }

        self.emit_snapshot(app).await;
        if !self.global_paused.load(Ordering::SeqCst) {
            self.dispatch_pending(app.clone(), db).await;
        }
        Ok(self.snapshot().await)
    }

    /// Stops ALL active downloads and pauses the entire queue so nothing continues.
    pub async fn pause_all(&self, app: &AppHandle) -> Result<DownloadQueueSnapshot, String> {
        self.global_paused.store(true, Ordering::SeqCst);

        {
            let mut tasks = self.tasks.write().await;
            for t in tasks.iter_mut() {
                if matches!(t.status.as_str(), "queued" | "downloading" | "merging") {
                    t.status = "paused".into();
                    t.speed = "-".into();
                    t.eta = tx!("Paused", "Duraklatıldı");
                }
            }
        }
        self.cancel_runs(|_| true).await;

        self.emit_snapshot(app).await;
        Ok(self.snapshot().await)
    }

    /// Stops a running download and takes its record off the list, so the same task can be restarted
    /// right away without being affected by the old run shutting down.
    async fn cancel_runs(&self, which: impl Fn(&str) -> bool) {
        self.cancels.write().await.retain(|id, tx| {
            let stop = which(id);
            if stop {
                let _ = tx.send(true);
            }
            !stop
        });
    }

    /// Puts a failed task back in the queue with its first request (playlist, folder, quality and subtitles included).
    pub async fn retry_task(
        self: &Arc<Self>,
        app: AppHandle,
        db: Arc<Database>,
        task_id: &str,
    ) -> Result<(), String> {
        let paused = self.global_paused.load(Ordering::SeqCst);
        {
            let mut tasks = self.tasks.write().await;
            let task = tasks
                .iter_mut()
                .find(|t| t.id == task_id && t.status == "failed")
                .ok_or_else(|| tx!("The download to retry wasn't found.", "Yeniden denenecek görev bulunamadı."))?;
            task.status = if paused { "paused" } else { "queued" }.into();
            task.error_message = None;
            task.progress = 0.0;
        }
        self.emit_snapshot(&app).await;
        self.dispatch_pending(app, db).await;
        Ok(())
    }

    /// Resumes ALL paused downloads applying the latest concurrency setting immediately.
    pub async fn resume_all(
        self: &Arc<Self>,
        app: AppHandle,
        db: Arc<Database>,
        max_concurrent: usize,
    ) -> Result<DownloadQueueSnapshot, String> {
        self.max_concurrent
            .store(max_concurrent.clamp(1, 6), Ordering::SeqCst);
        self.global_paused.store(false, Ordering::SeqCst);

        {
            let mut tasks = self.tasks.write().await;
            for t in tasks.iter_mut() {
                if t.status == "paused" {
                    t.status = "queued".into();
                    t.error_message = None;
                    t.eta = "-".into();
                }
            }
        }

        self.emit_snapshot(&app).await;
        self.dispatch_pending(app, db).await;
        Ok(self.snapshot().await)
    }

    pub async fn pause_task(&self, app: &AppHandle, task_id: &str) -> Result<(), String> {
        // Pausing an active task pauses the entire queue so nothing sneaks ahead
        let _ = task_id;
        let _ = self.pause_all(app).await?;
        Ok(())
    }

    pub async fn resume_task(
        self: &Arc<Self>,
        app: AppHandle,
        db: Arc<Database>,
        task_id: &str,
        max_concurrent: usize,
    ) -> Result<(), String> {
        let _ = task_id;
        let _ = self.resume_all(app, db, max_concurrent).await?;
        Ok(())
    }

    pub async fn enqueue(
        self: &Arc<Self>,
        app: AppHandle,
        db: Arc<Database>,
        req: DownloadRequest,
    ) -> Result<DownloadTask, String> {
        if !req.url.starts_with("http://") && !req.url.starts_with("https://") {
            return Err(tx!("The download link must start with http:// or https://.", "İndirme bağlantısı http:// veya https:// ile başlamalı."));
        }
        if let Some((from, to)) = req.clip {
            if !(from >= 0.0 && to.is_finite() && to - from >= 0.1) {
                return Err(tx!("The clip's end must be after its start.", "Klibin sonu başından sonra olmalı."));
            }
            if locate_ffmpeg(&app).is_none() {
                return Err(tx!("FFmpeg is needed to cut a clip. Install it and try again.", "Klip kesmek için FFmpeg gerekli. Kurup tekrar deneyin."));
            }
        }
        let _yt_dlp = ensure_yt_dlp(&app).await.ok_or_else(|| {
            tx!("The yt-dlp engine wasn't found. Download it in Settings and try again.", "yt-dlp motoru bulunamadı. Lütfen Ayarlar'dan motoru indirip tekrar deneyin.")
        })?;

        let is_paused = self.global_paused.load(Ordering::SeqCst);
        let task_id = Uuid::new_v4().to_string();
        let task = DownloadTask {
            id: task_id.clone(),
            url: req.saved_url(),
            title: req.title.clone(),
            uploader: req.uploader.clone(),
            thumbnail: req.thumbnail.clone(),
            duration: req.duration,
            mode: req.mode.clone(),
            quality_label: req.quality_label.clone(),
            status: if is_paused { "paused" } else { "queued" }.into(),
            progress: 0.0,
            speed: "-".into(),
            eta: if is_paused { pick("Paused", "Duraklatıldı") } else { "-" }.into(),
            total_size: "-".into(),
            file_path: None,
            error_message: None,
            retries: 0,
            created_at: Utc::now().to_rfc3339(),
        };

        self.tasks.write().await.push(task.clone());
        self.requests.write().await.insert(task_id, req);
        self.emit_snapshot(&app).await;

        if !is_paused {
            self.dispatch_pending(app, db).await;
        }

        Ok(task)
    }

    fn dispatch_pending(
        self: &Arc<Self>,
        app: AppHandle,
        db: Arc<Database>,
    ) -> Pin<Box<dyn Future<Output = ()> + Send>> {
        let this = Arc::clone(self);
        Box::pin(async move {
            let _guard = this.dispatch_lock.lock().await;
            if this.global_paused.load(Ordering::SeqCst) {
                return;
            }

            let limit = this.max_concurrent.load(Ordering::SeqCst).max(1);
            loop {
                let current_active = this.active_count.load(Ordering::SeqCst);
                if current_active >= limit || this.global_paused.load(Ordering::SeqCst) {
                    break;
                }

                // The cancel key is saved together with the state: a pause can't slip in between.
                let next = {
                    let mut tasks = this.tasks.write().await;
                    if let Some(t) = tasks.iter_mut().find(|t| t.status == "queued") {
                        t.status = "downloading".into();
                        t.error_message = None;
                        let (tx, rx) = watch::channel(false);
                        this.cancels.write().await.insert(t.id.clone(), tx);
                        Some((t.id.clone(), rx))
                    } else {
                        None
                    }
                };

                let Some((task_id, cancel_rx)) = next else {
                    break;
                };

                let req = {
                    let reqs = this.requests.read().await;
                    reqs.get(&task_id).cloned()
                };
                let Some(req) = req else {
                    continue;
                };

                this.active_count.fetch_add(1, Ordering::SeqCst);
                this.emit_snapshot(&app).await;

                let mgr = Arc::clone(&this);
                let app_clone = app.clone();
                let db_clone = db.clone();

                tokio::spawn(async move {
                    mgr.execute_task(
                        app_clone.clone(),
                        db_clone.clone(),
                        task_id.clone(),
                        req,
                        cancel_rx.clone(),
                    )
                    .await;
                    if !*cancel_rx.borrow() {
                        mgr.cancels.write().await.remove(&task_id);
                    }
                    mgr.active_count.fetch_sub(1, Ordering::SeqCst);
                    mgr.emit_snapshot(&app_clone).await;
                    if !mgr.global_paused.load(Ordering::SeqCst) {
                        mgr.dispatch_pending(app_clone, db_clone).await;
                    }
                });
            }
        })
    }

    async fn execute_task(
        self: &Arc<Self>,
        app: AppHandle,
        db: Arc<Database>,
        task_id: String,
        req: DownloadRequest,
        mut cancel_rx: watch::Receiver<bool>,
    ) {
        let settings = db.load_settings();
        let max_retries = settings.auto_retry_count;
        let yt_dlp = match ensure_yt_dlp(&app).await {
            Some(p) => p,
            None => {
                update_task_inner(&self.tasks, &app, &task_id, |t| {
                    t.status = "failed".into();
                    t.error_message = Some(tx!("The yt-dlp engine wasn't found.", "yt-dlp motoru bulunamadı."));
                })
                .await;
                return;
            }
        };
        let ffmpeg = locate_ffmpeg(&app);

        // A song link from Spotify and the like: download its YouTube version.
        let mut req = req;
        for tries_left in (0..30).rev() {
            let found = tokio::select! {
                found = crate::catalog::youtube_link(&req.url) => found,
                _ = cancel_rx.changed() => return,
            };
            match found {
                None => {}
                Some(Ok(url)) => {
                    req.url = url;
                    update_running_task(&self.tasks, &app, &task_id, |t| t.eta = "-".into()).await;
                }
                // The rest of the queue would be refused too, so it waits instead of failing song by song.
                Some(Err(_)) if tries_left > 0 && crate::catalog::limited() => {
                    update_running_task(&self.tasks, &app, &task_id, |t| {
                        t.eta = pick("YouTube is limiting searches. Trying again in 2 minutes", "YouTube aramaları sınırlıyor. 2 dakika sonra yeniden denenecek").into();
                    })
                    .await;
                    tokio::select! {
                        _ = tokio::time::sleep(crate::catalog::LIMIT_PAUSE) => continue,
                        _ = cancel_rx.changed() => return,
                    }
                }
                Some(Err(e)) => {
                    update_running_task(&self.tasks, &app, &task_id, |t| {
                        t.status = "failed".into();
                        t.error_message = Some(e);
                    })
                    .await;
                    return;
                }
            }
            break;
        }

        let base_dir = req
            .output_dir
            .clone()
            .filter(|s| !s.trim().is_empty())
            .unwrap_or(settings.download_dir);

        let output_dir = match req.playlist_name.as_deref().map(str::trim) {
            Some(pl) if !pl.is_empty() => PathBuf::from(&base_dir)
                .join(sanitize_folder_name(pl))
                .to_string_lossy()
                .to_string(),
            _ => base_dir,
        };

        let effective_speed_limit = req
            .speed_limit
            .clone()
            .filter(|s| !s.trim().is_empty())
            .unwrap_or(settings.speed_limit);

        if let Err(e) = tokio::fs::create_dir_all(&output_dir).await {
            update_task_inner(&self.tasks, &app, &task_id, |t| {
                t.status = "failed".into();
                t.error_message = Some(tx!("Couldn't create the download folder: {e}", "İndirme klasörü oluşturulamadı: {e}"));
            })
            .await;
            return;
        }

        let mut attempt = 0u32;
        let mut last_error = String::new();
        let mut final_file: Option<String> = None;
        // YouTube often answers subtitle requests with 429 (too many requests); then the media is
        // downloaded without subtitles, and they are tried separately later (not counted as an error).
        let mut skip_subs = false;
        let mut use_fallback_client = false;
        let mut use_system_certs = false;

        while attempt <= max_retries {
            if *cancel_rx.borrow() {
                return; // Paused or deleted; the command that did it has already written the state.
            }

            let attempt_req = if skip_subs {
                DownloadRequest {
                    download_subtitles: false,
                    ..req.clone()
                }
            } else {
                req.clone()
            };
            update_running_task(&self.tasks, &app, &task_id, |t| {
                t.status = "downloading".into();
                t.retries = attempt;
                t.error_message = None;
            })
            .await;

            match run_single_attempt(
                &app,
                &self.tasks,
                &task_id,
                &yt_dlp,
                ffmpeg.as_deref(),
                &attempt_req,
                &output_dir,
                &effective_speed_limit,
                &settings.cookies_browser,
                use_fallback_client,
                use_system_certs,
                cancel_rx.clone(),
            )
            .await
            {
                Ok(mut path) => {
                    if let (Some(ff), true) = (ffmpeg.as_deref(), req.mode == "video") {
                        let show = |percent: f64| {
                            update_running_task(&self.tasks, &app, &task_id, move |t| {
                                t.status = "merging".into();
                                t.progress = percent;
                                t.speed = "FFmpeg".into();
                                t.eta = tx!("Converting · {}%", "Dönüştürülüyor · %{}", percent as u32);
                            })
                        };
                        match convert_video(ff, &path, &req, cancel_rx.clone(), show).await {
                            Ok(converted) => path = converted,
                            Err(_) if *cancel_rx.borrow() => return,
                            Err(err) => {
                                update_running_task(&self.tasks, &app, &task_id, |t| {
                                    t.status = "failed".into();
                                    t.speed = "-".into();
                                    t.eta = "-".into();
                                    t.error_message = Some(err);
                                })
                                .await;
                                return;
                            }
                        }
                    }
                    final_file = Some(finalize_file_name(&path, &download_tag(&req), |p| {
                        db.is_download_of(p, &req.saved_url())
                    }));
                    break;
                }
                Err(err) => {
                    if *cancel_rx.borrow() {
                        return;
                    }
                    if !use_system_certs && is_certificate_error(&err) {
                        use_system_certs = true;
                        last_error = err;
                        continue;
                    }
                    if req.download_subtitles && !skip_subs && is_subtitle_failure(&err) {
                        // The media is fine, only the subtitles failed. Try again without them right away;
                        // this doesn't use up a retry.
                        skip_subs = true;
                        last_error = err;
                        continue;
                    }
                    last_error = err;
                    use_fallback_client = true;
                    attempt += 1;
                    if attempt <= max_retries {
                        let wait = std::time::Duration::from_secs(2 * attempt as u64);
                        let _ = tokio::time::timeout(wait, cancel_rx.changed()).await;
                    }
                }
            }
        }

        if !self.tasks.read().await.iter().any(|t| t.id == task_id) {
            return; // Removed from the list just as it finished.
        }

        if let (true, Some(media)) = (skip_subs, final_file.clone()) {
            // Try the subtitles separately in the background; if that fails, the download still counts as successful.
            let (yt, ff, url, cookies) = (
                yt_dlp.clone(),
                ffmpeg.clone(),
                req.url.clone(),
                settings.cookies_browser.clone(),
            );
            tokio::spawn(async move {
                tokio::time::sleep(std::time::Duration::from_secs(8)).await;
                fetch_subtitles_only(&yt, ff.as_deref(), &url, &cookies, &media).await;
            });
        }

        if let Some(path_str) = final_file {
            if req.download_subtitles {
                crate::lyrics::ensure_downloaded_sidecar_lyrics(
                    &path_str,
                    &req.title,
                    &req.uploader,
                    req.duration,
                    req.mode == "audio",
                )
                .await;
            }

            let p = PathBuf::from(&path_str);
            let file_size = tokio::fs::metadata(&p).await.map(|m| m.len()).unwrap_or(0);
            let ext = p
                .extension()
                .and_then(|e| e.to_str())
                .unwrap_or(if req.mode == "audio" { "mp3" } else { "mp4" })
                .to_ascii_uppercase();

            let mut lib_item = LibraryItem {
                id: Uuid::new_v4().to_string(),
                title: req.title.clone(),
                uploader: req.uploader.clone(),
                source_url: req.saved_url(),
                thumbnail: req.thumbnail.clone(),
                file_path: path_str.clone(),
                media_type: if req.mode == "audio" {
                    "audio".into()
                } else {
                    "video".into()
                },
                format: ext,
                quality_label: req.quality_label.clone(),
                duration: req.duration,
                file_size,
                is_favorite: false,
                play_count: 0,
                added_at: Utc::now().to_rfc3339(),
            };

            // If the file is already saved, the old record's id is the valid one, so that goes into the playlist.
            if let Ok(id) = db.upsert_library_item(&lib_item) {
                lib_item.id = id;
            }
            if let Some(pid) = req.playlist_id.as_deref().filter(|s| !s.trim().is_empty()) {
                let _ = db.add_to_playlist(pid, &lib_item.id);
            }
            let _ = app.emit("library-updated", &lib_item);

            update_task_inner(&self.tasks, &app, &task_id, |t| {
                t.status = "completed".into();
                t.progress = 100.0;
                t.speed = "-".into();
                t.eta = "00:00".into();
                t.file_path = Some(path_str);
            })
            .await;
        } else {
            update_task_inner(&self.tasks, &app, &task_id, |t| {
                t.status = "failed".into();
                t.speed = "-".into();
                t.eta = "-".into();
                t.error_message = Some(humanize_yt_dlp_error(&last_error));
            })
            .await;
        }
    }
}

/// A tag added to the file name while downloading, so different videos with the same title don't write to each other's file.
/// Made from the link and the format: pause/resume finds the same partial file, while the MP3 and the
/// video of the same link, downloading together, don't touch each other's files.
fn download_tag(req: &DownloadRequest) -> String {
    let key = format!(
        "{}|{}|{:?}|{:?}|{:?}|{:?}|{:?}|{:?}|{:?}",
        req.saved_url(), req.mode, req.format_id, req.max_height, req.container, req.audio_format, req.audio_bitrate, req.video_codec, req.sound_codec
    );
    format!(".tk{:08x}", crc32fast::hash(key.as_bytes()))
}

/// The times in a clip's file name. Windows doesn't allow ":" there.
fn clip_name(req: &DownloadRequest) -> String {
    let time = |t: f64| {
        let tenths = (t * 10.0).round() as u64;
        let (m, s, rest) = (tenths / 600, tenths / 10 % 60, tenths % 10);
        if rest == 0 { format!("{m}m{s:02}s") } else { format!("{m}m{s:02}.{rest}s") }
    };
    req.clip.map(|(from, to)| format!(" ({}-{})", time(from), time(to))).unwrap_or_default()
}

/// yt-dlp lets ffmpeg read only the chosen part. It is encoded again, because a cut without that can only start at a keyframe.
fn append_clip_args(args: &mut Vec<String>, req: &DownloadRequest) {
    let Some((from, to)) = req.clip else { return };
    let encode = if req.mode == "audio" {
        // A step on the way to the chosen format, so it keeps more than the source has.
        "-b:a 256k".to_string()
    } else {
        let (video, sound) = wanted_codecs(req);
        format!("{} {}", video_encoder(video.unwrap_or("h264")), sound_encoder(sound.unwrap_or("aac")))
    };
    args.extend([
        "--download-sections".into(),
        format!("*{from:.1}-{to:.1}"),
        "--force-keyframes-at-cuts".into(),
        "--no-embed-chapters".into(),
        "--downloader-args".into(),
        format!("ffmpeg_o:-progress pipe:2 -nostats -loglevel error {encode}"),
    ]);
}

/// The format to take from the site, as close to the chosen type and codecs as it has.
fn append_video_args(args: &mut Vec<String>, req: &DownloadRequest) {
    let container = req.container.as_deref().unwrap_or("mp4");
    let format_selector = if let Some(h) = req.max_height {
        let first = if container == "mp4" && req.video_codec.is_none() && req.sound_codec.is_none() {
            format!("bestvideo[height<={h}][ext=mp4]+bestaudio[ext=m4a]/")
        } else {
            String::new()
        };
        format!("{first}bestvideo[height<={h}]+bestaudio/best[height<={h}]/best")
    } else if let Some(fid) = &req.format_id {
        if fid.contains('+') || fid.contains('/') {
            fid.clone()
        } else {
            format!("{fid}+bestaudio/best")
        }
    } else {
        "bestvideo+bestaudio/best".into()
    };
    // The chosen codec is taken from the site when it has it at this quality; otherwise convert_video makes it.
    let (video, sound) = wanted_codecs(req);
    let mut sort = vec!["lang".to_string(), "res".into(), "fps".into()];
    if let Some(v) = video {
        if matches!(v, "h264" | "h265") {
            sort.push("hdr:sdr".into());
        }
        sort.push(format!("vcodec:{}", if v == "av1" { "av01" } else { v }));
    }
    sort.extend(sound.map(|a| format!("acodec:{a}")));
    if video.is_some() || sound.is_some() {
        args.push("-S".into());
        args.push(sort.join(","));
    }

    args.push("-f".into());
    args.push(format_selector);
    args.push("--merge-output-format".into());
    // MKV holds every codec; convert_video makes the chosen file type from it.
    args.push(if container == "mkv" { container.to_string() } else { format!("{container}/mkv") });
}

/// Stops yt-dlp and what it started. Killing only the first process leaves the real one and ffmpeg running.
async fn stop_process(child: &mut tokio::process::Child) {
    #[cfg(windows)]
    if let Some(pid) = child.id() {
        let mut cmd = Command::new("taskkill");
        configure_command(&mut cmd);
        let _ = cmd.args(["/F", "/T", "/PID", &pid.to_string()]).output().await;
    }
    let _ = child.kill().await;
}

/// Removes the tag from the finished file (and the subtitles next to it). Keeps another song with the same name and
/// adds "(1)" to the new one; if the same link was downloaded again, it replaces the old file.
fn finalize_file_name(path: &str, tag: &str, same_download: impl Fn(&str) -> bool) -> String {
    static LOCK: std::sync::Mutex<()> = std::sync::Mutex::new(());
    let _guard = LOCK.lock().unwrap_or_else(|e| e.into_inner());

    let media = Path::new(path);
    let (Some(dir), Some(name)) = (media.parent(), media.file_name().and_then(|n| n.to_str())) else {
        return path.to_string();
    };
    let Some(at) = name.rfind(tag) else {
        return path.to_string();
    };
    let (title, ext) = (&name[..at], &name[at + tag.len()..]);
    let clean = format!("{title}{ext}");
    let mut target = dir.join(&clean);
    if target.exists() && !same_download(&target.to_string_lossy()) {
        target = unique_download_path(dir, &clean);
    }
    if std::fs::rename(media, &target).is_err() {
        // The old file may be playing right now: save the new one under another name.
        target = unique_download_path(dir, &clean);
        if std::fs::rename(media, &target).is_err() {
            return path.to_string();
        }
    }

    let new_stem = target.file_stem().and_then(|s| s.to_str()).unwrap_or(title);
    let sidecar_prefix = format!("{title}{tag}.");
    for entry in std::fs::read_dir(dir).into_iter().flatten().flatten() {
        if let Some(rest) = entry
            .file_name()
            .to_str()
            .and_then(|n| n.strip_prefix(&sidecar_prefix))
        {
            let _ = std::fs::rename(entry.path(), dir.join(format!("{new_stem}.{rest}")));
        }
    }
    target.to_string_lossy().to_string()
}

pub fn sanitize_folder_name(raw: &str) -> String {
    let cleaned: String = raw
        .chars()
        .map(|c| {
            if matches!(c, '<' | '>' | ':' | '"' | '/' | '\\' | '|' | '?' | '*') {
                '_'
            } else {
                c
            }
        })
        .take(80)
        .collect();
    let trimmed = cleaned.trim().trim_end_matches('.');
    if trimmed.is_empty() {
        tx!("Playlist", "Liste")
    } else {
        trimmed.to_string()
    }
}

async fn update_task_inner<F>(
    tasks: &Arc<RwLock<Vec<DownloadTask>>>,
    app: &AppHandle,
    task_id: &str,
    f: F,
) where
    F: FnOnce(&mut DownloadTask),
{
    let updated = {
        let mut list = tasks.write().await;
        if let Some(task) = list.iter_mut().find(|t| t.id == task_id) {
            f(task);
            Some(task.clone())
        } else {
            None
        }
    };
    if let Some(task) = updated {
        let _ = app.emit("download-updated", &task);
    }
}

/// Keeps the last lines of a closing process from showing a task that was paused meanwhile as "downloading".
async fn update_running_task<F>(
    tasks: &Arc<RwLock<Vec<DownloadTask>>>,
    app: &AppHandle,
    task_id: &str,
    f: F,
) where
    F: FnOnce(&mut DownloadTask),
{
    update_task_inner(tasks, app, task_id, |t| {
        if matches!(t.status.as_str(), "downloading" | "merging") {
            f(t);
        }
    })
    .await;
}

async fn read_lossy_line<R: tokio::io::AsyncRead + Unpin>(
    reader: &mut BufReader<R>,
    buf: &mut Vec<u8>,
) -> std::io::Result<Option<String>> {
    buf.clear();
    let n = reader.read_until(b'\n', buf).await?;
    if n == 0 {
        return Ok(None);
    }
    let s = String::from_utf8_lossy(buf)
        .trim_end_matches(&['\r', '\n'][..])
        .to_string();
    Ok(Some(s))
}

/// Did yt-dlp fail only because the subtitles couldn't be downloaded?
fn is_subtitle_failure(err: &str) -> bool {
    let lower = err.to_ascii_lowercase();
    lower.contains("unable to download video subtitles")
        || lower.contains("unable to download subtitles")
        || (lower.contains("subtitles") && lower.contains("429"))
}

/// Tries the subtitles in a separate, silent step after the media is downloaded.
async fn fetch_subtitles_only(
    yt_dlp: &Path,
    ffmpeg: Option<&Path>,
    url: &str,
    cookies_browser: &str,
    media_file_path: &str,
) {
    let media = Path::new(media_file_path);
    let (Some(dir), Some(stem)) = (media.parent(), media.file_stem().and_then(|s| s.to_str())) else {
        return;
    };
    let mut args: Vec<String> = vec![
        "--skip-download".into(),
        "--no-playlist".into(),
        "--no-warnings".into(),
        "--ignore-errors".into(),
        "--windows-filenames".into(),
        "--write-subs".into(),
        "--write-auto-subs".into(),
        "--sub-langs".into(),
        pick("en,tr,ja", "tr,en,ja").into(),
        "--convert-subs".into(),
        "srt".into(),
        "--sleep-subtitles".into(),
        "3".into(),
        "-P".into(),
        dir.to_string_lossy().to_string(),
        "-o".into(),
        format!("{}.%(ext)s", stem.replace('%', "%%")),
    ];
    append_js_runtime_arg(&mut args);
    append_cookies_arg(&mut args, cookies_browser);
    if let Some(parent) = ffmpeg.and_then(|f| f.parent()) {
        args.push("--ffmpeg-location".into());
        args.push(parent.to_string_lossy().to_string());
    }
    let _ = tokio::time::timeout(
        std::time::Duration::from_secs(120),
        run_yt_dlp(yt_dlp, args, url),
    )
    .await;
    let fp_owned = media_file_path.to_string();
    let _ = tokio::task::spawn_blocking(move || {
        crate::lyrics::sanitize_sidecar_subtitles_for_media(&fp_owned);
    })
    .await;
}

#[allow(clippy::too_many_arguments)]
async fn run_single_attempt(
    app: &AppHandle,
    tasks: &Arc<RwLock<Vec<DownloadTask>>>,
    task_id: &str,
    yt_dlp: &Path,
    ffmpeg: Option<&Path>,
    req: &DownloadRequest,
    output_dir: &str,
    speed_limit: &str,
    cookies_browser: &str,
    use_fallback_client: bool,
    use_system_certs: bool,
    mut cancel_rx: watch::Receiver<bool>,
) -> Result<String, String> {
    let path_out_file = std::env::temp_dir().join(format!("tkplay-out-{}.txt", Uuid::new_v4()));
    let path_out_str = path_out_file.to_string_lossy().to_string();

    let mut args: Vec<String> = vec![
        "--newline".into(),
        "--no-simulate".into(),
        "--progress".into(),
        "--progress-template".into(),
        "download:TKPLAY_PROG:%(progress._percent_str)s|%(progress._total_bytes_str,progress._total_bytes_estimate_str)s|%(progress._speed_str)s|%(progress._eta_str)s".into(),
        "--progress-template".into(),
        "postprocess:TKPLAY_POST:%(progress.postprocessor)s".into(),
        "--no-playlist".into(),
        "--continue".into(),
        "--no-warnings".into(),
        "--geo-bypass".into(),
        "--user-agent".into(),
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36".into(),
        "--retries".into(),
        "10".into(),
        "--fragment-retries".into(),
        "10".into(),
        "--concurrent-fragments".into(),
        "4".into(),
        "--windows-filenames".into(),
        "-P".into(),
        output_dir.to_string(),
        "-o".into(),
        format!("%(title).140s{}{}.%(ext)s", clip_name(req), download_tag(req)),
        "--print-to-file".into(),
        "after_move:%(filepath)s".into(),
        path_out_str,
        "--print".into(),
        "after_move:TKPLAY_FINAL_PATH:%(filepath)s".into(),
    ];

    if let Some(ref referer) = req.referer.as_deref().map(str::trim).filter(|s| !s.is_empty()) {
        args.push("--referer".into());
        args.push((*referer).to_string());
    }

    append_js_runtime_arg(&mut args);
    append_cookies_arg(&mut args, cookies_browser);

    if let Some(ff) = ffmpeg {
        if let Some(parent) = ff.parent() {
            args.push("--ffmpeg-location".into());
            args.push(parent.to_string_lossy().to_string());
        }
    }

    if !speed_limit.trim().is_empty() {
        args.push("--limit-rate".into());
        args.push(speed_limit.trim().to_string());
    }

    if use_system_certs {
        args.extend(SYSTEM_CERT_ARGS.map(String::from));
    }
    if use_fallback_client {
        // YouTube's "android" client now returns only images; the mobile web client is tried
        // in addition to the default clients.
        args.push("--extractor-args".into());
        args.push("youtube:player_client=default,mweb".into());
    }

    let target_ext = if req.mode == "audio" {
        let audio_fmt = req
            .audio_format
            .clone()
            .unwrap_or_else(|| "mp3".to_string());
        let audio_q = req
            .audio_bitrate
            .clone()
            .unwrap_or_else(|| "320".to_string());

        args.push("-f".into());
        args.push("bestaudio/best".into());
        if audio_fmt == "m4a" {
            // The site's own AAC is kept as it is; Opus would have to be compressed a second time.
            args.push("-S".into());
            args.push("lang,acodec:aac".into());
        }
        args.push("-x".into());
        args.push("--audio-format".into());
        args.push(audio_fmt.clone());
        args.push("--audio-quality".into());
        if audio_q == "0" {
            args.push("0".into());
        } else {
            args.push(format!("{audio_q}K"));
        }

        if req.embed_thumbnail && matches!(audio_fmt.as_str(), "mp3" | "m4a" | "opus" | "flac") {
            args.push("--embed-thumbnail".into());
        }
        if req.download_subtitles {
            args.push("--write-subs".into());
            args.push("--write-auto-subs".into());
            args.push("--sub-langs".into());
            args.push(pick("en,tr,ja", "tr,en,ja").into());
            args.push("--convert-subs".into());
            args.push("srt".into());
        }
        audio_fmt
    } else {
        let container = req.container.clone().unwrap_or_else(|| "mp4".to_string());
        append_video_args(&mut args, req);

        if req.download_subtitles {
            args.push("--write-subs".into());
            args.push("--write-auto-subs".into());
            args.push("--sub-langs".into());
            args.push(pick("en,tr,ja", "tr,en,ja").into());
            args.push("--convert-subs".into());
            args.push("srt".into());
        }

        container
    };

    if req.embed_metadata {
        args.push("--embed-metadata".into());
    }
    append_clip_args(&mut args, req);

    push_target(&mut args, &req.url);

    let mut cmd = Command::new(yt_dlp);
    configure_command(&mut cmd);
    cmd.args(&args)
        .stdout(Stdio::piped())
        .stderr(Stdio::piped());

    let mut child = cmd
        .spawn()
        .map_err(|e| tx!("Couldn't start the download: {e}", "İndirme işlemi başlatılamadı: {e}"))?;

    let stdout = child
        .stdout
        .take()
        .ok_or_else(|| tx!("Couldn't read stdout", "stdout alınamadı"))?;
    let stderr = child
        .stderr
        .take()
        .ok_or_else(|| tx!("Couldn't read stderr", "stderr alınamadı"))?;

    let mut stdout_reader = BufReader::new(stdout);
    let tasks_err = tasks.clone();
    let app_err = app.clone();
    let task_id_err = task_id.to_string();
    let clip_length = req.clip.map(|(from, to)| to - from);
    let stderr_handle = tokio::spawn(async move {
        let mut reader = BufReader::new(stderr);
        let mut line_buf = Vec::with_capacity(512);
        let mut err_buf = String::new();
        while let Ok(Some(line)) = read_lossy_line(&mut reader, &mut line_buf).await {
            let trimmed = line.trim();
            if let (Some(length), Some((key, value))) = (clip_length, trimmed.split_once('=')) {
                if key.bytes().all(|b| b.is_ascii_lowercase() || b.is_ascii_digit() || b == b'_') {
                    if let ("out_time_us", Ok(us)) = (key, value.trim().parse::<f64>()) {
                        update_running_task(&tasks_err, &app_err, &task_id_err, |t| {
                            t.status = "downloading".into();
                            t.progress = (us / 1e4 / length).clamp(0.0, 98.5);
                            t.speed = "FFmpeg".into();
                            t.eta = pick("Cutting the clip", "Klip kesiliyor").into();
                        })
                        .await;
                    }
                    continue;
                }
            }
            if handle_progress_line(&tasks_err, &app_err, &task_id_err, trimmed).await {
                continue;
            }
            err_buf.push_str(&line);
            err_buf.push('\n');
        }
        err_buf
    });

    let mut final_path: Option<String> = None;
    let mut stdout_buf = Vec::with_capacity(512);

    loop {
        tokio::select! {
            _ = cancel_rx.changed() => {
                if *cancel_rx.borrow() {
                    stop_process(&mut child).await;
                    return Err(tx!("The download was stopped.", "İndirme durduruldu."));
                }
            }
            line_res = read_lossy_line(&mut stdout_reader, &mut stdout_buf) => {
                match line_res {
                    Ok(Some(line)) => {
                        let trimmed = line.trim();
                        if let Some(path) = trimmed.strip_prefix("TKPLAY_FINAL_PATH:") {
                            let clean_path = path.trim().to_string();
                            if !clean_path.is_empty() && clean_path != "NA" {
                                final_path = Some(clean_path);
                            }
                            continue;
                        }
                        let _ = handle_progress_line(tasks, app, task_id, trimmed).await;
                    }
                    Ok(None) => break,
                    Err(_) => break,
                }
            }
        }
    }

    let status = child
        .wait()
        .await
        .map_err(|e| tx!("The download process was interrupted: {e}", "İndirme süreci beklenemedi: {e}"))?;
    let stderr_text = stderr_handle.await.unwrap_or_default();

    if !status.success() {
        let _ = tokio::fs::remove_file(&path_out_file).await;
        return Err(if stderr_text.trim().is_empty() {
            tx!("The download failed (exit code: {:?})", "İndirme başarısız (Çıkış kodu: {:?})", status.code())
        } else {
            stderr_text
        });
    }

    // 1. Exact UTF-8 file path written by yt-dlp via --print-to-file (works for ALL Unicode titles without [id]!)
    if let Ok(raw_paths) = tokio::fs::read_to_string(&path_out_file).await {
        let _ = tokio::fs::remove_file(&path_out_file).await;
        for line in raw_paths.lines().rev() {
            let p = line.trim();
            if !p.is_empty() && p != "NA" && Path::new(p).is_file() {
                return Ok(p.to_string());
            }
        }
    } else {
        let _ = tokio::fs::remove_file(&path_out_file).await;
    }

    if let Some(fp) = final_path.filter(|p| Path::new(p).is_file()) {
        return Ok(fp);
    }

    if let Some(found) = find_tagged_file(output_dir, &download_tag(req), &target_ext) {
        return Ok(found);
    }

    Err(tx!("The download finished, but the saved file couldn't be found.", "İndirme tamamlandı ancak çıktı dosyası yolu doğrulanamadı."))
}

fn find_tagged_file(output_dir: &str, tag: &str, ext: &str) -> Option<String> {
    let suffix = format!("{tag}.{ext}").to_ascii_lowercase();
    std::fs::read_dir(output_dir)
        .ok()?
        .flatten()
        .find(|e| e.file_name().to_string_lossy().to_ascii_lowercase().ends_with(&suffix))
        .map(|e| e.path().to_string_lossy().to_string())
}

/// The codecs to look for: the chosen ones, otherwise what suits the file type (MKV takes whatever is best).
fn wanted_codecs(req: &DownloadRequest) -> (Option<&str>, Option<&str>) {
    let (video, sound) = match req.container.as_deref().unwrap_or("mp4") {
        "mkv" => (None, None),
        "webm" => (Some("vp9"), Some("opus")),
        _ => (Some("h264"), Some("aac")),
    };
    (req.video_codec.as_deref().or(video), req.sound_codec.as_deref().or(sound))
}

fn video_encoder(codec: &str) -> &'static str {
    match codec {
        "h265" => "-c:v libx265 -preset veryfast -crf 22 -x265-params log-level=error -pix_fmt yuv420p",
        "vp9" => "-c:v libvpx-vp9 -deadline realtime -cpu-used 8 -row-mt 1 -b:v 0 -crf 30 -pix_fmt yuv420p",
        "av1" => "-c:v libsvtav1 -preset 9 -crf 30 -pix_fmt yuv420p",
        _ => "-c:v libx264 -preset veryfast -crf 18 -pix_fmt yuv420p",
    }
}

/// The graphics card's encoder for a codec, if this computer has one: several times faster for H.265, and the processor stays free.
async fn hardware_encoder(ffmpeg: &Path, codec: &str) -> Option<&'static str> {
    static FOUND: [tokio::sync::OnceCell<Option<&'static str>>; 2] = [const { tokio::sync::OnceCell::const_new() }; 2];
    let (at, encoders) = match codec {
        "h264" => (0, [
            "-c:v h264_nvenc -preset p5 -rc vbr -cq 21 -b:v 0 -pix_fmt yuv420p",
            "-c:v h264_amf -quality quality -rc cqp -qp_i 20 -qp_p 22 -pix_fmt yuv420p",
            "-c:v h264_qsv -global_quality 21 -pix_fmt nv12",
        ]),
        "h265" => (1, [
            "-c:v hevc_nvenc -preset p5 -rc vbr -cq 24 -b:v 0 -pix_fmt yuv420p",
            "-c:v hevc_amf -quality quality -rc cqp -qp_i 22 -qp_p 24 -pix_fmt yuv420p",
            "-c:v hevc_qsv -global_quality 23 -pix_fmt nv12",
        ]),
        _ => return None,
    };
    *FOUND[at]
        .get_or_init(|| async {
            for encoder in encoders {
                let mut cmd = Command::new(ffmpeg);
                configure_command(&mut cmd);
                cmd.args("-v error -f lavfi -i testsrc2=s=640x360 -frames:v 5".split(' ')).args(encoder.split(' ')).args(["-f", "null", "-"]);
                if cmd.output().await.is_ok_and(|o| o.status.success()) {
                    return Some(encoder);
                }
            }
            None
        })
        .await
}

fn sound_encoder(codec: &str) -> &'static str {
    match codec {
        "opus" => "-c:a libopus -b:a 160k",
        "mp3" => "-c:a libmp3lame -b:a 256k -ac 2",
        _ => "-c:a aac -b:a 192k",
    }
}

/// The filter for a changed aspect ratio.
fn aspect_filter(req: &DownloadRequest) -> Option<String> {
    let base_h = req.max_height.unwrap_or(1080).clamp(240, 2160);
    let even = |n: u32| -> u32 { (n / 2) * 2 };
    let (target_w, target_h) = match req.aspect_ratio.as_deref()? {
        "16:9" => (even((base_h * 16) / 9), even(base_h)),
        "9:16" => {
            if base_h >= 1080 {
                (1080, 1920)
            } else if base_h >= 720 {
                (720, 1280)
            } else {
                (480, 854)
            }
        }
        "4:3" => (even((base_h * 4) / 3), even(base_h)),
        "1:1" => (even(base_h), even(base_h)),
        "21:9" => (even((base_h * 21) / 9), even(base_h)),
        "custom" => {
            let cw = req.custom_width.unwrap_or(1280).clamp(128, 3840);
            let ch = req.custom_height.unwrap_or(720).clamp(128, 3840);
            (even(cw), even(ch))
        }
        _ => return None,
    };
    Some(match req.fit_mode.as_deref().unwrap_or("crop") {
        "pad" => format!(
            "scale={target_w}:{target_h}:force_original_aspect_ratio=decrease,pad={target_w}:{target_h}:(ow-iw)/2:(oh-ih)/2:black,setsar=1"
        ),
        "stretch" => format!("scale={target_w}:{target_h},setsar=1"),
        _ => format!(
            "scale={target_w}:{target_h}:force_original_aspect_ratio=increase,crop={target_w}:{target_h},setsar=1"
        ),
    })
}

/// What has to be encoded again so the file has the chosen codecs, from ffmpeg's description of it. None: kept as it is.
fn codecs_to_make(info: &str, req: &DownloadRequest) -> (Option<String>, Option<String>) {
    static STREAM: OnceLock<Regex> = OnceLock::new();
    let re = STREAM.get_or_init(|| Regex::new(r"Stream #.*?: (Video|Audio): (\w+)").unwrap());
    let has = |kind: &str| {
        re.captures_iter(info).find(|c| &c[1] == kind).map(|c| match &c[2] {
            "hevc" => "h265".to_string(),
            other => other.to_string(),
        })
    };
    let webm = req.container.as_deref() == Some("webm");
    let make = |has: Option<String>, chosen: Option<&str>, webm_holds: &[&str], webm_makes: &str| {
        let has = has?;
        match chosen {
            Some(codec) => (codec != has).then(|| codec.to_string()),
            None => (webm && !webm_holds.contains(&has.as_str())).then(|| webm_makes.to_string()),
        }
    };
    (
        make(has("Video"), req.video_codec.as_deref(), &["vp8", "vp9", "av1"], "vp9"),
        make(has("Audio"), req.sound_codec.as_deref(), &["opus", "vorbis"], "opus"),
    )
}

/// The same, with the picture encoded also when its aspect ratio changes.
fn video_to_make(info: &str, req: &DownloadRequest) -> (Option<String>, Option<String>) {
    let (video, sound) = codecs_to_make(info, req);
    let reshaped = aspect_filter(req).map(|_| wanted_codecs(req).0.unwrap_or("h264").to_string());
    (video.or(reshaped), sound)
}

/// The ffmpeg arguments that turn the downloaded file into the chosen type, codecs and aspect ratio. None: nothing to do.
///
/// `hardware`: an encoder to use instead of the processor's.
fn convert_args(info: &str, input: &Path, output: &Path, req: &DownloadRequest, hardware: Option<&str>) -> Option<Vec<String>> {
    let (video, sound) = video_to_make(info, req);
    let filter = aspect_filter(req);
    let container = req.container.as_deref().unwrap_or("mp4");
    let same_type = input.extension().and_then(|e| e.to_str()).is_some_and(|e| e.eq_ignore_ascii_case(container));
    if video.is_none() && sound.is_none() && same_type {
        return None;
    }
    let mut args: Vec<String> = ["-hide_banner", "-nostdin", "-y", "-nostats", "-loglevel", "error", "-progress", "pipe:1", "-i"].map(String::from).into();
    args.push(input.to_string_lossy().into());
    args.extend(["-map", "0:v:0", "-map", "0:a?"].map(String::from));
    if let Some(vf) = filter {
        args.extend(["-vf".into(), vf]);
    }
    args.extend(video.as_deref().map_or("-c:v copy", |v| hardware.unwrap_or(video_encoder(v))).split(' ').map(String::from));
    args.extend(sound.as_deref().map_or("-c:a copy", sound_encoder).split(' ').map(String::from));
    if container == "mp4" {
        // Apple's players and many editors open H.265 only with this tag.
        if req.video_codec.as_deref() == Some("h265") {
            args.extend(["-tag:v", "hvc1"].map(String::from));
        }
        args.extend(["-movflags", "+faststart"].map(String::from));
    }
    args.push(output.to_string_lossy().into());
    Some(args)
}

/// Gives the downloaded video the chosen file type, codecs and aspect ratio in one pass, if it doesn't have them yet.
async fn convert_video<F: Future<Output = ()>>(
    ffmpeg: &Path,
    input_path: &str,
    req: &DownloadRequest,
    mut cancel_rx: watch::Receiver<bool>,
    show: impl Fn(f64) -> F,
) -> Result<String, String> {
    let failed = |e: String| tx!("Converting the video failed: {e}", "Video dönüştürülemedi: {e}");
    let input = PathBuf::from(input_path);
    let container = req.container.as_deref().unwrap_or("mp4");
    let target = input.with_extension(container);
    let tmp = input.with_extension(format!("tkplay_tmp.{container}"));

    // Without an output ffmpeg only describes the file.
    let mut cmd = Command::new(ffmpeg);
    configure_command(&mut cmd);
    let info = cmd.args(["-hide_banner", "-i", input_path]).output().await.map_err(|e| failed(e.to_string()))?;
    let info = String::from_utf8_lossy(&info.stderr).to_string();
    let Some(mut args) = convert_args(&info, &input, &tmp, req, None) else {
        return Ok(input_path.to_string());
    };
    let mut by_processor = None;
    if let Some(codec) = video_to_make(&info, req).0 {
        if let Some(hardware) = hardware_encoder(ffmpeg, &codec).await {
            by_processor = convert_args(&info, &input, &tmp, req, Some(hardware)).map(|faster| std::mem::replace(&mut args, faster));
        }
    }
    let only_repacking = args.windows(2).any(|a| a == ["-c:v", "copy"]) && args.windows(2).any(|a| a == ["-c:a", "copy"]);
    static LENGTH: OnceLock<Regex> = OnceLock::new();
    let length = LENGTH
        .get_or_init(|| Regex::new(r"Duration: (\d+):(\d+):([\d.]+)").unwrap())
        .captures(&info)
        .map(|c| c[1].parse().unwrap_or(0.0) * 3600.0 + c[2].parse().unwrap_or(0.0) * 60.0 + c[3].parse().unwrap_or(0.0))
        .filter(|s: &f64| *s > 0.0);
    show(0.0).await;

    let (done, errors) = loop {
        let mut cmd = Command::new(ffmpeg);
        configure_command(&mut cmd);
        // No window, and below normal priority: a game or a video stays smooth meanwhile.
        #[cfg(windows)]
        cmd.creation_flags(0x0800_0000 | 0x0000_4000);
        let mut child = cmd.args(&args).stdout(Stdio::piped()).stderr(Stdio::piped()).spawn().map_err(|e| failed(e.to_string()))?;
        let mut errors = child.stderr.take().unwrap();
        let errors = tokio::spawn(async move {
            let mut raw = Vec::new();
            let _ = tokio::io::AsyncReadExt::read_to_end(&mut errors, &mut raw).await;
            String::from_utf8_lossy(&raw).to_string()
        });
        let mut lines = BufReader::new(child.stdout.take().unwrap()).lines();
        loop {
            tokio::select! {
                _ = cancel_rx.changed() => {
                    stop_process(&mut child).await;
                    let _ = tokio::fs::remove_file(&tmp).await;
                    return Err(tx!("The download was stopped.", "İndirme durduruldu."));
                }
                line = lines.next_line() => {
                    let Ok(Some(line)) = line else { break };
                    if let (Some(length), Some(Ok(us))) = (length, line.strip_prefix("out_time_us=").map(|v| v.trim().parse::<f64>())) {
                        show((us / 1e4 / length).clamp(0.0, 99.0)).await;
                    }
                }
            }
        }
        let done = child.wait().await.map_err(|e| failed(e.to_string()))?;
        let errors = errors.await.unwrap_or_default();
        // The graphics card may refuse this video (too large, or busy): the processor always can.
        match by_processor.take() {
            Some(slower) if !done.success() => args = slower,
            _ => break (done, errors),
        }
    };
    if !done.success() {
        let _ = tokio::fs::remove_file(&tmp).await;
        if only_repacking {
            // This file type can't hold what the site gave: the video stays in its own type.
            return Ok(input_path.to_string());
        }
        return Err(if errors.contains("Unknown encoder") {
            tx!("Your FFmpeg can't make this codec. Choose another codec or install the full FFmpeg.", "FFmpeg sürümünüz bu kodeki oluşturamıyor. Başka bir kodek seçin ya da FFmpeg'in tam sürümünü kurun.")
        } else {
            failed(errors.lines().last().unwrap_or("").to_string())
        });
    }
    if target != input {
        let _ = tokio::fs::remove_file(&input).await;
    }
    tokio::fs::rename(&tmp, &target).await.map_err(|e| failed(e.to_string()))?;
    Ok(target.to_string_lossy().to_string())
}

async fn handle_progress_line(
    tasks: &Arc<RwLock<Vec<DownloadTask>>>,
    app: &AppHandle,
    task_id: &str,
    trimmed: &str,
) -> bool {
    if trimmed.starts_with("TKPLAY_POST:")
        || trimmed.starts_with("[Merger]")
        || trimmed.starts_with("[ExtractAudio]")
        || trimmed.starts_with("[EmbedThumbnail]")
        || trimmed.starts_with("[Metadata]")
    {
        update_running_task(tasks, app, task_id, |t| {
            t.status = "merging".into();
            t.progress = 99.0;
            t.speed = "FFmpeg".into();
            t.eta = tx!("Merging...", "Birleştiriliyor...");
        })
        .await;
        return true;
    }

    if let Some(payload) = trimmed.strip_prefix("TKPLAY_PROG:") {
        let parts: Vec<&str> = payload.split('|').collect();
        if parts.len() >= 4 {
            let pct = parts[0]
                .trim()
                .trim_end_matches('%')
                .trim()
                .parse::<f64>()
                .unwrap_or(0.0);
            let total = parts[1].trim();
            let speed = parts[2].trim();
            let eta = parts[3].trim();

            update_running_task(tasks, app, task_id, |t| {
                t.status = "downloading".into();
                t.progress = pct.clamp(0.0, 98.5);
                if !total.is_empty() && total != "NA" && total != "N/A" {
                    t.total_size = total.to_string();
                }
                if !speed.is_empty() && speed != "NA" && speed != "Unknown" {
                    t.speed = speed.to_string();
                }
                if !eta.is_empty() && eta != "NA" && eta != "Unknown" {
                    t.eta = eta.to_string();
                }
            })
            .await;
            return true;
        }
    }

    if let Some(caps) = progress_regex().captures(trimmed) {
        let pct = caps
            .get(1)
            .and_then(|m| m.as_str().parse::<f64>().ok())
            .unwrap_or(0.0);
        let total = caps
            .get(2)
            .map(|m| m.as_str().to_string())
            .unwrap_or_else(|| "-".into());
        let speed = caps
            .get(3)
            .map(|m| m.as_str().to_string())
            .unwrap_or_else(|| "-".into());
        let eta = caps
            .get(4)
            .map(|m| m.as_str().to_string())
            .unwrap_or_else(|| "-".into());

        update_running_task(tasks, app, task_id, |t| {
            t.status = "downloading".into();
            t.progress = pct.min(98.5);
            t.total_size = total;
            t.speed = speed;
            t.eta = eta;
        })
        .await;
        return true;
    }

    false
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Uses the internet: every kind of clip comes out with the chosen length and codecs.
    #[tokio::test]
    #[ignore]
    async fn live_clips() {
        let dir = std::env::temp_dir().join(format!("tkplay-clips-{}", Uuid::new_v4()));
        std::fs::create_dir_all(&dir).unwrap();
        let yt_dlp = Path::new(&std::env::var("LOCALAPPDATA").unwrap()).join("com.tkplay.app/bin/yt-dlp.exe");
        let run = |mode: &'static str, container: &'static str, want: &'static str| {
            let (dir, yt_dlp) = (dir.clone(), yt_dlp.clone());
            async move {
                let req: DownloadRequest = serde_json::from_value(serde_json::json!({
                    "url": "https://www.youtube.com/watch?v=dQw4w9WgXcQ", "title": "", "uploader": "", "mode": mode, "qualityLabel": "",
                    "container": container, "embedThumbnail": false, "embedMetadata": true, "clip": [60.2, 66.5]
                }))
                .unwrap();
                let mut args: Vec<String> = ["--no-playlist", "--embed-metadata", "-P", dir.to_str().unwrap(), "-o"].map(String::from).into();
                args.push(format!("{container}{}.%(ext)s", clip_name(&req)));
                if mode == "audio" {
                    args.extend(["-f", "bestaudio/best", "-x", "--audio-format", container].map(String::from));
                } else {
                    args.extend(["-f", "bestvideo[height<=360]+bestaudio/best", "--merge-output-format", container].map(String::from));
                }
                append_clip_args(&mut args, &req);
                push_target(&mut args, &req.url);
                let out = Command::new(yt_dlp).args(&args).output().await.unwrap();
                let log = String::from_utf8_lossy(&out.stderr).to_string();
                assert!(out.status.success() && log.contains("out_time_us="), "{container}: {log}");
                let file = dir.join(format!("{container} (1m00.2s-1m06.5s).{container}"));
                let probe = Command::new("ffprobe").args(["-v", "error", "-show_entries", "format=duration:stream=codec_name", "-of", "csv=p=0"]).arg(&file).output().await.unwrap();
                let info = String::from_utf8_lossy(&probe.stdout).split_whitespace().collect::<Vec<_>>().join(" ");
                println!("{container}: {info}");
                let length: f64 = info.split(' ').last().unwrap().parse().unwrap();
                assert!(info.starts_with(want) && (length - 6.3).abs() < 0.15, "{info}");
            }
        };
        tokio::join!(run("video", "mp4", "h264 aac"), run("video", "webm", "vp9 opus"), run("audio", "mp3", "mp3"));
        let _ = std::fs::remove_dir_all(&dir);
    }

    /// Uses the internet: every codec comes out as chosen, whether the site has it or it has to be made.
    #[tokio::test]
    #[ignore]
    async fn live_codecs() {
        let dir = std::env::temp_dir().join(format!("tkplay-codecs-{}", Uuid::new_v4()));
        std::fs::create_dir_all(&dir).unwrap();
        let yt_dlp = Path::new(&std::env::var("LOCALAPPDATA").unwrap()).join("com.tkplay.app/bin/yt-dlp.exe");
        let run = |container: &'static str, video: Option<&'static str>, sound: Option<&'static str>, ratio: &'static str, makes: bool, want: &'static str| {
            let (dir, yt_dlp) = (dir.clone(), yt_dlp.clone());
            async move {
                let req: DownloadRequest = serde_json::from_value(serde_json::json!({
                    "url": "https://www.youtube.com/watch?v=jNQXAC9IVRw", "title": "", "uploader": "", "mode": "video", "qualityLabel": "", "maxHeight": 360,
                    "container": container, "embedThumbnail": false, "embedMetadata": true, "aspectRatio": ratio, "videoCodec": video, "soundCodec": sound
                }))
                .unwrap();
                let name = format!("{container}-{}-{}-{}", video.unwrap_or("auto"), sound.unwrap_or("auto"), ratio.replace(':', "x"));
                let mut args: Vec<String> = ["--no-playlist", "--embed-metadata", "-P", dir.to_str().unwrap(), "-o"].map(String::from).into();
                args.push(format!("{name}.%(ext)s"));
                append_video_args(&mut args, &req);
                push_target(&mut args, &req.url);
                let out = Command::new(yt_dlp).args(&args).output().await.unwrap();
                assert!(out.status.success(), "{name}: {}", String::from_utf8_lossy(&out.stderr));
                let file = std::fs::read_dir(&dir).unwrap().flatten().map(|e| e.path()).find(|p| p.file_stem().unwrap().to_str() == Some(name.as_str())).unwrap();
                let before = Command::new("ffmpeg").arg("-i").arg(&file).output().await.unwrap();
                let encoded = video_to_make(&String::from_utf8_lossy(&before.stderr), &req).0.is_some();
                let (_keep, cancel) = watch::channel(false);
                let last = std::sync::Mutex::new(-1.0);
                let done = convert_video(Path::new("ffmpeg"), file.to_str().unwrap(), &req, cancel, |p| {
                    *last.lock().unwrap() = p;
                    std::future::ready(())
                })
                .await
                .unwrap();
                let done = PathBuf::from(done);
                assert!(!encoded || *last.lock().unwrap() > 50.0, "{name}: no progress");
                let probe = Command::new("ffprobe").args(["-v", "error", "-show_entries", "format=duration:stream=codec_name", "-of", "csv=p=0"]).arg(&done).output().await.unwrap();
                let got = String::from_utf8_lossy(&probe.stdout).split_whitespace().collect::<Vec<_>>().join(" ");
                println!("{name}: {got}, video encoded: {encoded}");
                let length: f64 = got.split(' ').last().unwrap().parse().unwrap();
                assert!(got.starts_with(want) && (length - 19.0).abs() < 0.6, "{name}: {got}");
                assert_eq!(encoded, makes, "{name}");
                assert_eq!(done.extension().unwrap(), container);
            }
        };
        tokio::join!(
            run("mp4", None, None, "original", false, "h264 aac"),
            run("mp4", Some("h264"), Some("mp3"), "original", false, "h264 mp3"),
            run("mp4", Some("h265"), Some("aac"), "original", true, "hevc aac"),
            run("mp4", Some("vp9"), Some("opus"), "original", false, "vp9 opus"),
            run("webm", None, None, "1:1", true, "vp9 opus"),
        );
        tokio::join!(
            run("mkv", Some("vp9"), Some("aac"), "original", false, "vp9 aac"),
            run("mp4", Some("av1"), None, "4:3", true, "av1 aac"),
            run("webm", Some("av1"), None, "original", false, "av1 opus"),
        );
        let _ = std::fs::remove_dir_all(&dir);
    }

    /// Uses ffmpeg: a conversion stopped halfway ends at once and leaves the downloaded file as it was; then it can be done again.
    #[tokio::test]
    #[ignore]
    async fn live_stop_converting() {
        let dir = std::env::temp_dir().join(format!("tkplay-stop-{}", Uuid::new_v4()));
        std::fs::create_dir_all(&dir).unwrap();
        let file = dir.join("a.tk1.mkv");
        let made = Command::new("ffmpeg").args("-v error -f lavfi -i testsrc2=s=1920x1080:r=30:d=12 -f lavfi -i sine=d=12 -c:v libvpx-vp9 -deadline realtime -cpu-used 8 -row-mt 1 -b:v 2M -c:a libopus".split(' ')).arg(&file).output().await.unwrap();
        assert!(made.status.success());
        let size = std::fs::metadata(&file).unwrap().len();
        for codec in ["h264", "h265"] {
            println!("{codec}: {:?}", hardware_encoder(Path::new("ffmpeg"), codec).await);
        }
        let req: DownloadRequest = serde_json::from_value(serde_json::json!({
            "url": "", "title": "", "uploader": "", "mode": "video", "qualityLabel": "", "container": "mp4", "videoCodec": "h265", "soundCodec": "aac", "embedThumbnail": false, "embedMetadata": false
        }))
        .unwrap();
        let (stop, cancel) = watch::channel(false);
        let result = convert_video(Path::new("ffmpeg"), file.to_str().unwrap(), &req, cancel, |p| {
            if p > 5.0 {
                let _ = stop.send(true);
            }
            std::future::ready(())
        })
        .await;
        assert!(result.is_err());
        let left: Vec<_> = std::fs::read_dir(&dir).unwrap().flatten().map(|e| e.file_name()).collect();
        assert_eq!((left, std::fs::metadata(&file).unwrap().len()), (vec!["a.tk1.mkv".into()], size));
        let (_keep, cancel) = watch::channel(false);
        let started = std::time::Instant::now();
        let done = convert_video(Path::new("ffmpeg"), file.to_str().unwrap(), &req, cancel, |_| std::future::ready(())).await.unwrap();
        println!("12 s of 1080p to H.265 in {:.1} s", started.elapsed().as_secs_f32());
        assert!(done.ends_with("a.tk1.mp4") && !file.exists() && std::fs::read_dir(&dir).unwrap().count() == 1, "{done}");
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn only_what_differs_is_encoded() {
        let info = "Duration: 00:00:19.00\n  Stream #0:0[0x1](und): Video: vp9 (Profile 0) (vp09), yuv420p\n  Stream #0:1(eng): Audio: aac (LC), 44100 Hz";
        let args = |file: &str, rest: serde_json::Value| {
            let mut all = serde_json::json!({ "url": "", "title": "", "uploader": "", "mode": "video", "qualityLabel": "", "embedThumbnail": false, "embedMetadata": false });
            all.as_object_mut().unwrap().extend(rest.as_object().unwrap().clone());
            convert_args(info, Path::new(file), Path::new("out"), &serde_json::from_value(all).unwrap(), None).map(|a| a.join(" "))
        };
        // Nothing chosen, or already as chosen: the file isn't touched.
        assert_eq!(args("a.mp4", serde_json::json!({ "container": "mp4" })), None);
        assert_eq!(args("a.mkv", serde_json::json!({ "container": "mkv", "videoCodec": "vp9", "soundCodec": "aac" })), None);
        let h264 = args("a.mp4", serde_json::json!({ "container": "mp4", "videoCodec": "h264" })).unwrap();
        assert!(h264.contains("libx264") && h264.contains("-c:a copy"), "{h264}");
        let sound = args("a.mp4", serde_json::json!({ "container": "mp4", "soundCodec": "mp3" })).unwrap();
        assert!(sound.contains("-c:v copy") && sound.contains("libmp3lame"), "{sound}");
        // WEBM can't hold AAC; another file type alone needs no encoding.
        let webm = args("a.mkv", serde_json::json!({ "container": "webm" })).unwrap();
        assert!(webm.contains("-c:v copy") && webm.contains("libopus"), "{webm}");
        let moved = args("a.mkv", serde_json::json!({ "container": "mp4" })).unwrap();
        assert!(moved.contains("-c:v copy -c:a copy"), "{moved}");
    }

    #[test]
    fn two_songs_with_the_same_name_keep_separate_files_and_subtitles() {
        let dir = std::env::temp_dir().join(format!("tkplay-final-{}", Uuid::new_v4()));
        std::fs::create_dir_all(&dir).unwrap();
        let request = |url: &str, mode: &str| -> DownloadRequest {
            serde_json::from_value(serde_json::json!({
                "url": url, "title": "", "uploader": "", "mode": mode, "qualityLabel": "",
                "embedThumbnail": false, "embedMetadata": false, "downloadSubtitles": false
            }))
            .unwrap()
        };
        let clip = DownloadRequest { clip: Some((65.0, 72.54)), ..request("https://x/a", "audio") };
        assert_eq!((clip.saved_url().as_str(), clip_name(&clip).as_str()), ("https://x/a#t=65.0,72.5", " (1m05s-1m12.5s)"));
        assert_ne!(download_tag(&clip), download_tag(&request("https://x/a", "audio")));
        assert!(crate::models::is_clip_url(&clip.saved_url()) && !crate::models::is_clip_url("https://x/a#t=65"));
        let (url_a, url_b) = ("https://x/a", "https://x/b");
        // Keeps the side files apart when the audio and video of the same link download together.
        assert_ne!(download_tag(&request(url_a, "audio")), download_tag(&request(url_a, "video")));
        let finish = |url: &str, body: &str, owner: &str| {
            let tag = download_tag(&request(url, "audio"));
            let tmp = dir.join(format!("Şarkı 100%{tag}.mp3"));
            std::fs::write(&tmp, body).unwrap();
            std::fs::write(dir.join(format!("Şarkı 100%{tag}.tr.srt")), body).unwrap();
            finalize_file_name(&tmp.to_string_lossy(), &tag, |_| owner == url)
        };

        let a = finish(url_a, "A", "");
        assert!(a.ends_with("Şarkı 100%.mp3"), "{a}");
        let b = finish(url_b, "B", url_a);
        assert!(b.ends_with("Şarkı 100% (1).mp3"), "{b}");
        assert_eq!(std::fs::read_to_string(&a).unwrap(), "A");
        assert_eq!(std::fs::read_to_string(dir.join("Şarkı 100% (1).tr.srt")).unwrap(), "B");

        // When the same link is downloaded again, it replaces the old one.
        assert_eq!(finish(url_a, "A2", url_a), a);
        assert_eq!(std::fs::read_to_string(&a).unwrap(), "A2");
        assert_eq!(std::fs::read_dir(&dir).unwrap().count(), 4);
        std::fs::remove_dir_all(&dir).unwrap();
    }
}
