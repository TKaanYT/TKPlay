//! Sound Studio: noise removal (DeepFilterNet), voice changing, equalizer and level.
use crate::i18n::pick;
use crate::engine::{configure_command, locate_ffmpeg};
use df::tract::{DfParams, DfTract, RuntimeParams};
use ndarray::{Array2, ArrayView2};
use rustfft::{num_complex::Complex32, FftPlanner};
use serde::{Deserialize, Serialize};
use std::fs::File;
use std::io::{BufReader, BufWriter, Read, Write};
use std::path::{Path, PathBuf};
use std::process::Stdio;
use tauri::{AppHandle, Emitter, Manager};
use tokio::process::Command;

const RATE: usize = 48_000;
const BANDS: [f32; 7] = [125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0];
/// Average speech spectrum in octave bands (Byrne et al. 1994, dB). The automatic equalizer aims for it.
const SPEECH_SPECTRUM: [f32; 7] = [61.3, 64.6, 66.4, 59.6, 54.7, 50.5, 48.6];
const TARGET_LUFS: f32 = -16.0;

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct StudioAnalysis {
    pub duration: f32,
    /// Difference between speech and noise (dB); a low value means a noisy recording.
    pub snr_db: f32,
    pub speech_db: f32,
    pub pitch_hz: Option<f32>,
    pub auto_eq: [f32; 7],
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct StudioParams {
    /// 0–100
    pub denoise: f32,
    /// Semitones
    pub pitch: f32,
    /// Throat/mouth shape (formant), semitones
    pub formant: f32,
    pub eq: [f32; 7],
    pub level: bool,
}

struct Session {
    source: PathBuf,
    speech_db: f32,
}

static SESSION: tokio::sync::Mutex<Option<Session>> = tokio::sync::Mutex::const_new(None);

pub fn work_dir(app: &AppHandle) -> PathBuf {
    app.path()
        .app_local_data_dir()
        .unwrap_or_else(|_| std::env::temp_dir())
        .join("studio")
}

fn ffmpeg(app: &AppHandle) -> Result<PathBuf, String> {
    locate_ffmpeg(app).ok_or_else(|| tx!("The Sound Studio needs FFmpeg. To install it, run this in a terminal: winget install Gyan.FFmpeg", "Ses Stüdyosu için FFmpeg gerekli (Ayarlar > Motor)."))
}

async fn run_ffmpeg(ffmpeg: &Path, args: &[String]) -> Result<String, String> {
    let mut cmd = Command::new(ffmpeg);
    configure_command(&mut cmd);
    let out = cmd
        .args(["-hide_banner", "-nostats", "-y"])
        .args(args)
        .stdin(Stdio::null())
        .output()
        .await
        .map_err(|e| tx!("Couldn't run FFmpeg: {e}", "FFmpeg çalıştırılamadı: {e}"))?;
    let log = String::from_utf8_lossy(&out.stderr).to_string();
    if !out.status.success() {
        return Err(tx!("FFmpeg error: {}", "FFmpeg hatası: {}", log.lines().last().unwrap_or("").trim()));
    }
    Ok(log)
}

fn args(list: &[&str]) -> Vec<String> {
    list.iter().map(|s| s.to_string()).collect()
}

fn rms_db(energy: f64, count: usize) -> f32 {
    (10.0 * (energy / count.max(1) as f64 + 1e-12).log10()) as f32
}

fn read_hop(reader: &mut impl Read, samples: &mut [f32]) -> std::io::Result<()> {
    let mut bytes = vec![0u8; samples.len() * 4];
    reader.read_exact(&mut bytes)?;
    for (s, b) in samples.iter_mut().zip(bytes.chunks_exact(4)) {
        let v = f32::from_le_bytes([b[0], b[1], b[2], b[3]]);
        *s = if v.is_finite() { v } else { 0.0 };
    }
    Ok(())
}

/// Cleans a mono recording; in the output the left channel is the original and the right one is clean. This way
/// the amount of cleaning can be changed later without running the model again.
fn denoise(dir: &Path, progress: impl Fn(f32)) -> Result<StudioAnalysis, String> {
    let err = |e: &dyn std::fmt::Display| tx!("Couldn't clean the sound: {e}", "Ses temizlenemedi: {e}");
    let open = |name: &str| File::open(dir.join(name)).map(BufReader::new);
    let create = |name: &str| File::create(dir.join(name)).map(BufWriter::new);

    // The library skips steps in frames it thinks are clean, which lowers speech by ~5 dB; these thresholds turn that off.
    let runtime = RuntimeParams::default_with_ch(1).with_thresholds(-100.0, 100.0, 100.0);
    let mut model = DfTract::new(DfParams::default(), &runtime).map_err(|e| err(&e))?;
    let hop = model.hop_size;
    let delay_hops = (model.fft_size - hop) / hop + model.lookahead;

    // The incomplete frame at the end (<10 ms) is dropped.
    let bytes = std::fs::metadata(dir.join("input.f32")).map_err(|e| err(&e))?.len();
    let hops = bytes as usize / 4 / hop;
    let total = hops * hop;
    if total < RATE / 2 {
        return Err(tx!("The file has no sound long enough to process.", "Dosyada işlenecek kadar uzun ses bulunamadı."));
    }

    // Pass 1: clean, and collect the level (dB) and speech probability of every frame.
    let mut reader = open("input.f32").map_err(|e| err(&e))?;
    let mut writer = create("clean.f32").map_err(|e| err(&e))?;
    let mut noisy = vec![0f32; hop];
    let mut clean = Array2::<f32>::zeros((1, hop));
    let mut frames: Vec<(f32, f32)> = Vec::with_capacity(hops);
    for i in 0..hops + delay_hops {
        if i < hops {
            read_hop(&mut reader, &mut noisy).map_err(|e| err(&e))?;
        } else {
            noisy.fill(0.0);
        }
        let view = ArrayView2::from_shape((1, hop), &noisy).map_err(|e| err(&e))?;
        let lsnr = model.process(view, clean.view_mut()).map_err(|e| err(&e))?;
        if i >= delay_hops {
            let energy = clean.iter().map(|&c| f64::from(c).powi(2)).sum();
            frames.push((rms_db(energy, hop), lsnr));
            for c in &clean {
                writer.write_all(&c.to_le_bytes()).map_err(|e| err(&e))?;
            }
        }
        if i % 50 == 0 {
            progress(i as f32 / hops as f32 * 100.0);
        }
    }
    writer.flush().map_err(|e| err(&e))?;

    let mut levels: Vec<f32> = frames.iter().map(|f| f.0).collect();
    levels.sort_by(f32::total_cmp);
    let loud = levels[hops * 95 / 100];
    if loud < -60.0 {
        return Err(tx!("No speech was found in the recording.", "Kayıtta konuşma sesi bulunamadı."));
    }

    // Pass 2: lower the background left where there is no speech, mix with the original, analyze.
    let mut original = open("input.f32").map_err(|e| err(&e))?;
    let mut cleaned = open("clean.f32").map_err(|e| err(&e))?;
    let mut writer = create("voice.f32").map_err(|e| err(&e))?;
    let mut voice: Vec<f32> = Vec::new();
    let (mut voice_energy, mut voice_count, mut noise_energy) = (0f64, 0usize, 0f64);
    let mut gate = 1.0f32;
    let mut wet = vec![0f32; hop];
    for i in 0..hops {
        read_hop(&mut original, &mut noisy).map_err(|e| err(&e))?;
        read_hop(&mut cleaned, &mut wet).map_err(|e| err(&e))?;
        // Looks 20 ms ahead so the start of a word isn't cut.
        let open = frames[i..(i + 3).min(hops)]
            .iter()
            .any(|&(level, lsnr)| level > loud - 30.0 || lsnr > -5.0);
        let target = if open { 1.0 } else { 0.1 };
        let is_voice = frames[i].0 > loud - 25.0;
        for (&o, &c) in noisy.iter().zip(&wet) {
            gate += (target - gate) * if open { 0.01 } else { 0.0002 };
            noise_energy += f64::from(o - c).powi(2);
            if is_voice {
                voice_energy += f64::from(c).powi(2);
                voice_count += 1;
                // 3 minutes of speech are enough for the analysis.
                if voice.len() < RATE * 180 {
                    voice.push(c);
                }
            }
            writer.write_all(&o.to_le_bytes()).map_err(|e| err(&e))?;
            writer.write_all(&(c * gate).to_le_bytes()).map_err(|e| err(&e))?;
        }
    }
    writer.flush().map_err(|e| err(&e))?;

    let speech_db = rms_db(voice_energy, voice_count);
    let snr_db = speech_db - rms_db(noise_energy, total);
    // In a recording that is only noise, the leftovers shouldn't be taken for speech and raised.
    if snr_db < -10.0 {
        return Err(tx!("No speech was found in the recording.", "Kayıtta konuşma sesi bulunamadı."));
    }
    Ok(StudioAnalysis {
        duration: total as f32 / RATE as f32,
        snr_db,
        speech_db,
        pitch_hz: detect_pitch(&voice),
        auto_eq: auto_eq(&voice),
    })
}

/// The speaker's base frequency (autocorrelation, median of the frames).
fn detect_pitch(voice: &[f32]) -> Option<f32> {
    let low: Vec<f32> = voice.chunks_exact(6).map(|c| c.iter().sum::<f32>() / 6.0).collect();
    const R: usize = RATE / 6;
    let (min_lag, max_lag, win) = (R / 400, R / 65, R / 25);
    let mut found: Vec<f32> = low
        .windows(win + max_lag)
        .step_by(win)
        .filter_map(|w| {
            let corr: Vec<f32> = (min_lag..=max_lag)
                .map(|lag| {
                    let (mut xy, mut xx, mut yy) = (0f32, 1e-9f32, 1e-9f32);
                    for (a, b) in w[..win].iter().zip(&w[lag..]) {
                        xy += a * b;
                        xx += a * a;
                        yy += b * b;
                    }
                    xy / (xx * yy).sqrt()
                })
                .collect();
            let best = corr.iter().copied().fold(0.0, f32::max);
            if best < 0.7 {
                return None;
            }
            // The first peak close to the best one is chosen, to avoid sliding to a multiple.
            let i = (1..corr.len() - 1)
                .find(|&i| corr[i] > best * 0.9 && corr[i] >= corr[i - 1] && corr[i] >= corr[i + 1])?;
            Some(R as f32 / (i + min_lag) as f32)
        })
        .collect();
    if found.len() < 5 {
        return None;
    }
    found.sort_by(f32::total_cmp);
    Some(found[found.len() / 2])
}

/// Band gains that bring the voice halfway to the average speech spectrum.
fn auto_eq(voice: &[f32]) -> [f32; 7] {
    const N: usize = 4096;
    let fft = FftPlanner::<f32>::new().plan_fft_forward(N);
    let mut power = [0f64; 7];
    let mut buf = vec![Complex32::default(); N];
    for frame in voice.chunks_exact(N) {
        for (i, (b, &v)) in buf.iter_mut().zip(frame).enumerate() {
            let hann = 0.5 - 0.5 * (std::f32::consts::TAU * i as f32 / N as f32).cos();
            *b = Complex32::new(v * hann, 0.0);
        }
        fft.process(&mut buf);
        for (p, center) in power.iter_mut().zip(BANDS) {
            let bin = |f: f32| (f * N as f32 / RATE as f32).round() as usize;
            let (lo, hi) = (bin(center / 1.414), bin(center * 1.414));
            *p += buf[lo..hi].iter().map(|c| f64::from(c.norm_sqr())).sum::<f64>();
        }
    }
    let diff: [f32; 7] =
        std::array::from_fn(|i| SPEECH_SPECTRUM[i] - 10.0 * (power[i] as f32 + 1e-12).log10());
    let mut sorted = diff;
    sorted.sort_by(f32::total_cmp);
    let mid = sorted[3];
    std::array::from_fn(|i| {
        let d = diff[i] - mid;
        // If a band isn't in the recording at all (like a phone call), raising it only adds hiss.
        if d > 25.0 {
            0.0
        } else {
            ((d / 2.0).clamp(-6.0, 6.0) * 2.0).round() / 2.0
        }
    })
}

fn filter_chain(p: &StudioParams, speech_db: f32) -> String {
    let wet = p.denoise.clamp(0.0, 100.0) / 100.0;
    let mut f = vec![format!("pan=mono|c0={:.3}*c0+{:.3}*c1", 1.0 - wet, wet)];
    if wet > 0.0 {
        f.push("highpass=f=70".into());
    }
    // The first step shifts pitch and formant together, the second one only the pitch.
    let formant = p.formant.clamp(-12.0, 12.0);
    let rest = p.pitch.clamp(-12.0, 12.0) - formant;
    for (semitones, mode) in [(formant, "shifted"), (rest, "preserved")] {
        if semitones.abs() > 0.01 {
            let ratio = 2f32.powf(semitones / 12.0);
            f.push(format!("rubberband=pitch={ratio:.5}:formant={mode}"));
        }
    }
    for (gain, freq) in p.eq.iter().zip(BANDS) {
        if gain.abs() > 0.01 {
            f.push(format!("equalizer=f={freq}:t=o:w=1:g={:.1}", gain.clamp(-12.0, 12.0)));
        }
    }
    if p.level {
        let pre = (-20.0 - speech_db).clamp(-30.0, 40.0);
        f.push(format!("volume={pre:.2}dB"));
        f.push("acompressor=threshold=0.1:ratio=3:attack=10:release=150".into());
    }
    f.push("ebur128=framelog=quiet".into());
    f.join(",")
}

fn parse_loudness(log: &str) -> Option<f32> {
    let at = log.rfind("Integrated loudness:")?;
    let value = log[at..].split("I:").nth(1)?.split_whitespace().next()?;
    value.parse().ok()
}

fn codec_args(out: &Path) -> Vec<String> {
    let ext = out.extension().and_then(|e| e.to_str()).unwrap_or("").to_ascii_lowercase();
    match ext.as_str() {
        "mp3" => args(&["-c:a", "libmp3lame", "-b:a", "320k"]),
        "m4a" => args(&["-c:a", "aac", "-b:a", "256k"]),
        "flac" => args(&["-c:a", "flac"]),
        _ => args(&["-c:a", "pcm_s24le"]),
    }
}

async fn render(
    ffmpeg: &Path,
    dir: &Path,
    speech_db: f32,
    params: Option<&StudioParams>,
    range: Option<(f32, f32)>,
    out: &Path,
) -> Result<(), String> {
    let raw = dir.join("voice.f32").to_string_lossy().to_string();
    let mid = dir.join("mix.f32").to_string_lossy().to_string();
    let mut input = Vec::new();
    if let Some((start, len)) = range {
        input.extend(args(&["-ss", &start.max(0.0).to_string(), "-t", &len.to_string()]));
    }
    input.extend(args(&["-f", "f32le", "-ar", "48000", "-ac", "2", "-i", &raw, "-af"]));

    let Some(params) = params else {
        input.extend(args(&["pan=mono|c0=c0"]));
        input.extend(codec_args(out));
        input.push(out.to_string_lossy().to_string());
        return run_ffmpeg(ffmpeg, &input).await.map(|_| ());
    };

    input.push(filter_chain(params, speech_db));
    input.extend(args(&["-ar", "48000", "-ac", "1", "-f", "f32le", &mid]));
    let log = run_ffmpeg(ffmpeg, &input).await?;
    let gain = match parse_loudness(&log) {
        Some(lufs) if params.level && lufs > -69.0 => (TARGET_LUFS - lufs).clamp(-30.0, 30.0),
        _ => 0.0,
    };
    let finish = format!("volume={gain:.2}dB,alimiter=limit=0.84:level=false:attack=2:release=60:latency=true");
    let mut last = args(&["-f", "f32le", "-ar", "48000", "-ac", "1", "-i", &mid, "-af", &finish]);
    last.extend(codec_args(out));
    last.extend(args(&["-ar", "48000"]));
    last.push(out.to_string_lossy().to_string());
    let result = run_ffmpeg(ffmpeg, &last).await.map(|_| ());
    let _ = tokio::fs::remove_file(&mid).await;
    result
}

async fn open_with(
    ffmpeg: &Path,
    dir: &Path,
    file_path: &str,
    progress: impl Fn(f32) + Send + 'static,
) -> Result<StudioAnalysis, String> {
    let _ = tokio::fs::remove_dir_all(dir).await;
    tokio::fs::create_dir_all(dir)
        .await
        .map_err(|e| tx!("Couldn't create a temporary folder: {e}", "Geçici klasör oluşturulamadı: {e}"))?;
    let input = dir.join("input.f32");
    // shortcut: the sound is mixed down to one channel; use two if recordings with a separate speaker per channel are needed.
    let mut decode = args(&["-i", file_path, "-vn", "-ac", "1", "-ar", "48000", "-f", "f32le"]);
    decode.push(input.to_string_lossy().to_string());
    run_ffmpeg(ffmpeg, &decode).await?;
    let dir = dir.to_path_buf();
    tokio::task::spawn_blocking(move || {
        let result = denoise(&dir, progress);
        for name in ["input.f32", "clean.f32"] {
            let _ = std::fs::remove_file(dir.join(name));
        }
        result
    })
    .await
    .map_err(|e| e.to_string())?
}

pub async fn open(app: &AppHandle, file_path: &str) -> Result<StudioAnalysis, String> {
    let ffmpeg = ffmpeg(app)?;
    let mut session = SESSION.lock().await;
    *session = None;
    let emitter = app.clone();
    let analysis = open_with(&ffmpeg, &work_dir(app), file_path, move |pct| {
        let _ = emitter.emit("studio-progress", pct);
    })
    .await?;
    *session = Some(Session { source: file_path.into(), speech_db: analysis.speech_db });
    Ok(analysis)
}

/// Without `params`, the unprocessed original sound is returned.
pub async fn preview(
    app: &AppHandle,
    params: Option<StudioParams>,
    start: f32,
    length: f32,
) -> Result<String, String> {
    let ffmpeg = ffmpeg(app)?;
    let guard = SESSION.lock().await;
    let session = guard.as_ref().ok_or(pick("Open an audio file first.", "Önce bir ses dosyası aç."))?;
    let dir = work_dir(app);
    let kind = if params.is_some() { "preview-" } else { "original-" };
    if let Ok(entries) = std::fs::read_dir(&dir) {
        for e in entries.flatten().filter(|e| e.file_name().to_string_lossy().starts_with(kind)) {
            let _ = std::fs::remove_file(e.path());
        }
    }
    let out = dir.join(format!("{kind}{}.wav", uuid::Uuid::new_v4()));
    render(&ffmpeg, &dir, session.speech_db, params.as_ref(), Some((start, length)), &out).await?;
    Ok(out.to_string_lossy().to_string())
}

pub async fn export(app: &AppHandle, params: StudioParams, out: &str) -> Result<(), String> {
    let ffmpeg = ffmpeg(app)?;
    let guard = SESSION.lock().await;
    let session = guard.as_ref().ok_or(pick("Open an audio file first.", "Önce bir ses dosyası aç."))?;
    let out = Path::new(out);
    let same = std::fs::canonicalize(out)
        .is_ok_and(|o| std::fs::canonicalize(&session.source).is_ok_and(|s| s == o));
    if same {
        return Err(tx!("The original recording can't be overwritten. Choose another name.", "Özgün kaydın üzerine yazılmaz. Başka bir ad seç."));
    }
    render(&ffmpeg, &work_dir(app), session.speech_db, Some(&params), None, out).await
}

#[cfg(test)]
mod tests {
    use super::*;

    fn params() -> StudioParams {
        StudioParams { denoise: 100.0, pitch: 0.0, formant: 0.0, eq: [0.0; 7], level: false }
    }

    #[test]
    fn neutral_chain_has_no_voice_change_or_eq() {
        let chain = filter_chain(&params(), -25.0);
        assert_eq!(chain, "pan=mono|c0=0.000*c0+1.000*c1,highpass=f=70,ebur128=framelog=quiet");
    }

    #[test]
    fn voice_change_splits_formant_and_pitch() {
        let chain = filter_chain(&StudioParams { pitch: 12.0, formant: 3.0, ..params() }, -25.0);
        assert!(chain.contains("rubberband=pitch=1.18921:formant=shifted"));
        assert!(chain.contains("rubberband=pitch=1.68179:formant=preserved"));
    }

    #[test]
    fn loudness_is_read_from_summary() {
        let log = "Summary:\n\n  Integrated loudness:\n    I:         -23.4 LUFS\n    Threshold: -33.9 LUFS";
        assert_eq!(parse_loudness(log), Some(-23.4));
    }

    #[test]
    fn pitch_of_harmonic_tone_is_found() {
        for hz in [95.0f32, 120.0, 210.0, 300.0] {
            let tone: Vec<f32> = (0..RATE * 2)
                .map(|i| {
                    let t = i as f32 / RATE as f32;
                    (1..8).map(|h| (std::f32::consts::TAU * hz * h as f32 * t).sin() / h as f32).sum()
                })
                .collect();
            let found = detect_pitch(&tone).unwrap();
            assert!((found / hz - 1.0).abs() < 0.04, "{hz} -> {found}");
        }
    }

    /// TKPLAY_FILES="a.wav|b.mp3" TKPLAY_OUT=folder cargo test live_studio -- --ignored --nocapture
    #[tokio::test]
    #[ignore]
    async fn live_studio() {
        let ff = Path::new("ffmpeg");
        let out = PathBuf::from(std::env::var("TKPLAY_OUT").unwrap());
        for file in std::env::var("TKPLAY_FILES").unwrap().split('|') {
            let dir = out.join("work");
            let t = std::time::Instant::now();
            let a = open_with(ff, &dir, file, |_| {}).await;
            println!("{file} {:?} {a:?}", t.elapsed());
            let Ok(a) = a else { continue };
            let stem = Path::new(file).file_stem().unwrap().to_string_lossy().to_string();
            let auto = StudioParams { eq: a.auto_eq, level: true, ..params() };
            let shift = |target: f32| (12.0 * (target / a.pitch_hz.unwrap_or(150.0)).log2()).clamp(-12.0, 12.0);
            for (name, hz) in [("temiz", None), ("kadin", Some(210.0)), ("erkek", Some(115.0))] {
                let pitch = hz.map_or(0.0, shift);
                let p = StudioParams { pitch, formant: pitch * 0.28, ..auto.clone() };
                for ext in ["wav", "mp3"] {
                    let path = out.join(format!("{stem}_{name}.{ext}"));
                    render(ff, &dir, a.speech_db, Some(&p), None, &path).await.unwrap();
                }
            }
            render(ff, &dir, a.speech_db, None, Some((1.0, 5.0)), &out.join("orig.wav")).await.unwrap();
        }
    }
}
