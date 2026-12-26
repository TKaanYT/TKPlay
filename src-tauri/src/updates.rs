//! Automatic updates. TKPlay looks at the newest release on GitHub, downloads its setup file in the background
//! and installs it when the user agrees. Only setup files signed with the project's own key are accepted.
use futures_util::StreamExt;
use minisign_verify::{PublicKey, Signature};
use serde::{Deserialize, Serialize};
use std::path::{Path, PathBuf};
use std::sync::Mutex;
use std::time::Duration;
use tauri::{AppHandle, Emitter, Manager};
use tokio::io::AsyncWriteExt;

const RELEASES: &str = "https://github.com/TKaanYT/TKPlay/releases";
const PUBLIC_KEY: &str = "RWRfJM6VZy48SYBNq4aKjzkqbntflV0sO8QDe8C8R+e45hoBPAvIjigb";
const FIRST_CHECK: Duration = Duration::from_secs(20);
const CHECK_EVERY: Duration = Duration::from_secs(6 * 3600);
/// A setup file is about 16 MB; anything far bigger isn't one.
const MAX_BYTES: u64 = 300 * 1024 * 1024;

/// `latest.json` of a release.
#[derive(Debug, Clone, Deserialize)]
struct Latest {
    version: String,
    #[serde(default)]
    notes: Notes,
    /// The contents of the setup file's `.sig`, without its base64 layer.
    #[serde(default)]
    signature: String,
}

#[derive(Debug, Clone, Default, Deserialize)]
struct Notes {
    #[serde(default)]
    en: String,
    #[serde(default)]
    tr: String,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct UpdateInfo {
    pub version: String,
    pub notes: String,
    /// Downloaded percentage.
    pub progress: u8,
    /// Downloaded and checked; can be installed.
    pub ready: bool,
}

pub struct Updates {
    dir: PathBuf,
    found: Mutex<Option<(Latest, UpdateInfo)>>,
    /// One check at a time.
    work: tokio::sync::Mutex<()>,
}

fn numbers(version: &str) -> Option<[u64; 3]> {
    let mut parts = version.split('.').map(|p| p.parse::<u64>().ok());
    let v = [parts.next()??, parts.next()??, parts.next()??];
    parts.next().is_none().then_some(v)
}

fn is_newer(version: &str, current: &str) -> bool {
    matches!((numbers(version), numbers(current)), (Some(a), Some(b)) if a > b)
}

fn setup_name(version: &str) -> String {
    format!("TKPlay_{version}_x64-setup.exe")
}

/// The signature covers the file and the name it was signed with, so an old setup can't be passed off as a new one.
fn is_genuine(data: &[u8], signature: &str, name: &str, key: &str) -> bool {
    let (Ok(key), Ok(signature)) = (PublicKey::from_base64(key), Signature::decode(signature)) else {
        return false;
    };
    signature.trusted_comment().split('\t').any(|part| part.strip_prefix("file:") == Some(name))
        && key.verify(data, &signature, false).is_ok()
}

fn no_connection() -> String {
    tx!("Couldn't reach GitHub. Check your internet connection.", "GitHub'a ulaşılamadı. İnternet bağlantını kontrol et.")
}

async fn latest(client: &reqwest::Client, releases: &str) -> Result<Option<Latest>, String> {
    let resp = client
        .get(format!("{releases}/latest/download/latest.json"))
        .send()
        .await
        .map_err(|_| no_connection())?;
    if resp.status() == reqwest::StatusCode::NOT_FOUND {
        return Ok(None); // The newest release has no update information.
    }
    if !resp.status().is_success() {
        return Err(no_connection());
    }
    resp.json().await.map(Some).map_err(|_| no_connection())
}

/// Downloads the setup file unless a genuine copy is already there.
async fn fetch(client: &reqwest::Client, releases: &str, key: &str, dir: &Path, new: &Latest, mut on_progress: impl FnMut(u8)) -> Result<(), String> {
    let name = setup_name(&new.version);
    let file = dir.join(&name);
    if tokio::fs::read(&file).await.is_ok_and(|data| is_genuine(&data, &new.signature, &name, key)) {
        return Ok(());
    }
    let disk = |e: std::io::Error| tx!("Couldn't save the update: {e}", "Güncelleme kaydedilemedi: {e}");
    clean(dir);
    tokio::fs::create_dir_all(dir).await.map_err(disk)?;

    let resp = client
        .get(format!("{releases}/download/v{}/{name}", new.version))
        .send()
        .await
        .and_then(|r| r.error_for_status())
        .map_err(|_| no_connection())?;
    let total = resp.content_length().unwrap_or(0);
    let part = dir.join("update.part");
    let mut out = tokio::fs::File::create(&part).await.map_err(disk)?;
    let (mut done, mut shown) = (0u64, 0u8);
    let mut stream = resp.bytes_stream();
    while let Some(chunk) = stream.next().await {
        let chunk = chunk.map_err(|_| no_connection())?;
        done += chunk.len() as u64;
        if done > MAX_BYTES {
            return Err(no_connection());
        }
        out.write_all(&chunk).await.map_err(disk)?;
        let percent = if total > 0 { (done * 100 / total).min(100) as u8 } else { 0 };
        if percent != shown {
            shown = percent;
            on_progress(percent);
        }
    }
    out.flush().await.map_err(disk)?;
    drop(out);

    let data = tokio::fs::read(&part).await.map_err(disk)?;
    if !is_genuine(&data, &new.signature, &name, key) {
        clean(dir);
        return Err(tx!("The downloaded update isn't genuine, so it was deleted.", "İndirilen güncelleme doğrulanamadığı için silindi."));
    }
    tokio::fs::rename(&part, &file).await.map_err(disk)
}

fn clean(dir: &Path) {
    let _ = std::fs::remove_dir_all(dir);
}

impl Updates {
    pub fn new(dir: PathBuf) -> Self {
        Self { dir, found: Mutex::new(None), work: tokio::sync::Mutex::new(()) }
    }

    fn info(&self) -> Option<UpdateInfo> {
        self.found.lock().unwrap().as_ref().map(|(_, info)| info.clone())
    }

    fn set(&self, app: &AppHandle, new: &Latest, progress: u8, ready: bool) {
        let notes = if crate::i18n::is_turkish() && !new.notes.tr.is_empty() { &new.notes.tr } else { &new.notes.en };
        let info = UpdateInfo { version: new.version.clone(), notes: notes.clone(), progress, ready };
        *self.found.lock().unwrap() = Some((new.clone(), info.clone()));
        let _ = app.emit("app-update", info);
    }

    /// Finds and downloads a newer version. None: this is the newest one.
    async fn check(&self, app: &AppHandle) -> Result<Option<UpdateInfo>, String> {
        let _turn = self.work.lock().await;
        let client = reqwest::Client::builder()
            .user_agent(concat!("TKPlay/", env!("CARGO_PKG_VERSION")))
            .connect_timeout(Duration::from_secs(15))
            .read_timeout(Duration::from_secs(30))
            .build()
            .map_err(|e| e.to_string())?;
        let current = app.package_info().version.to_string();
        let Some(new) = latest(&client, RELEASES).await?.filter(|l| is_newer(&l.version, &current)) else {
            clean(&self.dir); // The setup file of the update that was just installed.
            return Ok(None);
        };
        if self.info().is_some_and(|i| i.ready && i.version == new.version) {
            return Ok(self.info());
        }
        self.set(app, &new, 0, false);
        match fetch(&client, RELEASES, PUBLIC_KEY, &self.dir, &new, |p| self.set(app, &new, p, false)).await {
            Ok(()) => self.set(app, &new, 100, true),
            Err(e) => {
                *self.found.lock().unwrap() = None;
                let _ = app.emit("app-update", None::<UpdateInfo>);
                return Err(e);
            }
        }
        Ok(self.info())
    }
}

/// Checks shortly after the start and then every few hours, unless it is turned off in Settings.
pub fn watch(app: AppHandle) {
    tauri::async_runtime::spawn(async move {
        tokio::time::sleep(FIRST_CHECK).await;
        loop {
            if app.state::<crate::AppState>().db.load_settings().auto_update {
                let _ = app.state::<Updates>().check(&app).await; // Without internet the next turn tries again.
            }
            tokio::time::sleep(CHECK_EVERY).await;
        }
    });
}

#[tauri::command]
pub fn get_app_update(updates: tauri::State<'_, Updates>) -> Option<UpdateInfo> {
    updates.info()
}

#[tauri::command]
pub async fn check_app_update(app: AppHandle, updates: tauri::State<'_, Updates>) -> Result<Option<UpdateInfo>, String> {
    updates.check(&app).await
}

/// Starts the setup in update mode (it shows only a progress bar and opens TKPlay again), then closes TKPlay.
#[tauri::command]
pub async fn install_app_update(app: AppHandle, updates: tauri::State<'_, Updates>) -> Result<(), String> {
    let new = updates.found.lock().unwrap().as_ref().filter(|(_, i)| i.ready).map(|(l, _)| l.clone());
    let missing = || tx!("The update isn't ready yet. Check for updates again.", "Güncelleme henüz hazır değil. Güncellemeleri yeniden denetle.");
    let new = new.ok_or_else(missing)?;
    let name = setup_name(&new.version);
    let file = updates.dir.join(&name);
    let data = tokio::fs::read(&file).await.unwrap_or_default();
    if !is_genuine(&data, &new.signature, &name, PUBLIC_KEY) {
        *updates.found.lock().unwrap() = None;
        let _ = app.emit("app-update", None::<UpdateInfo>);
        return Err(missing());
    }
    std::process::Command::new(&file)
        .args(["/P", "/R", "/UPDATE"])
        .spawn()
        .map_err(|e| tx!("Couldn't start the update: {e}", "Güncelleme kurulumu başlatılamadı: {e}"))?;
    app.exit(0);
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::{AtomicUsize, Ordering};
    use std::sync::Arc;

    // A throwaway key; it signed the text below as TKPlay_9.9.9_x64-setup.exe.
    const TEST_KEY: &str = "RWSQz9W81P9RbVlasdsXAoAXhJrAva9n+EHLAjQ9Ud/IztHxU5zKdNd7";
    const TEST_SETUP: &[u8] = b"setup file for the test";
    const TEST_SIGNATURE: &str = "untrusted comment: signature from tauri secret key\nRUSQz9W81P9RbdVJIDJNyGJXTuf6bsk5ySSizixaBmvEVyK8mAjkvlVxe4MU61N2rGP09o15bPkLw2qXA4v+UbvW3XkUMJyYRAs=\ntrusted comment: timestamp:1798277006\tfile:TKPlay_9.9.9_x64-setup.exe\nAtGWpsQrhDQnU/S2u0e30xr2otsp2E2P1jKn6/fROQPTtqoecthr9KMqM20sn6nTSjVd6X4CpEpkODGG2qrxBA==\n";

    #[test]
    fn compares_versions_as_numbers() {
        assert!(is_newer("1.8.20", "1.8.9"));
        assert!(is_newer("1.10.0", "1.9.30"));
        assert!(!is_newer("1.8.20", "1.8.20"));
        assert!(!is_newer("1.8.19", "1.8.20"));
        for bad in ["", "1.9", "1.9.0.1", "../1.9.0", "v2.0.0", "2.0.0-beta"] {
            assert!(!is_newer(bad, "1.0.0"), "{bad}");
        }
    }

    #[test]
    fn accepts_only_the_signed_setup() {
        let name = setup_name("9.9.9");
        assert!(is_genuine(TEST_SETUP, TEST_SIGNATURE, &name, TEST_KEY));
        assert!(!is_genuine(b"changed", TEST_SIGNATURE, &name, TEST_KEY));
        assert!(!is_genuine(TEST_SETUP, "", &name, TEST_KEY));
        assert!(!is_genuine(TEST_SETUP, TEST_SIGNATURE, &name, PUBLIC_KEY), "someone else's key");
        assert!(!is_genuine(TEST_SETUP, TEST_SIGNATURE, &setup_name("9.9.10"), TEST_KEY), "an old setup under a new name");
        assert!(PublicKey::from_base64(PUBLIC_KEY).is_ok());
    }

    /// The same addresses as on GitHub, served from this computer.
    async fn releases(setup: &'static [u8], hits: Arc<AtomicUsize>) -> String {
        use axum::{routing::get, Router};
        let json = serde_json::json!({ "version": "9.9.9", "notes": { "en": "New", "tr": "Yeni" }, "signature": TEST_SIGNATURE, "android": true }).to_string();
        let app = Router::new()
            .route("/latest/download/latest.json", get(move || async move { json }))
            .route("/download/v9.9.9/TKPlay_9.9.9_x64-setup.exe", get(move || async move { hits.fetch_add(1, Ordering::Relaxed); setup }));
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let base = format!("http://{}", listener.local_addr().unwrap());
        tokio::spawn(async move { axum::serve(listener, app).await.unwrap() });
        base
    }

    #[tokio::test]
    async fn downloads_once_and_refuses_a_changed_file() {
        let dir = std::env::temp_dir().join(format!("tkplay-update-test-{}", uuid::Uuid::new_v4()));
        let client = reqwest::Client::new();
        let hits = Arc::new(AtomicUsize::new(0));
        let base = releases(TEST_SETUP, hits.clone()).await;
        let new = latest(&client, &base).await.unwrap().unwrap();
        assert_eq!((new.version.as_str(), new.notes.tr.as_str()), ("9.9.9", "Yeni"));

        let mut seen = 0;
        fetch(&client, &base, TEST_KEY, &dir, &new, |p| seen = p).await.unwrap();
        fetch(&client, &base, TEST_KEY, &dir, &new, |_| ()).await.unwrap();
        assert_eq!(seen, 100);
        assert_eq!(hits.load(Ordering::Relaxed), 1, "the second start uses the downloaded file");
        assert_eq!(std::fs::read(dir.join(setup_name("9.9.9"))).unwrap(), TEST_SETUP);
        clean(&dir);

        let bad = releases(b"something else", hits).await;
        assert!(fetch(&client, &bad, TEST_KEY, &dir, &new, |_| ()).await.is_err());
        assert!(!dir.exists(), "a file that isn't genuine is not kept");
        assert!(latest(&client, &format!("{base}/nothing")).await.unwrap().is_none());
    }

    /// Needs the internet: the newest real release must be downloadable and genuine.
    #[tokio::test]
    #[ignore]
    async fn live_release() {
        let dir = std::env::temp_dir().join(format!("tkplay-update-live-{}", uuid::Uuid::new_v4()));
        let client = reqwest::Client::new();
        let new = latest(&client, RELEASES).await.unwrap().expect("the release has no latest.json");
        let result = fetch(&client, RELEASES, PUBLIC_KEY, &dir, &new, |_| ()).await;
        clean(&dir);
        result.unwrap();
        println!("{} is genuine: {} / {}", new.version, new.notes.en, new.notes.tr);
    }
}
