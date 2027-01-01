import React, { useEffect, useMemo, useState } from "react";
import { listen } from "@tauri-apps/api/event";
import { open } from "@tauri-apps/plugin-dialog";
import {
  CheckSquare,
  ClipboardPaste,
  Copy,
  Crop,
  Download,
  Eye,
  FileAudio,
  FileText,
  Film,
  Globe,
  Headphones,
  Image as ImageIcon,
  Link2,
  ListMusic,
  Loader2,
  Save,
  Scissors,
  Search,
  Sparkles,
  Square,
  Subtitles,
  X,
} from "lucide-react";
import { api } from "../api";
import type {
  AppSettings,
  AspectRatioOption,
  DownloadRequest,
  FitModeOption,
  MediaInfo,
  SearchResult,
  SubtitleTrack,
  PlaylistSyncStatus,
  SoundCodec,
  VideoCodec,
} from "../types";
import {
  formatBytes,
  formatDuration,
  formatViews,
  isLikelyUrl,
  isSongListUrl,
  missingNotice,
  normalizeUrl,
} from "../utils";
import { ClipEditor, clipLabel, type ClipRange } from "./ClipEditor";
import { MissingSongs } from "./MissingSongs";
import { tx } from "../i18n";

interface DiscoverViewProps {
  settings: AppSettings;
  externalInspect: {
    url: string;
    allowPlaylist: boolean;
    referer?: string | null;
    seq: number;
  } | null;
  onStartDownload: (req: DownloadRequest) => Promise<void>;
  onRefreshPlaylists: () => Promise<void>;
  onRefreshLibrary: () => Promise<void>;
  onNotify: (kind: "info" | "success" | "error", title: string, message: string) => void;
}

const VIDEO_CODECS: { id: VideoCodec | null; label: string; hint: string }[] = [
  { id: null, label: tx("Auto", "Otomatik"), hint: tx("Fastest: the video is saved as the site gives it. MP4 gets H.264 when the site has it.", "En hızlısı: video sitenin verdiği gibi kaydedilir. MP4'te, sitede varsa H.264 gelir.") },
  { id: "h264", label: "H.264", hint: tx("Opens everywhere: editing programs, phones, TVs and old devices.", "Her yerde açılır: kurgu programları, telefonlar, televizyonlar ve eski cihazlar.") },
  { id: "h265", label: "H.265 (HEVC)", hint: tx("Smaller files. Opens in most new devices and editing programs.", "Daha küçük dosya. Çoğu yeni cihaz ve kurgu programı açar.") },
  { id: "vp9", label: "VP9", hint: tx("YouTube's own codec. Some editing programs don't open it.", "YouTube'un kendi kodeki. Bazı kurgu programları açmaz.") },
  { id: "av1", label: "AV1", hint: tx("The smallest files, but old devices and programs don't open it.", "En küçük dosya, ama eski cihazlar ve programlar açmaz.") },
];
const SOUND_CODECS: { id: SoundCodec | null; label: string }[] = [
  { id: null, label: tx("Auto", "Otomatik") },
  { id: "aac", label: "AAC" },
  { id: "opus", label: "Opus" },
  { id: "mp3", label: "MP3" },
];
const CODECS_KEY = "tkplay_codecs_v1";

const ASPECT_RATIO_OPTIONS: { id: AspectRatioOption; label: string }[] = [
  { id: "original", label: tx("Original", "Orijinal") },
  { id: "16:9", label: "16:9" },
  { id: "9:16", label: "9:16 Shorts" },
  { id: "4:3", label: "4:3" },
  { id: "1:1", label: tx("1:1 Square", "1:1 Kare") },
  { id: "21:9", label: "21:9" },
  { id: "custom", label: tx("Custom (WxH)", "Özel (WxH)") },
];

const FIT_MODES: { id: FitModeOption; label: string }[] = [
  { id: "crop", label: tx("Crop & Fill", "Kırp & Doldur") },
  { id: "pad", label: tx("Fit (Black Bars)", "Sığdır (Siyah Şerit)") },
  { id: "stretch", label: tx("Stretch", "Esnet") },
];

export const DiscoverView: React.FC<DiscoverViewProps> = ({
  settings,
  externalInspect,
  onStartDownload,
  onRefreshPlaylists,
  onRefreshLibrary,
  onNotify,
}) => {
  const [query, setQuery] = useState("");
  const [loading, setLoading] = useState(false);
  const [loadingText, setLoadingText] = useState("");
  const [mediaInfo, setMediaInfo] = useState<MediaInfo | null>(null);
  const [searchResults, setSearchResults] = useState<SearchResult[]>([]);

  const [mode, setMode] = useState<"audio" | "video" | "clip" | "cover">(settings.defaultMode);
  /** What a clip is saved as, and its part of the video (null: not chosen yet). */
  const [clipKind, setClipKind] = useState<"audio" | "video">("video");
  const [clipRange, setClipRange] = useState<ClipRange | null>(null);
  const kind = mode === "clip" ? clipKind : mode;
  const [selectedVideoHeight, setSelectedVideoHeight] = useState<number>(settings.defaultVideoHeight);
  const [selectedContainer, setSelectedContainer] = useState<"mp4" | "mkv" | "webm">("mp4");
  const [codecs, setCodecs] = useState<{ video: VideoCodec | null; sound: SoundCodec | null }>(() => {
    try {
      return { video: null, sound: null, ...JSON.parse(localStorage.getItem(CODECS_KEY) || "{}") };
    } catch {
      return { video: null, sound: null };
    }
  });
  const pickCodecs = (next: typeof codecs) => {
    setCodecs(next);
    localStorage.setItem(CODECS_KEY, JSON.stringify(next));
  };
  // WEBM holds only VP9 or AV1 with Opus; the choice comes back with another file type.
  const videoCodecs = VIDEO_CODECS.filter((c) => selectedContainer !== "webm" || !c.id || c.id === "vp9" || c.id === "av1");
  const soundCodecs = SOUND_CODECS.filter((c) => selectedContainer !== "webm" || !c.id || c.id === "opus");
  const videoCodec = videoCodecs.find((c) => c.id === codecs.video) ?? VIDEO_CODECS[0];
  const soundCodec = soundCodecs.find((c) => c.id === codecs.sound) ?? SOUND_CODECS[0];
  const [aspectRatio, setAspectRatio] = useState<AspectRatioOption>("original");
  const [fitMode, setFitMode] = useState<FitModeOption>("crop");
  const [customWidth, setCustomWidth] = useState<number>(1440);
  const [customHeight, setCustomHeight] = useState<number>(1080);

  const [selectedAudioPresetId, setSelectedAudioPresetId] = useState<string>("mp3-320");
  const [embedThumb, setEmbedThumb] = useState<boolean>(settings.embedThumbnail);
  const [embedMeta, setEmbedMeta] = useState<boolean>(settings.embedMetadata);
  const [downloadSubsInVideo, setDownloadSubsInVideo] = useState<boolean>(true);

  const [selectedEntries, setSelectedEntries] = useState<Record<string, boolean>>({});
  const [playlistFilter, setPlaylistFilter] = useState("");
  const [visibleEntryLimit, setVisibleEntryLimit] = useState(250);
  const [createPlaylistFolder, setCreatePlaylistFolder] = useState(true);
  const [queuing, setQueuing] = useState(false);
  // Playlist sync: tracks that were already downloaded aren't downloaded again.
  const [syncMap, setSyncMap] = useState<Record<string, PlaylistSyncStatus>>({});
  const [syncChecking, setSyncChecking] = useState(false);
  const [onlyMissing, setOnlyMissing] = useState(true);

  // Subtitle Studio
  const [showAutoSubs, setShowAutoSubs] = useState(false);
  const [selectedSubKey, setSelectedSubKey] = useState<string>("");
  const [subFormat, setSubFormat] = useState<"srt" | "vtt" | "txt">("srt");
  const [subLoading, setSubLoading] = useState(false);
  const [subContent, setSubContent] = useState<string>("");
  const [subEditorOpen, setSubEditorOpen] = useState(false);
  const [subSearchTerm, setSubSearchTerm] = useState("");

  // Tools
  const [activeTool, setActiveTool] = useState<"none" | "batch" | "converter">("none");
  const [batchUrlsText, setBatchUrlsText] = useState("");
  const [batchMode, setBatchMode] = useState<"audio" | "video">("audio");
  const [batchHeight, setBatchHeight] = useState<number>(1080);
  const [batchQueuing, setBatchQueuing] = useState(false);

  const [convInputPath, setConvInputPath] = useState("");
  const [convFormat, setConvFormat] = useState<"mp3" | "m4a" | "opus" | "flac" | "wav">("mp3");
  const [convBitrate, setConvBitrate] = useState("320");
  const [converting, setConverting] = useState(false);

  const visibleSubtitles = useMemo(() => {
    if (!mediaInfo?.subtitles) return [];
    const official = mediaInfo.subtitles.filter((s) => !s.isAuto);
    if (showAutoSubs || official.length === 0) return mediaInfo.subtitles;
    return official;
  }, [mediaInfo?.subtitles, showAutoSubs]);

  const selectedSubtitleTrack: SubtitleTrack | undefined = useMemo(() => {
    return (
      visibleSubtitles.find((s) => `${s.lang}:${s.isAuto ? "1" : "0"}` === selectedSubKey) ||
      visibleSubtitles[0]
    );
  }, [visibleSubtitles, selectedSubKey]);

  const subMatchCount = useMemo(() => {
    const q = subSearchTerm.trim().toLowerCase();
    if (!q || !subContent) return 0;
    return subContent.toLowerCase().split(q).length - 1;
  }, [subContent, subSearchTerm]);

  // A Spotify-like list is matched song by song; show how far it is.
  useEffect(() => {
    const unlisten = listen<{ done: number; total: number }>("song-match-progress", ({ payload }) =>
      setLoadingText(tx(`Finding the songs on YouTube: ${payload.done} / ${payload.total}`, `Şarkılar YouTube'da aranıyor: ${payload.done} / ${payload.total}`))
    );
    return () => {
      void unlisten.then((stop) => stop());
    };
  }, []);

  const handleAnalyzeUrl = async (
    rawUrl: string,
    allowPlaylist = false,
    referer?: string | null
  ) => {
    const clean = normalizeUrl(rawUrl);
    setLoading(true);
    setLoadingText(tx("Reading formats and subtitles...", "Formatlar ve altyazılar çözümleniyor..."));
    setSubEditorOpen(false);
    setSubContent("");
    try {
      const info = await api.inspectUrl(clean, allowPlaylist, referer);
      setMediaInfo(info);
      setClipRange(null);
      if (info.isPlaylist || !info.duration) setMode((m) => (m === "clip" ? settings.defaultMode : m));
      setPlaylistFilter("");
      setVisibleEntryLimit(250);
      if (info.videoFormats.length > 0) {
        const preferred =
          info.videoFormats.find((f) => f.height <= settings.defaultVideoHeight) ||
          info.videoFormats[0];
        setSelectedVideoHeight(preferred.height);
      }
      if (info.subtitles && info.subtitles.length > 0) {
        const firstOfficial = info.subtitles.find((s) => !s.isAuto) || info.subtitles[0];
        setShowAutoSubs(firstOfficial.isAuto);
        setSelectedSubKey(`${firstOfficial.lang}:${firstOfficial.isAuto ? "1" : "0"}`);
      } else {
        setSelectedSubKey("");
      }
      if (info.isPlaylist) {
        const initSel: Record<string, boolean> = {};
        info.entries.forEach((e) => {
          initSel[e.id || e.url] = true;
        });
        setSelectedEntries(initSel);
      }
      const notice = missingNotice(info);
      if (notice) onNotify("error", ...notice);
      else onNotify(
        "success",
        tx("Ready", "Hazır"),
        info.isPlaylist
          ? tx(`Loaded a playlist with ${info.playlistCount} tracks.`, `${info.playlistCount} parçalık oynatma listesi yüklendi.`)
          : tx(`"${info.title}" is ready.`, `"${info.title}" analiz edildi.`)
      );
    } catch (err) {
      onNotify("error", tx("Couldn't Read Link", "Analiz Hatası"), String(err));
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    if (externalInspect && externalInspect.url) {
      setQuery(externalInspect.url);
      if (isLikelyUrl(externalInspect.url)) {
        handleAnalyzeUrl(
          externalInspect.url,
          externalInspect.allowPlaylist,
          externalInspect.referer
        );
      } else {
        handleSearch(externalInspect.url);
      }
    }
  }, [externalInspect?.seq]);

  const handleSearch = async (searchTerm: string) => {
    const trimmed = searchTerm.trim();
    if (!trimmed) return;
    setLoading(true);
    setLoadingText(tx(`Searching for "${trimmed}"...`, `"${trimmed}" aranıyor...`));
    setMediaInfo(null);
    try {
      const results = await api.searchMedia(trimmed, 12);
      setSearchResults(results);
      if (results.length === 0) {
        onNotify("info", tx("No Results", "Sonuç Yok"), tx("No matching content was found.", "Eşleşen içerik bulunamadı."));
      }
    } catch (err) {
      onNotify("error", tx("Search Error", "Arama Hatası"), String(err));
    } finally {
      setLoading(false);
    }
  };

  const handleSubmit = async (e?: React.FormEvent) => {
    if (e) e.preventDefault();
    const val = query.trim();
    if (!val) return;
    if (isLikelyUrl(val)) {
      await handleAnalyzeUrl(val, false);
    } else {
      await handleSearch(val);
    }
  };

  const handlePaste = async () => {
    try {
      const text = await navigator.clipboard.readText();
      if (text) {
        setQuery(text.trim());
        if (isLikelyUrl(text.trim())) {
          await handleAnalyzeUrl(text.trim(), false);
        }
      }
    } catch {
      onNotify("info", tx("Clipboard", "Pano"), tx("You can paste with Ctrl+V.", "Ctrl+V ile yapıştırabilirsiniz."));
    }
  };

  const buildAspectLabel = () => {
    if (aspectRatio === "original") return "";
    if (aspectRatio === "custom") return ` · ${customWidth}×${customHeight}`;
    return ` · ${aspectRatio}`;
  };

  const saveCovers = async (items: { url: string; title: string; thumbnail?: string | null }[], listName: string | null = null) => {
    setQueuing(true);
    try {
      onNotify("info", tx("Cover", "Kapak"), items.length > 1 ? tx(`Downloading ${items.length} covers...`, `${items.length} kapak indiriliyor...`) : tx("Downloading the cover...", "Kapak indiriliyor..."));
      const r = await api.saveCovers(items.map(({ url, title, thumbnail }) => ({ url, title, thumbnail })), listName);
      if (items.length === 1) onNotify("success", tx("Cover Downloaded", "Kapak İndirildi"), r.saved[0]);
      else
        onNotify(
          r.failed ? "info" : "success",
          tx(`${r.saved.length} Covers Downloaded`, `${r.saved.length} Kapak İndirildi`),
          r.folder + (r.failed ? tx(` · ${r.failed} had no cover`, ` · ${r.failed} tanesinin kapağı bulunamadı`) : "")
        );
    } catch (err) {
      onNotify("error", tx("Couldn't Download Cover", "Kapak İndirilemedi"), String(err));
    } finally {
      setQueuing(false);
    }
  };

  const chooseCover = () => {
    setMode("cover");
    // Songs that are already downloaded were unticked; their covers can still be wanted.
    if (onlyMissing)
      setSelectedEntries((prev) => {
        const next = { ...prev };
        for (const r of Object.values(syncMap)) if (r.state !== "missing") next[r.key] = true;
        return next;
      });
  };

  const handleConfirmDownload = async () => {
    if (!mediaInfo) return;
    if (mode === "cover") {
      if (!mediaInfo.isPlaylist) return saveCovers([mediaInfo]);
      const picked = mediaInfo.entries.filter((e) => selectedEntries[e.id || e.url]);
      if (picked.length === 0) return onNotify("info", tx("Nothing Selected", "Seçim Gerekli"), tx("Select at least one track.", "En az bir parça seçin."));
      return saveCovers(picked, createPlaylistFolder ? mediaInfo.title : null);
    }
    setQueuing(true);
    try {
      const audioPreset =
        mediaInfo.audioPresets.find((p) => p.id === selectedAudioPresetId) ||
        mediaInfo.audioPresets[0];
      const chosenVideo =
        mediaInfo.videoFormats.find((v) => v.height === selectedVideoHeight) ||
        mediaInfo.videoFormats[0];

      const qualityLabel =
        kind === "audio"
          ? audioPreset.label
          : `${chosenVideo?.qualityLabel || `${selectedVideoHeight}p`} · ${selectedContainer.toUpperCase()}${videoCodec.id ? ` · ${videoCodec.label}` : ""}${buildAspectLabel()}`;

      if (mediaInfo.isPlaylist && mediaInfo.entries.length > 0) {
        const picked = mediaInfo.entries.filter((e) => selectedEntries[e.id || e.url]);
        if (picked.length === 0) {
          onNotify("info", tx("Nothing Selected", "Seçim Gerekli"), tx("Select at least one track.", "En az bir parça seçin."));
          return;
        }
        let createdPlaylistId: string | null = null;
        if (createPlaylistFolder) {
          try {
            // If a playlist with the same name was made before, use it (the missing ones are added to it).
            const existing = (await api.listPlaylists().catch(() => [])).find(
              (p) => p.name.trim() === mediaInfo.title.trim()
            );
            const pl =
              existing || (await api.createPlaylist(mediaInfo.title, tx(`${picked.length} tracks`, `${picked.length} parça`)));
            createdPlaylistId = pl.id;
            await onRefreshPlaylists();
          } catch {
            // ignore
          }
        }
        // With the whole list, the songs that weren't found go along: the queue shows them with the reason, and they can be tried again there.
        const whole = mediaInfo.entries.every((e) => {
          const key = e.id || e.url;
          return selectedEntries[key] || (syncMap[key] && syncMap[key].state !== "missing");
        });
        const notFound = mediaInfo.missing.flatMap((m) =>
          whole && m.url ? [{ url: m.url, title: m.title, uploader: m.artist, thumbnail: null, duration: null }] : []
        );
        for (const item of [...picked, ...notFound]) {
          await onStartDownload({
            url: item.url,
            title: item.title,
            uploader: item.uploader,
            thumbnail: item.thumbnail,
            duration: item.duration,
            mode: mode === "audio" ? "audio" : "video",
            formatId: null,
            maxHeight: mode === "video" ? selectedVideoHeight : null,
            container: mode === "video" ? selectedContainer : null,
            videoCodec: mode === "video" ? videoCodec.id : null,
            soundCodec: mode === "video" ? soundCodec.id : null,
            audioFormat: mode === "audio" ? audioPreset.format : null,
            audioBitrate: mode === "audio" ? audioPreset.bitrate : null,
            qualityLabel,
            embedThumbnail: embedThumb,
            embedMetadata: embedMeta,
            outputDir: settings.downloadDir,
            aspectRatio: mode === "video" ? aspectRatio : null,
            customWidth: mode === "video" && aspectRatio === "custom" ? customWidth : null,
            customHeight: mode === "video" && aspectRatio === "custom" ? customHeight : null,
            fitMode: mode === "video" ? fitMode : null,
            playlistName: createPlaylistFolder ? mediaInfo.title : null,
            playlistId: createdPlaylistId,
            downloadSubtitles: downloadSubsInVideo,
            referer: mediaInfo.referer || null,
          });
        }
        onNotify("success", tx("Added to Queue", "Kuyruğa Eklendi"), tx(`${picked.length} tracks will download one after another.`, `${picked.length} parça sırayla indirilecek.`));
      } else {
        // With both ends untouched it is the whole video: the usual, faster download.
        const clip = mode === "clip" && clipRange && clipRange[1] - clipRange[0] < (mediaInfo.duration ?? 0) ? clipRange : null;
        await onStartDownload({
          url: mediaInfo.url,
          title: clip ? `${mediaInfo.title} (${clipLabel(clip)})` : mediaInfo.title,
          uploader: mediaInfo.uploader,
          thumbnail: mediaInfo.thumbnail,
          duration: clip ? clip[1] - clip[0] : mediaInfo.duration,
          clip,
          mode: kind === "audio" ? "audio" : "video",
          formatId: kind === "video" ? chosenVideo?.formatId ?? null : null,
          maxHeight: kind === "video" ? selectedVideoHeight : null,
          container: kind === "video" ? selectedContainer : null,
          videoCodec: kind === "video" ? videoCodec.id : null,
          soundCodec: kind === "video" ? soundCodec.id : null,
          audioFormat: kind === "audio" ? audioPreset.format : null,
          audioBitrate: kind === "audio" ? audioPreset.bitrate : null,
          qualityLabel: clip ? `${tx("Clip", "Klip")} · ${qualityLabel}` : qualityLabel,
          embedThumbnail: embedThumb,
          embedMetadata: embedMeta,
          outputDir: settings.downloadDir,
          aspectRatio: kind === "video" ? aspectRatio : null,
          customWidth: kind === "video" && aspectRatio === "custom" ? customWidth : null,
          customHeight: kind === "video" && aspectRatio === "custom" ? customHeight : null,
          fitMode: kind === "video" ? fitMode : null,
          // The times of the subtitles belong to the whole video.
          downloadSubtitles: clip ? false : downloadSubsInVideo,
          referer: mediaInfo.referer || null,
        });
      }
    } finally {
      setQueuing(false);
    }
  };

  const handleDownloadSubtitleDirect = async () => {
    if (!mediaInfo || !selectedSubtitleTrack) return;
    setSubLoading(true);
    try {
      const text = await api.fetchSubtitleContent(
        mediaInfo.url,
        selectedSubtitleTrack.lang,
        selectedSubtitleTrack.isAuto,
        subFormat
      );
      const savedPath = await api.exportSubtitleFile(
        mediaInfo.title,
        selectedSubtitleTrack.lang,
        subFormat,
        text,
        settings.downloadDir
      );
      onNotify("success", tx("Subtitles Downloaded", "Altyazı İndirildi"), savedPath);
    } catch (err) {
      onNotify("error", tx("Subtitle Error", "Altyazı Hatası"), String(err));
    } finally {
      setSubLoading(false);
    }
  };

  const handleOpenSubtitleStudio = async () => {
    if (!mediaInfo || !selectedSubtitleTrack) return;
    setSubLoading(true);
    try {
      const text = await api.fetchSubtitleContent(
        mediaInfo.url,
        selectedSubtitleTrack.lang,
        selectedSubtitleTrack.isAuto,
        subFormat
      );
      setSubContent(text);
      setSubEditorOpen(true);
    } catch (err) {
      onNotify("error", tx("Couldn't Read Subtitles", "Altyazı Okunamadı"), String(err));
    } finally {
      setSubLoading(false);
    }
  };

  const handleSaveEditedSubtitle = async () => {
    if (!mediaInfo || !selectedSubtitleTrack || !subContent.trim()) return;
    try {
      const savedPath = await api.exportSubtitleFile(
        mediaInfo.title,
        selectedSubtitleTrack.lang,
        subFormat,
        subContent,
        settings.downloadDir
      );
      onNotify("success", tx("Subtitles Saved", "Altyazı Kaydedildi"), savedPath);
    } catch (err) {
      onNotify("error", tx("Couldn't Save", "Kayıt Hatası"), String(err));
    }
  };

  const handleQueueBatchUrls = async () => {
    const urls = batchUrlsText
      .split(/\r?\n/)
      .map((l) => l.trim())
      .filter((l) => isLikelyUrl(l))
      .map(normalizeUrl);

    if (urls.length === 0) {
      onNotify("info", tx("No Link", "Link Yok"), tx("Paste one valid link per line.", "Her satıra geçerli bir link yapıştırın."));
      return;
    }

    setBatchQueuing(true);
    try {
      const songs: { url: string; title: string; uploader: string }[] = [];
      for (let i = 0; i < urls.length; i++) {
        const u = urls[i];
        if (isSongListUrl(u)) {
          const info = await api.inspectUrl(u, true);
          songs.push(...info.entries);
          for (const s of info.missing) if (s.url) songs.push({ url: s.url, title: s.title, uploader: s.artist });
        } else {
          songs.push({
            url: u,
            title: tx(`Bulk Link #${i + 1}`, `Toplu Bağlantı #${i + 1}`),
            uploader: new URL(u).hostname.replace(/^www\./, ""),
          });
        }
      }
      for (const { url, title, uploader } of songs) {
        await onStartDownload({
          url,
          title,
          uploader,
          mode: batchMode,
          maxHeight: batchMode === "video" ? batchHeight : null,
          container: batchMode === "video" ? "mp4" : null,
          videoCodec: batchMode === "video" ? codecs.video : null,
          soundCodec: batchMode === "video" ? codecs.sound : null,
          audioFormat: batchMode === "audio" ? "mp3" : null,
          audioBitrate: batchMode === "audio" ? "320" : null,
          qualityLabel: batchMode === "audio" ? "MP3 · 320 kbps" : `${batchHeight}p · MP4`,
          embedThumbnail: settings.embedThumbnail,
          embedMetadata: settings.embedMetadata,
          outputDir: settings.downloadDir,
        });
      }
      setBatchUrlsText("");
      setActiveTool("none");
      onNotify("success", tx("Bulk Queue", "Toplu Kuyruk"), tx(`${songs.length} downloads added to the queue.`, `${songs.length} indirme sıraya eklendi.`));
    } catch (err) {
      onNotify("error", tx("Couldn't Read Link", "Analiz Hatası"), String(err));
    } finally {
      setBatchQueuing(false);
    }
  };

  const handlePickConvertFile = async () => {
    try {
      const picked = await open({
        multiple: false,
        title: tx("Choose Videos", "Video Seçin"),
        filters: [
          { name: tx("Video Files", "Video Dosyaları"), extensions: ["mp4", "mkv", "webm", "mov", "avi", "m4v", "flv"] },
        ],
      });
      if (typeof picked === "string") setConvInputPath(picked);
    } catch (err) {
      onNotify("error", tx("Couldn't Choose File", "Dosya Seçilemedi"), String(err));
    }
  };

  const handleConvertLocal = async () => {
    if (!convInputPath.trim()) return;
    setConverting(true);
    try {
      const item = await api.convertLocalToAudio(
        convInputPath,
        convFormat,
        convBitrate,
        settings.downloadDir
      );
      await onRefreshLibrary();
      onNotify("success", tx("Converted", "Dönüştürüldü"), tx(`${item.title}.${convFormat} was added to your library.`, `${item.title}.${convFormat} kütüphaneye eklendi.`));
      setConvInputPath("");
    } catch (err) {
      onNotify("error", tx("Conversion Error", "Dönüştürme Hatası"), String(err));
    } finally {
      setConverting(false);
    }
  };

  const urlDetected = isLikelyUrl(query);
  // Compare with the files on disk when a playlist is opened (or the mode / folder option changes).
  useEffect(() => {
    if (!mediaInfo?.isPlaylist || mediaInfo.entries.length === 0 || mode === "cover" || mode === "clip") {
      setSyncMap({});
      setSyncChecking(false);
      return;
    }
    let cancelled = false;
    setSyncChecking(true);
    api
      .checkPlaylistDownloads(
        mediaInfo.entries.map((e) => ({ id: e.id || "", url: e.url, title: e.title })),
        mode,
        createPlaylistFolder ? mediaInfo.title : null,
        settings.downloadDir || null
      )
      .then((rows) => {
        if (cancelled) return;
        const map: Record<string, PlaylistSyncStatus> = {};
        rows.forEach((r) => (map[r.key] = r));
        setSyncMap(map);
        if (onlyMissing) {
          setSelectedEntries((prev) => {
            const next = { ...prev };
            for (const r of rows) if (r.state !== "missing") next[r.key] = false;
            return next;
          });
        }
      })
      .catch(() => {
        if (!cancelled) setSyncMap({});
      })
      .finally(() => {
        if (!cancelled) setSyncChecking(false);
      });
    return () => {
      cancelled = true;
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [mediaInfo, mode, createPlaylistFolder, settings.downloadDir]);

  const syncCounts = useMemo(() => {
    const values = Object.values(syncMap);
    const have = values.filter((v) => v.state === "library" || v.state === "file").length;
    const queued = values.filter((v) => v.state === "queued").length;
    return { have, queued, missing: values.length - have - queued };
  }, [syncMap]);

  const selectOnlyMissing = () => {
    if (!mediaInfo) return;
    const next: Record<string, boolean> = {};
    mediaInfo.entries.forEach((e) => {
      const key = e.id || e.url;
      const st = syncMap[key]?.state;
      next[key] = !st || st === "missing";
    });
    setSelectedEntries(next);
  };

  const filteredEntries = useMemo(() => {
    if (!mediaInfo?.entries) return [];
    const q = playlistFilter.trim().toLowerCase();
    if (!q) return mediaInfo.entries;
    return mediaInfo.entries.filter(
      (e) => e.title.toLowerCase().includes(q) || e.uploader.toLowerCase().includes(q)
    );
  }, [mediaInfo?.entries, playlistFilter]);

  return (
    <div className="space-y-5 pb-8">
      {/* Clean Compact Command Bar */}
      <section className="tk-panel rounded-2xl p-4 space-y-3">
        <form onSubmit={handleSubmit} className="flex flex-col sm:flex-row gap-2">
          <div className="relative flex-1">
            <div className="absolute left-3.5 top-1/2 -translate-y-1/2 text-slate-400">
              {urlDetected ? <Globe className="w-4 h-4" /> : <Search className="w-4 h-4" />}
            </div>
            <input
              type="text"
              value={query}
              onChange={(e) => setQuery(e.target.value)}
              placeholder={tx("Search, or paste a video, music or playlist link...", "Video, müzik veya oynatma listesi linki yapıştır ya da ara...")}
              className="tk-input w-full h-11 pl-10 pr-24 rounded-xl text-sm"
            />
            <button
              type="button"
              onClick={handlePaste}
              className="tk-btn-ghost absolute right-2 top-1/2 -translate-y-1/2 h-7 px-2.5 rounded-lg text-[11px] flex items-center gap-1 cursor-pointer"
            >
              <ClipboardPaste className="w-3 h-3" />
              <span>{tx("Paste", "Yapıştır")}</span>
            </button>
          </div>

          <button
            type="submit"
            disabled={loading || !query.trim()}
            className="tk-btn-primary h-11 px-6 rounded-xl text-xs sm:text-sm flex items-center justify-center gap-2 disabled:opacity-45 cursor-pointer shrink-0"
          >
            {loading ? (
              <Loader2 className="w-4 h-4 animate-spin" />
            ) : urlDetected ? (
              <Sparkles className="w-4 h-4" />
            ) : (
              <Search className="w-4 h-4" />
            )}
            <span>{urlDetected ? tx("Open", "Çözümle") : tx("Search", "Ara")}</span>
          </button>
        </form>

        {/* Compact Tool Toggles */}
        <div className="flex flex-wrap items-center justify-between gap-2">
          <div className="flex items-center gap-2">
            <button
              type="button"
              onClick={() => setActiveTool((t) => (t === "batch" ? "none" : "batch"))}
              className={`h-8 px-3 rounded-lg text-xs font-medium flex items-center gap-1.5 cursor-pointer ${
                activeTool === "batch" ? "tk-chip-active" : "tk-chip"
              }`}
            >
              <Link2 className="w-3.5 h-3.5" />
              <span>{tx("Many Links", "Çoklu Link")}</span>
            </button>
            <button
              type="button"
              onClick={() => setActiveTool((t) => (t === "converter" ? "none" : "converter"))}
              className={`h-8 px-3 rounded-lg text-xs font-medium flex items-center gap-1.5 cursor-pointer ${
                activeTool === "converter" ? "tk-chip-active" : "tk-chip"
              }`}
            >
              <FileAudio className="w-3.5 h-3.5" />
              <span>{tx("Video → Audio", "Video → Ses")}</span>
            </button>
          </div>
          <span className="text-[11px] text-slate-500 hidden sm:inline">
            {tx("YouTube, Spotify, SoundCloud, TikTok, Instagram & 1000+ sites", "YouTube, Spotify, SoundCloud, TikTok, Instagram & 1000+ site")}
          </span>
        </div>

        {activeTool === "batch" && (
          <div className="p-3.5 rounded-xl bg-black/30 border border-white/[0.08] space-y-2.5">
            <div className="flex items-center justify-between">
              <span className="text-xs font-semibold text-white">{tx("Paste 1 link per line", "Her satıra 1 link yapıştır")}</span>
              <button
                type="button"
                onClick={() => setActiveTool("none")}
                className="text-slate-400 hover:text-white cursor-pointer"
              >
                <X className="w-4 h-4" />
              </button>
            </div>
            <textarea
              rows={3}
              value={batchUrlsText}
              onChange={(e) => setBatchUrlsText(e.target.value)}
              placeholder={"https://www.youtube.com/watch?v=...\nhttps://www.youtube.com/shorts/..."}
              className="tk-input w-full p-2.5 rounded-lg text-xs font-mono"
            />
            <div className="flex flex-wrap items-center justify-between gap-2">
              <div className="flex items-center gap-2 text-xs">
                <select
                  value={batchMode}
                  onChange={(e) => setBatchMode(e.target.value as "audio" | "video")}
                  className="tk-input h-8 px-2.5 rounded-lg text-xs"
                >
                  <option value="audio">{tx("Music (MP3 · 320k)", "Müzik (MP3 · 320k)")}</option>
                  <option value="video">Video (MP4)</option>
                </select>
                {batchMode === "video" && (
                  <select
                    value={batchHeight}
                    onChange={(e) => setBatchHeight(Number(e.target.value))}
                    className="tk-input h-8 px-2.5 rounded-lg text-xs"
                  >
                    <option value={2160}>4K</option>
                    <option value={1080}>1080p</option>
                    <option value={720}>720p</option>
                    <option value={480}>480p</option>
                  </select>
                )}
              </div>
              <button
                type="button"
                disabled={batchQueuing}
                onClick={handleQueueBatchUrls}
                className="tk-btn-primary h-8 px-4 rounded-lg text-xs cursor-pointer disabled:opacity-50"
              >
                {batchQueuing ? tx("Adding...", "Ekleniyor...") : tx("Add to Queue", "Sıraya Ekle")}
              </button>
            </div>
          </div>
        )}

        {activeTool === "converter" && (
          <div className="p-3.5 rounded-xl bg-black/30 border border-white/[0.08] space-y-2.5">
            <div className="flex items-center justify-between">
              <span className="text-xs font-semibold text-white">{tx("Local Video → Audio Converter", "Yerel Video → Ses Dönüştürücü")}</span>
              <button
                type="button"
                onClick={() => setActiveTool("none")}
                className="text-slate-400 hover:text-white cursor-pointer"
              >
                <X className="w-4 h-4" />
              </button>
            </div>
            <div className="flex flex-wrap gap-2">
              <input
                type="text"
                readOnly
                value={convInputPath}
                placeholder={tx("Choose a video file...", "Video dosyası seç...")}
                className="tk-input flex-1 min-w-48 h-9 px-3 rounded-lg text-xs font-mono"
              />
              <button
                type="button"
                onClick={handlePickConvertFile}
                className="tk-btn-ghost h-9 px-3.5 rounded-lg text-xs cursor-pointer"
              >
                {tx("Choose", "Seç")}
              </button>
            </div>
            <div className="flex flex-wrap items-center justify-between gap-2">
              <div className="flex items-center gap-2">
                <select
                  value={convFormat}
                  onChange={(e) => setConvFormat(e.target.value as typeof convFormat)}
                  className="tk-input h-8 px-2.5 rounded-lg text-xs uppercase"
                >
                  <option value="mp3">MP3</option>
                  <option value="m4a">M4A</option>
                  <option value="opus">OPUS</option>
                  <option value="flac">FLAC</option>
                  <option value="wav">WAV</option>
                </select>
                {convFormat === "mp3" && (
                  <select
                    value={convBitrate}
                    onChange={(e) => setConvBitrate(e.target.value)}
                    className="tk-input h-8 px-2.5 rounded-lg text-xs"
                  >
                    <option value="320">320 kbps</option>
                    <option value="192">192 kbps</option>
                    <option value="128">128 kbps</option>
                  </select>
                )}
              </div>
              <button
                type="button"
                disabled={converting || !convInputPath}
                onClick={handleConvertLocal}
                className="tk-btn-accent h-8 px-4 rounded-lg text-xs cursor-pointer disabled:opacity-50"
              >
                {converting ? tx("Converting...", "Dönüştürülüyor...") : tx("Convert", "Dönüştür")}
              </button>
            </div>
          </div>
        )}
      </section>

      {loading && (
        <div className="tk-panel rounded-2xl p-8 flex flex-col items-center justify-center gap-2.5">
          <Loader2 className="w-7 h-7 animate-spin" style={{ color: "var(--tk-primary)" }} />
          <p className="text-xs font-medium text-slate-300">{loadingText}</p>
        </div>
      )}

      {/* Analyzed Media Panel */}
      {!loading && mediaInfo && (
        <section className="tk-panel rounded-2xl p-5 space-y-5">
          {/* Media Preview Header */}
          <div className="flex flex-col md:flex-row gap-4">
            <div className="relative w-full md:w-64 aspect-video rounded-xl overflow-hidden bg-black/50 border border-white/10 shrink-0">
              {mediaInfo.thumbnail ? (
                <img src={mediaInfo.thumbnail} alt="" className="w-full h-full object-cover" />
              ) : (
                <div className="w-full h-full flex items-center justify-center text-slate-600">
                  <Film className="w-10 h-10" />
                </div>
              )}
              {mediaInfo.duration && (
                <span className="absolute bottom-2 right-2 px-2 py-0.5 rounded bg-black/80 text-[11px] font-mono text-white">
                  {formatDuration(mediaInfo.duration)}
                </span>
              )}
            </div>

            <div className="flex-1 min-w-0 flex flex-col justify-between gap-2.5">
              <div>
                <h2 className="text-base md:text-lg font-bold text-white leading-snug line-clamp-2">
                  {mediaInfo.title}
                </h2>
                <div className="flex flex-wrap items-center gap-2.5 mt-1.5 text-xs text-slate-400">
                  <span className="text-slate-200 font-medium">{mediaInfo.uploader}</span>
                  <span>·</span>
                  <span>{mediaInfo.extractor}</span>
                  {mediaInfo.viewCount && (
                    <>
                      <span>·</span>
                      <span className="flex items-center gap-1">
                        <Eye className="w-3.5 h-3.5" />
                        {formatViews(mediaInfo.viewCount)}
                      </span>
                    </>
                  )}
                  {mediaInfo.isPlaylist && (
                    <span className="px-2 py-0.5 rounded-md bg-white/10 text-white font-semibold">
                      {mediaInfo.playlistCount}{tx(" tracks", " parça")}
                    </span>
                  )}
                </div>
              </div>

              {!mediaInfo.isPlaylist && mediaInfo.url.includes("list=") && (
                <div className="p-2.5 rounded-xl bg-white/[0.04] border border-white/10 flex flex-wrap items-center justify-between gap-2">
                  <span className="text-xs text-slate-300">
                    {tx("This link belongs to a playlist.", "Bu bağlantı bir oynatma listesine ait.")}
                  </span>
                  <button
                    type="button"
                    onClick={() => handleAnalyzeUrl(mediaInfo.url, true)}
                    className="tk-btn-accent h-7 px-3 rounded-lg text-xs flex items-center gap-1.5 cursor-pointer"
                  >
                    <ListMusic className="w-3.5 h-3.5" />
                    <span>{tx("Load Whole Playlist", "Tüm Listeyi Yükle")}</span>
                  </button>
                </div>
              )}
            </div>
          </div>

          {/* Mode Tabs + Flags */}
          <div className="flex flex-wrap items-center justify-between gap-3 pt-4 border-t border-white/[0.07]">
            <div className="inline-flex p-1 rounded-xl bg-black/30 border border-white/[0.08] gap-1">
              <button
                type="button"
                onClick={() => setMode("audio")}
                className={`px-4 py-1.5 rounded-lg text-xs font-semibold flex items-center gap-1.5 cursor-pointer ${
                  mode === "audio" ? "tk-chip-active" : "text-slate-400 hover:text-white"
                }`}
              >
                <Headphones className="w-3.5 h-3.5" />
                <span>{tx("Music / Audio", "Müzik / Ses")}</span>
              </button>
              <button
                type="button"
                onClick={() => setMode("video")}
                className={`px-4 py-1.5 rounded-lg text-xs font-semibold flex items-center gap-1.5 cursor-pointer ${
                  mode === "video" ? "tk-chip-active" : "text-slate-400 hover:text-white"
                }`}
              >
                <Film className="w-3.5 h-3.5" />
                <span>Video</span>
              </button>
              {!mediaInfo.isPlaylist && !!mediaInfo.duration && (
                <button
                  type="button"
                  onClick={() => setMode("clip")}
                  className={`px-4 py-1.5 rounded-lg text-xs font-semibold flex items-center gap-1.5 cursor-pointer ${
                    mode === "clip" ? "tk-chip-active" : "text-slate-400 hover:text-white"
                  }`}
                >
                  <Scissors className="w-3.5 h-3.5" />
                  <span>{tx("Clip", "Klip")}</span>
                </button>
              )}
              <button
                type="button"
                onClick={chooseCover}
                className={`px-4 py-1.5 rounded-lg text-xs font-semibold flex items-center gap-1.5 cursor-pointer ${
                  mode === "cover" ? "tk-chip-active" : "text-slate-400 hover:text-white"
                }`}
              >
                <ImageIcon className="w-3.5 h-3.5" />
                <span>{tx("Cover", "Kapak")}</span>
              </button>
            </div>

            {mode !== "cover" && <div className="flex flex-wrap items-center gap-4 text-xs text-slate-300">
              <label className="flex items-center gap-1.5 cursor-pointer">
                <input
                  type="checkbox"
                  checked={embedThumb}
                  onChange={(e) => setEmbedThumb(e.target.checked)}
                  className="accent-white w-3.5 h-3.5"
                />
                <span>{tx("Cover Art", "Kapak Resmi")}</span>
              </label>
              <label className="flex items-center gap-1.5 cursor-pointer">
                <input
                  type="checkbox"
                  checked={embedMeta}
                  onChange={(e) => setEmbedMeta(e.target.checked)}
                  className="accent-white w-3.5 h-3.5"
                />
                <span>{tx("Metadata", "Meta Veri")}</span>
              </label>
              {mode !== "clip" && <label className="flex items-center gap-1.5 cursor-pointer">
                <input
                  type="checkbox"
                  checked={downloadSubsInVideo}
                  onChange={(e) => setDownloadSubsInVideo(e.target.checked)}
                  className="accent-white w-3.5 h-3.5"
                />
                <span>
                  {mode === "audio" ? tx("Download with Subtitles / Lyrics (.lrc/.srt)", "Altyazı / Sözlerle İndir (.lrc/.srt)") : tx("Download with Subtitles", "Altyazı ile İndir")}
                </span>
              </label>}
            </div>}
          </div>

          {mode === "clip" && !!mediaInfo.duration && (
            <>
              <ClipEditor
                key={mediaInfo.url}
                url={mediaInfo.url}
                duration={mediaInfo.duration}
                poster={mediaInfo.thumbnail}
                range={clipRange ?? [0, mediaInfo.duration]}
                onRange={setClipRange}
              />
              <div className="flex items-center gap-2 text-xs text-slate-400">
                <span>{tx("Save as", "Kaydet:")}</span>
                {(["video", "audio"] as const).map((k) => (
                  <button
                    key={k}
                    type="button"
                    onClick={() => setClipKind(k)}
                    className={`h-8 px-3.5 rounded-lg text-xs font-semibold flex items-center gap-1.5 cursor-pointer ${clipKind === k ? "tk-chip-active" : "tk-chip"}`}
                  >
                    {k === "video" ? <Film className="w-3.5 h-3.5" /> : <Headphones className="w-3.5 h-3.5" />}
                    <span>{k === "video" ? "Video" : tx("Only the sound", "Yalnızca ses")}</span>
                  </button>
                ))}
              </div>
            </>
          )}

          {/* Formats Grid */}
          {mode === "cover" ? (
            <p className="text-xs text-slate-400">
              {tx("Only the cover picture is saved, in the largest size the site has. The video isn't downloaded.", "Yalnızca kapak fotoğrafı, sitedeki en büyük boyutuyla kaydedilir. Video indirilmez.")}
            </p>
          ) : kind === "audio" ? (
            <div className="grid grid-cols-2 sm:grid-cols-3 lg:grid-cols-4 gap-2.5">
              {mediaInfo.audioPresets.map((preset) => {
                const active = selectedAudioPresetId === preset.id;
                return (
                  <button
                    key={preset.id}
                    type="button"
                    onClick={() => setSelectedAudioPresetId(preset.id)}
                    className={`p-3 rounded-xl text-left cursor-pointer ${
                      active ? "tk-chip-active" : "tk-chip"
                    }`}
                  >
                    <p className="font-semibold text-xs sm:text-sm text-white">{preset.label}</p>
                    <p className="text-[11px] text-slate-400 mt-0.5 line-clamp-1">
                      {preset.description}
                    </p>
                  </button>
                );
              })}
            </div>
          ) : (
            <div className="space-y-4">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <span className="text-xs text-slate-400">{tx("Resolution", "Çözünürlük")}</span>
                <div className="flex items-center gap-1">
                  {(["mp4", "mkv", "webm"] as const).map((c) => (
                    <button
                      key={c}
                      type="button"
                      onClick={() => setSelectedContainer(c)}
                      className={`px-2.5 py-1 rounded-lg text-[11px] font-semibold uppercase cursor-pointer ${
                        selectedContainer === c ? "tk-chip-active" : "tk-chip"
                      }`}
                    >
                      {c}
                    </button>
                  ))}
                </div>
              </div>

              <div className="grid grid-cols-2 sm:grid-cols-3 lg:grid-cols-4 gap-2.5">
                {mediaInfo.videoFormats.map((fmt) => {
                  const active = selectedVideoHeight === fmt.height;
                  return (
                    <button
                      key={fmt.height}
                      type="button"
                      onClick={() => setSelectedVideoHeight(fmt.height)}
                      className={`p-3 rounded-xl text-left cursor-pointer ${
                        active ? "tk-chip-active" : "tk-chip"
                      }`}
                    >
                      <p className="font-semibold text-xs sm:text-sm text-white">{fmt.qualityLabel}</p>
                      <div className="flex items-center justify-between text-[11px] text-slate-400 mt-1">
                        <span>{fmt.fps ? `${Math.round(fmt.fps)} FPS` : "Auto"}</span>
                        {mode !== "clip" && <span className="font-mono">{formatBytes(fmt.filesizeApprox)}</span>}
                      </div>
                    </button>
                  );
                })}
              </div>

              <div className="p-3.5 rounded-xl bg-black/25 border border-white/[0.07] space-y-2.5">
                <div className="flex flex-wrap gap-x-8 gap-y-3">
                  <div className="space-y-2">
                    <p className="text-xs font-semibold text-slate-200">{tx("Video codec", "Video kodeki")}</p>
                    <div className="flex flex-wrap gap-1.5">
                      {videoCodecs.map((c) => (
                        <button
                          key={c.label}
                          type="button"
                          aria-pressed={videoCodec.id === c.id}
                          onClick={() => pickCodecs({ ...codecs, video: c.id })}
                          className={`px-3 py-1.5 rounded-lg text-xs font-medium cursor-pointer ${videoCodec.id === c.id ? "tk-chip-active" : "tk-chip"}`}
                        >
                          {c.label}
                        </button>
                      ))}
                    </div>
                  </div>
                  <div className="space-y-2">
                    <p className="text-xs font-semibold text-slate-200">{tx("Sound codec", "Ses kodeki")}</p>
                    <div className="flex flex-wrap gap-1.5">
                      {soundCodecs.map((c) => (
                        <button
                          key={c.label}
                          type="button"
                          aria-pressed={soundCodec.id === c.id}
                          onClick={() => pickCodecs({ ...codecs, sound: c.id })}
                          className={`px-3 py-1.5 rounded-lg text-xs font-medium cursor-pointer ${soundCodec.id === c.id ? "tk-chip-active" : "tk-chip"}`}
                        >
                          {c.label}
                        </button>
                      ))}
                    </div>
                  </div>
                </div>
                <p className="text-[11px] text-slate-400">
                  {videoCodec.hint}
                  {videoCodec.id && mode !== "clip" &&
                    ` ${tx("If the site doesn't have it at this quality, the video is converted after the download; long or 4K videos take a while.", "Site bu kalitede vermiyorsa video indikten sonra dönüştürülür; uzun ya da 4K videolarda zaman alır.")}`}
                </p>
              </div>

              {/* Clean Aspect Ratio Row */}
              <div className="p-3.5 rounded-xl bg-black/25 border border-white/[0.07] space-y-2.5">
                <div className="flex items-center gap-1.5 text-xs font-semibold text-slate-200">
                  <Crop className="w-3.5 h-3.5" style={{ color: "var(--tk-primary)" }} />
                  <span>{tx("Aspect Ratio (FFmpeg)", "En-Boy Oranı (FFmpeg)")}</span>
                </div>
                <div className="flex flex-wrap gap-1.5">
                  {ASPECT_RATIO_OPTIONS.map((opt) => (
                    <button
                      key={opt.id}
                      type="button"
                      onClick={() => setAspectRatio(opt.id)}
                      className={`px-3 py-1.5 rounded-lg text-xs font-medium cursor-pointer ${
                        aspectRatio === opt.id ? "tk-chip-active" : "tk-chip"
                      }`}
                    >
                      {opt.label}
                    </button>
                  ))}
                </div>

                {aspectRatio === "custom" && (
                  <div className="flex items-center gap-2 pt-1 text-xs">
                    <input
                      type="number"
                      min={128}
                      max={3840}
                      step={2}
                      value={customWidth}
                      onChange={(e) => setCustomWidth(Number(e.target.value) || 1280)}
                      className="tk-input w-24 h-8 px-2.5 rounded-lg font-mono"
                    />
                    <span className="text-slate-500">×</span>
                    <input
                      type="number"
                      min={128}
                      max={3840}
                      step={2}
                      value={customHeight}
                      onChange={(e) => setCustomHeight(Number(e.target.value) || 720)}
                      className="tk-input w-24 h-8 px-2.5 rounded-lg font-mono"
                    />
                  </div>
                )}

                {aspectRatio !== "original" && (
                  <div className="flex flex-wrap items-center gap-1.5 pt-1">
                    <span className="text-[11px] text-slate-400 mr-1">{tx("Fit:", "Sığdırma:")}</span>
                    {FIT_MODES.map((fm) => (
                      <button
                        key={fm.id}
                        type="button"
                        onClick={() => setFitMode(fm.id)}
                        className={`px-2.5 py-1 rounded-lg text-[11px] font-medium cursor-pointer ${
                          fitMode === fm.id ? "tk-chip-active" : "tk-chip"
                        }`}
                      >
                        {fm.label}
                      </button>
                    ))}
                  </div>
                )}
              </div>
            </div>
          )}

          {/* YouTube Subtitle Studio */}
          {!mediaInfo.isPlaylist && mode !== "cover" && mode !== "clip" && (
            <div className="p-3.5 rounded-xl bg-black/25 border border-white/[0.07] space-y-2.5">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <span className="text-xs font-semibold text-slate-200 flex items-center gap-1.5">
                  <Subtitles className="w-3.5 h-3.5" style={{ color: "var(--tk-secondary)" }} />
                  <span>{tx("YouTube Subtitles", "YouTube Altyazıları")}</span>
                </span>
                {mediaInfo.subtitles.length > 0 && (
                  <label className="flex items-center gap-1.5 text-[11px] text-slate-400 cursor-pointer">
                    <input
                      type="checkbox"
                      checked={showAutoSubs}
                      onChange={(e) => setShowAutoSubs(e.target.checked)}
                      className="accent-white w-3 h-3"
                    />
                    <span>{tx("Automatic subtitles", "Otomatik altyazılar")}</span>
                  </label>
                )}
              </div>

              {visibleSubtitles.length === 0 ? (
                <p className="text-[11px] text-slate-500">
                  {tx("There are no official subtitles. Tick the box to use the automatic ones.", "Resmi altyazı yok — otomatik altyazıları açmak için kutuyu işaretleyebilirsin.")}
                </p>
              ) : (
                <div className="flex flex-wrap items-center gap-2">
                  <select
                    value={
                      selectedSubtitleTrack
                        ? `${selectedSubtitleTrack.lang}:${selectedSubtitleTrack.isAuto ? "1" : "0"}`
                        : ""
                    }
                    onChange={(e) => setSelectedSubKey(e.target.value)}
                    className="tk-input h-8 px-2.5 rounded-lg text-xs min-w-44"
                  >
                    {visibleSubtitles.map((s) => {
                      const key = `${s.lang}:${s.isAuto ? "1" : "0"}`;
                      return (
                        <option key={key} value={key}>
                          {s.name} ({s.lang}) {s.isAuto ? tx("· Auto", "· Oto") : tx("· Official", "· Resmi")}
                        </option>
                      );
                    })}
                  </select>

                  <div className="inline-flex rounded-lg bg-black/40 border border-white/10 p-0.5">
                    {(["srt", "vtt", "txt"] as const).map((fmt) => (
                      <button
                        key={fmt}
                        type="button"
                        onClick={() => setSubFormat(fmt)}
                        className={`px-2 py-0.5 rounded-md text-[11px] font-semibold uppercase cursor-pointer ${
                          subFormat === fmt ? "tk-chip-active" : "text-slate-400"
                        }`}
                      >
                        .{fmt}
                      </button>
                    ))}
                  </div>

                  <button
                    type="button"
                    disabled={subLoading}
                    onClick={handleDownloadSubtitleDirect}
                    className="tk-btn-ghost h-8 px-3 rounded-lg text-xs font-medium flex items-center gap-1.5 cursor-pointer"
                  >
                    {subLoading ? (
                      <Loader2 className="w-3.5 h-3.5 animate-spin" />
                    ) : (
                      <Download className="w-3.5 h-3.5" />
                    )}
                    <span>{tx("Download", "İndir")}</span>
                  </button>

                  <button
                    type="button"
                    disabled={subLoading}
                    onClick={handleOpenSubtitleStudio}
                    className="tk-btn-accent h-8 px-3 rounded-lg text-xs flex items-center gap-1.5 cursor-pointer"
                  >
                    <FileText className="w-3.5 h-3.5" />
                    <span>{tx("Read & Edit", "Oku & Düzenle")}</span>
                  </button>
                </div>
              )}

              {subEditorOpen && (
                <div className="pt-2 space-y-2 border-t border-white/[0.08]">
                  <div className="flex flex-wrap items-center gap-2">
                    <div className="relative flex-1 min-w-48">
                      <Search className="w-3.5 h-3.5 text-slate-400 absolute left-2.5 top-1/2 -translate-y-1/2" />
                      <input
                        type="text"
                        value={subSearchTerm}
                        onChange={(e) => setSubSearchTerm(e.target.value)}
                        placeholder={tx("Search in the text...", "Metinde ara...")}
                        className="tk-input w-full h-8 pl-8 pr-16 rounded-lg text-xs"
                      />
                      {subSearchTerm.trim() && (
                        <span className="absolute right-2.5 top-1/2 -translate-y-1/2 text-[10px] font-mono text-slate-300">
                          {subMatchCount}
                        </span>
                      )}
                    </div>
                    <button
                      type="button"
                      onClick={() => {
                        navigator.clipboard?.writeText(subContent);
                        onNotify("success", tx("Copied", "Kopyalandı"), tx("Copied to the clipboard.", "Panoya kopyalandı."));
                      }}
                      className="tk-btn-ghost h-8 px-2.5 rounded-lg text-xs flex items-center gap-1 cursor-pointer"
                    >
                      <Copy className="w-3.5 h-3.5" />
                      <span>{tx("Copy", "Kopyala")}</span>
                    </button>
                    <button
                      type="button"
                      onClick={handleSaveEditedSubtitle}
                      className="tk-btn-primary h-8 px-3 rounded-lg text-xs flex items-center gap-1 cursor-pointer"
                    >
                      <Save className="w-3.5 h-3.5" />
                      <span>{tx("Save", "Kaydet")}</span>
                    </button>
                    <button
                      type="button"
                      onClick={() => setSubEditorOpen(false)}
                      className="p-1.5 text-slate-400 hover:text-white cursor-pointer"
                    >
                      <X className="w-4 h-4" />
                    </button>
                  </div>
                  <textarea
                    rows={8}
                    value={subContent}
                    onChange={(e) => setSubContent(e.target.value)}
                    className="tk-input w-full p-2.5 rounded-lg text-xs font-mono leading-relaxed"
                  />
                </div>
              )}
            </div>
          )}

          <MissingSongs songs={mediaInfo.missing} listCut={mediaInfo.listCut} unchecked={mediaInfo.unchecked} />

          {/* Playlist Track Selector */}
          {mediaInfo.isPlaylist && mediaInfo.entries.length > 0 && (
            <div className="space-y-2.5 pt-3 border-t border-white/[0.07]">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <div className="flex flex-wrap items-center gap-3 text-xs">
                  <span className="font-semibold text-white">
                    {Object.values(selectedEntries).filter(Boolean).length} / {mediaInfo.entries.length}{tx(" selected", " seçili")}
                  </span>
                  {mode !== "cover" && <label
                    className="flex items-center gap-1.5 text-slate-300 cursor-pointer"
                    title={tx("Unticks the tracks you have already downloaded", "Daha önce indirdiğin parçaları otomatik olarak seçimden çıkarır")}
                  >
                    <input
                      type="checkbox"
                      checked={onlyMissing}
                      onChange={(e) => {
                        setOnlyMissing(e.target.checked);
                        if (e.target.checked) selectOnlyMissing();
                      }}
                      className="accent-white w-3.5 h-3.5"
                    />
                    <span>{tx("Download only missing ones", "Sadece eksikleri indir")}</span>
                  </label>}
                  <label className="flex items-center gap-1.5 text-slate-300 cursor-pointer">
                    <input
                      type="checkbox"
                      checked={createPlaylistFolder}
                      onChange={(e) => setCreatePlaylistFolder(e.target.checked)}
                      className="accent-white w-3.5 h-3.5"
                    />
                    <span>{mode === "cover" ? tx("Own folder", "Ayrı klasör") : tx("Own folder & Playlist", "Ayrı klasör & Çalma Listesi")}</span>
                  </label>
                </div>
                <div className="flex items-center gap-2 text-xs">
                  <input
                    type="text"
                    value={playlistFilter}
                    onChange={(e) => setPlaylistFilter(e.target.value)}
                    placeholder={tx("Filter...", "Filtrele...")}
                    className="tk-input h-7 px-2.5 rounded-lg text-xs"
                  />
                  <button
                    type="button"
                    onClick={() => {
                      const all: Record<string, boolean> = {};
                      mediaInfo.entries.forEach((e) => (all[e.id || e.url] = true));
                      setSelectedEntries(all);
                    }}
                    className="text-slate-300 hover:text-white cursor-pointer"
                  >
                    {tx("All", "Tümü")}
                  </button>
                  <button
                    type="button"
                    onClick={() => setSelectedEntries({})}
                    className="text-slate-500 hover:text-white cursor-pointer"
                  >
                    {tx("Clear", "Temizle")}
                  </button>
                </div>
              </div>

              {(syncChecking || syncCounts.have > 0 || syncCounts.queued > 0) && (
                <div className="flex flex-wrap items-center gap-2 text-[11px] px-2.5 py-2 rounded-lg bg-black/25 border border-white/[0.07]">
                  {syncChecking ? (
                    <span className="text-slate-400">{tx("Comparing with the files in the folder...", "Klasördeki dosyalarla karşılaştırılıyor...")}</span>
                  ) : (
                    <>
                      <span className="text-emerald-300">{syncCounts.have}{tx(" tracks already downloaded", " parça zaten indirilmiş")}</span>
                      {syncCounts.queued > 0 && (
                        <span className="text-amber-300">· {syncCounts.queued}{tx(" in the queue", " kuyrukta")}</span>
                      )}
                      <span className="text-white font-semibold">· {syncCounts.missing}{tx(" missing", " eksik")}</span>
                      <button
                        type="button"
                        onClick={selectOnlyMissing}
                        className="ml-auto text-slate-300 hover:text-white underline cursor-pointer"
                      >
                        {tx("Select only missing ones", "Sadece eksikleri seç")}
                      </button>
                    </>
                  )}
                </div>
              )}

              <div className="max-h-[460px] overflow-y-auto space-y-1 pr-1">
                {filteredEntries.slice(0, visibleEntryLimit).map((entry, idx) => {
                  const key = entry.id || entry.url;
                  const checked = !!selectedEntries[key];
                  const sync = syncMap[key]?.state;
                  return (
                    <div
                      key={key + idx}
                      onClick={() =>
                        setSelectedEntries((prev) => ({ ...prev, [key]: !prev[key] }))
                      }
                      className={`flex items-center gap-2.5 p-2 rounded-lg border cursor-pointer ${
                        checked ? "tk-chip-active" : "bg-black/20 border-transparent hover:border-white/10"
                      }`}
                    >
                      {checked ? (
                        <CheckSquare className="w-4 h-4 shrink-0" style={{ color: "var(--tk-primary)" }} />
                      ) : (
                        <Square className="w-4 h-4 text-slate-600 shrink-0" />
                      )}
                      <span className="text-[11px] font-mono text-slate-500 w-8 shrink-0">
                        {idx + 1}.
                      </span>
                      {entry.thumbnail && (
                        <img
                          src={entry.thumbnail}
                          alt=""
                          loading="lazy"
                          className="w-10 h-7 rounded object-cover shrink-0 bg-black/40"
                        />
                      )}
                      <div className="flex-1 min-w-0">
                        <p className="text-xs font-medium text-white truncate">{entry.title}</p>
                        <p className="text-[10px] text-slate-400 truncate">{entry.uploader}</p>
                      </div>
                      {(sync === "library" || sync === "file") && (
                        <span
                          title={syncMap[key]?.filePath || ""}
                          className="text-[10px] px-1.5 py-0.5 rounded bg-emerald-500/15 text-emerald-300 shrink-0"
                        >
                          {tx("Downloaded", "İndirilmiş")}
                        </span>
                      )}
                      {sync === "queued" && (
                        <span className="text-[10px] px-1.5 py-0.5 rounded bg-amber-500/15 text-amber-300 shrink-0">
                          {tx("In Queue", "Kuyrukta")}
                        </span>
                      )}
                      <span className="text-[11px] font-mono text-slate-500 shrink-0">
                        {formatDuration(entry.duration)}
                      </span>
                    </div>
                  );
                })}
              </div>

              {filteredEntries.length > visibleEntryLimit && (
                <div className="flex items-center justify-center gap-2 pt-1">
                  <button
                    type="button"
                    onClick={() => setVisibleEntryLimit((n) => n + 250)}
                    className="tk-btn-ghost h-8 px-3.5 rounded-lg text-xs cursor-pointer"
                  >
                    {tx("Show 250 More Songs (", "+250 Şarkı Daha Göster (")}{filteredEntries.length - visibleEntryLimit}{tx(" left)", " kaldı)")}
                  </button>
                  <button
                    type="button"
                    onClick={() => setVisibleEntryLimit(filteredEntries.length)}
                    className="tk-btn-accent h-8 px-3.5 rounded-lg text-xs cursor-pointer"
                  >
                    {tx("Show All (", "Tümünü Göster (")}{filteredEntries.length})
                  </button>
                </div>
              )}
            </div>
          )}

          {/* Footer CTA */}
          <div className="flex flex-wrap items-center justify-between gap-3 pt-3 border-t border-white/[0.07]">
            <span className="text-[11px] text-slate-500 font-mono truncate max-w-md">
              {settings.downloadDir}{mode === "cover" && "\\Covers"}
            </span>
            <button
              type="button"
              disabled={queuing}
              onClick={handleConfirmDownload}
              className="tk-btn-primary h-10 px-6 rounded-xl text-xs sm:text-sm flex items-center gap-2 cursor-pointer disabled:opacity-50"
            >
              {queuing ? <Loader2 className="w-4 h-4 animate-spin" /> : <Download className="w-4 h-4" />}
              <span>
                {mode === "cover"
                  ? mediaInfo.isPlaylist ? tx("Download Covers", "Kapakları İndir") : tx("Download Cover", "Kapağı İndir")
                  : mediaInfo.isPlaylist
                  ? tx("Download Selected in Order", "Seçilenleri Sırayla İndir")
                  : mode === "clip"
                    ? tx("Download Clip", "Klibi İndir")
                  : mode === "audio"
                    ? tx("Download Music", "Müziği İndir")
                    : tx("Download Video", "Videoyu İndir")}
              </span>
            </button>
          </div>
        </section>
      )}

      {/* Clean Search Results Grid (Download Only) */}
      {!loading && searchResults.length > 0 && (
        <section className="space-y-3">
          <p className="text-xs font-semibold text-slate-400">
            {tx("Search Results (", "Arama Sonuçları (")}{searchResults.length})
          </p>
          <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-3 xl:grid-cols-4 gap-3.5">
            {searchResults.map((item) => (
              <div key={item.id} className="tk-card rounded-xl overflow-hidden flex flex-col group">
                <div
                  onClick={() => {
                    setQuery(item.url);
                    handleAnalyzeUrl(item.url, false);
                  }}
                  className="relative aspect-video bg-black/50 overflow-hidden cursor-pointer"
                >
                  {item.thumbnail ? (
                    <img
                      src={item.thumbnail}
                      alt=""
                      loading="lazy"
                      className="w-full h-full object-cover group-hover:scale-105 transition-transform duration-300"
                    />
                  ) : (
                    <div className="w-full h-full flex items-center justify-center text-slate-600">
                      <Film className="w-8 h-8" />
                    </div>
                  )}
                  {item.duration && (
                    <span className="absolute bottom-1.5 right-1.5 px-1.5 py-0.5 rounded bg-black/80 text-[10px] font-mono text-white">
                      {formatDuration(item.duration)}
                    </span>
                  )}
                </div>

                <div className="p-3 flex-1 flex flex-col justify-between gap-2.5">
                  <div>
                    <h3 title={item.title} className="text-xs font-semibold text-white line-clamp-2">
                      {item.title}
                    </h3>
                    <p className="text-[11px] text-slate-400 mt-1 truncate">{item.uploader}</p>
                  </div>

                  <div className="grid grid-cols-[1fr_1fr_auto] gap-1.5 pt-2 border-t border-white/[0.06]">
                    <button
                      type="button"
                      onClick={() =>
                        onStartDownload({
                          url: item.url,
                          title: item.title,
                          uploader: item.uploader,
                          thumbnail: item.thumbnail,
                          duration: item.duration,
                          mode: "audio",
                          audioFormat: "mp3",
                          audioBitrate: "320",
                          qualityLabel: "MP3 · 320 kbps",
                          embedThumbnail: settings.embedThumbnail,
                          embedMetadata: settings.embedMetadata,
                          outputDir: settings.downloadDir,
                        })
                      }
                      className="tk-btn-ghost py-1.5 rounded-lg text-[11px] font-medium flex items-center justify-center gap-1 cursor-pointer"
                    >
                      <Headphones className="w-3 h-3" />
                      <span>MP3</span>
                    </button>
                    <button
                      type="button"
                      onClick={() => {
                        setQuery(item.url);
                        handleAnalyzeUrl(item.url, false);
                      }}
                      className="tk-btn-primary py-1.5 rounded-lg text-[11px] flex items-center justify-center gap-1 cursor-pointer"
                    >
                      <Download className="w-3 h-3" />
                      <span>{tx("Download", "İndir")}</span>
                    </button>
                    <button
                      type="button"
                      disabled={queuing}
                      onClick={() => saveCovers([item])}
                      title={tx("Download only the cover", "Yalnızca kapağı indir")}
                      aria-label={tx("Download only the cover", "Yalnızca kapağı indir")}
                      className="tk-btn-ghost px-2 rounded-lg flex items-center justify-center cursor-pointer disabled:opacity-50"
                    >
                      <ImageIcon className="w-3.5 h-3.5" />
                    </button>
                  </div>
                </div>
              </div>
            ))}
          </div>
        </section>
      )}
    </div>
  );
};
