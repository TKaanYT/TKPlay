import React, { useCallback, useEffect, useMemo, useRef, useState } from "react";
import {
  Bookmark,
  ChevronUp,
  Compass,
  Film,
  Globe,
  Headphones,
  ListVideo,
  Loader2,
  Maximize2,
  PanelRightClose,
  PanelRightOpen,
  Pause,
  PictureInPicture2,
  Play,
  RefreshCw,
  Repeat,
  RotateCcw,
  RotateCw,
  Save,
  Search,
  Shuffle,
  SkipBack,
  SkipForward,
  Sparkles,
  Subtitles,
  Trash2,
  Volume2,
  VolumeX,
  X,
} from "lucide-react";
import { listen } from "@tauri-apps/api/event";
import { GrowingList } from "./GrowingList";
import { api } from "../api";
import type { OnlinePlaylist, PlayerTrack, SearchResult, TrackLyrics } from "../types";
import { formatDuration, isLikelyUrl, isSongListUrl, matchesSearch, normalizeUrl } from "../utils";

// The player preferences survive closing the app (volume, mute, speed, loop, shuffle, subtitles, mode).
const PLAYER_PREFS_KEY = "tkplay.player.prefs.v1";
interface PlayerPrefs {
  volume: number;
  muted: boolean;
  playbackRate: number;
  loop: boolean;
  shuffle: boolean;
  showCaptions: boolean;
  playerMode: "video" | "audio" | "browser";
}
const DEFAULT_PLAYER_PREFS: PlayerPrefs = {
  volume: 0.9,
  muted: false,
  playbackRate: 1,
  loop: false,
  shuffle: false,
  showCaptions: true,
  playerMode: "audio",
};
export function loadPlayerPrefs(): PlayerPrefs {
  try {
    const raw = localStorage.getItem(PLAYER_PREFS_KEY);
    if (!raw) return DEFAULT_PLAYER_PREFS;
    const p = { ...DEFAULT_PLAYER_PREFS, ...JSON.parse(raw) } as PlayerPrefs;
    const vol = Number(p.volume);
    const rate = Number(p.playbackRate);
    return {
      volume: Number.isFinite(vol) ? Math.min(1, Math.max(0, vol)) : DEFAULT_PLAYER_PREFS.volume,
      muted: Boolean(p.muted),
      playbackRate: Number.isFinite(rate) && rate >= 0.25 && rate <= 4 ? rate : 1,
      loop: Boolean(p.loop),
      shuffle: Boolean(p.shuffle),
      showCaptions: p.showCaptions !== false,
      playerMode:
        p.playerMode === "video" || p.playerMode === "browser" ? p.playerMode : "audio",
    };
  } catch {
    return DEFAULT_PLAYER_PREFS;
  }
}
import { MagicCircleRing } from "./TempestCrest";
import { tx } from "../i18n";
import { VolumeBox } from "./VolumeBox";

type SinkMediaEl = HTMLMediaElement & { setSinkId?: (id: string) => Promise<void> };

interface MediaTheaterProps {
  visible: boolean;
  showThumbnail: boolean;
  remoteEnabled?: boolean;
  audioOutputDeviceId?: string;
  audioOutputLabel?: string;
  track: PlayerTrack | null;
  queue: PlayerTrack[];
  onlinePlaylists: OnlinePlaylist[];
  loadingStream: boolean;
  shuffle: boolean;
  onToggleShuffle: () => void;
  sidebarCollapsed?: boolean;
  onSelectTrack: (track: PlayerTrack) => void;
  onNext: () => void;
  onPrev: () => void;
  onPlayUrlInPlayer: (url: string, mode: "video" | "audio", preferredHeight?: number) => Promise<void>;
  onLoadPlaylistInPlayer: (url: string, mode: "video" | "audio", saveToDb?: boolean) => Promise<void>;
  onDeleteOnlinePlaylist: (id: string) => Promise<void>;
  onChangeOnlineQuality: (height: number) => Promise<void>;
  onSwitchOnlineMode: (mode: "video" | "audio") => Promise<void>;
  onOpenInBrowser: (urlOrQuery: string) => void;
  onOpenFullPlayer: () => void;
  onNotify: (kind: "info" | "success" | "error", title: string, message: string) => void;
}

export const MediaTheater: React.FC<MediaTheaterProps> = ({
  visible,
  showThumbnail,
  audioOutputDeviceId = "",
  audioOutputLabel = "",
  remoteEnabled = false,
  track,
  queue,
  onlinePlaylists,
  loadingStream,
  shuffle,
  onToggleShuffle,
  sidebarCollapsed = false,
  onSelectTrack,
  onNext,
  onPrev,
  onPlayUrlInPlayer,
  onLoadPlaylistInPlayer,
  onDeleteOnlinePlaylist,
  onChangeOnlineQuality,
  onSwitchOnlineMode,
  onOpenInBrowser,
  onOpenFullPlayer,
  onNotify,
}) => {
  const videoRef = useRef<HTMLVideoElement | null>(null);
  const syncedAudioRef = useRef<HTMLAudioElement | null>(null);
  const stageRef = useRef<HTMLDivElement | null>(null);

  const [playerInput, setPlayerInput] = useState("");
  const initialPrefs = useMemo(loadPlayerPrefs, []);
  const [playerMode, setPlayerMode] = useState<"video" | "audio" | "browser">(
    initialPrefs.playerMode
  );
  const [searching, setSearching] = useState(false);
  const [inlineResults, setInlineResults] = useState<SearchResult[]>([]);

  const [isPlaying, setIsPlaying] = useState(false);
  const [currentTime, setCurrentTime] = useState(0);
  const [duration, setDuration] = useState(0);
  const [volume, setVolume] = useState(initialPrefs.volume);
  const [muted, setMuted] = useState(initialPrefs.muted);
  const [playbackRate, setPlaybackRate] = useState(initialPrefs.playbackRate);
  const [loop, setLoop] = useState(initialPrefs.loop);
  const [buffering, setBuffering] = useState(false);
  const [coverError, setCoverError] = useState(false);

  // Synced Lyrics & Subtitles state (auto-loads local sidecar or directly from internet!)
  const [showCaptions, setShowCaptions] = useState(initialPrefs.showCaptions);
  const [queueSearch, setQueueSearch] = useState("");
  const [sideTab, setSideTab] = useState<"queue" | "lyrics">("queue");
  const [showSidePanel, setShowSidePanel] = useState<boolean>(queue.length > 1);
  const prevQueueLenRef = useRef<number>(queue.length);

  useEffect(() => {
    const prev = prevQueueLenRef.current;
    prevQueueLenRef.current = queue.length;
    if (queue.length > 1 && prev <= 1) {
      setShowSidePanel(true);
    } else if (queue.length <= 1 && prev > 1) {
      setShowSidePanel(false);
    }
  }, [queue.length]);
  const [lyrics, setLyrics] = useState<TrackLyrics | null>(null);
  const [lyricsLoading, setLyricsLoading] = useState(false);
  const [lyricsError, setLyricsError] = useState<string | null>(null);
  const [customLyricsQuery, setCustomLyricsQuery] = useState("");
  const activeCueRef = useRef<HTMLButtonElement | null>(null);

  const hasSplitAudio = Boolean(track?.audioProxyUrl && track.mediaType === "video");
  const effectiveCover = showThumbnail && track?.thumbnail && !coverError ? track.thumbnail : null;

  useEffect(() => {
    setCoverError(false);
  }, [track?.id, track?.thumbnail]);

  const lyricsSeqRef = useRef(0);
  const loadLyricsForTrack = useCallback(
    async (target: PlayerTrack, forceOnline = false, customQuery?: string) => {
      // An old answer that arrives late must not overwrite the lyrics of the new track.
      const seq = ++lyricsSeqRef.current;
      const isLatest = () => seq === lyricsSeqRef.current;
      setLyricsLoading(true);
      setLyricsError(null);
      try {
        const res = await api.fetchTrackLyrics({
          filePath: target.filePath || null,
          sourceUrl: target.sourceUrl || null,
          title: target.title,
          artist: target.uploader,
          duration: target.duration || null,
          forceOnline,
          customQuery: customQuery?.trim() || null,
        });
        if (isLatest()) setLyrics(res);
      } catch (err) {
        if (isLatest()) {
          setLyrics(null);
          setLyricsError(String(err));
        }
      } finally {
        if (isLatest()) setLyricsLoading(false);
      }
    },
    []
  );

  // Automatically fetch local sidecar or internet synced lyrics when track changes
  useEffect(() => {
    if (!track) {
      setLyrics(null);
      setLyricsError(null);
      return;
    }
    lyricsSeqRef.current++;
    setLyrics(null);
    setLyricsError(null);
    setLyricsLoading(false);
    setCustomLyricsQuery("");
    if (showCaptions || sideTab === "lyrics") {
      loadLyricsForTrack(track, false);
    }
  }, [track?.id]);

  const activeCueIndex = useMemo(() => {
    if (!lyrics || !lyrics.synced || lyrics.cues.length === 0) return -1;
    let idx = -1;
    for (let i = 0; i < lyrics.cues.length; i++) {
      if (lyrics.cues[i].startSec <= currentTime + 0.12) {
        idx = i;
      } else {
        break;
      }
    }
    return idx;
  }, [lyrics, currentTime]);

  const activeCue =
    activeCueIndex >= 0 && lyrics ? lyrics.cues[activeCueIndex] : null;
  const activeCaptionCue =
    activeCue && (activeCue.endSec == null || currentTime <= activeCue.endSec + 0.15)
      ? activeCue
      : null;

  useEffect(() => {
    if (sideTab === "lyrics" && activeCueRef.current) {
      activeCueRef.current.scrollIntoView({ behavior: "smooth", block: "center" });
    }
  }, [activeCueIndex, sideTab]);

  const handleSaveSidecarLyrics = async () => {
    if (!track?.filePath || !lyrics?.rawLrc) return;
    try {
      const saved = await api.saveTrackLyricsSidecar(track.filePath, lyrics.rawLrc);
      setLyrics((prev) => (prev ? { ...prev, source: "local", savedPath: saved } : prev));
      onNotify("success", tx("Subtitles Saved", "Altyazı Kaydedildi"), tx(`Saved next to the music: ${saved}`, `Müziğin yanına kaydedildi: ${saved}`));
    } catch (err) {
      onNotify("error", tx("Couldn't Save", "Kaydedilemedi"), String(err));
    }
  };

  // Publish playing song title, artist & cover art to Windows Media Controls
  useEffect(() => {
    if (!track || !("mediaSession" in navigator)) return;
    try {
      navigator.mediaSession.metadata = new MediaMetadata({
        title: track.title,
        artist: track.uploader,
        artwork: effectiveCover ? [{ src: effectiveCover }] : [],
      });
    } catch {
      // ignore
    }
  }, [track?.title, track?.uploader, effectiveCover]);

  const [activeOutputLabel, setActiveOutputLabel] = useState("");

  const applyAudioSink = useCallback(async () => {
    const v = videoRef.current as SinkMediaEl | null;
    const a = syncedAudioRef.current as SinkMediaEl | null;
    const wantedId = audioOutputDeviceId.trim();
    const wantedLabel = audioOutputLabel.trim();

    let targetId = "";
    let resolvedLabel = "";

    if (wantedId || wantedLabel) {
      targetId = wantedId;
      resolvedLabel = wantedLabel;
      try {
        const all = await navigator.mediaDevices?.enumerateDevices?.();
        if (all) {
          const outputs = all.filter((d) => d.kind === "audiooutput");
          const byId = wantedId ? outputs.find((d) => d.deviceId === wantedId) : undefined;
          const byLabel = !byId && wantedLabel ? outputs.find((d) => d.label === wantedLabel) : undefined;
          const match = byId || byLabel;
          if (match) {
            targetId = match.deviceId;
            resolvedLabel = match.label || wantedLabel;
          }
        }
      } catch {
        // ignore enumeration errors and fall back to saved id
      }
    }

    setActiveOutputLabel(resolvedLabel);

    for (const el of [v, a]) {
      if (el && typeof el.setSinkId === "function") {
        try {
          await el.setSinkId(targetId);
        } catch {
          // ignore if device is temporarily unavailable
        }
      }
    }
  }, [audioOutputDeviceId, audioOutputLabel]);

  useEffect(() => {
    void applyAudioSink();
    const md = navigator.mediaDevices;
    if (!md) return;
    const onChange = () => void applyAudioSink();
    md.addEventListener?.("devicechange", onChange);
    return () => {
      md.removeEventListener?.("devicechange", onChange);
    };
  }, [applyAudioSink, track?.id, track?.proxyUrl, track?.audioProxyUrl]);

  useEffect(() => {
    const v = videoRef.current;
    const a = syncedAudioRef.current;
    if (!track || !v) return;

    setCurrentTime(0);
    setDuration(track.duration || 0);
    setBuffering(track.source === "online");

    v.src = track.proxyUrl;
    v.playbackRate = playbackRate;
    v.muted = hasSplitAudio ? true : muted;
    v.volume = volume;
    v.load();

    if (hasSplitAudio && a && track.audioProxyUrl) {
      a.src = track.audioProxyUrl;
      a.playbackRate = playbackRate;
      a.muted = muted;
      a.volume = volume;
      a.load();
    } else if (a) {
      a.pause();
      a.removeAttribute("src");
    }

    const startPlay = async () => {
      try {
        await v.play();
        if (hasSplitAudio && a) {
          a.currentTime = v.currentTime;
          await a.play();
        }
        setIsPlaying(true);
      } catch {
        setIsPlaying(false);
      }
    };
    startPlay();
  }, [track?.id, track?.proxyUrl, track?.audioProxyUrl]);

  // Save the preferences after a short delay (so dragging the volume slider doesn't write at every step).
  useEffect(() => {
    const id = window.setTimeout(() => {
      try {
        const prefs: PlayerPrefs = {
          volume,
          muted,
          playbackRate,
          loop,
          shuffle,
          showCaptions,
          playerMode,
        };
        localStorage.setItem(PLAYER_PREFS_KEY, JSON.stringify(prefs));
      } catch {
        // if storage isn't available, skip silently
      }
    }, 300);
    return () => window.clearTimeout(id);
  }, [volume, muted, playbackRate, loop, shuffle, showCaptions, playerMode]);

  const filteredQueue = useMemo(
    () =>
      queueSearch.trim()
        ? queue.filter((q) => matchesSearch(queueSearch, q.title, q.uploader))
        : queue,
    [queue, queueSearch]
  );

  useEffect(() => {
    const v = videoRef.current;
    const a = syncedAudioRef.current;
    if (v) {
      v.volume = volume;
      v.muted = hasSplitAudio ? true : muted;
      v.playbackRate = playbackRate;
    }
    if (a && hasSplitAudio) {
      a.volume = volume;
      a.muted = muted;
      a.playbackRate = playbackRate;
    }
  }, [volume, muted, playbackRate, hasSplitAudio]);

  const togglePlay = async () => {
    const v = videoRef.current;
    const a = syncedAudioRef.current;
    if (!v || !track) return;
    if (v.paused) {
      try {
        await v.play();
        if (hasSplitAudio && a) {
          a.currentTime = v.currentTime;
          await a.play();
        }
        setIsPlaying(true);
      } catch {
        setIsPlaying(false);
      }
    } else {
      v.pause();
      if (hasSplitAudio && a) a.pause();
      setIsPlaying(false);
    }
  };

  const handleSeek = (nextTime: number) => {
    const v = videoRef.current;
    const a = syncedAudioRef.current;
    if (!v) return;
    const clamped = Math.max(0, Math.min(duration || nextTime, nextTime));
    v.currentTime = clamped;
    if (hasSplitAudio && a) {
      a.currentTime = clamped;
    }
    setCurrentTime(clamped);
  };

  // ── Tek komut merkezi ────────────────────────────────────────────────────
  // The keyboard media keys (Windows media controls), the system tray menu and
  // the remote control on the phone all run the same commands from here.
  type PlayerCommand = {
    action:
      | "toggle"
      | "play"
      | "pause"
      | "next"
      | "prev"
      | "seek"
      | "seekRelative"
      | "volume"
      | "mute"
      | "playIndex"
      | "shuffle"
      | "loop";
    value?: number;
  };
  const commandCtxRef = useRef({
    togglePlay,
    onNext,
    onPrev,
    onSelectTrack,
    onToggleShuffle,
    handleSeek,
    isPlaying,
    currentTime,
    queue,
    shuffle,
  });
  commandCtxRef.current = {
    togglePlay,
    onNext,
    onPrev,
    onSelectTrack,
    onToggleShuffle,
    handleSeek,
    isPlaying,
    currentTime,
    queue,
    shuffle,
  };
  const runCommand = useCallback(async (cmd: PlayerCommand) => {
    const c = commandCtxRef.current;
    const v = typeof cmd.value === "number" && Number.isFinite(cmd.value) ? cmd.value : undefined;
    switch (cmd.action) {
      case "toggle":
        return c.togglePlay();
      case "play":
        if (!c.isPlaying) return c.togglePlay();
        return;
      case "pause":
        if (c.isPlaying) return c.togglePlay();
        return;
      case "next":
        return c.onNext();
      case "prev":
        // After the 3rd second of a song, "previous" first goes back to its start (the usual behavior).
        if (c.currentTime > 3) return c.handleSeek(0);
        return c.onPrev();
      case "seek":
        if (v !== undefined) c.handleSeek(Math.max(0, v));
        return;
      case "seekRelative":
        c.handleSeek(Math.max(0, c.currentTime + (v ?? 10)));
        return;
      case "volume":
        if (v !== undefined) {
          setMuted(false);
          setVolume(Math.min(1, Math.max(0, v)));
        }
        return;
      case "mute":
        setMuted((m) => (v === undefined ? !m : v > 0));
        return;
      case "playIndex":
        if (v !== undefined && c.queue[v]) c.onSelectTrack(c.queue[v]);
        return;
      case "shuffle":
        if (v === undefined || v > 0 !== c.shuffle) c.onToggleShuffle();
        return;
      case "loop":
        setLoop((l) => (v === undefined ? !l : v > 0));
        return;
    }
  }, []);

  // The clip editor is about to play: two sounds at once would be confusing.
  useEffect(() => {
    const quiet = () => void runCommand({ action: "pause" } as PlayerCommand);
    window.addEventListener("tk-preview-play", quiet);
    return () => window.removeEventListener("tk-preview-play", quiet);
  }, [runCommand]);

  // Commands from the system tray and the remote control.
  useEffect(() => {
    const unlisteners: (() => void)[] = [];
    let disposed = false;
    const reg = (p: Promise<() => void>) =>
      p
        .then((u) => (disposed ? u() : unlisteners.push(u)))
        .catch(() => {});
    reg(
      listen<string>("tray-media", (e) => {
        runCommand({ action: e.payload as PlayerCommand["action"] }).catch(() => {});
      })
    );
    reg(
      listen<PlayerCommand>("remote-command", (e) => {
        runCommand(e.payload).catch(() => {});
      })
    );
    return () => {
      disposed = true;
      unlisteners.forEach((u) => u());
    };
  }, [runCommand]);

  // The media keys on the keyboard (Play/Pause, Next, Previous) and the controls in the Windows
  // volume popup arrive here through the Media Session API.
  useEffect(() => {
    if (!("mediaSession" in navigator)) return;
    const ms = navigator.mediaSession;
    const handlers: [MediaSessionAction, MediaSessionActionHandler][] = [
      ["play", () => void runCommand({ action: "play" })],
      ["pause", () => void runCommand({ action: "pause" })],
      ["stop", () => void runCommand({ action: "pause" })],
      ["nexttrack", () => void runCommand({ action: "next" })],
      ["previoustrack", () => void runCommand({ action: "prev" })],
      [
        "seekforward",
        (d) => void runCommand({ action: "seekRelative", value: d.seekOffset || 10 }),
      ],
      [
        "seekbackward",
        (d) => void runCommand({ action: "seekRelative", value: -(d.seekOffset || 10) }),
      ],
      [
        "seekto",
        (d) => {
          if (typeof d.seekTime === "number") void runCommand({ action: "seek", value: d.seekTime });
        },
      ],
    ];
    for (const [action, handler] of handlers) {
      try {
        ms.setActionHandler(action, handler);
      } catch {
        // this action isn't supported
      }
    }
    return () => {
      for (const [action] of handlers) {
        try {
          ms.setActionHandler(action, null);
        } catch {
          // ignore
        }
      }
    };
  }, [runCommand]);

  useEffect(() => {
    if (!("mediaSession" in navigator)) return;
    navigator.mediaSession.playbackState = track ? (isPlaying ? "playing" : "paused") : "none";
  }, [isPlaying, track]);

  useEffect(() => {
    if (!("mediaSession" in navigator) || !duration || !Number.isFinite(duration)) return;
    try {
      navigator.mediaSession.setPositionState({
        duration,
        playbackRate,
        position: Math.min(Math.max(0, currentTime), duration),
      });
    } catch {
      // ignore
    }
  }, [Math.floor(currentTime), duration, playbackRate]);

  // Tells the backend the state of the playing track, for the remote control (phone).
  const lastRemotePushRef = useRef(0);
  const lastRemoteTrackRef = useRef<string | null>(null);
  useEffect(() => {
    if (!remoteEnabled) {
      lastRemoteTrackRef.current = null;
      return;
    }
    // Play/pause, track, volume and queue changes are sent at once; only the position
    // is sent at most once per second (the position doesn't change while paused, so
    // "paused" must always be sent right away).
    const now = Date.now();
    const signature = `${track?.id ?? ""}|${isPlaying}|${volume}|${muted}|${queue.length}|${shuffle}|${loop}|${duration}`;
    const important = lastRemoteTrackRef.current !== signature;
    if (!important && now - lastRemotePushRef.current < 1000) return;
    lastRemotePushRef.current = now;
    lastRemoteTrackRef.current = signature;
    const idx = track ? queue.findIndex((q) => q.id === track.id) : -1;
    api
      .remoteUpdateState({
        trackId: track?.id ?? null,
        title: track?.title ?? null,
        artist: track?.uploader ?? null,
        thumbnail: track?.thumbnail ?? null,
        filePath: track?.filePath ?? null,
        mediaType: track?.mediaType ?? null,
        isPlaying,
        position: currentTime,
        duration: duration || track?.duration || 0,
        volume,
        muted,
        shuffle,
        loop,
        queueIndex: idx,
        queue: queue.slice(0, 500).map((q) => ({
          id: q.id,
          title: q.title,
          artist: q.uploader,
          duration: q.duration ?? null,
        })),
      })
      .catch(() => {});
  }, [remoteEnabled, track, queue, isPlaying, currentTime, duration, volume, muted, shuffle, loop]);

  const handleFullscreen = () => {
    const target = stageRef.current || videoRef.current;
    if (!target) return;
    if (document.fullscreenElement) {
      document.exitFullscreen().catch(() => {});
    } else {
      target.requestFullscreen?.().catch(() => {});
    }
  };

  // Keyboard shortcuts when Player tab is visible
  useEffect(() => {
    if (!visible) return;
    const onKey = (e: KeyboardEvent) => {
      const tag = (e.target as HTMLElement)?.tagName?.toLowerCase();
      if (tag === "input" || tag === "textarea" || tag === "select") return;
      if (e.code === "Space") {
        e.preventDefault();
        togglePlay();
      } else if (e.code === "ArrowRight") {
        e.preventDefault();
        handleSeek(currentTime + 5);
      } else if (e.code === "ArrowLeft") {
        e.preventDefault();
        handleSeek(currentTime - 5);
      } else if (e.code === "ArrowUp") {
        e.preventDefault();
        setMuted(false);
        setVolume((v) => Math.min(1, Number((v + 0.1).toFixed(2))));
      } else if (e.code === "ArrowDown") {
        e.preventDefault();
        setVolume((v) => Math.max(0, Number((v - 0.1).toFixed(2))));
      } else if (e.key.toLowerCase() === "m") {
        setMuted((m) => !m);
      } else if (e.key.toLowerCase() === "f") {
        handleFullscreen();
      }
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [visible, currentTime, duration, track?.id]);

  const handleTimeUpdate = () => {
    const v = videoRef.current;
    const a = syncedAudioRef.current;
    if (!v) return;
    setCurrentTime(v.currentTime);
    if (!Number.isNaN(v.duration) && v.duration > 0) {
      setDuration(v.duration);
    }
    if (hasSplitAudio && a && !v.paused) {
      const drift = Math.abs(v.currentTime - a.currentTime);
      if (drift > 0.14) {
        a.currentTime = v.currentTime;
      }
      if (a.paused) {
        a.play().catch(() => {});
      }
    }
  };

  const handleEnded = () => {
    const v = videoRef.current;
    const a = syncedAudioRef.current;
    if (loop && v) {
      v.currentTime = 0;
      v.play().catch(() => {});
      if (hasSplitAudio && a) {
        a.currentTime = 0;
        a.play().catch(() => {});
      }
      return;
    }
    if (queue.length > 1) {
      onNext();
    } else {
      setIsPlaying(false);
    }
  };

  const handlePiP = async () => {
    const v = videoRef.current;
    if (!v || !("requestPictureInPicture" in v)) return;
    try {
      if (document.pictureInPictureElement) {
        await document.exitPictureInPicture();
      } else {
        await v.requestPictureInPicture();
      }
    } catch {
      // ignore
    }
  };

  const openInBrowserClean = (target: string) => {
    videoRef.current?.pause();
    syncedAudioRef.current?.pause();
    setIsPlaying(false);
    onOpenInBrowser(target);
  };

  const handlePlayerSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    const val = playerInput.trim();
    if (!val) return;
    if (playerMode === "browser") {
      setInlineResults([]);
      openInBrowserClean(val);
      return;
    }
    if (isLikelyUrl(val)) {
      setInlineResults([]);
      const clean = normalizeUrl(val);
      if (
        (clean.toLowerCase().includes("list=") && !clean.toLowerCase().includes("/watch")) ||
        clean.toLowerCase().includes("/playlist") ||
        clean.toLowerCase().includes("/sets/") ||
        isSongListUrl(clean)
      ) {
        await onLoadPlaylistInPlayer(clean, playerMode);
      } else {
        await onPlayUrlInPlayer(clean, playerMode);
      }
    } else {
      setSearching(true);
      try {
        const res = await api.searchMedia(val, 8);
        setInlineResults(res);
        if (res.length === 0) {
          onNotify("info", tx("No Results", "Sonuç Yok"), tx("No matching content to play was found.", "Oynatılacak eşleşen içerik bulunamadı."));
        }
      } catch (err) {
        onNotify("error", tx("Search Error", "Arama Hatası"), String(err));
      } finally {
        setSearching(false);
      }
    }
  };

  const isUrlInInput = isLikelyUrl(playerInput);

  return (
    <>
      <audio ref={syncedAudioRef} className="hidden" />

      <div className={visible ? "block space-y-5 pb-8" : "hidden"}>
        {/* Dedicated Player Link / Playlist / Search Input Bar */}
        <section className="tk-panel rounded-2xl p-3.5 space-y-3">
          <form onSubmit={handlePlayerSubmit} className="flex flex-col sm:flex-row gap-2">
            <div className="relative flex-1">
              <div className="absolute left-3.5 top-1/2 -translate-y-1/2" style={{ color: "var(--tk-primary)" }}>
                {isUrlInInput ? <Globe className="w-4 h-4" /> : <Search className="w-4 h-4" />}
              </div>
              <input
                type="text"
                value={playerInput}
                onChange={(e) => setPlayerInput(e.target.value)}
                placeholder={tx("Search, or paste a video, music or playlist link to play...", "Oynatıcıya video, müzik veya oynatma listesi linki yapıştır ya da ara...")}
                className="tk-input w-full h-10 pl-10 pr-4 rounded-xl text-sm"
              />
            </div>

            <div className="flex items-center gap-2 shrink-0">
              <div className="inline-flex p-0.5 rounded-xl bg-black/35 border border-white/10 text-xs h-10 items-center">
                <button
                  type="button"
                  onClick={() => setPlayerMode("audio")}
                  className={`px-3 h-8 rounded-lg font-medium flex items-center gap-1 cursor-pointer ${
                    playerMode === "audio" ? "tk-chip-active" : "text-slate-400 hover:text-white"
                  }`}
                >
                  <Headphones className="w-3.5 h-3.5" />
                  <span>{tx("Audio", "Ses")}</span>
                </button>
                <button
                  type="button"
                  onClick={() => setPlayerMode("video")}
                  className={`px-3 h-8 rounded-lg font-medium flex items-center gap-1 cursor-pointer ${
                    playerMode === "video" ? "tk-chip-active" : "text-slate-400 hover:text-white"
                  }`}
                >
                  <Film className="w-3.5 h-3.5" />
                  <span>Video</span>
                </button>
                <button
                  type="button"
                  onClick={() => setPlayerMode("browser")}
                  title={tx("Open in TKPlay's ad-free browser", "Doğrudan TKPlay'in reklamsız gömülü tarayıcısında aç")}
                  className={`px-3 h-8 rounded-lg font-medium flex items-center gap-1 cursor-pointer ${
                    playerMode === "browser" ? "tk-chip-active" : "text-slate-400 hover:text-white"
                  }`}
                >
                  <Compass className="w-3.5 h-3.5" />
                  <span>{tx("Browser", "Tarayıcı")}</span>
                </button>
              </div>

              <button
                type="submit"
                disabled={searching || loadingStream || !playerInput.trim()}
                className="tk-btn-primary h-10 px-4 rounded-xl text-xs flex items-center gap-1.5 cursor-pointer disabled:opacity-45"
              >
                {searching || loadingStream ? (
                  <Loader2 className="w-4 h-4 animate-spin" />
                ) : playerMode === "browser" ? (
                  <Compass className="w-3.5 h-3.5" />
                ) : (
                  <Play className="w-3.5 h-3.5 fill-current" />
                )}
                <span>
                  {playerMode === "browser" ? tx("Open in Browser", "Tarayıcıda Aç") : isUrlInInput ? tx("Play", "Oynat") : tx("Search", "Ara")}
                </span>
              </button>

              {playerMode !== "browser" && playerInput.trim() && (
                <button
                  type="button"
                  onClick={() => openInBrowserClean(playerInput.trim())}
                  title={tx("Open in the built-in browser right away", "Beklemeden doğrudan gömülü tarayıcıda aç")}
                  className="tk-btn-ghost h-10 px-3 rounded-xl text-xs flex items-center gap-1.5 cursor-pointer"
                >
                  <Compass className="w-3.5 h-3.5 text-cyan-300" />
                  <span>{tx("Open in Browser", "Tarayıcıda Aç")}</span>
                </button>
              )}

              {isUrlInInput && (
                <button
                  type="button"
                  onClick={() =>
                    onLoadPlaylistInPlayer(
                      normalizeUrl(playerInput),
                      playerMode === "video" ? "video" : "audio",
                      true
                    )
                  }
                  title={tx("Save the playlist to the app and listen without downloading", "Oynatma listesini indirmeden uygulamaya kaydet ve dinle")}
                  className="tk-btn-accent h-10 px-3.5 rounded-xl text-xs flex items-center gap-1.5 cursor-pointer"
                >
                  <Bookmark className="w-3.5 h-3.5" />
                  <span>{tx("Save Playlist", "Listeyi Kaydet")}</span>
                </button>
              )}
            </div>
          </form>

          {/* Saved Online Playlists Strip (Stream without downloading!) */}
          {onlinePlaylists.length > 0 && (
            <div className="pt-2 border-t border-white/[0.07] space-y-2">
              <p className="text-[11px] font-semibold text-slate-400">
                {tx("Your Saved Online Playlists (Listen Without Downloading)", "Kayıtlı Online Oynatma Listelerin (İndirmeden Dinle)")}
              </p>
              <div className="flex flex-wrap gap-2">
                {onlinePlaylists.map((pl) => (
                  <div
                    key={pl.id}
                    onClick={() =>
                      onLoadPlaylistInPlayer(
                        pl.url,
                        playerMode === "video" ? "video" : "audio",
                        false
                      )
                    }
                    className="tk-card rounded-xl px-3 py-1.5 flex items-center gap-2 cursor-pointer group"
                  >
                    <Play
                      className="w-3 h-3 fill-current shrink-0"
                      style={{ color: "var(--tk-primary)" }}
                    />
                    <span className="text-xs font-medium text-white max-w-44 truncate">
                      {pl.name}
                    </span>
                    <span className="text-[10px] text-slate-400">({pl.trackCount})</span>
                    <button
                      type="button"
                      onClick={(e) => {
                        e.stopPropagation();
                        onDeleteOnlinePlaylist(pl.id);
                      }}
                      className="p-0.5 text-slate-500 hover:text-rose-300 opacity-0 group-hover:opacity-100 cursor-pointer"
                    >
                      <Trash2 className="w-3 h-3" />
                    </button>
                  </div>
                ))}
              </div>
            </div>
          )}

          {/* Compact Inline Search Results for Player */}
          {inlineResults.length > 0 && (
            <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-4 gap-2.5 pt-2">
              {inlineResults.map((res) => (
                <div
                  key={res.id}
                  onClick={() => {
                    setInlineResults([]);
                    if (playerMode === "browser") {
                      openInBrowserClean(res.url);
                    } else {
                      onPlayUrlInPlayer(res.url, playerMode);
                    }
                  }}
                  className="tempest-card rounded-xl p-2 flex items-center gap-2.5 text-left cursor-pointer group"
                >
                  <div className="w-16 h-10 rounded-lg overflow-hidden bg-slate-950 shrink-0 relative">
                    {res.thumbnail && (
                      <img src={res.thumbnail} alt="" className="w-full h-full object-cover" />
                    )}
                    <div className="absolute inset-0 bg-slate-950/40 opacity-0 group-hover:opacity-100 flex items-center justify-center">
                      <Play className="w-4 h-4 text-cyan-300 fill-current" />
                    </div>
                  </div>
                  <div className="min-w-0 flex-1">
                    <p className="text-xs font-semibold text-white truncate">{res.title}</p>
                    <p className="text-[11px] text-slate-400 truncate">
                      {res.uploader} · {formatDuration(res.duration)}
                    </p>
                  </div>
                  <button
                    type="button"
                    onClick={(e) => {
                      e.stopPropagation();
                      openInBrowserClean(res.url);
                    }}
                    title={tx("Open in Browser", "Doğrudan Tarayıcıda Aç")}
                    className="p-1.5 rounded-lg text-slate-400 hover:text-cyan-300 hover:bg-white/10 shrink-0 cursor-pointer"
                  >
                    <Compass className="w-3.5 h-3.5" />
                  </button>
                </div>
              ))}
            </div>
          )}
        </section>

        {!track && !loadingStream ? (
          <div className="tempest-glass rounded-3xl p-12 text-center space-y-4">
            <div className="relative w-28 h-28 mx-auto flex items-center justify-center">
              <MagicCircleRing size={112} className="magic-spin absolute inset-0" />
              <Play className="w-10 h-10 text-cyan-300 fill-current ml-1" />
            </div>
            <h2 className="text-xl font-bold text-white">{tx("TKPlay Video & Music Player", "TKPlay Video & Müzik Oynatıcı")}</h2>
            <p className="text-sm text-slate-400 max-w-md mx-auto">
              {tx("Paste a video or playlist link in the bar above, or play your downloads from the Library.", "Yukarıdaki oynatıcı çubuğuna video/oynatma listesi linki yapıştırabilir veya Kütüphanendeki indirilen medyaları buradan oynatabilirsin.")}
            </p>
          </div>
        ) : (
          <div className={showSidePanel ? "grid grid-cols-1 xl:grid-cols-3 gap-5" : "grid grid-cols-1 gap-5"}>
            {/* Main Video / Audio Stage */}
            <div className={showSidePanel ? "xl:col-span-2 space-y-4" : "space-y-4"}>
              <div
                ref={stageRef}
                className="tempest-glass rounded-3xl overflow-hidden border-cyan-400/30 relative bg-[#030712]"
              >
                <div
                  className={`relative aspect-video w-full flex items-center justify-center bg-slate-950 overflow-hidden ${
                    !showSidePanel && track?.mediaType === "video" ? "max-h-[76vh]" : ""
                  }`}
                >
                  <video
                    ref={videoRef}
                    playsInline
                    preload="auto"
                    onClick={togglePlay}
                    onTimeUpdate={handleTimeUpdate}
                    onLoadedData={() => setBuffering(false)}
                    onCanPlay={() => setBuffering(false)}
                    onCanPlayThrough={() => setBuffering(false)}
                    onWaiting={() => {
                      setBuffering(true);
                      // The separate sound channel must not run ahead of the picture; it continues when the picture flows again.
                      syncedAudioRef.current?.pause();
                    }}
                    onPlaying={() => {
                      setBuffering(false);
                      setIsPlaying(true);
                    }}
                    onPause={() => {
                      setIsPlaying(false);
                      syncedAudioRef.current?.pause();
                    }}
                    onError={() => {
                      setBuffering(false);
                      setIsPlaying(false);
                      if (track?.proxyUrl) {
                        onNotify(
                          "error",
                          tx("Couldn't Play Track", "Parça Çalınamadı"),
                          track.source === "local"
                            ? tx(`"${track.title}" wasn't found or the player doesn't support its format.`, `"${track.title}" bulunamadı ya da biçimi oynatıcıda desteklenmiyor.`)
                            : tx(`Couldn't open the stream of "${track.title}". Try choosing the track again.`, `"${track.title}" akışı açılamadı. Parçayı yeniden seçmeyi dene.`)
                        );
                      }
                    }}
                    onEnded={handleEnded}
                    className={`w-full h-full object-contain cursor-pointer ${
                      track?.mediaType === "audio"
                        ? "opacity-0 absolute inset-0 pointer-events-none"
                        : ""
                    }`}
                  />

                  {track?.mediaType === "audio" && (
                    <div
                      onClick={togglePlay}
                      className="relative z-10 w-full h-full flex flex-col items-center justify-center p-6 cursor-pointer overflow-hidden"
                    >
                      {effectiveCover && (
                        <img
                          src={effectiveCover}
                          alt=""
                          onError={() => setCoverError(true)}
                          className="absolute inset-0 w-full h-full object-cover opacity-25 blur-2xl scale-110"
                        />
                      )}

                      {effectiveCover ? (
                        <div className="relative z-10 flex flex-col sm:flex-row items-center gap-5 max-w-2xl px-4">
                          <div className="relative shrink-0">
                            <div className="w-44 h-44 sm:w-52 sm:h-52 rounded-2xl overflow-hidden border border-white/25 shadow-[0_18px_50px_rgba(0,0,0,0.75)] bg-slate-900">
                              <img
                                src={effectiveCover}
                                alt={track.title}
                                onError={() => setCoverError(true)}
                                className="w-full h-full object-cover"
                              />
                            </div>
                          </div>
                          <div className="text-center sm:text-left min-w-0 space-y-2">
                            <p className="text-[11px] font-semibold uppercase tracking-widest text-cyan-300">
                              {tx("Now Playing", "Şu An Çalıyor")}
                            </p>
                            <h3 className="text-lg sm:text-xl font-bold text-white line-clamp-2 drop-shadow">
                              {track.title}
                            </h3>
                            <p className="text-xs text-slate-300 truncate">{track.uploader}</p>
                            <div className="flex items-end justify-center sm:justify-start gap-1.5 h-7 pt-1">
                              {[0, 1, 2, 3, 4, 5, 6, 7, 8].map((i) => (
                                <span
                                  key={i}
                                  className={`w-1.5 rounded-full bg-gradient-to-t from-cyan-500 via-sky-300 to-amber-300 ${
                                    isPlaying ? "eq-bar" : "h-1.5 opacity-40"
                                  }`}
                                  style={{
                                    height: isPlaying ? `${16 + ((i * 7) % 14)}px` : "5px",
                                    animationDelay: `${i * 0.11}s`,
                                  }}
                                />
                              ))}
                            </div>
                          </div>
                        </div>
                      ) : (
                        <>
                          <div className="relative flex items-center justify-center">
                            <MagicCircleRing
                              size={210}
                              className={isPlaying ? "magic-spin opacity-85" : "opacity-35"}
                            />
                            <div className="w-36 h-36 rounded-full overflow-hidden border-2 border-cyan-300/70 shadow-[0_0_40px_rgba(34,211,238,0.45)] absolute bg-gradient-to-br from-cyan-500/30 to-blue-900/60 flex items-center justify-center">
                              <Headphones className="w-12 h-12 text-cyan-200" />
                            </div>
                          </div>

                          <div className="flex items-end gap-1.5 h-8 mt-5 relative z-10">
                            {[0, 1, 2, 3, 4, 5, 6, 7, 8].map((i) => (
                              <span
                                key={i}
                                className={`w-1.5 rounded-full bg-gradient-to-t from-cyan-500 via-sky-300 to-amber-300 ${
                                  isPlaying ? "eq-bar" : "h-1.5 opacity-40"
                                }`}
                                style={{
                                  height: isPlaying ? `${18 + ((i * 7) % 16)}px` : "5px",
                                  animationDelay: `${i * 0.11}s`,
                                }}
                              />
                            ))}
                          </div>
                        </>
                      )}
                    </div>
                  )}

                  {(loadingStream || buffering) && (
                    <div className="absolute inset-0 bg-slate-950/60 backdrop-blur-xs flex flex-col items-center justify-center gap-2.5 z-20 pointer-events-none">
                      <Loader2 className="w-9 h-9 text-cyan-400 animate-spin" />
                      <span className="text-xs font-medium text-cyan-200">
                        {loadingStream
                          ? tx("Ciel is preparing the stream...", "Ciel akış bağlantısını hazırlıyor...")
                          : tx("Buffering...", "Tamponlanıyor...")}
                      </span>
                      {track?.sourceUrl && (
                        <button
                          type="button"
                          onClick={() => openInBrowserClean(track.sourceUrl)}
                          className="pointer-events-auto tk-btn-ghost h-8 px-3 rounded-lg text-xs flex items-center gap-1.5 cursor-pointer"
                        >
                          <Compass className="w-3.5 h-3.5 text-cyan-300" />
                          <span>{tx("Open Ad-Free in Browser", "Tarayıcıda Reklamsız Aç")}</span>
                        </button>
                      )}
                    </div>
                  )}

                  {track && (
                    <div className="absolute top-3 left-3 right-3 flex items-center justify-between pointer-events-none z-10">
                      <span className="px-3 py-1 rounded-full bg-slate-950/80 border border-cyan-400/35 text-[11px] font-semibold text-cyan-200 flex items-center gap-1.5">
                        <Sparkles className="w-3 h-3 text-amber-300" />
                        {track.source === "online" ? tx("Online Stream", "Çevrimiçi Akış") : tx("Offline Library", "Çevrimdışı Arşiv")} ·{" "}
                        {track.qualityLabel}
                        {activeOutputLabel ? tx(` · Output: ${activeOutputLabel}`, ` · Çıkış: ${activeOutputLabel}`) : ""}
                      </span>
                      {track.source === "online" && track.sourceUrl && (
                        <button
                          type="button"
                          onClick={() => openInBrowserClean(track.sourceUrl)}
                          title={tx("Open in the TKPlay browser", "Doğrudan TKPlay tarayıcısında aç")}
                          className="pointer-events-auto px-2.5 py-1 rounded-full bg-slate-950/85 border border-white/15 hover:border-cyan-400/50 text-[11px] font-medium text-cyan-200 flex items-center gap-1 cursor-pointer transition-colors"
                        >
                          <Compass className="w-3 h-3" />
                          <span>{tx("Open in Browser", "Tarayıcıda Aç")}</span>
                        </button>
                      )}
                    </div>
                  )}

                  {/* Live Synchronized Lyric / Subtitle Caption Overlay */}
                  {track && showCaptions && activeCaptionCue && (
                    <div className="absolute bottom-3 left-4 right-4 flex justify-center pointer-events-none z-20">
                      <div className="px-4 py-1.5 rounded-xl bg-black/75 backdrop-blur-md border border-white/15 text-center max-w-2xl shadow-lg">
                        <p className="text-sm sm:text-base font-semibold text-white leading-snug">
                          {activeCaptionCue.text}
                        </p>
                      </div>
                    </div>
                  )}
                </div>

                {/* Controls */}
                {track && (
                  <div className="p-4 bg-[#060e1f]/95 border-t border-cyan-500/20 space-y-3">
                    <div className="flex items-center gap-3">
                      <span className="text-[11px] font-mono text-cyan-200 w-11 text-right">
                        {formatDuration(currentTime)}
                      </span>
                      <input
                        type="range"
                        min={0}
                        max={duration || 100}
                        step={0.25}
                        value={Math.min(currentTime, duration || 100)}
                        onChange={(e) => handleSeek(Number(e.target.value))}
                        className="flex-1 tempest-range"
                      />
                      <span className="text-[11px] font-mono text-slate-400 w-11">
                        {formatDuration(duration)}
                      </span>
                    </div>

                    <div className="flex flex-wrap items-center justify-between gap-3">
                      <div className="flex items-center gap-1.5">
                        <button
                          type="button"
                          onClick={onToggleShuffle}
                          title={tx("Shuffle", "Karıştır")}
                          aria-pressed={shuffle}
                          className={`p-2 rounded-xl cursor-pointer transition-colors ${
                            shuffle ? "bg-cyan-500/25 text-cyan-300" : "text-slate-400 hover:text-white"
                          }`}
                        >
                          <Shuffle className="w-4 h-4" />
                        </button>
                        <button
                          type="button"
                          onClick={onPrev}
                          title={tx("Previous", "Önceki")}
                          className="p-2 rounded-xl text-slate-300 hover:text-white hover:bg-slate-800/70 cursor-pointer"
                        >
                          <SkipBack className="w-4 h-4" />
                        </button>
                        <button
                          type="button"
                          onClick={() => handleSeek(currentTime - 10)}
                          title={tx("-10 s", "-10 sn")}
                          className="p-2 rounded-xl text-slate-300 hover:text-cyan-200 hover:bg-slate-800/70 cursor-pointer"
                        >
                          <RotateCcw className="w-4 h-4" />
                        </button>
                        <button
                          type="button"
                          onClick={togglePlay}
                          className="rimuru-btn w-11 h-11 rounded-2xl flex items-center justify-center text-white cursor-pointer"
                        >
                          {isPlaying ? (
                            <Pause className="w-5 h-5 fill-current" />
                          ) : (
                            <Play className="w-5 h-5 fill-current ml-0.5" />
                          )}
                        </button>
                        <button
                          type="button"
                          onClick={() => handleSeek(currentTime + 10)}
                          title={tx("+10 s", "+10 sn")}
                          className="p-2 rounded-xl text-slate-300 hover:text-cyan-200 hover:bg-slate-800/70 cursor-pointer"
                        >
                          <RotateCw className="w-4 h-4" />
                        </button>
                        <button
                          type="button"
                          onClick={onNext}
                          title={tx("Next", "Sonraki")}
                          className="p-2 rounded-xl text-slate-300 hover:text-white hover:bg-slate-800/70 cursor-pointer"
                        >
                          <SkipForward className="w-4 h-4" />
                        </button>
                        <button
                          type="button"
                          onClick={() => setLoop((l) => !l)}
                          title={tx("Repeat", "Tekrarla")}
                          className={`p-2 rounded-xl cursor-pointer transition-colors ${
                            loop ? "bg-amber-400/20 text-amber-300" : "text-slate-400 hover:text-white"
                          }`}
                        >
                          <Repeat className="w-4 h-4" />
                        </button>
                      </div>

                      <div className="flex flex-wrap items-center gap-2.5">
                        <div className="flex items-center gap-1.5">
                          <button
                            type="button"
                            onClick={() => setMuted((m) => !m)}
                            className="p-1.5 text-slate-300 hover:text-cyan-300 cursor-pointer"
                          >
                            {muted || volume === 0 ? (
                              <VolumeX className="w-4 h-4 text-rose-400" />
                            ) : (
                              <Volume2 className="w-4 h-4" />
                            )}
                          </button>
                          <input
                            type="range"
                            min={0}
                            max={1}
                            step={0.01}
                            value={muted ? 0 : volume}
                            onChange={(e) => {
                              setMuted(false);
                              setVolume(Number(e.target.value));
                            }}
                            className="w-20 tempest-range"
                          />
                          <VolumeBox
                            volume={muted ? 0 : volume}
                            onChange={(v) => {
                              setMuted(false);
                              setVolume(v);
                            }}
                          />
                        </div>

                        <select
                          value={playbackRate}
                          onChange={(e) => setPlaybackRate(Number(e.target.value))}
                          title={tx("Playback Speed", "Oynatma Hızı")}
                          className="h-8 px-2 rounded-lg bg-slate-900 border border-cyan-500/25 text-xs text-cyan-200 outline-none cursor-pointer"
                        >
                          {[0.5, 0.75, 1, 1.25, 1.5, 1.75, 2].map((r) => (
                            <option key={r} value={r}>
                              {r}x
                            </option>
                          ))}
                        </select>

                        {track.source === "online" &&
                          track.availableQualities &&
                          track.availableQualities.length > 0 && (
                            <select
                              value={
                                track.mediaType === "video"
                                  ? track.qualityLabel.replace("p", "")
                                  : ""
                              }
                              onChange={(e) => {
                                const h = Number(e.target.value);
                                if (h > 0) onChangeOnlineQuality(h);
                              }}
                              title={tx("Choose Video Resolution", "Video Çözünürlüğü Seç")}
                              className="h-8 px-2 rounded-lg bg-slate-900 border border-amber-400/35 text-xs text-amber-200 outline-none cursor-pointer"
                            >
                              {track.mediaType === "audio" && (
                                <option value="">{tx("Video Quality...", "Video Kalitesi...")}</option>
                              )}
                              {track.availableQualities.map((q) => (
                                <option key={q.height} value={q.height}>
                                  {q.qualityLabel}
                                </option>
                              ))}
                            </select>
                          )}

                        <button
                          type="button"
                          onClick={() => {
                            const next = !showCaptions;
                            setShowCaptions(next);
                            if (next) {
                              setSideTab("lyrics");
                              setShowSidePanel(true);
                              if (track && !lyrics && !lyricsLoading) {
                                loadLyricsForTrack(track, false);
                              }
                            }
                          }}
                          title={tx("Show Lyrics / Subtitles", "Şarkı Sözleri / Altyazı Göster")}
                          className={`h-8 px-2.5 rounded-lg border text-xs flex items-center gap-1 cursor-pointer transition-colors ${
                            showCaptions
                              ? "bg-amber-400/20 border-amber-400/45 text-amber-200"
                              : "bg-slate-900 border-white/10 text-slate-400 hover:text-white"
                          }`}
                        >
                          <Subtitles className="w-3.5 h-3.5" />
                          <span>{tx("Lyrics", "Sözler")}</span>
                        </button>

                        <button
                          type="button"
                          onClick={() => setShowSidePanel((v) => !v)}
                          title={showSidePanel ? tx("Hide the Queue Panel", "Sağ Sıra Panelini Küçült") : tx("Show the Queue & Lyrics Panel", "Sağ Sıra & Sözler Panelini Aç")}
                          className={`h-8 px-2.5 rounded-lg border text-xs flex items-center gap-1 cursor-pointer transition-colors ${
                            showSidePanel
                              ? "bg-cyan-500/20 border-cyan-400/45 text-cyan-200"
                              : "bg-slate-900 border-white/10 text-slate-400 hover:text-white"
                          }`}
                        >
                          {showSidePanel ? (
                            <PanelRightClose className="w-3.5 h-3.5" />
                          ) : (
                            <PanelRightOpen className="w-3.5 h-3.5" />
                          )}
                          <span>{tx("Queue (", "Sıra (")}{queue.length})</span>
                        </button>

                        {track.source === "online" && (
                          <button
                            type="button"
                            onClick={() =>
                              onSwitchOnlineMode(track.mediaType === "video" ? "audio" : "video")
                            }
                            title={
                              track.mediaType === "video"
                                ? tx("Switch to audio only", "Sadece Ses moduna geç")
                                : tx("Switch to video (starts fast in the lowest quality)", "Videoya geç (en düşük kalitede hızlı açılır)")
                            }
                            className="h-8 px-2.5 rounded-lg bg-cyan-500/15 hover:bg-cyan-500/25 border border-cyan-400/30 text-xs text-cyan-200 flex items-center gap-1 cursor-pointer"
                          >
                            {track.mediaType === "video" ? (
                              <>
                                <Headphones className="w-3.5 h-3.5" />
                                <span>{tx("Audio Only", "Sese Geç")}</span>
                              </>
                            ) : (
                              <>
                                <Film className="w-3.5 h-3.5" />
                                <span>{tx("Show Video", "Videoya Geç")}</span>
                              </>
                            )}
                          </button>
                        )}

                        {track.mediaType === "video" && (
                          <>
                            <button
                              type="button"
                              onClick={handlePiP}
                              title={tx("Picture in Picture (PiP)", "Resim İçinde Resim (PiP)")}
                              className="p-1.5 rounded-lg bg-slate-900 hover:bg-cyan-500/20 text-slate-300 hover:text-cyan-200 cursor-pointer"
                            >
                              <PictureInPicture2 className="w-4 h-4" />
                            </button>
                            <button
                              type="button"
                              onClick={handleFullscreen}
                              title={tx("Full Screen (F)", "Tam Ekran (F)")}
                              className="p-1.5 rounded-lg bg-slate-900 hover:bg-cyan-500/20 text-slate-300 hover:text-cyan-200 cursor-pointer"
                            >
                              <Maximize2 className="w-4 h-4" />
                            </button>
                          </>
                        )}
                      </div>
                    </div>
                  </div>
                )}
              </div>

              {track && (
                <div className="tempest-glass rounded-2xl p-4 flex flex-wrap items-center justify-between gap-4">
                  <div className="min-w-0 flex-1">
                    <h2 className="text-lg font-bold text-white truncate">{track.title}</h2>
                    <p className="text-xs text-cyan-300 mt-0.5">{track.uploader}</p>
                  </div>
                  <span className="text-[11px] text-slate-400">
                    {tx("Shortcuts: Space (Play/Pause) · ←/→ (±5s) · F (Full Screen)", "Kısayollar: Boşluk (Oynat/Duraklat) · ←/→ (±5sn) · F (Tam Ekran)")}
                  </span>
                </div>
              )}
            </div>

            {/* Right Panel: Up Next Queue + Live Synced Lyrics / Subtitles */}
            {showSidePanel && (
            <div className="tempest-glass rounded-3xl p-4 flex flex-col max-h-[620px]">
              <div className="flex items-center gap-1.5 pb-3 border-b border-cyan-500/15">
                <button
                  type="button"
                  onClick={() => setSideTab("queue")}
                  className={`flex-1 h-8 rounded-xl text-xs font-semibold flex items-center justify-center gap-1.5 cursor-pointer transition-colors ${
                    sideTab === "queue"
                      ? "tk-chip-active text-white"
                      : "bg-white/[0.03] text-slate-400 hover:text-white"
                  }`}
                >
                  <ListVideo className="w-3.5 h-3.5" />
                  <span>{tx("Queue (", "Sıra (")}{queue.length})</span>
                </button>
                <button
                  type="button"
                  onClick={() => {
                    setSideTab("lyrics");
                    if (track && !lyrics && !lyricsLoading) {
                      loadLyricsForTrack(track, false);
                    }
                  }}
                  className={`flex-1 h-8 rounded-xl text-xs font-semibold flex items-center justify-center gap-1.5 cursor-pointer transition-colors ${
                    sideTab === "lyrics"
                      ? "tk-chip-active text-white"
                      : "bg-white/[0.03] text-slate-400 hover:text-white"
                  }`}
                >
                  <Subtitles className="w-3.5 h-3.5" />
                  <span>{tx("Lyrics / Subtitles", "Sözler / Altyazı")}</span>
                </button>
                <button
                  type="button"
                  onClick={() => setShowSidePanel(false)}
                  title={tx("Hide Right Panel", "Sağ Paneli Küçült")}
                  className="h-8 w-8 rounded-xl bg-white/[0.03] hover:bg-white/10 text-slate-400 hover:text-white flex items-center justify-center shrink-0 cursor-pointer"
                >
                  <PanelRightClose className="w-3.5 h-3.5" />
                </button>
              </div>

              {sideTab === "queue" ? (
                <div className="flex-1 flex flex-col min-h-0 mt-3 gap-2">
                  {queue.length > 0 && (
                    <div className="relative shrink-0">
                      <Search className="w-3.5 h-3.5 absolute left-2.5 top-1/2 -translate-y-1/2 text-slate-500 pointer-events-none" />
                      <input
                        type="text"
                        value={queueSearch}
                        onChange={(e) => setQueueSearch(e.target.value)}
                        onKeyDown={(e) => {
                          if (e.key === "Escape") setQueueSearch("");
                          if (e.key === "Enter" && filteredQueue.length > 0) {
                            onSelectTrack(filteredQueue[0]);
                          }
                        }}
                        placeholder={tx("Search songs in the list...", "Listede şarkı ara...")}
                        className="w-full h-8 pl-8 pr-8 rounded-xl bg-slate-950/60 border border-cyan-500/20 text-xs text-slate-200 placeholder:text-slate-500 outline-none focus:border-cyan-400/50"
                      />
                      {queueSearch && (
                        <button
                          type="button"
                          onClick={() => setQueueSearch("")}
                          title={tx("Clear search", "Aramayı temizle")}
                          className="absolute right-2 top-1/2 -translate-y-1/2 text-slate-400 hover:text-white cursor-pointer"
                        >
                          <X className="w-3.5 h-3.5" />
                        </button>
                      )}
                    </div>
                  )}
                  {queueSearch.trim() && (
                    <p className="text-[11px] text-slate-500 shrink-0">
                      {filteredQueue.length} / {queue.length}{tx(" tracks · the list goes on from the track you pick", " parça · seçtiğin parçadan sonra liste kaldığı yerden devam eder")}
                    </p>
                  )}
                <div className="flex-1 overflow-y-auto space-y-2 pr-1">
                  {queue.length === 0 ? (
                    <p className="text-xs text-slate-500 text-center py-8">
                      {tx("When you paste a playlist link or pick a track from the Library, the queue shows up here.", "Oynatıcıya bir oynatma listesi linki yapıştırdığında veya Kütüphaneden parça seçtiğinde sıra burada görünür.")}
                    </p>
                  ) : (
                    filteredQueue.length === 0 ? (
                    <p className="text-xs text-slate-500 text-center py-8">
                      "{queueSearch}{tx("\" matches no tracks.", "\" ile eşleşen parça yok.")}
                    </p>
                  ) : (
                    <GrowingList items={filteredQueue}>
                    {(qItem) => {
                      const active = track?.id === qItem.id;
                      return (
                        <div
                          key={qItem.id}
                          onClick={() => onSelectTrack(qItem)}
                          className={`p-2.5 rounded-xl flex items-center gap-2.5 cursor-pointer transition-all border ${
                            active
                              ? "bg-cyan-500/20 border-cyan-400/50"
                              : "bg-slate-950/50 border-transparent hover:border-cyan-500/25"
                          }`}
                        >
                          <div className="w-12 h-9 rounded-lg overflow-hidden bg-slate-900 shrink-0 flex items-center justify-center">
                            {showThumbnail && qItem.thumbnail ? (
                              <img
                                src={qItem.thumbnail}
                                alt=""
                                loading="lazy"
                                decoding="async"
                                onError={(e) => {
                                  e.currentTarget.style.display = "none";
                                }}
                                className="w-full h-full object-cover"
                              />
                            ) : (
                              <div className="w-full h-full flex items-center justify-center text-cyan-400/60">
                                <Headphones className="w-4 h-4" />
                              </div>
                            )}
                          </div>
                          <div className="flex-1 min-w-0">
                            <p
                              className={`text-xs font-semibold truncate ${
                                active ? "text-cyan-200" : "text-slate-200"
                              }`}
                            >
                              {qItem.title}
                            </p>
                            <p className="text-[11px] text-slate-400 truncate">{qItem.uploader}</p>
                          </div>
                        </div>
                      );
                    }}
                    </GrowingList>
                    )
                  )}
                </div>
                </div>
              ) : (
                <div className="flex-1 flex flex-col min-h-0 mt-3 gap-2.5">
                  {/* Fetch from internet directly / custom song query */}
                  <form
                    onSubmit={(e) => {
                      e.preventDefault();
                      if (track) loadLyricsForTrack(track, true, customLyricsQuery);
                    }}
                    className="flex gap-1.5 shrink-0"
                  >
                    <input
                      type="text"
                      value={customLyricsQuery}
                      onChange={(e) => setCustomLyricsQuery(e.target.value)}
                      placeholder={tx("Search lyrics online (empty = automatic)...", "İnternetten söz ara (boş = otomatik)...")}
                      className="tk-input flex-1 h-8 px-2.5 rounded-lg text-xs"
                    />
                    <button
                      type="submit"
                      disabled={!track || lyricsLoading}
                      title={tx("Get Synced Lyrics / Subtitles from the Internet", "İnternetten Senkron Söz / Altyazı Al")}
                      className="tk-btn-primary h-8 px-2.5 rounded-lg text-xs flex items-center gap-1 cursor-pointer disabled:opacity-50 shrink-0"
                    >
                      <RefreshCw className={`w-3.5 h-3.5 ${lyricsLoading ? "animate-spin" : ""}`} />
                      <span>{tx("Get Online", "İnternetten Al")}</span>
                    </button>
                  </form>

                  {/* Source badge & Save beside local song button */}
                  {lyrics && (
                    <div className="flex flex-wrap items-center justify-between gap-2 text-[11px] shrink-0">
                      <span className="px-2 py-0.5 rounded-md bg-white/[0.06] text-cyan-200 font-medium">
                        {lyrics.source === "local"
                          ? tx("Local File", "Yerel Dosya")
                          : lyrics.source === "lrclib"
                            ? tx("Internet (LRCLIB)", "İnternet (LRCLIB)")
                            : tx("YouTube Subtitles", "YouTube Altyazı")}{" "}
                        · {lyrics.language}
                      </span>

                      {track?.filePath && lyrics.source !== "local" && (
                        <button
                          type="button"
                          onClick={handleSaveSidecarLyrics}
                          className="tk-btn-accent h-6 px-2 rounded-md text-[11px] flex items-center gap-1 cursor-pointer"
                        >
                          <Save className="w-3 h-3" />
                          <span>{tx("Save Next to the Music (.lrc)", "Müziğin Yanına Kaydet (.lrc)")}</span>
                        </button>
                      )}
                    </div>
                  )}

                  {/* Synced Lyrics / Subtitles Scrollable List */}
                  <div className="flex-1 overflow-y-auto space-y-1 pr-1">
                    {lyricsLoading ? (
                      <div className="py-12 flex flex-col items-center justify-center gap-2 text-slate-400">
                        <Loader2 className="w-5 h-5 animate-spin text-cyan-400" />
                        <p className="text-xs">{tx("Getting subtitles / lyrics from the internet...", "İnternetten altyazı / sözler çekiliyor...")}</p>
                      </div>
                    ) : lyrics && lyrics.cues.length > 0 ? (
                      lyrics.cues.map((cue, idx) => {
                        const isActive = idx === activeCueIndex;
                        return (
                          <button
                            key={`${cue.startSec}-${idx}`}
                            ref={isActive ? activeCueRef : null}
                            type="button"
                            onClick={() => {
                              if (lyrics.synced) handleSeek(cue.startSec);
                            }}
                            className={`w-full text-left px-2.5 py-1.5 rounded-lg text-xs transition-all cursor-pointer flex items-start gap-2 ${
                              isActive
                                ? "bg-cyan-500/25 border border-cyan-400/50 text-white font-semibold"
                                : "text-slate-400 hover:text-slate-200 hover:bg-white/[0.04]"
                            }`}
                          >
                            {lyrics.synced && (
                              <span className="text-[10px] font-mono text-slate-500 shrink-0 mt-0.5">
                                {formatDuration(cue.startSec)}
                              </span>
                            )}
                            <span className="leading-relaxed">{cue.text}</span>
                          </button>
                        );
                      })
                    ) : (
                      <div className="py-10 text-center space-y-2 px-3">
                        <Subtitles className="w-7 h-7 text-slate-600 mx-auto" />
                        <p className="text-xs text-slate-400">
                          {lyricsError || tx("No subtitles loaded for this song yet.", "Bu şarkı için henüz altyazı yüklenmedi.")}
                        </p>
                      </div>
                    )}
                  </div>
                </div>
              )}
            </div>
            )}
          </div>
        )}
      </div>

      {/* Persistent Mini-Player */}
      {!visible && track && (
        <div
          className={`fixed bottom-14 md:bottom-3 left-3 right-3 ${
            sidebarCollapsed ? "md:left-[84px]" : "md:left-[244px]"
          } md:right-5 z-40 tk-panel rounded-xl overflow-hidden shadow-2xl transition-[left] duration-200`}
        >
          <div className="h-[2px] w-full bg-white/10">
            <div
              className="h-full transition-all duration-300"
              style={{
                width: `${duration > 0 ? Math.min(100, (currentTime / duration) * 100) : 0}%`,
                backgroundColor: "var(--tk-primary)",
              }}
            />
          </div>
          <div className="px-3.5 py-2 flex items-center gap-3">
            <div
              onClick={onOpenFullPlayer}
              className="w-10 h-10 rounded-lg overflow-hidden bg-black/50 border border-white/10 shrink-0 cursor-pointer relative group"
            >
              {effectiveCover ? (
                <img
                  src={effectiveCover}
                  alt=""
                  onError={() => setCoverError(true)}
                  className="w-full h-full object-cover"
                />
              ) : (
                <div className="w-full h-full flex items-center justify-center text-slate-400">
                  <Headphones className="w-4 h-4" />
                </div>
              )}
              <div className="absolute inset-0 bg-black/50 opacity-0 group-hover:opacity-100 flex items-center justify-center transition-opacity">
                <ChevronUp className="w-4 h-4 text-white" />
              </div>
            </div>

            <div onClick={onOpenFullPlayer} className="min-w-0 flex-1 cursor-pointer">
              <p className="text-xs font-semibold text-white truncate">{track.title}</p>
              <div className="flex items-center gap-2 text-[11px] text-slate-400">
                <span className="truncate">{track.uploader}</span>
                <span className="hidden sm:inline">·</span>
                <span className="hidden sm:inline font-mono">
                  {formatDuration(currentTime)} / {formatDuration(duration)}
                </span>
              </div>
            </div>

            <div className="flex items-center gap-1 shrink-0">
              <button
                type="button"
                onClick={onPrev}
                className="p-1.5 text-slate-400 hover:text-white cursor-pointer hidden sm:block"
              >
                <SkipBack className="w-4 h-4" />
              </button>
              <button
                type="button"
                onClick={togglePlay}
                className="tk-btn-primary w-8 h-8 rounded-lg flex items-center justify-center cursor-pointer"
              >
                {isPlaying ? (
                  <Pause className="w-3.5 h-3.5 fill-current" />
                ) : (
                  <Play className="w-3.5 h-3.5 fill-current ml-0.5" />
                )}
              </button>
              <button
                type="button"
                onClick={onNext}
                className="p-1.5 text-slate-400 hover:text-white cursor-pointer hidden sm:block"
              >
                <SkipForward className="w-4 h-4" />
              </button>
              <button
                type="button"
                onClick={onOpenFullPlayer}
                className="tk-btn-ghost h-8 px-2.5 rounded-lg text-xs cursor-pointer ml-1"
              >
                {tx("Open", "Aç")}
              </button>
            </div>
          </div>
        </div>
      )}
    </>
  );
};
