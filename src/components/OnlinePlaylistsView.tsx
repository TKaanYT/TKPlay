import React, { useMemo, useState } from "react";
import {
  Compass,
  Download,
  Film,
  Headphones,
  ListMusic,
  Loader2,
  Play,
  Plus,
  RefreshCw,
  Search,
  Shuffle,
  Trash2,
} from "lucide-react";
import { GrowingList } from "./GrowingList";
import { api } from "../api";
import type { OnlinePlaylist, PlaylistEntry } from "../types";
import { formatDuration } from "../utils";

interface OnlinePlaylistsViewProps {
  onlinePlaylists: OnlinePlaylist[];
  onRefreshOnlinePlaylists: () => Promise<void>;
  onPlayOnlineEntries: (
    entries: PlaylistEntry[],
    startIndex: number,
    mode: "audio" | "video",
    shuffle?: boolean
  ) => Promise<void>;
  onSendToDownloader: (url: string, allowPlaylist: boolean) => void;
  onOpenInBrowser: (url: string) => void;
  onNotify: (kind: "info" | "success" | "error", title: string, message: string) => void;
}

export const OnlinePlaylistsView: React.FC<OnlinePlaylistsViewProps> = ({
  onlinePlaylists,
  onRefreshOnlinePlaylists,
  onPlayOnlineEntries,
  onSendToDownloader,
  onOpenInBrowser,
  onNotify,
}) => {
  const [selected, setSelected] = useState<OnlinePlaylist | null>(null);
  const [entriesCache, setEntriesCache] = useState<Record<string, PlaylistEntry[]>>({});
  const [loadingEntries, setLoadingEntries] = useState(false);

  const [newUrl, setNewUrl] = useState("");
  const [adding, setAdding] = useState(false);
  const [search, setSearch] = useState("");

  const currentEntries = selected ? entriesCache[selected.id] || [] : [];

  const loadEntriesForPlaylist = async (pl: OnlinePlaylist, force = false) => {
    setSelected(pl);
    if (!force && entriesCache[pl.id]?.length) return;
    setLoadingEntries(true);
    try {
      const info = await api.inspectUrl(pl.url, true);
      const list: PlaylistEntry[] =
        info.entries && info.entries.length > 0
          ? info.entries
          : [
              {
                id: info.id,
                url: info.url,
                title: info.title,
                uploader: info.uploader,
                duration: info.duration,
                thumbnail: info.thumbnail,
              },
            ];
      setEntriesCache((prev) => ({ ...prev, [pl.id]: list }));
      if (list.length !== pl.trackCount) {
        await api.saveOnlinePlaylist(
          pl.name,
          pl.url,
          pl.thumbnail || info.thumbnail || list[0]?.thumbnail,
          list.length
        );
        await onRefreshOnlinePlaylists();
      }
    } catch (err) {
      onNotify("error", "Liste Yüklenemedi", String(err));
    } finally {
      setLoadingEntries(false);
    }
  };

  const handleAddPlaylist = async (e: React.FormEvent) => {
    e.preventDefault();
    const trimmed = newUrl.trim();
    if (!trimmed) return;
    setAdding(true);
    try {
      const info = await api.inspectUrl(trimmed, true);
      const list: PlaylistEntry[] =
        info.entries && info.entries.length > 0
          ? info.entries
          : [
              {
                id: info.id,
                url: info.url,
                title: info.title,
                uploader: info.uploader,
                duration: info.duration,
                thumbnail: info.thumbnail,
              },
            ];
      const saved = await api.saveOnlinePlaylist(
        info.title || "Online Oynatma Listesi",
        trimmed,
        info.thumbnail || list[0]?.thumbnail,
        list.length
      );
      setEntriesCache((prev) => ({ ...prev, [saved.id]: list }));
      setSelected(saved);
      setNewUrl("");
      await onRefreshOnlinePlaylists();
      onNotify(
        "success",
        "Online Liste Kaydedildi",
        `"${saved.name}" (${list.length} parça) indirmeden dinlemek üzere eklendi.`
      );
    } catch (err) {
      onNotify("error", "Liste Eklenemedi", String(err));
    } finally {
      setAdding(false);
    }
  };

  const handleDelete = async (pl: OnlinePlaylist) => {
    try {
      await api.deleteOnlinePlaylist(pl.id);
      if (selected?.id === pl.id) setSelected(null);
      await onRefreshOnlinePlaylists();
      onNotify("info", "Liste Kaldırıldı", `"${pl.name}" silindi.`);
    } catch (err) {
      onNotify("error", "Silinemedi", String(err));
    }
  };

  const filteredEntries = useMemo(() => {
    const q = search.trim().toLowerCase();
    if (!q) return currentEntries;
    return currentEntries.filter(
      (e) =>
        e.title.toLowerCase().includes(q) ||
        e.uploader.toLowerCase().includes(q)
    );
  }, [currentEntries, search]);

  return (
    <div className="grid grid-cols-1 lg:grid-cols-12 gap-4 pb-8">
      {/* Left: Saved Online Playlists */}
      <section className="lg:col-span-4 tk-panel rounded-2xl p-4 flex flex-col gap-3">
        <div>
          <h3 className="text-sm font-semibold text-white">Kayıtlı Online Listeler</h3>
          <p className="text-[11px] text-slate-400">
            Linki kaydet, indirmeden tek tıkla dinle veya izle
          </p>
        </div>

        <form onSubmit={handleAddPlaylist} className="flex gap-1.5">
          <input
            type="text"
            value={newUrl}
            onChange={(e) => setNewUrl(e.target.value)}
            placeholder="YouTube / SoundCloud liste linki..."
            className="tk-input flex-1 h-9 px-3 rounded-xl text-xs"
          />
          <button
            type="submit"
            disabled={adding || !newUrl.trim()}
            className="tk-btn-primary h-9 px-3 rounded-xl text-xs flex items-center gap-1 cursor-pointer disabled:opacity-50 shrink-0"
          >
            {adding ? (
              <Loader2 className="w-3.5 h-3.5 animate-spin" />
            ) : (
              <Plus className="w-3.5 h-3.5" />
            )}
            <span>Kaydet</span>
          </button>
        </form>

        {onlinePlaylists.length === 0 ? (
          <div className="py-10 px-4 text-center space-y-2.5 border border-dashed border-white/10 rounded-xl">
            <ListMusic className="w-8 h-8 text-slate-500 mx-auto" />
            <p className="text-xs font-medium text-slate-300">Henüz kayıtlı online liste yok</p>
            <p className="text-[11px] text-slate-500">
              Yukarıya bir oynatma listesi linki yapıştır veya gömülü tarayıcıda « Oynatma Listesini Kaydet » tuşuna bas.
            </p>
          </div>
        ) : (
          <div className="space-y-1.5 max-h-[60vh] overflow-y-auto pr-1">
            {onlinePlaylists.map((pl) => {
              const active = selected?.id === pl.id;
              return (
                <div
                  key={pl.id}
                  onClick={() => loadEntriesForPlaylist(pl)}
                  className={`p-2.5 rounded-xl border cursor-pointer flex items-center gap-2.5 group transition-colors ${
                    active ? "tk-chip-active" : "tk-card"
                  }`}
                >
                  {pl.thumbnail ? (
                    <img
                      src={pl.thumbnail}
                      alt=""
                      className="w-11 h-11 rounded-lg object-cover shrink-0 bg-black/40"
                    />
                  ) : (
                    <div className="w-11 h-11 rounded-lg bg-white/[0.06] flex items-center justify-center shrink-0">
                      <ListMusic className="w-4 h-4 text-slate-400" />
                    </div>
                  )}
                  <div className="min-w-0 flex-1">
                    <p className="text-xs font-semibold text-white truncate">{pl.name}</p>
                    <p className="text-[10px] text-slate-400 mt-0.5">
                      {pl.trackCount > 0 ? `${pl.trackCount} parça` : "Çevrimiçi Liste"}
                    </p>
                  </div>
                  <button
                    type="button"
                    onClick={(e) => {
                      e.stopPropagation();
                      handleDelete(pl);
                    }}
                    title="Listeyi Sil"
                    className="p-1.5 rounded-lg opacity-0 group-hover:opacity-100 hover:bg-rose-500/20 text-slate-400 hover:text-rose-300 cursor-pointer"
                  >
                    <Trash2 className="w-3.5 h-3.5" />
                  </button>
                </div>
              );
            })}
          </div>
        )}
      </section>

      {/* Right: Track List */}
      <section className="lg:col-span-8 tk-panel rounded-2xl p-4 flex flex-col gap-3.5">
        {!selected ? (
          <div className="py-16 text-center space-y-2">
            <Headphones className="w-9 h-9 text-slate-500 mx-auto" />
            <p className="text-sm font-semibold text-white">Online Oynatma Listesi Seçin</p>
            <p className="text-xs text-slate-400">
              Soldan kayıtlı bir listeye tıklayarak tüm şarkıları indirmeden sırayla veya karışık dinleyebilirsin.
            </p>
          </div>
        ) : (
          <>
            <div className="flex flex-wrap items-center justify-between gap-3 pb-3 border-b border-white/[0.07]">
              <div className="min-w-0">
                <h2 className="text-base font-bold text-white truncate">{selected.name}</h2>
                <p className="text-[11px] text-slate-400 truncate">
                  {filteredEntries.length} parça · İndirmeden anında akış
                </p>
              </div>
              <div className="flex flex-wrap items-center gap-1.5">
                {filteredEntries.length > 0 && (
                  <>
                    <button
                      type="button"
                      onClick={() => onPlayOnlineEntries(filteredEntries, 0, "audio", false)}
                      className="tk-btn-primary h-8 px-3 rounded-lg text-xs flex items-center gap-1.5 cursor-pointer"
                    >
                      <Headphones className="w-3.5 h-3.5" />
                      <span>Ses Olarak Dinle</span>
                    </button>
                    <button
                      type="button"
                      onClick={() => onPlayOnlineEntries(filteredEntries, 0, "video", false)}
                      className="tk-btn-ghost h-8 px-3 rounded-lg text-xs flex items-center gap-1.5 cursor-pointer"
                    >
                      <Film className="w-3.5 h-3.5" />
                      <span>Video İzle</span>
                    </button>
                    <button
                      type="button"
                      onClick={() => onPlayOnlineEntries(filteredEntries, 0, "audio", true)}
                      className="tk-btn-accent h-8 px-3 rounded-lg text-xs flex items-center gap-1.5 cursor-pointer"
                    >
                      <Shuffle className="w-3.5 h-3.5" />
                      <span>Karışık</span>
                    </button>
                  </>
                )}
                <button
                  type="button"
                  onClick={() => onOpenInBrowser(selected.url)}
                  title="Doğrudan TKPlay tarayıcısında aç"
                  className="tk-btn-ghost h-8 px-2.5 rounded-lg text-xs flex items-center gap-1 cursor-pointer"
                >
                  <Compass className="w-3.5 h-3.5 text-cyan-300" />
                  <span>Tarayıcıda Aç</span>
                </button>
                <button
                  type="button"
                  onClick={() => onSendToDownloader(selected.url, true)}
                  title="İndiriciye Gönder"
                  className="tk-btn-ghost h-8 px-2.5 rounded-lg text-xs flex items-center gap-1 cursor-pointer"
                >
                  <Download className="w-3.5 h-3.5" />
                </button>
                <button
                  type="button"
                  onClick={() => loadEntriesForPlaylist(selected, true)}
                  title="Listeyi Yenile"
                  className="tk-btn-ghost h-8 px-2.5 rounded-lg text-xs cursor-pointer"
                >
                  <RefreshCw className={`w-3.5 h-3.5 ${loadingEntries ? "animate-spin" : ""}`} />
                </button>
              </div>
            </div>

            <div className="relative w-full sm:w-64">
              <Search className="w-3.5 h-3.5 text-slate-500 absolute left-3 top-1/2 -translate-y-1/2" />
              <input
                type="text"
                value={search}
                onChange={(e) => setSearch(e.target.value)}
                placeholder="Listedeki şarkılarda ara..."
                className="tk-input w-full h-8 pl-8 pr-3 rounded-lg text-xs"
              />
            </div>

            {loadingEntries ? (
              <div className="py-16 flex flex-col items-center justify-center gap-2 text-slate-400">
                <Loader2 className="w-6 h-6 animate-spin" style={{ color: "var(--tk-primary)" }} />
                <p className="text-xs">Liste parçaları çekiliyor...</p>
              </div>
            ) : (
              <div className="max-h-[54vh] overflow-y-auto space-y-1 pr-1">
                {filteredEntries.length === 0 ? (
                  <p className="text-xs text-slate-500 text-center py-10">
                    Parça bulunamadı.
                  </p>
                ) : (
                  <GrowingList items={filteredEntries}>
                  {(entry, idx) => (
                    <div
                      key={entry.id + idx}
                      onClick={() => onPlayOnlineEntries(filteredEntries, idx, "audio", false)}
                      className="p-2 rounded-xl bg-black/20 hover:bg-white/[0.06] border border-transparent hover:border-white/10 flex items-center gap-3 cursor-pointer group transition-colors"
                    >
                      <span className="text-[11px] font-mono text-slate-500 w-7 text-right shrink-0">
                        {idx + 1}.
                      </span>
                      {entry.thumbnail ? (
                        <img
                          src={entry.thumbnail}
                          alt=""
                          loading="lazy"
                          className="w-10 h-7 rounded-md object-cover shrink-0 bg-black/40"
                        />
                      ) : (
                        <div className="w-10 h-7 rounded-md bg-white/[0.05] flex items-center justify-center shrink-0">
                          <Headphones className="w-3.5 h-3.5 text-slate-400" />
                        </div>
                      )}
                      <div className="min-w-0 flex-1">
                        <p className="text-xs font-medium text-white truncate">{entry.title}</p>
                        <p className="text-[10px] text-slate-400 truncate">
                          {entry.uploader}
                          {entry.duration ? ` · ${formatDuration(entry.duration)}` : ""}
                        </p>
                      </div>
                      <button
                        type="button"
                        onClick={(e) => {
                          e.stopPropagation();
                          onOpenInBrowser(entry.url);
                        }}
                        title="Tarayıcıda Reklamsız Aç"
                        className="p-1.5 rounded-lg text-slate-500 hover:text-cyan-300 hover:bg-white/10 shrink-0 cursor-pointer"
                      >
                        <Compass className="w-3.5 h-3.5" />
                      </button>
                      <Play className="w-3.5 h-3.5 text-slate-500 group-hover:text-white fill-current shrink-0" />
                    </div>
                  )}
                  </GrowingList>
                )}
              </div>
            )}
          </>
        )}
      </section>
    </div>
  );
};
