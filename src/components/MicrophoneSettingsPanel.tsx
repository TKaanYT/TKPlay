import React, { useCallback, useEffect, useRef, useState } from "react";
import {
  Activity,
  Headphones,
  Mic,
  RefreshCw,
  Sliders,
  Sparkles,
  Square,
  Volume2,
  VolumeX,
} from "lucide-react";
import type { AppSettings } from "../types";
import { percent, tx } from "../i18n";

type SinkMediaEl = HTMLAudioElement & { setSinkId?: (id: string) => Promise<void> };

function createTestChimeWavBlob(): Blob {
  const sampleRate = 44100;
  const durationSec = 0.55;
  const numSamples = Math.floor(sampleRate * durationSec);
  const buffer = new ArrayBuffer(44 + numSamples * 2);
  const view = new DataView(buffer);
  const writeStr = (offset: number, s: string) => {
    for (let i = 0; i < s.length; i++) view.setUint8(offset + i, s.charCodeAt(i));
  };
  writeStr(0, "RIFF");
  view.setUint32(4, 36 + numSamples * 2, true);
  writeStr(8, "WAVE");
  writeStr(12, "fmt ");
  view.setUint32(16, 16, true);
  view.setUint16(20, 1, true);
  view.setUint16(22, 1, true);
  view.setUint32(24, sampleRate, true);
  view.setUint32(28, sampleRate * 2, true);
  view.setUint16(32, 2, true);
  view.setUint16(34, 16, true);
  writeStr(36, "data");
  view.setUint32(40, numSamples * 2, true);

  const half = Math.floor(numSamples * 0.45);
  for (let i = 0; i < numSamples; i++) {
    const freq = i < half ? 440 : 660;
    const t = i / sampleRate;
    const localT = i < half ? i / half : (i - half) / (numSamples - half);
    const env = Math.min(1, localT * 12) * Math.max(0, 1 - Math.pow(localT, 2));
    const sample = Math.sin(2 * Math.PI * freq * t) * 0.25 * env;
    view.setInt16(44 + i * 2, Math.max(-32768, Math.min(32767, Math.round(sample * 32767))), true);
  }
  return new Blob([buffer], { type: "audio/wav" });
}

interface MicrophoneSettingsPanelProps {
  settings: AppSettings;
  onUpdateSettings: (patch: Partial<AppSettings>) => void;
  onNotify: (kind: "info" | "success" | "error", title: string, message: string) => void;
}

interface MicDeviceOption {
  deviceId: string;
  label: string;
}

const SEGMENTS = 36;

export const MicrophoneSettingsPanel: React.FC<MicrophoneSettingsPanelProps> = ({
  settings,
  onUpdateSettings,
  onNotify,
}) => {
  const [devices, setDevices] = useState<MicDeviceOption[]>([]);
  const [outputDevices, setOutputDevices] = useState<MicDeviceOption[]>([]);
  const [testingOutput, setTestingOutput] = useState(false);
  const [testing, setTesting] = useState(false);
  const [monitorAudio, setMonitorAudio] = useState(false);
  const [currentDb, setCurrentDb] = useState(-60);
  const [peakDb, setPeakDb] = useState(-60);
  const [needsPermission, setNeedsPermission] = useState(false);

  const streamRef = useRef<MediaStream | null>(null);
  const ctxRef = useRef<AudioContext | null>(null);
  const gainNodeRef = useRef<GainNode | null>(null);
  const monitorGainRef = useRef<GainNode | null>(null);
  const rafRef = useRef<number | null>(null);
  const peakHoldRef = useRef<{ db: number; time: number }>({ db: -60, time: 0 });

  const refreshDevices = useCallback(async () => {
    if (!navigator.mediaDevices?.enumerateDevices) return;
    try {
      const all = await navigator.mediaDevices.enumerateDevices();
      const inputs = all.filter((d) => d.kind === "audioinput");
      const outputs = all.filter(
        (d) => d.kind === "audiooutput" && d.deviceId !== "default" && d.deviceId !== "communications"
      );
      const anyEmpty = inputs.some((d) => !d.label) || outputs.some((d) => !d.label);
      setNeedsPermission(anyEmpty && (inputs.length > 0 || outputs.length > 0));
      setDevices(
        inputs.map((d, idx) => ({
          deviceId: d.deviceId,
          label: d.label || tx(`Microphone ${idx + 1}`, `Mikrofon ${idx + 1}`),
        }))
      );
      setOutputDevices(
        outputs.map((d, idx) => ({
          deviceId: d.deviceId,
          label: d.label || tx(`Audio Output ${idx + 1}`, `Ses Çıkışı ${idx + 1}`),
        }))
      );
    } catch {
      // ignore
    }
  }, []);

  useEffect(() => {
    void refreshDevices();
    const md = navigator.mediaDevices;
    if (!md) return;
    const onChange = () => void refreshDevices();
    md.addEventListener?.("devicechange", onChange);
    return () => {
      md.removeEventListener?.("devicechange", onChange);
    };
  }, [refreshDevices]);

  const stopTest = useCallback(() => {
    if (rafRef.current !== null) {
      cancelAnimationFrame(rafRef.current);
      rafRef.current = null;
    }
    if (ctxRef.current) {
      ctxRef.current.close().catch(() => {});
      ctxRef.current = null;
    }
    gainNodeRef.current = null;
    monitorGainRef.current = null;
    if (streamRef.current) {
      streamRef.current.getTracks().forEach((t) => t.stop());
      streamRef.current = null;
    }
    setTesting(false);
    setCurrentDb(-60);
    setPeakDb(-60);
    peakHoldRef.current = { db: -60, time: 0 };
  }, []);

  useEffect(() => {
    return () => {
      stopTest();
    };
  }, [stopTest]);

  // Live-update gain & monitor while testing
  useEffect(() => {
    if (gainNodeRef.current) {
      gainNodeRef.current.gain.value = settings.micGain;
    }
  }, [settings.micGain]);

  useEffect(() => {
    if (monitorGainRef.current) {
      monitorGainRef.current.gain.value = monitorAudio ? 1 : 0;
    }
  }, [monitorAudio]);

  const requestMicPermission = async () => {
    try {
      const s = await navigator.mediaDevices.getUserMedia({ audio: true });
      s.getTracks().forEach((t) => t.stop());
      await refreshDevices();
      onNotify("success", tx("Microphone Allowed", "Mikrofon İzni Verildi"), tx("All audio input devices are listed.", "Tüm ses giriş cihazları listelendi."));
    } catch (err) {
      onNotify("error", tx("Microphone Not Allowed", "Mikrofon İzni Alınamadı"), String(err));
    }
  };

  const startTest = async (overrideDeviceId?: string) => {
    stopTest();
    if (!navigator.mediaDevices?.getUserMedia) {
      onNotify("error", tx("Not Supported", "Desteklenmiyor"), tx("The microphone test isn't supported here.", "Bu ortamda mikrofon testi desteklenmiyor."));
      return;
    }

    const targetId = overrideDeviceId ?? settings.micDeviceId;
    const baseConstraints: MediaTrackConstraints = {
      echoCancellation: false,
      noiseSuppression: false,
      autoGainControl: false,
    };

    try {
      let stream: MediaStream;
      try {
        stream = await navigator.mediaDevices.getUserMedia({
          audio: targetId ? { ...baseConstraints, deviceId: { exact: targetId } } : baseConstraints,
        });
      } catch {
        // Fallback to default device if saved device was unplugged
        stream = await navigator.mediaDevices.getUserMedia({ audio: baseConstraints });
      }

      streamRef.current = stream;
      await refreshDevices();

      const ctx = new AudioContext();
      ctxRef.current = ctx;
      await ctx.resume();

      const source = ctx.createMediaStreamSource(stream);
      const gainNode = ctx.createGain();
      gainNode.gain.value = settings.micGain;
      gainNodeRef.current = gainNode;

      const analyser = ctx.createAnalyser();
      analyser.fftSize = 1024;
      analyser.smoothingTimeConstant = 0.35;

      const monitorGain = ctx.createGain();
      monitorGain.gain.value = monitorAudio ? 1 : 0;
      monitorGainRef.current = monitorGain;

      source.connect(gainNode);
      gainNode.connect(analyser);
      gainNode.connect(monitorGain);
      monitorGain.connect(ctx.destination);

      const timeBuf = new Float32Array(analyser.fftSize);
      setTesting(true);

      const tick = () => {
        if (!ctxRef.current) return;
        analyser.getFloatTimeDomainData(timeBuf);
        let sumSq = 0;
        for (let i = 0; i < timeBuf.length; i++) {
          const s = timeBuf[i];
          sumSq += s * s;
        }
        const rms = Math.sqrt(sumSq / timeBuf.length);
        const db = rms > 1e-7 ? Math.max(-60, Math.min(0, 20 * Math.log10(rms))) : -60;
        setCurrentDb(db);

        const now = performance.now();
        if (db >= peakHoldRef.current.db || now - peakHoldRef.current.time > 1200) {
          peakHoldRef.current = { db, time: now };
        }
        setPeakDb(peakHoldRef.current.db);

        rafRef.current = requestAnimationFrame(tick);
      };
      rafRef.current = requestAnimationFrame(tick);
    } catch (err) {
      stopTest();
      onNotify("error", tx("Couldn't Start Microphone Test", "Mikrofon Testi Başlatılamadı"), String(err));
    }
  };

  const handleDeviceChange = (nextId: string) => {
    onUpdateSettings({ micDeviceId: nextId });
    if (testing) {
      void startTest(nextId);
    }
  };

  const thresholdPct = ((settings.micThresholdDb + 60) / 60) * 100;
  const levelPct = ((currentDb + 60) / 60) * 100;
  const peakPct = ((peakDb + 60) / 60) * 100;

  const levelStatus = !testing
    ? { label: tx("The test is off", "Test kapalı"), color: "text-slate-400" }
    : currentDb > -2
      ? { label: tx("Too Loud (Clipping)", "Çok Yüksek (Clipping)"), color: "text-rose-300" }
      : currentDb >= settings.micThresholdDb
        ? { label: tx("Ideal Level · Ready for Shazam", "İdeal Seviye · Shazam için hazır"), color: "text-emerald-300" }
        : { label: tx("Too Quiet · Below the threshold", "Çok Sessiz · Eşik altında"), color: "text-amber-300" };

  const resolvedOutputId = (() => {
    if (!settings.audioOutputDeviceId && !settings.audioOutputLabel) return "";
    const byId = outputDevices.find((d) => d.deviceId === settings.audioOutputDeviceId);
    if (byId) return byId.deviceId;
    if (settings.audioOutputLabel) {
      const byLabel = outputDevices.find((d) => d.label === settings.audioOutputLabel);
      if (byLabel) return byLabel.deviceId;
    }
    return settings.audioOutputDeviceId;
  })();

  const handleOutputChange = (deviceId: string) => {
    const match = outputDevices.find((d) => d.deviceId === deviceId);
    onUpdateSettings({
      audioOutputDeviceId: deviceId,
      audioOutputLabel: match?.label ?? "",
    });
  };

  const detectWaveLink = async () => {
    await refreshDevices();
    const list = outputDevices.length
      ? outputDevices
      : (await navigator.mediaDevices.enumerateDevices())
          .filter(
            (d) =>
              d.kind === "audiooutput" &&
              d.deviceId !== "default" &&
              d.deviceId !== "communications"
          )
          .map((d, idx) => ({ deviceId: d.deviceId, label: d.label || tx(`Audio Output ${idx + 1}`, `Ses Çıkışı ${idx + 1}`) }));

    const preferred =
      list.find((d) => /tkplay/i.test(d.label)) ||
      list.find((d) => /elgato|wave\s*link/i.test(d.label));

    if (preferred) {
      onUpdateSettings({
        audioOutputDeviceId: preferred.deviceId,
        audioOutputLabel: preferred.label,
      });
      onNotify(
        "success",
        tx("Wave Link Channel Selected", "Wave Link Kanalı Seçildi"),
        tx(`Audio output set to "${preferred.label}".`, `Ses çıkışı "${preferred.label}" olarak ayarlandı.`)
      );
    } else {
      onNotify(
        "info",
        tx("Wave Link Channel Not Found", "Wave Link Kanalı Bulunamadı"),
        tx("First create a virtual channel named 'TKPlay' in Elgato Wave Link, or choose a device from the list.", "Önce Elgato Wave Link içinde 'TKPlay' adında bir sanal kanal oluşturun veya listeden cihaz seçin.")
      );
    }
  };

  const playOutputTest = async () => {
    if (testingOutput) return;
    setTestingOutput(true);
    const blob = createTestChimeWavBlob();
    const url = URL.createObjectURL(blob);
    const audio = new Audio(url) as SinkMediaEl;
    const cleanup = () => {
      URL.revokeObjectURL(url);
      setTestingOutput(false);
    };
    audio.addEventListener("ended", cleanup, { once: true });
    audio.addEventListener("error", cleanup, { once: true });
    try {
      if (resolvedOutputId && typeof audio.setSinkId === "function") {
        await audio.setSinkId(resolvedOutputId);
      }
      await audio.play();
    } catch (err) {
      cleanup();
      onNotify(
        "error",
        tx("Couldn't Play Test Sound", "Test Sesi Çalınamadı"),
        err instanceof Error ? err.message : tx("The sound couldn't be sent to the selected output device.", "Seçilen ses çıkış cihazına yönlendirilemedi.")
      );
    }
  };

  return (
    <section className="tk-panel rounded-2xl p-5 space-y-5">
      {/* Audio Output Routing (Wave Link / Virtual Mixer / Speakers) */}
      <div className="tk-card rounded-2xl p-4 space-y-3 border border-cyan-400/20">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <div>
            <h3 className="text-sm font-semibold text-white flex items-center gap-2">
              <Volume2 className="w-4 h-4 text-cyan-300" />
              <span>{tx("Audio Output Device (Wave Link / Speaker)", "Ses Çıkış Cihazı (Wave Link / Hoparlör)")}</span>
            </h3>
            <p className="text-xs text-slate-400 mt-0.5">
              {tx("WebView2 plays sound from a child process (msedgewebview2.exe), so TKPlay may show as (Unavailable) in Wave Link's \"Apps\" tab. To send the sound straight to a virtual channel, choose ", "WebView2 sesi alt süreçten (msedgewebview2.exe) çıktığı için Wave Link \"Apps\" sekmesinde TKPlay (Unavailable) görünebilir. Sesi doğrudan sanal kanala yönlendirmek için buradan ")}<span className="text-cyan-200">TKPlay (Elgato Virtual Audio)</span>{" "}
              {tx("or your speaker here.", "veya hedef hoparlörü seçin.")}
            </p>
          </div>
          <div className="flex flex-wrap items-center gap-2">
            <button
              type="button"
              onClick={() => void detectWaveLink()}
              className="tk-btn-ghost h-8 px-3 rounded-lg text-xs flex items-center gap-1.5 cursor-pointer border border-cyan-400/30 text-cyan-200"
            >
              <Sparkles className="w-3.5 h-3.5" />
              <span>{tx("Auto-Select Wave Link", "Wave Link Otomatik Seç")}</span>
            </button>
            <button
              type="button"
              disabled={testingOutput}
              onClick={() => void playOutputTest()}
              className="tk-btn-primary h-8 px-3 rounded-lg text-xs flex items-center gap-1.5 cursor-pointer disabled:opacity-60"
            >
              <Volume2 className="w-3.5 h-3.5" />
              <span>{testingOutput ? tx("Playing...", "Çalınıyor...") : tx("Play Test Sound", "Test Sesi Çal")}</span>
            </button>
          </div>
        </div>

        <div className="space-y-1.5">
          <label className="text-xs font-medium text-slate-300">{tx("Output Device", "Çıkış Cihazı")}</label>
          <select
            value={resolvedOutputId}
            onChange={(e) => handleOutputChange(e.target.value)}
            className="tk-input w-full h-10 rounded-xl px-3 text-xs bg-slate-950/90 text-white"
          >
            <option value="">{tx("System Default Output", "Sistem Varsayılan Çıkışı")}</option>
            {outputDevices.map((d) => (
              <option key={d.deviceId} value={d.deviceId}>
                {d.label}
              </option>
            ))}
          </select>
        </div>
      </div>

      <div className="flex flex-wrap items-center justify-between gap-3">
        <div>
          <h3 className="text-sm font-semibold text-white flex items-center gap-2">
            <Mic className="w-4 h-4 text-cyan-300" />
            <span>{tx("Microphone & Level Preview", "Mikrofon Seçimi & Ses Seviyesi Önizleme")}</span>
          </h3>
          <p className="text-xs text-slate-400 mt-0.5">
            {tx("Choose the microphone for Shazam (Music Finder) and test it with the live level meter.", "Shazam (Müzik Bul) için kullanılacak mikrofonu seçin ve Discord tarzı canlı dB ölçer ile test edin.")}
          </p>
        </div>

        <button
          type="button"
          onClick={() => void refreshDevices()}
          className="tk-btn-ghost h-8 px-3 rounded-lg text-xs flex items-center gap-1.5 cursor-pointer"
        >
          <RefreshCw className="w-3.5 h-3.5" />
          <span>{tx("Refresh Devices", "Cihazları Yenile")}</span>
        </button>
      </div>

      {needsPermission && (
        <div className="rounded-xl bg-amber-500/10 border border-amber-400/25 px-3.5 py-2.5 flex flex-wrap items-center justify-between gap-2">
          <p className="text-xs text-amber-200">
            {tx("Allow microphone access to see the device names.", "Cihaz isimlerini görmek için mikrofon erişim izni gerekiyor.")}
          </p>
          <button
            type="button"
            onClick={() => void requestMicPermission()}
            className="tk-btn-primary h-8 px-3 rounded-lg text-xs cursor-pointer"
          >
            {tx("Allow Microphone and Show Devices", "Mikrofon İznini Al ve Cihazları Göster")}
          </button>
        </div>
      )}

      {/* Device Dropdown */}
      <div className="space-y-1.5">
        <label className="text-xs font-medium text-slate-300">{tx("Input Device (Microphone)", "Giriş Cihazı (Mikrofon)")}</label>
        <select
          value={settings.micDeviceId}
          onChange={(e) => handleDeviceChange(e.target.value)}
          className="tk-input w-full h-10 rounded-xl px-3 text-xs bg-slate-950/90 text-white"
        >
          <option value="">{tx("System Default Microphone", "Sistem Varsayılan Mikrofonu")}</option>
          {devices.map((d) => (
            <option key={d.deviceId} value={d.deviceId}>
              {d.label}
            </option>
          ))}
        </select>
      </div>

      {/* Sliders: Gain & Sensitivity Threshold */}
      <div className="grid grid-cols-1 md:grid-cols-2 gap-4">
        <div className="tk-card rounded-xl p-3.5 space-y-2">
          <div className="flex items-center justify-between text-xs">
            <span className="font-medium text-slate-200 flex items-center gap-1.5">
              <Sliders className="w-3.5 h-3.5 text-cyan-300" />
              {tx("Input Gain", "Giriş Kazancı (Gain)")}
            </span>
            <span className="font-mono text-cyan-300">
              {percent(settings.micGain * 100)} (
              {settings.micGain >= 1 ? "+" : ""}
              {(20 * Math.log10(settings.micGain)).toFixed(1)} dB)
            </span>
          </div>
          <input
            type="range"
            min={0.5}
            max={3.0}
            step={0.05}
            value={settings.micGain}
            onChange={(e) => onUpdateSettings({ micGain: Number(e.target.value) })}
            className="w-full accent-cyan-400 cursor-pointer"
          />
          <p className="text-[11px] text-slate-500">
            {tx("Raise the gain if your microphone is far away or quiet.", "Mikrofonunuz uzaktaysa veya sesi düşükse kazancı artırabilirsiniz.")}
          </p>
        </div>

        <div className="tk-card rounded-xl p-3.5 space-y-2">
          <div className="flex items-center justify-between text-xs">
            <span className="font-medium text-slate-200 flex items-center gap-1.5">
              <Activity className="w-3.5 h-3.5 text-amber-300" />
              {tx("Sensitivity Threshold", "Duyarlılık Eşiği")}
            </span>
            <span className="font-mono text-amber-300">{settings.micThresholdDb.toFixed(0)} dB</span>
          </div>
          <input
            type="range"
            min={-60}
            max={-10}
            step={1}
            value={settings.micThresholdDb}
            onChange={(e) => onUpdateSettings({ micThresholdDb: Number(e.target.value) })}
            className="w-full accent-amber-400 cursor-pointer"
          />
          <p className="text-[11px] text-slate-500">
            {tx("When the bar goes above this mark, the sound is loud enough to be recognized.", "Çubuk bu işaretin üzerine çıktığında ses tanıma için yeterli seviyededir.")}
          </p>
        </div>
      </div>

      {/* Discord-style Live Meter */}
      <div className="tk-card rounded-2xl p-4 space-y-3 border border-white/10">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <div className="flex items-center gap-2.5">
            <button
              type="button"
              onClick={() => (testing ? stopTest() : void startTest())}
              className={`h-9 px-4 rounded-xl text-xs font-semibold flex items-center gap-1.5 cursor-pointer transition-colors ${
                testing
                  ? "bg-rose-500/20 border border-rose-400/50 text-rose-200"
                  : "tk-btn-primary"
              }`}
            >
              {testing ? (
                <>
                  <Square className="w-3.5 h-3.5 fill-current" />
                  <span>{tx("Stop Test", "Testi Durdur")}</span>
                </>
              ) : (
                <>
                  <Mic className="w-3.5 h-3.5" />
                  <span>{tx("Test Microphone", "Mikrofonu Test Et")}</span>
                </>
              )}
            </button>

            <button
              type="button"
              onClick={() => setMonitorAudio((v) => !v)}
              className={`h-9 px-3 rounded-xl text-xs flex items-center gap-1.5 border cursor-pointer transition-colors ${
                monitorAudio
                  ? "bg-cyan-500/20 border-cyan-400/50 text-cyan-200"
                  : "bg-white/[0.03] border-white/10 text-slate-400 hover:text-white"
              }`}
              title={tx("May echo if you aren't wearing headphones", "Kulaklık takılı değilken yankı yapabilir")}
            >
              {monitorAudio ? (
                <Volume2 className="w-3.5 h-3.5" />
              ) : (
                <VolumeX className="w-3.5 h-3.5" />
              )}
              <Headphones className="w-3.5 h-3.5" />
              <span>{tx("Hear Yourself", "Kendi Sesini Duy")}</span>
            </button>
          </div>

          <div className="flex items-center gap-3 text-xs font-mono">
            <span className={levelStatus.color}>{levelStatus.label}</span>
            <span className="px-2 py-0.5 rounded-md bg-black/40 text-white">
              {testing ? `${currentDb.toFixed(1)} dB` : "-- dB"}
            </span>
            <span className="text-slate-400">
              {tx("Peak: ", "Tepe: ")}{testing ? `${peakDb.toFixed(1)} dB` : "--"}
            </span>
          </div>
        </div>

        {/* Segmented dB Bar with Threshold & Peak Hold */}
        <div className="relative pt-1 pb-4">
          <div className="grid grid-cols-[repeat(36,minmax(0,1fr))] gap-1 h-4 items-center">
            {Array.from({ length: SEGMENTS }).map((_, i) => {
              const segDb = -60 + ((i + 1) / SEGMENTS) * 60;
              const active = testing && currentDb >= segDb - 1.2;
              const colorClass =
                segDb > -2
                  ? active
                    ? "bg-rose-500 shadow-[0_0_8px_rgba(244,63,94,0.6)]"
                    : "bg-rose-950/50"
                  : segDb > -6
                    ? active
                      ? "bg-amber-400 shadow-[0_0_6px_rgba(251,191,36,0.5)]"
                      : "bg-amber-950/40"
                    : segDb >= settings.micThresholdDb
                      ? active
                        ? "bg-emerald-400 shadow-[0_0_6px_rgba(52,211,153,0.45)]"
                        : "bg-emerald-950/40"
                      : active
                        ? "bg-slate-400"
                        : "bg-white/[0.06]";
              return <div key={i} className={`h-full rounded-xs transition-colors duration-75 ${colorClass}`} />;
            })}
          </div>

          {/* Sensitivity Threshold Marker */}
          <div
            className="absolute top-0 bottom-3 w-0.5 bg-amber-300 shadow-[0_0_8px_rgba(252,211,77,0.9)] pointer-events-none"
            style={{ left: `${Math.max(0, Math.min(100, thresholdPct))}%` }}
            title={tx(`Threshold: ${settings.micThresholdDb} dB`, `Eşik: ${settings.micThresholdDb} dB`)}
          />

          {/* Peak Hold Marker */}
          {testing && peakLevelValid(peakPct) && (
            <div
              className="absolute top-0.5 h-5 w-0.5 bg-white/90 pointer-events-none transition-all duration-75"
              style={{ left: `${Math.max(0, Math.min(100, peakPct))}%` }}
            />
          )}

          {/* dB Scale Labels */}
          <div className="flex justify-between text-[10px] font-mono text-slate-500 mt-1.5">
            <span>-60 dB</span>
            <span>-45</span>
            <span>-30</span>
            <span>-15</span>
            <span>-6</span>
            <span>0 dB</span>
          </div>
        </div>
      </div>
    </section>
  );
};

function peakLevelValid(pct: number): boolean {
  return Number.isFinite(pct) && pct > 1;
}
