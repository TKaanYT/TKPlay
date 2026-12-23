use crate::i18n::pick;
use crate::engine::{configure_command, locate_ffmpeg};
use base64::{engine::general_purpose, Engine};
use chrono::Utc;
use cpal::traits::{DeviceTrait, HostTrait, StreamTrait};
use rustfft::{num_complex::Complex, FftPlanner};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::collections::HashMap;
use std::f64::consts::PI;
use std::process::Stdio;
use std::sync::{Arc, Mutex};
use std::time::{Duration, SystemTime, UNIX_EPOCH};
use tauri::AppHandle;
use tokio::process::Command;
use uuid::Uuid;

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RecognizedTrack {
    pub matched: bool,
    pub title: String,
    pub artist: String,
    pub album: Option<String>,
    pub release_year: Option<String>,
    pub genre: Option<String>,
    pub label: Option<String>,
    pub cover_art: Option<String>,
    pub shazam_url: Option<String>,
    pub youtube_query: String,
    pub lyrics_snippet: Vec<String>,
    pub retry_ms: Option<u64>,
    pub recognized_at: String,
}

const DATA_URI_PREFIX: &str = "data:audio/vnd.shazam.sig;base64,";
const HEADER_MAGIC: u32 = 0xcafe_2580;
const HEADER_SECOND_MAGIC: u32 = 0x9411_9c00;
const HEADER_FIXED_VALUE: u32 = 0x007c_0000;
const SAMPLE_RATE_ID_SHIFT: u32 = 27;
const BODY_MAGIC: u32 = 0x4000_0000;
const BAND_MARKER_BASE: u32 = 0x6003_0040;
const FRAME_ESCAPE: u8 = 0xff;

pub const SAMPLE_RATE_HZ: u32 = 16000;
const SEGMENT_SECONDS: usize = 12;
const FRAME_LENGTH: usize = 2048;
const HOP_LENGTH: usize = 128;
const BIN_COUNT: usize = FRAME_LENGTH / 2 + 1;
const HISTORY_LENGTH: usize = 256;
const PEAK_LAG: usize = 45;
const REFERENCE_LAG: usize = 48;
const FREQUENCY_NEIGHBOUR_DISTANCES: [usize; 4] = [2, 3, 6, 9];
const TIME_NEIGHBOUR_DISTANCES: [usize; 7] = [4, 7, 14, 21, 28, 35, 42];
const SPREAD_BACK_LAGS: [usize; 3] = [1, 3, 6];
const FIRST_PEAK_BIN: usize = 10;
const LAST_PEAK_BIN: usize = 1014;
const MIN_PEAK_POWER: f32 = 1.0 / 64.0;
const REFINED_BIN_HZ_NUMERATOR: u32 = 125;
const REFINED_BIN_HZ_DENOMINATOR: u32 = 1024;

#[derive(Hash, Eq, PartialEq, PartialOrd, Ord, Debug, Clone, Copy)]
pub enum FrequencyBand {
    Hz250To520 = 0,
    Hz520To1450 = 1,
    Hz1450To3500 = 2,
    Hz3500To5500 = 3,
}

impl FrequencyBand {
    pub fn containing(frequency_hz: u32) -> Option<Self> {
        match frequency_hz {
            250..=519 => Some(FrequencyBand::Hz250To520),
            520..=1449 => Some(FrequencyBand::Hz520To1450),
            1450..=3499 => Some(FrequencyBand::Hz1450To3500),
            3500..=5500 => Some(FrequencyBand::Hz3500To5500),
            _ => None,
        }
    }
}

pub struct FrequencyPeak {
    pub frame: u32,
    pub magnitude: u16,
    pub refined_bin: u16,
}

pub struct Fingerprint {
    pub sample_rate_hz: u32,
    pub sample_count: u32,
    pub peaks_by_band: HashMap<FrequencyBand, Vec<FrequencyPeak>>,
}

fn encode_peaks(peaks: &[FrequencyPeak]) -> Vec<u8> {
    let mut encoded = Vec::with_capacity(peaks.len() * 5);
    let mut previous_frame = 0;

    for peak in peaks {
        let mut delta = peak.frame.saturating_sub(previous_frame);
        if delta >= u32::from(FRAME_ESCAPE) {
            encoded.push(FRAME_ESCAPE);
            encoded.extend_from_slice(&peak.frame.to_le_bytes());
            delta = 0;
        }
        encoded.push(delta as u8);
        encoded.extend_from_slice(&peak.magnitude.to_le_bytes());
        encoded.extend_from_slice(&peak.refined_bin.to_le_bytes());
        previous_frame = peak.frame;
    }

    encoded
}

impl Fingerprint {
    pub fn duration_ms(&self) -> u32 {
        (self.sample_count as f32 / self.sample_rate_hz as f32 * 1000.0) as u32
    }

    pub fn encode(&self) -> Vec<u8> {
        let mut bands: Vec<_> = self.peaks_by_band.iter().collect();
        bands.sort_by_key(|(band, _)| **band);

        let mut body = Vec::new();
        for (band, peaks) in bands {
            let encoded = encode_peaks(peaks);
            body.extend_from_slice(&(BAND_MARKER_BASE + *band as u32).to_le_bytes());
            body.extend_from_slice(&(encoded.len() as u32).to_le_bytes());
            body.extend_from_slice(&encoded);
            let rem = body.len() % 4;
            if rem != 0 {
                body.resize(body.len() + (4 - rem), 0);
            }
        }

        let body_length = (body.len() + 8) as u32;
        let padded_sample_count = self.sample_count + self.sample_rate_hz * 24 / 100;
        let sample_rate_id = match self.sample_rate_hz {
            8000 => 1,
            11025 => 2,
            16000 => 3,
            32000 => 4,
            44100 => 5,
            48000 => 6,
            _ => 3,
        };

        let words = [
            HEADER_MAGIC,
            0,
            body_length,
            HEADER_SECOND_MAGIC,
            0,
            0,
            0,
            sample_rate_id << SAMPLE_RATE_ID_SHIFT,
            0,
            0,
            padded_sample_count,
            HEADER_FIXED_VALUE,
            BODY_MAGIC,
            body_length,
        ];

        let mut signature = Vec::with_capacity(48 + body_length as usize);
        for word in words {
            signature.extend_from_slice(&word.to_le_bytes());
        }
        signature.extend_from_slice(&body);

        let checksum = crc32fast::hash(&signature[8..]);
        signature[4..8].copy_from_slice(&checksum.to_le_bytes());
        signature
    }

    pub fn to_data_uri(&self) -> String {
        format!(
            "{DATA_URI_PREFIX}{}",
            general_purpose::STANDARD.encode(self.encode())
        )
    }
}

#[derive(Clone)]
struct Frame {
    power: [f32; BIN_COUNT],
    spread: [f32; BIN_COUNT],
}

struct History {
    frames: Vec<Frame>,
    count: usize,
}

impl History {
    fn slot(&self, lag: usize) -> usize {
        (self.count + HISTORY_LENGTH - 1 - lag) % HISTORY_LENGTH
    }

    fn ago(&self, lag: usize) -> &Frame {
        &self.frames[self.slot(lag)]
    }

    fn ago_mut(&mut self, lag: usize) -> &mut Frame {
        let slot = self.slot(lag);
        &mut self.frames[slot]
    }
}

fn hann_window() -> Vec<f32> {
    let period = (FRAME_LENGTH + 1) as f64;
    (1..=FRAME_LENGTH)
        .map(|pos| (PI * pos as f64 / period).sin().powi(2) as f32)
        .collect()
}

fn log_magnitude(power: f32) -> f32 {
    power.ln().max(1.0 / 64.0) * 1477.3 + 6144.0
}

fn refine_bin(bin: usize, below: f32, peak: f32, above: f32) -> u16 {
    let curvature = peak * 2.0 - below - above;
    if curvature.abs() < 1e-6 {
        return (bin * 64) as u16;
    }
    let vertex_offset = (above - below) * 32.0 / curvature;
    (bin as i32 * 64 + vertex_offset as i32).max(0) as u16
}

struct Spectrogram {
    fft: std::sync::Arc<dyn rustfft::Fft<f32>>,
    window: Vec<f32>,
    samples: [i16; FRAME_LENGTH],
    fft_buf: Vec<Complex<f32>>,
    history: History,
    peaks: HashMap<FrequencyBand, Vec<FrequencyPeak>>,
}

impl Spectrogram {
    fn new() -> Self {
        let mut planner = FftPlanner::<f32>::new();
        let fft = planner.plan_fft_forward(FRAME_LENGTH);
        let silence = Frame {
            power: [0.0; BIN_COUNT],
            spread: [0.0; BIN_COUNT],
        };
        Self {
            fft,
            window: hann_window(),
            samples: [0; FRAME_LENGTH],
            fft_buf: vec![Complex::new(0.0, 0.0); FRAME_LENGTH],
            history: History {
                frames: vec![silence; HISTORY_LENGTH],
                count: 0,
            },
            peaks: HashMap::new(),
        }
    }

    fn push_hop(&mut self, hop: &[i16]) {
        self.samples.copy_within(HOP_LENGTH.., 0);
        self.samples[FRAME_LENGTH - HOP_LENGTH..].copy_from_slice(hop);

        let power = self.power_spectrum();
        let mut spread = power;
        for (bin, triple) in power.windows(3).enumerate() {
            spread[bin] = triple[0].max(triple[1]).max(triple[2]);
        }

        self.history.count += 1;

        for lag in SPREAD_BACK_LAGS {
            let earlier = &mut self.history.ago_mut(lag).spread;
            for (earlier_value, value) in earlier.iter_mut().zip(&spread) {
                *earlier_value = earlier_value.max(*value);
            }
        }

        *self.history.ago_mut(0) = Frame { power, spread };

        if self.history.count > PEAK_LAG {
            pick_peaks(&self.history, &mut self.peaks);
        }
    }

    fn power_spectrum(&mut self) -> [f32; BIN_COUNT] {
        for (dst, (&sample, &weight)) in self
            .fft_buf
            .iter_mut()
            .zip(self.samples.iter().zip(&self.window))
        {
            *dst = Complex::new(sample as f32 * weight, 0.0);
        }
        self.fft.process(&mut self.fft_buf);

        let mut power = [0.0; BIN_COUNT];
        for (value, coeff) in power.iter_mut().zip(&self.fft_buf[..BIN_COUNT]) {
            *value = (coeff.norm_sqr() / 131072.0).max(1e-10);
        }
        power
    }
}

fn pick_peaks(history: &History, peaks: &mut HashMap<FrequencyBand, Vec<FrequencyPeak>>) {
    let frame_index = (history.count - 1 - PEAK_LAG) as u32;
    let candidate = &history.ago(PEAK_LAG).power;
    let reference = &history.ago(REFERENCE_LAG).spread;

    let time_neighbours: Vec<&[f32; BIN_COUNT]> = TIME_NEIGHBOUR_DISTANCES
        .iter()
        .flat_map(|distance| [REFERENCE_LAG - distance, REFERENCE_LAG + distance])
        .map(|lag| &history.ago(lag).spread)
        .collect();

    for bin in FIRST_PEAK_BIN..=LAST_PEAK_BIN {
        let power = candidate[bin];
        let below = bin - 1;
        if power < MIN_PEAK_POWER || power < reference[below] {
            continue;
        }
        let beats_freq = FREQUENCY_NEIGHBOUR_DISTANCES
            .iter()
            .all(|d| power > reference[below - d] && power > reference[below + d]);
        if !beats_freq {
            continue;
        }
        let beats_time = time_neighbours.iter().all(|frame| power > frame[below]);
        if !beats_time {
            continue;
        }

        let magnitude = log_magnitude(power);
        let refined_bin = refine_bin(
            bin,
            log_magnitude(candidate[bin - 1]),
            magnitude,
            log_magnitude(candidate[bin + 1]),
        );
        let frequency_hz =
            u32::from(refined_bin) * REFINED_BIN_HZ_NUMERATOR / REFINED_BIN_HZ_DENOMINATOR;
        let Some(band) = FrequencyBand::containing(frequency_hz) else {
            continue;
        };

        peaks.entry(band).or_default().push(FrequencyPeak {
            frame: frame_index,
            magnitude: magnitude.clamp(0.0, u16::MAX as f32) as u16,
            refined_bin,
        });
    }
}

const USER_AGENTS: &[&str] = &[
    "Dalvik/2.1.0 (Linux; U; Android 5.0.2; VS980 4G Build/LRX22G)",
    "Dalvik/1.6.0 (Linux; U; Android 4.4.2; SM-T210 Build/KOT49H)",
    "Dalvik/2.1.0 (Linux; U; Android 5.1.1; SM-P905V Build/LMY47X)",
    "Dalvik/2.1.0 (Linux; U; Android 5.0.2; SM-S920L Build/LRX22G)",
    "Dalvik/2.1.0 (Linux; U; Android 5.0; SM-N9005 Build/LRX21V)",
    "Dalvik/2.1.0 (Linux; U; Android 6.0.1; SM-G920F Build/MMB29K)",
    "Dalvik/2.1.0 (Linux; U; Android 5.0; SM-G900F Build/LRX21T)",
    "Dalvik/2.1.0 (Linux; U; Android 6.0.1; SM-G928F Build/MMB29K)",
    "Dalvik/2.1.0 (Linux; U; Android 5.1.1; SM-J500FN Build/LMY48B)",
    "Dalvik/2.1.0 (Linux; U; Android 5.1.1; Coolpad 3320A Build/LMY47V)",
];

struct BiquadLowPass {
    b0: f64,
    b1: f64,
    b2: f64,
    a1: f64,
    a2: f64,
    z1: f64,
    z2: f64,
}

impl BiquadLowPass {
    fn new(sample_rate: f64, cutoff_hz: f64, q: f64) -> Self {
        let omega = 2.0 * PI * cutoff_hz / sample_rate;
        let sin_w = omega.sin();
        let cos_w = omega.cos();
        let alpha = sin_w / (2.0 * q);
        let a0 = 1.0 + alpha;
        Self {
            b0: ((1.0 - cos_w) * 0.5) / a0,
            b1: (1.0 - cos_w) / a0,
            b2: ((1.0 - cos_w) * 0.5) / a0,
            a1: (-2.0 * cos_w) / a0,
            a2: (1.0 - alpha) / a0,
            z1: 0.0,
            z2: 0.0,
        }
    }

    #[inline]
    fn process(&mut self, x: f64) -> f64 {
        let y = self.b0 * x + self.z1;
        self.z1 = self.b1 * x - self.a1 * y + self.z2;
        self.z2 = self.b2 * x - self.a2 * y;
        y
    }
}

/// Converts raw mono PCM (at any sample rate 8k..192k) into clean, DC-free,
/// anti-aliased, RMS-normalized 16 kHz mono `i16` samples for Shazam v5.
pub fn preprocess_pcm_to_16k(raw_samples: &[i16], input_rate: u32) -> Result<Vec<i16>, String> {
    if raw_samples.is_empty() {
        return Err(tx!("The recording is empty.", "Ses kaydı boş."));
    }

    let n = raw_samples.len();
    let mut sum = 0.0_f64;
    for &s in raw_samples {
        sum += f64::from(s) / 32768.0;
    }
    let mean = sum / n as f64;

    let mut float_buf = Vec::with_capacity(n);
    let mut peak = 0.0_f64;
    for &s in raw_samples {
        let v = (f64::from(s) / 32768.0) - mean;
        let abs_v = v.abs();
        if abs_v > peak {
            peak = abs_v;
        }
        float_buf.push(v);
    }

    if peak < 0.0008 {
        return Err(
            tx!("The microphone is too quiet. Choose the right microphone in Settings > Microphone & Sound and test its level.", "Mikrofondan yeterli ses gelmiyor. Ayarlar > Mikrofon & Ses'ten doğru mikrofonu seçip ses seviyesini test edin."),
        );
    }

    let mut resampled: Vec<f64> = if input_rate == SAMPLE_RATE_HZ {
        float_buf
    } else {
        // 4th-order Butterworth low-pass anti-aliasing filter at 7000 Hz before downsampling
        if input_rate > SAMPLE_RATE_HZ {
            let cutoff = 7000.0_f64.min((input_rate as f64) * 0.44);
            let mut lp1 = BiquadLowPass::new(input_rate as f64, cutoff, 0.5411961);
            let mut lp2 = BiquadLowPass::new(input_rate as f64, cutoff, 1.3065630);
            for v in &mut float_buf {
                *v = lp2.process(lp1.process(*v));
            }
        }

        let ratio = input_rate as f64 / f64::from(SAMPLE_RATE_HZ);
        let out_len = ((n as f64) / ratio).floor() as usize;
        let mut out = Vec::with_capacity(out_len);
        for i in 0..out_len {
            let pos = i as f64 * ratio;
            let idx = pos.floor() as usize;
            let frac = pos - idx as f64;
            let s0 = float_buf[idx];
            let s1 = float_buf.get(idx + 1).copied().unwrap_or(s0);
            out.push(s0 + (s1 - s0) * frac);
        }
        out
    };

    // Automatic RMS normalization so quiet mics still produce clean constellation peaks
    let mut sq_sum = 0.0_f64;
    let mut out_peak = 0.0_f64;
    for &v in &resampled {
        sq_sum += v * v;
        let a = v.abs();
        if a > out_peak {
            out_peak = a;
        }
    }
    let rms = (sq_sum / resampled.len().max(1) as f64).sqrt();
    if rms > 1e-6 && out_peak > 1e-6 {
        let mut gain = (0.18 / rms).clamp(0.25, 25.0);
        if out_peak * gain > 0.92 {
            gain = 0.92 / out_peak;
        }
        for v in &mut resampled {
            *v = (*v * gain).clamp(-1.0, 1.0);
        }
    }

    Ok(resampled
        .into_iter()
        .map(|v| (v * 32767.0).round().clamp(-32768.0, 32767.0) as i16)
        .collect())
}

pub fn fingerprint_samples(samples: &[i16]) -> Fingerprint {
    let mut spectrogram = Spectrogram::new();
    for hop in samples.chunks_exact(HOP_LENGTH) {
        spectrogram.push_hop(hop);
    }
    Fingerprint {
        sample_rate_hz: SAMPLE_RATE_HZ,
        sample_count: samples.len() as u32,
        peaks_by_band: spectrogram.peaks,
    }
}

async fn query_shazam(
    fp: &Fingerprint,
    session_uuid: Option<&str>,
) -> Result<RecognizedTrack, String> {
    let uuid1 = session_uuid
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(|s| s.to_uppercase())
        .unwrap_or_else(|| Uuid::new_v4().to_string().to_uppercase());
    let uuid2 = Uuid::new_v4().to_string().to_uppercase();
    let url = format!(
        "https://amp.shazam.com/discovery/v5/en-US/GB/iphone/-/tag/{uuid1}/{uuid2}\
         ?sync=true&webv3=true&sampling=true&connected=&shazamapiversion=v3\
         &sharehub=true&hubv5minorversion=v5.1&hidelb=true&video=v3"
    );

    let timestamp = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map_err(|e| e.to_string())?
        .as_millis() as u64;
    let ua = USER_AGENTS[(timestamp as usize) % USER_AGENTS.len()];

    let body = json!({
        "timezone": "Europe/Paris",
        "signature": {
            "uri": fp.to_data_uri(),
            "samplems": fp.duration_ms(),
        },
        "timestamp": timestamp,
        "context": {},
        "geolocation": {},
    });

    let client = reqwest::Client::builder()
        .timeout(std::time::Duration::from_secs(12))
        .build()
        .map_err(|e| tx!("Couldn't create the HTTP client: {e}", "HTTP istemcisi oluşturulamadı: {e}"))?;

    let resp = client
        .post(&url)
        .header("X-Shazam-Platform", "IPHONE")
        .header("X-Shazam-AppVersion", "14.1.0")
        .header("Accept", "*/*")
        .header("Accept-Language", "en-US")
        .header("User-Agent", ua)
        .json(&body)
        .send()
        .await
        .map_err(|e| tx!("Couldn't connect to Shazam: {e}", "Shazam sunucusuna bağlanılamadı: {e}"))?;

    if resp.status().as_u16() == 429 {
        return Err(
            tx!("Shazam's short-term limit was reached. Wait 10-15 seconds and try again.", "Shazam kısa süreli istek sınırına ulaştı. 10-15 saniye bekleyip tekrar deneyin."),
        );
    }

    if !resp.status().is_success() {
        return Err(tx!("Shazam API error (HTTP {}).", "Shazam API hatası (HTTP {}).", resp.status()));
    }

    let json: Value = resp
        .json()
        .await
        .map_err(|e| tx!("Couldn't read Shazam's answer: {e}", "Shazam yanıtı okunamadı: {e}"))?;

    let retry_ms = json.get("retryms").and_then(|v| v.as_u64());
    let now_str = Utc::now().to_rfc3339();

    let Some(track) = json.get("track").filter(|v| v.is_object()) else {
        return Ok(RecognizedTrack {
            matched: false,
            title: String::new(),
            artist: String::new(),
            album: None,
            release_year: None,
            genre: None,
            label: None,
            cover_art: None,
            shazam_url: None,
            youtube_query: String::new(),
            lyrics_snippet: Vec::new(),
            retry_ms,
            recognized_at: now_str,
        });
    };

    let title = track
        .get("title")
        .and_then(|v| v.as_str())
        .unwrap_or(pick("Unknown Track", "Bilinmeyen Parça"))
        .to_string();
    let artist = track
        .get("subtitle")
        .and_then(|v| v.as_str())
        .unwrap_or(pick("Unknown Artist", "Bilinmeyen Sanatçı"))
        .to_string();
    let genre = track
        .pointer("/genres/primary")
        .and_then(|v| v.as_str())
        .map(|s| s.to_string());
    let cover_art = track
        .pointer("/images/coverarthq")
        .or_else(|| track.pointer("/images/coverart"))
        .and_then(|v| v.as_str())
        .map(|s| s.to_string());
    let shazam_url = track
        .get("url")
        .and_then(|v| v.as_str())
        .map(|s| s.to_string());

    let mut album = None;
    let mut release_year = None;
    let mut label = None;
    let mut lyrics_snippet = Vec::new();

    if let Some(sections) = track.get("sections").and_then(|v| v.as_array()) {
        for sec in sections {
            let sec_type = sec.get("type").and_then(|v| v.as_str()).unwrap_or("");
            if sec_type == "SONG" {
                if let Some(meta) = sec.get("metadata").and_then(|v| v.as_array()) {
                    for m in meta {
                        let m_title = m.get("title").and_then(|v| v.as_str()).unwrap_or("");
                        let m_text = m.get("text").and_then(|v| v.as_str()).unwrap_or("");
                        if m_title.eq_ignore_ascii_case("Album") && !m_text.is_empty() {
                            album = Some(m_text.to_string());
                        } else if m_title.eq_ignore_ascii_case("Released") && !m_text.is_empty() {
                            release_year = Some(m_text.to_string());
                        } else if m_title.eq_ignore_ascii_case("Label") && !m_text.is_empty() {
                            label = Some(m_text.to_string());
                        }
                    }
                }
            } else if sec_type == "LYRICS" {
                if let Some(lines) = sec.get("text").and_then(|v| v.as_array()) {
                    for l in lines {
                        if let Some(s) = l.as_str() {
                            lyrics_snippet.push(s.to_string());
                        }
                    }
                }
            }
        }
    }

    let youtube_query = if artist.is_empty() {
        title.clone()
    } else {
        format!("{artist} - {title}")
    };

    Ok(RecognizedTrack {
        matched: true,
        title,
        artist,
        album,
        release_year,
        genre,
        label,
        cover_art,
        shazam_url,
        youtube_query,
        lyrics_snippet,
        retry_ms: None,
        recognized_at: now_str,
    })
}

pub async fn recognize_pcm_base64(
    pcm_base64: &str,
    sample_rate: Option<u32>,
    session_id: Option<&str>,
) -> Result<RecognizedTrack, String> {
    let bytes = general_purpose::STANDARD
        .decode(pcm_base64.trim())
        .map_err(|e| tx!("Couldn't read the audio data: {e}", "Ses verisi çözümlenemedi: {e}"))?;

    let input_rate = sample_rate.unwrap_or(SAMPLE_RATE_HZ).clamp(8000, 192_000);
    let sample_count = bytes.len() / 2;
    if sample_count < (input_rate as usize * 2) {
        return Err(tx!("At least 2 seconds of sound are needed.", "En az 2 saniyelik ses kaydı gerekli."));
    }

    let raw_samples = bytes
        .chunks_exact(2)
        .map(|c| i16::from_le_bytes([c[0], c[1]]))
        .collect();
    recognize_samples(raw_samples, input_rate, session_id).await
}

/// Asks Shazam about the last 12 seconds of the recording.
async fn recognize_samples(
    mut samples: Vec<i16>,
    input_rate: u32,
    session_id: Option<&str>,
) -> Result<RecognizedTrack, String> {
    let max_samples = input_rate as usize * SEGMENT_SECONDS;
    samples.drain(..samples.len().saturating_sub(max_samples));

    let fp = tokio::task::spawn_blocking(move || -> Result<Fingerprint, String> {
        let pcm_16k = preprocess_pcm_to_16k(&samples, input_rate)?;
        Ok(fingerprint_samples(&pcm_16k))
    })
    .await
    .map_err(|e| tx!("Couldn't make the sound fingerprint: {e}", "Parmak izi hesaplanamadı: {e}"))??;

    query_shazam(&fp, session_id).await
}

fn is_silent(samples: &[i16]) -> bool {
    samples.iter().all(|s| s.unsigned_abs() < 30)
}

/// Writes the sound going to the default speaker into `sink` as mono (WASAPI loopback).
fn open_loopback(sink: Arc<Mutex<Vec<i16>>>) -> Result<(cpal::Stream, u32), String> {
    let fail = |e: cpal::Error| tx!("Couldn't listen to the PC's sound: {e}", "Bilgisayar sesi dinlenemedi: {e}");
    let device = cpal::default_host()
        .default_output_device()
        .ok_or_else(|| tx!("No audio output device was found.", "Ses çıkış aygıtı bulunamadı."))?;
    let config = device.default_output_config().map_err(fail)?.config();
    let (channels, rate) = (config.channels as usize, config.sample_rate);
    // Opening the output device as an input turns on loopback recording in cpal.
    let stream = device
        .build_input_stream(
            config,
            move |data: &[f32], _: &cpal::InputCallbackInfo| {
                let mono = data.chunks_exact(channels).map(|frame| {
                    let avg = frame.iter().sum::<f32>() / channels as f32;
                    (avg.clamp(-1.0, 1.0) * 32767.0) as i16
                });
                if let Ok(mut buf) = sink.lock() {
                    buf.extend(mono);
                }
            },
            |_| {},
            None,
        )
        .map_err(fail)?;
    stream.play().map_err(fail)?;
    Ok((stream, rate))
}

/// Finds the track playing on the computer: asks at second 6, and if that fails, at second 12.
pub async fn recognize_system_audio() -> Result<RecognizedTrack, String> {
    let captured = Arc::new(Mutex::new(Vec::new()));
    let sink = captured.clone();
    let (ready_tx, ready_rx) = tokio::sync::oneshot::channel();
    // When `_stop_tx` is dropped, the recording thread wakes up and closes the stream.
    let (_stop_tx, stop_rx) = std::sync::mpsc::channel::<()>();
    std::thread::spawn(move || match open_loopback(sink) {
        Ok((stream, rate)) => {
            let _ = ready_tx.send(Ok(rate));
            let _ = stop_rx.recv();
            drop(stream);
        }
        Err(e) => {
            let _ = ready_tx.send(Err(e));
        }
    });
    let rate = ready_rx.await.map_err(|e| e.to_string())??;
    let session = Uuid::new_v4().to_string();

    let mut result = Err(
        tx!("No sound was heard on the default output. Start the music; if it plays on another output device, make that one the default in Windows.", "Varsayılan ses çıkışında ses algılanmadı. Müziği başlat; başka bir çıkış aygıtında çalıyorsa onu Windows'ta varsayılan yap."),
    );
    for _ in 0..2 {
        tokio::time::sleep(Duration::from_secs(6)).await;
        let samples = captured.lock().map_err(|e| e.to_string())?.clone();
        // Windows sends no data to loopback while nothing is playing.
        if samples.len() < rate as usize * 2 || is_silent(&samples) {
            continue;
        }
        result = recognize_samples(samples, rate, Some(&session)).await;
        if result.as_ref().is_ok_and(|r| r.matched) {
            break;
        }
    }
    result
}

pub async fn recognize_file(app: &AppHandle, file_path: &str) -> Result<RecognizedTrack, String> {
    let ffmpeg = locate_ffmpeg(app)
        .ok_or_else(|| tx!("FFmpeg is needed to recognize a song from a file. To install it, run this in a terminal: winget install Gyan.FFmpeg", "Dosyadan şarkı tanımak için FFmpeg gerekli (Ayarlar > Motor)."))?;
    recognize_file_with(&ffmpeg, file_path).await
}

/// `input` can be a local file or an address ffmpeg can open.
async fn decode_segment(
    ffmpeg: &std::path::Path,
    input: &str,
    start_sec: u32,
    duration_sec: u32,
) -> Result<Vec<i16>, String> {
    let mut cmd = Command::new(ffmpeg);
    configure_command(&mut cmd);
    cmd.args(["-hide_banner", "-loglevel", "error", "-ss"])
        .arg(start_sec.to_string())
        .args(["-i", input, "-t"])
        .arg(duration_sec.to_string())
        .args(["-vn", "-ac", "1", "-ar", "16000", "-f", "s16le", "pipe:1"])
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped());

    let out = cmd
        .output()
        .await
        .map_err(|e| tx!("Couldn't run FFmpeg: {e}", "FFmpeg çalıştırılamadı: {e}"))?;
    if !out.status.success() {
        let err = String::from_utf8_lossy(&out.stderr).trim().to_string();
        return Err(if err.is_empty() {
            tx!("The media file couldn't be turned into audio.", "Medya dosyası ses akışına dönüştürülemedi.")
        } else {
            tx!("FFmpeg error: {err}", "FFmpeg hatası: {err}")
        });
    }
    Ok(out
        .stdout
        .chunks_exact(2)
        .map(|c| i16::from_le_bytes([c[0], c[1]]))
        .collect())
}

pub async fn recognize_file_with(
    ffmpeg: &std::path::Path,
    input: &str,
) -> Result<RecognizedTrack, String> {
    let seg_len = SAMPLE_RATE_HZ as usize * SEGMENT_SECONDS;
    let mut result = Err(tx!("No audible sound was found in the file.", "Dosyada duyulabilir ses bulunamadı."));
    // In videos the music may start after some talking; if the start doesn't match, later parts are checked too.
    for (start, duration) in [(0, 45), (90, 12), (180, 12)] {
        let samples = match decode_segment(ffmpeg, input, start, duration).await {
            Ok(s) => s,
            Err(e) if start == 0 => return Err(e),
            Err(_) => break,
        };
        if samples.len() < SAMPLE_RATE_HZ as usize * 2 {
            if start == 0 {
                return Err(tx!("The file has no sound long enough to recognize.", "Dosyada tanınabilecek kadar uzun ses bulunamadı."));
            }
            break;
        }
        // First the middle of the part, then its start.
        let mid = samples.len().saturating_sub(seg_len) / 2;
        let mut offsets = vec![mid, 0];
        offsets.dedup();
        for offset in offsets {
            let slice = &samples[offset..samples.len().min(offset + seg_len)];
            if is_silent(slice) {
                continue;
            }
            let found = recognize_samples(slice.to_vec(), SAMPLE_RATE_HZ, None).await?;
            if found.matched {
                return Ok(found);
            }
            result = Ok(found);
        }
    }
    result
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn binary_signature_header_and_crc32_match_spec() {
        let fp = Fingerprint {
            sample_rate_hz: 16000,
            sample_count: 128_000,
            peaks_by_band: HashMap::new(),
        };
        let encoded = fp.encode();
        assert_eq!(u32::from_le_bytes(encoded[0..4].try_into().unwrap()), HEADER_MAGIC);
        assert_eq!(u32::from_le_bytes(encoded[12..16].try_into().unwrap()), HEADER_SECOND_MAGIC);
        assert_eq!(u32::from_le_bytes(encoded[28..32].try_into().unwrap()), 3 << 27);
        assert_eq!(
            u32::from_le_bytes(encoded[40..44].try_into().unwrap()),
            128_000 + 3840
        );
        let expected_crc = crc32fast::hash(&encoded[8..]);
        assert_eq!(u32::from_le_bytes(encoded[4..8].try_into().unwrap()), expected_crc);
        assert!(fp.to_data_uri().starts_with(DATA_URI_PREFIX));
    }

    /// While music plays on the computer: cargo test live_system_audio -- --ignored --nocapture
    #[tokio::test]
    #[ignore]
    async fn live_system_audio() {
        println!("{:?}", recognize_system_audio().await);
    }

    #[test]
    fn synthetic_multitone_produces_peaks_across_all_bands() {
        let total = 4 * SAMPLE_RATE_HZ as usize;
        let samples: Vec<i16> = (0..total)
            .map(|i| {
                let t = i as f64 / f64::from(SAMPLE_RATE_HZ);
                // Pulse-modulated tones so time-frequency peaks stand out from neighbors
                let env = (0.5 + 0.5 * (2.0 * PI * 2.5 * t).sin()).powi(2);
                let s = env
                    * (0.25 * (2.0 * PI * (350.0 + 30.0 * t) * t).sin()
                        + 0.25 * (2.0 * PI * 1000.0 * t).sin()
                        + 0.25 * (2.0 * PI * 2200.0 * t).sin()
                        + 0.25 * (2.0 * PI * 4200.0 * t).sin());
                (s * 24000.0) as i16
            })
            .collect();

        let fp = fingerprint_samples(&samples);
        assert_eq!(fp.sample_count, total as u32);
        assert!(fp.peaks_by_band.contains_key(&FrequencyBand::Hz250To520));
        assert!(fp.peaks_by_band.contains_key(&FrequencyBand::Hz520To1450));
        assert!(fp.peaks_by_band.contains_key(&FrequencyBand::Hz1450To3500));
        assert!(fp.peaks_by_band.contains_key(&FrequencyBand::Hz3500To5500));
    }

    #[test]
    fn resampler_preserves_inband_and_attenuates_aliasing() {
        let in_rate = 48_000_u32;
        let total = 2 * in_rate as usize;
        let samples: Vec<i16> = (0..total)
            .map(|i| {
                let t = i as f64 / f64::from(in_rate);
                // 1000 Hz in-band signal + 18000 Hz above 16k Nyquist (8000 Hz)
                let s = 0.4 * (2.0 * PI * 1000.0 * t).sin()
                    + 0.4 * (2.0 * PI * 18000.0 * t).sin();
                (s * 20000.0) as i16
            })
            .collect();

        let out = preprocess_pcm_to_16k(&samples, in_rate).unwrap();
        assert_eq!(out.len(), 2 * SAMPLE_RATE_HZ as usize);

        // Measure 1 kHz vs 2 kHz (18 kHz aliased to 2 kHz if unfiltered)
        let mut c1k = 0.0_f64;
        let mut s1k = 0.0_f64;
        let mut c2k = 0.0_f64;
        let mut s2k = 0.0_f64;
        for (i, &v) in out.iter().enumerate() {
            let t = i as f64 / f64::from(SAMPLE_RATE_HZ);
            let f = f64::from(v) / 32768.0;
            c1k += f * (2.0 * PI * 1000.0 * t).cos();
            s1k += f * (2.0 * PI * 1000.0 * t).sin();
            c2k += f * (2.0 * PI * 2000.0 * t).cos();
            s2k += f * (2.0 * PI * 2000.0 * t).sin();
        }
        let mag_1k = (c1k * c1k + s1k * s1k).sqrt();
        let mag_2k = (c2k * c2k + s2k * s2k).sqrt();
        assert!(mag_1k > mag_2k * 8.0, "mag_1k={mag_1k}, mag_2k={mag_2k}");
    }

    #[test]
    fn quiet_signal_is_normalized_for_shazam() {
        let total = SAMPLE_RATE_HZ as usize;
        // ~ -36 dBFS quiet signal
        let quiet: Vec<i16> = (0..total)
            .map(|i| {
                let t = i as f64 / f64::from(SAMPLE_RATE_HZ);
                (0.015 * (2.0 * PI * 1000.0 * t).sin() * 32767.0) as i16
            })
            .collect();
        let norm = preprocess_pcm_to_16k(&quiet, SAMPLE_RATE_HZ).unwrap();
        let max_amp = norm.iter().map(|s| s.abs()).max().unwrap_or(0);
        assert!(max_amp > 5000, "expected boosted quiet signal, got peak {max_amp}");

        let silence = vec![0_i16; total];
        assert!(preprocess_pcm_to_16k(&silence, SAMPLE_RATE_HZ).is_err());
    }
}
