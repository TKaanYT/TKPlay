import React, { useCallback, useEffect, useRef, useState } from "react";
import { listen } from "@tauri-apps/api/event";
import {
  AlertCircle,
  AudioLines,
  CheckCircle2,
  Compass,
  Copyright,
  Download,
  FolderOpen,
  Library,
  ListMusic,
  ListOrdered,
  Moon,
  Palette,
  PanelLeftClose,
  PanelLeftOpen,
  Play,
  PlayCircle,
  Radio,
  Settings,
  Sparkles,
  X,
} from "lucide-react";
import { api } from "./api";
import { applyThemeToDocument, resolveTheme } from "./themes";
import { isLikelyUrl, isSongListUrl, missingNotice, normalizeUrl, shuffleTracks } from "./utils";
import type {
  AppSettings,
  AppUpdate,
  BrowserActionEvent,
  BrowserFileDownload,
  BrowserStateSnapshot,
  DownloadQueueSnapshot,
  DownloadRequest,
  DownloadTask,
  EngineStatus,
  EngineUpdateProgress,
  FolderTrack,
  LibraryItem,
  NavTab,
  OnlinePlaylist,
  PlayerTrack,
  Playlist,
  PlaylistEntry,
  ToastNotice,
} from "./types";
import { AmbientTempestBackdrop, TempestLogo } from "./components/TempestCrest";
import { EmbeddedBrowserView } from "./components/EmbeddedBrowserView";
import { OnlinePlaylistsView } from "./components/OnlinePlaylistsView";
import { DiscoverView } from "./components/DiscoverView";
import { DownloadsView } from "./components/DownloadsView";
import { LocalFolderPlayerView } from "./components/LocalFolderPlayerView";
import { LibraryView } from "./components/LibraryView";
import { SettingsView } from "./components/SettingsView";
import { UpdateCard } from "./components/UpdateCard";
import { CopyrightView } from "./components/CopyrightView";
import { StudioView } from "./components/StudioView";
import { SongRecognizerView } from "./components/SongRecognizerView";
import { MediaTheater, loadPlayerPrefs } from "./components/MediaTheater";
import { percent, tx } from "./i18n";

const DEFAULT_SETTINGS: AppSettings = {
  downloadDir: "",
  maxConcurrentDownloads: 1,
  defaultMode: "audio",
  defaultVideoHeight: 1080,
  defaultAudioFormat: "mp3",
  defaultAudioBitrate: "320",
  embedThumbnail: true,
  embedMetadata: true,
  autoRetryCount: 2,
  ambientEffects: true,
  cielNotifications: true,
  clipboardWatcher: true,
  speedLimit: "",
  cookiesBrowser: "",
  themeId: "ciel-tempest",
  amoledMode: false,
  bgMode: "tensura",
  bgColor: "#050a14",
  bgImagePath: "",
  bgBlur: 4,
  bgDim: 55,
  cardOpacity: 80,
  uiRadius: "balanced",
  uiDensity: "normal",
  showPlayerThumbnail: true,
  language: "auto",
  closeToTray: true,
  minimizeToTray: false,
  autoUpdate: true,
  remoteEnabled: false,
  remotePort: 47821,
  micDeviceId: "",
  micGain: 1.0,
  micThresholdDb: -50,
  audioOutputDeviceId: "",
  audioOutputLabel: "",
};

// The track id can change once the stream is resolved, so the queue is matched by source.
const trackKey = (t: PlayerTrack) => t.filePath || t.sourceUrl || t.id;

let mediaBase: Promise<string> | null = null;
const getMediaBase = () =>
  (mediaBase ??= api.getMediaBase().catch((err) => {
    mediaBase = null;
    throw err;
  }));

const makeLocalMediaUrl = (filePath: string, base: string) =>
  `${base}/local?path=${encodeURIComponent(filePath)}`;

const makeLocalCoverUrl = (filePath: string, base: string, fast: boolean) =>
  `${base}/cover?path=${encodeURIComponent(filePath)}${fast ? "&fast=1" : ""}`;

const PAGE_TITLES: Record<NavTab, { title: string; subtitle: string }> = {
  browser: { title: tx("Browser", "Tarayıcı"), subtitle: tx("Web search, quick sites, an ad-free browser with private tabs", "Google arama, hızlı siteler, reklamsız & gizli sekmeli tarayıcı") },
  discover: { title: tx("Downloader", "İndirici"), subtitle: tx("Music, video, custom aspect ratio & YouTube subtitles", "Müzik, video, özel oran & YouTube altyazı") },
  downloads: { title: tx("Download Queue", "İndirme Kuyruğu"), subtitle: tx("Pause, remove several at once and set how many run together", "Durdur, çoklu sil ve eşzamanlı hızı yönet") },
  recognizer: { title: tx("Music Finder", "Müzik Bul"), subtitle: tx("Recognize a song in seconds from the microphone, your PC's sound or a file", "Mikrofondan, bilgisayarda çalan sesten veya dosyadan şarkıyı saniyeler içinde tanı") },
  copyright: { title: tx("Copyright Check", "Telif Kontrolü"), subtitle: tx("Recognize the music in a file or link and see how risky it is to use in a video", "Dosyadaki veya bağlantıdaki müziği tanı, videoda kullanmanın telif riskini öğren") },
  studio: { title: tx("Sound Studio", "Ses Stüdyosu"), subtitle: tx("Clean the noise in your recording, change the voice, tune it with the equalizer", "Kaydındaki gürültüyü temizle, sesi değiştir, ekolayzerle ayarla") },
  online_playlists: { title: tx("Online Playlists", "Online Listeler"), subtitle: tx("Listen to your saved online playlists without downloading", "Kayıtlı çevrimiçi oynatma listelerini indirmeden dinle") },
  folders: { title: tx("Music & Folders", "Müzik & Klasörler"), subtitle: tx("All your songs, linked folders and your own mixed playlists", "Tüm şarkılar, bağlı klasörler ve karma özel oynatma listelerin") },
  player: { title: tx("Player", "Oynatıcı"), subtitle: tx("Music and video, streamed or from your PC", "İndirmeden veya yerelden kesintisiz müzik ve video") },
  library: { title: tx("Library", "Kütüphane"), subtitle: tx("Downloaded media and favorites", "İndirilen medyalar ve favoriler") },
  settings: { title: tx("Settings & Themes", "Ayarlar & Temalar"), subtitle: tx("56 themes, the Tensura background and the Ciel engine", "56 tema, Tensura arka planı ve Ciel motoru") },
};

export function App() {
  const [activeTab, setActiveTab] = useState<NavTab>("browser");
  const [sidebarCollapsed, setSidebarCollapsed] = useState(false);
  const [browserState, setBrowserState] = useState<BrowserStateSnapshot>({
    tabs: [],
    activeTabId: null,
    blockedAdsCount: 0,
    browserDownloadDir: "",
    browserDownloads: [],
  });
  const [settingsSection, setSettingsSection] = useState<
    "themes" | "appearance" | "downloads" | "microphone" | "engine" | "remote"
  >("themes");

  const [settings, setSettings] = useState<AppSettings>(DEFAULT_SETTINGS);
  const [bgImageUrl, setBgImageUrl] = useState<string>("");
  const [engineStatus, setEngineStatus] = useState<EngineStatus | null>(null);
  const [engineUpdate, setEngineUpdate] = useState<EngineUpdateProgress | null>(null);
  const [appUpdate, setAppUpdate] = useState<AppUpdate | null>(null);
  // The version "Later" was pressed for; Settings still offers it.
  const [laterVersion, setLaterVersion] = useState("");

  const [downloads, setDownloads] = useState<DownloadTask[]>([]);
  const [globalPaused, setGlobalPaused] = useState(false);
  const [maxConcurrent, setMaxConcurrent] = useState(1);

  const [library, setLibrary] = useState<LibraryItem[]>([]);
  const [playlists, setPlaylists] = useState<Playlist[]>([]);
  const [onlinePlaylists, setOnlinePlaylists] = useState<OnlinePlaylist[]>([]);

  const [currentTrack, setCurrentTrack] = useState<PlayerTrack | null>(null);
  const [queue, setQueue] = useState<PlayerTrack[]>([]);
  const [loadingStream, setLoadingStream] = useState(false);
  const [shuffle, setShuffle] = useState(() => loadPlayerPrefs().shuffle);
  const shuffleRef = useRef(shuffle);
  const originalOrderRef = useRef<string[]>([]);

  // Only the last chosen track opens: an old request that finishes late can't overwrite the new choice.
  const playSeqRef = useRef(0);
  const beginPlay = useCallback((loading: boolean) => {
    setLoadingStream(loading);
    return ++playSeqRef.current;
  }, []);

  const applyShuffle = useCallback((on: boolean) => {
    shuffleRef.current = on;
    setShuffle(on);
  }, []);

  const loadQueue = useCallback((tracks: PlayerTrack[], current: PlayerTrack) => {
    originalOrderRef.current = tracks.map(trackKey);
    setQueue(shuffleRef.current ? shuffleTracks(tracks, current.id) : tracks);
    setCurrentTrack(current);
  }, []);

  const handleToggleShuffle = () => {
    const next = !shuffle;
    applyShuffle(next);
    if (next) {
      originalOrderRef.current = queue.map(trackKey);
      setQueue(shuffleTracks(queue, currentTrack?.id));
    } else {
      const order = new Map(originalOrderRef.current.map((k, i) => [k, i]));
      const pos = (t: PlayerTrack) => order.get(trackKey(t)) ?? -1;
      setQueue([...queue].sort((a, b) => pos(a) - pos(b)));
    }
  };

  const [externalInspect, setExternalInspect] = useState<{
    url: string;
    allowPlaylist: boolean;
    referer?: string | null;
    seq: number;
  } | null>(null);
  const [clipboardUrl, setClipboardUrl] = useState<string | null>(null);
  const lastSeenClipRef = useRef<string>("");

  const switchSection = useCallback((next: NavTab) => {
    if (next !== "browser") {
      api.browserSetBounds(0, 0, 0, 0, false).catch(() => {});
    }
    setActiveTab(next);
  }, []);

  const [toasts, setToasts] = useState<ToastNotice[]>([]);

  const notify = useCallback(
    (kind: "info" | "success" | "error", title: string, message: string) => {
      const id = `${Date.now()}-${Math.random().toString(36).slice(2, 7)}`;
      setToasts((prev) => [...prev.slice(-2), { id, kind, title, message }]);
      setTimeout(() => {
        setToasts((prev) => prev.filter((t) => t.id !== id));
      }, 4200);
    },
    []
  );

  const applySnapshot = useCallback((snap: DownloadQueueSnapshot) => {
    setDownloads(snap.tasks);
    setGlobalPaused(snap.globalPaused);
    setMaxConcurrent(snap.maxConcurrent);
  }, []);

  const activeTheme = resolveTheme(settings.themeId, settings.amoledMode);

  useEffect(() => {
    applyThemeToDocument(settings.themeId, settings.amoledMode, {
      cardOpacity: settings.cardOpacity,
      uiRadius: settings.uiRadius,
      uiDensity: settings.uiDensity,
    });
    if (settings.bgMode === "image" && settings.bgImagePath) {
      api
        .getLocalMediaUrl(settings.bgImagePath)
        .then(setBgImageUrl)
        .catch(() => setBgImageUrl(""));
    } else {
      setBgImageUrl("");
    }
  }, [
    settings.themeId,
    settings.amoledMode,
    settings.bgMode,
    settings.bgImagePath,
    settings.cardOpacity,
    settings.uiRadius,
    settings.uiDensity,
  ]);

  const refreshEngine = useCallback(async () => {
    try {
      const status = await api.getEngineStatus();
      setEngineStatus(status);
    } catch {
      // ignore
    }
  }, []);

  const refreshLibrary = useCallback(async () => {
    try {
      const items = await api.listLibrary();
      setLibrary(items);
    } catch {
      // ignore
    }
  }, []);

  const refreshPlaylists = useCallback(async () => {
    try {
      const list = await api.listPlaylists();
      setPlaylists(list);
    } catch {
      // ignore
    }
  }, []);

  const refreshOnlinePlaylists = useCallback(async () => {
    try {
      const list = await api.listOnlinePlaylists();
      setOnlinePlaylists(list);
    } catch {
      // ignore
    }
  }, []);

  const handleStartDownload = useCallback(
    async (req: DownloadRequest) => {
      try {
        const task = await api.startDownload(req);
        setDownloads((prev) => {
          const exists = prev.some((t) => t.id === task.id);
          return exists ? prev : [...prev, task];
        });
        notify("info", tx("Added to Queue", "Sıraya Alındı"), tx(`"${req.title}" (${req.qualityLabel}) was added to the queue.`, `"${req.title}" (${req.qualityLabel}) kuyruğa eklendi.`));
      } catch (err) {
        notify("error", tx("Download Error", "İndirme Hatası"), String(err));
      }
    },
    [notify]
  );

  const handleStreamMedia = useCallback(
    async (url: string, mode: "video" | "audio", preferredHeight?: number) => {
      switchSection("player");
      const seq = beginPlay(true);
      try {
        const resolved = await api.resolveStream(url, mode, preferredHeight);
        if (seq !== playSeqRef.current) return;
        const track: PlayerTrack = {
          id: `online-${Date.now()}`,
          title: resolved.title,
          uploader: resolved.uploader,
          thumbnail: resolved.thumbnail,
          duration: resolved.duration,
          mediaType: resolved.mediaType,
          source: "online",
          sourceUrl: resolved.sourceUrl,
          proxyUrl: resolved.proxyUrl,
          audioProxyUrl: resolved.audioProxyUrl,
          qualityLabel: resolved.qualityLabel,
          availableQualities: resolved.availableQualities,
        };
        setCurrentTrack(track);
        setQueue((prev) => {
          // If the track is already in the queue, update it in place; moving it to the start would break the "Next" order.
          const at = prev.findIndex((q) => q.sourceUrl === track.sourceUrl);
          if (at >= 0) return prev.map((q, i) => (i === at ? track : q));
          return [track, ...prev].slice(0, 30);
        });
      } catch (err) {
        if (seq === playSeqRef.current) notify("error", tx("Couldn't Open Stream", "Akış Açılamadı"), String(err));
      } finally {
        if (seq === playSeqRef.current) setLoadingStream(false);
      }
    },
    [notify]
  );

  const handleLoadPlaylistInPlayer = useCallback(
    async (url: string, mode: "video" | "audio", saveToDb = false) => {
      switchSection("player");
      const seq = beginPlay(true);
      try {
        const info = await api.inspectUrl(url, true);
        if (!info.entries || info.entries.length === 0) {
          if (seq === playSeqRef.current) await handleStreamMedia(url, mode, undefined);
          return;
        }
        if (saveToDb) {
          await api.saveOnlinePlaylist(
            info.title || tx("Online Playlist", "Online Liste"),
            url,
            info.thumbnail || info.entries[0]?.thumbnail,
            info.entries.length
          );
          await refreshOnlinePlaylists();
        }
        if (seq !== playSeqRef.current) return;
        const first = info.entries[0];
        const resolved = await api.resolveStream(first.url, mode, undefined);
        if (seq !== playSeqRef.current) return;
        if (info.entries[1]?.url) {
          api.prefetchStream(info.entries[1].url).catch(() => {});
        }
        const firstTrack: PlayerTrack = {
          id: first.id || `online-${Date.now()}`,
          title: resolved.title,
          uploader: resolved.uploader,
          thumbnail: resolved.thumbnail || first.thumbnail,
          duration: resolved.duration || first.duration,
          mediaType: resolved.mediaType,
          source: "online",
          sourceUrl: first.url,
          proxyUrl: resolved.proxyUrl,
          audioProxyUrl: resolved.audioProxyUrl,
          qualityLabel: resolved.qualityLabel,
          availableQualities: resolved.availableQualities,
        };
        const restTracks: PlayerTrack[] = info.entries.slice(1).map((e, i) => ({
          id: e.id || `pl-${i}-${Date.now()}`,
          title: e.title,
          uploader: e.uploader,
          thumbnail: e.thumbnail,
          duration: e.duration,
          mediaType: mode,
          source: "online",
          sourceUrl: e.url,
          proxyUrl: "",
          qualityLabel: mode === "audio" ? tx("Audio Stream", "Ses Akışı") : tx("Auto", "Otomatik"),
        }));
        loadQueue([firstTrack, ...restTracks], firstTrack);
        notify(
          "success",
          saveToDb ? tx("Playlist Saved", "Liste Kaydedildi") : tx("Playlist Ready", "Liste Hazır"),
          tx(`${info.entries.length} tracks added to the player queue.`, `${info.entries.length} parça oynatıcı sırasına alındı.`)
        );
        const notice = missingNotice(info);
        if (notice) notify("error", ...notice);
      } catch (err) {
        if (seq === playSeqRef.current) notify("error", tx("Couldn't Load Playlist", "Liste Yüklenemedi"), String(err));
      } finally {
        if (seq === playSeqRef.current) setLoadingStream(false);
      }
    },
    [handleStreamMedia, notify, refreshOnlinePlaylists, settings.defaultVideoHeight]
  );

  const handleOpenExternalMediaFiles = useCallback(
    async (paths: string[]) => {
      const valid = paths.map((p) => p.trim()).filter(Boolean);
      if (valid.length === 0) return;
      try {
        const base = await getMediaBase();
        const videoExts = new Set(["mp4", "mkv", "webm", "mov", "m4v", "avi"]);
        const mapped: PlayerTrack[] = valid.map((filePath, idx) => {
          const parts = filePath.split(/[/\\]/);
          const fname = parts[parts.length - 1] || tx("Media", "Medya");
          const dot = fname.lastIndexOf(".");
          const ext = dot > 0 ? fname.slice(dot + 1).toLowerCase() : "";
          return {
            id: `ext-${Date.now()}-${idx}`,
            title: dot > 0 ? fname.slice(0, dot) : fname,
            uploader: tx("Local File", "Yerel Dosya"),
            thumbnail: makeLocalCoverUrl(filePath, base, idx !== 0),
            mediaType: videoExts.has(ext) ? "video" : "audio",
            source: "local",
            sourceUrl: "",
            filePath,
            proxyUrl: makeLocalMediaUrl(filePath, base),
            qualityLabel: tx(`${ext ? ext.toUpperCase() : "MEDIA"} · Local`, `${ext ? ext.toUpperCase() : "MEDYA"} · Yerel`),
          };
        });
        beginPlay(false);
        loadQueue(mapped, mapped[0]);
        setSidebarCollapsed(true);
        switchSection("player");
      } catch (err) {
        notify("error", tx("Couldn't Open File", "Dosya Açılamadı"), String(err));
      }
    },
    [notify, switchSection]
  );

  const handlePlayFolderTracks = useCallback(
    async (tracks: FolderTrack[], startIndex: number, shuffle = false) => {
      if (tracks.length === 0) return;
      try {
        if (shuffle) {
          applyShuffle(true);
          startIndex = Math.floor(Math.random() * tracks.length);
        }
        const base = await getMediaBase();
        const mapped: PlayerTrack[] = tracks.map((t, idx) => ({
          id: t.id,
          title: t.title,
          uploader: t.folderName || tx("Local Folder", "Yerel Klasör"),
          thumbnail: makeLocalCoverUrl(t.filePath, base, idx !== startIndex),
          mediaType: t.mediaType,
          source: "local",
          sourceUrl: "",
          filePath: t.filePath,
          proxyUrl: makeLocalMediaUrl(t.filePath, base),
          qualityLabel: tx(`${t.ext} · Local`, `${t.ext} · Yerel`),
        }));
        beginPlay(false);
        loadQueue(mapped, mapped[startIndex] || mapped[0]);
        switchSection("player");
      } catch (err) {
        notify("error", tx("Playback Error", "Oynatma Hatası"), String(err));
      }
    },
    [notify]
  );

  const openInEmbeddedBrowser = useCallback(
    async (urlOrQuery: string) => {
      const trimmed = urlOrQuery.trim();
      if (!trimmed) return;
      const target = isLikelyUrl(trimmed)
        ? normalizeUrl(trimmed)
        : `https://www.youtube.com/results?search_query=${encodeURIComponent(trimmed)}`;
      try {
        const snap = await api.browserCreateTab(target, false);
        setBrowserState(snap);
        switchSection("browser");
      } catch (err) {
        notify("error", tx("Browser Error", "Tarayıcı Hatası"), String(err));
      }
    },
    [notify, switchSection]
  );

  const sendUrlToDownloader = useCallback(
    (url: string, allowPlaylist = false, referer?: string | null) => {
      switchSection("discover");
      setExternalInspect({ url, allowPlaylist, referer: referer || null, seq: Date.now() });
    },
    [switchSection]
  );

  const handleSaveOnlinePlaylistUrl = useCallback(
    async (url: string) => {
      try {
        notify("info", "Ciel", tx("Reading the playlist and saving it...", "Oynatma listesi analiz edilip kaydediliyor..."));
        const info = await api.inspectUrl(url, true);
        const count = info.entries?.length || 1;
        await api.saveOnlinePlaylist(
          info.title || tx("Online Playlist", "Online Oynatma Listesi"),
          url,
          info.thumbnail || info.entries?.[0]?.thumbnail,
          count
        );
        await refreshOnlinePlaylists();
        notify(
          "success",
          tx("Playlist Saved", "Liste Kaydedildi"),
          tx(`"${info.title || "Online Playlist"}" (${count} tracks) was added to Online Playlists.`, `"${info.title || "Online Liste"}" (${count} parça) Online Listeler'e eklendi.`)
        );
        const notice = missingNotice(info);
        if (notice) notify("error", ...notice);
      } catch (err) {
        notify("error", tx("Couldn't Save Playlist", "Liste Kaydedilemedi"), String(err));
      }
    },
    [notify, refreshOnlinePlaylists]
  );

  const handlePlayOnlineEntries = useCallback(
    async (
      entries: PlaylistEntry[],
      startIndex: number,
      mode: "audio" | "video",
      shuffle = false
    ) => {
      if (entries.length === 0) return;
      switchSection("player");
      const seq = beginPlay(true);
      try {
        let idx = startIndex;
        if (shuffle) {
          applyShuffle(true);
          idx = Math.floor(Math.random() * entries.length);
        }
        const first = entries[idx] || entries[0];
        const resolved = await api.resolveStream(first.url, mode, undefined);
        if (seq !== playSeqRef.current) return;
        const nextEntry = entries[(idx + 1) % entries.length];
        if (!shuffleRef.current && nextEntry && nextEntry.url !== first.url) {
          api.prefetchStream(nextEntry.url).catch(() => {});
        }
        const mapped: PlayerTrack[] = entries.map((e, i) =>
          i === idx
            ? {
                id: e.id || `online-${Date.now()}-${i}`,
                title: resolved.title,
                uploader: resolved.uploader,
                thumbnail: resolved.thumbnail || e.thumbnail,
                duration: resolved.duration || e.duration,
                mediaType: resolved.mediaType,
                source: "online",
                sourceUrl: e.url,
                proxyUrl: resolved.proxyUrl,
                audioProxyUrl: resolved.audioProxyUrl,
                qualityLabel: resolved.qualityLabel,
                availableQualities: resolved.availableQualities,
              }
            : {
                id: e.id || `online-${Date.now()}-${i}`,
                title: e.title,
                uploader: e.uploader,
                thumbnail: e.thumbnail,
                duration: e.duration,
                mediaType: mode,
                source: "online",
                sourceUrl: e.url,
                proxyUrl: "",
                qualityLabel: mode === "audio" ? tx("Audio Stream", "Ses Akışı") : tx("Auto", "Otomatik"),
              }
        );
        loadQueue(mapped, mapped[idx] || mapped[0]);
      } catch (err) {
        if (seq === playSeqRef.current) notify("error", tx("Playback Error", "Oynatma Hatası"), String(err));
      } finally {
        if (seq === playSeqRef.current) setLoadingStream(false);
      }
    },
    [notify, settings.defaultVideoHeight]
  );

  const quickAudioFromUrl = useCallback(
    async (url: string) => {
      if (isSongListUrl(url)) {
        sendUrlToDownloader(url, true);
        return;
      }
      try {
        notify("info", "Ciel", tx("Preparing the quick MP3 download...", "Hızlı MP3 indirmesi hazırlanıyor..."));
        const info = await api.inspectUrl(url, false);
        await handleStartDownload({
          url: info.url,
          title: info.title,
          uploader: info.uploader,
          thumbnail: info.thumbnail,
          duration: info.duration,
          mode: "audio",
          audioFormat: "mp3",
          audioBitrate: "320",
          qualityLabel: "MP3 · 320 kbps",
          embedThumbnail: settings.embedThumbnail,
          embedMetadata: settings.embedMetadata,
          downloadSubtitles: true,
          outputDir: settings.downloadDir,
        });
      } catch (err) {
        notify("error", tx("Quick MP3 Error", "Hızlı MP3 Hatası"), String(err));
      }
    },
    [
      handleStartDownload,
      notify,
      settings.downloadDir,
      settings.embedMetadata,
      settings.embedThumbnail,
    ]
  );

  // Always hold fresh handler references so Tauri event listeners mount ONCE and never leak
  const handlersRef = useRef({
    applySnapshot,
    notify,
    refreshLibrary,
    sendUrlToDownloader,
    quickAudioFromUrl,
    handleSaveOnlinePlaylistUrl,
    handleStreamMedia,
    handleLoadPlaylistInPlayer,
    handleOpenExternalMediaFiles,
    defaultVideoHeight: settings.defaultVideoHeight,
  });
  handlersRef.current = {
    applySnapshot,
    notify,
    refreshLibrary,
    sendUrlToDownloader,
    quickAudioFromUrl,
    handleSaveOnlinePlaylistUrl,
    handleStreamMedia,
    handleLoadPlaylistInPlayer,
    handleOpenExternalMediaFiles,
    defaultVideoHeight: settings.defaultVideoHeight,
  };

  useEffect(() => {
    let cancelled = false;
    const unlisteners: (() => void)[] = [];

    const register = async <T,>(
      eventName: string,
      handler: (payload: T) => void
    ) => {
      const unlisten = await listen<T>(eventName, (event) => {
        if (!cancelled) handler(event.payload);
      });
      if (cancelled) {
        unlisten();
      } else {
        unlisteners.push(unlisten);
      }
    };

    // Each part loads by itself: a slow engine check or a single error doesn't hold up the others.
    const loadInitialData = async () => {
      const load = <T,>(request: Promise<T>, apply: (value: T) => void) =>
        request
          .then((value) => {
            if (!cancelled) apply(value);
          })
          .catch(() => {});
      void refreshEngine();
      await Promise.all([
        load(api.getSettings(), (loaded) => setSettings({ ...DEFAULT_SETTINGS, ...loaded })),
        load(api.getDownloadSnapshot(), (snap) => handlersRef.current.applySnapshot(snap)),
        load(api.listLibrary(), setLibrary),
        load(api.listPlaylists(), setPlaylists),
        load(api.listOnlinePlaylists(), setOnlinePlaylists),
        load(api.browserGetState(), setBrowserState),
        load(api.getAppUpdate(), setAppUpdate),
      ]);
      const pendingFiles = await api.takePendingOpenFiles().catch(() => [] as string[]);
      if (!cancelled && pendingFiles.length > 0) {
        await handlersRef.current.handleOpenExternalMediaFiles(pendingFiles);
      }
    };

    const init = async () => {
      try {
        await Promise.all([
        register<DownloadQueueSnapshot>("downloads-snapshot", (snap) => {
          handlersRef.current.applySnapshot(snap);
        }),

        register<DownloadTask>("download-updated", (updated) => {
          setDownloads((prev) => {
            const exists = prev.some((t) => t.id === updated.id);
            if (!exists) return prev;
            return prev.map((t) => (t.id === updated.id ? updated : t));
          });
          if (updated.status === "completed") {
            handlersRef.current.notify(
              "success",
              tx("Downloaded", "İndirildi"),
              tx(`"${updated.title}" was added to your library.`, `"${updated.title}" kütüphaneye eklendi.`)
            );
          } else if (updated.status === "failed") {
            handlersRef.current.notify(
              "error",
              tx("Download Failed", "İndirme Başarısız"),
              updated.errorMessage || tx(`"${updated.title}" couldn't be downloaded.`, `"${updated.title}" indirilemedi.`)
            );
          }
        }),

        register<unknown>("library-updated", () => {
          handlersRef.current.refreshLibrary();
        }),

        register<string[]>("open-media-files", (paths) => {
          if (Array.isArray(paths) && paths.length > 0) {
            void handlersRef.current.handleOpenExternalMediaFiles(paths);
          }
        }),

        register<AppUpdate | null>("app-update", setAppUpdate),

        register<EngineUpdateProgress>("engine-update-progress", (prog) => {
          setEngineUpdate(prog);
          if (prog.stage === "done") {
            refreshEngine();
            window.setTimeout(() => setEngineUpdate(null), 3500);
          } else if (prog.stage === "error") {
            handlersRef.current.notify("error", tx("Couldn't Download Engine", "Motor İndirilemedi"), prog.message);
            window.setTimeout(() => setEngineUpdate(null), 4000);
          }
        }),

        register<BrowserActionEvent>("ciel-browser-action", ({ action, url, referer }) => {
          if (!url) return;
          if (action === "inspect") {
            handlersRef.current.sendUrlToDownloader(url, false, referer);
          } else if (action === "playlist") {
            handlersRef.current.sendUrlToDownloader(url, true, referer);
          } else if (action === "quick_audio") {
            handlersRef.current.quickAudioFromUrl(url);
          } else if (action === "save_playlist") {
            handlersRef.current.handleSaveOnlinePlaylistUrl(url);
          } else if (action === "stream") {
            if (isSongListUrl(url)) handlersRef.current.handleLoadPlaylistInPlayer(url, "audio");
            else handlersRef.current.handleStreamMedia(url, "audio", undefined);
          }
        }),

        register<BrowserStateSnapshot>("browser-state-changed", (snap) => {
          setBrowserState(snap);
        }),

        register<BrowserFileDownload>("browser-file-download", (dl) => {
          if (dl.status === "downloading") {
            handlersRef.current.notify(
              "info",
              tx("Browser Download", "Tarayıcı İndirmesi"),
              tx(`Downloading "${dl.fileName}" as a normal file...`, `"${dl.fileName}" normal dosya olarak indiriliyor...`)
            );
          } else if (dl.status === "completed") {
            handlersRef.current.notify(
              "success",
              tx("File Downloaded", "Dosya İndirildi"),
              tx(`"${dl.fileName}" was saved to its folder.`, `"${dl.fileName}" klasörüne kaydedildi.`)
            );
          } else if (dl.status === "failed") {
            handlersRef.current.notify(
              "error",
              tx("Couldn't Download File", "Dosya İndirilemedi"),
              tx(`"${dl.fileName}" couldn't be downloaded.`, `"${dl.fileName}" indirilemedi.`)
            );
          }
        }),
        ]);
      } catch {
        // ignore outside Tauri
      }
      await loadInitialData();
    };

    init();

    return () => {
      cancelled = true;
      for (const u of unlisteners) {
        try {
          u();
        } catch {
          // ignore
        }
      }
    };
  }, []);

  useEffect(() => {
    if (activeTab !== "browser") {
      api.browserSetBounds(0, 0, 0, 0, false).catch(() => {});
    }
  }, [activeTab]);

  useEffect(() => {
    if (!settings.clipboardWatcher) return;
    const isMediaCandidate = (raw: string) => {
      const low = raw.toLowerCase();
      if (
        low.includes("chromewebstore.google.com") ||
        low.includes("chrome.google.com") ||
        low.includes("addons.mozilla.org") ||
        low.includes("microsoftedge.microsoft.com") ||
        low.includes("greasyfork.org") ||
        low.includes("github.com") ||
        low.includes("google.com/search") ||
        /\.(zip|rar|7z|exe|msi|pdf|crx|xpi|user\.js)(\?|#|$)/i.test(low)
      ) {
        return false;
      }
      return (
        low.includes("youtube.com/") ||
        low.includes("youtu.be/") ||
        low.includes("music.youtube.com/") ||
        low.includes("soundcloud.com/") ||
        low.includes("tiktok.com/") ||
        low.includes("instagram.com/") ||
        low.includes("facebook.com/") ||
        low.includes("fb.watch/") ||
        low.includes("x.com/") ||
        low.includes("twitter.com/") ||
        low.includes("vimeo.com/") ||
        low.includes("dailymotion.com/") ||
        low.includes("twitch.tv/") ||
        low.includes("reddit.com/") ||
        low.includes("spotify.link/") ||
        low.includes("link.deezer.com/") ||
        /(open\.spotify\.com|deezer\.com|music\.apple\.com|tidal\.com)\/.*(track|song|album|playlist|artist)/.test(low) ||
        /\.(m3u8|mpd|mp4|webm|mp3|m4a)(\?|#|$)/i.test(low)
      );
    };
    const onFocus = async () => {
      try {
        const text = (await navigator.clipboard.readText())?.trim();
        if (text && text !== lastSeenClipRef.current && isLikelyUrl(text)) {
          lastSeenClipRef.current = text;
          if (isMediaCandidate(text)) {
            setClipboardUrl(normalizeUrl(text));
          }
        }
      } catch {
        // ignore
      }
    };
    window.addEventListener("focus", onFocus);
    return () => window.removeEventListener("focus", onFocus);
  }, [settings.clipboardWatcher]);

  const handleSelectQueueTrack = async (t: PlayerTrack) => {
    const idx = queue.findIndex((q) => q.id === t.id);
    const nextOnline =
      idx >= 0 ? queue[(idx + 1) % queue.length] : undefined;
    if (nextOnline && nextOnline.source === "online" && nextOnline.sourceUrl && nextOnline.id !== t.id) {
      api.prefetchStream(nextOnline.sourceUrl).catch(() => {});
    }
    if (t.source === "online") {
      // Stream links don't live long; the backend returns a valid one from the cache or renews it.
      await handleStreamMedia(t.sourceUrl, t.mediaType, undefined);
    } else {
      beginPlay(false);
      setCurrentTrack(t);
    }
  };

  const handleNextTrack = async () => {
    if (!currentTrack || queue.length <= 1) return;
    const idx = queue.findIndex((q) => q.id === currentTrack.id);
    const next = queue[(idx + 1) % queue.length];
    if (next) await handleSelectQueueTrack(next);
  };

  const handlePrevTrack = async () => {
    if (!currentTrack || queue.length <= 1) return;
    const idx = queue.findIndex((q) => q.id === currentTrack.id);
    const prev = queue[(idx - 1 + queue.length) % queue.length];
    if (prev) await handleSelectQueueTrack(prev);
  };

  const handlePlayLibraryItem = async (item: LibraryItem, list?: LibraryItem[]) => {
    try {
      const base = await getMediaBase();
      const toTrack = (it: LibraryItem): PlayerTrack => ({
        id: it.id,
        title: it.title,
        uploader: it.uploader,
        thumbnail: it.thumbnail || makeLocalCoverUrl(it.filePath, base, it.id !== item.id),
        duration: it.duration,
        mediaType: it.mediaType,
        source: "local",
        sourceUrl: it.sourceUrl,
        filePath: it.filePath,
        proxyUrl: makeLocalMediaUrl(it.filePath, base),
        qualityLabel: `${it.format} · ${it.qualityLabel}`,
        libraryId: it.id,
      });
      const tracks = (list?.length ? list : [item]).map(toTrack);
      beginPlay(false);
      loadQueue(tracks, tracks.find((t) => t.id === item.id) || toTrack(item));
      switchSection("player");
      api.incrementPlayCount(item.id).catch(() => {});
    } catch (err) {
      notify("error", tx("Couldn't Play File", "Dosya Oynatılamadı"), String(err));
    }
  };

  const handlePlayDownloadedTask = async (task: DownloadTask) => {
    if (!task.filePath) return;
    try {
      const base = await getMediaBase();
      const track: PlayerTrack = {
        id: task.id,
        title: task.title,
        uploader: task.uploader,
        thumbnail: task.thumbnail || makeLocalCoverUrl(task.filePath, base, false),
        duration: task.duration,
        mediaType: task.mode,
        source: "local",
        sourceUrl: task.url,
        filePath: task.filePath,
        proxyUrl: makeLocalMediaUrl(task.filePath, base),
        qualityLabel: task.qualityLabel,
      };
      beginPlay(false);
      loadQueue([track], track);
      switchSection("player");
    } catch (err) {
      notify("error", tx("Playback Error", "Oynatma Hatası"), String(err));
    }
  };

  const handleRetryDownload = async (task: DownloadTask) => {
    try {
      await api.retryDownload(task.id);
    } catch (err) {
      notify("error", tx("Download Error", "İndirme Hatası"), String(err));
    }
  };

  const handleSaveSettings = async (next: AppSettings) => {
    if (autosaveTimerRef.current !== null) {
      window.clearTimeout(autosaveTimerRef.current);
      autosaveTimerRef.current = null;
    }
    pendingSettingsRef.current = null;
    await api.saveSettings(next);
    setSettings(next);
    setMaxConcurrent(next.maxConcurrentDownloads);
    await refreshEngine();
  };

  // Every change in the settings shows at once and is saved 600 ms later.
  const autosaveTimerRef = useRef<number | null>(null);
  const pendingSettingsRef = useRef<AppSettings | null>(null);
  const flushPendingSettings = useCallback(() => {
    if (autosaveTimerRef.current !== null) {
      window.clearTimeout(autosaveTimerRef.current);
      autosaveTimerRef.current = null;
    }
    const pending = pendingSettingsRef.current;
    pendingSettingsRef.current = null;
    if (pending) {
      api
        .saveSettings(pending)
        .then(() => setMaxConcurrent(pending.maxConcurrentDownloads))
        .catch(() => {});
    }
  }, []);
  const handlePreviewSettings = useCallback(
    (next: AppSettings) => {
      setSettings(next);
      pendingSettingsRef.current = next;
      if (autosaveTimerRef.current !== null) window.clearTimeout(autosaveTimerRef.current);
      autosaveTimerRef.current = window.setTimeout(flushPendingSettings, 600);
    },
    [flushPendingSettings]
  );
  useEffect(() => {
    window.addEventListener("beforeunload", flushPendingSettings);
    return () => {
      window.removeEventListener("beforeunload", flushPendingSettings);
      flushPendingSettings();
    };
  }, [flushPendingSettings]);

  const handleChangeConcurrencyLive = async (nextCount: number) => {
    const next: AppSettings = { ...settings, maxConcurrentDownloads: nextCount };
    await handleSaveSettings(next);
    notify(
      "info",
      tx("Queue Updated", "Kuyruk Güncellendi"),
      nextCount === 1
        ? tx("Downloads now run one at a time.", "Sıralı (1'er 1'er) indirme moduna geçildi.")
        : tx(`${nextCount} downloads now run at the same time.`, `Eşzamanlı ${nextCount} indirme ayarlandı.`)
    );
  };

  const handleQuickToggleAmoled = async () => {
    const next: AppSettings = {
      ...settings,
      amoledMode: !settings.amoledMode,
      bgMode: !settings.amoledMode ? "amoled" : "tensura",
    };
    setSettings(next);
    api.saveSettings(next).catch(() => {});
  };

  const activeDownloadCount = downloads.filter((d) =>
    ["queued", "downloading", "merging", "paused"].includes(d.status)
  ).length;

  const navGroups: {
    label: string;
    items: { id: NavTab; label: string; icon: React.ReactNode; badge?: number }[];
  }[] = [
    {
      label: tx("BROWSER", "TARAYICI"),
      items: [
        {
          id: "browser",
          label: tx("Browser", "Tarayıcı"),
          icon: <Compass className="w-[18px] h-[18px]" />,
          badge: browserState.tabs.length > 0 ? browserState.tabs.length : undefined,
        },
      ],
    },
    {
      label: tx("DOWNLOADS", "İNDİRME MERKEZİ"),
      items: [
        { id: "discover", label: tx("Downloader", "İndirici"), icon: <Download className="w-[18px] h-[18px]" /> },
        {
          id: "downloads",
          label: tx("Download Queue", "İndirme Kuyruğu"),
          icon: <ListOrdered className="w-[18px] h-[18px]" />,
          badge: activeDownloadCount,
        },
      ],
    },
    {
      label: tx("PLAYER & PLAYLISTS", "OYNATICI & LİSTELER"),
      items: [
        {
          id: "recognizer",
          label: tx("Music Finder", "Müzik Bul"),
          icon: <Radio className="w-[18px] h-[18px]" />,
        },
        {
          id: "copyright",
          label: tx("Copyright Check", "Telif Kontrolü"),
          icon: <Copyright className="w-[18px] h-[18px]" />,
        },
        {
          id: "studio",
          label: tx("Sound Studio", "Ses Stüdyosu"),
          icon: <AudioLines className="w-[18px] h-[18px]" />,
        },
        {
          id: "online_playlists",
          label: tx("Online Playlists", "Online Listeler"),
          icon: <ListMusic className="w-[18px] h-[18px]" />,
          badge: onlinePlaylists.length > 0 ? onlinePlaylists.length : undefined,
        },
        {
          id: "folders",
          label: tx("Music & Folders", "Müzik & Klasörler"),
          icon: <FolderOpen className="w-[18px] h-[18px]" />,
        },
        {
          id: "player",
          label: tx("Player", "Oynatıcı"),
          icon: <PlayCircle className="w-[18px] h-[18px]" />,
        },
        {
          id: "library",
          label: tx("Library", "Kütüphane"),
          icon: <Library className="w-[18px] h-[18px]" />,
          badge: library.length > 0 ? library.length : undefined,
        },
      ],
    },
    {
      label: tx("SYSTEM", "SİSTEM"),
      items: [
        {
          id: "settings",
          label: tx("Settings & Themes", "Ayarlar & Temalar"),
          icon: <Settings className="w-[18px] h-[18px]" />,
        },
      ],
    },
  ];

  const flatMobileNav = navGroups.flatMap((g) => g.items);
  const pageInfo = PAGE_TITLES[activeTab];

  return (
    <div
      className="h-screen w-screen overflow-hidden text-slate-100 flex flex-col md:flex-row relative"
      style={{ backgroundColor: "var(--tk-bg)" }}
    >
      <AmbientTempestBackdrop settings={settings} bgImageUrl={bgImageUrl} />

      {/* Collapsible Categorized Sidebar */}
      <aside
        className={`hidden md:flex flex-col shrink-0 z-20 tk-sidebar transition-[width] duration-200 select-none ${
          sidebarCollapsed ? "w-[68px] px-2.5" : "w-[228px] px-3"
        } py-3.5 justify-between`}
      >
        <div className="space-y-5">
          <div
            className={`flex items-center ${
              sidebarCollapsed ? "justify-center" : "justify-between px-1.5"
            }`}
          >
            <div className="flex items-center gap-2.5 min-w-0">
              <TempestLogo size={30} className="shrink-0" />
              {!sidebarCollapsed && (
                <div className="flex items-center gap-1.5 min-w-0">
                  <span className="text-[15px] font-bold tracking-tight text-white">TKPlay</span>
                  <span
                    className="text-[9px] font-bold px-1.5 py-0.5 rounded-md uppercase tracking-wider"
                    style={{
                      backgroundColor: "color-mix(in srgb, var(--tk-secondary) 16%, transparent)",
                      color: "var(--tk-secondary)",
                    }}
                  >
                    Ciel
                  </span>
                </div>
              )}
            </div>

            {!sidebarCollapsed && (
              <button
                type="button"
                onClick={() => setSidebarCollapsed(true)}
                title={tx("Collapse Menu", "Menüyü Daralt")}
                className="p-1.5 rounded-lg text-slate-500 hover:text-slate-200 hover:bg-white/5 cursor-pointer"
              >
                <PanelLeftClose className="w-4 h-4" />
              </button>
            )}
          </div>

          {sidebarCollapsed && (
            <button
              type="button"
              onClick={() => setSidebarCollapsed(false)}
              title={tx("Expand Menu", "Menüyü Genişlet")}
              className="w-full py-1.5 rounded-lg text-slate-500 hover:text-slate-200 hover:bg-white/5 flex items-center justify-center cursor-pointer"
            >
              <PanelLeftOpen className="w-4 h-4" />
            </button>
          )}

          <nav className="space-y-4">
            {navGroups.map((group) => (
              <div key={group.label} className="space-y-1">
                {!sidebarCollapsed && (
                  <p className="px-2.5 pb-1 text-[10px] font-semibold tracking-[0.14em] text-slate-500">
                    {group.label}
                  </p>
                )}
                {group.items.map((item) => {
                  const active = activeTab === item.id;
                  return (
                    <button
                      key={item.id}
                      type="button"
                      title={sidebarCollapsed ? item.label : undefined}
                      onClick={() => switchSection(item.id)}
                      className={`w-full relative rounded-xl flex items-center ${
                        sidebarCollapsed ? "justify-center py-2.5 px-0" : "justify-between px-2.5 py-2"
                      } text-[13px] font-medium cursor-pointer ${
                        active ? "tk-nav-active" : "tk-nav-item"
                      }`}
                    >
                      {active && (
                        <span
                          className="absolute left-0 top-2 bottom-2 w-[3px] rounded-r-full"
                          style={{ backgroundColor: "var(--tk-primary)" }}
                        />
                      )}
                      <div className="flex items-center gap-2.5 min-w-0">
                        <span
                          className="shrink-0"
                          style={{ color: active ? "var(--tk-primary)" : undefined }}
                        >
                          {item.icon}
                        </span>
                        {!sidebarCollapsed && <span className="truncate">{item.label}</span>}
                      </div>
                      {!sidebarCollapsed && item.badge !== undefined && item.badge > 0 && (
                        <span
                          className={`text-[10px] font-semibold px-1.5 py-0.5 rounded-md ${
                            item.id === "downloads"
                              ? "text-slate-950 font-bold"
                              : "bg-white/8 text-slate-300"
                          }`}
                          style={
                            item.id === "downloads"
                              ? { backgroundColor: "var(--tk-primary)" }
                              : undefined
                          }
                        >
                          {item.badge}
                        </span>
                      )}
                    </button>
                  );
                })}
              </div>
            ))}
          </nav>
        </div>

        <button
          type="button"
          onClick={() => {
            setSettingsSection("engine");
            switchSection("settings");
          }}
          title={tx("Ciel Engine Status", "Ciel Motor Durumu")}
          className={`w-full rounded-xl bg-white/[0.03] hover:bg-white/[0.06] border border-white/[0.06] transition-colors cursor-pointer ${
            sidebarCollapsed
              ? "py-2 flex flex-col items-center gap-1.5"
              : "px-3 py-2 flex items-center justify-between"
          }`}
        >
          <div className="flex items-center gap-2.5 text-[11px] text-slate-400">
            <span className="flex items-center gap-1.5">
              <span
                className={`w-1.5 h-1.5 rounded-full ${
                  engineStatus?.ytDlpAvailable ? "bg-emerald-400" : "bg-rose-400"
                }`}
              />
              {!sidebarCollapsed && <span>yt-dlp</span>}
            </span>
            <span className="flex items-center gap-1.5">
              <span
                className={`w-1.5 h-1.5 rounded-full ${
                  engineStatus?.ffmpegAvailable ? "bg-emerald-400" : "bg-amber-400"
                }`}
              />
              {!sidebarCollapsed && <span>FFmpeg</span>}
            </span>
          </div>
          {!sidebarCollapsed && <span className="text-[10px] font-mono text-slate-500">v{__APP_VERSION__}</span>}
        </button>
      </aside>

      {/* Main Column */}
      <div className="flex-1 flex flex-col min-w-0 relative z-10 overflow-hidden">
        <header className="h-13 shrink-0 tk-topbar px-4 md:px-6 flex items-center justify-between gap-3">
          <div className="flex items-center gap-2.5 min-w-0">
            <h2 className="text-sm md:text-[15px] font-semibold text-white truncate">
              {pageInfo.title}
            </h2>
            <span className="hidden sm:inline text-slate-600">·</span>
            <span className="hidden sm:inline text-xs text-slate-400 truncate">
              {pageInfo.subtitle}
            </span>
          </div>

          <div className="flex items-center gap-2 shrink-0">
            {activeDownloadCount > 0 && activeTab !== "downloads" && (
              <button
                type="button"
                onClick={() => switchSection("downloads")}
                className="h-8 px-2.5 rounded-lg text-xs font-semibold flex items-center gap-1.5 cursor-pointer tk-chip-active"
              >
                <span
                  className={`w-1.5 h-1.5 rounded-full ${globalPaused ? "bg-violet-400" : "animate-pulse"}`}
                  style={!globalPaused ? { backgroundColor: "var(--tk-primary)" } : undefined}
                />
                <span>{globalPaused ? tx(`${activeDownloadCount} paused`, `${activeDownloadCount} duraklatıldı`) : tx(`${activeDownloadCount} in the queue`, `${activeDownloadCount} kuyrukta`)}</span>
              </button>
            )}

            <button
              type="button"
              onClick={handleQuickToggleAmoled}
              className={`h-8 px-2.5 rounded-lg text-xs font-medium flex items-center gap-1.5 cursor-pointer ${
                settings.amoledMode ? "tk-chip-active" : "tk-btn-ghost"
              }`}
            >
              <Moon className="w-3.5 h-3.5" />
              <span className="hidden sm:inline">AMOLED</span>
            </button>

            <button
              type="button"
              onClick={() => {
                setSettingsSection("themes");
                switchSection("settings");
              }}
              className="h-8 px-2.5 rounded-lg text-xs font-medium flex items-center gap-1.5 cursor-pointer tk-btn-ghost"
            >
              <span
                className="w-2.5 h-2.5 rounded-full"
                style={{ backgroundColor: activeTheme.primary }}
              />
              <span className="hidden md:inline max-w-28 truncate">{activeTheme.name}</span>
              <Palette className="w-3.5 h-3.5 text-slate-400" />
            </button>
          </div>
        </header>

        {/* Embedded Zen-Style Browser occupies full center viewport */}
        <div
          className={`flex-1 min-h-0 flex flex-col overflow-hidden ${
            activeTab === "browser" ? "" : "hidden"
          }`}
        >
          <EmbeddedBrowserView
            active={activeTab === "browser"}
            browserState={browserState}
            onStateChange={setBrowserState}
            onSendToDownloader={(u, pl) => sendUrlToDownloader(u, pl)}
            onQuickAudioDownload={quickAudioFromUrl}
            onSaveOnlinePlaylistUrl={handleSaveOnlinePlaylistUrl}
            onNotify={notify}
          />
        </div>

        <main
          className={`flex-1 overflow-y-auto px-4 md:px-6 pt-5 ${
            activeTab === "browser" ? "hidden" : ""
          } ${
            currentTrack && activeTab !== "player" ? "pb-32 md:pb-24" : "pb-20 md:pb-6"
          }`}
        >
          <div className="max-w-6xl mx-auto">
            {clipboardUrl && (
              <div className="mb-4 tk-panel rounded-2xl px-4 py-3 flex flex-wrap items-center justify-between gap-3">
                <div className="min-w-0 flex-1 flex items-center gap-2.5">
                  <Sparkles className="w-4 h-4 shrink-0" style={{ color: "var(--tk-secondary)" }} />
                  <div className="min-w-0">
                    <p className="text-xs font-semibold text-white">{tx("Link found on the clipboard", "Panoda bağlantı algılandı")}</p>
                    <p className="text-[11px] font-mono text-slate-400 truncate">{clipboardUrl}</p>
                  </div>
                </div>
                <div className="flex items-center gap-2">
                  <button
                    type="button"
                    onClick={() => {
                      const u = clipboardUrl;
                      setClipboardUrl(null);
                      sendUrlToDownloader(u, false);
                    }}
                    className="tk-btn-primary h-8 px-3 rounded-lg text-xs flex items-center gap-1.5 cursor-pointer"
                  >
                    <Download className="w-3.5 h-3.5" />
                    <span>{tx("Downloader", "İndirici")}</span>
                  </button>
                  <button
                    type="button"
                    onClick={() => {
                      const u = clipboardUrl;
                      setClipboardUrl(null);
                      handleStreamMedia(u, "audio", undefined);
                    }}
                    className="tk-btn-ghost h-8 px-3 rounded-lg text-xs flex items-center gap-1.5 cursor-pointer"
                  >
                    <Play className="w-3.5 h-3.5 fill-current" />
                    <span>{tx("Player", "Oynatıcı")}</span>
                  </button>
                  <button
                    type="button"
                    onClick={() => setClipboardUrl(null)}
                    className="p-1.5 rounded-lg text-slate-400 hover:text-white cursor-pointer"
                  >
                    <X className="w-4 h-4" />
                  </button>
                </div>
              </div>
            )}

            {activeTab === "discover" && (
              <DiscoverView
                settings={settings}
                externalInspect={externalInspect}
                onStartDownload={handleStartDownload}
                onRefreshPlaylists={refreshPlaylists}
                onRefreshLibrary={refreshLibrary}
                onNotify={notify}
              />
            )}

            {activeTab === "online_playlists" && (
              <OnlinePlaylistsView
                onlinePlaylists={onlinePlaylists}
                onRefreshOnlinePlaylists={refreshOnlinePlaylists}
                onPlayOnlineEntries={handlePlayOnlineEntries}
                onSendToDownloader={(u, pl) => sendUrlToDownloader(u, pl)}
                onOpenInBrowser={openInEmbeddedBrowser}
                onNotify={notify}
              />
            )}

            {activeTab === "folders" && (
              <LocalFolderPlayerView
                downloadDir={settings.downloadDir}
                onPlayFolderTracks={handlePlayFolderTracks}
                onNotify={notify}
              />
            )}

            <MediaTheater
              visible={activeTab === "player"}
              showThumbnail={settings.showPlayerThumbnail}
              remoteEnabled={settings.remoteEnabled}
              audioOutputDeviceId={settings.audioOutputDeviceId}
              audioOutputLabel={settings.audioOutputLabel}
              track={currentTrack}
              queue={queue}
              onlinePlaylists={onlinePlaylists}
              loadingStream={loadingStream}
              shuffle={shuffle}
              onToggleShuffle={handleToggleShuffle}
              sidebarCollapsed={sidebarCollapsed}
              onSelectTrack={handleSelectQueueTrack}
              onNext={handleNextTrack}
              onPrev={handlePrevTrack}
              onPlayUrlInPlayer={handleStreamMedia}
              onLoadPlaylistInPlayer={handleLoadPlaylistInPlayer}
              onDeleteOnlinePlaylist={async (id) => {
                await api.deleteOnlinePlaylist(id);
                await refreshOnlinePlaylists();
                notify("info", tx("Deleted", "Silindi"), tx("The saved online playlist was removed.", "Kayıtlı online liste kaldırıldı."));
              }}
              onChangeOnlineQuality={async (h) => {
                if (!currentTrack) return;
                await handleStreamMedia(currentTrack.sourceUrl, "video", h);
              }}
              onSwitchOnlineMode={async (m) => {
                if (!currentTrack) return;
                await handleStreamMedia(currentTrack.sourceUrl, m, undefined);
              }}
              onOpenInBrowser={openInEmbeddedBrowser}
              onOpenFullPlayer={() => switchSection("player")}
              onNotify={notify}
            />

            {activeTab === "downloads" && (
              <DownloadsView
                tasks={downloads}
                globalPaused={globalPaused}
                maxConcurrent={maxConcurrent}
                onPauseAll={async () => {
                  const snap = await api.pauseAllDownloads();
                  applySnapshot(snap);
                  notify("info", tx("Paused", "Duraklatıldı"), tx("All downloads were paused.", "Tüm indirmeler durduruldu."));
                }}
                onResumeAll={async () => {
                  const snap = await api.resumeAllDownloads();
                  applySnapshot(snap);
                  notify("success", tx("Resuming", "Devam Ediyor"), tx(`Downloads started, ${snap.maxConcurrent} at a time.`, `İndirmeler ${snap.maxConcurrent}x olarak başlatıldı.`));
                }}
                onChangeConcurrency={handleChangeConcurrencyLive}
                onRemoveTasks={async (ids) => {
                  const snap = await api.removeDownloads(ids);
                  applySnapshot(snap);
                }}
                onClearFinished={async () => {
                  const snap = await api.clearFinishedDownloads();
                  applySnapshot(snap);
                }}
                onRetry={handleRetryDownload}
                onPlayLocalFile={handlePlayDownloadedTask}
              />
            )}

            {activeTab === "recognizer" && (
              <SongRecognizerView
                settings={settings}
                onUpdateSettings={(patch) => handlePreviewSettings({ ...settings, ...patch })}
                onOpenMicSettings={() => {
                  setSettingsSection("microphone");
                  switchSection("settings");
                }}
                onSendToDownloader={(query) => {
                  setExternalInspect({ url: query, allowPlaylist: false, seq: Date.now() });
                  switchSection("discover");
                }}
                onPlayInPlayer={async (query) => {
                  try {
                    const hits = await api.searchMedia(query, 1);
                    if (hits.length > 0) {
                      await handleStreamMedia(hits[0].url, "audio", undefined);
                    } else {
                      notify("info", tx("Not Found", "Bulunamadı"), tx(`No playable stream was found for "${query}".`, `"${query}" için oynatılabilir akış bulunamadı.`));
                    }
                  } catch (err) {
                    notify("error", tx("Playback Error", "Oynatma Hatası"), String(err));
                  }
                }}
                onSearchInBrowser={openInEmbeddedBrowser}
                onNotify={notify}
              />
            )}

            {activeTab === "copyright" && <CopyrightView onNotify={notify} />}

            {/* Always stays mounted, so the settings aren't lost when the tab changes. */}
            <StudioView active={activeTab === "studio"} onNotify={notify} />

            {activeTab === "library" && (
              <LibraryView
                items={library}
                playlists={playlists}
                onPlayItem={handlePlayLibraryItem}
                onRefreshLibrary={refreshLibrary}
                onRefreshPlaylists={refreshPlaylists}
                onNotify={notify}
              />
            )}

            {activeTab === "settings" && (
              <SettingsView
                settings={settings}
                initialSection={settingsSection}
                engineStatus={engineStatus}
                engineUpdate={engineUpdate}
                appUpdate={appUpdate}
                onSaveSettings={handleSaveSettings}
                onPreviewSettings={handlePreviewSettings}
                onRefreshEngine={refreshEngine}
                onNotify={notify}
              />
            )}
          </div>
        </main>
      </div>

      {/* Mobile Bottom Navigation */}
      <nav className="md:hidden fixed bottom-0 left-0 right-0 z-30 tk-topbar border-t border-b-0 px-1 py-1.5 flex items-center justify-around">
        {flatMobileNav.map((item) => {
          const active = activeTab === item.id;
          return (
            <button
              key={item.id}
              type="button"
              onClick={() => setActiveTab(item.id)}
              className={`flex flex-col items-center gap-0.5 px-1.5 py-1 rounded-xl text-[9px] font-medium relative ${
                active ? "text-white" : "text-slate-400"
              }`}
              style={active ? { color: "var(--tk-primary)" } : undefined}
            >
              {item.icon}
              <span>{item.label.split(" ")[0]}</span>
            </button>
          );
        })}
      </nav>

      {/* Ciel Toasts & Background yt-dlp Progress */}
      <div className="fixed bottom-4 right-4 z-50 space-y-2 max-w-xs w-full pointer-events-none">
        {engineUpdate &&
          (engineUpdate.stage === "connecting" || engineUpdate.stage === "downloading") && (
            <div className="pointer-events-auto tk-panel rounded-xl px-3.5 py-2.5 shadow-2xl space-y-1.5">
              <div className="flex items-center justify-between gap-2 text-[11px]">
                <span className="font-semibold text-white truncate">{engineUpdate.message}</span>
                <span className="font-mono text-slate-300 shrink-0">
                  {percent(engineUpdate.progress)}
                </span>
              </div>
              <div className="h-1.5 rounded-full bg-white/10 overflow-hidden">
                <div
                  className="h-full ciel-progress transition-all"
                  style={{ width: `${engineUpdate.progress}%` }}
                />
              </div>
            </div>
          )}
        {appUpdate?.ready && appUpdate.version !== laterVersion && (
          <UpdateCard
            update={appUpdate}
            busy={downloads.some((t) => ["queued", "downloading", "merging"].includes(t.status))}
            onLater={() => setLaterVersion(appUpdate.version)}
            onError={(message) => notify("error", tx("Update Error", "Güncelleme Hatası"), message)}
          />
        )}
        {toasts.map((toast) => (
          <div
            key={toast.id}
            className="pointer-events-auto tk-panel rounded-xl px-3.5 py-2.5 shadow-2xl flex items-start gap-2.5"
          >
            <div className="mt-0.5 shrink-0">
              {toast.kind === "error" ? (
                <AlertCircle className="w-4 h-4 text-rose-400" />
              ) : toast.kind === "success" ? (
                <CheckCircle2 className="w-4 h-4 text-emerald-400" />
              ) : (
                <Sparkles className="w-4 h-4" style={{ color: "var(--tk-secondary)" }} />
              )}
            </div>
            <div className="flex-1 min-w-0">
              <p className="text-xs font-semibold text-white">
                {settings.cielNotifications ? `« Ciel · ${toast.title} »` : toast.title}
              </p>
              <p className="text-[11px] text-slate-300 mt-0.5 leading-snug">{toast.message}</p>
            </div>
            <button
              type="button"
              onClick={() => setToasts((prev) => prev.filter((t) => t.id !== toast.id))}
              className="text-slate-500 hover:text-white cursor-pointer"
            >
              <X className="w-3.5 h-3.5" />
            </button>
          </div>
        ))}
      </div>
    </div>
  );
}

export default App;
