import { invoke } from "@tauri-apps/api/core";
import type {
  AppSettings,
  AppUpdate,
  BrowserExtension,
  BrowserStateSnapshot,
  CopyrightReport,
  StudioAnalysis,
  StudioParams,
  CustomFolderPlaylist,
  DownloadQueueSnapshot,
  DownloadRequest,
  DownloadTask,
  EngineStatus,
  FolderTrack,
  LibraryItem,
  LinkedFolder,
  MediaInfo,
  OnlinePlaylist,
  Playlist,
  ResolvedStream,
  SearchResult,
  TrackLyrics,
  PlaylistSyncStatus,
  RecognizedTrack,
  RemoteNowPlaying,
  RemoteStatus,
} from "./types";

export const api = {
  getEngineStatus: () => invoke<EngineStatus>("get_engine_status"),
  updateYtDlpEngine: () => invoke<string>("update_yt_dlp_engine"),
  inspectUrl: (url: string, allowPlaylist = false, referer?: string | null) =>
    invoke<MediaInfo>("inspect_url", { url, allowPlaylist, referer: referer || null }),
  searchMedia: (query: string, limit = 12) =>
    invoke<SearchResult[]>("search_media", { query, limit }),
  resolveStream: (url: string, mode: "video" | "audio", preferredHeight?: number) =>
    invoke<ResolvedStream>("resolve_stream", { url, mode, preferredHeight }),
  prefetchStream: (url: string) => invoke<void>("prefetch_stream", { url }),
  getMediaBase: () => invoke<string>("get_media_base"),
  getLocalMediaUrl: (filePath: string) =>
    invoke<string>("get_local_media_url", { filePath }),
  launchInstallerUpgrade: (installerPath: string) =>
    invoke<void>("launch_installer_upgrade", { installerPath }),
  getAppUpdate: () => invoke<AppUpdate | null>("get_app_update"),
  checkAppUpdate: () => invoke<AppUpdate | null>("check_app_update"),
  installAppUpdate: () => invoke<void>("install_app_update"),
  backupDatabase: (targetDir: string) =>
    invoke<string>("backup_database", { targetDir }),
  startDownload: (request: DownloadRequest) =>
    invoke<DownloadTask>("start_download", { request }),
  getDownloadSnapshot: () => invoke<DownloadQueueSnapshot>("get_download_snapshot"),
  listDownloads: () => invoke<DownloadTask[]>("list_downloads"),
  retryDownload: (taskId: string) => invoke<void>("retry_download", { taskId }),
  pauseDownload: (taskId: string) => invoke<void>("pause_download", { taskId }),
  resumeDownload: (taskId: string) => invoke<void>("resume_download", { taskId }),
  pauseAllDownloads: () => invoke<DownloadQueueSnapshot>("pause_all_downloads"),
  resumeAllDownloads: () => invoke<DownloadQueueSnapshot>("resume_all_downloads"),
  cancelDownload: (taskId: string) =>
    invoke<DownloadQueueSnapshot>("cancel_download", { taskId }),
  removeDownloads: (taskIds: string[]) =>
    invoke<DownloadQueueSnapshot>("remove_downloads", { taskIds }),
  clearFinishedDownloads: () => invoke<DownloadQueueSnapshot>("clear_finished_downloads"),
  convertLocalToAudio: (
    inputPath: string,
    audioFormat: string,
    audioBitrate: string,
    outputDir?: string
  ) =>
    invoke<LibraryItem>("convert_local_to_audio", {
      inputPath,
      audioFormat,
      audioBitrate,
      outputDir,
    }),
  fetchSubtitleContent: (
    url: string,
    lang: string,
    isAuto: boolean,
    format: "srt" | "vtt" | "txt"
  ) => invoke<string>("fetch_subtitle_content", { url, lang, isAuto, format }),
  exportSubtitleFile: (
    title: string,
    lang: string,
    format: "srt" | "vtt" | "txt",
    content: string,
    outputDir?: string
  ) => invoke<string>("export_subtitle_file", { title, lang, format, content, outputDir }),
  /** Saves only the cover pictures, into the Covers folder of the download folder. */
  saveCovers: (items: { url: string; title: string; thumbnail?: string | null }[], listName: string | null) =>
    invoke<{ saved: string[]; failed: number; folder: string }>("save_covers", { items, listName }),
  fetchTrackLyrics: (params: {
    filePath?: string | null;
    sourceUrl?: string | null;
    title: string;
    artist: string;
    duration?: number | null;
    forceOnline?: boolean;
    customQuery?: string | null;
  }) => invoke<TrackLyrics>("fetch_track_lyrics", params),
  saveTrackLyricsSidecar: (filePath: string, rawLrc: string) =>
    invoke<string>("save_track_lyrics_sidecar", { filePath, rawLrc }),
  browserCreateTab: (url: string, incognito = false, searchEngine = "google") =>
    invoke<BrowserStateSnapshot>("browser_create_tab", { url, incognito, searchEngine }),
  browserSwitchTab: (tabId: string) =>
    invoke<BrowserStateSnapshot>("browser_switch_tab", { tabId }),
  browserCloseTab: (tabId: string) =>
    invoke<BrowserStateSnapshot>("browser_close_tab", { tabId }),
  browserNavigateTab: (tabId: string, url: string, searchEngine = "google") =>
    invoke<BrowserStateSnapshot>("browser_navigate_tab", { tabId, url, searchEngine }),
  browserTabControl: (tabId: string, action: "back" | "forward" | "reload") =>
    invoke<void>("browser_tab_control", { tabId, action }),
  browserSetBounds: (
    x: number,
    y: number,
    width: number,
    height: number,
    visible: boolean
  ) => invoke<void>("browser_set_bounds", { x, y, width, height, visible }),
  browserGetState: () => invoke<BrowserStateSnapshot>("browser_get_state"),
  browserGetActiveUrl: () => invoke<string | null>("browser_get_active_url"),
  browserSetDownloadDir: (dir: string) =>
    invoke<BrowserStateSnapshot>("browser_set_download_dir", { dir }),
  browserClearFileDownloads: () =>
    invoke<BrowserStateSnapshot>("browser_clear_file_downloads"),
  browserReloadWithExtensions: () =>
    invoke<BrowserStateSnapshot>("browser_reload_with_extensions"),
  listExtensions: () => invoke<BrowserExtension[]>("list_extensions"),
  saveCustomExtension: (extension: BrowserExtension) =>
    invoke<BrowserExtension>("save_custom_extension", { extension }),
  toggleExtension: (id: string, enabled: boolean) =>
    invoke<void>("toggle_extension", { id, enabled }),
  deleteExtension: (id: string) => invoke<void>("delete_extension", { id }),
  importExtensionFile: (filePath: string) =>
    invoke<BrowserExtension>("import_extension_file", { filePath }),
  importExtensionFolder: (folderPath: string) =>
    invoke<BrowserExtension>("import_extension_folder", { folderPath }),
  installExtensionUrl: (url: string) =>
    invoke<BrowserExtension>("install_extension_url", { url }),
  addLinkedFolder: (folderPath: string, customName?: string) =>
    invoke<LinkedFolder>("add_linked_folder", { folderPath, customName }),
  listLinkedFolders: () => invoke<LinkedFolder[]>("list_linked_folders"),
  removeLinkedFolder: (id: string) => invoke<void>("remove_linked_folder", { id }),
  scanFolderMedia: (folderPath: string) =>
    invoke<FolderTrack[]>("scan_folder_media", { folderPath }),
  scanAllLinkedFolders: () => invoke<FolderTrack[]>("scan_all_linked_folders"),
  listCustomPlaylists: () => invoke<CustomFolderPlaylist[]>("list_custom_playlists"),
  createCustomPlaylist: (name: string) =>
    invoke<CustomFolderPlaylist>("create_custom_playlist", { name }),
  deleteCustomPlaylist: (id: string) => invoke<void>("delete_custom_playlist", { id }),
  addTracksToCustomPlaylist: (playlistId: string, tracks: FolderTrack[]) =>
    invoke<number>("add_tracks_to_custom_playlist", { playlistId, tracks }),
  removeTrackFromCustomPlaylist: (playlistId: string, filePath: string) =>
    invoke<void>("remove_track_from_custom_playlist", { playlistId, filePath }),
  getCustomPlaylistTracks: (playlistId: string) =>
    invoke<FolderTrack[]>("get_custom_playlist_tracks", { playlistId }),
  saveOnlinePlaylist: (
    name: string,
    url: string,
    thumbnail: string | null | undefined,
    trackCount: number
  ) => invoke<OnlinePlaylist>("save_online_playlist", { name, url, thumbnail, trackCount }),
  listOnlinePlaylists: () => invoke<OnlinePlaylist[]>("list_online_playlists"),
  deleteOnlinePlaylist: (id: string) => invoke<void>("delete_online_playlist", { id }),
  listLibrary: () => invoke<LibraryItem[]>("list_library"),
  toggleFavorite: (id: string) => invoke<boolean>("toggle_favorite", { id }),
  incrementPlayCount: (id: string) => invoke<void>("increment_play_count", { id }),
  deleteLibraryItem: (id: string, deleteFile: boolean) =>
    invoke<void>("delete_library_item", { id, deleteFile }),
  listPlaylists: () => invoke<Playlist[]>("list_playlists"),
  createPlaylist: (name: string, description?: string) =>
    invoke<Playlist>("create_playlist", { name, description }),
  addToPlaylist: (playlistId: string, libraryId: string) =>
    invoke<void>("add_to_playlist", { playlistId, libraryId }),
  removeFromPlaylist: (playlistId: string, libraryId: string) =>
    invoke<void>("remove_from_playlist", { playlistId, libraryId }),
  deletePlaylist: (playlistId: string) => invoke<void>("delete_playlist", { playlistId }),
  getPlaylistItems: (playlistId: string) =>
    invoke<LibraryItem[]>("get_playlist_items", { playlistId }),
  getLanguage: () => invoke<string>("get_language"),
  getSettings: () => invoke<AppSettings>("get_settings"),
  saveSettings: (settings: AppSettings) => invoke<void>("save_settings", { settings }),
  revealInFolder: (path: string) => invoke<void>("reveal_in_folder", { path }),
  remoteUpdateState: (state: RemoteNowPlaying) => invoke<void>("remote_update_state", { state }),
  remoteGetStatus: () => invoke<RemoteStatus>("remote_get_status"),
  remoteSetPassword: (password: string) => invoke<void>("remote_set_password", { password }),
  remoteRevokeDevice: (id: string) => invoke<void>("remote_revoke_device", { id }),
  remoteRevokeAll: () => invoke<void>("remote_revoke_all"),
  checkPlaylistDownloads: (
    entries: { id: string; url: string; title: string }[],
    mode: "audio" | "video",
    playlistName: string | null,
    outputDir: string | null
  ) =>
    invoke<PlaylistSyncStatus[]>("check_playlist_downloads", {
      entries,
      mode,
      playlistName,
      outputDir,
    }),
  recognizeAudioPcm: (pcmBase64: string, sampleRate?: number, sessionId?: string) =>
    invoke<RecognizedTrack>("recognize_audio_pcm", { pcmBase64, sampleRate, sessionId }),
  recognizeSystemAudio: () => invoke<RecognizedTrack>("recognize_system_audio"),
  recognizeMediaFile: (filePath: string) =>
    invoke<RecognizedTrack>("recognize_media_file", { filePath }),
  analyzeCopyright: (filePath: string) =>
    invoke<CopyrightReport>("analyze_copyright", { filePath }),
  studioOpen: (filePath: string) => invoke<StudioAnalysis>("studio_open", { filePath }),
  studioPreview: (params: StudioParams | null, start: number, length: number) =>
    invoke<string>("studio_preview", { params, start, length }),
  studioExport: (params: StudioParams, outputPath: string) =>
    invoke<void>("studio_export", { params, outputPath }),
  takePendingOpenFiles: () => invoke<string[]>("take_pending_open_files"),
  openWindowsDefaultApps: () => invoke<void>("open_windows_default_apps"),
};
