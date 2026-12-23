//! TKPlay uzaktan kumanda şifrelemesi (protokol v2).
//!
//! Masaüstü sunucusunun tarafıdır; ağ ve uygulama durumundan bağımsızdır.
//!
//! Katmanlar:
//! 1. **Bağlantı şifresi** — kullanıcı masaüstünde belirler. Diske şifre değil,
//!    `w = Argon2id(şifre, tuz)` yazılır.
//! 2. **Eşleşme (SPAKE2)** — telefon ve bilgisayar `w` ile parola doğrulamalı anahtar
//!    değişimi yapar. Şifre ağdan geçmez; trafiği kaydeden biri şifreyi çevrimdışı deneme
//!    yanılmayla bulamaz (her tahmin canlı bir deneme gerektirir, sunucu 5 hatada kilitler).
//!    Her iki taraf da anahtarı onaylar (HMAC), ardından sunucu cihaza özel 256 bit
//!    rastgele bir anahtarı bu kanaldan şifreli gönderir.
//! 3. **Oturum** — her istek/yanıt XChaCha20-Poly1305 ile şifrelenir ve doğrulanır
//!    (192 bit rastgele nonce, yön ve cihaz kimliği ek veri olarak bağlanır). İstekler
//!    zaman damgası + tek kullanımlık kimlik taşır: tekrar gönderilen veya 90 sn'den eski
//!    istekler reddedilir. Yanıt, isteğin kimliğini içerir (başka isteğe ait yanıt kabul edilmez).

use argon2::{Algorithm, Argon2, Params, Version};
use base64::{engine::general_purpose::URL_SAFE_NO_PAD as B64, Engine as _};
use chacha20poly1305::{
    aead::{Aead, KeyInit, Payload},
    XChaCha20Poly1305, XNonce,
};
use hkdf::Hkdf;
use hmac::{Hmac, Mac};
use serde::{de::DeserializeOwned, Deserialize, Serialize};
use sha2::{Digest, Sha256};
use spake2::{Ed25519Group, Identity, Password, Spake2};
use zeroize::Zeroize;

pub const PROTOCOL_VERSION: u32 = 2;
pub const ID_CLIENT: &[u8] = b"tkplay-mobile";
pub const ID_SERVER: &[u8] = b"tkplay-desktop";
/// İsteklerin kabul edildiği saat farkı.
pub const MAX_CLOCK_SKEW_MS: i64 = 90_000;
pub const MIN_PASSWORD_CHARS: usize = 8;

// Argon2id: telefonda ~0,3-0,6 sn sürecek, saldırgan için pahalı ayarlar.
const ARGON_M_KIB: u32 = 19 * 1024;
const ARGON_T: u32 = 2;
const ARGON_P: u32 = 1;

type HmacSha256 = Hmac<Sha256>;

#[derive(Debug)]
pub enum CryptoError {
    Weak(String),
    Kdf,
    Spake,
    BadConfirm,
    Decrypt,
    Encoding,
}

impl std::fmt::Display for CryptoError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            CryptoError::Weak(m) => write!(f, "{m}"),
            CryptoError::Kdf => write!(f, "anahtar türetilemedi"),
            CryptoError::Spake => write!(f, "anahtar değişimi başarısız"),
            CryptoError::BadConfirm => write!(f, "şifre doğrulanamadı"),
            CryptoError::Decrypt => write!(f, "şifre çözülemedi veya veri değiştirilmiş"),
            CryptoError::Encoding => write!(f, "geçersiz veri biçimi"),
        }
    }
}

pub fn random_bytes<const N: usize>() -> [u8; N] {
    let mut b = [0u8; N];
    getrandom::getrandom(&mut b).expect("işletim sistemi rastgele sayı üretemedi");
    b
}

pub fn b64(data: &[u8]) -> String {
    B64.encode(data)
}

pub fn unb64(s: &str) -> Result<Vec<u8>, CryptoError> {
    B64.decode(s.trim()).map_err(|_| CryptoError::Encoding)
}

/// Şifre kuralları: en az 8 karakter, çok tekrarlı/çok basit olmamalı.
pub fn check_password_strength(password: &str) -> Result<(), CryptoError> {
    let chars: Vec<char> = password.chars().collect();
    if chars.len() < MIN_PASSWORD_CHARS {
        return Err(CryptoError::Weak(format!(
            "Şifre en az {MIN_PASSWORD_CHARS} karakter olmalı."
        )));
    }
    let mut distinct = chars.clone();
    distinct.sort_unstable();
    distinct.dedup();
    if distinct.len() < 4 {
        return Err(CryptoError::Weak(
            "Şifre çok basit: en az 4 farklı karakter kullan.".into(),
        ));
    }
    const COMMON: &[&str] = &[
        "12345678", "123456789", "1234567890", "password", "sifre123", "şifre123", "qwerty123",
        "11111111", "00000000", "abcdefgh", "tkplay123", "password1",
    ];
    if COMMON.contains(&password.to_lowercase().as_str()) {
        return Err(CryptoError::Weak("Bu şifre çok yaygın, başka bir şifre seç.".into()));
    }
    Ok(())
}

/// `w = Argon2id(şifre, tuz)` — eşleşmede kullanılan parola değeri.
pub fn derive_pairing_secret(password: &str, salt: &[u8]) -> Result<[u8; 32], CryptoError> {
    let params = Params::new(ARGON_M_KIB, ARGON_T, ARGON_P, Some(32)).map_err(|_| CryptoError::Kdf)?;
    let argon = Argon2::new(Algorithm::Argon2id, Version::V0x13, params);
    let mut out = [0u8; 32];
    argon
        .hash_password_into(password.as_bytes(), salt, &mut out)
        .map_err(|_| CryptoError::Kdf)?;
    Ok(out)
}

fn hkdf32(ikm: &[u8], salt: &[u8], info: &[u8]) -> [u8; 32] {
    let hk = Hkdf::<Sha256>::new(Some(salt), ikm);
    let mut out = [0u8; 32];
    hk.expand(info, &mut out).expect("32 bayt HKDF çıktısı her zaman geçerli");
    out
}

fn hmac32(key: &[u8], data: &[u8]) -> [u8; 32] {
    let mut mac = <HmacSha256 as Mac>::new_from_slice(key).expect("HMAC her anahtar uzunluğunu kabul eder");
    mac.update(data);
    mac.finalize().into_bytes().into()
}

fn ct_eq(a: &[u8], b: &[u8]) -> bool {
    a.len() == b.len() && a.iter().zip(b).fold(0u8, |acc, (x, y)| acc | (x ^ y)) == 0
}

pub fn transcript(device_id: &str, msg_a: &[u8], msg_b: &[u8]) -> [u8; 32] {
    let mut h = Sha256::new();
    h.update(b"TKPLAY-PAIR-V2");
    for part in [device_id.as_bytes(), msg_a, msg_b] {
        h.update((part.len() as u32).to_be_bytes());
        h.update(part);
    }
    h.finalize().into()
}

/// Eşleşme sonrası her iki tarafın elinde olan anahtarlar.
pub struct PairKeys {
    confirm_client: [u8; 32],
    confirm_server: [u8; 32],
    seal: [u8; 32],
    transcript: [u8; 32],
}

impl Drop for PairKeys {
    fn drop(&mut self) {
        self.confirm_client.zeroize();
        self.confirm_server.zeroize();
        self.seal.zeroize();
    }
}

impl PairKeys {
    pub fn from_shared(shared: &[u8], transcript: [u8; 32]) -> Self {
        Self {
            confirm_client: hkdf32(shared, &transcript, b"tkplay v2 confirm client"),
            confirm_server: hkdf32(shared, &transcript, b"tkplay v2 confirm server"),
            seal: hkdf32(shared, &transcript, b"tkplay v2 pair seal"),
            transcript,
        }
    }
    pub fn client_confirm(&self) -> [u8; 32] {
        hmac32(&self.confirm_client, &self.transcript)
    }
    pub fn server_confirm(&self) -> [u8; 32] {
        hmac32(&self.confirm_server, &self.transcript)
    }
    pub fn verify_client_confirm(&self, tag: &[u8]) -> bool {
        ct_eq(&self.client_confirm(), tag)
    }
    pub fn verify_server_confirm(&self, tag: &[u8]) -> bool {
        ct_eq(&self.server_confirm(), tag)
    }
    pub fn seal<T: Serialize>(&self, value: &T) -> Result<SealedBox, CryptoError> {
        seal_with(&self.seal, b"TKPLAY-V2|pair", value)
    }
    pub fn open<T: DeserializeOwned>(&self, sealed: &SealedBox) -> Result<T, CryptoError> {
        open_with(&self.seal, b"TKPLAY-V2|pair", sealed)
    }
}

// ── Eşleşme: sunucu (masaüstü) tarafı ─────────────────────────────────────────

/// İstemcinin ilk mesajını alır; sunucunun cevabını ve anahtarları döner.
pub fn server_pair_respond(
    pairing_secret: &[u8; 32],
    device_id: &str,
    msg_a: &[u8],
) -> Result<(Vec<u8>, PairKeys), CryptoError> {
    let (state, msg_b) = Spake2::<Ed25519Group>::start_b(
        &Password::new(pairing_secret),
        &Identity::new(ID_CLIENT),
        &Identity::new(ID_SERVER),
    );
    let mut shared = state.finish(msg_a).map_err(|_| CryptoError::Spake)?;
    let keys = PairKeys::from_shared(&shared, transcript(device_id, msg_a, &msg_b));
    shared.zeroize();
    Ok((msg_b, keys))
}

/// Eşleşmede sunucunun cihaza şifreli gönderdiği bilgiler.
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PairGrant {
    /// Cihaza özel 256 bit anahtar (base64url).
    pub device_key: String,
    pub host_id: String,
    pub host_name: String,
}

// ── Şifreli kutu (AEAD) ───────────────────────────────────────────────────────

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SealedBox {
    /// 24 bayt nonce (base64url)
    pub n: String,
    /// Şifreli metin + 16 bayt doğrulama etiketi (base64url)
    pub c: String,
}

fn seal_with<T: Serialize>(key: &[u8; 32], aad: &[u8], value: &T) -> Result<SealedBox, CryptoError> {
    let cipher = XChaCha20Poly1305::new(key.into());
    let nonce: [u8; 24] = random_bytes();
    let mut plain = serde_json::to_vec(value).map_err(|_| CryptoError::Encoding)?;
    let ct = cipher
        .encrypt(XNonce::from_slice(&nonce), Payload { msg: &plain, aad })
        .map_err(|_| CryptoError::Decrypt);
    plain.zeroize();
    Ok(SealedBox {
        n: b64(&nonce),
        c: b64(&ct?),
    })
}

fn open_with<T: DeserializeOwned>(key: &[u8; 32], aad: &[u8], sealed: &SealedBox) -> Result<T, CryptoError> {
    let nonce = unb64(&sealed.n)?;
    if nonce.len() != 24 {
        return Err(CryptoError::Encoding);
    }
    let ct = unb64(&sealed.c)?;
    let cipher = XChaCha20Poly1305::new(key.into());
    let mut plain = cipher
        .decrypt(XNonce::from_slice(&nonce), Payload { msg: &ct, aad })
        .map_err(|_| CryptoError::Decrypt)?;
    let value = serde_json::from_slice(&plain).map_err(|_| CryptoError::Encoding);
    plain.zeroize();
    value
}

// ── Oturum anahtarları ────────────────────────────────────────────────────────

/// Cihaz anahtarından türetilen yön ayrımlı oturum anahtarları.
pub struct SessionKeys {
    c2s: [u8; 32],
    s2c: [u8; 32],
    aad_c2s: Vec<u8>,
    aad_s2c: Vec<u8>,
}

impl Drop for SessionKeys {
    fn drop(&mut self) {
        self.c2s.zeroize();
        self.s2c.zeroize();
    }
}

impl SessionKeys {
    pub fn new(device_key: &[u8], device_id: &str) -> Self {
        Self {
            c2s: hkdf32(device_key, device_id.as_bytes(), b"tkplay v2 session c2s"),
            s2c: hkdf32(device_key, device_id.as_bytes(), b"tkplay v2 session s2c"),
            aad_c2s: format!("TKPLAY-V2|c2s|{device_id}").into_bytes(),
            aad_s2c: format!("TKPLAY-V2|s2c|{device_id}").into_bytes(),
        }
    }
    pub fn seal_request<T: Serialize>(&self, v: &T) -> Result<SealedBox, CryptoError> {
        seal_with(&self.c2s, &self.aad_c2s, v)
    }
    pub fn open_request<T: DeserializeOwned>(&self, b: &SealedBox) -> Result<T, CryptoError> {
        open_with(&self.c2s, &self.aad_c2s, b)
    }
    pub fn seal_response<T: Serialize>(&self, v: &T) -> Result<SealedBox, CryptoError> {
        seal_with(&self.s2c, &self.aad_s2c, v)
    }
    pub fn open_response<T: DeserializeOwned>(&self, b: &SealedBox) -> Result<T, CryptoError> {
        open_with(&self.s2c, &self.aad_s2c, b)
    }
}

/// Ağ üzerindeki şifreli istek zarfı.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Envelope {
    pub v: u32,
    /// Cihaz kimliği (gizli değil; hangi anahtarın kullanılacağını söyler)
    pub d: String,
    #[serde(flatten)]
    pub sealed: SealedBox,
}

/// Şifrenin içindeki istek.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct RpcRequest {
    /// Unix zamanı (ms)
    pub ts: i64,
    /// Tek kullanımlık istek kimliği (16 bayt, base64url)
    pub id: String,
    /// "state" | "command"
    pub m: String,
    #[serde(default)]
    pub p: serde_json::Value,
}

/// Şifrenin içindeki yanıt.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct RpcResponse {
    /// Yanıtın ait olduğu istek kimliği
    pub rid: String,
    pub ok: bool,
    #[serde(default)]
    pub result: serde_json::Value,
    #[serde(default)]
    pub error: Option<String>,
}

pub fn now_ms() -> i64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0)
}

pub fn new_request(method: &str, params: serde_json::Value) -> RpcRequest {
    RpcRequest {
        ts: now_ms(),
        id: b64(&random_bytes::<16>()),
        m: method.to_string(),
        p: params,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn session_roundtrip_and_tamper_detection() {
        let key = random_bytes::<32>();
        let s = SessionKeys::new(&key, "dev1");
        let req = new_request("command", serde_json::json!({"action":"next"}));
        let sealed = s.seal_request(&req).unwrap();
        let back: RpcRequest = s.open_request(&sealed).unwrap();
        assert_eq!(back.id, req.id);

        // Değiştirilmiş şifreli metin reddedilir.
        let mut raw = unb64(&sealed.c).unwrap();
        raw[0] ^= 1;
        let tampered = SealedBox { n: sealed.n.clone(), c: b64(&raw) };
        assert!(s.open_request::<RpcRequest>(&tampered).is_err());

        // İstek, yanıt anahtarıyla veya başka cihazın anahtarıyla açılamaz.
        assert!(s.open_response::<RpcRequest>(&sealed).is_err());
        let other = SessionKeys::new(&key, "dev2");
        assert!(other.open_request::<RpcRequest>(&sealed).is_err());
    }

    #[test]
    fn weak_passwords_rejected() {
        assert!(check_password_strength("kisa").is_err());
        assert!(check_password_strength("aaaaaaaaaa").is_err());
        assert!(check_password_strength("12345678").is_err());
        assert!(check_password_strength("Gece-Yarisi-42").is_ok());
    }
}
