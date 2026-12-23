import React, { useCallback, useEffect, useRef, useState } from "react";
import { open } from "@tauri-apps/plugin-dialog";
import {
  ArrowLeft,
  ArrowRight,
  Bookmark,
  BookmarkPlus,
  CheckCircle2,
  Code2,
  Download,
  EyeOff,
  FileCode2,
  Film,
  FolderDown,
  FolderOpen,
  Globe,
  Headphones,
  Home,
  Link2,
  ListPlus,
  Loader2,
  Plus,
  Puzzle,
  RefreshCw,
  Search,
  ShieldCheck,
  Star,
  Trash2,
  X,
} from "lucide-react";
import { api } from "../api";
import type { BrowserExtension, BrowserStateSnapshot } from "../types";
import { tx } from "../i18n";

interface EmbeddedBrowserViewProps {
  active: boolean;
  browserState: BrowserStateSnapshot;
  onStateChange: (snap: BrowserStateSnapshot) => void;
  onSendToDownloader: (url: string, allowPlaylist: boolean) => void;
  onQuickAudioDownload: (url: string) => void;
  onSaveOnlinePlaylistUrl: (url: string) => void;
  onNotify: (kind: "info" | "success" | "error", title: string, message: string) => void;
}

type SearchEngineId = "google" | "duckduckgo" | "youtube" | "bing";

interface QuickSite {
  id: string;
  name: string;
  subtitle: string;
  url: string;
  dot: string;
  pinnedBar?: boolean;
}

const SEARCH_ENGINES: { id: SearchEngineId; label: string; short: string; placeholder: string }[] = [
  { id: "google", label: "Google", short: "G", placeholder: tx("Search Google or type an address (e.g. google.com)...", "Google'da ara veya adres yaz (örn: google.com)...") },
  { id: "duckduckgo", label: "DuckDuckGo", short: "DDG", placeholder: tx("Search privately with DuckDuckGo or type an address...", "DuckDuckGo'da gizli ara veya adres yaz...") },
  { id: "youtube", label: "YouTube", short: "YT", placeholder: tx("Search YouTube for videos/music or type an address...", "YouTube'da video/müzik ara veya adres yaz...") },
  { id: "bing", label: "Bing", short: "Bing", placeholder: tx("Search Bing or type an address...", "Bing'de ara veya adres yaz...") },
];

const QUICK_SITES: QuickSite[] = [
  { id: "google", name: "Google", subtitle: tx("Web Search", "Web Arama"), url: "https://www.google.com", dot: "#4285f4", pinnedBar: true },
  { id: "youtube", name: "YouTube", subtitle: tx("Videos, Shorts & Playlists", "Video, Shorts & Listeler"), url: "https://www.youtube.com", dot: "#ef4444", pinnedBar: true },
  { id: "ytmusic", name: "YT Music", subtitle: tx("Albums & Songs", "Albümler & Şarkılar"), url: "https://music.youtube.com", dot: "#f97316", pinnedBar: true },
  { id: "soundcloud", name: "SoundCloud", subtitle: tx("Independent Music & Sets", "Bağımsız Müzik & Setler"), url: "https://soundcloud.com", dot: "#fb923c", pinnedBar: true },
  { id: "tiktok", name: "TikTok", subtitle: tx("Short Videos & Sounds", "Kısa Videolar & Sesler"), url: "https://www.tiktok.com", dot: "#22d3ee", pinnedBar: true },
  { id: "instagram", name: "Instagram", subtitle: tx("Reels & Videos", "Reels & Videolar"), url: "https://www.instagram.com", dot: "#ec4899", pinnedBar: true },
  { id: "x", name: "X (Twitter)", subtitle: tx("Posts & Videos", "Gönderi & Videolar"), url: "https://x.com", dot: "#94a3b8", pinnedBar: true },
  { id: "twitch", name: "Twitch", subtitle: tx("Live Streams & Clips", "Canlı Yayın & Klipler"), url: "https://www.twitch.tv", dot: "#a855f7", pinnedBar: true },
  { id: "reddit", name: "Reddit", subtitle: tx("Community & Videos", "Topluluk & Videolar"), url: "https://www.reddit.com", dot: "#f43f5e" },
  { id: "facebook", name: "Facebook", subtitle: "Reels & Watch", url: "https://www.facebook.com/watch", dot: "#3b82f6" },
  { id: "vimeo", name: "Vimeo", subtitle: tx("Cinematic 4K Videos", "Sinematik 4K Videolar"), url: "https://vimeo.com", dot: "#38bdf8" },
  { id: "dailymotion", name: "Dailymotion", subtitle: tx("Clips & Videos", "Klipler & Videolar"), url: "https://www.dailymotion.com", dot: "#6366f1" },
  { id: "bandcamp", name: "Bandcamp", subtitle: tx("Hi-Fi Albums", "Hi-Fi Albümler"), url: "https://bandcamp.com", dot: "#14b8a6" },
  { id: "duckduckgo", name: "DuckDuckGo", subtitle: tx("Private Search", "Gizli Arama"), url: "https://duckduckgo.com", dot: "#eab308" },
];

const BOOKMARKS_KEY = "tkplay_custom_bookmarks_v1";
const ENGINE_KEY = "tkplay_search_engine_v1";

export const EmbeddedBrowserView: React.FC<EmbeddedBrowserViewProps> = ({
  active,
  browserState,
  onStateChange,
  onSendToDownloader,
  onQuickAudioDownload,
  onSaveOnlinePlaylistUrl,
  onNotify,
}) => {
  const viewportRef = useRef<HTMLDivElement | null>(null);
  const omniboxRef = useRef<HTMLInputElement | null>(null);
  const autoOpenedRef = useRef(false);
  const lastBoundsRef = useRef<string>("");
  const rafRef = useRef<number | null>(null);

  const activeTab =
    browserState.tabs.find((t) => t.id === browserState.activeTabId) || null;
  const isNewTabPage = !activeTab || activeTab.url === "tkplay://newtab";

  const [searchEngine, setSearchEngine] = useState<SearchEngineId>(() => {
    try {
      const saved = localStorage.getItem(ENGINE_KEY) as SearchEngineId | null;
      if (saved && SEARCH_ENGINES.some((e) => e.id === saved)) return saved;
    } catch {
      // ignore
    }
    return "google";
  });

  const [addressInput, setAddressInput] = useState("");
  const [startSearchInput, setStartSearchInput] = useState("");
  const [showBookmarksBar, setShowBookmarksBar] = useState(true);
  const [bookmarks, setBookmarks] = useState<{ name: string; url: string }[]>(() => {
    try {
      const raw = localStorage.getItem(BOOKMARKS_KEY);
      if (raw) return JSON.parse(raw);
    } catch {
      // ignore
    }
    return [];
  });
  const [showAddBm, setShowAddBm] = useState(false);
  const [newBmName, setNewBmName] = useState("");
  const [newBmUrl, setNewBmUrl] = useState("");

  const [showExtensions, setShowExtensions] = useState(false);
  const [showBrowserDownloads, setShowBrowserDownloads] = useState(false);
  const [extensions, setExtensions] = useState<BrowserExtension[]>([]);
  const [extUrlInput, setExtUrlInput] = useState("");
  const [installingUrl, setInstallingUrl] = useState(false);

  // Custom script editor state
  const [showEditor, setShowEditor] = useState(false);
  const [edName, setEdName] = useState("");
  const [edDesc, setEdDesc] = useState("");
  const [edMatch, setEdMatch] = useState("*");
  const [edJs, setEdJs] = useState("");
  const [edCss, setEdCss] = useState("");

  const activeEngineMeta =
    SEARCH_ENGINES.find((e) => e.id === searchEngine) || SEARCH_ENGINES[0];

  const updateSearchEngine = (next: SearchEngineId) => {
    setSearchEngine(next);
    try {
      localStorage.setItem(ENGINE_KEY, next);
    } catch {
      // ignore
    }
  };

  const saveBookmarks = (next: { name: string; url: string }[]) => {
    setBookmarks(next);
    try {
      localStorage.setItem(BOOKMARKS_KEY, JSON.stringify(next));
    } catch {
      // ignore
    }
  };

  useEffect(() => {
    if (document.activeElement === omniboxRef.current) return;
    if (!activeTab || activeTab.url === "tkplay://newtab") {
      setAddressInput("");
    } else {
      setAddressInput(activeTab.url);
    }
  }, [activeTab?.id, activeTab?.url]);

  // Keep YouTube / YouTube Shorts / SPA watch URLs 100% live in the address bar
  useEffect(() => {
    if (!active || isNewTabPage || showExtensions || showBrowserDownloads) return;
    const id = setInterval(() => {
      if (document.hidden) return;
      api
        .browserGetActiveUrl()
        .then((liveUrl) => {
          if (liveUrl && document.activeElement !== omniboxRef.current) {
            setAddressInput((prev) => (prev === liveUrl ? prev : liveUrl));
          }
        })
        .catch(() => {});
    }, 1200);
    return () => clearInterval(id);
  }, [active, isNewTabPage, showExtensions, showBrowserDownloads]);

  const resolveFreshTabUrl = async (): Promise<string | null> => {
    try {
      const live = await api.browserGetActiveUrl();
      if (live && live !== "tkplay://newtab") return live;
    } catch {
      // fallback
    }
    if (activeTab?.url && activeTab.url !== "tkplay://newtab") {
      return activeTab.url;
    }
    return null;
  };

  const loadExtensions = useCallback(async () => {
    try {
      const list = await api.listExtensions();
      setExtensions(list);
    } catch {
      // ignore
    }
  }, []);

  useEffect(() => {
    loadExtensions();
  }, [loadExtensions]);

  // Deduplicated, rAF-throttled bounds sync — prevents focus theft & Win32 storms
  const pushBoundsNow = useCallback(
    (force = false) => {
      const shouldShow =
        active &&
        !showExtensions &&
        !showBrowserDownloads &&
        !isNewTabPage &&
        browserState.tabs.length > 0;

      if (!shouldShow || !viewportRef.current) {
        const key = "hidden";
        if (force || lastBoundsRef.current !== key) {
          lastBoundsRef.current = key;
          api.browserSetBounds(0, 0, 0, 0, false).catch(() => {});
        }
        return;
      }

      const rect = viewportRef.current.getBoundingClientRect();
      const x = Math.round(rect.left);
      const y = Math.round(rect.top);
      const w = Math.round(rect.width);
      const h = Math.round(rect.height);

      if (w < 20 || h < 20) {
        const key = "hidden";
        if (force || lastBoundsRef.current !== key) {
          lastBoundsRef.current = key;
          api.browserSetBounds(0, 0, 0, 0, false).catch(() => {});
        }
        return;
      }

      const key = `${x},${y},${w},${h},1,${browserState.activeTabId || ""}`;
      if (force || lastBoundsRef.current !== key) {
        lastBoundsRef.current = key;
        api.browserSetBounds(x, y, w, h, true).catch(() => {});
      }
    },
    [
      active,
      showExtensions,
      showBrowserDownloads,
      isNewTabPage,
      browserState.tabs.length,
      browserState.activeTabId,
    ]
  );

  const scheduleBoundsSync = useCallback(() => {
    if (rafRef.current !== null) cancelAnimationFrame(rafRef.current);
    rafRef.current = requestAnimationFrame(() => {
      rafRef.current = null;
      pushBoundsNow(false);
    });
  }, [pushBoundsNow]);

  useEffect(() => {
    pushBoundsNow(true);
    const onResize = () => scheduleBoundsSync();
    window.addEventListener("resize", onResize);

    let ro: ResizeObserver | null = null;
    if (viewportRef.current && typeof ResizeObserver !== "undefined") {
      ro = new ResizeObserver(() => scheduleBoundsSync());
      ro.observe(viewportRef.current);
    }

    return () => {
      if (rafRef.current !== null) cancelAnimationFrame(rafRef.current);
      window.removeEventListener("resize", onResize);
      ro?.disconnect();
    };
  }, [pushBoundsNow, scheduleBoundsSync, showBookmarksBar]);

  // Open a clean New Tab Start Page on startup (zero WebView2 overhead until user searches/clicks!)
  useEffect(() => {
    if (!active || autoOpenedRef.current) return;
    if (browserState.tabs.length > 0) {
      autoOpenedRef.current = true;
      return;
    }
    autoOpenedRef.current = true;
    // After a reload (language change) the tabs are still open in the backend.
    api
      .browserGetState()
      .then((s) => (s.tabs.length > 0 ? s : api.browserCreateTab("tkplay://newtab", false, searchEngine)))
      .then(onStateChange)
      .catch(() => {});
  }, [active, browserState.tabs.length, onStateChange, searchEngine]);

  const ensureViewportBoundsBeforeLoad = async () => {
    if (!viewportRef.current) return;
    const rect = viewportRef.current.getBoundingClientRect();
    const x = Math.round(rect.left);
    const y = Math.round(rect.top);
    const w = Math.round(rect.width);
    const h = Math.round(rect.height);
    if (w >= 20 && h >= 20) {
      lastBoundsRef.current = `${x},${y},${w},${h},1,${browserState.activeTabId || ""}`;
      await api.browserSetBounds(x, y, w, h, true).catch(() => {});
    }
  };

  const handleCreateTab = useCallback(
    async (url = "tkplay://newtab", incognito = false) => {
      setShowExtensions(false);
      setShowBrowserDownloads(false);
      try {
        if (url !== "tkplay://newtab") {
          await ensureViewportBoundsBeforeLoad();
        } else {
          lastBoundsRef.current = "hidden";
        }
        const snap = await api.browserCreateTab(url, incognito, searchEngine);
        onStateChange(snap);
      } catch (err) {
        onNotify("error", tx("Couldn't Open Tab", "Sekme Açılamadı"), String(err));
      }
    },
    [onNotify, onStateChange, searchEngine]
  );

  const handleNavigateCurrent = useCallback(
    async (rawInput: string) => {
      const target = rawInput.trim();
      if (!target) return;
      setShowExtensions(false);
      setShowBrowserDownloads(false);
      setStartSearchInput("");
      try {
        if (target !== "tkplay://newtab") {
          await ensureViewportBoundsBeforeLoad();
        } else {
          lastBoundsRef.current = "hidden";
        }
        if (!activeTab) {
          const snap = await api.browserCreateTab(target, false, searchEngine);
          onStateChange(snap);
        } else {
          const snap = await api.browserNavigateTab(activeTab.id, target, searchEngine);
          onStateChange(snap);
        }
      } catch (err) {
        onNotify("error", tx("Couldn't Open Page", "Sayfa Açılamadı"), String(err));
      }
    },
    [activeTab, onNotify, onStateChange, searchEngine]
  );

  const handleSwitchTab = async (tabId: string) => {
    setShowExtensions(false);
    setShowBrowserDownloads(false);
    try {
      const snap = await api.browserSwitchTab(tabId);
      onStateChange(snap);
    } catch (err) {
      onNotify("error", tx("Tab Error", "Sekme Hatası"), String(err));
    }
  };

  const handleCloseTab = async (e: React.MouseEvent, tabId: string) => {
    e.stopPropagation();
    try {
      const snap = await api.browserCloseTab(tabId);
      if (snap.tabs.length === 0) {
        const fresh = await api.browserCreateTab("tkplay://newtab", false, searchEngine);
        onStateChange(fresh);
      } else {
        onStateChange(snap);
      }
    } catch (err) {
      onNotify("error", tx("Couldn't Close Tab", "Sekme Kapatılamadı"), String(err));
    }
  };

  const handleTabControl = async (action: "back" | "forward" | "reload") => {
    if (!activeTab || isNewTabPage) return;
    try {
      await api.browserTabControl(activeTab.id, action);
    } catch {
      // ignore
    }
  };

  const handleGoHome = async () => {
    setShowExtensions(false);
    setShowBrowserDownloads(false);
    if (!activeTab) {
      await handleCreateTab("tkplay://newtab", false);
      return;
    }
    await handleNavigateCurrent("tkplay://newtab");
  };

  // Standard browser keyboard shortcuts
  useEffect(() => {
    if (!active) return;
    const onKeyDown = (e: KeyboardEvent) => {
      if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === "t") {
        e.preventDefault();
        handleCreateTab("tkplay://newtab", false);
      } else if ((e.ctrlKey || e.metaKey) && e.shiftKey && e.key.toLowerCase() === "n") {
        e.preventDefault();
        handleCreateTab("tkplay://newtab", true);
      } else if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === "l") {
        e.preventDefault();
        omniboxRef.current?.focus();
        omniboxRef.current?.select();
      }
    };
    window.addEventListener("keydown", onKeyDown);
    return () => window.removeEventListener("keydown", onKeyDown);
  }, [active, handleCreateTab]);

  const isCurrentBookmarked =
    !isNewTabPage && activeTab
      ? bookmarks.some((b) => b.url === activeTab.url)
      : false;

  const handleToggleCurrentBookmark = async () => {
    if (!activeTab || isNewTabPage) return;
    const liveUrl = (await resolveFreshTabUrl()) || activeTab.url;
    if (bookmarks.some((b) => b.url === liveUrl)) {
      saveBookmarks(bookmarks.filter((b) => b.url !== liveUrl));
      onNotify("info", tx("Bookmark Removed", "Yer İmi Kaldırıldı"), tx(`"${activeTab.title}" was removed.`, `"${activeTab.title}" silindi.`));
    } else {
      const cleanName = activeTab.title.replace(/^(Private|Gizli) · /, "") || liveUrl;
      saveBookmarks([...bookmarks, { name: cleanName.slice(0, 36), url: liveUrl }]);
      onNotify("success", tx("Bookmark Added", "Yer İmi Eklendi"), tx(`"${cleanName}" was saved to the quick bar.`, `"${cleanName}" hızlı çubuğa kaydedildi.`));
    }
  };

  const handleAddCustomBookmark = (e: React.FormEvent) => {
    e.preventDefault();
    if (!newBmName.trim() || !newBmUrl.trim()) return;
    const normalized = /^https?:\/\//i.test(newBmUrl.trim())
      ? newBmUrl.trim()
      : `https://${newBmUrl.trim()}`;
    saveBookmarks([...bookmarks, { name: newBmName.trim(), url: normalized }]);
    setNewBmName("");
    setNewBmUrl("");
    setShowAddBm(false);
    onNotify("success", tx("Bookmark Added", "Yer İmi Eklendi"), tx(`"${newBmName.trim()}" was saved.`, `"${newBmName.trim()}" kaydedildi.`));
  };

  const handleToggleExt = async (ext: BrowserExtension) => {
    try {
      await api.toggleExtension(ext.id, !ext.enabled);
      await loadExtensions();
      onNotify(
        "info",
        ext.name,
        !ext.enabled
          ? tx("Extension turned on. Press 'Apply to Active Tab' to use it in the open tab.", "Eklenti etkinleştirildi. Aktif sekmeye uygulamak için 'Aktif Sekmeye Uygula'ya basın.")
          : tx("Extension turned off.", "Eklenti devre dışı bırakıldı.")
      );
    } catch (err) {
      onNotify("error", tx("Error", "Hata"), String(err));
    }
  };

  const handleDeleteExt = async (ext: BrowserExtension) => {
    try {
      await api.deleteExtension(ext.id);
      await loadExtensions();
      onNotify("info", tx("Extension Deleted", "Eklenti Silindi"), tx(`"${ext.name}" was removed.`, `"${ext.name}" kaldırıldı.`));
    } catch (err) {
      onNotify("error", tx("Couldn't Delete", "Silinemedi"), String(err));
    }
  };

  const handleImportFile = async () => {
    try {
      const picked = await open({
        multiple: false,
        title: tx("Choose an Extension File (.user.js, .js, .css)", "Eklenti Dosyası Seç (.user.js, .js, .css)"),
        filters: [{ name: tx("Extension Files", "Eklenti Dosyaları"), extensions: ["js", "css"] }],
      });
      if (typeof picked === "string" && picked.trim()) {
        const saved = await api.importExtensionFile(picked);
        await loadExtensions();
        onNotify("success", tx("Extension Installed", "Eklenti Kuruldu"), tx(`"${saved.name}" was added to the browser.`, `"${saved.name}" tarayıcıya eklendi.`));
      }
    } catch (err) {
      onNotify("error", tx("Import Error", "İçe Aktarma Hatası"), String(err));
    }
  };

  const handleImportFolder = async () => {
    try {
      const picked = await open({
        directory: true,
        multiple: false,
        title: tx("Choose an Unpacked Extension Folder (with manifest.json)", "Açık Eklenti Klasörü Seç (manifest.json içeren)"),
      });
      if (typeof picked === "string" && picked.trim()) {
        const saved = await api.importExtensionFolder(picked);
        await loadExtensions();
        onNotify("success", tx("Extension Package Installed", "Paket Eklenti Kuruldu"), tx(`"${saved.name}" was added.`, `"${saved.name}" başarıyla eklendi.`));
      }
    } catch (err) {
      onNotify("error", tx("Folder Extension Error", "Klasör Eklentisi Hatası"), String(err));
    }
  };

  const handleInstallFromUrl = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!extUrlInput.trim()) return;
    setInstallingUrl(true);
    try {
      const saved = await api.installExtensionUrl(extUrlInput.trim());
      setExtUrlInput("");
      await loadExtensions();
      onNotify("success", tx("Extension Downloaded", "Eklenti İndirildi"), tx(`"${saved.name}" was installed.`, `"${saved.name}" kuruldu.`));
    } catch (err) {
      onNotify("error", tx("URL Extension Error", "URL Eklenti Hatası"), String(err));
    } finally {
      setInstallingUrl(false);
    }
  };

  const handleSaveCustomScript = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!edName.trim() || (!edJs.trim() && !edCss.trim())) {
      onNotify("error", tx("Something Is Missing", "Eksik Alan"), tx("Enter a name and at least one JS or CSS code.", "Eklenti adı ve en az bir JS veya CSS kodu girin."));
      return;
    }
    try {
      const saved = await api.saveCustomExtension({
        id: `custom-${Date.now()}`,
        name: edName.trim(),
        description: edDesc.trim() || tx("Written by the user", "Kullanıcı tarafından yazıldı"),
        version: "1.0.0",
        author: tx("You", "Sen"),
        matchPattern: edMatch.trim() || "*",
        jsCode: edJs,
        cssCode: edCss,
        enabled: true,
        isBuiltin: false,
        createdAt: new Date().toISOString(),
      });
      setEdName("");
      setEdDesc("");
      setEdMatch("*");
      setEdJs("");
      setEdCss("");
      setShowEditor(false);
      await loadExtensions();
      onNotify("success", tx("Custom Extension Saved", "Özel Eklenti Kaydedildi"), tx(`"${saved.name}" is on.`, `"${saved.name}" aktif edildi.`));
    } catch (err) {
      onNotify("error", tx("Couldn't Save", "Kaydedilemedi"), String(err));
    }
  };

  const handleApplyExtensionsNow = async () => {
    setShowExtensions(false);
    try {
      const snap = await api.browserReloadWithExtensions();
      onStateChange(snap);
      onNotify("success", tx("Extensions Applied", "Eklentiler Uygulandı"), tx("The active tab was reloaded with the current extensions.", "Aktif sekme güncel eklentilerle yenilendi."));
    } catch (err) {
      onNotify("error", tx("Couldn't Reload", "Yenilenemedi"), String(err));
    }
  };

  const handlePickBrowserDownloadDir = async () => {
    try {
      const picked = await open({
        directory: true,
        multiple: false,
        defaultPath: browserState.browserDownloadDir || undefined,
        title: tx("Choose the Browser's Download Folder", "Tarayıcı Dosya İndirme Klasörünü Seçin"),
      });
      if (typeof picked === "string" && picked.trim()) {
        const snap = await api.browserSetDownloadDir(picked);
        onStateChange(snap);
        onNotify("success", tx("Folder Updated", "Klasör Güncellendi"), tx(`Browser files will now be saved here: ${picked}`, `Tarayıcı dosyaları artık buraya inecek: ${picked}`));
      }
    } catch (err) {
      onNotify("error", tx("Couldn't Choose Folder", "Klasör Seçilemedi"), String(err));
    }
  };

  const handleExplicitVideoDownload = async () => {
    const u = await resolveFreshTabUrl();
    if (!u) return;
    try {
      await navigator.clipboard.writeText(u);
    } catch {
      // ignore clipboard permission error
    }
    onSendToDownloader(u, false);
  };

  const handleExplicitQuickMp3 = async () => {
    const u = await resolveFreshTabUrl();
    if (!u) return;
    try {
      await navigator.clipboard.writeText(u);
    } catch {
      // ignore
    }
    onQuickAudioDownload(u);
  };

  const enabledExtCount = extensions.filter((e) => e.enabled).length;
  const activeBrowserDlCount = (browserState.browserDownloads || []).filter(
    (d) => d.status === "downloading"
  ).length;
  const totalBrowserDlCount = (browserState.browserDownloads || []).length;

  return (
    <div className="h-full w-full flex flex-col overflow-hidden">
      {/* 1. Browser Tab Strip */}
      <div className="shrink-0 flex items-center gap-1.5 px-2.5 pt-2 pb-1.5 bg-black/35 border-b border-white/[0.06] overflow-x-auto">
        <div className="flex items-center gap-1 min-w-0 flex-1 overflow-x-auto">
          {browserState.tabs.map((tab) => {
            const isCurrent = tab.id === browserState.activeTabId && !showExtensions;
            return (
              <div
                key={tab.id}
                onClick={() => handleSwitchTab(tab.id)}
                className={`group flex items-center gap-2 h-8 px-3 rounded-lg text-xs max-w-[210px] min-w-[115px] cursor-pointer border transition-colors shrink-0 ${
                  isCurrent
                    ? tab.incognito
                      ? "bg-purple-500/20 border-purple-400/45 text-purple-100"
                      : "tk-chip-active text-white"
                    : tab.incognito
                      ? "bg-purple-950/35 border-purple-500/20 text-purple-300/80 hover:bg-purple-900/40"
                      : "bg-white/[0.03] border-white/[0.06] text-slate-400 hover:bg-white/[0.07] hover:text-slate-200"
                }`}
              >
                {tab.loading ? (
                  <Loader2 className="w-3.5 h-3.5 animate-spin shrink-0 text-cyan-400" />
                ) : tab.incognito ? (
                  <EyeOff className="w-3.5 h-3.5 shrink-0 text-purple-300" />
                ) : tab.url === "tkplay://newtab" ? (
                  <Search className="w-3.5 h-3.5 shrink-0 opacity-80" />
                ) : (
                  <Globe className="w-3.5 h-3.5 shrink-0 opacity-75" />
                )}
                <span className="truncate flex-1 font-medium">{tab.title}</span>
                <button
                  type="button"
                  onClick={(e) => handleCloseTab(e, tab.id)}
                  className="p-0.5 rounded hover:bg-white/15 opacity-70 hover:opacity-100 cursor-pointer shrink-0"
                  title={tx("Close Tab", "Sekmeyi Kapat")}
                >
                  <X className="w-3 h-3" />
                </button>
              </div>
            );
          })}
        </div>

        <div className="flex items-center gap-1 shrink-0">
          <button
            type="button"
            onClick={() => handleCreateTab("tkplay://newtab", false)}
            title={tx("New Tab (Ctrl+T)", "Yeni Sekme (Ctrl+T)")}
            className="h-8 px-2.5 rounded-lg bg-white/[0.05] hover:bg-white/[0.1] border border-white/[0.08] text-slate-200 text-xs font-medium flex items-center gap-1 cursor-pointer"
          >
            <Plus className="w-3.5 h-3.5" />
            <span className="hidden sm:inline">{tx("Tab", "Sekme")}</span>
          </button>
          <button
            type="button"
            onClick={() => handleCreateTab("tkplay://newtab", true)}
            title={tx("Open Private Tab (Ctrl+Shift+N)", "Gizli Sekme Aç (Ctrl+Shift+N)")}
            className="h-8 px-2.5 rounded-lg bg-purple-500/15 hover:bg-purple-500/25 border border-purple-400/35 text-purple-200 text-xs font-medium flex items-center gap-1.5 cursor-pointer"
          >
            <EyeOff className="w-3.5 h-3.5" />
            <span className="hidden sm:inline">{tx("Private", "Gizli")}</span>
          </button>
        </div>
      </div>

      {/* 2. Navigation, Smart Omnibox (URL + Search), AdBlock & Ciel Actions */}
      <div className="shrink-0 flex flex-wrap items-center gap-1.5 px-2.5 py-1.5 bg-black/25 border-b border-white/[0.06]">
        <div className="flex items-center gap-0.5">
          <button
            type="button"
            onClick={() => handleTabControl("back")}
            disabled={isNewTabPage}
            title={tx("Back", "Geri")}
            className="p-1.5 rounded-lg text-slate-400 hover:text-white hover:bg-white/[0.07] disabled:opacity-35 cursor-pointer"
          >
            <ArrowLeft className="w-4 h-4" />
          </button>
          <button
            type="button"
            onClick={() => handleTabControl("forward")}
            disabled={isNewTabPage}
            title={tx("Forward", "İleri")}
            className="p-1.5 rounded-lg text-slate-400 hover:text-white hover:bg-white/[0.07] disabled:opacity-35 cursor-pointer"
          >
            <ArrowRight className="w-4 h-4" />
          </button>
          <button
            type="button"
            onClick={() => handleTabControl("reload")}
            disabled={isNewTabPage}
            title={tx("Reload", "Yenile")}
            className="p-1.5 rounded-lg text-slate-400 hover:text-white hover:bg-white/[0.07] disabled:opacity-35 cursor-pointer"
          >
            <RefreshCw className={`w-3.5 h-3.5 ${activeTab?.loading ? "animate-spin" : ""}`} />
          </button>
          <button
            type="button"
            onClick={handleGoHome}
            title={tx("Home / New Tab", "Ana Sayfa / Yeni Sekme")}
            className={`p-1.5 rounded-lg cursor-pointer ${
              isNewTabPage && !showExtensions
                ? "text-white bg-white/[0.08]"
                : "text-slate-400 hover:text-white hover:bg-white/[0.07]"
            }`}
          >
            <Home className="w-3.5 h-3.5" />
          </button>
        </div>

        {/* Search Engine Selector + Smart Omnibox */}
        <form
          onSubmit={(e) => {
            e.preventDefault();
            handleNavigateCurrent(addressInput);
          }}
          className="flex-1 min-w-[220px] flex items-center gap-1"
        >
          <select
            value={searchEngine}
            onChange={(e) => updateSearchEngine(e.target.value as SearchEngineId)}
            title={tx("Default Search Engine", "Varsayılan Arama Motoru")}
            className="tk-input h-8 px-2 rounded-lg text-[11px] font-semibold cursor-pointer shrink-0"
          >
            {SEARCH_ENGINES.map((eng) => (
              <option key={eng.id} value={eng.id} className="bg-slate-900 text-white">
                {eng.label}
              </option>
            ))}
          </select>

          <div className="relative flex-1">
            {activeTab?.incognito ? (
              <span className="absolute left-2.5 top-1/2 -translate-y-1/2 inline-flex items-center gap-1 px-1.5 py-0.5 rounded bg-purple-500/25 text-purple-200 text-[10px] font-semibold">
                <EyeOff className="w-3 h-3" />
                {tx("PRIVATE", "GİZLİ")}
              </span>
            ) : (
              <Search className="w-3.5 h-3.5 text-slate-400 absolute left-3 top-1/2 -translate-y-1/2" />
            )}
            <input
              ref={omniboxRef}
              type="text"
              value={addressInput}
              onChange={(e) => setAddressInput(e.target.value)}
              onFocus={(e) => e.currentTarget.select()}
              placeholder={activeEngineMeta.placeholder}
              className={`tk-input w-full h-8 pr-8 rounded-lg text-xs ${
                activeTab?.incognito ? "pl-[68px] border-purple-500/40" : "pl-8"
              }`}
            />
            {!isNewTabPage && activeTab && (
              <button
                type="button"
                onClick={handleToggleCurrentBookmark}
                title={isCurrentBookmarked ? tx("Remove Bookmark", "Yer İminden Kaldır") : tx("Bookmark This Page", "Bu Sayfayı Yer İmlerine Ekle")}
                className={`absolute right-1.5 top-1/2 -translate-y-1/2 p-1 rounded hover:bg-white/10 cursor-pointer ${
                  isCurrentBookmarked ? "text-amber-400" : "text-slate-400 hover:text-white"
                }`}
              >
                <Star className={`w-3.5 h-3.5 ${isCurrentBookmarked ? "fill-current" : ""}`} />
              </button>
            )}
          </div>
        </form>

        {/* Right Controls: Bookmarks Bar toggle, AdBlock Shield, Extensions, Ciel Actions */}
        <div className="flex items-center gap-1 shrink-0">
          <button
            type="button"
            onClick={() => setShowBookmarksBar((v) => !v)}
            title={tx("Show / Hide the Quick Sites Bar", "Hızlı Siteler Çubuğunu Göster / Gizle")}
            className={`h-8 px-2 rounded-lg border text-xs flex items-center cursor-pointer ${
              showBookmarksBar
                ? "tk-chip-active text-white"
                : "bg-white/[0.04] hover:bg-white/[0.09] border-white/[0.08] text-slate-300"
            }`}
          >
            <Bookmark className="w-3.5 h-3.5" />
          </button>

          <button
            type="button"
            onClick={() => {
              setShowExtensions(false);
              setShowBrowserDownloads((v) => !v);
            }}
            title={tx("Browser Downloads (Normal Files & Folder)", "Tarayıcı Dosya İndirmeleri (Normal Dosyalar & Klasör Seçimi)")}
            className={`h-8 px-2.5 rounded-lg border text-xs font-medium flex items-center gap-1.5 cursor-pointer ${
              showBrowserDownloads
                ? "tk-chip-active text-white"
                : "bg-white/[0.04] hover:bg-white/[0.09] border-white/[0.08] text-slate-200"
            }`}
          >
            <FolderDown className={`w-3.5 h-3.5 ${activeBrowserDlCount > 0 ? "text-cyan-300 animate-bounce" : ""}`} />
            {totalBrowserDlCount > 0 && (
              <span className="text-[10px] px-1.5 rounded bg-white/10">{totalBrowserDlCount}</span>
            )}
          </button>

          <button
            type="button"
            onClick={() => {
              setShowBrowserDownloads(false);
              setShowExtensions((v) => !v);
            }}
            title={tx("Ciel Shield — Ads Blocked", "Ciel Shield — Engellenen Reklam Sayısı")}
            className="h-8 px-2.5 rounded-lg bg-emerald-500/15 hover:bg-emerald-500/25 border border-emerald-400/35 text-emerald-300 text-xs font-semibold flex items-center gap-1.5 cursor-pointer"
          >
            <ShieldCheck className="w-3.5 h-3.5" />
            <span>{browserState.blockedAdsCount}</span>
          </button>

          <button
            type="button"
            onClick={() => {
              setShowBrowserDownloads(false);
              setShowExtensions((v) => !v);
            }}
            title={tx("Browser Extensions (Install / Manage)", "Tarayıcı Eklentileri (Yükle / Yönet)")}
            className={`h-8 px-2.5 rounded-lg border text-xs font-medium flex items-center gap-1.5 cursor-pointer ${
              showExtensions
                ? "tk-chip-active text-white"
                : "bg-white/[0.04] hover:bg-white/[0.09] border-white/[0.08] text-slate-200"
            }`}
          >
            <Puzzle className="w-3.5 h-3.5" />
            <span className="hidden lg:inline">{tx("Extensions", "Eklentiler")}</span>
            <span className="text-[10px] px-1.5 rounded bg-white/10">{enabledExtCount}</span>
          </button>

          {!isNewTabPage && activeTab && (
            <>
              <span className="h-4 w-px bg-white/15 mx-0.5 hidden sm:inline-block" />
              <button
                type="button"
                onClick={handleExplicitVideoDownload}
                title={tx("Send this page's link to the Video/Music Downloader", "Bu sayfanın URL'sini kopyala ve Video/Müzik İndiriciye gönder")}
                className="tk-btn-primary h-8 px-2.5 rounded-lg text-xs flex items-center gap-1.5 cursor-pointer"
              >
                <Film className="w-3.5 h-3.5" />
                <span className="hidden xl:inline">{tx("Download Video", "Video İndir")}</span>
              </button>
              <button
                type="button"
                onClick={handleExplicitQuickMp3}
                title={tx("Download this page as a quick MP3 (320 kbps)", "Bu sayfanın URL'sini kopyala ve Hızlı MP3 (320 kbps) indir")}
                className="tk-btn-ghost h-8 px-2 rounded-lg text-xs flex items-center gap-1 cursor-pointer"
              >
                <Headphones className="w-3.5 h-3.5" />
              </button>
              <button
                type="button"
                onClick={async () => {
                  const u = await resolveFreshTabUrl();
                  if (u) onSaveOnlinePlaylistUrl(u);
                }}
                title={tx("Save the Playlist on This Page", "Bu Sayfadaki Oynatma Listesini Kaydet")}
                className="tk-btn-accent h-8 px-2 rounded-lg text-xs flex items-center gap-1 cursor-pointer"
              >
                <ListPlus className="w-3.5 h-3.5" />
              </button>
            </>
          )}
        </div>
      </div>

      {/* 3. Integrated Quick Sites & Bookmarks Bar (always right inside the browser!) */}
      {showBookmarksBar && !showExtensions && !showBrowserDownloads && (
        <div className="shrink-0 flex items-center gap-1.5 px-2.5 py-1 bg-black/20 border-b border-white/[0.06] overflow-x-auto">
          {QUICK_SITES.filter((s) => s.pinnedBar).map((site) => (
            <button
              key={site.id}
              type="button"
              onClick={() => handleNavigateCurrent(site.url)}
              className="h-6 px-2 rounded-md bg-white/[0.04] hover:bg-white/[0.11] text-[11px] font-medium text-slate-200 flex items-center gap-1.5 cursor-pointer shrink-0 transition-colors"
            >
              <span
                className="w-1.5 h-1.5 rounded-full shrink-0"
                style={{ backgroundColor: site.dot }}
              />
              <span>{site.name}</span>
            </button>
          ))}

          {bookmarks.length > 0 && (
            <span className="h-3.5 w-px bg-white/15 mx-0.5 shrink-0" />
          )}

          {bookmarks.map((bm, i) => (
            <button
              key={bm.url + i}
              type="button"
              onClick={() => handleNavigateCurrent(bm.url)}
              title={bm.url}
              className="h-6 px-2 rounded-md bg-white/[0.05] hover:bg-white/[0.12] text-[11px] font-medium text-amber-200 flex items-center gap-1 cursor-pointer shrink-0 max-w-[140px]"
            >
              <Star className="w-2.5 h-2.5 fill-current text-amber-400 shrink-0" />
              <span className="truncate">{bm.name}</span>
            </button>
          ))}
        </div>
      )}

      {/* 4. Main Content: Browser Downloads Drawer OR Extensions Drawer OR Native WebView2 Viewport / Start Page */}
      {showBrowserDownloads ? (
        <div className="flex-1 overflow-y-auto p-5 space-y-5">
          <div className="max-w-4xl mx-auto space-y-5">
            <div className="flex flex-wrap items-center justify-between gap-3">
              <div>
                <h2 className="text-lg font-bold text-white flex items-center gap-2">
                  <FolderDown className="w-5 h-5" style={{ color: "var(--tk-primary)" }} />
                  <span>{tx("Browser Downloads", "Tarayıcı Dosya İndirmeleri")}</span>
                </h2>
                <p className="text-xs text-slate-400 mt-0.5">
                  {tx("Normal files from websites (ZIP, EXE, PDF, images, extension files) are saved here directly, without going through the Video Downloader.", "Sitelerden indirdiğin normal dosyalar (ZIP, EXE, PDF, görsel, eklenti dosyaları) Video İndiriciye gönderilmeden doğrudan buraya iner.")}
                </p>
              </div>
              <button
                type="button"
                onClick={() => setShowBrowserDownloads(false)}
                className="tk-btn-ghost h-9 px-3.5 rounded-xl text-xs cursor-pointer"
              >
                {tx("Back to Browser", "Tarayıcıya Dön")}
              </button>
            </div>

            <section className="tk-panel rounded-2xl p-4 flex flex-wrap items-center justify-between gap-3">
              <div className="min-w-0 flex-1">
                <p className="text-[11px] font-semibold uppercase tracking-wider text-slate-400">
                  {tx("Browser Download Folder", "Tarayıcı İndirme Klasörü")}
                </p>
                <p className="text-xs font-mono text-white truncate mt-1">
                  {browserState.browserDownloadDir || tx("Default Downloads", "Varsayılan İndirilenler")}
                </p>
              </div>
              <div className="flex items-center gap-2 shrink-0">
                <button
                  type="button"
                  onClick={handlePickBrowserDownloadDir}
                  className="tk-btn-primary h-9 px-3.5 rounded-xl text-xs flex items-center gap-1.5 cursor-pointer"
                >
                  <FolderOpen className="w-3.5 h-3.5" />
                  <span>{tx("Choose Folder", "Klasör Seç")}</span>
                </button>
                {browserState.browserDownloadDir && (
                  <button
                    type="button"
                    onClick={() => api.revealInFolder(browserState.browserDownloadDir).catch(() => {})}
                    className="tk-btn-ghost h-9 px-3 rounded-xl text-xs cursor-pointer"
                  >
                    {tx("Open Folder", "Klasörü Aç")}
                  </button>
                )}
              </div>
            </section>

            <section className="space-y-2.5">
              <div className="flex items-center justify-between">
                <p className="text-[11px] font-semibold uppercase tracking-wider text-slate-500">
                  {tx("Recent Downloads (", "Son İndirilen Dosyalar (")}{totalBrowserDlCount})
                </p>
                {totalBrowserDlCount > 0 && (
                  <button
                    type="button"
                    onClick={() => api.browserClearFileDownloads().then(onStateChange).catch(() => {})}
                    className="text-xs text-slate-400 hover:text-white cursor-pointer"
                  >
                    {tx("Clear List", "Listeyi Temizle")}
                  </button>
                )}
              </div>

              {totalBrowserDlCount === 0 ? (
                <div className="tk-panel rounded-2xl py-12 px-6 text-center space-y-2">
                  <Download className="w-8 h-8 text-slate-600 mx-auto" />
                  <p className="text-xs font-medium text-slate-300">{tx("Nothing downloaded from the browser yet", "Henüz tarayıcıdan dosya indirilmedi")}</p>
                  <p className="text-[11px] text-slate-500">
                    {tx("When you download a file from any site, it goes to the folder you chose, like in any browser, and is listed here. To download a video or music, just press « Download Video » at the top.", "Herhangi bir siteden dosya indirdiğinde normal Google Chrome gibi seçtiğin klasöre iner ve burada listelenir. Video/müzik indirmek istediğinde ise üstteki « Video İndir » butonuna basman yeterli.")}
                  </p>
                </div>
              ) : (
                <div className="space-y-2">
                  {browserState.browserDownloads.map((dl) => {
                    const isScript = /\.(user\.js|js|css)$/i.test(dl.fileName);
                    return (
                      <div
                        key={dl.id}
                        className="tk-panel rounded-xl p-3.5 flex flex-wrap items-center justify-between gap-3"
                      >
                        <div className="min-w-0 flex-1">
                          <div className="flex items-center gap-2">
                            {dl.status === "downloading" ? (
                              <Loader2 className="w-3.5 h-3.5 animate-spin text-cyan-400 shrink-0" />
                            ) : dl.status === "completed" ? (
                              <CheckCircle2 className="w-3.5 h-3.5 text-emerald-400 shrink-0" />
                            ) : (
                              <X className="w-3.5 h-3.5 text-rose-400 shrink-0" />
                            )}
                            <p className="text-xs font-semibold text-white truncate">{dl.fileName}</p>
                          </div>
                          <p className="text-[10px] font-mono text-slate-400 truncate mt-1">
                            {dl.filePath}
                          </p>
                        </div>

                        <div className="flex items-center gap-1.5 shrink-0">
                          {dl.status === "completed" && isScript && (
                            <button
                              type="button"
                              onClick={async () => {
                                try {
                                  const saved = await api.importExtensionFile(dl.filePath);
                                  await loadExtensions();
                                  onNotify("success", tx("Extension Installed", "Eklenti Kuruldu"), tx(`"${saved.name}" was added to the extensions.`, `"${saved.name}" eklentilere eklendi.`));
                                } catch (err) {
                                  onNotify("error", tx("Extension Error", "Eklenti Hatası"), String(err));
                                }
                              }}
                              className="tk-btn-accent h-8 px-2.5 rounded-lg text-xs flex items-center gap-1 cursor-pointer"
                            >
                              <Puzzle className="w-3.5 h-3.5" />
                              <span>{tx("Install as Extension", "Eklenti Olarak Kur")}</span>
                            </button>
                          )}
                          {dl.status === "completed" && (
                            <button
                              type="button"
                              onClick={() => api.revealInFolder(dl.filePath).catch(() => {})}
                              className="tk-btn-ghost h-8 px-3 rounded-lg text-xs flex items-center gap-1 cursor-pointer"
                            >
                              <FolderOpen className="w-3.5 h-3.5" />
                              <span>{tx("Show in Folder", "Klasörde Göster")}</span>
                            </button>
                          )}
                        </div>
                      </div>
                    );
                  })}
                </div>
              )}
            </section>
          </div>
        </div>
      ) : showExtensions ? (
        <div className="flex-1 overflow-y-auto p-5 space-y-5">
          <div className="max-w-4xl mx-auto space-y-5">
            <div className="flex flex-wrap items-center justify-between gap-3">
              <div>
                <h2 className="text-lg font-bold text-white flex items-center gap-2">
                  <Puzzle className="w-5 h-5" style={{ color: "var(--tk-primary)" }} />
                  <span>{tx("Browser Extension Manager", "Tarayıcı Eklenti Yöneticisi")}</span>
                </h2>
                <p className="text-xs text-slate-400 mt-0.5">
                  {tx("Manage the built-in Ciel Downloader & Ad Blocker, or install any .user.js, .js, .css or manifest.json extension.", "Yerleşik Ciel İndirici & Reklam Engelleyici’yi yönet veya istediğin .user.js, .js, .css ya da manifest.json eklentisini kur.")}
                </p>
              </div>
              <div className="flex items-center gap-2">
                <button
                  type="button"
                  onClick={handleApplyExtensionsNow}
                  className="tk-btn-primary h-9 px-4 rounded-xl text-xs flex items-center gap-1.5 cursor-pointer"
                >
                  <RefreshCw className="w-3.5 h-3.5" />
                  <span>{tx("Apply to Active Tab", "Aktif Sekmeye Uygula")}</span>
                </button>
                <button
                  type="button"
                  onClick={() => setShowExtensions(false)}
                  className="tk-btn-ghost h-9 px-3 rounded-xl text-xs cursor-pointer"
                >
                  {tx("Back to Browser", "Tarayıcıya Dön")}
                </button>
              </div>
            </div>

            <section className="tk-panel rounded-2xl p-4 space-y-3">
              <p className="text-xs font-semibold text-white">{tx("Install New Extension", "Yeni Eklenti Kur")}</p>
              <p className="text-[11px] text-slate-400 leading-relaxed">
                {tx("The WebView2 engine can't install the Chrome Web Store's closed ", "WebView2 motoru Chrome Web Store'un kapalı ")}<code className="text-slate-300">.crx</code>{tx(" packages from the store page, but you can install unpacked extension folders (", " paketlerini doğrudan mağaza sayfasından kurmaz; ancak açık eklenti klasörlerini (")}<code className="text-slate-300">manifest.json</code>), <code className="text-slate-300">.user.js</code> / <code className="text-slate-300">.js</code> / <code className="text-slate-300">.css</code>{tx(" files or GreasyFork/GitHub links right here.", " dosyalarını veya GreasyFork/GitHub linklerini buradan doğrudan kurabilirsin.")}
              </p>
              <div className="flex flex-wrap gap-2">
                <button
                  type="button"
                  onClick={handleImportFile}
                  className="tk-btn-ghost h-9 px-3.5 rounded-xl text-xs flex items-center gap-1.5 cursor-pointer"
                >
                  <FileCode2 className="w-3.5 h-3.5" />
                  <span>{tx("Install from File (.user.js / .js / .css)", "Dosyadan Yükle (.user.js / .js / .css)")}</span>
                </button>
                <button
                  type="button"
                  onClick={handleImportFolder}
                  className="tk-btn-ghost h-9 px-3.5 rounded-xl text-xs flex items-center gap-1.5 cursor-pointer"
                >
                  <FolderOpen className="w-3.5 h-3.5" />
                  <span>{tx("Install from Folder (manifest.json)", "Klasörden Yükle (manifest.json)")}</span>
                </button>
                <button
                  type="button"
                  onClick={() => setShowEditor((v) => !v)}
                  className="tk-btn-accent h-9 px-3.5 rounded-xl text-xs flex items-center gap-1.5 cursor-pointer"
                >
                  <Code2 className="w-3.5 h-3.5" />
                  <span>{tx("Write Your Own Extension", "Kendi Eklentini Yaz")}</span>
                </button>
              </div>

              <form onSubmit={handleInstallFromUrl} className="flex gap-2 pt-1">
                <div className="relative flex-1">
                  <Link2 className="w-3.5 h-3.5 text-slate-400 absolute left-3 top-1/2 -translate-y-1/2" />
                  <input
                    type="text"
                    value={extUrlInput}
                    onChange={(e) => setExtUrlInput(e.target.value)}
                    placeholder={tx("Paste an extension URL (GreasyFork / GitHub raw .user.js or .css)...", "Eklenti URL'si yapıştır (GreasyFork / GitHub raw .user.js veya .css)...")}
                    className="tk-input w-full h-9 pl-8 pr-3 rounded-xl text-xs"
                  />
                </div>
                <button
                  type="submit"
                  disabled={installingUrl || !extUrlInput.trim()}
                  className="tk-btn-primary h-9 px-4 rounded-xl text-xs flex items-center gap-1.5 cursor-pointer disabled:opacity-50"
                >
                  {installingUrl ? (
                    <Loader2 className="w-3.5 h-3.5 animate-spin" />
                  ) : (
                    <Plus className="w-3.5 h-3.5" />
                  )}
                  <span>{tx("Install from URL", "URL'den Kur")}</span>
                </button>
              </form>

              {showEditor && (
                <form
                  onSubmit={handleSaveCustomScript}
                  className="pt-3 border-t border-white/[0.08] space-y-2.5"
                >
                  <div className="grid grid-cols-1 sm:grid-cols-3 gap-2">
                    <input
                      type="text"
                      value={edName}
                      onChange={(e) => setEdName(e.target.value)}
                      placeholder={tx("Extension Name", "Eklenti Adı")}
                      className="tk-input h-9 px-3 rounded-lg text-xs"
                    />
                    <input
                      type="text"
                      value={edDesc}
                      onChange={(e) => setEdDesc(e.target.value)}
                      placeholder={tx("Short description", "Kısa açıklama")}
                      className="tk-input h-9 px-3 rounded-lg text-xs"
                    />
                    <input
                      type="text"
                      value={edMatch}
                      onChange={(e) => setEdMatch(e.target.value)}
                      placeholder={tx("Site filter (* or *youtube.com*)", "Site filtresi (* veya *youtube.com*)")}
                      className="tk-input h-9 px-3 rounded-lg text-xs font-mono"
                    />
                  </div>
                  <div className="grid grid-cols-1 md:grid-cols-2 gap-2">
                    <textarea
                      value={edJs}
                      onChange={(e) => setEdJs(e.target.value)}
                      rows={5}
                      placeholder={tx("// JavaScript code (optional)...", "// JavaScript kodu (opsiyonel)...")}
                      className="tk-input p-2.5 rounded-lg text-xs font-mono"
                    />
                    <textarea
                      value={edCss}
                      onChange={(e) => setEdCss(e.target.value)}
                      rows={5}
                      placeholder={tx("/* Custom CSS code (optional)... */", "/* Özel CSS kodu (opsiyonel)... */")}
                      className="tk-input p-2.5 rounded-lg text-xs font-mono"
                    />
                  </div>
                  <div className="flex justify-end gap-2">
                    <button
                      type="button"
                      onClick={() => setShowEditor(false)}
                      className="tk-btn-ghost h-8 px-3 rounded-lg text-xs cursor-pointer"
                    >
                      {tx("Cancel", "İptal")}
                    </button>
                    <button
                      type="submit"
                      className="tk-btn-primary h-8 px-4 rounded-lg text-xs cursor-pointer"
                    >
                      {tx("Save Extension", "Eklentiyi Kaydet")}
                    </button>
                  </div>
                </form>
              )}
            </section>

            <section className="space-y-2">
              <p className="text-[11px] font-semibold uppercase tracking-wider text-slate-500">
                {tx("Installed Extensions (", "Yüklü Eklentiler (")}{extensions.length})
              </p>
              <div className="space-y-2">
                {extensions.map((ext) => (
                  <div
                    key={ext.id}
                    className="tk-panel rounded-xl p-3.5 flex items-center justify-between gap-4"
                  >
                    <div className="min-w-0 flex-1">
                      <div className="flex items-center gap-2 flex-wrap">
                        <span className="text-sm font-semibold text-white">{ext.name}</span>
                        <span className="text-[10px] font-mono px-1.5 py-0.5 rounded bg-white/[0.06] text-slate-300">
                          v{ext.version}
                        </span>
                        {ext.isBuiltin && (
                          <span
                            className="text-[10px] font-semibold px-1.5 py-0.5 rounded"
                            style={{
                              backgroundColor: "color-mix(in srgb, var(--tk-primary) 18%, transparent)",
                              color: "var(--tk-primary)",
                            }}
                          >
                            {tx("Built-in", "Yerleşik")}
                          </span>
                        )}
                      </div>
                      <p className="text-xs text-slate-400 mt-1">{ext.description}</p>
                      <p className="text-[10px] text-slate-500 mt-1 font-mono">
                        {tx("Author: ", "Yazar: ")}{ext.author}{tx(" · Scope: ", " · Kapsam: ")}{ext.matchPattern}
                      </p>
                    </div>

                    <div className="flex items-center gap-2 shrink-0">
                      <button
                        type="button"
                        onClick={() => handleToggleExt(ext)}
                        className={`h-8 px-3 rounded-lg text-xs font-semibold cursor-pointer border transition-colors ${
                          ext.enabled
                            ? "bg-emerald-500/20 border-emerald-400/40 text-emerald-300"
                            : "bg-white/[0.04] border-white/10 text-slate-400"
                        }`}
                      >
                        {ext.enabled ? tx("On", "Aktif") : tx("Off", "Kapalı")}
                      </button>
                      {!ext.isBuiltin && (
                        <button
                          type="button"
                          onClick={() => handleDeleteExt(ext)}
                          title={tx("Delete Extension", "Eklentiyi Sil")}
                          className="p-2 rounded-lg text-slate-400 hover:text-rose-300 hover:bg-rose-500/15 cursor-pointer"
                        >
                          <Trash2 className="w-4 h-4" />
                        </button>
                      )}
                    </div>
                  </div>
                ))}
              </div>
            </section>
          </div>
        </div>
      ) : (
        <div
          ref={viewportRef}
          className="flex-1 relative w-full h-full overflow-y-auto"
        >
          {isNewTabPage && (
            <div className="min-h-full w-full flex flex-col items-center px-5 py-10 md:py-14">
              <div className="w-full max-w-3xl space-y-8">
                {/* Brand / Incognito Header */}
                <div className="text-center space-y-2">
                  {activeTab?.incognito ? (
                    <>
                      <div className="w-12 h-12 rounded-2xl bg-purple-500/20 border border-purple-400/40 flex items-center justify-center mx-auto">
                        <EyeOff className="w-6 h-6 text-purple-300" />
                      </div>
                      <h1 className="text-2xl font-bold text-purple-100">{tx("Private Tab", "Gizli Sekme")}</h1>
                      <p className="text-xs text-purple-300/80">
                        {tx("Your searches, history and cookies leave no trace when this tab is closed.", "Aramaların, ziyaret geçmişin ve çerezlerin bu sekme kapatıldığında iz bırakmaz.")}
                      </p>
                    </>
                  ) : (
                    <>
                      <h1 className="text-3xl font-extrabold tracking-tight text-white">
                        TKPlay <span style={{ color: "var(--tk-primary)" }}>Ciel</span>
                      </h1>
                      <p className="text-xs text-slate-400">
                        {tx("Browse without ads, search the web, or download music and video with one click.", "Reklamsız gezin, doğrudan web'de ara veya tek tıkla müzik ve video indir.")}
                      </p>
                    </>
                  )}
                </div>

                {/* Centered Normal Browser Search Bar + Search Engine Switcher */}
                <div className="space-y-3">
                  <div className="flex items-center justify-center gap-1.5 flex-wrap">
                    {SEARCH_ENGINES.map((eng) => {
                      const selected = searchEngine === eng.id;
                      return (
                        <button
                          key={eng.id}
                          type="button"
                          onClick={() => updateSearchEngine(eng.id)}
                          className={`h-7 px-3 rounded-full text-xs font-semibold cursor-pointer border transition-colors ${
                            selected
                              ? "tk-chip-active text-white"
                              : "bg-white/[0.04] border-white/[0.08] text-slate-400 hover:text-white"
                          }`}
                        >
                          {eng.label}
                        </button>
                      );
                    })}
                  </div>

                  <form
                    onSubmit={(e) => {
                      e.preventDefault();
                      handleNavigateCurrent(startSearchInput);
                    }}
                    className="relative flex items-center"
                  >
                    <Search className="w-4 h-4 text-slate-400 absolute left-4 pointer-events-none" />
                    <input
                      type="text"
                      value={startSearchInput}
                      onChange={(e) => setStartSearchInput(e.target.value)}
                      placeholder={activeEngineMeta.placeholder}
                      autoFocus
                      className={`tk-input w-full h-12 pl-11 pr-28 rounded-2xl text-sm shadow-xl ${
                        activeTab?.incognito ? "border-purple-400/45" : ""
                      }`}
                    />
                    <button
                      type="submit"
                      className="tk-btn-primary h-9 px-5 rounded-xl text-xs font-semibold absolute right-1.5 cursor-pointer"
                    >
                      {tx("Search / Go", "Ara / Git")}
                    </button>
                  </form>
                </div>

                {/* User Bookmarks inside Browser Start Page */}
                <section className="space-y-2.5">
                  <div className="flex items-center justify-between">
                    <p className="text-[11px] font-semibold uppercase tracking-wider text-slate-400">
                      {tx("Your Bookmarks", "Yer İmlerin")}
                    </p>
                    <button
                      type="button"
                      onClick={() => setShowAddBm((v) => !v)}
                      className="text-xs font-medium text-slate-300 hover:text-white flex items-center gap-1 cursor-pointer"
                    >
                      <BookmarkPlus className="w-3.5 h-3.5" />
                      <span>{tx("Add Bookmark", "Yer İmi Ekle")}</span>
                    </button>
                  </div>

                  {showAddBm && (
                    <form
                      onSubmit={handleAddCustomBookmark}
                      className="tk-panel rounded-xl p-3 flex flex-wrap gap-2 items-center"
                    >
                      <input
                        type="text"
                        value={newBmName}
                        onChange={(e) => setNewBmName(e.target.value)}
                        placeholder={tx("Site name (e.g. Google)", "Site adı (örn: Google)")}
                        className="tk-input h-8 px-3 rounded-lg text-xs flex-1 min-w-32"
                      />
                      <input
                        type="text"
                        value={newBmUrl}
                        onChange={(e) => setNewBmUrl(e.target.value)}
                        placeholder="https://..."
                        className="tk-input h-8 px-3 rounded-lg text-xs flex-1 min-w-44"
                      />
                      <button
                        type="submit"
                        className="tk-btn-primary h-8 px-3.5 rounded-lg text-xs cursor-pointer"
                      >
                        {tx("Save", "Kaydet")}
                      </button>
                    </form>
                  )}

                  {bookmarks.length > 0 && (
                    <div className="grid grid-cols-2 sm:grid-cols-4 gap-2">
                      {bookmarks.map((bm, i) => (
                        <div
                          key={bm.url + i}
                          onClick={() => handleNavigateCurrent(bm.url)}
                          className="tk-card rounded-xl p-2.5 flex items-center justify-between gap-2 cursor-pointer group"
                        >
                          <div className="min-w-0 flex items-center gap-2">
                            <Star className="w-3.5 h-3.5 text-amber-400 fill-current shrink-0" />
                            <span className="text-xs font-semibold text-white truncate">
                              {bm.name}
                            </span>
                          </div>
                          <button
                            type="button"
                            onClick={(e) => {
                              e.stopPropagation();
                              saveBookmarks(bookmarks.filter((_, idx) => idx !== i));
                            }}
                            className="p-1 rounded opacity-0 group-hover:opacity-100 hover:bg-rose-500/20 text-slate-400 hover:text-rose-300 cursor-pointer"
                          >
                            <Trash2 className="w-3 h-3" />
                          </button>
                        </div>
                      ))}
                    </div>
                  )}
                </section>

                {/* Integrated quick sites grid right inside the browser */}
                <section className="space-y-2.5">
                  <p className="text-[11px] font-semibold uppercase tracking-wider text-slate-400">
                    {tx("Quick Sites", "Hızlı Siteler")}
                  </p>
                  <div className="grid grid-cols-2 sm:grid-cols-3 md:grid-cols-4 gap-2.5">
                    {QUICK_SITES.map((site) => (
                      <button
                        key={site.id}
                        type="button"
                        onClick={() => handleNavigateCurrent(site.url)}
                        className="tk-card rounded-xl p-3 text-left flex items-center gap-2.5 cursor-pointer group hover:border-white/20 transition-all"
                      >
                        <span
                          className="w-2.5 h-2.5 rounded-full shrink-0"
                          style={{ backgroundColor: site.dot }}
                        />
                        <div className="min-w-0">
                          <p className="text-xs font-semibold text-white truncate">{site.name}</p>
                          <p className="text-[10px] text-slate-400 truncate">{site.subtitle}</p>
                        </div>
                      </button>
                    ))}
                  </div>
                </section>
              </div>
            </div>
          )}
        </div>
      )}
    </div>
  );
};
