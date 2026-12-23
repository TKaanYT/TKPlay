import React, { useCallback, useEffect, useMemo, useState } from "react";
import { open } from "@tauri-apps/plugin-dialog";
import {
  CheckSquare,
  Download,
  Film,
  FolderOpen,
  FolderPlus,
  Headphones,
  Layers,
  ListMusic,
  ListPlus,
  Play,
  Plus,
  RefreshCw,
  Search,
  Shuffle,
  Square,
  Trash2,
  X,
} from "lucide-react";
import { api } from "../api";
import { GrowingList } from "./GrowingList";
import type { CustomFolderPlaylist, FolderTrack, LinkedFolder } from "../types";
import { formatBytes, matchesSearch } from "../utils";
import { tx } from "../i18n";

interface LocalFolderPlayerViewProps {
  downloadDir: string;
  onPlayFolderTracks: (tracks: FolderTrack[], startIndex: number, shuffle?: boolean) => Promise<void>;
  onNotify: (kind: "info" | "success" | "error", title: string, message: string) => void;
}

type ActiveView =
  | { kind: "all" }
  | { kind: "folder"; folder: LinkedFolder }
  | { kind: "playlist"; playlist: CustomFolderPlaylist };

export const LocalFolderPlayerView: React.FC<LocalFolderPlayerViewProps> = ({
  downloadDir,
  onPlayFolderTracks,
  onNotify,
}) => {
  const [folders, setFolders] = useState<LinkedFolder[]>([]);
  const [customPlaylists, setCustomPlaylists] = useState<CustomFolderPlaylist[]>([]);
  const [activeView, setActiveView] = useState<ActiveView>({ kind: "all" });

  const [tracks, setTracks] = useState<FolderTrack[]>([]);
  const [allTracksCount, setAllTracksCount] = useState<number>(0);
  const [loadingTracks, setLoadingTracks] = useState(false);

  const [search, setSearch] = useState("");
  const [mediaFilter, setMediaFilter] = useState<"all" | "audio" | "video">("all");
  const [folderFilter, setFolderFilter] = useState<string>("all");

  // Multi-select persists across folders so user can pick from Folder A + Folder B into 1 playlist!
  const [selectedMap, setSelectedMap] = useState<Record<string, FolderTrack>>({});
  const [targetPlaylistId, setTargetPlaylistId] = useState<string>("__new__");
  const [quickNewPlaylistName, setQuickNewPlaylistName] = useState("");

  // Left panel create playlist input
  const [showCreatePl, setShowCreatePl] = useState(false);
  const [newPlName, setNewPlName] = useState("");

  const loadViewTracks = useCallback(
    async (view: ActiveView) => {
      setLoadingTracks(true);
      try {
        if (view.kind === "all") {
          const items = await api.scanAllLinkedFolders();
          setTracks(items);
          setAllTracksCount(items.length);
        } else if (view.kind === "folder") {
          const items = await api.scanFolderMedia(view.folder.folderPath);
          setTracks(items);
        } else {
          const items = await api.getCustomPlaylistTracks(view.playlist.id);
          setTracks(items);
        }
      } catch (err) {
        onNotify("error", tx("Couldn't Load Tracks", "Parçalar Yüklenemedi"), String(err));
        setTracks([]);
      } finally {
        setLoadingTracks(false);
      }
    },
    [onNotify]
  );

  const refreshSidebarData = useCallback(async () => {
    try {
      const [fl, pls] = await Promise.all([
        api.listLinkedFolders(),
        api.listCustomPlaylists(),
      ]);
      setFolders(fl);
      setCustomPlaylists(pls);
      setAllTracksCount(fl.reduce((sum, f) => sum + f.trackCount, 0));
      if (pls.length > 0 && targetPlaylistId === "__new__") {
        setTargetPlaylistId(pls[0].id);
      }
    } catch (err) {
      onNotify("error", tx("Couldn't Load Data", "Veriler Yüklenemedi"), String(err));
    }
  }, [onNotify, targetPlaylistId]);

  useEffect(() => {
    refreshSidebarData();
    loadViewTracks({ kind: "all" });
  }, []);

  const selectView = (view: ActiveView) => {
    setActiveView(view);
    setFolderFilter("all");
    loadViewTracks(view);
  };

  const handleLinkFolderPath = async (folderPath: string, customName?: string) => {
    try {
      const added = await api.addLinkedFolder(folderPath, customName);
      await refreshSidebarData();
      const nextView: ActiveView = { kind: "folder", folder: added };
      setActiveView(nextView);
      await loadViewTracks(nextView);
      onNotify(
        "success",
        tx("Folder Linked", "Klasör Bağlandı"),
        tx(`"${added.name}" (${added.trackCount} tracks) was added and is now part of All Songs.`, `"${added.name}" (${added.trackCount} parça) eklendi ve Tüm Şarkılar listesine dahil edildi.`)
      );
    } catch (err) {
      onNotify("error", tx("Couldn't Link Folder", "Klasör Bağlanamadı"), String(err));
    }
  };

  const handlePickNewFolder = async () => {
    try {
      const picked = await open({
        directory: true,
        multiple: false,
        title: tx("Choose a Music / Video Folder", "Müzik / Video Klasörü Seçin"),
      });
      if (typeof picked === "string" && picked.trim()) {
        await handleLinkFolderPath(picked);
      }
    } catch (err) {
      onNotify("error", tx("Couldn't Choose Folder", "Klasör Seçilemedi"), String(err));
    }
  };

  const handleUnlinkFolder = async (folder: LinkedFolder) => {
    try {
      await api.removeLinkedFolder(folder.id);
      await refreshSidebarData();
      if (activeView.kind === "folder" && activeView.folder.id === folder.id) {
        selectView({ kind: "all" });
      } else if (activeView.kind === "all") {
        await loadViewTracks({ kind: "all" });
      }
      onNotify("info", tx("Folder Unlinked", "Bağlantı Kaldırıldı"), tx(`"${folder.name}" was removed (its files were not deleted).`, `"${folder.name}" kaldırıldı (dosyalar silinmedi).`));
    } catch (err) {
      onNotify("error", tx("Error", "Hata"), String(err));
    }
  };

  const handleConvertFolderToPlaylist = async (folder: LinkedFolder) => {
    try {
      const folderTracks = await api.scanFolderMedia(folder.folderPath);
      if (folderTracks.length === 0) {
        onNotify("info", tx("Empty Folder", "Boş Klasör"), tx("There are no songs to add in this folder.", "Bu klasörde eklenecek şarkı bulunamadı."));
        return;
      }
      const pl = await api.createCustomPlaylist(folder.name);
      const count = await api.addTracksToCustomPlaylist(pl.id, folderTracks);
      await refreshSidebarData();
      selectView({ kind: "playlist", playlist: { ...pl, trackCount: count } });
      onNotify(
        "success",
        tx("Folder Turned into a Playlist", "Klasör Liste Olarak Aktarıldı"),
        tx(`A new playlist was made from the ${count} tracks in "${folder.name}".`, `"${folder.name}" içindeki ${count} parça yeni oynatma listesi olarak oluşturuldu.`)
      );
    } catch (err) {
      onNotify("error", tx("Couldn't Import", "Aktarılamadı"), String(err));
    }
  };

  const handleCreatePlaylist = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!newPlName.trim()) return;
    try {
      const created = await api.createCustomPlaylist(newPlName.trim());
      setNewPlName("");
      setShowCreatePl(false);
      await refreshSidebarData();
      setTargetPlaylistId(created.id);
      selectView({ kind: "playlist", playlist: created });
      onNotify("success", tx("Playlist Created", "Liste Oluşturuldu"), tx(`"${created.name}" is ready.`, `"${created.name}" hazır.`));
    } catch (err) {
      onNotify("error", tx("Couldn't Create Playlist", "Liste Oluşturulamadı"), String(err));
    }
  };

  const handleDeletePlaylist = async (pl: CustomFolderPlaylist) => {
    try {
      await api.deleteCustomPlaylist(pl.id);
      await refreshSidebarData();
      if (activeView.kind === "playlist" && activeView.playlist.id === pl.id) {
        selectView({ kind: "all" });
      }
      onNotify("info", tx("Playlist Deleted", "Liste Silindi"), tx(`"${pl.name}" was removed.`, `"${pl.name}" kaldırıldı.`));
    } catch (err) {
      onNotify("error", tx("Couldn't Delete", "Silinemedi"), String(err));
    }
  };

  const handleRemoveFromActivePlaylist = async (track: FolderTrack) => {
    if (activeView.kind !== "playlist") return;
    try {
      await api.removeTrackFromCustomPlaylist(activeView.playlist.id, track.filePath);
      setTracks((prev) => prev.filter((t) => t.filePath !== track.filePath));
      await refreshSidebarData();
    } catch (err) {
      onNotify("error", tx("Couldn't Remove", "Çıkarılamadı"), String(err));
    }
  };

  const toggleSelectTrack = (track: FolderTrack) => {
    setSelectedMap((prev) => {
      const next = { ...prev };
      if (next[track.filePath]) {
        delete next[track.filePath];
      } else {
        next[track.filePath] = track;
      }
      return next;
    });
  };

  const selectedTracks = useMemo(() => Object.values(selectedMap), [selectedMap]);

  const handleAddSelectedToPlaylist = async () => {
    if (selectedTracks.length === 0) return;
    try {
      let pid = targetPlaylistId;
      let plName = customPlaylists.find((p) => p.id === pid)?.name || "";

      if (pid === "__new__" || !pid) {
        const cleanName = quickNewPlaylistName.trim();
        if (!cleanName) {
          onNotify("error", tx("Playlist Name Needed", "Liste Adı Gerekli"), tx("Type a name for the new playlist.", "Yeni oynatma listesi için bir ad yazın."));
          return;
        }
        const created = await api.createCustomPlaylist(cleanName);
        pid = created.id;
        plName = created.name;
        setQuickNewPlaylistName("");
        setTargetPlaylistId(created.id);
      }

      const added = await api.addTracksToCustomPlaylist(pid, selectedTracks);
      setSelectedMap({});
      await refreshSidebarData();
      onNotify(
        "success",
        tx("Added to Playlist", "Listeye Eklendi"),
        tx(`${added} tracks were added to the playlist "${plName}".`, `${added} parça "${plName}" oynatma listesine eklendi.`)
      );
    } catch (err) {
      onNotify("error", tx("Couldn't Add", "Eklenemedi"), String(err));
    }
  };

  const uniqueFolderNames = useMemo(() => {
    const s = new Set<string>();
    for (const t of tracks) {
      if (t.folderName) s.add(t.folderName);
    }
    return Array.from(s);
  }, [tracks]);

  // The filters other than search (type / folder). When a track found by search is clicked, playback
  // continues through this whole list; the search is only for finding the track.
  const baseTracks = useMemo(
    () =>
      tracks.filter((t) => {
        if (mediaFilter !== "all" && t.mediaType !== mediaFilter) return false;
        if (folderFilter !== "all" && t.folderName !== folderFilter) return false;
        return true;
      }),
    [tracks, mediaFilter, folderFilter]
  );

  const filteredTracks = useMemo(() => {
    return baseTracks.filter((t) => matchesSearch(search, t.title, t.ext, t.folderName));
  }, [baseTracks, search]);

  const allVisibleSelected =
    filteredTracks.length > 0 &&
    filteredTracks.every((t) => Boolean(selectedMap[t.filePath]));

  const toggleSelectAllVisible = () => {
    setSelectedMap((prev) => {
      const next = { ...prev };
      if (allVisibleSelected) {
        for (const t of filteredTracks) delete next[t.filePath];
      } else {
        for (const t of filteredTracks) next[t.filePath] = t;
      }
      return next;
    });
  };

  const viewTitle =
    activeView.kind === "all"
      ? tx("All Songs", "Tüm Şarkılar")
      : activeView.kind === "folder"
        ? activeView.folder.name
        : activeView.playlist.name;

  const viewSubtitle =
    activeView.kind === "all"
      ? tx(`All music & videos from ${folders.length} linked folders`, `${folders.length} bağlı klasördeki tüm müzik & videolar bir arada`)
      : activeView.kind === "folder"
        ? activeView.folder.folderPath
        : tx("Your own playlist with songs from different folders", "Farklı klasörlerden seçtiğin özel oynatma listesi");

  const isDownloadDirLinked = Boolean(
    downloadDir &&
      folders.some(
        (f) => f.folderPath.toLowerCase() === downloadDir.toLowerCase()
      )
  );

  return (
    <div className="grid grid-cols-1 lg:grid-cols-12 gap-4 pb-8">
      {/* Left Column: All Songs + Custom Playlists + Linked Folders */}
      <section className="lg:col-span-4 space-y-3">
        {/* 1. Master "All Songs" Card */}
        <div
          onClick={() => selectView({ kind: "all" })}
          className={`p-3.5 rounded-2xl border cursor-pointer flex items-center justify-between gap-3 transition-colors ${
            activeView.kind === "all" ? "tk-chip-active" : "tk-panel hover:border-white/20"
          }`}
        >
          <div className="flex items-center gap-3 min-w-0">
            <div
              className="w-9 h-9 rounded-xl flex items-center justify-center shrink-0"
              style={{
                backgroundColor: "color-mix(in srgb, var(--tk-primary) 18%, transparent)",
                color: "var(--tk-primary)",
              }}
            >
              <Layers className="w-4 h-4" />
            </div>
            <div className="min-w-0">
              <p className="text-sm font-bold text-white">{tx("All Songs", "Tüm Şarkılar")}</p>
              <p className="text-[11px] text-slate-400 truncate">
                {tx("All folders in one list · ", "Tüm klasörler tek listede · ")}{allTracksCount}{tx(" tracks", " parça")}
              </p>
            </div>
          </div>
        </div>

        {/* 2. Custom Cross-Folder Playlists */}
        <div className="tk-panel rounded-2xl p-3.5 space-y-2.5">
          <div className="flex items-center justify-between gap-2">
            <div>
              <h3 className="text-xs font-bold text-white uppercase tracking-wider">
                {tx("My Playlists", "Özel Oynatma Listelerim")}
              </h3>
              <p className="text-[10px] text-slate-400">
                {tx("Mixes you made from different folders", "Farklı klasörlerden seçtiğin karma listeler")}
              </p>
            </div>
            <button
              type="button"
              onClick={() => setShowCreatePl((v) => !v)}
              className="tk-btn-accent h-7 px-2.5 rounded-lg text-[11px] flex items-center gap-1 cursor-pointer shrink-0"
            >
              <Plus className="w-3 h-3" />
              <span>{tx("New Playlist", "Yeni Liste")}</span>
            </button>
          </div>

          {showCreatePl && (
            <form onSubmit={handleCreatePlaylist} className="flex gap-1.5">
              <input
                type="text"
                value={newPlName}
                onChange={(e) => setNewPlName(e.target.value)}
                placeholder={tx("Playlist name (e.g. Night Mode)...", "Liste adı (örn: Gece Modu)...")}
                autoFocus
                className="tk-input flex-1 h-8 px-2.5 rounded-lg text-xs"
              />
              <button
                type="submit"
                className="tk-btn-primary h-8 px-3 rounded-lg text-xs cursor-pointer"
              >
                {tx("Create", "Oluştur")}
              </button>
            </form>
          )}

          {customPlaylists.length === 0 ? (
            <p className="text-[11px] text-slate-500 text-center py-4 border border-dashed border-white/10 rounded-xl px-3">
              {tx("You have no playlists yet. Tick songs in the list on the right to make one.", "Henüz özel listen yok. Sağdaki listeden istediğin şarkıları işaretleyip anında liste oluşturabilirsin.")}
            </p>
          ) : (
            <div className="space-y-1 max-h-48 overflow-y-auto pr-1">
              {customPlaylists.map((pl) => {
                const active =
                  activeView.kind === "playlist" && activeView.playlist.id === pl.id;
                return (
                  <div
                    key={pl.id}
                    onClick={() => selectView({ kind: "playlist", playlist: pl })}
                    className={`p-2.5 rounded-xl border cursor-pointer flex items-center justify-between gap-2 group transition-colors ${
                      active ? "tk-chip-active" : "tk-card"
                    }`}
                  >
                    <div className="flex items-center gap-2 min-w-0">
                      <ListMusic className="w-3.5 h-3.5 text-slate-400 shrink-0" />
                      <div className="min-w-0">
                        <p className="text-xs font-semibold text-white truncate">{pl.name}</p>
                        <p className="text-[10px] text-slate-400">{pl.trackCount}{tx(" tracks", " parça")}</p>
                      </div>
                    </div>
                    <button
                      type="button"
                      onClick={(e) => {
                        e.stopPropagation();
                        handleDeletePlaylist(pl);
                      }}
                      title={tx("Delete Playlist", "Listeyi Sil")}
                      className="p-1 rounded-lg opacity-0 group-hover:opacity-100 hover:bg-rose-500/20 text-slate-400 hover:text-rose-300 cursor-pointer"
                    >
                      <Trash2 className="w-3.5 h-3.5" />
                    </button>
                  </div>
                );
              })}
            </div>
          )}
        </div>

        {/* 3. Linked PC Folders */}
        <div className="tk-panel rounded-2xl p-3.5 space-y-2.5">
          <div className="flex items-center justify-between gap-2">
            <div>
              <h3 className="text-xs font-bold text-white uppercase tracking-wider">
                {tx("Linked Folders", "Bağlı Klasörler")}
              </h3>
              <p className="text-[10px] text-slate-400">{tx("Downloads and folders on this PC", "İndirilen veya bilgisayardaki klasörler")}</p>
            </div>
            <button
              type="button"
              onClick={handlePickNewFolder}
              className="tk-btn-primary h-7 px-2.5 rounded-lg text-[11px] flex items-center gap-1 cursor-pointer shrink-0"
            >
              <FolderPlus className="w-3 h-3" />
              <span>{tx("Link Folder", "Klasör Bağla")}</span>
            </button>
          </div>

          {downloadDir && !isDownloadDirLinked && (
            <button
              type="button"
              onClick={() => handleLinkFolderPath(downloadDir, tx("TKPlay Downloads", "TKPlay İndirilenler"))}
              className="w-full py-2 px-3 rounded-xl bg-white/[0.04] hover:bg-white/[0.08] border border-dashed border-white/15 text-xs font-medium text-cyan-300 flex items-center justify-center gap-1.5 cursor-pointer"
            >
              <Download className="w-3.5 h-3.5" />
              <span>{tx("Add Download Folder", "İndirme Klasörünü Aktar")}</span>
            </button>
          )}

          {folders.length === 0 ? (
            <div className="py-6 px-3 text-center space-y-1.5 border border-dashed border-white/10 rounded-xl">
              <FolderOpen className="w-7 h-7 text-slate-500 mx-auto" />
              <p className="text-xs font-medium text-slate-300">{tx("No linked folders yet", "Henüz bağlı klasör yok")}</p>
              <p className="text-[11px] text-slate-500">
                {tx("Link your folders; everything comes together in All Songs.", "A, B, C klasörlerini bağla; hepsi Tüm Şarkılar’da toplansın.")}
              </p>
            </div>
          ) : (
            <div className="space-y-1.5 max-h-60 overflow-y-auto pr-1">
              {folders.map((folder) => {
                const active =
                  activeView.kind === "folder" && activeView.folder.id === folder.id;
                return (
                  <div
                    key={folder.id}
                    onClick={() => selectView({ kind: "folder", folder })}
                    className={`p-2.5 rounded-xl border cursor-pointer flex items-center justify-between gap-2 group transition-colors ${
                      active ? "tk-chip-active" : "tk-card"
                    }`}
                  >
                    <div className="min-w-0 flex-1">
                      <p className="text-xs font-semibold text-white truncate">{folder.name}</p>
                      <p className="text-[10px] text-slate-400 truncate font-mono mt-0.5">
                        {folder.trackCount}{tx(" tracks · ", " parça · ")}{folder.folderPath}
                      </p>
                    </div>
                    <div className="flex items-center gap-0.5 shrink-0">
                      <button
                        type="button"
                        onClick={(e) => {
                          e.stopPropagation();
                          handleConvertFolderToPlaylist(folder);
                        }}
                        title={tx("Turn This Folder into a Playlist", "Bu Klasörü Oynatma Listesi Olarak Aktar")}
                        className="p-1.5 rounded-lg opacity-0 group-hover:opacity-100 hover:bg-white/10 text-slate-300 hover:text-white cursor-pointer"
                      >
                        <ListPlus className="w-3.5 h-3.5" />
                      </button>
                      <button
                        type="button"
                        onClick={(e) => {
                          e.stopPropagation();
                          handleUnlinkFolder(folder);
                        }}
                        title={tx("Unlink Folder", "Klasör Bağlantısını Kaldır")}
                        className="p-1.5 rounded-lg opacity-0 group-hover:opacity-100 hover:bg-rose-500/20 text-slate-400 hover:text-rose-300 cursor-pointer"
                      >
                        <Trash2 className="w-3.5 h-3.5" />
                      </button>
                    </div>
                  </div>
                );
              })}
            </div>
          )}
        </div>
      </section>

      {/* Right Column: Track List + Multi-Select Cross-Folder Playlist Builder */}
      <section className="lg:col-span-8 tk-panel rounded-2xl p-4 flex flex-col gap-3.5">
        <div className="flex flex-wrap items-center justify-between gap-3 pb-3 border-b border-white/[0.07]">
          <div className="min-w-0">
            <h2 className="text-base font-bold text-white truncate">{viewTitle}</h2>
            <p className="text-[11px] text-slate-400 truncate">
              {viewSubtitle} · {filteredTracks.length}{tx(" tracks", " parça")}
            </p>
          </div>
          <div className="flex flex-wrap items-center gap-1.5">
            {filteredTracks.length > 0 && (
              <>
                <button
                  type="button"
                  onClick={() => onPlayFolderTracks(filteredTracks, 0, false)}
                  className="tk-btn-primary h-8 px-3.5 rounded-lg text-xs flex items-center gap-1.5 cursor-pointer"
                >
                  <Play className="w-3.5 h-3.5 fill-current" />
                  <span>{tx("Play All", "Tümünü Oynat")}</span>
                </button>
                <button
                  type="button"
                  onClick={() => onPlayFolderTracks(filteredTracks, 0, true)}
                  className="tk-btn-accent h-8 px-3 rounded-lg text-xs flex items-center gap-1.5 cursor-pointer"
                >
                  <Shuffle className="w-3.5 h-3.5" />
                  <span>{tx("Shuffle", "Karışık")}</span>
                </button>
              </>
            )}
            <button
              type="button"
              onClick={() => {
                refreshSidebarData();
                loadViewTracks(activeView);
              }}
              title={tx("Reload", "Yenile")}
              className="tk-btn-ghost h-8 px-2.5 rounded-lg text-xs cursor-pointer"
            >
              <RefreshCw className={`w-3.5 h-3.5 ${loadingTracks ? "animate-spin" : ""}`} />
            </button>
          </div>
        </div>

        {/* Multi-Select Cross-Folder Playlist Action Bar */}
        {selectedTracks.length > 0 && (
          <div className="p-3 rounded-xl bg-white/[0.06] border border-white/15 flex flex-wrap items-center gap-2">
            <span
              className="text-xs font-bold px-2 py-1 rounded-lg"
              style={{
                backgroundColor: "color-mix(in srgb, var(--tk-primary) 22%, transparent)",
                color: "var(--tk-primary)",
              }}
            >
              {selectedTracks.length}{tx(" songs selected", " şarkı seçili")}
            </span>

            <select
              value={targetPlaylistId}
              onChange={(e) => setTargetPlaylistId(e.target.value)}
              className="tk-input h-8 px-2.5 rounded-lg text-xs cursor-pointer"
            >
              {customPlaylists.map((p) => (
                <option key={p.id} value={p.id} className="bg-slate-900 text-white">
                  {tx("Existing: ", "Mevcut: ")}{p.name}
                </option>
              ))}
              <option value="__new__" className="bg-slate-900 text-white">
                {tx("+ Create New Playlist...", "+ Yeni Liste Oluştur...")}
              </option>
            </select>

            {(targetPlaylistId === "__new__" || customPlaylists.length === 0) && (
              <input
                type="text"
                value={quickNewPlaylistName}
                onChange={(e) => setQuickNewPlaylistName(e.target.value)}
                placeholder={tx("New playlist name...", "Yeni liste adı...")}
                className="tk-input h-8 px-2.5 rounded-lg text-xs flex-1 min-w-32"
              />
            )}

            <button
              type="button"
              onClick={handleAddSelectedToPlaylist}
              className="tk-btn-primary h-8 px-3 rounded-lg text-xs flex items-center gap-1.5 cursor-pointer"
            >
              <ListPlus className="w-3.5 h-3.5" />
              <span>{tx("Add to Playlist", "Listeye Ekle")}</span>
            </button>

            <button
              type="button"
              onClick={() => setSelectedMap({})}
              title={tx("Clear Selection", "Seçimi Temizle")}
              className="tk-btn-ghost h-8 px-2 rounded-lg text-xs cursor-pointer ml-auto"
            >
              <X className="w-3.5 h-3.5" />
            </button>
          </div>
        )}

        {/* Filters & Search */}
        <div className="flex flex-wrap items-center justify-between gap-2">
          <div className="flex flex-wrap items-center gap-2">
            <button
              type="button"
              onClick={toggleSelectAllVisible}
              disabled={filteredTracks.length === 0}
              className="tk-btn-ghost h-8 px-2.5 rounded-lg text-xs flex items-center gap-1.5 cursor-pointer disabled:opacity-40"
            >
              {allVisibleSelected ? (
                <CheckSquare className="w-3.5 h-3.5" style={{ color: "var(--tk-primary)" }} />
              ) : (
                <Square className="w-3.5 h-3.5" />
              )}
              <span>{tx("Select All", "Tümünü Seç")}</span>
            </button>

            <div className="inline-flex p-0.5 rounded-lg bg-black/30 border border-white/[0.08] text-xs">
              {(
                [
                  { id: "all", label: tx("All", "Tümü") },
                  { id: "audio", label: tx("Music", "Müzik") },
                  { id: "video", label: "Video" },
                ] as const
              ).map((m) => (
                <button
                  key={m.id}
                  type="button"
                  onClick={() => setMediaFilter(m.id)}
                  className={`px-2.5 py-1 rounded-md text-xs font-medium cursor-pointer ${
                    mediaFilter === m.id ? "tk-chip-active" : "text-slate-400"
                  }`}
                >
                  {m.label}
                </button>
              ))}
            </div>

            {activeView.kind === "all" && uniqueFolderNames.length > 1 && (
              <select
                value={folderFilter}
                onChange={(e) => setFolderFilter(e.target.value)}
                className="tk-input h-8 px-2.5 rounded-lg text-xs cursor-pointer"
              >
                <option value="all" className="bg-slate-900 text-white">
                  {tx("All Folders", "Tüm Klasörler")}
                </option>
                {uniqueFolderNames.map((fn) => (
                  <option key={fn} value={fn} className="bg-slate-900 text-white">
                    {fn}
                  </option>
                ))}
              </select>
            )}
          </div>

          <div className="relative w-full sm:w-56">
            <Search className="w-3.5 h-3.5 text-slate-500 absolute left-3 top-1/2 -translate-y-1/2" />
            <input
              type="text"
              value={search}
              onChange={(e) => setSearch(e.target.value)}
              placeholder={tx("Search songs or folders...", "Şarkı veya klasör ara...")}
              className="tk-input w-full h-8 pl-8 pr-3 rounded-lg text-xs"
            />
          </div>
        </div>

        {/* Track Rows */}
        <div className="max-h-[56vh] overflow-y-auto space-y-1 pr-1">
          {filteredTracks.length === 0 ? (
            <div className="text-center py-12 space-y-2">
              <Headphones className="w-8 h-8 text-slate-600 mx-auto" />
              <p className="text-xs text-slate-400">
                {folders.length === 0
                  ? tx("To start, press 'Link Folder' or 'Add Download Folder' on the left.", "Başlamak için soldan 'Klasör Bağla' veya 'İndirme Klasörünü Aktar' butonuna tıkla.")
                  : tx("No matching songs in this view.", "Bu görünümde eşleşen şarkı bulunamadı.")}
              </p>
            </div>
          ) : (
            <GrowingList items={filteredTracks}>
            {(t, idx) => {
              const checked = Boolean(selectedMap[t.filePath]);
              return (
                <div
                  key={t.id}
                  className={`p-2 rounded-xl border flex items-center gap-2.5 group transition-colors ${
                    checked
                      ? "bg-white/[0.08] border-white/20"
                      : "bg-black/20 hover:bg-white/[0.06] border-transparent hover:border-white/10"
                  }`}
                >
                  <button
                    type="button"
                    onClick={() => toggleSelectTrack(t)}
                    title={tx("Select to add to a playlist", "Listeye eklemek için seç")}
                    className="p-1 text-slate-400 hover:text-white cursor-pointer shrink-0"
                  >
                    {checked ? (
                      <CheckSquare className="w-4 h-4" style={{ color: "var(--tk-primary)" }} />
                    ) : (
                      <Square className="w-4 h-4" />
                    )}
                  </button>

                  <div
                    onClick={() => {
                      const fullIdx = baseTracks.findIndex((b) => b.filePath === t.filePath);
                      if (fullIdx >= 0) onPlayFolderTracks(baseTracks, fullIdx, false);
                      else onPlayFolderTracks(filteredTracks, idx, false);
                    }}
                    className="flex items-center gap-2.5 flex-1 min-w-0 cursor-pointer"
                  >
                    <span className="text-[11px] font-mono text-slate-500 w-6 text-right shrink-0">
                      {idx + 1}.
                    </span>
                    <div className="w-8 h-8 rounded-lg bg-white/[0.05] flex items-center justify-center shrink-0 text-slate-300 group-hover:text-white">
                      {t.mediaType === "audio" ? (
                        <Headphones className="w-4 h-4" />
                      ) : (
                        <Film className="w-4 h-4" />
                      )}
                    </div>
                    <div className="min-w-0 flex-1">
                      <p className="text-xs font-medium text-white truncate">{t.title}</p>
                      <div className="flex items-center gap-1.5 text-[10px] text-slate-400">
                        {t.folderName && (
                          <span className="px-1.5 py-0.2 rounded bg-white/[0.06] text-slate-300 truncate max-w-[140px]">
                            {t.folderName}
                          </span>
                        )}
                        <span>{t.ext}</span>
                        <span>·</span>
                        <span>{formatBytes(t.fileSize)}</span>
                      </div>
                    </div>
                    <Play className="w-3.5 h-3.5 text-slate-500 group-hover:text-white fill-current shrink-0" />
                  </div>

                  {activeView.kind === "playlist" && (
                    <button
                      type="button"
                      onClick={() => handleRemoveFromActivePlaylist(t)}
                      title={tx("Remove from this playlist", "Bu listeden çıkar")}
                      className="p-1.5 rounded-lg opacity-0 group-hover:opacity-100 hover:bg-rose-500/20 text-slate-400 hover:text-rose-300 cursor-pointer shrink-0"
                    >
                      <X className="w-3.5 h-3.5" />
                    </button>
                  )}
                </div>
              );
            }}
            </GrowingList>
          )}
        </div>
      </section>
    </div>
  );
};
