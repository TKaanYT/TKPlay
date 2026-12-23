//! Remote control over Wi-Fi: the TKPlay mobile app on the same network sees the track playing
//! on the PC, plays/pauses, seeks, changes tracks and sets the volume.
//!
//! Security (protocol v2, details in `remote_crypto.rs`):
//! - OFF by default; can't be turned on before a connection password is set.
//! - Pairing uses SPAKE2: the password never crosses the network and can't be cracked offline from recorded traffic.
//!   Locks after 5 wrong tries (1 min, doubling with each new lock, at most 15 min).
//! - Every request/response is encrypted with XChaCha20-Poly1305 and a per-device key; replayed,
//!   old or altered requests are rejected.
//! - Changing the password removes the access of all paired devices.

use crate::i18n::pick;
use std::collections::HashMap;
use std::net::{IpAddr, SocketAddr, UdpSocket as StdUdpSocket};
use std::sync::Arc;
use std::time::{Duration, Instant};

use axum::{
    extract::{ConnectInfo, State as AxState},
    http::StatusCode,
    response::IntoResponse,
    routing::{get, post},
    Json, Router,
};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use tauri::{AppHandle, Emitter};
use tokio::net::{TcpListener, UdpSocket};
use tokio::sync::{Mutex, RwLock};
use tokio_util::sync::CancellationToken;
use zeroize::Zeroize;

use crate::db::Database;
use crate::proxy::MediaProxy;
use crate::remote_crypto::{
    self as rc, b64, check_password_strength, derive_pairing_secret, random_bytes,
    server_pair_respond, unb64, Envelope, PairGrant, PairKeys, RpcRequest, RpcResponse,
    SessionKeys,
};

pub const DEFAULT_PORT: u16 = 47821;
pub const DISCOVERY_MAGIC: &str = "TKPLAY_DISCOVER_V1";
const AUTH_PREF_KEY: &str = "remote_auth_v2";
const DEVICES_PREF_KEY: &str = "remote_devices_v2";
const LEGACY_DEVICES_PREF_KEY: &str = "remote_paired_devices";
const MAX_FAILED_PAIRS: u32 = 5;
const BASE_LOCKOUT: Duration = Duration::from_secs(60);
const MAX_LOCKOUT: Duration = Duration::from_secs(15 * 60);
const PENDING_TTL: Duration = Duration::from_secs(60);
const MAX_PENDING: usize = 16;
const REPLAY_WINDOW: Duration = Duration::from_secs(180);
const MAX_DEVICES: usize = 20;
const MAX_SEEN_REQUESTS: usize = 4096;
const MAX_REMOTE_COVER_BYTES: usize = 512 * 1024;

/// The connection password info kept on disk (not the password itself).
#[derive(Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct AuthConfig {
    /// Argon2id tuzu (base64url)
    salt: String,
    /// w = Argon2id(password, salt) (base64url)
    secret: String,
    /// This computer's permanent id (so the phone knows it reached the right computer)
    host_id: String,
}

#[derive(Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct StoredDevice {
    id: String,
    name: String,
    /// 256-bit key for this device (base64url)
    key: String,
    paired_at: String,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct PairedDeviceInfo {
    pub id: String,
    pub name: String,
    pub paired_at: String,
    pub last_seen: Option<String>,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct RemoteStatus {
    pub running: bool,
    pub port: u16,
    pub discovery_port: u16,
    pub password_set: bool,
    pub addresses: Vec<String>,
    pub host_name: String,
    /// Short fingerprint of the computer id (also shown on the phone, so they can be compared)
    pub host_fingerprint: Option<String>,
    pub devices: Vec<PairedDeviceInfo>,
    pub locked_seconds: u64,
    pub error: Option<String>,
}

struct Running {
    port: u16,
    cancel: CancellationToken,
}

struct PairGuard {
    failed: u32,
    lockouts: u32,
    locked_until: Option<Instant>,
}

struct PendingPair {
    keys: PairKeys,
    device_id: String,
    device_name: String,
    created: Instant,
}

pub struct RemoteControl {
    app: AppHandle,
    db: Arc<Database>,
    proxy: MediaProxy,
    now_playing: RwLock<Value>,
    current_file_path: RwLock<Option<String>>,
    auth: RwLock<Option<AuthConfig>>,
    devices: RwLock<Vec<StoredDevice>>,
    last_seen: RwLock<HashMap<String, String>>,
    running: Mutex<Option<Running>>,
    last_error: RwLock<Option<String>>,
    guard: Mutex<PairGuard>,
    pending: Mutex<HashMap<String, PendingPair>>,
    /// Replay protection: device id + request id -> when it was seen
    seen_requests: Mutex<HashMap<String, Instant>>,
}

fn host_name() -> String {
    std::env::var("COMPUTERNAME")
        .or_else(|_| std::env::var("HOSTNAME"))
        .unwrap_or_else(|_| "TKPlay".into())
}

fn fingerprint(host_id: &str) -> String {
    use sha2::{Digest, Sha256};
    let h = Sha256::digest(host_id.as_bytes());
    h[..4]
        .iter()
        .map(|b| format!("{b:02X}"))
        .collect::<Vec<_>>()
        .join("-")
}

/// The computer's local network (Wi-Fi/Ethernet) IPv4 addresses. Home network addresses (192.168.x,
/// 10.x, 172.16–31.x) come first; VPN adapters (e.g. Radmin 26.x) aren't shown because the phone can't
/// connect to them. Without any home network address, the address of the default route is returned.
fn lan_addresses() -> Vec<String> {
    let is_private = |ip: &std::net::Ipv4Addr| {
        let o = ip.octets();
        o[0] == 10 || (o[0] == 172 && (16..=31).contains(&o[1])) || (o[0] == 192 && o[1] == 168)
    };
    let mut out: Vec<String> = Vec::new();
    if let Ok(ifaces) = if_addrs::get_if_addrs() {
        for iface in ifaces {
            if iface.is_loopback() {
                continue;
            }
            if let IpAddr::V4(v4) = iface.ip() {
                if is_private(&v4) && !out.contains(&v4.to_string()) {
                    out.push(v4.to_string());
                }
            }
        }
    }
    out.sort_by_key(|a| if a.starts_with("192.168.") { 0 } else { 1 });
    if out.is_empty() {
        if let Ok(sock) = StdUdpSocket::bind("0.0.0.0:0") {
            if sock.connect("8.8.8.8:80").is_ok() {
                if let Ok(addr) = sock.local_addr() {
                    if let IpAddr::V4(v4) = addr.ip() {
                        if !v4.is_loopback() && !v4.is_unspecified() {
                            out.push(v4.to_string());
                        }
                    }
                }
            }
        }
    }
    out
}

fn err(status: StatusCode, code: &str, message: &str) -> (StatusCode, Json<Value>) {
    (status, Json(json!({ "error": code, "message": message })))
}

/// The whole network, so the phone can reach it. `loopback-remote` is only for testing: it isn't opened to the network.
const LISTEN_ON: [u8; 4] = if cfg!(feature = "loopback-remote") { [127, 0, 0, 1] } else { [0, 0, 0, 0] };

impl RemoteControl {
    pub fn new(app: AppHandle, db: Arc<Database>, proxy: MediaProxy) -> Arc<Self> {
        // Old pairings (v1, without a password) are no longer valid.
        if db.get_pref(LEGACY_DEVICES_PREF_KEY).is_some() {
            let _ = db.set_pref(LEGACY_DEVICES_PREF_KEY, "[]");
        }
        let auth = db
            .get_pref(AUTH_PREF_KEY)
            .and_then(|raw| serde_json::from_str::<AuthConfig>(&raw).ok());
        let devices = db
            .get_pref(DEVICES_PREF_KEY)
            .and_then(|raw| serde_json::from_str::<Vec<StoredDevice>>(&raw).ok())
            .unwrap_or_default();
        Arc::new(Self {
            app,
            db,
            proxy,
            now_playing: RwLock::new(json!({ "trackId": null, "isPlaying": false })),
            current_file_path: RwLock::new(None),
            auth: RwLock::new(auth),
            devices: RwLock::new(devices),
            last_seen: RwLock::new(HashMap::new()),
            running: Mutex::new(None),
            last_error: RwLock::new(None),
            guard: Mutex::new(PairGuard {
                failed: 0,
                lockouts: 0,
                locked_until: None,
            }),
            pending: Mutex::new(HashMap::new()),
            seen_requests: Mutex::new(HashMap::new()),
        })
    }

    pub async fn update_now_playing(&self, mut state: Value) {
        let fp = state
            .as_object_mut()
            .and_then(|m| m.remove("filePath"))
            .and_then(|v| v.as_str().map(|s| s.to_string()))
            .filter(|s| !s.trim().is_empty());
        *self.current_file_path.write().await = fp;
        *self.now_playing.write().await = state;
    }

    async fn persist_devices(&self, devices: &[StoredDevice]) {
        if let Ok(raw) = serde_json::to_string(devices) {
            let _ = self.db.set_pref(DEVICES_PREF_KEY, &raw);
        }
    }

    /// Sets/changes the connection password. All paired devices lose access.
    pub async fn set_password(&self, password: String) -> Result<(), String> {
        check_password_strength(&password).map_err(|e| e.to_string())?;
        let salt: [u8; 16] = random_bytes();
        let mut secret = tokio::task::spawn_blocking(move || {
            let mut password = password;
            let r = derive_pairing_secret(&password, &salt);
            password.zeroize();
            r
        })
        .await
        .map_err(|e| e.to_string())?
        .map_err(|e| e.to_string())?;
        let host_id = self
            .auth
            .read()
            .await
            .as_ref()
            .map(|a| a.host_id.clone())
            .unwrap_or_else(|| b64(&random_bytes::<16>()));
        let cfg = AuthConfig {
            salt: b64(&salt),
            secret: b64(&secret),
            host_id,
        };
        secret.zeroize();
        let raw = serde_json::to_string(&cfg).map_err(|e| e.to_string())?;
        self.db.set_pref(AUTH_PREF_KEY, &raw)?;
        *self.auth.write().await = Some(cfg);
        self.revoke_all().await;
        self.pending.lock().await.clear();
        *self.last_error.write().await = None;
        Ok(())
    }

    /// Starts or stops the server according to the setting, or restarts it if the port changed.
    pub async fn apply(self: &Arc<Self>, enabled: bool, port: u16) {
        let port = if port < 1024 { DEFAULT_PORT } else { port };
        let mut guard = self.running.lock().await;
        if let Some(r) = guard.as_ref() {
            if enabled && r.port == port {
                return;
            }
            r.cancel.cancel();
            *guard = None;
        }
        *self.last_error.write().await = None;
        if !enabled {
            return;
        }
        if self.auth.read().await.is_none() {
            *self.last_error.write().await =
                Some(tx!("Set a connection password first; remote control doesn't start without one.", "Önce bir bağlantı şifresi belirle; şifre olmadan uzaktan kumanda açılmaz."));
            return;
        }
        match self.clone().start(port).await {
            Ok(cancel) => *guard = Some(Running { port, cancel }),
            Err(e) => *self.last_error.write().await = Some(e),
        }
    }

    async fn start(self: Arc<Self>, port: u16) -> Result<CancellationToken, String> {
        let listener = TcpListener::bind(SocketAddr::from((LISTEN_ON, port)))
            .await
            .map_err(|e| tx!("Couldn't open port {port} (another program may be using it): {e}", "{port} numaralı port açılamadı (başka bir program kullanıyor olabilir): {e}"))?;
        let cancel = CancellationToken::new();

        let router = Router::new()
            .route("/api/info", get(api_info))
            .route("/api/v2/pair/start", post(api_pair_start))
            .route("/api/v2/pair/finish", post(api_pair_finish))
            .route("/api/v2/rpc", post(api_rpc))
            .with_state(self.clone());
        let c1 = cancel.clone();
        tokio::spawn(async move {
            let _ = axum::serve(
                listener,
                router.into_make_service_with_connect_info::<SocketAddr>(),
            )
            .with_graceful_shutdown(c1.cancelled_owned())
            .await;
        });

        // Discovery: the phone broadcasts "TKPLAY_DISCOVER_V1"; the computer only returns
        // its name, port and protocol version (nothing secret).
        let discovery_port = port.saturating_add(1);
        match UdpSocket::bind(SocketAddr::from((LISTEN_ON, discovery_port))).await {
            Ok(sock) => {
                let c2 = cancel.clone();
                tokio::spawn(async move {
                    let mut buf = [0u8; 256];
                    loop {
                        tokio::select! {
                            _ = c2.cancelled() => break,
                            r = sock.recv_from(&mut buf) => {
                                let Ok((n, from)) = r else { continue };
                                if std::str::from_utf8(&buf[..n]).map(|s| s.trim() == DISCOVERY_MAGIC).unwrap_or(false) {
                                    let reply = json!({
                                        "app": "TKPlay",
                                        "protocol": rc::PROTOCOL_VERSION,
                                        "version": env!("CARGO_PKG_VERSION"),
                                        "name": host_name(),
                                        "port": port,
                                    });
                                    let _ = sock.send_to(reply.to_string().as_bytes(), from).await;
                                }
                            }
                        }
                    }
                });
            }
            Err(e) => {
                *self.last_error.write().await = Some(tx!(
                    "Automatic discovery ({discovery_port}/UDP) couldn't start; the phone can still connect by IP address: {e}", "Otomatik bulma ({discovery_port}/UDP) başlatılamadı, telefon IP adresiyle bağlanabilir: {e}"
                ));
            }
        }
        Ok(cancel)
    }

    pub async fn status(&self) -> RemoteStatus {
        let running = self.running.lock().await;
        let port = running.as_ref().map(|r| r.port).unwrap_or(0);
        let auth = self.auth.read().await;
        let last_seen = self.last_seen.read().await;
        let locked_seconds = self
            .guard
            .lock()
            .await
            .locked_until
            .and_then(|u| u.checked_duration_since(Instant::now()))
            .map(|d| d.as_secs() + 1)
            .unwrap_or(0);
        RemoteStatus {
            running: running.is_some(),
            port,
            discovery_port: if port > 0 { port.saturating_add(1) } else { 0 },
            password_set: auth.is_some(),
            addresses: lan_addresses(),
            host_name: host_name(),
            host_fingerprint: auth.as_ref().map(|a| fingerprint(&a.host_id)),
            devices: self
                .devices
                .read()
                .await
                .iter()
                .map(|d| PairedDeviceInfo {
                    id: d.id.clone(),
                    name: d.name.clone(),
                    paired_at: d.paired_at.clone(),
                    last_seen: last_seen.get(&d.id).cloned(),
                })
                .collect(),
            locked_seconds,
            error: self.last_error.read().await.clone(),
        }
    }

    pub async fn revoke_all(&self) {
        self.devices.write().await.clear();
        let _ = self.db.set_pref(DEVICES_PREF_KEY, "[]");
    }

    pub async fn revoke_device(&self, id: &str) {
        let mut devices = self.devices.write().await;
        devices.retain(|d| d.id != id);
        self.persist_devices(&devices).await;
    }

    async fn record_failure(&self) {
        let mut g = self.guard.lock().await;
        g.failed += 1;
        if g.failed >= MAX_FAILED_PAIRS {
            let factor = 1u32 << g.lockouts.min(4);
            let lock = (BASE_LOCKOUT * factor).min(MAX_LOCKOUT);
            g.locked_until = Some(Instant::now() + lock);
            g.lockouts += 1;
            g.failed = 0;
        }
    }

    async fn locked_for(&self) -> Option<u64> {
        let mut g = self.guard.lock().await;
        match g.locked_until {
            Some(until) if Instant::now() < until => Some((until - Instant::now()).as_secs() + 1),
            Some(_) => {
                g.locked_until = None;
                None
            }
            None => None,
        }
    }
}

type Shared = Arc<RemoteControl>;

async fn api_info(AxState(rcs): AxState<Shared>) -> impl IntoResponse {
    let auth = rcs.auth.read().await;
    Json(json!({
        "app": "TKPlay",
        "protocol": rc::PROTOCOL_VERSION,
        "version": env!("CARGO_PKG_VERSION"),
        "name": host_name(),
        "hostId": auth.as_ref().map(|a| a.host_id.clone()),
        "hostFingerprint": auth.as_ref().map(|a| fingerprint(&a.host_id)),
        // Public parameters the phone needs to derive the same value from the password.
        "pairing": auth.as_ref().map(|a| json!({
            "kdf": "argon2id",
            "salt": a.salt,
            "memoryKiB": 19 * 1024,
            "iterations": 2,
            "parallelism": 1,
            "spake2": "ed25519",
            "idClient": "tkplay-mobile",
            "idServer": "tkplay-desktop",
        })),
    }))
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct PairStartBody {
    device_id: String,
    device_name: Option<String>,
    msg_a: String,
}

fn valid_device_id(id: &str) -> bool {
    (16..=64).contains(&id.len())
        && id
            .chars()
            .all(|c| c.is_ascii_alphanumeric() || c == '-' || c == '_')
}

async fn api_pair_start(
    AxState(rcs): AxState<Shared>,
    Json(body): Json<PairStartBody>,
) -> impl IntoResponse {
    if let Some(secs) = rcs.locked_for().await {
        return err(
            StatusCode::TOO_MANY_REQUESTS,
            "locked",
            &tx!("Too many wrong passwords. Try again in {secs} seconds.", "Çok fazla yanlış şifre. {secs} saniye sonra tekrar dene."),
        );
    }
    if !valid_device_id(&body.device_id) {
        return err(StatusCode::BAD_REQUEST, "bad_device_id", pick("Invalid device ID.", "Geçersiz cihaz kimliği."));
    }
    let Ok(msg_a) = unb64(&body.msg_a) else {
        return err(StatusCode::BAD_REQUEST, "bad_message", pick("Invalid pairing message.", "Geçersiz eşleşme mesajı."));
    };
    let Some(secret) = rcs
        .auth
        .read()
        .await
        .as_ref()
        .and_then(|a| unb64(&a.secret).ok())
    else {
        return err(StatusCode::SERVICE_UNAVAILABLE, "no_password", pick("No connection password is set on the PC.", "Bilgisayarda bağlantı şifresi belirlenmemiş."));
    };
    let Ok(mut secret): Result<[u8; 32], _> = secret.try_into() else {
        return err(StatusCode::INTERNAL_SERVER_ERROR, "config", pick("The password setting is damaged; set the password again.", "Şifre ayarı bozuk; şifreyi yeniden belirle."));
    };
    let result = server_pair_respond(&secret, &body.device_id, &msg_a);
    secret.zeroize();
    let Ok((msg_b, keys)) = result else {
        rcs.record_failure().await;
        return err(StatusCode::BAD_REQUEST, "bad_message", pick("Invalid pairing message.", "Geçersiz eşleşme mesajı."));
    };

    let pairing_id = b64(&random_bytes::<16>());
    {
        let mut pending = rcs.pending.lock().await;
        pending.retain(|_, p| p.created.elapsed() < PENDING_TTL);
        if pending.len() >= MAX_PENDING {
            return err(StatusCode::TOO_MANY_REQUESTS, "busy", pick("Too many pairings are waiting; try again soon.", "Çok fazla bekleyen eşleşme; biraz sonra tekrar dene."));
        }
        pending.insert(
            pairing_id.clone(),
            PendingPair {
                keys,
                device_id: body.device_id.clone(),
                device_name: body
                    .device_name
                    .map(|n| n.chars().take(60).collect::<String>())
                    .filter(|n| !n.trim().is_empty())
                    .unwrap_or_else(|| tx!("Phone", "Telefon")),
                created: Instant::now(),
            },
        );
    }
    (
        StatusCode::OK,
        Json(json!({ "pairingId": pairing_id, "msgB": b64(&msg_b) })),
    )
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct PairFinishBody {
    pairing_id: String,
    confirm: String,
}

async fn api_pair_finish(
    AxState(rcs): AxState<Shared>,
    Json(body): Json<PairFinishBody>,
) -> impl IntoResponse {
    if let Some(secs) = rcs.locked_for().await {
        return err(
            StatusCode::TOO_MANY_REQUESTS,
            "locked",
            &tx!("Too many wrong passwords. Try again in {secs} seconds.", "Çok fazla yanlış şifre. {secs} saniye sonra tekrar dene."),
        );
    }
    // A waiting pairing works once: right or wrong, it gets a single try.
    let Some(pending) = rcs.pending.lock().await.remove(&body.pairing_id) else {
        return err(StatusCode::BAD_REQUEST, "unknown_pairing", pick("The pairing timed out; start again.", "Eşleşme süresi doldu; baştan başla."));
    };
    if pending.created.elapsed() > PENDING_TTL {
        return err(StatusCode::BAD_REQUEST, "unknown_pairing", pick("The pairing timed out; start again.", "Eşleşme süresi doldu; baştan başla."));
    }
    let confirm_ok = unb64(&body.confirm)
        .map(|tag| pending.keys.verify_client_confirm(&tag))
        .unwrap_or(false);
    if !confirm_ok {
        rcs.record_failure().await;
        return err(StatusCode::UNAUTHORIZED, "bad_password", pick("Wrong connection password.", "Bağlantı şifresi yanlış."));
    }
    {
        let mut g = rcs.guard.lock().await;
        g.failed = 0;
        g.lockouts = 0;
    }

    let device_key: [u8; 32] = random_bytes();
    let (host_id, host) = {
        let auth = rcs.auth.read().await;
        (
            auth.as_ref().map(|a| a.host_id.clone()).unwrap_or_default(),
            host_name(),
        )
    };
    let grant = PairGrant {
        device_key: b64(&device_key),
        host_id,
        host_name: host,
    };
    let Ok(sealed) = pending.keys.seal(&grant) else {
        return err(StatusCode::INTERNAL_SERVER_ERROR, "crypto", pick("Encryption error.", "Şifreleme hatası."));
    };
    {
        let mut devices = rcs.devices.write().await;
        devices.retain(|d| d.id != pending.device_id);
        devices.push(StoredDevice {
            id: pending.device_id.clone(),
            name: pending.device_name.clone(),
            key: b64(&device_key),
            paired_at: chrono::Utc::now().to_rfc3339(),
        });
        if devices.len() > MAX_DEVICES {
            let excess = devices.len() - MAX_DEVICES;
            devices.drain(0..excess);
        }
        rcs.persist_devices(&devices).await;
    }
    let _ = rcs.app.emit("remote-paired", pending.device_name.clone());
    (
        StatusCode::OK,
        Json(json!({
            "confirm": b64(&pending.keys.server_confirm()),
            "grant": sealed,
        })),
    )
}

const ALLOWED_ACTIONS: &[&str] = &[
    "toggle",
    "play",
    "pause",
    "next",
    "prev",
    "seek",
    "seekRelative",
    "volume",
    "mute",
    "playIndex",
    "shuffle",
    "loop",
];

#[derive(Serialize, Clone)]
struct CommandEvent {
    action: String,
    value: Option<f64>,
}

async fn api_rpc(
    AxState(rcs): AxState<Shared>,
    ConnectInfo(_peer): ConnectInfo<SocketAddr>,
    Json(env): Json<Envelope>,
) -> impl IntoResponse {
    if env.v != rc::PROTOCOL_VERSION {
        return err(StatusCode::BAD_REQUEST, "bad_version", pick("Unsupported protocol version.", "Desteklenmeyen protokol sürümü."));
    }
    let Some(key) = rcs
        .devices
        .read()
        .await
        .iter()
        .find(|d| d.id == env.d)
        .and_then(|d| unb64(&d.key).ok())
    else {
        return err(StatusCode::UNAUTHORIZED, "unknown_device", pick("This device isn't paired or its access was removed.", "Bu cihaz eşleşmemiş veya erişimi kaldırılmış."));
    };
    let session = SessionKeys::new(&key, &env.d);
    let Ok(req) = session.open_request::<RpcRequest>(&env.sealed) else {
        return err(StatusCode::UNAUTHORIZED, "bad_crypto", pick("The request couldn't be verified.", "İstek doğrulanamadı."));
    };
    if (rc::now_ms() - req.ts).abs() > rc::MAX_CLOCK_SKEW_MS {
        return err(StatusCode::UNAUTHORIZED, "stale", pick("The request is too old or the clocks differ too much.", "İstek çok eski veya saat farkı çok büyük."));
    }
    {
        let mut seen = rcs.seen_requests.lock().await;
        seen.retain(|_, t| t.elapsed() < REPLAY_WINDOW);
        let tag = format!("{}|{}", env.d, req.id);
        if seen.contains_key(&tag) {
            return err(StatusCode::UNAUTHORIZED, "replay", pick("This request was already used.", "Bu istek daha önce kullanılmış."));
        }
        if seen.len() >= MAX_SEEN_REQUESTS {
            return err(StatusCode::TOO_MANY_REQUESTS, "busy", pick("Too many requests; try again soon.", "Çok fazla istek; biraz sonra tekrar dene."));
        }
        seen.insert(tag, Instant::now());
    }
    rcs.last_seen
        .write()
        .await
        .insert(env.d.clone(), chrono::Utc::now().to_rfc3339());

    let (ok, result, error) = match req.m.as_str() {
        "ping" => (true, json!({ "pong": true }), None),
        "state" => (true, rcs.now_playing.read().await.clone(), None),
        "cover" => {
            let fp = rcs.current_file_path.read().await.clone();
            let payload = match fp {
                Some(path) => match rcs.proxy.get_cover_bytes(&path).await {
                    Some((mime, bytes)) if bytes.len() <= MAX_REMOTE_COVER_BYTES => {
                        json!({ "mime": mime, "data": b64(&bytes) })
                    }
                    _ => Value::Null,
                },
                None => Value::Null,
            };
            (true, payload, None)
        }
        "command" => {
            let action = req.p.get("action").and_then(|a| a.as_str()).unwrap_or("");
            let value = req.p.get("value").and_then(|v| v.as_f64());
            if !ALLOWED_ACTIONS.contains(&action) {
                (false, Value::Null, Some("unknown_action".to_string()))
            } else if value.map(|v| !v.is_finite()).unwrap_or(false) {
                (false, Value::Null, Some("bad_value".to_string()))
            } else {
                let _ = rcs.app.emit(
                    "remote-command",
                    CommandEvent {
                        action: action.to_string(),
                        value,
                    },
                );
                (true, json!({ "accepted": true }), None)
            }
        }
        _ => (false, Value::Null, Some("unknown_method".to_string())),
    };
    let resp = RpcResponse {
        rid: req.id,
        ok,
        result,
        error,
    };
    match session.seal_response(&resp) {
        Ok(sealed) => (StatusCode::OK, Json(json!({ "v": rc::PROTOCOL_VERSION, "n": sealed.n, "c": sealed.c }))),
        Err(_) => err(StatusCode::INTERNAL_SERVER_ERROR, "crypto", pick("Encryption error.", "Şifreleme hatası.")),
    }
}
