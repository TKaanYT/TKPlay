use crate::i18n::pick;
use crate::db::Database;
use crate::extensions;
use crate::models::{BrowserFileDownload, BrowserStateSnapshot, BrowserTabInfo};
use chrono::Utc;
use serde::Serialize;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex, MutexGuard};
use tauri::webview::{DownloadEvent, PageLoadEvent};
use tauri::{
    AppHandle, Emitter, LogicalPosition, LogicalSize, Manager, Runtime, Url, WebviewBuilder, WebviewUrl,
};
use uuid::Uuid;

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct BrowserActionEvent {
    pub action: String, // "inspect" | "playlist" | "quick_audio" | "save_playlist" | "stream"
    pub url: String,
    pub referer: Option<String>,
}

#[derive(Debug, Clone, Copy, PartialEq)]
struct ViewportBounds {
    x: f64,
    y: f64,
    width: f64,
    height: f64,
    visible: bool,
}

impl Default for ViewportBounds {
    fn default() -> Self {
        Self {
            x: 248.0,
            y: 120.0,
            width: 980.0,
            height: 640.0,
            visible: false,
        }
    }
}

struct BrowserInner {
    tabs: Vec<BrowserTabInfo>,
    active_tab_id: Option<String>,
    bounds: ViewportBounds,
    download_dir: PathBuf,
    browser_downloads: Vec<BrowserFileDownload>,
}

pub(crate) fn unique_download_path(dir: &Path, file_name: &str) -> PathBuf {
    let clean_name: String = file_name
        .chars()
        .map(|c| {
            if matches!(c, '<' | '>' | ':' | '"' | '/' | '\\' | '|' | '?' | '*') {
                '_'
            } else {
                c
            }
        })
        .collect();
    let base_name = if clean_name.trim().is_empty() {
        "dosya".to_string()
    } else {
        clean_name.trim().to_string()
    };

    let candidate = dir.join(&base_name);
    if !candidate.exists() {
        return candidate;
    }

    let p = Path::new(&base_name);
    let stem = p
        .file_stem()
        .and_then(|s| s.to_str())
        .unwrap_or("dosya");
    let ext = p.extension().and_then(|e| e.to_str());

    for n in 1..1000 {
        let numbered = match ext {
            Some(e) if !e.is_empty() => format!("{stem} ({n}).{e}"),
            _ => format!("{stem} ({n})"),
        };
        let cand = dir.join(numbered);
        if !cand.exists() {
            return cand;
        }
    }
    dir.join(format!("{}-{}", Uuid::new_v4().simple(), base_name))
}

/// Any website can open the address used by the extension button, so only real web links are accepted.
fn is_web_url(raw: &str) -> bool {
    Url::parse(raw).is_ok_and(|u| matches!(u.scheme(), "http" | "https"))
}

pub struct EmbeddedBrowserManager {
    inner: Mutex<BrowserInner>,
    blocked_ads_count: AtomicU64,
    adblock_enabled: AtomicBool,
}

fn new_tab_title(incognito: bool) -> String {
    if incognito {
        tx!("Private Tab", "Gizli Sekme")
    } else {
        tx!("New Tab", "Yeni Sekme")
    }
}

impl EmbeddedBrowserManager {
    pub fn new(adblock_enabled: bool, saved_download_dir: Option<String>) -> Self {
        let default_dl = saved_download_dir
            .map(PathBuf::from)
            .filter(|p| p.is_dir())
            .or_else(dirs::download_dir)
            .unwrap_or_else(|| PathBuf::from("."));
        Self {
            inner: Mutex::new(BrowserInner {
                tabs: Vec::new(),
                active_tab_id: None,
                bounds: ViewportBounds::default(),
                download_dir: default_dl,
                browser_downloads: Vec::new(),
            }),
            blocked_ads_count: AtomicU64::new(0),
            adblock_enabled: AtomicBool::new(adblock_enabled),
        }
    }

    fn lock_inner(&self) -> MutexGuard<'_, BrowserInner> {
        self.inner.lock().unwrap_or_else(|e| e.into_inner())
    }

    pub fn set_adblock_enabled(&self, enabled: bool) {
        self.adblock_enabled.store(enabled, Ordering::Relaxed);
    }

    pub fn set_download_dir(&self, app: &AppHandle, dir: &str) -> Result<BrowserStateSnapshot, String> {
        let p = PathBuf::from(dir.trim());
        if !p.is_dir() {
            return Err(tx!("Choose a valid folder.", "Geçerli bir klasör seçin."));
        }
        {
            let mut guard = self.lock_inner();
            guard.download_dir = p;
        }
        let snap = self.snapshot();
        self.emit_state(app);
        Ok(snap)
    }

    pub fn clear_browser_downloads(&self, app: &AppHandle) -> BrowserStateSnapshot {
        {
            let mut guard = self.lock_inner();
            guard
                .browser_downloads
                .retain(|d| d.status == "downloading");
        }
        let snap = self.snapshot();
        self.emit_state(app);
        snap
    }

    pub fn snapshot(&self) -> BrowserStateSnapshot {
        let guard = self.lock_inner();
        BrowserStateSnapshot {
            tabs: guard
                .tabs
                .iter()
                .cloned()
                .map(|mut tab| {
                    // The language may have changed since the tab was opened.
                    if tab.url == "tkplay://newtab" {
                        tab.title = new_tab_title(tab.incognito);
                    }
                    tab
                })
                .collect(),
            active_tab_id: guard.active_tab_id.clone(),
            blocked_ads_count: self.blocked_ads_count.load(Ordering::Relaxed),
            browser_download_dir: guard.download_dir.to_string_lossy().to_string(),
            browser_downloads: guard.browser_downloads.clone(),
        }
    }

    fn emit_state(&self, app: &AppHandle) {
        let snap = self.snapshot();
        let _ = app.emit("browser-state-changed", snap);
    }

    pub fn normalize_url(raw: &str, search_engine: &str) -> Result<Url, String> {
        let trimmed = raw.trim();
        if trimmed.is_empty() {
            return Url::parse("https://www.google.com").map_err(|e| e.to_string());
        }
        if trimmed.starts_with("http://") || trimmed.starts_with("https://") {
            return Url::parse(trimmed).map_err(|e| tx!("Invalid address: {e}", "Geçersiz adres: {e}"));
        }
        let lower = trimmed.to_ascii_lowercase();
        if lower == "localhost"
            || lower.starts_with("localhost:")
            || lower.starts_with("localhost/")
            || lower.starts_with("127.0.0.1")
        {
            if let Ok(u) = Url::parse(&format!("http://{trimmed}")) {
                return Ok(u);
            }
        }
        // Check if input looks like a domain/URL (e.g. google.com, youtube.com/watch?v=...)
        if !trimmed.contains(' ') && trimmed.contains('.') && !trimmed.starts_with('.') {
            let host_part = trimmed.split('/').next().unwrap_or(trimmed);
            let host_no_port = host_part.split(':').next().unwrap_or(host_part);
            if let Some(tld) = host_no_port.rsplit('.').next() {
                if tld.len() >= 2 && tld.chars().all(|c| c.is_ascii_alphabetic()) {
                    if let Ok(u) = Url::parse(&format!("https://{trimmed}")) {
                        return Ok(u);
                    }
                }
            }
        }
        match search_engine {
            "duckduckgo" => Url::parse_with_params("https://duckduckgo.com/", &[("q", trimmed)]),
            "bing" => Url::parse_with_params("https://www.bing.com/search", &[("q", trimmed)]),
            "youtube" => {
                Url::parse_with_params("https://www.youtube.com/results", &[("search_query", trimmed)])
            }
            _ => Url::parse_with_params("https://www.google.com/search", &[("q", trimmed)]),
        }
        .map_err(|e| tx!("Couldn't build the search address: {e}", "Arama adresi oluşturulamadı: {e}"))
    }

    fn spawn_webview_for_tab(
        self: &Arc<Self>,
        app: &AppHandle,
        db: &Database,
        tab_id: &str,
        parsed: Url,
        incognito: bool,
        bounds: ViewportBounds,
        show_now: bool,
    ) -> Result<(), String> {
        let main_win = app
            .get_window("main")
            .ok_or_else(|| tx!("The main window wasn't found.", "Ana pencere bulunamadı."))?;

        let exts = db.list_extensions().unwrap_or_default();
        let adblock_on = exts.iter().any(|e| e.id == "ciel-adshield" && e.enabled);
        self.set_adblock_enabled(adblock_on);

        let app_nav = app.clone();
        let mgr_nav = Arc::clone(self);
        let tab_id_nav = tab_id.to_string();

        let app_title = app.clone();
        let mgr_title = Arc::clone(self);
        let tab_id_title = tab_id.to_string();

        let app_load = app.clone();
        let mgr_load = Arc::clone(self);
        let tab_id_load = tab_id.to_string();

        let app_dl = app.clone();
        let mgr_dl = Arc::clone(self);

        // NOTE: Do NOT call `.auto_resize()` here! `auto_resize` fights with our
        // ResizeObserver layout and shifts the child HWND over top of HTML buttons.
        let mut builder = WebviewBuilder::new(tab_id, WebviewUrl::External(parsed))
            .incognito(incognito)
            .on_download(move |_wv, event| {
                match event {
                    DownloadEvent::Requested { url, destination } => {
                        let suggested_name = destination
                            .file_name()
                            .and_then(|n| n.to_str())
                            .map(|s| s.to_string())
                            .filter(|s| !s.trim().is_empty())
                            .unwrap_or_else(|| {
                                url.path_segments()
                                    .and_then(|mut s| s.next_back())
                                    .filter(|s| !s.trim().is_empty())
                                    .unwrap_or("dosya")
                                    .to_string()
                            });

                        let target_dir = {
                            let guard = mgr_dl.lock_inner();
                            guard.download_dir.clone()
                        };
                        let _ = std::fs::create_dir_all(&target_dir);
                        let target_path = unique_download_path(&target_dir, &suggested_name);
                        let final_name = target_path
                            .file_name()
                            .and_then(|n| n.to_str())
                            .unwrap_or(&suggested_name)
                            .to_string();

                        *destination = target_path.clone();

                        let entry = BrowserFileDownload {
                            id: Uuid::new_v4().to_string(),
                            file_name: final_name,
                            url: url.to_string(),
                            file_path: target_path.to_string_lossy().to_string(),
                            status: "downloading".into(),
                            started_at: Utc::now().to_rfc3339(),
                        };

                        {
                            let mut guard = mgr_dl.lock_inner();
                            guard.browser_downloads.insert(0, entry.clone());
                            guard.browser_downloads.truncate(40);
                        }
                        let _ = app_dl.emit("browser-file-download", &entry);
                        mgr_dl.emit_state(&app_dl);
                        true
                    }
                    DownloadEvent::Finished { url, path, success } => {
                        let url_s = url.to_string();
                        let updated = {
                            let mut guard = mgr_dl.lock_inner();
                            if let Some(item) = guard
                                .browser_downloads
                                .iter_mut()
                                .find(|d| d.url == url_s && d.status == "downloading")
                            {
                                item.status = if success {
                                    "completed".into()
                                } else {
                                    "failed".into()
                                };
                                if let Some(ref p) = path {
                                    item.file_path = p.to_string_lossy().to_string();
                                }
                                Some(item.clone())
                            } else {
                                None
                            }
                        };
                        if let Some(ev) = updated {
                            let _ = app_dl.emit("browser-file-download", &ev);
                        }
                        mgr_dl.emit_state(&app_dl);
                        true
                    }
                    _ => true,
                }
            })
            .on_navigation(move |nav_url| {
                // The app's own internal addresses can't be opened in website tabs.
                if matches!(
                    nav_url.host_str(),
                    Some("tauri.localhost" | "ipc.localhost" | "asset.localhost")
                ) {
                    return false;
                }
                if nav_url.host_str() == Some("tkplay.internal") {
                    let mut action = "inspect".to_string();
                    let mut target_url = String::new();
                    let mut referer: Option<String> = None;
                    let mut count: u64 = 1;
                    for (k, v) in nav_url.query_pairs() {
                        if k == "type" {
                            action = v.into_owned();
                        } else if k == "url" {
                            target_url = v.into_owned();
                        } else if k == "referer" {
                            let r = v.into_owned();
                            if is_web_url(&r) {
                                referer = Some(r);
                            }
                        } else if k == "count" {
                            count = v.parse::<u64>().unwrap_or(1).min(100);
                        }
                    }
                    if action == "ad_blocked" {
                        mgr_nav
                            .blocked_ads_count
                            .fetch_add(count, Ordering::Relaxed);
                        return false;
                    }
                    if is_web_url(&target_url) {
                        let _ = app_nav.emit(
                            "ciel-browser-action",
                            BrowserActionEvent {
                                action,
                                url: target_url,
                                referer,
                            },
                        );
                    }
                    return false;
                }

                // Rust-level ad/tracker domain blocking
                if mgr_nav.adblock_enabled.load(Ordering::Relaxed) {
                    if let Some(host) = nav_url.host_str() {
                        if extensions::is_ad_domain(host) {
                            mgr_nav.blocked_ads_count.fetch_add(1, Ordering::Relaxed);
                            return false;
                        }
                    }
                }

                let url_str = nav_url.as_str();
                if url_str.starts_with("http://") || url_str.starts_with("https://") {
                    let changed = {
                        let mut guard = mgr_nav.lock_inner();
                        if let Some(tab) = guard.tabs.iter_mut().find(|t| t.id == tab_id_nav) {
                            if tab.url != "tkplay://newtab" && tab.url != url_str {
                                tab.url = url_str.to_string();
                                true
                            } else {
                                false
                            }
                        } else {
                            false
                        }
                    };
                    if changed {
                        mgr_nav.emit_state(&app_nav);
                    }
                }
                true
            })
            .on_document_title_changed(move |wv, title| {
                let clean = title.trim();
                let live_url = wv
                    .url()
                    .ok()
                    .map(|u| u.to_string())
                    .filter(|u| u.starts_with("http://") || u.starts_with("https://"));

                let changed = {
                    let mut guard = mgr_title.lock_inner();
                    if let Some(tab) = guard.tabs.iter_mut().find(|t| t.id == tab_id_title) {
                        if tab.url == "tkplay://newtab" {
                            false
                        } else {
                            let mut diff = false;
                            if !clean.is_empty() && tab.title != clean {
                                tab.title = clean.to_string();
                                diff = true;
                            }
                            if let Some(u) = live_url {
                                if tab.url != u {
                                    tab.url = u;
                                    diff = true;
                                }
                            }
                            diff
                        }
                    } else {
                        false
                    }
                };
                if changed {
                    mgr_title.emit_state(&app_title);
                }
            })
            .on_page_load(move |_wv, payload| {
                let is_loading = matches!(payload.event(), PageLoadEvent::Started);
                let url_str = payload.url().to_string();
                let changed = {
                    let mut guard = mgr_load.lock_inner();
                    if let Some(tab) = guard.tabs.iter_mut().find(|t| t.id == tab_id_load) {
                        if tab.url == "tkplay://newtab" {
                            false
                        } else {
                            let mut diff = tab.loading != is_loading;
                            tab.loading = is_loading;
                            if (url_str.starts_with("http://") || url_str.starts_with("https://"))
                                && tab.url != url_str
                            {
                                tab.url = url_str;
                                diff = true;
                            }
                            diff
                        }
                    } else {
                        false
                    }
                };
                if changed {
                    mgr_load.emit_state(&app_load);
                }
            });

        for script in extensions::build_init_scripts(&exts) {
            builder = builder.initialization_script(script);
        }

        let w = bounds.width.max(120.0);
        let h = bounds.height.max(120.0);

        let webview = main_win
            .add_child(
                builder,
                LogicalPosition::new(bounds.x, bounds.y),
                LogicalSize::new(w, h),
            )
            .map_err(|e| tx!("Couldn't create the tab: {e}", "Gömülü sekme oluşturulamadı: {e}"))?;

        if !show_now || !bounds.visible || bounds.width < 10.0 || bounds.height < 10.0 {
            let _ = webview.hide();
        } else {
            let _ = webview.show();
        }

        Ok(())
    }

    pub fn create_tab(
        self: &Arc<Self>,
        app: &AppHandle,
        db: &Database,
        raw_url: &str,
        incognito: bool,
        search_engine: &str,
    ) -> Result<BrowserStateSnapshot, String> {
        let trimmed = raw_url.trim();
        let is_newtab = trimmed.is_empty() || trimmed == "tkplay://newtab";
        let tab_id = format!("tab-{}", Uuid::new_v4().simple());

        if is_newtab {
            let prev_active = {
                let mut guard = self.lock_inner();
                let prev = guard.active_tab_id.clone();
                guard.tabs.push(BrowserTabInfo {
                    id: tab_id.clone(),
                    title: new_tab_title(incognito),
                    url: "tkplay://newtab".to_string(),
                    incognito,
                    loading: false,
                });
                guard.active_tab_id = Some(tab_id);
                prev
            };

            if let Some(prev_id) = prev_active {
                if let Some(prev_wv) = app.get_webview(&prev_id) {
                    let _ = prev_wv.hide();
                }
            }

            let snap = self.snapshot();
            self.emit_state(app);
            return Ok(snap);
        }

        let parsed = Self::normalize_url(trimmed, search_engine)?;
        let initial_title = parsed
            .host_str()
            .unwrap_or(pick("New Tab", "Yeni Sekme"))
            .trim_start_matches("www.")
            .to_string();

        let (prev_active, bounds) = {
            let mut guard = self.lock_inner();
            let prev = guard.active_tab_id.clone();
            guard.tabs.push(BrowserTabInfo {
                id: tab_id.clone(),
                title: if incognito {
                    tx!("Private · {initial_title}", "Gizli · {initial_title}")
                } else {
                    initial_title
                },
                url: parsed.to_string(),
                incognito,
                loading: true,
            });
            guard.active_tab_id = Some(tab_id.clone());
            (prev, guard.bounds)
        };

        if let Some(prev_id) = prev_active {
            if let Some(prev_wv) = app.get_webview(&prev_id) {
                let _ = prev_wv.hide();
            }
        }

        if let Err(err) = self.spawn_webview_for_tab(app, db, &tab_id, parsed, incognito, bounds, true)
        {
            let mut guard = self.lock_inner();
            guard.tabs.retain(|t| t.id != tab_id);
            guard.active_tab_id = guard.tabs.last().map(|t| t.id.clone());
            return Err(err);
        }

        let snap = self.snapshot();
        self.emit_state(app);
        Ok(snap)
    }

    pub fn switch_tab(&self, app: &AppHandle, tab_id: &str) -> Result<BrowserStateSnapshot, String> {
        let (all_ids, bounds, active_is_newtab) = {
            let mut guard = self.lock_inner();
            let target = match guard.tabs.iter().find(|t| t.id == tab_id) {
                Some(t) => t.clone(),
                None => return Err(tx!("The tab wasn't found.", "Sekme bulunamadı.")),
            };
            guard.active_tab_id = Some(tab_id.to_string());
            let ids: Vec<String> = guard.tabs.iter().map(|t| t.id.clone()).collect();
            (ids, guard.bounds, target.url == "tkplay://newtab")
        };

        for id in all_ids {
            if let Some(wv) = app.get_webview(&id) {
                if !active_is_newtab
                    && id == tab_id
                    && bounds.visible
                    && bounds.width >= 10.0
                    && bounds.height >= 10.0
                {
                    let _ = wv.set_position(LogicalPosition::new(bounds.x, bounds.y));
                    let _ = wv.set_size(LogicalSize::new(bounds.width, bounds.height));
                    let _ = wv.show();
                } else {
                    let _ = wv.hide();
                }
            }
        }

        let snap = self.snapshot();
        self.emit_state(app);
        Ok(snap)
    }

    pub fn close_tab(&self, app: &AppHandle, tab_id: &str) -> Result<BrowserStateSnapshot, String> {
        if let Some(wv) = app.get_webview(tab_id) {
            let _ = wv.close();
        }

        let (next_active, next_is_newtab, bounds) = {
            let mut guard = self.lock_inner();
            let pos = guard.tabs.iter().position(|t| t.id == tab_id);
            if let Some(idx) = pos {
                guard.tabs.remove(idx);
                if guard.active_tab_id.as_deref() == Some(tab_id) {
                    guard.active_tab_id = if guard.tabs.is_empty() {
                        None
                    } else {
                        let next_idx = idx.min(guard.tabs.len() - 1);
                        Some(guard.tabs[next_idx].id.clone())
                    };
                }
            }
            let is_nt = guard
                .active_tab_id
                .as_ref()
                .and_then(|aid| guard.tabs.iter().find(|t| &t.id == aid))
                .map(|t| t.url == "tkplay://newtab")
                .unwrap_or(true);
            (guard.active_tab_id.clone(), is_nt, guard.bounds)
        };

        if let Some(active_id) = next_active {
            if let Some(wv) = app.get_webview(&active_id) {
                if !next_is_newtab && bounds.visible && bounds.width >= 10.0 && bounds.height >= 10.0
                {
                    let _ = wv.set_position(LogicalPosition::new(bounds.x, bounds.y));
                    let _ = wv.set_size(LogicalSize::new(bounds.width, bounds.height));
                    let _ = wv.show();
                } else {
                    let _ = wv.hide();
                }
            }
        }

        let snap = self.snapshot();
        self.emit_state(app);
        Ok(snap)
    }

    pub fn navigate_tab(
        self: &Arc<Self>,
        app: &AppHandle,
        db: &Database,
        tab_id: &str,
        raw_url: &str,
        search_engine: &str,
    ) -> Result<BrowserStateSnapshot, String> {
        let trimmed = raw_url.trim();
        if trimmed.is_empty() || trimmed == "tkplay://newtab" {
            if let Some(wv) = app.get_webview(tab_id) {
                let _ = wv.close();
            }
            {
                let mut guard = self.lock_inner();
                if let Some(tab) = guard.tabs.iter_mut().find(|t| t.id == tab_id) {
                    tab.url = "tkplay://newtab".to_string();
                    tab.title = new_tab_title(tab.incognito);
                    tab.loading = false;
                }
            }
            let snap = self.snapshot();
            self.emit_state(app);
            return Ok(snap);
        }

        let parsed = Self::normalize_url(trimmed, search_engine)?;
        let (incognito, bounds, is_active) = {
            let mut guard = self.lock_inner();
            let is_act = guard.active_tab_id.as_deref() == Some(tab_id);
            let b = guard.bounds;
            let mut inc = false;
            if let Some(tab) = guard.tabs.iter_mut().find(|t| t.id == tab_id) {
                tab.url = parsed.to_string();
                tab.loading = true;
                let host = parsed
                    .host_str()
                    .unwrap_or(pick("Loading...", "Yükleniyor..."))
                    .trim_start_matches("www.");
                tab.title = if tab.incognito {
                    tx!("Private · {host}", "Gizli · {host}")
                } else {
                    host.to_string()
                };
                inc = tab.incognito;
            }
            (inc, b, is_act)
        };

        if let Some(wv) = app.get_webview(tab_id) {
            wv.navigate(parsed.clone())
                .map_err(|e| tx!("Couldn't open the page: {e}", "Sayfaya gidilemedi: {e}"))?;
            if is_active && bounds.visible && bounds.width >= 10.0 && bounds.height >= 10.0 {
                let _ = wv.set_position(LogicalPosition::new(bounds.x, bounds.y));
                let _ = wv.set_size(LogicalSize::new(bounds.width, bounds.height));
                let _ = wv.show();
            }
        } else {
            self.spawn_webview_for_tab(app, db, tab_id, parsed, incognito, bounds, is_active)?;
        }

        let snap = self.snapshot();
        self.emit_state(app);
        Ok(snap)
    }

    pub fn tab_control(&self, app: &AppHandle, tab_id: &str, action: &str) -> Result<(), String> {
        let Some(wv) = app.get_webview(tab_id) else {
            return Ok(());
        };
        let js = match action {
            "back" => "window.history.back();",
            "forward" => "window.history.forward();",
            "reload" => "window.location.reload();",
            _ => return Ok(()),
        };
        wv.eval(js)
            .map_err(|e| tx!("Couldn't run the browser command: {e}", "Tarayıcı komutu çalıştırılamadı: {e}"))
    }

    pub fn reload_active_tab_with_extensions(
        self: &Arc<Self>,
        app: &AppHandle,
        db: &Database,
    ) -> Result<BrowserStateSnapshot, String> {
        let (active_tab, bounds) = {
            let guard = self.lock_inner();
            let active = guard
                .active_tab_id
                .as_ref()
                .and_then(|id| guard.tabs.iter().find(|t| &t.id == id))
                .cloned();
            (active, guard.bounds)
        };

        if let Some(tab) = active_tab {
            if tab.url != "tkplay://newtab" {
                if let Some(wv) = app.get_webview(&tab.id) {
                    let _ = wv.close();
                }
                let parsed = Self::normalize_url(&tab.url, "google")?;
                self.spawn_webview_for_tab(app, db, &tab.id, parsed, tab.incognito, bounds, true)?;
            }
        }

        let snap = self.snapshot();
        self.emit_state(app);
        Ok(snap)
    }

    pub fn get_active_live_url(&self, app: &AppHandle) -> Option<String> {
        let active_id = {
            let guard = self.lock_inner();
            guard.active_tab_id.clone()
        }?;

        let live_url = app
            .get_webview(&active_id)
            .and_then(|wv| wv.url().ok())
            .map(|u| u.to_string())
            .filter(|u| u.starts_with("http://") || u.starts_with("https://"));

        if let Some(ref u) = live_url {
            let changed = {
                let mut guard = self.lock_inner();
                if let Some(tab) = guard.tabs.iter_mut().find(|t| t.id == active_id) {
                    if tab.url != "tkplay://newtab" && &tab.url != u {
                        tab.url = u.clone();
                        true
                    } else {
                        false
                    }
                } else {
                    false
                }
            };
            if changed {
                self.emit_state(app);
            }
            return live_url;
        }

        let guard = self.lock_inner();
        guard
            .tabs
            .iter()
            .find(|t| t.id == active_id)
            .map(|t| t.url.clone())
            .filter(|u| u != "tkplay://newtab")
    }

    /// Shows the active tab again when the window comes back.
    pub fn show_current<R: Runtime>(&self, app: &AppHandle<R>) {
        let b = self.lock_inner().bounds;
        let _ = self.set_bounds(app, b.x, b.y, b.width, b.height, b.visible);
    }

    pub fn set_bounds<R: Runtime>(
        &self,
        app: &AppHandle<R>,
        x: f64,
        y: f64,
        width: f64,
        height: f64,
        visible: bool,
    ) -> Result<(), String> {
        let next = ViewportBounds {
            x: x.round(),
            y: y.round(),
            width: width.round(),
            height: height.round(),
            visible,
        };

        let (all_ids, active_id, active_is_newtab) = {
            let mut guard = self.lock_inner();
            let is_nt = guard
                .active_tab_id
                .as_ref()
                .and_then(|aid| guard.tabs.iter().find(|t| &t.id == aid))
                .map(|t| t.url == "tkplay://newtab")
                .unwrap_or(true);
            guard.bounds = next;
            (
                guard.tabs.iter().map(|t| t.id.clone()).collect::<Vec<_>>(),
                guard.active_tab_id.clone(),
                is_nt,
            )
        };

        for id in all_ids {
            if let Some(wv) = app.get_webview(&id) {
                let is_active = active_id.as_deref() == Some(id.as_str());
                if next.visible
                    && !active_is_newtab
                    && is_active
                    && next.width >= 10.0
                    && next.height >= 10.0
                {
                    let _ = wv.set_position(LogicalPosition::new(next.x, next.y));
                    let _ = wv.set_size(LogicalSize::new(next.width, next.height));
                    let _ = wv.show();
                } else {
                    let _ = wv.hide();
                }
            }
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sites_can_only_hand_over_real_web_links() {
        assert!(is_web_url("https://www.youtube.com/watch?v=abc"));
        for bad in ["--config-locations=\\\\host\\x", "-o x", "file:///C:/x", "javascript:1", "ytsearch:x", ""] {
            assert!(!is_web_url(bad), "{bad}");
        }
    }
}
