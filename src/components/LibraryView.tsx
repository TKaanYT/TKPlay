import React, { useMemo, useState } from "react";
import {
  Film,
  FolderOpen,
  Headphones,
  Heart,
  Library,
  ListMusic,
  Play,
  Plus,
  Search,
  Trash2,
  ListPlus,
  X,
} from "lucide-react";
import { api } from "../api";
import { GrowingList } from "./GrowingList";
import type { LibraryItem, Playlist } from "../types";
import { formatBytes, formatDuration } from "../utils";
import { tx } from "../i18n";

interface LibraryViewProps {
  items: LibraryItem[];
  playlists: Playlist[];
  onPlayItem: (item: LibraryItem, queue?: LibraryItem[]) => Promise<void>;
  onRefreshLibrary: () => Promise<void>;
  onRefreshPlaylists: () => Promise<void>;
  onNotify: (kind: "info" | "success" | "error", title: string, message: string) => void;
}

export const LibraryView: React.FC<LibraryViewProps> = ({
  items,
  playlists,
  onPlayItem,
  onRefreshLibrary,
  onRefreshPlaylists,
  onNotify,
}) => {
  const [filter, setFilter] = useState<"all" | "audio" | "video" | "favorites">("all");
  const [search, setSearch] = useState("");
  const [selectedPlaylist, setSelectedPlaylist] = useState<Playlist | null>(null);
  const [playlistItems, setPlaylistItems] = useState<LibraryItem[]>([]);
  const [newPlaylistName, setNewPlaylistName] = useState("");
  const [showNewPlaylist, setShowNewPlaylist] = useState(false);
  const [addMenuFor, setAddMenuFor] = useState<string | null>(null);

  const activeSource = selectedPlaylist ? playlistItems : items;

  const filtered = useMemo(() => {
    const q = search.trim().toLowerCase();
    return activeSource.filter((it) => {
      if (filter === "audio" && it.mediaType !== "audio") return false;
      if (filter === "video" && it.mediaType !== "video") return false;
      if (filter === "favorites" && !it.isFavorite) return false;
      if (q) {
        return (
          it.title.toLowerCase().includes(q) ||
          it.uploader.toLowerCase().includes(q) ||
          it.format.toLowerCase().includes(q)
        );
      }
      return true;
    });
  }, [activeSource, filter, search]);

  const handleOpenPlaylist = async (pl: Playlist) => {
    setSelectedPlaylist(pl);
    try {
      const list = await api.getPlaylistItems(pl.id);
      setPlaylistItems(list);
    } catch (err) {
      onNotify("error", tx("Playlist Error", "Liste Hatası"), String(err));
    }
  };

  const handleCreatePlaylist = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!newPlaylistName.trim()) return;
    try {
      await api.createPlaylist(newPlaylistName.trim());
      setNewPlaylistName("");
      setShowNewPlaylist(false);
      await onRefreshPlaylists();
      onNotify("success", tx("Playlist Created", "Liste Oluşturuldu"), tx(`The playlist "${newPlaylistName.trim()}" was added.`, `"${newPlaylistName.trim()}" çalma listesi eklendi.`));
    } catch (err) {
      onNotify("error", tx("Error", "Hata"), String(err));
    }
  };

  const handleToggleFav = async (id: string) => {
    try {
      await api.toggleFavorite(id);
      await onRefreshLibrary();
      if (selectedPlaylist) {
        const list = await api.getPlaylistItems(selectedPlaylist.id);
        setPlaylistItems(list);
      }
    } catch (err) {
      onNotify("error", tx("Error", "Hata"), String(err));
    }
  };

  const handleDelete = async (item: LibraryItem) => {
    try {
      await api.deleteLibraryItem(item.id, false);
      await onRefreshLibrary();
      await onRefreshPlaylists();
      if (selectedPlaylist) {
        const list = await api.getPlaylistItems(selectedPlaylist.id);
        setPlaylistItems(list);
      }
      onNotify("info", tx("Removed", "Kaldırıldı"), tx(`"${item.title}" was removed from the library (the file stays on your disk).`, `"${item.title}" kütüphaneden kaldırıldı (diskteki dosya korundu).`));
    } catch (err) {
      onNotify("error", tx("Error", "Hata"), String(err));
    }
  };

  const handleAddToPlaylist = async (playlistId: string, libraryId: string) => {
    try {
      await api.addToPlaylist(playlistId, libraryId);
      setAddMenuFor(null);
      await onRefreshPlaylists();
      onNotify("success", tx("Added to Playlist", "Listeye Eklendi"), tx("The track was added to the playlist.", "Parça seçilen çalma listesine eklendi."));
    } catch (err) {
      onNotify("error", tx("Error", "Hata"), String(err));
    }
  };

  const handleDeletePlaylist = async (pl: Playlist) => {
    try {
      await api.deletePlaylist(pl.id);
      if (selectedPlaylist?.id === pl.id) {
        setSelectedPlaylist(null);
        setPlaylistItems([]);
      }
      await onRefreshPlaylists();
      onNotify("info", tx("Playlist Deleted", "Liste Silindi"), tx(`The playlist "${pl.name}" was deleted.`, `"${pl.name}" çalma listesi silindi.`));
    } catch (err) {
      onNotify("error", tx("Error", "Hata"), String(err));
    }
  };

  return (
    <div className="space-y-5 pb-8">
      {/* Header */}
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div className="flex items-center gap-2.5">
          {selectedPlaylist && (
            <button
              type="button"
              onClick={() => setSelectedPlaylist(null)}
              className="tk-btn-ghost px-3 py-1.5 rounded-xl text-xs cursor-pointer"
            >
              {tx("← Whole Library", "← Tüm Kütüphane")}
            </button>
          )}
          <p className="text-xs text-slate-400">
            {selectedPlaylist
              ? tx(`${selectedPlaylist.name} · ${playlistItems.length} tracks`, `${selectedPlaylist.name} · ${playlistItems.length} parça`)
              : tx(`${items.length} offline media · ${playlists.length} playlists`, `${items.length} çevrimdışı medya · ${playlists.length} çalma listesi`)}
          </p>
        </div>

        <div className="flex flex-wrap items-center gap-2">
          {filtered.length > 0 && (
            <button
              type="button"
              onClick={() => onPlayItem(filtered[0], filtered)}
              className="tk-btn-primary px-4 py-2 rounded-xl text-xs flex items-center gap-1.5 cursor-pointer"
            >
              <Play className="w-3.5 h-3.5 fill-current" />
              <span>{tx("Play All (", "Tümünü Oynat (")}{filtered.length})</span>
            </button>
          )}
          <button
            type="button"
            onClick={() => setShowNewPlaylist((v) => !v)}
            className="tk-btn-accent px-3.5 py-2 rounded-xl text-xs flex items-center gap-1.5 cursor-pointer"
          >
            <Plus className="w-3.5 h-3.5" />
            <span>{tx("New Playlist", "Yeni Liste")}</span>
          </button>
        </div>
      </div>

      {/* Create Playlist Form */}
      {showNewPlaylist && (
        <form
          onSubmit={handleCreatePlaylist}
          className="tempest-glass rounded-2xl p-4 flex flex-wrap items-center gap-2.5"
        >
          <input
            type="text"
            value={newPlaylistName}
            onChange={(e) => setNewPlaylistName(e.target.value)}
            placeholder={tx("Playlist name (e.g. Tempest Favorites)...", "Çalma listesi adı (örn: Tempest Favorileri)...")}
            className="flex-1 min-w-52 h-10 px-3.5 rounded-xl bg-slate-950/90 border border-cyan-500/25 focus:border-cyan-400 text-sm text-white outline-none"
          />
          <button
            type="submit"
            className="rimuru-btn h-10 px-5 rounded-xl text-xs font-semibold text-white cursor-pointer"
          >
            {tx("Create", "Oluştur")}
          </button>
          <button
            type="button"
            onClick={() => setShowNewPlaylist(false)}
            className="h-10 px-3 rounded-xl bg-slate-900 text-slate-400 hover:text-white cursor-pointer"
          >
            <X className="w-4 h-4" />
          </button>
        </form>
      )}

      {/* Playlists Horizontal Strip */}
      {playlists.length > 0 && !selectedPlaylist && (
        <div className="space-y-2.5">
          <h2 className="text-xs font-semibold uppercase tracking-wider text-cyan-300/80 flex items-center gap-1.5">
            <ListMusic className="w-3.5 h-3.5" />
            <span>{tx("Your Playlists", "Çalma Listelerin")}</span>
          </h2>
          <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-4 gap-3">
            {playlists.map((pl) => (
              <div
                key={pl.id}
                onClick={() => handleOpenPlaylist(pl)}
                className="tempest-card rounded-2xl p-3.5 flex items-center gap-3 cursor-pointer group"
              >
                <div className="w-12 h-12 rounded-xl overflow-hidden bg-gradient-to-br from-cyan-500/25 to-violet-600/25 border border-cyan-400/25 flex items-center justify-center shrink-0">
                  {pl.coverThumbnail ? (
                    <img
                      src={pl.coverThumbnail}
                      alt={pl.name}
                      className="w-full h-full object-cover"
                    />
                  ) : (
                    <ListMusic className="w-5 h-5 text-cyan-300" />
                  )}
                </div>
                <div className="flex-1 min-w-0">
                  <p className="text-sm font-semibold text-white truncate group-hover:text-cyan-200 transition-colors">
                    {pl.name}
                  </p>
                  <p className="text-xs text-slate-400">{pl.itemCount}{tx(" tracks", " parça")}</p>
                </div>
                <button
                  type="button"
                  onClick={(e) => {
                    e.stopPropagation();
                    handleDeletePlaylist(pl);
                  }}
                  title={tx("Delete Playlist", "Listeyi Sil")}
                  className="p-1.5 rounded-lg opacity-0 group-hover:opacity-100 hover:bg-rose-500/20 text-slate-400 hover:text-rose-300 transition-all"
                >
                  <Trash2 className="w-3.5 h-3.5" />
                </button>
              </div>
            ))}
          </div>
        </div>
      )}

      {/* Filter & Search Bar */}
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div className="inline-flex p-1 rounded-2xl bg-slate-950/80 border border-cyan-500/20">
          {(
            [
              { id: "all", label: tx("All", "Tümü") },
              { id: "audio", label: tx("Music", "Müzikler") },
              { id: "video", label: tx("Videos", "Videolar") },
              { id: "favorites", label: tx("Favorites", "Favoriler") },
            ] as const
          ).map((tab) => (
            <button
              key={tab.id}
              type="button"
              onClick={() => setFilter(tab.id)}
              className={`px-4 py-1.5 rounded-xl text-xs font-semibold transition-all cursor-pointer ${
                filter === tab.id
                  ? "bg-cyan-500/25 text-cyan-100 border border-cyan-400/40"
                  : "text-slate-400 hover:text-slate-200"
              }`}
            >
              {tab.label}
            </button>
          ))}
        </div>

        <div className="relative w-full sm:w-64">
          <Search className="w-4 h-4 text-slate-500 absolute left-3 top-1/2 -translate-y-1/2" />
          <input
            type="text"
            value={search}
            onChange={(e) => setSearch(e.target.value)}
            placeholder={tx("Search the library...", "Kütüphanede ara...")}
            className="w-full h-9 pl-9 pr-3 rounded-xl bg-slate-950/80 border border-cyan-500/20 focus:border-cyan-400 text-xs text-white outline-none"
          />
        </div>
      </div>

      {/* Items List */}
      {filtered.length === 0 ? (
        <div className="tempest-glass rounded-3xl p-12 text-center space-y-2">
          <Headphones className="w-10 h-10 text-cyan-400/60 mx-auto" />
          <h3 className="text-base font-semibold text-white">{tx("The Library Is Empty", "Kütüphane Boş")}</h3>
          <p className="text-xs text-slate-400">
            {tx("Everything you download is collected here and plays without the internet.", "İndirdiğiniz tüm müzik ve videolar burada otomatik olarak arşivlenir ve internet olmadan oynatılabilir.")}
          </p>
        </div>
      ) : (
        <div className="space-y-2.5">
          <GrowingList items={filtered}>
          {(item) => (
            <div
              key={item.id}
              className="tempest-card rounded-2xl p-3 flex flex-wrap sm:flex-nowrap items-center gap-3.5 relative"
            >
              {/* Cover */}
              <div
                onClick={() => onPlayItem(item, filtered)}
                className="relative w-16 h-12 rounded-xl overflow-hidden bg-slate-950 border border-cyan-500/20 shrink-0 cursor-pointer group"
              >
                {item.thumbnail ? (
                  <img
                    src={item.thumbnail}
                    alt={item.title}
                    className="w-full h-full object-cover"
                  />
                ) : (
                  <div className="w-full h-full flex items-center justify-center text-cyan-400/60">
                    {item.mediaType === "audio" ? (
                      <Headphones className="w-5 h-5" />
                    ) : (
                      <Film className="w-5 h-5" />
                    )}
                  </div>
                )}
                <div className="absolute inset-0 bg-slate-950/50 opacity-0 group-hover:opacity-100 flex items-center justify-center transition-opacity">
                  <Play className="w-5 h-5 text-cyan-300 fill-current" />
                </div>
              </div>

              {/* Meta */}
              <div
                onClick={() => onPlayItem(item, filtered)}
                className="flex-1 min-w-0 cursor-pointer"
              >
                <p className="text-sm font-semibold text-white truncate hover:text-cyan-200 transition-colors">
                  {item.title}
                </p>
                <div className="flex flex-wrap items-center gap-2 text-[11px] text-slate-400 mt-0.5">
                  <span className="text-cyan-300/90 truncate max-w-44">{item.uploader}</span>
                  <span>·</span>
                  <span className="px-1.5 py-0.2 rounded bg-cyan-500/15 text-cyan-200 font-semibold">
                    {item.format}
                  </span>
                  <span>{item.qualityLabel}</span>
                  <span>·</span>
                  <span>{formatBytes(item.fileSize)}</span>
                  {item.duration && (
                    <>
                      <span>·</span>
                      <span className="font-mono">{formatDuration(item.duration)}</span>
                    </>
                  )}
                </div>
              </div>

              {/* Actions */}
              <div className="flex items-center gap-1.5 shrink-0">
                <button
                  type="button"
                  onClick={() => onPlayItem(item, filtered)}
                  title={tx("Play", "Oynat")}
                  className="p-2 rounded-xl bg-cyan-500/15 hover:bg-cyan-500/30 text-cyan-300 cursor-pointer"
                >
                  <Play className="w-4 h-4 fill-current" />
                </button>
                <button
                  type="button"
                  onClick={() => handleToggleFav(item.id)}
                  title={tx("Favorite", "Favori")}
                  className={`p-2 rounded-xl cursor-pointer transition-colors ${
                    item.isFavorite
                      ? "bg-amber-400/20 text-amber-300"
                      : "bg-slate-900/70 text-slate-400 hover:text-amber-300"
                  }`}
                >
                  <Heart className={`w-4 h-4 ${item.isFavorite ? "fill-current" : ""}`} />
                </button>
                {playlists.length > 0 && (
                  <div className="relative">
                    <button
                      type="button"
                      onClick={() =>
                        setAddMenuFor((prev) => (prev === item.id ? null : item.id))
                      }
                      title={tx("Add to Playlist", "Çalma Listesine Ekle")}
                      className="p-2 rounded-xl bg-slate-900/70 text-slate-400 hover:text-cyan-200 cursor-pointer"
                    >
                      <ListPlus className="w-4 h-4" />
                    </button>
                    {addMenuFor === item.id && (
                      <div className="absolute right-0 top-10 z-30 w-48 tempest-glass rounded-xl p-1.5 shadow-2xl space-y-1">
                        {playlists.map((pl) => (
                          <button
                            key={pl.id}
                            type="button"
                            onClick={() => handleAddToPlaylist(pl.id, item.id)}
                            className="w-full text-left px-3 py-1.5 rounded-lg text-xs text-slate-200 hover:bg-cyan-500/20 truncate cursor-pointer"
                          >
                            + {pl.name}
                          </button>
                        ))}
                      </div>
                    )}
                  </div>
                )}
                <button
                  type="button"
                  onClick={() => api.revealInFolder(item.filePath)}
                  title={tx("Show in Folder", "Klasörde Göster")}
                  className="p-2 rounded-xl bg-slate-900/70 text-slate-400 hover:text-cyan-200 cursor-pointer"
                >
                  <FolderOpen className="w-4 h-4" />
                </button>
                <button
                  type="button"
                  onClick={() => handleDelete(item)}
                  title={tx("Remove from Library", "Kütüphaneden Kaldır")}
                  className="p-2 rounded-xl bg-slate-900/70 text-slate-400 hover:text-rose-300 cursor-pointer"
                >
                  <Trash2 className="w-4 h-4" />
                </button>
              </div>
            </div>
          )}
          </GrowingList>
        </div>
      )}
    </div>
  );
};
