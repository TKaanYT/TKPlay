import React, { useCallback, useEffect, useRef, useState } from "react";
import { Loader2, Pause, Play } from "lucide-react";
import { api } from "../api";
import { tx } from "../i18n";
import type { ResolvedStream } from "../types";
import { formatDuration } from "../utils";

export type ClipRange = [number, number];

/** The shortest clip, in seconds. */
const SHORTEST = 0.5;
const tenth = (t: number) => Math.round(t * 10) / 10;
const clock = (t: number) => `${formatDuration(tenth(t))}.${Math.round(tenth(t) * 10) % 10}`;

/** "1:05.5", "65,5" or "1:02:03" in seconds; null if it isn't a time. */
function readClock(text: string): number | null {
  const parts = text.trim().replace(",", ".").split(":");
  if (parts.length > 3 || parts.some((p) => !/^\d+(\.\d+)?$/.test(p))) return null;
  return parts.reduce((sum, p) => sum * 60 + Number(p), 0);
}

const TimeBox: React.FC<{ label: string; value: number; onSet: (t: number) => void; onHere: () => void }> = ({ label, value, onSet, onHere }) => {
  const [text, setText] = useState<string | null>(null);
  const done = () => {
    const t = text === null ? null : readClock(text);
    if (t !== null) onSet(t);
    setText(null);
  };
  return (
    <div className="flex items-center gap-1.5">
      <label className="flex items-center gap-1.5 text-xs text-slate-400">
        <span>{label}</span>
        <input
          type="text"
          value={text ?? clock(value)}
          onFocus={(e) => e.target.select()}
          onChange={(e) => setText(e.target.value)}
          onBlur={done}
          onKeyDown={(e) => e.key === "Enter" && e.currentTarget.blur()}
          className="tk-input w-24 h-8 px-2.5 rounded-lg font-mono text-xs text-center"
        />
      </label>
      <button
        type="button"
        onClick={onHere}
        title={tx(`${label}: use the moment on screen`, `${label}: ekrandaki anı kullan`)}
        className="tk-chip h-8 px-2.5 rounded-lg text-[11px] cursor-pointer"
      >
        {tx("Set here", "Buraya al")}
      </button>
    </div>
  );
};

/** A video with a timeline: drag both ends, or hold the middle, to choose the part to download. */
export const ClipEditor: React.FC<{
  url: string;
  duration: number;
  poster?: string | null;
  range: ClipRange;
  onRange: (r: ClipRange) => void;
}> = ({ url, duration, poster, range, onRange }) => {
  const [stream, setStream] = useState<ResolvedStream | null>(null);
  const [failed, setFailed] = useState(false);
  const [playing, setPlaying] = useState(false);
  const [waiting, setWaiting] = useState(true);
  const [at, setAt] = useState(range[0]);
  /** The part of the video the timeline shows. */
  const [view, setView] = useState<ClipRange>([0, duration]);
  const video = useRef<HTMLVideoElement>(null);
  const audio = useRef<HTMLAudioElement>(null);
  const strip = useRef<HTMLCanvasElement>(null);
  const track = useRef<HTMLDivElement>(null);
  const live = useRef(range);
  live.current = range;
  const drag = useRef<{ part: string; x: number; from: number; to: number; moved: boolean } | null>(null);
  const [from, to] = range;

  useEffect(() => {
    let gone = false;
    api
      .resolveStream(url, "video", 360)
      .catch(() => api.resolveStream(url, "audio"))
      .then((s) => !gone && setStream(s))
      .catch(() => !gone && setFailed(true));
    return () => {
      gone = true;
      video.current?.pause();
      audio.current?.pause();
    };
  }, [url]);

  // Frames for the timeline come from a second, silent copy of the preview.
  useEffect(() => {
    const canvas = strip.current;
    const pen = canvas?.getContext("2d");
    if (!canvas || !pen || !stream || stream.mediaType !== "video") return;
    let gone = false;
    const source = document.createElement("video");
    source.muted = true;
    source.preload = "auto";
    source.src = stream.proxyUrl;
    const event = (name: string) =>
      new Promise<void>((ok, no) => {
        source.addEventListener(name, () => ok(), { once: true });
        source.addEventListener("error", () => no(), { once: true });
      });
    void (async () => {
      await event("loadedmetadata");
      canvas.width = canvas.clientWidth * devicePixelRatio;
      canvas.height = canvas.clientHeight * devicePixelRatio;
      const shape = source.videoWidth / source.videoHeight;
      const count = Math.min(14, Math.max(6, Math.round(canvas.width / (canvas.height * shape))));
      const w = canvas.width / count;
      // Every second frame first: the whole strip gets its look sooner.
      const order = [...Array(count).keys()].sort((a, b) => (a % 2) - (b % 2) || a - b);
      for (const i of order) {
        const ready = event("seeked");
        source.currentTime = Math.min(duration - 0.1, view[0] + ((i + 0.5) / count) * (view[1] - view[0]));
        await ready;
        if (gone) return;
        const scale = Math.max(w / source.videoWidth, canvas.height / source.videoHeight);
        const [cw, ch] = [w / scale, canvas.height / scale];
        pen.drawImage(source, (source.videoWidth - cw) / 2, (source.videoHeight - ch) / 2, cw, ch, i * w, 0, Math.ceil(w), canvas.height);
      }
    })()
      .catch(() => undefined)
      .finally(() => source.removeAttribute("src"));
    return () => {
      gone = true;
      source.removeAttribute("src");
      source.load();
    };
  }, [stream, view, duration]);

  const seek = useCallback((t: number) => {
    setAt(t);
    if (video.current) video.current.currentTime = t;
    if (audio.current) audio.current.currentTime = t;
  }, []);

  const pause = () => {
    video.current?.pause();
    audio.current?.pause();
  };

  const play = () => {
    const v = video.current;
    if (!v) return;
    if (v.currentTime < live.current[0] - 0.05 || v.currentTime >= live.current[1] - 0.05) seek(live.current[0]);
    window.dispatchEvent(new Event("tk-preview-play"));
    void v.play().catch(() => undefined);
  };

  // Follows the picture, keeps separate sound in step, and goes back to the start at the end of the clip.
  useEffect(() => {
    if (!playing) return;
    let id = 0;
    const step = () => {
      const v = video.current;
      const a = audio.current;
      if (v) {
        if (v.currentTime >= live.current[1]) seek(live.current[0]);
        else setAt(v.currentTime);
        if (a) {
          if (v.readyState < 3 || v.seeking) a.pause();
          else if (a.paused) void a.play().catch(() => undefined);
          if (!a.seeking && Math.abs(a.currentTime - v.currentTime) > 0.25) a.currentTime = v.currentTime;
        }
      }
      id = requestAnimationFrame(step);
    };
    id = requestAnimationFrame(step);
    return () => cancelAnimationFrame(id);
  }, [playing, seek]);

  const setFrom = (t: number) => onRange([tenth(Math.min(Math.max(0, t), live.current[1] - SHORTEST)), live.current[1]]);
  const setTo = (t: number) => onRange([live.current[0], tenth(Math.max(Math.min(duration, t), live.current[0] + SHORTEST))]);

  const timeAt = (x: number) => {
    const box = track.current!.getBoundingClientRect();
    return Math.min(duration, Math.max(0, view[0] + ((x - box.left) / box.width) * (view[1] - view[0])));
  };

  const onDown = (e: React.PointerEvent) => {
    if (e.button !== 0) return;
    const part = (e.target as HTMLElement).closest<HTMLElement>("[data-part]")?.dataset.part ?? "seek";
    e.currentTarget.setPointerCapture(e.pointerId);
    drag.current = { part, x: e.clientX, from, to, moved: false };
    if (part === "from" || part === "to") pause();
    else if (part === "seek") seek(timeAt(e.clientX));
  };

  const onMove = (e: React.PointerEvent) => {
    const d = drag.current;
    if (!d) return;
    if (Math.abs(e.clientX - d.x) > 3) d.moved = true;
    if (!d.moved) return;
    const t = timeAt(e.clientX);
    const change = ((e.clientX - d.x) / track.current!.clientWidth) * (view[1] - view[0]);
    // While the preview is still looking for a frame, newer places wait, so it doesn't fall behind.
    const show = (p: number) => {
      setAt(p);
      if (video.current && !video.current.seeking) video.current.currentTime = p;
    };
    if (d.part === "from") {
      setFrom(d.from + change);
      show(Math.min(Math.max(0, d.from + change), d.to - SHORTEST));
    } else if (d.part === "to") {
      setTo(d.to + change);
      show(Math.max(Math.min(duration, d.to + change), d.from + SHORTEST));
    } else if (d.part === "middle") {
      const start = tenth(Math.min(Math.max(0, d.from + change), duration - (d.to - d.from)));
      onRange([start, tenth(start + d.to - d.from)]);
      show(start);
    } else show(t);
  };

  const onUp = (e: React.PointerEvent) => {
    const d = drag.current;
    drag.current = null;
    if (!d) return;
    if (d.part === "middle" && !d.moved) seek(timeAt(e.clientX));
    else if (d.moved) seek(d.part === "to" ? live.current[1] : d.part === "seek" ? timeAt(e.clientX) : live.current[0]);
  };

  const onKey = (set: (t: number) => void, value: number) => (e: React.KeyboardEvent) => {
    const step = { ArrowLeft: -1, ArrowDown: -1, ArrowRight: 1, ArrowUp: 1 }[e.key];
    if (!step) return;
    e.preventDefault();
    const t = Math.min(duration, Math.max(0, value + step * (e.shiftKey ? 1 : 0.1)));
    pause();
    set(t);
    seek(t);
  };

  const closeUp = () => {
    const room = Math.max(2, (to - from) * 0.4);
    setView([Math.max(0, from - room), Math.min(duration, to + room)]);
  };
  const zoomed = view[0] > 0 || view[1] < duration;
  const spot = (t: number) => ((t - view[0]) / (view[1] - view[0])) * 100;
  const inside = (p: number) => Math.min(100, Math.max(0, p));
  const [left, right] = [inside(spot(from)), inside(spot(to))];

  const handle = (part: "from" | "to", value: number, set: (t: number) => void) => {
    const p = spot(value);
    if (p < -0.01 || p > 100.01) return null;
    return (
      <div
        data-part={part}
        role="slider"
        tabIndex={0}
        aria-label={part === "from" ? tx("Start of the clip", "Klibin başı") : tx("End of the clip", "Klibin sonu")}
        aria-valuemin={0}
        aria-valuemax={duration}
        aria-valuenow={value}
        aria-valuetext={clock(value)}
        onKeyDown={onKey(set, value)}
        className="absolute -inset-y-1 w-4 z-20 flex items-center justify-center cursor-ew-resize outline-none focus-visible:ring-2 focus-visible:ring-white"
        style={{
          left: `${p}%`,
          // Outside the clip, so even a very short one leaves both ends free to hold.
          transform: part === "from" ? "translateX(-100%)" : undefined,
          background: "var(--tk-primary)",
          borderRadius: part === "from" ? "8px 2px 2px 8px" : "2px 8px 8px 2px",
        }}
      >
        <span className="w-0.5 h-6 rounded bg-black/60" />
      </div>
    );
  };

  return (
    <div className="p-3.5 rounded-xl bg-black/25 border border-white/[0.07] space-y-3">
      <div className="relative mx-auto rounded-xl overflow-hidden bg-black flex items-center justify-center h-[300px]">
        {stream && (
          <video
            ref={video}
            src={stream.proxyUrl}
            poster={poster || undefined}
            preload="auto"
            playsInline
            onClick={() => (playing ? pause() : play())}
            onPlay={() => setPlaying(true)}
            onPause={() => {
              setPlaying(false);
              audio.current?.pause();
            }}
            onEnded={() => {
              seek(live.current[0]);
              play();
            }}
            onLoadedData={() => setWaiting(false)}
            onWaiting={() => setWaiting(true)}
            onCanPlay={() => setWaiting(false)}
            onSeeked={() => setWaiting(false)}
            onError={() => setFailed(true)}
            className="w-full h-full object-contain cursor-pointer"
          />
        )}
        {stream?.audioProxyUrl && <audio ref={audio} src={stream.audioProxyUrl} preload="auto" />}
        {!stream && !failed && poster && <img src={poster} alt="" className="w-full h-full object-contain opacity-50" />}
        {failed ? (
          <p className="absolute inset-x-6 text-center text-xs text-slate-300">
            {tx("The preview couldn't be opened. You can still choose the part below and download it.", "Önizleme açılamadı. Yine de aşağıdan kısmı seçip indirebilirsin.")}
          </p>
        ) : (
          waiting && <Loader2 className="absolute w-8 h-8 animate-spin pointer-events-none" style={{ color: "var(--tk-primary)" }} />
        )}
      </div>

      <div>
        <div
          ref={track}
          onPointerDown={onDown}
          onPointerMove={onMove}
          onPointerUp={onUp}
          onPointerCancel={() => (drag.current = null)}
          className="relative h-16 my-1 mx-4 rounded-lg bg-white/[0.06] touch-none select-none cursor-pointer"
        >
          <canvas ref={strip} className="absolute inset-0 w-full h-full rounded-lg" />
          <div className="absolute inset-y-0 left-0 rounded-l-lg bg-black/70" style={{ width: `${left}%` }} />
          <div className="absolute inset-y-0 right-0 rounded-r-lg bg-black/70" style={{ width: `${100 - right}%` }} />
          <div
            data-part="middle"
            className="absolute -inset-y-1 border-y-[3px] cursor-grab active:cursor-grabbing"
            style={{ left: `${left}%`, width: `${right - left}%`, borderColor: "var(--tk-primary)" }}
          />
          {handle("from", from, setFrom)}
          {handle("to", to, setTo)}
          {at >= view[0] && at <= view[1] && (
            <div className="absolute -inset-y-2 w-0.5 -ml-px bg-white rounded z-30 pointer-events-none shadow-[0_0_4px_rgba(0,0,0,0.9)]" style={{ left: `${spot(at)}%` }} />
          )}
        </div>
        <div className="flex items-center justify-between mx-4 pt-1.5 text-[11px] font-mono text-slate-500">
          <span>{clock(view[0])}</span>
          <span className="text-slate-300">{clock(at)}</span>
          <span>{clock(view[1])}</span>
        </div>
      </div>

      <div className="flex flex-wrap items-center gap-x-4 gap-y-2">
        <button
          type="button"
          disabled={!stream || failed}
          onClick={() => (playing ? pause() : play())}
          className="tk-btn-accent h-8 px-3.5 rounded-lg text-xs flex items-center gap-1.5 cursor-pointer disabled:opacity-50"
        >
          {playing ? <Pause className="w-3.5 h-3.5" /> : <Play className="w-3.5 h-3.5" />}
          <span>{playing ? tx("Pause", "Duraklat") : tx("Play the clip", "Klibi oynat")}</span>
        </button>
        <TimeBox label={tx("Start", "Baş")} value={from} onSet={setFrom} onHere={() => setFrom(at)} />
        <TimeBox label={tx("End", "Son")} value={to} onSet={setTo} onHere={() => setTo(at)} />
        <span className="text-xs text-slate-300">
          {tx("Length", "Uzunluk")} <b className="font-mono text-white">{clock(to - from)}</b>
        </span>
        <div className="flex gap-1 ml-auto">
          <button
            type="button"
            onClick={() => setView([0, duration])}
            className={`h-8 px-2.5 rounded-lg text-[11px] cursor-pointer ${zoomed ? "tk-chip" : "tk-chip-active"}`}
          >
            {tx("Whole video", "Tüm video")}
          </button>
          <button
            type="button"
            onClick={closeUp}
            title={tx("Shows only the chosen part, for finer cuts", "Daha ince kesim için yalnızca seçili kısmı gösterir")}
            className={`h-8 px-2.5 rounded-lg text-[11px] cursor-pointer ${zoomed ? "tk-chip-active" : "tk-chip"}`}
          >
            {tx("Zoom in on the clip", "Klibe yaklaş")}
          </button>
        </div>
      </div>
      <p className="text-[11px] text-slate-500">
        {tx("Drag both ends of the timeline to shorten it, or hold the middle to move it. Only the chosen part is downloaded.", "Zaman çizgisinin iki ucunu sürükleyerek kısalt ya da ortasından tutup kaydır. Yalnızca seçtiğin kısım indirilir.")}
      </p>
    </div>
  );
};

/** "1:05–1:12" for the title of a clip. */
export const clipLabel = ([from, to]: ClipRange) => [from, to].map((t) => (t % 1 ? clock(t) : formatDuration(t))).join("–");
