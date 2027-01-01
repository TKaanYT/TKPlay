export interface VideoFormatOption {
  formatId: string;
  qualityLabel: string;
  height: number;
  width: number;
  fps?: number | null;
  ext: string;
  vcodec: string;
  acodec: string;
  hasAudio: boolean;
  filesizeApprox?: number | null;
  tbr?: number | null;
}

export interface AudioPresetOption {
  id: string;
  label: string;
  description: string;
  format: string;
  bitrate: string;
}

export interface SubtitleTrack {
  lang: string;
  name: string;
  isAuto: boolean;
}

export interface LyricCue {
  startSec: number;
  endSec?: number | null;
  text: string;
}

export interface TrackLyrics {
  source: "local" | "lrclib" | "youtube";
  synced: boolean;
  language: string;
  rawLrc: string;
  cues: LyricCue[];
  savedPath?: string | null;
}

export interface PlaylistSyncStatus {
  key: string;
  state: "library" | "file" | "queued" | "missing";
  filePath?: string | null;
}

export interface PlaylistEntry {
  id: string;
  url: string;
  title: string;
  uploader: string;
  duration?: number | null;
  thumbnail?: string | null;
}

export interface MediaInfo {
  id: string;
  url: string;
  title: string;
  uploader: string;
  duration?: number | null;
  thumbnail?: string | null;
  viewCount?: number | null;
  uploadDate?: string | null;
  description?: string | null;
  extractor: string;
  isPlaylist: boolean;
  playlistCount: number;
  entries: PlaylistEntry[];
  videoFormats: VideoFormatOption[];
  audioPresets: AudioPresetOption[];
  subtitles: SubtitleTrack[];
  referer?: string | null;
  missing: MissingSong[];
  listCut: boolean;
  unchecked: number;
}

/** A song of a Spotify-like list that isn't on YouTube. */
export interface MissingSong {
  title: string;
  artist: string;
  url?: string | null;
}

export interface SearchResult {
  id: string;
  url: string;
  title: string;
  uploader: string;
  duration?: number | null;
  thumbnail?: string | null;
  viewCount?: number | null;
}

export interface StreamOption {
  qualityLabel: string;
  height: number;
  ext: string;
  formatId: string;
  hasAudio: boolean;
}

export interface ResolvedStream {
  title: string;
  uploader: string;
  thumbnail?: string | null;
  duration?: number | null;
  sourceUrl: string;
  qualityLabel: string;
  mediaType: "video" | "audio";
  proxyUrl: string;
  audioProxyUrl?: string | null;
  availableQualities: StreamOption[];
}

export type AspectRatioOption = "original" | "16:9" | "9:16" | "4:3" | "1:1" | "21:9" | "custom";
export type FitModeOption = "crop" | "pad" | "stretch";

export type VideoCodec = "h264" | "h265" | "vp9" | "av1";
export type SoundCodec = "aac" | "opus" | "mp3";

export interface DownloadRequest {
  url: string;
  title: string;
  uploader: string;
  thumbnail?: string | null;
  duration?: number | null;
  mode: "video" | "audio";
  formatId?: string | null;
  maxHeight?: number | null;
  container?: string | null;
  audioFormat?: string | null;
  audioBitrate?: string | null;
  qualityLabel: string;
  embedThumbnail: boolean;
  embedMetadata: boolean;
  outputDir?: string | null;
  aspectRatio?: AspectRatioOption | null;
  customWidth?: number | null;
  customHeight?: number | null;
  fitMode?: FitModeOption | null;
  playlistName?: string | null;
  playlistId?: string | null;
  downloadSubtitles?: boolean;
  speedLimit?: string | null;
  referer?: string | null;
  /** Only this part is downloaded: start and end in seconds. */
  clip?: [number, number] | null;
  /** The codecs inside a video; null: as the site gives them. */
  videoCodec?: VideoCodec | null;
  soundCodec?: SoundCodec | null;
}

export interface DownloadTask {
  id: string;
  url: string;
  title: string;
  uploader: string;
  thumbnail?: string | null;
  duration?: number | null;
  mode: "video" | "audio";
  qualityLabel: string;
  status: "queued" | "downloading" | "merging" | "paused" | "completed" | "failed" | "cancelled";
  progress: number;
  speed: string;
  eta: string;
  totalSize: string;
  filePath?: string | null;
  errorMessage?: string | null;
  retries: number;
  createdAt: string;
}

export interface DownloadQueueSnapshot {
  tasks: DownloadTask[];
  globalPaused: boolean;
  maxConcurrent: number;
}

export interface LibraryItem {
  id: string;
  title: string;
  uploader: string;
  sourceUrl: string;
  thumbnail?: string | null;
  filePath: string;
  mediaType: "audio" | "video";
  format: string;
  qualityLabel: string;
  duration?: number | null;
  fileSize: number;
  isFavorite: boolean;
  playCount: number;
  addedAt: string;
}

export interface Playlist {
  id: string;
  name: string;
  description: string;
  itemCount: number;
  coverThumbnail?: string | null;
  createdAt: string;
}

export interface LinkedFolder {
  id: string;
  name: string;
  folderPath: string;
  trackCount: number;
  addedAt: string;
}

export interface FolderTrack {
  id: string;
  title: string;
  filePath: string;
  fileName: string;
  ext: string;
  mediaType: "audio" | "video";
  fileSize: number;
  folderName: string;
}

export interface CustomFolderPlaylist {
  id: string;
  name: string;
  trackCount: number;
  createdAt: string;
}

export interface OnlinePlaylist {
  id: string;
  name: string;
  url: string;
  thumbnail?: string | null;
  trackCount: number;
  addedAt: string;
}

export interface BrowserExtension {
  id: string;
  name: string;
  description: string;
  version: string;
  author: string;
  matchPattern: string;
  jsCode: string;
  cssCode: string;
  enabled: boolean;
  isBuiltin: boolean;
  createdAt: string;
}

export interface BrowserTabInfo {
  id: string;
  title: string;
  url: string;
  incognito: boolean;
  loading: boolean;
}

export interface BrowserFileDownload {
  id: string;
  fileName: string;
  url: string;
  filePath: string;
  status: "downloading" | "completed" | "failed";
  startedAt: string;
}

export interface BrowserStateSnapshot {
  tabs: BrowserTabInfo[];
  activeTabId?: string | null;
  blockedAdsCount: number;
  browserDownloadDir: string;
  browserDownloads: BrowserFileDownload[];
}

export interface EngineStatus {
  ytDlpAvailable: boolean;
  ytDlpVersion?: string | null;
  ytDlpPath?: string | null;
  ffmpegAvailable: boolean;
  ffmpegVersion?: string | null;
  ffmpegPath?: string | null;
  proxyPort: number;
  defaultDownloadDir: string;
}

export interface EngineUpdateProgress {
  stage: string;
  progress: number;
  message: string;
}

export interface AppSettings {
  downloadDir: string;
  maxConcurrentDownloads: number;
  defaultMode: "audio" | "video";
  defaultVideoHeight: number;
  defaultAudioFormat: string;
  defaultAudioBitrate: string;
  embedThumbnail: boolean;
  embedMetadata: boolean;
  autoRetryCount: number;
  ambientEffects: boolean;
  cielNotifications: boolean;
  clipboardWatcher: boolean;
  speedLimit: string;
  cookiesBrowser: string;
  themeId: string;
  amoledMode: boolean;
  bgMode: "tensura" | "theme" | "amoled" | "solid" | "image";
  bgColor: string;
  bgImagePath: string;
  bgBlur: number;
  bgDim: number;
  cardOpacity: number;
  uiRadius: "sharp" | "balanced" | "soft";
  uiDensity: "compact" | "normal" | "spacious";
  showPlayerThumbnail: boolean;
  /** "auto" follows Windows. */
  language: "auto" | "en" | "tr";
  closeToTray: boolean;
  minimizeToTray: boolean;
  autoUpdate: boolean;
  remoteEnabled: boolean;
  remotePort: number;
  micDeviceId: string;
  micGain: number;
  micThresholdDb: number;
  audioOutputDeviceId: string;
  audioOutputLabel: string;
}

/** A newer TKPlay version on GitHub. */
export interface AppUpdate {
  version: string;
  notes: string;
  /** Downloaded percentage. */
  progress: number;
  /** Downloaded and checked; can be installed. */
  ready: boolean;
}

export interface RemoteStatus {
  running: boolean;
  port: number;
  discoveryPort: number;
  passwordSet: boolean;
  addresses: string[];
  hostName: string;
  hostFingerprint?: string | null;
  devices: { id: string; name: string; pairedAt: string; lastSeen?: string | null }[];
  lockedSeconds: number;
  error?: string | null;
}

export interface RemoteNowPlaying {
  trackId: string | null;
  title: string | null;
  artist: string | null;
  thumbnail: string | null;
  filePath?: string | null;
  mediaType: string | null;
  isPlaying: boolean;
  position: number;
  duration: number;
  volume: number;
  muted: boolean;
  shuffle: boolean;
  loop: boolean;
  queueIndex: number;
  queue: { id: string; title: string; artist: string; duration: number | null }[];
}

export interface PlayerTrack {
  id: string;
  title: string;
  uploader: string;
  thumbnail?: string | null;
  duration?: number | null;
  mediaType: "video" | "audio";
  source: "online" | "local";
  sourceUrl: string;
  filePath?: string | null;
  proxyUrl: string;
  audioProxyUrl?: string | null;
  qualityLabel: string;
  availableQualities?: StreamOption[];
  libraryId?: string;
}

export interface BrowserActionEvent {
  action: "inspect" | "playlist" | "quick_audio" | "save_playlist" | "stream" | "url_changed";
  url: string;
  referer?: string | null;
}

export interface RecognizedTrack {
  matched: boolean;
  title: string;
  artist: string;
  album?: string | null;
  releaseYear?: string | null;
  genre?: string | null;
  label?: string | null;
  coverArt?: string | null;
  shazamUrl?: string | null;
  youtubeQuery: string;
  lyricsSnippet: string[];
  retryMs?: number | null;
  recognizedAt: string;
}

export type CopyrightLevel =
  | "allowed"
  | "allowed_non_commercial"
  | "claim"
  | "block"
  | "unknown";

export interface CopyrightReport {
  track: RecognizedTrack;
  level: CopyrightLevel;
  evidence: { tone: "good" | "bad" | "info"; text: string; url?: string | null }[];
  creditText?: string | null;
}

export interface StudioAnalysis {
  duration: number;
  snrDb: number;
  speechDb: number;
  pitchHz?: number | null;
  autoEq: number[];
}

export interface StudioParams {
  denoise: number;
  pitch: number;
  formant: number;
  eq: number[];
  level: boolean;
}

export type NavTab =
  | "browser"
  | "discover"
  | "downloads"
  | "recognizer"
  | "copyright"
  | "studio"
  | "folders"
  | "online_playlists"
  | "player"
  | "library"
  | "settings";

export interface ToastNotice {
  id: string;
  kind: "info" | "success" | "error";
  title: string;
  message: string;
}
