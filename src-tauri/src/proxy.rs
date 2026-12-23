use axum::{
    body::Body,
    extract::{Query, State},
    http::{header, HeaderMap, StatusCode},
    response::Response,
    routing::get,
    Router,
};
use serde::Deserialize;
use std::collections::{HashMap, VecDeque};
use std::io::Read;
use std::path::{Path, PathBuf};
use std::sync::Arc;
use tokio::fs::File;
use tokio::io::{AsyncReadExt, AsyncSeekExt, SeekFrom};
use tokio::net::TcpListener;
use tokio::sync::RwLock;
use tokio_util::io::ReaderStream;
use tower_http::cors::{Any, CorsLayer};
use uuid::Uuid;

#[cfg(windows)]
const CREATE_NO_WINDOW: u32 = 0x0800_0000;

#[derive(Clone)]
pub struct RemoteTarget {
    pub url: String,
    pub headers: HashMap<String, String>,
}

type CoverEntry = Option<(String, Vec<u8>)>;

const MAX_TARGETS: usize = 120;
const MAX_COVERS: usize = 260;
const MAX_COVER_BYTES: usize = 48 * 1024 * 1024;

#[derive(Clone)]
pub struct MediaProxy {
    pub port: u16,
    /// The address, including a secret path that changes on every start. Sites in the built-in browser can also
    /// send requests to 127.0.0.1, so without this key they could read files on the computer.
    pub base: String,
    targets: Arc<RwLock<VecDeque<(String, RemoteTarget)>>>,
    covers: Arc<RwLock<HashMap<String, CoverEntry>>>,
    ffmpeg_sem: Arc<tokio::sync::Semaphore>,
    ffmpeg_path: Option<PathBuf>,
    client: reqwest::Client,
}

#[derive(Deserialize)]
struct LocalQuery {
    path: String,
    #[serde(default)]
    fast: Option<u8>,
}

#[derive(Deserialize)]
struct RemoteQuery {
    id: String,
}

impl MediaProxy {
    pub async fn start(ffmpeg_path: Option<PathBuf>) -> Result<Self, String> {
        let targets = Arc::new(RwLock::new(VecDeque::new()));
        let covers = Arc::new(RwLock::new(HashMap::new()));
        let client = reqwest::Client::builder()
            .user_agent("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36")
            .tcp_nodelay(true)
            .pool_max_idle_per_host(16)
            .pool_idle_timeout(std::time::Duration::from_secs(90))
            .connect_timeout(std::time::Duration::from_secs(12))
            .build()
            .map_err(|e| tx!("Couldn't start the HTTP client: {e}", "HTTP istemcisi başlatılamadı: {e}"))?;

        let listener = TcpListener::bind("127.0.0.1:0")
            .await
            .map_err(|e| tx!("Couldn't start the local media server: {e}", "Yerel medya sunucusu başlatılamadı: {e}"))?;
        let port = listener
            .local_addr()
            .map_err(|e| e.to_string())?
            .port();

        let token = Uuid::new_v4().simple().to_string();
        let state = Self {
            port,
            base: format!("http://127.0.0.1:{port}/{token}"),
            targets,
            covers,
            ffmpeg_sem: Arc::new(tokio::sync::Semaphore::new(2)),
            ffmpeg_path,
            client,
        };

        let cors = CorsLayer::new()
            .allow_origin(Any)
            .allow_methods(Any)
            .allow_headers(Any);

        let media = Router::new()
            .route("/local", get(serve_local_file))
            .route("/cover", get(serve_local_cover))
            .route("/remote", get(serve_remote_stream));
        let app = Router::new()
            .nest(&format!("/{token}"), media)
            .layer(cors)
            .with_state(state.clone());

        tokio::spawn(async move {
            let _ = axum::serve(listener, app).await;
        });

        Ok(state)
    }

    pub async fn register_remote(&self, url: String, headers: HashMap<String, String>) -> String {
        let id = Uuid::new_v4().to_string();
        let mut map = self.targets.write().await;
        if map.len() >= MAX_TARGETS {
            map.pop_front(); // The oldest link goes; the stream that is playing now isn't cut.
        }
        map.push_back((id.clone(), RemoteTarget { url, headers }));
        format!("{}/remote?id={id}", self.base)
    }

    pub fn local_url(&self, file_path: &str) -> String {
        format!("{}/local?path={}", self.base, urlencoding::encode(file_path))
    }

    pub async fn get_cover_bytes(&self, file_path: &str) -> Option<(String, Vec<u8>)> {
        self.get_cover_bytes_opts(file_path, false).await
    }

    pub async fn get_cover_bytes_opts(
        &self,
        file_path: &str,
        fast_only: bool,
    ) -> Option<(String, Vec<u8>)> {
        let key = file_path.to_string();
        {
            let cache = self.covers.read().await;
            if let Some(cached) = cache.get(&key) {
                return cached.clone();
            }
        }

        let path_fast = PathBuf::from(file_path);
        let fast_res = tokio::task::spawn_blocking(move || extract_cover_fast(&path_fast))
            .await
            .ok()
            .flatten();

        if fast_res.is_some() || fast_only {
            if fast_res.is_some() {
                self.store_cover(key, fast_res.clone()).await;
            }
            return fast_res;
        }

        let _permit = self.ffmpeg_sem.acquire().await.ok()?;
        let path_ff = PathBuf::from(file_path);
        let ff = self.ffmpeg_path.clone();
        let extracted =
            tokio::task::spawn_blocking(move || extract_cover_ffmpeg(&path_ff, ff.as_deref()))
                .await
                .ok()
                .flatten();

        self.store_cover(key, extracted.clone()).await;
        extracted
    }

    async fn store_cover(&self, key: String, cover: CoverEntry) {
        let mut cache = self.covers.write().await;
        let bytes: usize = cache.values().flatten().map(|(_, b)| b.len()).sum();
        if cache.len() >= MAX_COVERS || bytes >= MAX_COVER_BYTES {
            cache.clear();
        }
        cache.insert(key, cover);
    }
}

fn guess_mime(path: &Path) -> &'static str {
    match path
        .extension()
        .and_then(|e| e.to_str())
        .map(|s| s.to_ascii_lowercase())
        .as_deref()
    {
        Some("mp4") | Some("m4v") => "video/mp4",
        Some("webm") => "video/webm",
        Some("mkv") => "video/x-matroska",
        Some("mov") => "video/quicktime",
        Some("mp3") => "audio/mpeg",
        Some("m4a") | Some("aac") => "audio/mp4",
        Some("opus") | Some("ogg") => "audio/ogg",
        Some("flac") => "audio/flac",
        Some("wav") => "audio/wav",
        Some("jpg") | Some("jpeg") => "image/jpeg",
        Some("png") => "image/png",
        Some("webp") => "image/webp",
        Some("gif") => "image/gif",
        Some("bmp") => "image/bmp",
        Some("svg") => "image/svg+xml",
        _ => "application/octet-stream",
    }
}

fn detect_image_mime(bytes: &[u8]) -> Option<&'static str> {
    if bytes.len() >= 3 && bytes[0] == 0xFF && bytes[1] == 0xD8 && bytes[2] == 0xFF {
        Some("image/jpeg")
    } else if bytes.len() >= 8 && &bytes[0..8] == b"\x89PNG\r\n\x1a\n" {
        Some("image/png")
    } else if bytes.len() >= 12 && &bytes[0..4] == b"RIFF" && &bytes[8..12] == b"WEBP" {
        Some("image/webp")
    } else {
        None
    }
}

fn find_image_start(slice: &[u8]) -> Option<(usize, &'static str)> {
    // Scan the first 128 bytes of an APIC/covr payload for JPEG / PNG / WEBP magic bytes
    let scan_end = slice.len().min(256);
    for i in 0..scan_end {
        if let Some(mime) = detect_image_mime(&slice[i..]) {
            return Some((i, mime));
        }
    }
    None
}

/// Pure-Rust instant ID3v2 APIC extractor for MP3 files (< 1ms, zero subprocesses)
fn extract_id3v2_cover(bytes: &[u8]) -> Option<(String, Vec<u8>)> {
    if bytes.len() < 10 || &bytes[0..3] != b"ID3" {
        return None;
    }
    let major = bytes[3];
    let tag_size = (((bytes[6] & 0x7F) as usize) << 21)
        | (((bytes[7] & 0x7F) as usize) << 14)
        | (((bytes[8] & 0x7F) as usize) << 7)
        | ((bytes[9] & 0x7F) as usize);
    let end = (10 + tag_size).min(bytes.len());
    let mut pos = 10;

    // Skip extended header if present
    if (bytes[5] & 0x40) != 0 && pos + 4 <= end {
        let ext_sz = u32::from_be_bytes([bytes[pos], bytes[pos + 1], bytes[pos + 2], bytes[pos + 3]]) as usize;
        pos = (pos + ext_sz).min(end);
    }

    while pos + 10 <= end {
        let frame_id = &bytes[pos..pos + 4];
        if frame_id[0] == 0 {
            break;
        }
        let frame_size = if major == 4 {
            (((bytes[pos + 4] & 0x7F) as usize) << 21)
                | (((bytes[pos + 5] & 0x7F) as usize) << 14)
                | (((bytes[pos + 6] & 0x7F) as usize) << 7)
                | ((bytes[pos + 7] & 0x7F) as usize)
        } else {
            u32::from_be_bytes([
                bytes[pos + 4],
                bytes[pos + 5],
                bytes[pos + 6],
                bytes[pos + 7],
            ]) as usize
        };
        if frame_size == 0 || pos + 10 + frame_size > end {
            break;
        }
        if frame_id == b"APIC" {
            let payload = &bytes[pos + 10..pos + 10 + frame_size];
            if let Some((offset, mime)) = find_image_start(payload) {
                return Some((mime.to_string(), payload[offset..].to_vec()));
            }
        }
        pos += 10 + frame_size;
    }
    None
}

/// Pure-Rust instant MP4/M4A `covr` atom extractor
fn extract_mp4_cover(bytes: &[u8]) -> Option<(String, Vec<u8>)> {
    let needle = b"covr";
    let mut i = 0;
    while i + 24 < bytes.len() {
        if &bytes[i..i + 4] == needle {
            if i >= 4 {
                let covr_size =
                    u32::from_be_bytes([bytes[i - 4], bytes[i - 3], bytes[i - 2], bytes[i - 1]])
                        as usize;
                let covr_end = (i - 4 + covr_size).min(bytes.len());
                // Look for `data` atom inside `covr`
                let mut p = i + 4;
                while p + 16 <= covr_end {
                    let atom_sz = u32::from_be_bytes([
                        bytes[p],
                        bytes[p + 1],
                        bytes[p + 2],
                        bytes[p + 3],
                    ]) as usize;
                    if atom_sz < 16 || p + atom_sz > covr_end {
                        break;
                    }
                    if &bytes[p + 4..p + 8] == b"data" {
                        let img = &bytes[p + 16..p + atom_sz];
                        if let Some(mime) = detect_image_mime(img) {
                            return Some((mime.to_string(), img.to_vec()));
                        }
                    }
                    p += atom_sz;
                }
            }
        }
        i += 1;
    }
    None
}

/// Pure-Rust instant FLAC PICTURE metadata block extractor
fn extract_flac_cover(bytes: &[u8]) -> Option<(String, Vec<u8>)> {
    if bytes.len() < 8 || &bytes[0..4] != b"fLaC" {
        return None;
    }
    let mut pos = 4;
    while pos + 4 <= bytes.len() {
        let header = bytes[pos];
        let is_last = (header & 0x80) != 0;
        let block_type = header & 0x7F;
        let block_len =
            ((bytes[pos + 1] as usize) << 16) | ((bytes[pos + 2] as usize) << 8) | (bytes[pos + 3] as usize);
        pos += 4;
        if pos + block_len > bytes.len() {
            break;
        }
        if block_type == 6 {
            let block = &bytes[pos..pos + block_len];
            if let Some((offset, mime)) = find_image_start(block) {
                return Some((mime.to_string(), block[offset..].to_vec()));
            }
        }
        pos += block_len;
        if is_last {
            break;
        }
    }
    None
}

fn extract_cover_fast(path: &Path) -> Option<(String, Vec<u8>)> {
    if !path.is_file() {
        return None;
    }

    // 1. Check same-name sidecar thumbnail (e.g., song.jpg / song.webp / song.png)
    for ext in ["jpg", "jpeg", "png", "webp"] {
        let sidecar = path.with_extension(ext);
        if sidecar.is_file() {
            if let Ok(data) = std::fs::read(&sidecar) {
                if let Some(mime) = detect_image_mime(&data) {
                    return Some((mime.to_string(), data));
                }
            }
        }
    }

    let ext = path
        .extension()
        .and_then(|e| e.to_str())
        .map(|s| s.to_ascii_lowercase())
        .unwrap_or_default();

    // 2. Read header slice (512 KB first, up to 4 MB only if ID3v2 declares a larger tag)
    if matches!(ext.as_str(), "mp3" | "m4a" | "flac") {
        if let Ok(mut f) = std::fs::File::open(path) {
            let initial_read = 512 * 1024;
            let mut buf = Vec::new();
            let _ = std::io::Read::by_ref(&mut f)
                .take(initial_read)
                .read_to_end(&mut buf);

            if ext == "mp3" && buf.len() >= 10 && &buf[0..3] == b"ID3" {
                let tag_size = (((buf[6] & 0x7F) as usize) << 21)
                    | (((buf[7] & 0x7F) as usize) << 14)
                    | (((buf[8] & 0x7F) as usize) << 7)
                    | ((buf[9] & 0x7F) as usize);
                let needed = (10 + tag_size).min(4 * 1024 * 1024);
                if needed > buf.len() {
                    let extra = (needed - buf.len()) as u64;
                    let _ = std::io::Read::by_ref(&mut f)
                        .take(extra)
                        .read_to_end(&mut buf);
                }
            }

            let found = match ext.as_str() {
                "mp3" => extract_id3v2_cover(&buf),
                "m4a" => extract_mp4_cover(&buf),
                "flac" => extract_flac_cover(&buf),
                _ => None,
            };
            if found.is_some() {
                return found;
            }
        }
    }

    None
}

fn extract_cover_ffmpeg(path: &Path, ffmpeg_path: Option<&Path>) -> Option<(String, Vec<u8>)> {
    if !path.is_file() {
        return None;
    }
    let ext = path
        .extension()
        .and_then(|e| e.to_str())
        .map(|s| s.to_ascii_lowercase())
        .unwrap_or_default();

    // 3. FFmpeg fallback (handles Opus/OGG embedded art, MP4 tail-moov atoms, or video frame grab)
    let ff = ffmpeg_path?;
    let mut cmd = std::process::Command::new(ff);
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        cmd.creation_flags(CREATE_NO_WINDOW);
    }
    let is_video = matches!(ext.as_str(), "mp4" | "mkv" | "webm" | "mov" | "m4v");
    let args: Vec<&str> = if is_video {
        vec![
            "-v",
            "quiet",
            "-ss",
            "00:00:02",
            "-i",
            path.to_str()?,
            "-an",
            "-frames:v",
            "1",
            "-vf",
            "scale=480:-1",
            "-f",
            "image2pipe",
            "-vcodec",
            "mjpeg",
            "-",
        ]
    } else {
        vec![
            "-v",
            "quiet",
            "-i",
            path.to_str()?,
            "-an",
            "-frames:v",
            "1",
            "-f",
            "image2pipe",
            "-vcodec",
            "mjpeg",
            "-",
        ]
    };

    let output = cmd.args(&args).output().ok()?;
    if output.status.success() && !output.stdout.is_empty() {
        if let Some(mime) = detect_image_mime(&output.stdout) {
            return Some((mime.to_string(), output.stdout));
        }
    }
    None
}

async fn serve_local_cover(
    State(state): State<MediaProxy>,
    Query(query): Query<LocalQuery>,
) -> Result<Response, StatusCode> {
    let fast_only = query.fast.unwrap_or(0) == 1;
    match state.get_cover_bytes_opts(&query.path, fast_only).await {
        Some((mime, bytes)) => Response::builder()
            .status(StatusCode::OK)
            .header(header::CONTENT_TYPE, mime)
            .header(header::CACHE_CONTROL, "public, max-age=86400")
            .body(Body::from(bytes))
            .map_err(|_| StatusCode::INTERNAL_SERVER_ERROR),
        None => Err(StatusCode::NOT_FOUND),
    }
}

/// `None`: no range or it couldn't be read (the whole file is sent). `Some(Err)`: the range is outside the file (416).
fn parse_byte_range(header: &str, size: u64) -> Option<Result<(u64, u64), ()>> {
    let (start, end) = header.trim().strip_prefix("bytes=")?.split_once('-')?;
    let last = size.saturating_sub(1);
    let (start, end) = if start.is_empty() {
        let tail: u64 = end.parse().ok().filter(|n| *n > 0)?;
        (size.saturating_sub(tail), last)
    } else {
        let end = if end.is_empty() { last } else { end.parse::<u64>().ok()?.min(last) };
        (start.parse().ok()?, end)
    };
    Some(if start < size && start <= end { Ok((start, end)) } else { Err(()) })
}

async fn serve_local_file(
    Query(query): Query<LocalQuery>,
    headers: HeaderMap,
) -> Result<Response, StatusCode> {
    let path = PathBuf::from(&query.path);
    let mut file = File::open(&path).await.map_err(|_| StatusCode::NOT_FOUND)?;
    let metadata = file.metadata().await.map_err(|_| StatusCode::NOT_FOUND)?;
    let file_size = metadata.len();
    let mime = guess_mime(&path);

    let range = headers
        .get(header::RANGE)
        .and_then(|h| h.to_str().ok())
        .and_then(|h| parse_byte_range(h, file_size));
    match range {
        Some(Ok((start, end))) => {
            let chunk_len = end - start + 1;
            file.seek(SeekFrom::Start(start))
                .await
                .map_err(|_| StatusCode::INTERNAL_SERVER_ERROR)?;
            let stream = ReaderStream::with_capacity(file.take(chunk_len), 256 * 1024);
            return Response::builder()
                .status(StatusCode::PARTIAL_CONTENT)
                .header(header::CONTENT_TYPE, mime)
                .header(header::ACCEPT_RANGES, "bytes")
                .header(
                    header::CONTENT_RANGE,
                    format!("bytes {start}-{end}/{file_size}"),
                )
                .header(header::CONTENT_LENGTH, chunk_len.to_string())
                .body(Body::from_stream(stream))
                .map_err(|_| StatusCode::INTERNAL_SERVER_ERROR);
        }
        Some(Err(())) => {
            return Response::builder()
                .status(StatusCode::RANGE_NOT_SATISFIABLE)
                .header(header::CONTENT_RANGE, format!("bytes */{file_size}"))
                .body(Body::empty())
                .map_err(|_| StatusCode::INTERNAL_SERVER_ERROR);
        }
        None => {}
    }

    let stream = ReaderStream::with_capacity(file, 256 * 1024);
    Response::builder()
        .status(StatusCode::OK)
        .header(header::CONTENT_TYPE, mime)
        .header(header::ACCEPT_RANGES, "bytes")
        .header(header::CONTENT_LENGTH, file_size.to_string())
        .body(Body::from_stream(stream))
        .map_err(|_| StatusCode::INTERNAL_SERVER_ERROR)
}

pub(crate) fn rewrite_googlevideo_range(url: &str, incoming_range: Option<&str>) -> Option<String> {
    if !url.contains("googlevideo.com") {
        return incoming_range.map(str::to_string);
    }

    let mut start: u64 = 0;
    let mut explicit_end: Option<u64> = None;

    if let Some(raw) = incoming_range {
        if let Some(spec) = raw.trim().strip_prefix("bytes=") {
            if let Some((s_str, e_str)) = spec.split_once('-') {
                start = s_str.trim().parse::<u64>().unwrap_or(0);
                if !e_str.trim().is_empty() {
                    explicit_end = e_str.trim().parse::<u64>().ok();
                }
            }
        }
    }

    let chunk_size: u64 = if start == 0 { 1_048_576 } else { 2_097_152 };
    let end = match explicit_end {
        Some(e) if e >= start && (e - start) <= 4_194_304 => e,
        _ => start + chunk_size - 1,
    };
    Some(format!("bytes={start}-{end}"))
}

async fn serve_remote_stream(
    State(state): State<MediaProxy>,
    Query(query): Query<RemoteQuery>,
    headers: HeaderMap,
) -> Result<Response, StatusCode> {
    let target = {
        let map = state.targets.read().await;
        map.iter()
            .find(|(id, _)| *id == query.id)
            .map(|(_, target)| target.clone())
    }
    .ok_or(StatusCode::NOT_FOUND)?;

    let mut req = state.client.get(&target.url);
    for (k, v) in &target.headers {
        if k.eq_ignore_ascii_case("host") || k.eq_ignore_ascii_case("range") {
            continue;
        }
        req = req.header(k.as_str(), v.as_str());
    }
    let incoming_range = headers.get(header::RANGE).and_then(|r| r.to_str().ok());
    if let Some(final_range) = rewrite_googlevideo_range(&target.url, incoming_range) {
        req = req.header(header::RANGE, final_range);
    }

    let resp = req.send().await.map_err(|_| StatusCode::BAD_GATEWAY)?;
    let status = StatusCode::from_u16(resp.status().as_u16()).unwrap_or(StatusCode::OK);

    let mut builder = Response::builder()
        .status(status)
        .header(header::ACCEPT_RANGES, "bytes");

    for h in [
        header::CONTENT_TYPE,
        header::CONTENT_LENGTH,
        header::CONTENT_RANGE,
    ] {
        if let Some(val) = resp.headers().get(&h) {
            builder = builder.header(h, val);
        }
    }

    let stream = resp.bytes_stream();
    builder
        .body(Body::from_stream(stream))
        .map_err(|_| StatusCode::INTERNAL_SERVER_ERROR)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn byte_ranges_follow_the_http_rules() {
        assert_eq!(parse_byte_range("bytes=0-", 1000), Some(Ok((0, 999))));
        assert_eq!(parse_byte_range("bytes=10-19", 1000), Some(Ok((10, 19))));
        assert_eq!(parse_byte_range("bytes=990-5000", 1000), Some(Ok((990, 999))));
        assert_eq!(parse_byte_range("bytes=-500", 1000), Some(Ok((500, 999))));
        assert_eq!(parse_byte_range("bytes=-5000", 1000), Some(Ok((0, 999))));
        assert_eq!(parse_byte_range("bytes=1000-", 1000), Some(Err(())));
        assert_eq!(parse_byte_range("bytes=0-", 0), Some(Err(())));
        assert_eq!(parse_byte_range("bytes=0-1,5-6", 1000), None);
    }

    #[tokio::test]
    async fn local_files_need_the_secret_path_and_old_streams_are_evicted_one_by_one() {
        let proxy = MediaProxy::start(None).await.unwrap();
        let file = std::env::temp_dir().join(format!("tkplay-proxy-{}.txt", Uuid::new_v4()));
        std::fs::write(&file, b"gizli").unwrap();
        let path = file.to_string_lossy().to_string();

        let allowed = reqwest::get(proxy.local_url(&path)).await.unwrap();
        assert_eq!(allowed.status(), 200);
        assert_eq!(allowed.text().await.unwrap(), "gizli");
        let guessed = format!(
            "http://127.0.0.1:{}/local?path={}",
            proxy.port,
            urlencoding::encode(&path)
        );
        assert_eq!(reqwest::get(guessed).await.unwrap().status(), 404);
        std::fs::remove_file(&file).unwrap();

        for i in 0..MAX_TARGETS + 5 {
            proxy.register_remote(format!("http://x/{i}"), HashMap::new()).await;
        }
        let map = proxy.targets.read().await;
        assert_eq!(map.len(), MAX_TARGETS);
        assert_eq!(map[0].1.url, "http://x/5");
    }

    #[test]
    fn rewrites_open_ended_googlevideo_ranges_into_fast_chunks() {
        let gv = "https://rr1---sn-abc.googlevideo.com/videoplayback?id=123";
        assert_eq!(
            rewrite_googlevideo_range(gv, None),
            Some("bytes=0-1048575".into())
        );
        assert_eq!(
            rewrite_googlevideo_range(gv, Some("bytes=0-")),
            Some("bytes=0-1048575".into())
        );
        assert_eq!(
            rewrite_googlevideo_range(gv, Some("bytes=1048576-")),
            Some("bytes=1048576-3145727".into())
        );
        assert_eq!(
            rewrite_googlevideo_range("https://cdn.example.com/song.mp3", Some("bytes=0-")),
            Some("bytes=0-".into())
        );
    }
}
