import React, { useEffect, useRef, useState } from "react";
import { getCurrentWebview } from "@tauri-apps/api/webview";
import { listen } from "@tauri-apps/api/event";
import { open as openDialog, save as saveDialog } from "@tauri-apps/plugin-dialog";
import { AudioLines, Loader2, RotateCcw, Save, Wand2 } from "lucide-react";
import { api } from "../api";
import type { StudioAnalysis, StudioParams } from "../types";
import { MEDIA_EXTENSIONS } from "../utils";
import { percent, tx } from "../i18n";

interface StudioViewProps {
  active: boolean;
  onNotify: (kind: "info" | "success" | "error", title: string, message: string) => void;
}

const PREVIEW_SECONDS = 30;
const BANDS = ["125", "250", "500", "1K", "2K", "4K", "8K"];
const FLAT_EQ = BANDS.map(() => 0);
const UNTOUCHED: StudioParams = { denoise: 0, pitch: 0, formant: 0, eq: FLAT_EQ, level: false };

// Target pitches (Hz); how far to shift is worked out from the pitch of the recorded voice.
const VOICES = [
  { id: "own", label: tx("My Voice", "Kendi Sesim"), hz: 0 },
  { id: "female", label: tx("Female", "Kadın"), hz: 210 },
  { id: "male", label: tx("Male", "Erkek"), hz: 115 },
  { id: "child", label: tx("Child", "Çocuk"), hz: 290 },
  { id: "deep", label: tx("Deep", "Kalın"), hz: 80 },
];

const clamp = (v: number, limit: number) => Math.max(-limit, Math.min(limit, v));
const half = (v: number) => Math.round(v * 2) / 2;
const signed = (v: number, unit: string) => `${v > 0 ? "+" : ""}${v} ${unit}`;

const voiceShift = (targetHz: number, pitchHz?: number | null) => {
  if (!targetHz) return { pitch: 0, formant: 0 };
  const pitch = half(clamp(12 * Math.log2(targetHz / (pitchHz || 150)), 12));
  // The throat shape changes by about a quarter of the pitch; otherwise the voice sounds like a cartoon.
  return { pitch, formant: half(pitch * 0.28) };
};

const autoParams = (a: StudioAnalysis): StudioParams => ({
  denoise: 100,
  pitch: 0,
  formant: 0,
  eq: a.autoEq,
  level: true,
});

const noiseLabel = (snr: number) =>
  snr > 30 ? tx("Very little noise", "Çok az gürültü") : snr > 18 ? tx("A bit noisy", "Biraz gürültülü") : snr > 8 ? tx("Noisy", "Gürültülü") : tx("Very noisy", "Çok gürültülü");

const time = (s: number) => `${Math.floor(s / 60)}:${String(Math.floor(s % 60)).padStart(2, "0")}`;

const Slider: React.FC<{
  label: string;
  hint: string;
  value: number;
  text: string;
  min: number;
  max: number;
  step: number;
  onChange: (v: number) => void;
}> = ({ label, hint, value, text, min, max, step, onChange }) => (
  <label className="block space-y-1.5">
    <span className="flex justify-between text-xs">
      <span className="font-semibold text-white">{label}</span>
      <span className="font-mono text-cyan-300">{text}</span>
    </span>
    <input
      type="range"
      min={min}
      max={max}
      step={step}
      value={value}
      aria-valuetext={text}
      onChange={(e) => onChange(Number(e.target.value))}
      className="w-full accent-cyan-400 cursor-pointer"
    />
    <span className="block text-[11px] text-slate-400">{hint}</span>
  </label>
);

export const StudioView: React.FC<StudioViewProps> = ({ active, onNotify }) => {
  const [filePath, setFilePath] = useState("");
  const [analysis, setAnalysis] = useState<StudioAnalysis | null>(null);
  const [params, setParams] = useState<StudioParams>(UNTOUCHED);
  const [start, setStart] = useState(0);
  const [opening, setOpening] = useState(false);
  const [progress, setProgress] = useState(0);
  const [rendering, setRendering] = useState(false);
  const [saving, setSaving] = useState(false);
  const [dragging, setDragging] = useState(false);
  const [error, setError] = useState("");
  const [cleanUrl, setCleanUrl] = useState("");
  const [originalUrl, setOriginalUrl] = useState("");
  const [showOriginal, setShowOriginal] = useState(false);

  const busyRef = useRef(false);
  const audioRef = useRef<HTMLAudioElement>(null);
  const resumeRef = useRef({ time: 0, playing: false });

  const openFile = async (path: string) => {
    if (busyRef.current) return;
    busyRef.current = true;
    setOpening(true);
    setProgress(0);
    setError("");
    setAnalysis(null);
    setCleanUrl("");
    setOriginalUrl("");
    setFilePath(path);
    resumeRef.current = { time: 0, playing: false };
    try {
      const result = await api.studioOpen(path);
      setStart(0);
      setShowOriginal(false);
      setParams(autoParams(result));
      setAnalysis(result);
    } catch (err) {
      setError(String(err));
    } finally {
      busyRef.current = false;
      setOpening(false);
    }
  };

  useEffect(() => {
    const unlisten = listen<number>("studio-progress", (e) => setProgress(e.payload));
    return () => void unlisten.then((off) => off());
  }, []);

  useEffect(() => {
    if (!active) {
      audioRef.current?.pause();
      return;
    }
    const unlisten = getCurrentWebview().onDragDropEvent(({ payload }) => {
      setDragging(payload.type === "enter" || payload.type === "over");
      if (payload.type === "drop" && payload.paths[0]) void openFile(payload.paths[0]);
    });
    return () => void unlisten.then((off) => off());
  }, [active]);

  useEffect(() => {
    if (!analysis) return;
    let stale = false;
    setOriginalUrl("");
    const timer = window.setTimeout(() => {
      api
        .studioPreview(null, start, PREVIEW_SECONDS)
        .then(api.getLocalMediaUrl)
        .then((url) => !stale && setOriginalUrl(url))
        .catch((err) => !stale && setError(String(err)));
    }, 350);
    return () => {
      stale = true;
      window.clearTimeout(timer);
    };
  }, [analysis, start]);

  useEffect(() => {
    if (!analysis) return;
    let stale = false;
    setRendering(true);
    const timer = window.setTimeout(async () => {
      try {
        const url = await api.getLocalMediaUrl(await api.studioPreview(params, start, PREVIEW_SECONDS));
        if (stale) return;
        setCleanUrl(url);
        setError("");
      } catch (err) {
        if (!stale) setError(String(err));
      }
      if (!stale) setRendering(false);
    }, 350);
    return () => {
      stale = true;
      window.clearTimeout(timer);
    };
  }, [analysis, params, start]);

  const src = showOriginal ? originalUrl : cleanUrl;

  const pickFile = async () => {
    const selected = await openDialog({
      multiple: false,
      title: tx("Choose the recording to clean", "Temizlemek istediğin ses kaydını seç"),
      filters: [{ name: tx("Audio & Video Files", "Ses & Video Dosyaları"), extensions: MEDIA_EXTENSIONS }],
    });
    if (typeof selected === "string") await openFile(selected);
  };

  const saveFile = async () => {
    const target = await saveDialog({
      title: tx("Save the clean audio", "Temiz sesi kaydet"),
      defaultPath: tx(`${filePath.replace(/\.[^.\\/]+$/, "")} (studio).wav`, `${filePath.replace(/\.[^.\\/]+$/, "")} (stüdyo).wav`),
      filters: [
        { name: tx("WAV (best quality)", "WAV (en yüksek kalite)"), extensions: ["wav"] },
        { name: "MP3 320 kbps", extensions: ["mp3"] },
        { name: "FLAC", extensions: ["flac"] },
        { name: "M4A", extensions: ["m4a"] },
      ],
    });
    if (!target) return;
    setSaving(true);
    try {
      await api.studioExport(params, target);
      onNotify("success", tx("Saved", "Kaydedildi"), target);
      api.revealInFolder(target).catch(() => {});
    } catch (err) {
      onNotify("error", tx("Couldn't Save", "Kaydedilemedi"), String(err));
    } finally {
      setSaving(false);
    }
  };

  const patch = (change: Partial<StudioParams>) => setParams((p) => ({ ...p, ...change }));
  const selectedVoice = VOICES.find((v) => {
    const shift = voiceShift(v.hz, analysis?.pitchHz);
    return shift.pitch === params.pitch && shift.formant === params.formant;
  });

  return (
    <div className={active ? "max-w-4xl mx-auto space-y-6 pb-10" : "hidden"}>
      <button
        type="button"
        onClick={() => void pickFile()}
        disabled={opening || saving}
        className={`tk-panel w-full rounded-2xl p-8 flex flex-col items-center text-center gap-3 outline-2 outline-dashed -outline-offset-8 focus-visible:outline-cyan-300 cursor-pointer disabled:cursor-wait transition-colors ${
          dragging ? "outline-cyan-300" : "outline-cyan-400/30 hover:outline-cyan-400/60"
        }`}
      >
        {opening ? (
          <Loader2 className="w-10 h-10 text-cyan-300 animate-spin" />
        ) : (
          <AudioLines className="w-10 h-10 text-cyan-300" />
        )}
        <span className="text-sm font-semibold text-white">
          {opening
            ? tx(`Analyzing and removing noise... ${Math.round(progress)}%`, `Ses analiz ediliyor, gürültü temizleniyor... %${Math.round(progress)}`)
            : tx("Drop a voice recording here or choose one", "Ses kaydını buraya bırak veya seç")}
        </span>
        <span className="text-xs text-slate-400 break-all">
          {filePath.split(/[/\\]/).pop() ||
            tx("Removes the noise, analyzes the voice and sets everything automatically. Your recording never leaves this PC.", "Gürültü temizlenir, ses analiz edilip ayarlar otomatik yapılır. Kaydın bilgisayarından çıkmaz.")}
        </span>
      </button>

      {error && (
        <div role="alert" className="tk-panel rounded-2xl p-4 text-sm text-rose-300 border border-rose-400/40">
          {error}
        </div>
      )}

      {analysis && (
        <>
          <div className="tk-panel rounded-2xl p-5 space-y-4">
            <div className="flex flex-wrap items-center gap-2 text-xs text-slate-300">
              <span className="tk-chip rounded-lg px-2.5 py-1">{noiseLabel(analysis.snrDb)}</span>
              {analysis.pitchHz && (
                <span className="tk-chip rounded-lg px-2.5 py-1">
                  {analysis.pitchHz < 165 ? tx("Low voice", "Kalın ses") : tx("High voice", "İnce ses")} · {Math.round(analysis.pitchHz)} Hz
                </span>
              )}
              <span className="tk-chip rounded-lg px-2.5 py-1">{time(analysis.duration)}</span>
              <span className="flex-1" />
              {rendering && <Loader2 className="w-4 h-4 text-cyan-300 animate-spin" aria-label={tx("Preparing the preview", "Önizleme hazırlanıyor")} />}
              <div className="flex gap-1.5" role="group" aria-label={tx("What you hear", "Dinlenen ses")}>
                {[false, true].map((original) => (
                  <button
                    key={String(original)}
                    type="button"
                    aria-pressed={showOriginal === original}
                    onClick={() => setShowOriginal(original)}
                    className={`tk-chip rounded-lg px-3 h-8 cursor-pointer ${showOriginal === original ? "tk-chip-active" : ""}`}
                  >
                    {original ? tx("Before", "Önceki Hâli") : tx("After", "Yeni Hâli")}
                  </button>
                ))}
              </div>
            </div>

            <audio
              ref={audioRef}
              src={src || undefined}
              controls
              onTimeUpdate={(e) => {
                if (e.currentTarget.readyState > 0) resumeRef.current.time = e.currentTarget.currentTime;
              }}
              onPlay={() => (resumeRef.current.playing = true)}
              onPause={(e) => {
                // The pause that arrives while the source changes doesn't count as the user pausing.
                if (e.currentTarget.readyState > 0) resumeRef.current.playing = false;
              }}
              onLoadedMetadata={(e) => {
                const { time: at, playing } = resumeRef.current;
                if (at < e.currentTarget.duration - 0.2) e.currentTarget.currentTime = at;
                if (playing && active) void e.currentTarget.play().catch(() => {});
              }}
              className="w-full h-10"
            />

            {analysis.duration > PREVIEW_SECONDS && (
              <Slider
                label={tx("Part being previewed", "Önizlenen bölüm")}
                hint={tx("You hear a 30-second part here. Saving processes the whole file.", "Burada 30 saniyelik bölüm dinlenir. Kaydedince dosyanın tamamı işlenir.")}
                value={start}
                text={`${time(start)} – ${time(Math.min(start + PREVIEW_SECONDS, analysis.duration))}`}
                min={0}
                max={Math.floor(analysis.duration - PREVIEW_SECONDS)}
                step={1}
                onChange={setStart}
              />
            )}

            <div className="flex flex-wrap gap-2.5">
              <button
                type="button"
                onClick={() => setParams(autoParams(analysis))}
                className="tk-btn-ghost h-10 px-4 rounded-xl text-xs flex items-center gap-1.5 cursor-pointer"
              >
                <Wand2 className="w-4 h-4" />
                <span>{tx("Auto Adjust", "Otomatik Ayarla")}</span>
              </button>
              <button
                type="button"
                onClick={() => setParams(UNTOUCHED)}
                className="tk-btn-ghost h-10 px-4 rounded-xl text-xs flex items-center gap-1.5 cursor-pointer"
              >
                <RotateCcw className="w-4 h-4" />
                <span>{tx("Reset", "Sıfırla")}</span>
              </button>
              <button
                type="button"
                onClick={() => void saveFile()}
                disabled={saving}
                className="tk-btn-primary h-10 px-5 rounded-xl text-xs flex items-center gap-1.5 cursor-pointer disabled:opacity-50 ml-auto"
              >
                {saving ? <Loader2 className="w-4 h-4 animate-spin" /> : <Save className="w-4 h-4" />}
                <span>{saving ? tx("Saving...", "Kaydediliyor...") : tx("Save", "Kaydet")}</span>
              </button>
            </div>
          </div>

          <div className="grid md:grid-cols-2 gap-6">
            <div className="tk-panel rounded-2xl p-5 space-y-5">
              <h3 className="text-sm font-bold text-white">{tx("Cleaning", "Temizlik")}</h3>
              <Slider
                label={tx("Noise removal", "Gürültü temizleme")}
                hint={tx("Removes fan, hum, street and background noise. Lower it a little if the voice sounds artificial.", "Fan, uğultu, sokak ve dip gürültüsünü kaldırır. Ses yapay gelirse biraz düşür.")}
                value={params.denoise}
                text={percent(params.denoise)}
                min={0}
                max={100}
                step={5}
                onChange={(denoise) => patch({ denoise })}
              />
              <label className="flex items-start gap-2.5 text-xs cursor-pointer">
                <input
                  type="checkbox"
                  checked={params.level}
                  onChange={(e) => patch({ level: e.target.checked })}
                  className="mt-0.5 accent-cyan-400"
                />
                <span>
                  <span className="font-semibold text-white">{tx("Even out the volume", "Ses seviyesini dengele")}</span>
                  <span className="block text-[11px] text-slate-400 mt-0.5">
                    {tx("Raises quiet parts, softens shouting and brings it to broadcast level.", "Kısık yerleri açar, bağırışları yumuşatır, yayın seviyesine getirir.")}
                  </span>
                </span>
              </label>
            </div>

            <div className="tk-panel rounded-2xl p-5 space-y-5">
              <h3 className="text-sm font-bold text-white">{tx("Voice Changer", "Ses Değiştirici")}</h3>
              <div className="flex flex-wrap gap-1.5">
                {VOICES.map((voice) => (
                  <button
                    key={voice.id}
                    type="button"
                    aria-pressed={selectedVoice === voice}
                    onClick={() => patch(voiceShift(voice.hz, analysis.pitchHz))}
                    className={`tk-chip rounded-lg px-3 h-8 text-xs cursor-pointer ${selectedVoice === voice ? "tk-chip-active" : ""}`}
                  >
                    {voice.label}
                  </button>
                ))}
              </div>
              <Slider
                label={tx("Pitch", "Ton")}
                hint={tx("Left is lower, right is higher.", "Sola kalın, sağa ince.")}
                value={params.pitch}
                text={signed(params.pitch, tx("semitones", "yarım ton"))}
                min={-12}
                max={12}
                step={0.5}
                onChange={(pitch) => patch({ pitch })}
              />
              <Slider
                label={tx("Voice shape", "Ses yapısı")}
                hint={tx("Left sounds bigger and more male, right smaller and more female.", "Sola iri ve erkeksi, sağa küçük ve kadınsı tını.")}
                value={params.formant}
                text={signed(params.formant, tx("semitones", "yarım ton"))}
                min={-6}
                max={6}
                step={0.5}
                onChange={(formant) => patch({ formant })}
              />
            </div>
          </div>

          <div className="tk-panel rounded-2xl p-5 space-y-4">
            <div className="flex items-center justify-between">
              <h3 className="text-sm font-bold text-white">{tx("Equalizer", "Ekolayzer")}</h3>
              <button
                type="button"
                onClick={() => patch({ eq: FLAT_EQ })}
                className="tk-btn-ghost h-8 px-3 rounded-lg text-xs cursor-pointer"
              >
                {tx("Flat", "Düz")}
              </button>
            </div>
            <div className="grid grid-cols-7 gap-2">
              {BANDS.map((band, i) => (
                <label key={band} className="flex flex-col items-center gap-2 text-[11px]">
                  <span className="font-mono text-cyan-300">{signed(params.eq[i], "dB")}</span>
                  <input
                    type="range"
                    min={-12}
                    max={12}
                    step={0.5}
                    value={params.eq[i]}
                    aria-label={`${band} Hz`}
                    onChange={(e) =>
                      patch({ eq: params.eq.map((g, j) => (j === i ? Number(e.target.value) : g)) })
                    }
                    style={{ writingMode: "vertical-lr", direction: "rtl" }}
                    className="h-32 accent-cyan-400 cursor-pointer"
                  />
                  <span className="text-slate-400">{band}</span>
                </label>
              ))}
            </div>
            <p className="flex justify-between text-[11px] text-slate-400">
              <span>{tx("Fullness", "Dolgunluk")}</span>
              <span>{tx("Clarity", "Netlik")}</span>
              <span>{tx("Brightness", "Parlaklık")}</span>
            </p>
          </div>
        </>
      )}
    </div>
  );
};
