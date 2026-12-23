import React, { useCallback, useEffect, useRef, useState } from "react";
import { open as openDialog } from "@tauri-apps/plugin-dialog";
import {
  Compass,
  Download,
  ExternalLink,
  FileAudio,
  History,
  Loader2,
  Mic,
  MonitorSpeaker,
  Music2,
  Play,
  Radio,
  Settings,
  Sparkles,
  Square,
  Trash2,
} from "lucide-react";
import { api } from "../api";
import type { AppSettings, RecognizedTrack } from "../types";
import { MEDIA_EXTENSIONS } from "../utils";
import { tx } from "../i18n";

interface SongRecognizerViewProps {
  settings: AppSettings;
  onUpdateSettings: (patch: Partial<AppSettings>) => void;
  onOpenMicSettings: () => void;
  onSendToDownloader: (query: string) => void;
  onPlayInPlayer: (query: string) => Promise<void>;
  onSearchInBrowser: (query: string) => void;
  onNotify: (kind: "info" | "success" | "error", title: string, message: string) => void;
}

const HISTORY_KEY = "tkplay.recognized_history.v1";

function loadHistory(): RecognizedTrack[] {
  try {
    const raw = localStorage.getItem(HISTORY_KEY);
    if (!raw) return [];
    const parsed = JSON.parse(raw);
    return Array.isArray(parsed) ? parsed.slice(0, 25) : [];
  } catch {
    return [];
  }
}

function saveHistory(items: RecognizedTrack[]) {
  try {
    localStorage.setItem(HISTORY_KEY, JSON.stringify(items.slice(0, 25)));
  } catch {
    // ignore storage quota errors
  }
}

function float32ToInt16(input: Float32Array): Int16Array {
  const out = new Int16Array(input.length);
  for (let i = 0; i < input.length; i++) {
    const s = Math.max(-1, Math.min(1, input[i]));
    out[i] = s < 0 ? s * 0x8000 : s * 0x7fff;
  }
  return out;
}

function int16ChunksToBase64(chunks: Int16Array[]): string {
  let totalSamples = 0;
  for (const c of chunks) totalSamples += c.length;
  const bytes = new Uint8Array(totalSamples * 2);
  let offset = 0;
  for (const c of chunks) {
    const view = new Uint8Array(c.buffer, c.byteOffset, c.byteLength);
    bytes.set(view, offset);
    offset += view.byteLength;
  }
  let binary = "";
  const sliceSize = 0x8000;
  for (let i = 0; i < bytes.length; i += sliceSize) {
    binary += String.fromCharCode(...bytes.subarray(i, i + sliceSize));
  }
  return btoa(binary);
}

export const SongRecognizerView: React.FC<SongRecognizerViewProps> = ({
  settings,
  onUpdateSettings,
  onOpenMicSettings,
  onSendToDownloader,
  onPlayInPlayer,
  onSearchInBrowser,
  onNotify,
}) => {
  const [source, setSource] = useState<"mic" | "system">("mic");
  const [listening, setListening] = useState(false);
  const [analyzing, setAnalyzing] = useState(false);
  const [elapsedSec, setElapsedSec] = useState(0);
  const [audioLevel, setAudioLevel] = useState(0);
  const [currentDb, setCurrentDb] = useState(-60);
  const [micDevices, setMicDevices] = useState<{ deviceId: string; label: string }[]>([]);
  const [statusText, setStatusText] = useState(
    tx("Listen to the microphone or this PC, or choose a video/audio file.", "Mikrofonu veya bilgisayarı dinleyin ya da bir video/ses dosyası seçin.")
  );
  const [result, setResult] = useState<RecognizedTrack | null>(null);
  const [history, setHistory] = useState<RecognizedTrack[]>(() => loadHistory());
  const [showLyrics, setShowLyrics] = useState(false);

  const streamRef = useRef<MediaStream | null>(null);
  const audioCtxRef = useRef<AudioContext | null>(null);
  const processorRef = useRef<ScriptProcessorNode | null>(null);
  const rafRef = useRef<number | null>(null);
  const timerRef = useRef<number | null>(null);
  const chunksRef = useRef<Int16Array[]>([]);
  const sampleRateRef = useRef<number>(48000);
  const sessionIdRef = useRef<string>("");
  const checkpointsTriedRef = useRef<Set<number>>(new Set());
  const inFlightRef = useRef(false);
  const stoppedRef = useRef(false);
  const runRef = useRef(0);

  const refreshMicDevices = useCallback(async () => {
    if (!navigator.mediaDevices?.enumerateDevices) return;
    try {
      const list = await navigator.mediaDevices.enumerateDevices();
      setMicDevices(
        list
          .filter((d) => d.kind === "audioinput")
          .map((d, idx) => ({
            deviceId: d.deviceId,
            label: d.label || tx(`Microphone ${idx + 1}`, `Mikrofon ${idx + 1}`),
          }))
      );
    } catch {
      // ignore
    }
  }, []);

  useEffect(() => {
    void refreshMicDevices();
  }, [refreshMicDevices]);

  const cleanupAudio = useCallback(() => {
    stoppedRef.current = true;
    runRef.current += 1;
    if (rafRef.current !== null) {
      cancelAnimationFrame(rafRef.current);
      rafRef.current = null;
    }
    if (timerRef.current !== null) {
      window.clearInterval(timerRef.current);
      timerRef.current = null;
    }
    if (processorRef.current) {
      try {
        processorRef.current.disconnect();
      } catch {
        // ignore
      }
      processorRef.current.onaudioprocess = null;
      processorRef.current = null;
    }
    if (audioCtxRef.current) {
      audioCtxRef.current.close().catch(() => {});
      audioCtxRef.current = null;
    }
    if (streamRef.current) {
      streamRef.current.getTracks().forEach((t) => t.stop());
      streamRef.current = null;
    }
    setListening(false);
    setAudioLevel(0);
    setCurrentDb(-60);
  }, []);

  useEffect(() => {
    return () => {
      cleanupAudio();
    };
  }, [cleanupAudio]);

  const recordHit = useCallback((hit: RecognizedTrack) => {
    setResult(hit);
    setShowLyrics(false);
    setHistory((prev) => {
      const deduped = prev.filter(
        (h) =>
          !(
            h.title.toLowerCase() === hit.title.toLowerCase() &&
            h.artist.toLowerCase() === hit.artist.toLowerCase()
          )
      );
      const next = [hit, ...deduped].slice(0, 25);
      saveHistory(next);
      return next;
    });
  }, []);

  const queryCheckpoint = useCallback(
    async (sec: number, isFinal: boolean) => {
      if (inFlightRef.current || stoppedRef.current) return;
      if (chunksRef.current.length === 0) return;

      inFlightRef.current = true;
      setAnalyzing(true);
      setStatusText(tx(`Ciel is reading the sound fingerprint (${sec} s)...`, `Ciel ses parmak izini analiz ediyor (${sec} sn)...`));

      try {
        const base64 = int16ChunksToBase64(chunksRef.current);
        const res = await api.recognizeAudioPcm(
          base64,
          sampleRateRef.current,
          sessionIdRef.current || undefined
        );
        if (stoppedRef.current && !isFinal) return;

        if (res.matched) {
          cleanupAudio();
          recordHit(res);
          setStatusText(tx(`Found: ${res.artist} — ${res.title}`, `Bulundu: ${res.artist} — ${res.title}`));
          onNotify("success", tx("Song Found", "Şarkı Bulundu"), `${res.artist} — ${res.title}`);
        } else if (isFinal) {
          cleanupAudio();
          setStatusText(
            tx("No matching song found. Hold it closer to the music and try again.", "Eşleşen şarkı bulunamadı. Müziğe daha yakın tutup tekrar deneyebilirsiniz.")
          );
          onNotify("info", tx("No Match", "Eşleşme Bulunamadı"), tx("The sound isn't clear or the song isn't in the database.", "Ses net değil veya veritabanında yok."));
        } else {
          setStatusText(tx(`Listening... (${sec} s, collecting more sound)`, `Dinleniyor... (${sec} sn, daha fazla ses toplanıyor)`));
        }
      } catch (err) {
        if (isFinal) {
          cleanupAudio();
          setStatusText(tx(`Recognition error: ${String(err)}`, `Tanıma hatası: ${String(err)}`));
          onNotify("error", tx("Recognition Error", "Tanıma Hatası"), String(err));
        }
      } finally {
        inFlightRef.current = false;
        setAnalyzing(false);
      }
    },
    [cleanupAudio, onNotify, recordHit]
  );

  const startListening = async () => {
    if (listening) {
      cleanupAudio();
      setStatusText(tx("Listening stopped.", "Dinleme durduruldu."));
      return;
    }

    if (!navigator.mediaDevices || !navigator.mediaDevices.getUserMedia) {
      const msg = tx("Microphone access isn't supported here.", "Bu ortamda mikrofon erişimi desteklenmiyor.");
      setStatusText(msg);
      onNotify("error", tx("Microphone Error", "Mikrofon Hatası"), msg);
      return;
    }

    try {
      const baseConstraints: MediaTrackConstraints = {
        echoCancellation: false,
        noiseSuppression: false,
        autoGainControl: false,
      };
      let stream: MediaStream;
      try {
        stream = await navigator.mediaDevices.getUserMedia({
          audio: settings.micDeviceId
            ? { ...baseConstraints, deviceId: { exact: settings.micDeviceId } }
            : baseConstraints,
        });
      } catch {
        stream = await navigator.mediaDevices.getUserMedia({ audio: baseConstraints });
      }
      void refreshMicDevices();

      stoppedRef.current = false;
      chunksRef.current = [];
      checkpointsTriedRef.current = new Set();
      inFlightRef.current = false;
      sessionIdRef.current =
        typeof crypto?.randomUUID === "function" ? crypto.randomUUID() : "";
      streamRef.current = stream;

      const ctx = new AudioContext();
      audioCtxRef.current = ctx;
      await ctx.resume();
      sampleRateRef.current = ctx.sampleRate;

      const source = ctx.createMediaStreamSource(stream);
      const gainNode = ctx.createGain();
      gainNode.gain.value = settings.micGain;

      const analyser = ctx.createAnalyser();
      analyser.fftSize = 1024;
      analyser.smoothingTimeConstant = 0.35;

      // Capture native-rate mono samples; Rust handles anti-aliased 16 kHz resampling
      const processor = ctx.createScriptProcessor(4096, 1, 1);
      processorRef.current = processor;

      const zeroGain = ctx.createGain();
      zeroGain.gain.value = 0;

      source.connect(gainNode);
      gainNode.connect(analyser);
      gainNode.connect(processor);
      processor.connect(zeroGain);
      zeroGain.connect(ctx.destination);

      processor.onaudioprocess = (ev) => {
        if (stoppedRef.current) return;
        const input = ev.inputBuffer.getChannelData(0);
        chunksRef.current.push(float32ToInt16(input));
      };

      const timeBuf = new Float32Array(analyser.fftSize);
      const tickLevel = () => {
        if (stoppedRef.current) return;
        analyser.getFloatTimeDomainData(timeBuf);
        let sumSq = 0;
        for (let i = 0; i < timeBuf.length; i++) {
          const s = timeBuf[i];
          sumSq += s * s;
        }
        const rms = Math.sqrt(sumSq / timeBuf.length);
        const db = rms > 1e-7 ? Math.max(-60, Math.min(0, 20 * Math.log10(rms))) : -60;
        setCurrentDb(db);
        setAudioLevel(Math.max(0, Math.min(1, (db + 60) / 52)));
        rafRef.current = requestAnimationFrame(tickLevel);
      };
      rafRef.current = requestAnimationFrame(tickLevel);

      setListening(true);
      setElapsedSec(0);
      setResult(null);
      setStatusText(tx("Listening... Bring the music close to the microphone.", "Dinleniyor... Müziği mikrofona yaklaştırın."));

      const startedAt = Date.now();
      timerRef.current = window.setInterval(() => {
        if (stoppedRef.current) return;
        const sec = Math.floor((Date.now() - startedAt) / 1000);
        setElapsedSec(sec);

        for (const cp of [6, 12]) {
          if (sec >= cp && !checkpointsTriedRef.current.has(cp)) {
            checkpointsTriedRef.current.add(cp);
            void queryCheckpoint(cp, cp === 12);
            break;
          }
        }
      }, 250);
    } catch (err) {
      cleanupAudio();
      const msg =
        tx("Couldn't open the microphone. Check the Windows microphone permissions and try again.", "Mikrofon açılamadı. Windows mikrofon izinlerini kontrol edip tekrar deneyin.");
      setStatusText(`${msg} (${String(err)})`);
      onNotify("error", tx("Microphone Permission", "Mikrofon İzni"), msg);
    }
  };

  const listenToComputer = async () => {
    if (listening) {
      cleanupAudio();
      setStatusText(tx("Listening stopped.", "Dinleme durduruldu."));
      return;
    }
    const run = ++runRef.current;
    setListening(true);
    setElapsedSec(0);
    setResult(null);
    setStatusText(tx("Listening to the sound playing on this PC...", "Bilgisayarda çalan ses dinleniyor..."));
    const startedAt = Date.now();
    timerRef.current = window.setInterval(
      () => setElapsedSec(Math.min(12, Math.floor((Date.now() - startedAt) / 1000))),
      250
    );
    let res: RecognizedTrack | null = null;
    let error = "";
    try {
      res = await api.recognizeSystemAudio();
    } catch (err) {
      error = String(err);
    }
    // If it was stopped or the tab was left meanwhile, ignore the result.
    if (run !== runRef.current) return;
    cleanupAudio();
    if (res?.matched) {
      recordHit(res);
      setStatusText(tx(`Found: ${res.artist} — ${res.title}`, `Bulundu: ${res.artist} — ${res.title}`));
      onNotify("success", tx("Song Found", "Şarkı Bulundu"), `${res.artist} — ${res.title}`);
    } else {
      setStatusText(error || tx("No matching song found. Try again where the music is clear.", "Eşleşen şarkı bulunamadı. Müziğin net duyulduğu bir yerde tekrar deneyin."));
      onNotify(error ? "error" : "info", tx("No Match", "Eşleşme Bulunamadı"), error || tx("The sound isn't clear or the song isn't in the database.", "Ses net değil veya veritabanında yok."));
    }
  };

  const handleRecognizeFile = async () => {
    if (listening) cleanupAudio();
    try {
      const selected = await openDialog({
        multiple: false,
        title: tx("Choose the video or audio file to find its song", "Şarkısını bulmak istediğiniz video veya ses dosyasını seçin"),
        filters: [
          {
            name: tx("Audio & Video Files", "Ses & Video Dosyaları"),
            extensions: MEDIA_EXTENSIONS,
          },
        ],
      });
      if (!selected || typeof selected !== "string") return;

      setAnalyzing(true);
      setStatusText(tx("Analyzing the file's sound...", "Dosya sesi analiz ediliyor..."));
      const res = await api.recognizeMediaFile(selected);
      if (res.matched) {
        recordHit(res);
        setStatusText(tx(`Found in the file: ${res.artist} — ${res.title}`, `Dosyadan bulundu: ${res.artist} — ${res.title}`));
        onNotify("success", tx("Song Found", "Şarkı Bulundu"), `${res.artist} — ${res.title}`);
      } else {
        setStatusText(tx("The file's sound didn't match anything in Shazam.", "Dosyadaki ses parmak izi Shazam veritabanında eşleşmedi."));
        onNotify("info", tx("Not Found", "Bulunamadı"), tx("The track in the file wasn't recognized.", "Dosyadaki parça tanınamadı."));
      }
    } catch (err) {
      setStatusText(tx(`File analysis error: ${String(err)}`, `Dosya analizi hatası: ${String(err)}`));
      onNotify("error", tx("File Recognition Error", "Dosya Tanıma Hatası"), String(err));
    } finally {
      setAnalyzing(false);
    }
  };

  const clearHistory = () => {
    setHistory([]);
    saveHistory([]);
  };

  return (
    <div className="max-w-4xl mx-auto space-y-6 pb-10">
      {/* Main Ciel Radar Card */}
      <div className="tk-panel rounded-2xl p-6 sm:p-8 flex flex-col items-center text-center space-y-5 relative overflow-hidden">
        <div className="flex items-center gap-2 text-xs font-semibold uppercase tracking-wider text-cyan-300">
          <Radio className="w-4 h-4" />
          <span>{tx("Ciel Acoustic Radar · Shazam Engine", "Ciel Akustik Radar · Shazam Motoru")}</span>
        </div>

        <div className="flex gap-1.5 p-1 rounded-xl bg-black/30 border border-white/10">
          {(
            [
              ["mic", tx("Listen to Microphone", "Mikrofonu Dinle"), Mic],
              ["system", tx("Listen to This PC", "Bilgisayarı Dinle"), MonitorSpeaker],
            ] as const
          ).map(([id, label, Icon]) => (
            <button
              key={id}
              type="button"
              aria-pressed={source === id}
              disabled={listening || analyzing}
              onClick={() => setSource(id)}
              className={`h-9 px-3.5 rounded-lg text-xs font-semibold flex items-center gap-1.5 cursor-pointer disabled:cursor-not-allowed transition-colors ${
                source === id ? "bg-cyan-500/25 text-cyan-200" : "text-slate-400 hover:text-white"
              }`}
            >
              <Icon className="w-4 h-4" />
              <span>{label}</span>
            </button>
          ))}
        </div>

        {/* Interactive Radar Button */}
        <div className="relative flex items-center justify-center py-4">
          {listening && (
            <>
                  <span
                    className="absolute rounded-full border border-cyan-400/40 animate-ping"
                    style={{
                      width: `${150 + audioLevel * 70}px`,
                      height: `${150 + audioLevel * 70}px`,
                    }}
                  />
                  <span
                    className="absolute rounded-full bg-cyan-400/15 transition-all duration-100"
                    style={{
                      width: `${138 + audioLevel * 48}px`,
                      height: `${138 + audioLevel * 48}px`,
                    }}
                  />
            </>
          )}

          <button
            type="button"
            onClick={source === "mic" ? startListening : listenToComputer}
            disabled={analyzing && !listening}
            className={`relative z-10 w-32 h-32 rounded-full flex flex-col items-center justify-center gap-2 border-2 transition-all cursor-pointer shadow-2xl ${
              listening
                ? "bg-rose-500/20 border-rose-400 text-rose-100 shadow-rose-500/30"
                : "bg-cyan-500/20 border-cyan-400/70 text-cyan-100 hover:scale-105 hover:bg-cyan-500/30 shadow-cyan-500/25"
            }`}
          >
            {listening ? (
              <>
                <Square className="w-8 h-8 fill-current" />
                <span className="text-xs font-bold">{elapsedSec}{tx(" / 12 s", " / 12 sn")}</span>
              </>
            ) : analyzing ? (
              <>
                <Loader2 className="w-8 h-8 animate-spin" />
                <span className="text-xs font-bold">{tx("Analyzing...", "Analiz...")}</span>
              </>
            ) : (
              <>
                {source === "mic" ? (
                  <Mic className="w-9 h-9" />
                ) : (
                  <MonitorSpeaker className="w-9 h-9" />
                )}
                <span className="text-xs font-bold">{tx("Listen", "Dinle")}</span>
              </>
            )}
          </button>
        </div>

        <p className="text-sm text-slate-300 max-w-md">{statusText}</p>

        {/* Compact Live Discord-style dB Meter while listening */}
        {listening && source === "mic" && (
          <div className="w-full max-w-sm space-y-1.5 pt-1">
            <div className="flex items-center justify-between text-[11px] font-mono">
              <span
                className={
                  currentDb >= settings.micThresholdDb ? "text-emerald-300" : "text-amber-300"
                }
              >
                {currentDb >= settings.micThresholdDb
                  ? tx("Getting sound", "Ses alınıyor")
                  : tx("Quiet: move it closer to the microphone", "Ses düşük — mikrofona yaklaştırın")}
              </span>
              <span className="text-slate-300">{currentDb.toFixed(1)} dB</span>
            </div>
            <div className="relative h-2.5 rounded-full bg-white/[0.07] overflow-hidden">
              <div
                className={`h-full transition-all duration-75 ${
                  currentDb > -2
                    ? "bg-rose-500"
                    : currentDb >= settings.micThresholdDb
                      ? "bg-emerald-400"
                      : "bg-amber-400"
                }`}
                style={{ width: `${Math.max(2, ((currentDb + 60) / 60) * 100)}%` }}
              />
              <div
                className="absolute top-0 bottom-0 w-0.5 bg-white/80"
                style={{ left: `${((settings.micThresholdDb + 60) / 60) * 100}%` }}
              />
            </div>
          </div>
        )}

        <div className="flex flex-wrap items-center justify-center gap-2.5 pt-1">
          {source === "mic" && (
            <>
          <select
            value={settings.micDeviceId}
            onChange={(e) => onUpdateSettings({ micDeviceId: e.target.value })}
            disabled={listening}
            title={tx("Microphone to use", "Kullanılacak mikrofon")}
            className="tk-input h-10 max-w-[230px] rounded-xl px-3 text-xs bg-slate-950/90 text-slate-200 disabled:opacity-50"
          >
            <option value="">{tx("Default Microphone", "Varsayılan Mikrofon")}</option>
            {micDevices.map((d) => (
              <option key={d.deviceId} value={d.deviceId}>
                {d.label}
              </option>
            ))}
          </select>

          <button
            type="button"
            onClick={onOpenMicSettings}
            className="tk-btn-ghost h-10 px-3.5 rounded-xl text-xs flex items-center gap-1.5 cursor-pointer"
          >
            <Settings className="w-4 h-4 text-cyan-300" />
            <span>{tx("Microphone Settings & Test", "Mikrofon Ayarları & Test")}</span>
          </button>
            </>
          )}

          <button
            type="button"
            onClick={handleRecognizeFile}
            disabled={analyzing}
            className="tk-btn-ghost h-10 px-4 rounded-xl text-xs flex items-center gap-2 cursor-pointer disabled:opacity-50"
          >
            <FileAudio className="w-4 h-4 text-cyan-300" />
            <span>{tx("Find from a Video / Audio File", "Video / Ses Dosyasından Bul")}</span>
          </button>
        </div>
      </div>

      {/* Recognized Match Card */}
      {result && result.matched && (
        <div className="tk-panel rounded-2xl p-5 space-y-4 border border-cyan-400/35">
          <div className="flex flex-col sm:flex-row gap-4 items-start">
            <div className="w-28 h-28 rounded-xl overflow-hidden bg-slate-900 border border-white/10 shrink-0 flex items-center justify-center">
              {result.coverArt ? (
                <img
                  src={result.coverArt}
                  alt={result.title}
                  className="w-full h-full object-cover"
                />
              ) : (
                <Music2 className="w-10 h-10 text-cyan-400" />
              )}
            </div>

            <div className="flex-1 min-w-0 space-y-1.5">
              <div className="flex items-center gap-2 text-[11px] text-amber-300 font-semibold">
                <Sparkles className="w-3.5 h-3.5" />
                <span>{tx("Match Found", "Eşleşme Bulundu")}</span>
              </div>
              <h3 className="text-xl font-bold text-white truncate">{result.title}</h3>
              <p className="text-sm text-cyan-200 font-medium truncate">{result.artist}</p>
              <div className="flex flex-wrap gap-2 text-[11px] text-slate-400 pt-1">
                {result.album && (
                  <span className="px-2 py-0.5 rounded-md bg-white/[0.06]">
                    {tx("Album: ", "Albüm: ")}{result.album}
                  </span>
                )}
                {result.releaseYear && (
                  <span className="px-2 py-0.5 rounded-md bg-white/[0.06]">
                    {tx("Year: ", "Yıl: ")}{result.releaseYear}
                  </span>
                )}
                {result.genre && (
                  <span className="px-2 py-0.5 rounded-md bg-white/[0.06]">
                    {tx("Genre: ", "Tür: ")}{result.genre}
                  </span>
                )}
              </div>
            </div>
          </div>

          {/* 1-click TKPlay Actions */}
          <div className="flex flex-wrap gap-2.5 pt-2 border-t border-white/10">
            <button
              type="button"
              onClick={() => onSendToDownloader(result.youtubeQuery)}
              className="tk-btn-primary h-9 px-4 rounded-xl text-xs flex items-center gap-1.5 cursor-pointer"
            >
              <Download className="w-3.5 h-3.5" />
              <span>{tx("Send to Downloader", "İndiriciye Gönder")}</span>
            </button>
            <button
              type="button"
              onClick={() => void onPlayInPlayer(result.youtubeQuery)}
              className="tk-btn-accent h-9 px-4 rounded-xl text-xs flex items-center gap-1.5 cursor-pointer"
            >
              <Play className="w-3.5 h-3.5 fill-current" />
              <span>{tx("Play in Player", "Oynatıcıda Çal")}</span>
            </button>
            <button
              type="button"
              onClick={() => onSearchInBrowser(result.youtubeQuery)}
              className="tk-btn-ghost h-9 px-4 rounded-xl text-xs flex items-center gap-1.5 cursor-pointer"
            >
              <Compass className="w-3.5 h-3.5" />
              <span>{tx("Search in Browser", "Tarayıcıda Ara")}</span>
            </button>
            {result.shazamUrl && (
              <a
                href={result.shazamUrl}
                target="_blank"
                rel="noreferrer"
                className="tk-btn-ghost h-9 px-3 rounded-xl text-xs flex items-center gap-1.5"
              >
                <ExternalLink className="w-3.5 h-3.5" />
                <span>Shazam</span>
              </a>
            )}
            {result.lyricsSnippet.length > 0 && (
              <button
                type="button"
                onClick={() => setShowLyrics((v) => !v)}
                className="tk-btn-ghost h-9 px-3 rounded-xl text-xs cursor-pointer ml-auto"
              >
                {showLyrics ? tx("Hide Lyrics", "Sözleri Gizle") : tx("Show Lyrics", "Sözleri Göster")}
              </button>
            )}
          </div>

          {showLyrics && result.lyricsSnippet.length > 0 && (
            <div className="rounded-xl bg-black/30 border border-white/10 p-3.5 max-h-48 overflow-y-auto text-xs text-slate-300 space-y-1">
              {result.lyricsSnippet.map((line, i) => (
                <p key={i}>{line || "\u00A0"}</p>
              ))}
            </div>
          )}
        </div>
      )}

      {/* History */}
      {history.length > 0 && (
        <div className="tk-panel rounded-2xl p-5 space-y-3">
          <div className="flex items-center justify-between">
            <div className="flex items-center gap-2 text-xs font-semibold text-slate-300">
              <History className="w-4 h-4 text-cyan-300" />
              <span>{tx("Recently Found Songs (", "Son Bulunan Şarkılar (")}{history.length})</span>
            </div>
            <button
              type="button"
              onClick={clearHistory}
              className="text-[11px] text-slate-400 hover:text-rose-300 flex items-center gap-1 cursor-pointer"
            >
              <Trash2 className="w-3.5 h-3.5" />
              <span>{tx("Clear History", "Geçmişi Temizle")}</span>
            </button>
          </div>

          <div className="divide-y divide-white/[0.06]">
            {history.map((item, idx) => (
              <div
                key={`${item.title}-${item.artist}-${idx}`}
                className="py-2.5 flex items-center gap-3"
              >
                <div className="w-10 h-10 rounded-lg overflow-hidden bg-slate-900 shrink-0 flex items-center justify-center">
                  {item.coverArt ? (
                    <img
                      src={item.coverArt}
                      alt={item.title}
                      className="w-full h-full object-cover"
                    />
                  ) : (
                    <Music2 className="w-4 h-4 text-slate-500" />
                  )}
                </div>
                <div className="flex-1 min-w-0">
                  <p className="text-xs font-semibold text-white truncate">{item.title}</p>
                  <p className="text-[11px] text-slate-400 truncate">{item.artist}</p>
                </div>
                <div className="flex items-center gap-1.5 shrink-0">
                  <button
                    type="button"
                    onClick={() => onSendToDownloader(item.youtubeQuery)}
                    title={tx("Send to Downloader", "İndiriciye Gönder")}
                    className="tk-btn-ghost h-8 px-2.5 rounded-lg text-[11px] flex items-center gap-1 cursor-pointer"
                  >
                    <Download className="w-3 h-3" />
                    <span>{tx("Download", "İndir")}</span>
                  </button>
                  <button
                    type="button"
                    onClick={() => void onPlayInPlayer(item.youtubeQuery)}
                    title={tx("Play in Player", "Oynatıcıda Çal")}
                    className="tk-btn-ghost h-8 px-2.5 rounded-lg text-[11px] flex items-center gap-1 cursor-pointer"
                  >
                    <Play className="w-3 h-3" />
                    <span>{tx("Play", "Çal")}</span>
                  </button>
                </div>
              </div>
            ))}
          </div>
        </div>
      )}
    </div>
  );
};
