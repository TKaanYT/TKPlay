import React, { useEffect, useMemo, useState } from "react";
import { open } from "@tauri-apps/plugin-dialog";
import {
  Check,
  CheckCircle2,
  Cpu,
  Download,
  FolderOpen,
  Image as ImageIcon,
  Loader2,
  Mic,
  Moon,
  Palette,
  RefreshCw,
  Save,
  Search,
  ShieldAlert,
  Sliders,
  Smartphone,
  Sparkles,
} from "lucide-react";
import { api } from "../api";
import { MicrophoneSettingsPanel } from "./MicrophoneSettingsPanel";
import { RemoteControlPanel } from "./RemoteControlPanel";
import { ALL_THEMES, type ThemeCategory } from "../themes";
import type { AppSettings, EngineStatus, EngineUpdateProgress } from "../types";

interface SettingsViewProps {
  settings: AppSettings;
  initialSection?: "themes" | "appearance" | "downloads" | "microphone" | "engine" | "remote";
  engineStatus: EngineStatus | null;
  engineUpdate: EngineUpdateProgress | null;
  onSaveSettings: (next: AppSettings) => Promise<void>;
  onPreviewSettings: (next: AppSettings) => void;
  onRefreshEngine: () => Promise<void>;
  onNotify: (kind: "info" | "success" | "error", title: string, message: string) => void;
}

const CATEGORIES: ("Tümü" | "AMOLED" | ThemeCategory)[] = [
  "Tümü",
  "AMOLED",
  "Tensura",
  "Neon",
  "Doğa",
  "Minimal",
  "Sıcak",
];

export const SettingsView: React.FC<SettingsViewProps> = ({
  settings,
  initialSection = "themes",
  engineStatus,
  engineUpdate,
  onSaveSettings,
  onPreviewSettings,
  onRefreshEngine,
  onNotify,
}) => {
  const [section, setSection] = useState<
    "themes" | "appearance" | "downloads" | "microphone" | "engine" | "remote"
  >(initialSection);
  const [draft, setDraft] = useState<AppSettings>(settings);
  const [updatingEngine, setUpdatingEngine] = useState(false);
  const [saving, setSaving] = useState(false);
  const [themeFilter, setThemeFilter] = useState<"Tümü" | "AMOLED" | ThemeCategory>("Tümü");
  const [themeSearch, setThemeSearch] = useState("");

  useEffect(() => {
    setSection(initialSection);
  }, [initialSection]);

  useEffect(() => {
    setDraft(settings);
  }, [settings]);

  // Her değişiklik anında uygulanır ve otomatik kaydedilir (App tarafında gecikmeli);
  // "Kaydet"e basmayı unutmak ayarların kaybolmasına yol açmaz.
  const updateDraft = (patch: Partial<AppSettings>, _livePreview = true) => {
    const next = { ...draft, ...patch };
    setDraft(next);
    onPreviewSettings(next);
  };

  const filteredThemes = useMemo(() => {
    const q = themeSearch.trim().toLowerCase();
    return ALL_THEMES.filter((t) => {
      if (themeFilter === "AMOLED" && !t.isAmoled) return false;
      if (themeFilter !== "Tümü" && themeFilter !== "AMOLED" && t.category !== themeFilter) {
        return false;
      }
      if (q && !t.name.toLowerCase().includes(q) && !t.category.toLowerCase().includes(q)) {
        return false;
      }
      return true;
    });
  }, [themeFilter, themeSearch]);

  const handleChooseFolder = async () => {
    try {
      const selected = await open({
        directory: true,
        multiple: false,
        defaultPath: draft.downloadDir,
        title: "TKPlay İndirme Klasörünü Seçin",
      });
      if (typeof selected === "string" && selected.trim()) {
        updateDraft({ downloadDir: selected });
      }
    } catch (err) {
      onNotify("error", "Klasör Seçilemedi", String(err));
    }
  };

  const handleChooseBgImage = async () => {
    try {
      const selected = await open({
        multiple: false,
        title: "Arka Plan Görseli Seçin",
        filters: [
          {
            name: "Görseller",
            extensions: ["png", "jpg", "jpeg", "webp", "gif", "bmp"],
          },
        ],
      });
      if (typeof selected === "string" && selected.trim()) {
        const next: AppSettings = { ...draft, bgMode: "image", bgImagePath: selected };
        setDraft(next);
        onPreviewSettings(next);
        await onSaveSettings(next);
        onNotify("success", "Arka Plan Güncellendi", "Özel görsel arka planı uygulandı.");
      }
    } catch (err) {
      onNotify("error", "Görsel Seçilemedi", String(err));
    }
  };

  const handleUpdateYtDlp = async () => {
    setUpdatingEngine(true);
    try {
      const ver = await api.updateYtDlpEngine();
      await onRefreshEngine();
      onNotify("success", "Motor Güncellendi", `yt-dlp v${ver} sürümüne yükseltildi.`);
    } catch (err) {
      onNotify("error", "Güncelleme Hatası", String(err));
    } finally {
      setUpdatingEngine(false);
    }
  };

  const handleUpgradeFromInstaller = async () => {
    try {
      const picked = await open({
        multiple: false,
        title: "Yeni TKPlay Güncelleme Dosyasını Seçin (.exe)",
        filters: [{ name: "TKPlay Kurulum Dosyası", extensions: ["exe"] }],
      });
      if (typeof picked === "string" && picked.trim()) {
        onNotify(
          "info",
          "Güncelleme Başlatılıyor",
          "Müziklerin ve listelerin korunarak yeni sürüm kurulacak..."
        );
        await api.launchInstallerUpgrade(picked);
      }
    } catch (err) {
      onNotify("error", "Güncelleme Hatası", String(err));
    }
  };

  const handleBackupDatabase = async () => {
    try {
      const dir = await open({
        directory: true,
        multiple: false,
        title: "Veritabanı Yedeğinin Kaydedileceği Klasörü Seçin",
      });
      if (typeof dir === "string" && dir.trim()) {
        const dest = await api.backupDatabase(dir);
        onNotify("success", "Yedek Alındı", `Veritabanı yedeği kaydedildi: ${dest}`);
      }
    } catch (err) {
      onNotify("error", "Yedekleme Hatası", String(err));
    }
  };

  const handleSave = async () => {
    setSaving(true);
    try {
      await onSaveSettings(draft);
      onNotify("success", "Kaydedildi", "Tüm ayarlar uygulandı.");
    } finally {
      setSaving(false);
    }
  };

  return (
    <div className="space-y-5 pb-8">
      {/* 4 Clean Categorized Settings Tabs */}
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div className="inline-flex flex-wrap p-1 rounded-xl bg-white/[0.03] border border-white/[0.08] gap-1">
          {(
            [
              { id: "themes", label: `Temalar (${ALL_THEMES.length})`, icon: <Palette className="w-3.5 h-3.5" /> },
              { id: "appearance", label: "Arka Plan & Görünüm", icon: <ImageIcon className="w-3.5 h-3.5" /> },
              { id: "downloads", label: "İndirme & Kuyruk", icon: <Download className="w-3.5 h-3.5" /> },
              { id: "microphone", label: "Mikrofon & Ses", icon: <Mic className="w-3.5 h-3.5" /> },
              { id: "engine", label: "Ciel Motoru", icon: <Cpu className="w-3.5 h-3.5" /> },
              { id: "remote", label: "Mobil Kumanda", icon: <Smartphone className="w-3.5 h-3.5" /> },
            ] as const
          ).map((tab) => (
            <button
              key={tab.id}
              type="button"
              onClick={() => setSection(tab.id)}
              className={`px-3.5 py-2 rounded-lg text-xs font-semibold flex items-center gap-1.5 cursor-pointer transition-colors ${
                section === tab.id ? "tk-chip-active" : "text-slate-400 hover:text-white"
              }`}
            >
              {tab.icon}
              <span>{tab.label}</span>
            </button>
          ))}
        </div>

        <button
          type="button"
          disabled={saving}
          onClick={handleSave}
          className="tk-btn-primary h-9 px-4 rounded-xl text-xs flex items-center gap-1.5 cursor-pointer"
        >
          <Save className="w-3.5 h-3.5" />
          <span>{saving ? "Kaydediliyor..." : "Kaydet"}</span>
        </button>
      </div>

      {/* TAB 1: 56 Themes + AMOLED */}
      {section === "themes" && (
        <section className="tk-panel rounded-2xl p-5 space-y-4">
          <div className="flex flex-wrap items-center justify-between gap-3">
            <div className="flex flex-wrap gap-1.5">
              {CATEGORIES.map((cat) => (
                <button
                  key={cat}
                  type="button"
                  onClick={() => setThemeFilter(cat)}
                  className={`px-3 py-1.5 rounded-lg text-xs font-medium cursor-pointer ${
                    themeFilter === cat ? "tk-chip-active" : "tk-chip"
                  }`}
                >
                  {cat}
                </button>
              ))}
            </div>

            <div className="flex items-center gap-2">
              <div className="relative w-44">
                <Search className="w-3.5 h-3.5 text-slate-500 absolute left-3 top-1/2 -translate-y-1/2" />
                <input
                  type="text"
                  value={themeSearch}
                  onChange={(e) => setThemeSearch(e.target.value)}
                  placeholder="Tema ara..."
                  className="tk-input w-full h-8 pl-8 pr-3 rounded-lg text-xs"
                />
              </div>

              <label className="h-8 px-3 rounded-lg bg-black/60 border border-white/10 text-xs font-medium text-slate-200 flex items-center gap-2 cursor-pointer">
                <Moon className="w-3.5 h-3.5" style={{ color: "var(--tk-secondary)" }} />
                <span>AMOLED</span>
                <input
                  type="checkbox"
                  checked={draft.amoledMode}
                  onChange={(e) => {
                    const next = { ...draft, amoledMode: e.target.checked };
                    setDraft(next);
                    onPreviewSettings(next);
                    onSaveSettings(next).catch(() => {});
                  }}
                  className="accent-white w-3.5 h-3.5"
                />
              </label>
            </div>
          </div>

          <div className="grid grid-cols-2 sm:grid-cols-3 md:grid-cols-4 lg:grid-cols-5 gap-3 max-h-[60vh] overflow-y-auto pr-1">
            {filteredThemes.map((t) => {
              const active = draft.themeId === t.id;
              return (
                <button
                  key={t.id}
                  type="button"
                  onClick={() => {
                    const next = {
                      ...draft,
                      themeId: t.id,
                      amoledMode: t.isAmoled,
                    };
                    setDraft(next);
                    onPreviewSettings(next);
                    onSaveSettings(next).catch(() => {});
                  }}
                  className={`p-3 rounded-xl text-left transition-all cursor-pointer border relative ${
                    active
                      ? "border-white/75 ring-1 ring-white/30"
                      : "border-white/10 hover:border-white/25"
                  }`}
                  style={{ background: t.bg }}
                >
                  <div
                    className="h-8 rounded-lg mb-2.5 p-1.5 flex items-center justify-between border border-white/10"
                    style={{ background: t.bgSecondary }}
                  >
                    <div className="flex items-center gap-1">
                      <span className="w-3 h-3 rounded-full" style={{ backgroundColor: t.primary }} />
                      <span
                        className="w-2.5 h-2.5 rounded-full"
                        style={{ backgroundColor: t.secondary }}
                      />
                    </div>
                    {active && (
                      <span
                        className="w-4 h-4 rounded-full flex items-center justify-center text-slate-950"
                        style={{ backgroundColor: t.primary }}
                      >
                        <Check className="w-2.5 h-2.5 stroke-[3]" />
                      </span>
                    )}
                  </div>

                  <div className="flex items-center justify-between gap-1">
                    <p className="text-xs font-semibold text-white truncate">{t.name}</p>
                    {t.isAmoled && (
                      <span className="text-[9px] font-bold px-1.5 py-0.5 rounded bg-white/10 text-slate-200 shrink-0">
                        AMOLED
                      </span>
                    )}
                  </div>
                  <p className="text-[10px] text-slate-400 mt-0.5">{t.category}</p>
                </button>
              );
            })}
          </div>
        </section>
      )}

      {/* TAB 2: Background & Detailed UI Appearance */}
      {section === "appearance" && (
        <div className="space-y-4 max-w-4xl">
          <section className="tk-panel rounded-2xl p-5 space-y-4">
            <div>
              <h3 className="text-sm font-semibold text-white flex items-center gap-2">
                <Sparkles className="w-4 h-4" style={{ color: "var(--tk-primary)" }} />
                <span>Arka Plan Seçimi</span>
              </h3>
              <p className="text-xs text-slate-400 mt-0.5">
                Varsayılan Tensura arka planını kullanabilir, saf AMOLED siyahına geçebilir veya kendi duvar kağıdını seçebilirsin.
              </p>
            </div>

            <div className="grid grid-cols-2 sm:grid-cols-5 gap-2">
              {(
                [
                  { id: "tensura", label: "Tensura Çizimi" },
                  { id: "theme", label: "Tema Parıltısı" },
                  { id: "amoled", label: "Saf AMOLED" },
                  { id: "solid", label: "Düz Renk" },
                  { id: "image", label: "Özel Görsel" },
                ] as const
              ).map((b) => (
                <button
                  key={b.id}
                  type="button"
                  onClick={() => updateDraft({ bgMode: b.id, amoledMode: b.id === "amoled" }, true)}
                  className={`py-2.5 px-3 rounded-xl text-xs font-semibold cursor-pointer ${
                    draft.bgMode === b.id ? "tk-chip-active" : "tk-chip"
                  }`}
                >
                  {b.label}
                </button>
              ))}
            </div>

            {draft.bgMode === "solid" && (
              <div className="flex items-center gap-3 p-3.5 rounded-xl bg-black/30 border border-white/10">
                <label className="text-xs font-medium text-slate-300">Arka Plan Rengi:</label>
                <input
                  type="color"
                  value={draft.bgColor}
                  onChange={(e) => updateDraft({ bgColor: e.target.value }, true)}
                  className="w-10 h-8 rounded cursor-pointer bg-transparent border-0"
                />
                <span className="text-xs font-mono text-slate-300">{draft.bgColor}</span>
              </div>
            )}

            {draft.bgMode === "image" && (
              <div className="flex flex-wrap items-center gap-2 p-3.5 rounded-xl bg-black/30 border border-white/10">
                <input
                  type="text"
                  readOnly
                  value={draft.bgImagePath}
                  placeholder="Bilgisayardan duvar kağıdı seç..."
                  className="tk-input flex-1 min-w-52 h-9 px-3 rounded-lg text-xs font-mono"
                />
                <button
                  type="button"
                  onClick={handleChooseBgImage}
                  className="tk-btn-primary h-9 px-4 rounded-lg text-xs cursor-pointer"
                >
                  Görsel Seç
                </button>
              </div>
            )}

            {(draft.bgMode === "tensura" || draft.bgMode === "image") && (
              <div className="grid grid-cols-1 sm:grid-cols-2 gap-4 pt-1">
                <div className="space-y-1.5">
                  <label className="text-xs text-slate-300 flex justify-between">
                    <span>Arka Plan Bulanıklığı</span>
                    <span className="font-mono text-white">{draft.bgBlur}px</span>
                  </label>
                  <input
                    type="range"
                    min={0}
                    max={24}
                    value={draft.bgBlur}
                    onChange={(e) => updateDraft({ bgBlur: Number(e.target.value) }, true)}
                    className="w-full tempest-range"
                  />
                </div>
                <div className="space-y-1.5">
                  <label className="text-xs text-slate-300 flex justify-between">
                    <span>Arka Plan Karartma</span>
                    <span className="font-mono text-white">%{draft.bgDim}</span>
                  </label>
                  <input
                    type="range"
                    min={15}
                    max={92}
                    value={draft.bgDim}
                    onChange={(e) => updateDraft({ bgDim: Number(e.target.value) }, true)}
                    className="w-full tempest-range"
                  />
                </div>
              </div>
            )}
          </section>

          {/* Detailed UI Controls */}
          <section className="tk-panel rounded-2xl p-5 space-y-4">
            <h3 className="text-sm font-semibold text-white flex items-center gap-2">
              <Sliders className="w-4 h-4" style={{ color: "var(--tk-secondary)" }} />
              <span>Detaylı Arayüz Özelleştirme</span>
            </h3>

            <div className="grid grid-cols-1 sm:grid-cols-3 gap-4">
              <div className="space-y-1.5">
                <label className="text-xs text-slate-300 flex justify-between">
                  <span>Panel / Kart Opaklığı</span>
                  <span className="font-mono text-white">%{draft.cardOpacity}</span>
                </label>
                <input
                  type="range"
                  min={45}
                  max={96}
                  value={draft.cardOpacity}
                  onChange={(e) => updateDraft({ cardOpacity: Number(e.target.value) }, true)}
                  className="w-full tempest-range"
                />
              </div>

              <div className="space-y-1.5">
                <label className="text-xs text-slate-400">Köşe Stili</label>
                <div className="grid grid-cols-3 gap-1">
                  {(
                    [
                      { id: "sharp", label: "Keskin" },
                      { id: "balanced", label: "Dengeli" },
                      { id: "soft", label: "Yumuşak" },
                    ] as const
                  ).map((r) => (
                    <button
                      key={r.id}
                      type="button"
                      onClick={() => updateDraft({ uiRadius: r.id }, true)}
                      className={`py-1.5 rounded-lg text-[11px] font-medium cursor-pointer ${
                        draft.uiRadius === r.id ? "tk-chip-active" : "tk-chip"
                      }`}
                    >
                      {r.label}
                    </button>
                  ))}
                </div>
              </div>

              <div className="space-y-1.5">
                <label className="text-xs text-slate-400">Arayüz Yoğunluğu</label>
                <div className="grid grid-cols-3 gap-1">
                  {(
                    [
                      { id: "compact", label: "Kompakt" },
                      { id: "normal", label: "Normal" },
                      { id: "spacious", label: "Ferah" },
                    ] as const
                  ).map((d) => (
                    <button
                      key={d.id}
                      type="button"
                      onClick={() => updateDraft({ uiDensity: d.id }, true)}
                      className={`py-1.5 rounded-lg text-[11px] font-medium cursor-pointer ${
                        draft.uiDensity === d.id ? "tk-chip-active" : "tk-chip"
                      }`}
                    >
                      {d.label}
                    </button>
                  ))}
                </div>
              </div>
            </div>

            <div className="grid grid-cols-1 sm:grid-cols-2 gap-2.5 pt-1">
              <label className="flex items-center justify-between p-3 rounded-xl bg-black/25 border border-white/[0.07] cursor-pointer">
                <div>
                  <p className="text-xs font-medium text-white">Ortam Işık Efektleri</p>
                  <p className="text-[11px] text-slate-400">Hafif tema parıltısı ve büyü çemberi</p>
                </div>
                <input
                  type="checkbox"
                  checked={draft.ambientEffects}
                  onChange={(e) => updateDraft({ ambientEffects: e.target.checked }, true)}
                  className="w-4 h-4 accent-white"
                />
              </label>

              <label className="flex items-center justify-between p-3 rounded-xl bg-black/25 border border-white/[0.07] cursor-pointer">
                <div>
                  <p className="text-xs font-medium text-white">Ciel Bildirimleri</p>
                  <p className="text-[11px] text-slate-400">« Ciel » önekli durum bildirimleri</p>
                </div>
                <input
                  type="checkbox"
                  checked={draft.cielNotifications}
                  onChange={(e) => updateDraft({ cielNotifications: e.target.checked })}
                  className="w-4 h-4 accent-white"
                />
              </label>

              <label className="flex items-center justify-between p-3 rounded-xl bg-black/25 border border-white/[0.07] cursor-pointer sm:col-span-2">
                <div>
                  <p className="text-xs font-medium text-white">
                    Oynatıcıda Şarkı Kapak Resmi (Thumbnail)
                  </p>
                  <p className="text-[11px] text-slate-400">
                    Çalan müziğin kendi kapak fotoğrafını (online ve yerel MP3/M4A/FLAC) oynatıcıda ve mini oynatıcıda gösterir
                  </p>
                </div>
                <input
                  type="checkbox"
                  checked={draft.showPlayerThumbnail}
                  onChange={(e) => {
                    const next = { ...draft, showPlayerThumbnail: e.target.checked };
                    setDraft(next);
                    onPreviewSettings(next);
                    onSaveSettings(next).catch(() => {});
                  }}
                  className="w-4 h-4 accent-white"
                />
              </label>
              <label className="flex items-center justify-between p-3 rounded-xl bg-black/25 border border-white/[0.07] cursor-pointer sm:col-span-2">
                <div>
                  <p className="text-xs font-medium text-white">Kapatınca Sistem Tepsisine İndir</p>
                  <p className="text-[11px] text-slate-400">X'e basınca TKPlay kapanmaz; görev çubuğundan kaybolur, sağ alttaki küçük simgede çalmaya devam eder. Gizliyken bellek kullanımı düşürülür. Tamamen kapatmak için tepsi simgesine sağ tıklayıp Çıkış'ı seç.</p>
                </div>
                <input
                  type="checkbox"
                  checked={draft.closeToTray}
                  onChange={(e) => {
                    const next = { ...draft, closeToTray: e.target.checked };
                    setDraft(next);
                    onPreviewSettings(next);
                    onSaveSettings(next).catch(() => {});
                  }}
                  className="w-4 h-4 accent-white"
                />
              </label>
              <label className="flex items-center justify-between p-3 rounded-xl bg-black/25 border border-white/[0.07] cursor-pointer sm:col-span-2">
                <div>
                  <p className="text-xs font-medium text-white">Küçültünce Sistem Tepsisine İndir</p>
                  <p className="text-[11px] text-slate-400">Simge durumuna küçültünce görev çubuğunda durmak yerine sistem tepsisine iner.</p>
                </div>
                <input
                  type="checkbox"
                  checked={draft.minimizeToTray}
                  onChange={(e) => {
                    const next = { ...draft, minimizeToTray: e.target.checked };
                    setDraft(next);
                    onPreviewSettings(next);
                    onSaveSettings(next).catch(() => {});
                  }}
                  className="w-4 h-4 accent-white"
                />
              </label>
            </div>
          </section>
        </div>
      )}

      {/* TAB 3: Download & Queue Settings */}
      {section === "downloads" && (
        <section className="tk-panel rounded-2xl p-5 space-y-5 max-w-4xl">
          <div className="space-y-1.5">
            <label className="text-xs text-slate-400">Varsayılan Kayıt Klasörü</label>
            <div className="flex gap-2">
              <input
                type="text"
                value={draft.downloadDir}
                onChange={(e) => updateDraft({ downloadDir: e.target.value })}
                className="tk-input flex-1 h-10 px-3 rounded-xl text-xs font-mono"
              />
              <button
                type="button"
                onClick={handleChooseFolder}
                className="tk-btn-ghost h-10 px-4 rounded-xl text-xs font-medium flex items-center gap-1.5 cursor-pointer"
              >
                <FolderOpen className="w-3.5 h-3.5" />
                <span>Seç</span>
              </button>
            </div>
          </div>

          <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-4 gap-3">
            <div className="space-y-1.5">
              <label className="text-xs text-slate-400">Varsayılan Video Kalitesi</label>
              <select
                value={draft.defaultVideoHeight}
                onChange={(e) => updateDraft({ defaultVideoHeight: Number(e.target.value) })}
                className="tk-input w-full h-10 px-3 rounded-xl text-xs"
              >
                <option value={2160}>2160p (4K)</option>
                <option value={1440}>1440p (2K)</option>
                <option value={1080}>1080p (Full HD)</option>
                <option value={720}>720p (HD)</option>
                <option value={480}>480p (SD)</option>
              </select>
            </div>

            <div className="space-y-1.5">
              <label className="text-xs text-slate-400">İndirme Hız Limiti</label>
              <select
                value={draft.speedLimit}
                onChange={(e) => updateDraft({ speedLimit: e.target.value })}
                className="tk-input w-full h-10 px-3 rounded-xl text-xs"
              >
                <option value="">Sınırsız</option>
                <option value="1M">1 MB/sn</option>
                <option value="2M">2 MB/sn</option>
                <option value="5M">5 MB/sn</option>
                <option value="10M">10 MB/sn</option>
                <option value="25M">25 MB/sn</option>
              </select>
            </div>

            <div className="space-y-1.5">
              <label className="text-xs text-slate-400">YouTube Giriş Çerezleri</label>
              <select
                value={draft.cookiesBrowser}
                onChange={(e) => updateDraft({ cookiesBrowser: e.target.value })}
                className="tk-input w-full h-10 px-3 rounded-xl text-xs"
              >
                <option value="">Kapalı (Genel Listeler)</option>
                <option value="edge">Microsoft Edge</option>
                <option value="chrome">Google Chrome</option>
                <option value="brave">Brave</option>
                <option value="firefox">Mozilla Firefox</option>
                <option value="opera">Opera</option>
              </select>
            </div>

            <div className="space-y-1.5">
              <label className="text-xs text-slate-400 flex justify-between">
                <span>Eşzamanlı İndirme</span>
                <span className="text-white font-semibold">
                  {draft.maxConcurrentDownloads === 1 ? "1 (Sıralı)" : `${draft.maxConcurrentDownloads}x`}
                </span>
              </label>
              <input
                type="range"
                min={1}
                max={6}
                value={draft.maxConcurrentDownloads}
                onChange={(e) => updateDraft({ maxConcurrentDownloads: Number(e.target.value) })}
                className="w-full tempest-range mt-2"
              />
            </div>
          </div>

          <div className="grid grid-cols-1 sm:grid-cols-2 gap-2.5 pt-1">
            <label className="flex items-center justify-between p-3 rounded-xl bg-black/25 border border-white/[0.07] cursor-pointer">
              <div>
                <p className="text-xs font-medium text-white">Akıllı Pano Algılayıcı</p>
                <p className="text-[11px] text-slate-400">Kopyalanan linkleri üstte gösterir</p>
              </div>
              <input
                type="checkbox"
                checked={draft.clipboardWatcher}
                onChange={(e) => updateDraft({ clipboardWatcher: e.target.checked })}
                className="w-4 h-4 accent-white"
              />
            </label>

            <label className="flex items-center justify-between p-3 rounded-xl bg-black/25 border border-white/[0.07] cursor-pointer">
              <div>
                <p className="text-xs font-medium text-white">Kapak Resmi & ID3 Etiketleri</p>
                <p className="text-[11px] text-slate-400">Müziklere otomatik albüm kapağı gömer</p>
              </div>
              <input
                type="checkbox"
                checked={draft.embedThumbnail}
                onChange={(e) =>
                  updateDraft({
                    embedThumbnail: e.target.checked,
                    embedMetadata: e.target.checked,
                  })
                }
                className="w-4 h-4 accent-white"
              />
            </label>
          </div>
        </section>
      )}

      {section === "microphone" && (
        <div className="max-w-4xl">
          <MicrophoneSettingsPanel
            settings={draft}
            onUpdateSettings={(patch) => updateDraft(patch)}
            onNotify={onNotify}
          />
        </div>
      )}

      {/* TAB 4: Ciel Engine */}
      {section === "remote" && (
        <RemoteControlPanel
          draft={draft}
          onChange={(patch) => updateDraft(patch)}
          onNotify={onNotify}
        />
      )}

      {section === "engine" && (
        <section className="tk-panel rounded-2xl p-5 space-y-4 max-w-4xl">
          <div className="flex flex-wrap items-center justify-between gap-3">
            <div className="flex items-center gap-2.5">
              <Cpu className="w-4 h-4" style={{ color: "var(--tk-primary)" }} />
              <div>
                <h3 className="text-sm font-semibold text-white">Ciel Medya Motoru</h3>
                <p className="text-xs text-slate-400">
                  yt-dlp güncellemelerini tek tıkla yükleyerek tüm sitelerle uyumu koruyun.
                </p>
              </div>
            </div>
            <button
              type="button"
              disabled={updatingEngine}
              onClick={handleUpdateYtDlp}
              className="tk-btn-accent h-9 px-4 rounded-xl text-xs flex items-center gap-1.5 cursor-pointer disabled:opacity-50"
            >
              {updatingEngine ? (
                <Loader2 className="w-3.5 h-3.5 animate-spin" />
              ) : (
                <RefreshCw className="w-3.5 h-3.5" />
              )}
              <span>yt-dlp Güncelle</span>
            </button>
          </div>

          {updatingEngine && engineUpdate && (
            <div className="space-y-1.5 bg-black/30 p-3 rounded-xl border border-white/10">
              <div className="flex justify-between text-xs text-slate-200">
                <span>{engineUpdate.message}</span>
                <span className="font-mono">%{Math.round(engineUpdate.progress)}</span>
              </div>
              <div className="h-1.5 rounded-full bg-white/10 overflow-hidden">
                <div
                  className="h-full ciel-progress transition-all"
                  style={{ width: `${engineUpdate.progress}%` }}
                />
              </div>
            </div>
          )}

          <div className="grid grid-cols-1 sm:grid-cols-2 gap-3">
            <div className="p-3.5 rounded-xl bg-black/25 border border-white/[0.07]">
              <div className="flex items-center justify-between text-xs">
                <span className="text-slate-400">yt-dlp</span>
                {engineStatus?.ytDlpAvailable ? (
                  <span className="text-emerald-400 flex items-center gap-1 font-medium">
                    <CheckCircle2 className="w-3.5 h-3.5" /> Aktif
                  </span>
                ) : (
                  <span className="text-rose-400 flex items-center gap-1 font-medium">
                    <ShieldAlert className="w-3.5 h-3.5" /> Yok
                  </span>
                )}
              </div>
              <p className="text-xs font-mono text-white mt-1">
                {engineStatus?.ytDlpVersion || "Bulunamadı"}
              </p>
            </div>

            <div className="p-3.5 rounded-xl bg-black/25 border border-white/[0.07]">
              <div className="flex items-center justify-between text-xs">
                <span className="text-slate-400">FFmpeg</span>
                {engineStatus?.ffmpegAvailable ? (
                  <span className="text-emerald-400 flex items-center gap-1 font-medium">
                    <CheckCircle2 className="w-3.5 h-3.5" /> Aktif
                  </span>
                ) : (
                  <span className="text-amber-400 flex items-center gap-1 font-medium">
                    <ShieldAlert className="w-3.5 h-3.5" /> Eksik
                  </span>
                )}
              </div>
              <p className="text-xs font-mono text-white mt-1">
                {engineStatus?.ffmpegVersion || "Bulunamadı"}
              </p>
              <p className="text-[11px] text-slate-500 mt-1">
                Yerel Rust Proxy Portu: {engineStatus?.proxyPort || "-"}
              </p>
            </div>
          </div>

          {/* Seamless In-Place App Upgrade & Data Preservation */}
          <div className="pt-3 border-t border-white/[0.08] space-y-3">
            <div className="flex flex-wrap items-center justify-between gap-3">
              <div>
                <div className="flex items-center gap-2">
                  <h4 className="text-sm font-semibold text-white">
                    Sürüm Güncelleme & Veri Koruma
                  </h4>
                  <span className="text-[10px] font-mono px-2 py-0.5 rounded-md bg-emerald-500/15 text-emerald-300 border border-emerald-400/30">
                    v{__APP_VERSION__}
                  </span>
                </div>
                <p className="text-xs text-slate-400 mt-1">
                  Yeni kurulum dosyasını çalıştırdığında TKPlay mevcut kurulumun üzerine güncellenir; indirdiğin tüm müzikler, bağlı klasörler, özel listeler ve ayarların silinmez ve güncelleme öncesi otomatik veritabanı yedeği alınır.
                </p>
              </div>
              <div className="flex flex-wrap items-center gap-2">
                <button
                  type="button"
                  onClick={() => api.openWindowsDefaultApps().catch(() => {})}
                  title="Windows Varsayılan Uygulamalar ayarını açıp MP3/MP4 için TKPlay'i seçin"
                  className="tk-btn-ghost h-9 px-3.5 rounded-xl text-xs flex items-center gap-1.5 cursor-pointer"
                >
                  <Sliders className="w-3.5 h-3.5 text-cyan-300" />
                  <span>Varsayılan Oynatıcı Yap</span>
                </button>
                <button
                  type="button"
                  onClick={handleUpgradeFromInstaller}
                  className="tk-btn-primary h-9 px-3.5 rounded-xl text-xs flex items-center gap-1.5 cursor-pointer"
                >
                  <Download className="w-3.5 h-3.5" />
                  <span>Yeni Sürüm (.exe) ile Güncelle</span>
                </button>
                <button
                  type="button"
                  onClick={handleBackupDatabase}
                  className="tk-btn-ghost h-9 px-3.5 rounded-xl text-xs flex items-center gap-1.5 cursor-pointer"
                >
                  <Save className="w-3.5 h-3.5" />
                  <span>Veritabanını Yedekle</span>
                </button>
              </div>
            </div>
          </div>
        </section>
      )}
    </div>
  );
};
