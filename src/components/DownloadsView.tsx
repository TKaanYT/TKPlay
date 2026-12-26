import React, { useMemo, useState } from "react";
import {
  AlertTriangle,
  CheckCircle2,
  CheckSquare,
  Download,
  Film,
  FolderOpen,
  Headphones,
  Loader2,
  Pause,
  Play,
  RotateCcw,
  Square,
  Trash2,
} from "lucide-react";
import { api } from "../api";
import type { DownloadTask } from "../types";
import { tx } from "../i18n";
import { CopyButton } from "./MissingSongs";

interface DownloadsViewProps {
  tasks: DownloadTask[];
  globalPaused: boolean;
  maxConcurrent: number;
  onPauseAll: () => Promise<void>;
  onResumeAll: () => Promise<void>;
  onChangeConcurrency: (next: number) => Promise<void>;
  onRemoveTasks: (taskIds: string[]) => Promise<void>;
  onClearFinished: () => Promise<void>;
  onRetry: (task: DownloadTask) => Promise<void>;
  onPlayLocalFile: (task: DownloadTask) => Promise<void>;
}

const STATUS_BADGE: Record<DownloadTask["status"], { label: string; className: string }> = {
  queued: { label: tx("Queued", "Sırada"), className: "bg-white/5 text-slate-300 border-white/10" },
  downloading: { label: tx("Downloading", "İndiriliyor"), className: "bg-sky-500/15 text-sky-200 border-sky-400/30" },
  merging: { label: tx("Processing", "İşleniyor"), className: "bg-amber-500/15 text-amber-200 border-amber-400/30" },
  paused: { label: tx("Paused", "Duraklatıldı"), className: "bg-violet-500/15 text-violet-200 border-violet-400/30" },
  completed: { label: tx("Completed", "Tamamlandı"), className: "bg-emerald-500/15 text-emerald-200 border-emerald-400/30" },
  failed: { label: tx("Error", "Hata"), className: "bg-rose-500/15 text-rose-200 border-rose-400/30" },
  cancelled: { label: tx("Canceled", "İptal"), className: "bg-white/5 text-slate-400 border-white/10" },
};

export const DownloadsView: React.FC<DownloadsViewProps> = ({
  tasks,
  globalPaused,
  maxConcurrent,
  onPauseAll,
  onResumeAll,
  onChangeConcurrency,
  onRemoveTasks,
  onClearFinished,
  onRetry,
  onPlayLocalFile,
}) => {
  const [selectedIds, setSelectedIds] = useState<Record<string, boolean>>({});

  const selectedList = useMemo(
    () => tasks.filter((t) => selectedIds[t.id]).map((t) => t.id),
    [tasks, selectedIds]
  );

  const allSelected = tasks.length > 0 && selectedList.length === tasks.length;
  const activeOrPausedCount = tasks.filter((t) =>
    ["queued", "downloading", "merging", "paused"].includes(t.status)
  ).length;
  const finishedCount = tasks.length - activeOrPausedCount;

  const toggleSelect = (id: string) => {
    setSelectedIds((prev) => ({ ...prev, [id]: !prev[id] }));
  };

  const toggleSelectAll = () => {
    if (allSelected) {
      setSelectedIds({});
    } else {
      const next: Record<string, boolean> = {};
      tasks.forEach((t) => (next[t.id] = true));
      setSelectedIds(next);
    }
  };

  const handleBulkRemove = async () => {
    if (selectedList.length === 0) return;
    await onRemoveTasks(selectedList);
    setSelectedIds({});
  };

  return (
    <div className="space-y-4 pb-8">
      {/* Unified Queue Master Controls */}
      <div className="tk-panel rounded-2xl p-3.5 flex flex-wrap items-center justify-between gap-3">
        <div className="flex flex-wrap items-center gap-2">
          {tasks.length > 0 && (
            <button
              type="button"
              onClick={toggleSelectAll}
              className="tk-btn-ghost h-8 px-3 rounded-lg text-xs font-medium flex items-center gap-1.5 cursor-pointer"
            >
              {allSelected ? (
                <CheckSquare className="w-3.5 h-3.5" style={{ color: "var(--tk-primary)" }} />
              ) : (
                <Square className="w-3.5 h-3.5 text-slate-400" />
              )}
              <span>{allSelected ? tx("Clear Selection", "Seçimi Kaldır") : tx("Select All", "Tümünü Seç")}</span>
            </button>
          )}

          {selectedList.length > 0 && (
            <button
              type="button"
              onClick={handleBulkRemove}
              className="h-8 px-3 rounded-lg text-xs font-semibold bg-rose-500/20 hover:bg-rose-500/30 border border-rose-400/40 text-rose-200 flex items-center gap-1.5 cursor-pointer"
            >
              <Trash2 className="w-3.5 h-3.5" />
              <span>{tx("Cancel & Remove Selected (", "Seçilenleri İptal Et & Kaldır (")}{selectedList.length})</span>
            </button>
          )}

          {activeOrPausedCount > 0 && (
            globalPaused ? (
              <button
                type="button"
                onClick={onResumeAll}
                className="tk-btn-primary h-8 px-3.5 rounded-lg text-xs flex items-center gap-1.5 cursor-pointer"
              >
                <Play className="w-3.5 h-3.5 fill-current" />
                <span>{tx("Resume All (", "Tümünü Devam Et (")}{maxConcurrent}x)</span>
              </button>
            ) : (
              <button
                type="button"
                onClick={onPauseAll}
                className="tk-btn-accent h-8 px-3.5 rounded-lg text-xs flex items-center gap-1.5 cursor-pointer"
              >
                <Pause className="w-3.5 h-3.5" />
                <span>{tx("Pause All Downloads", "Tüm İndirmeleri Durdur")}</span>
              </button>
            )
          )}
        </div>

        <div className="flex flex-wrap items-center gap-2">
          {/* Live Concurrency Switcher (works seamlessly with Pause All -> switch -> Resume All!) */}
          <div className="flex items-center gap-1.5 text-xs bg-black/30 border border-white/10 rounded-lg px-2.5 h-8">
            <span className="text-slate-400">{tx("At the same time:", "Eşzamanlı:")}</span>
            {[1, 2, 3, 4].map((n) => (
              <button
                key={n}
                type="button"
                onClick={() => onChangeConcurrency(n)}
                className={`px-1.5 py-0.5 rounded text-[11px] font-bold cursor-pointer ${
                  maxConcurrent === n ? "tk-chip-active" : "text-slate-400 hover:text-white"
                }`}
              >
                {n === 1 ? tx("1 (One by One)", "1 (Sıralı)") : `${n}x`}
              </button>
            ))}
          </div>

          {finishedCount > 0 && (
            <button
              type="button"
              onClick={onClearFinished}
              className="tk-btn-ghost h-8 px-3 rounded-lg text-xs font-medium flex items-center gap-1.5 cursor-pointer"
            >
              <Trash2 className="w-3.5 h-3.5" />
              <span>{tx("Clear Finished", "Bitenleri Temizle")}</span>
            </button>
          )}
        </div>
      </div>

      {globalPaused && activeOrPausedCount > 0 && (
        <div className="px-4 py-2.5 rounded-xl bg-violet-500/15 border border-violet-400/30 text-xs text-violet-200 flex items-center justify-between gap-2">
          <span>
            {tx("All downloads are paused. Change how many run at the same time above (1x / 2x / 3x / 4x), then press", "Tüm indirmeler duraklatıldı. Yukarıdan eşzamanlı indirme sayısını (1x / 2x / 3x / 4x) değiştirip")}{" "}
            <strong>{tx("Resume All", "Tümünü Devam Et")}</strong>{tx(" to continue with the new setting.", " diyerek yeni ayarla devam edebilirsin.")}
          </span>
        </div>
      )}

      {tasks.length === 0 ? (
        <div className="tk-panel rounded-2xl p-12 text-center space-y-2.5">
          <Download className="w-8 h-8 text-slate-500 mx-auto" />
          <h3 className="text-sm font-semibold text-white">{tx("The Queue Is Empty", "Kuyruk Boş")}</h3>
          <p className="text-xs text-slate-400 max-w-sm mx-auto">
            {tx("What you add from the Downloader or the Browser shows up here.", "İndirici veya Siteler sekmesinden eklediğin içerikler burada görünür.")}
          </p>
        </div>
      ) : (
        <div className="space-y-2">
          {tasks.map((task, idx) => {
            const badge = STATUS_BADGE[task.status];
            const isSelected = !!selectedIds[task.id];
            const isRunning = ["queued", "downloading", "merging", "paused"].includes(task.status);
            return (
              <div
                key={task.id}
                className={`tk-panel rounded-2xl p-3.5 flex flex-col md:flex-row items-start md:items-center gap-3.5 transition-colors ${
                  isSelected ? "border-white/30" : ""
                }`}
              >
                <div className="flex items-center gap-2.5 shrink-0">
                  <button
                    type="button"
                    onClick={() => toggleSelect(task.id)}
                    className="p-1 text-slate-400 hover:text-white cursor-pointer"
                  >
                    {isSelected ? (
                      <CheckSquare className="w-4 h-4" style={{ color: "var(--tk-primary)" }} />
                    ) : (
                      <Square className="w-4 h-4" />
                    )}
                  </button>
                  <span className="text-xs font-mono text-slate-500 w-6 text-center">
                    #{idx + 1}
                  </span>
                  <div className="relative w-24 aspect-video rounded-lg overflow-hidden bg-black/40 border border-white/10 shrink-0">
                    {task.thumbnail ? (
                      <img src={task.thumbnail} alt="" className="w-full h-full object-cover" />
                    ) : (
                      <div className="w-full h-full flex items-center justify-center text-slate-500">
                        {task.mode === "audio" ? (
                          <Headphones className="w-5 h-5" />
                        ) : (
                          <Film className="w-5 h-5" />
                        )}
                      </div>
                    )}
                  </div>
                </div>

                <div className="flex-1 min-w-0 w-full space-y-1.5">
                  <div className="flex flex-wrap items-center justify-between gap-2">
                    <h3 className="font-semibold text-xs sm:text-sm text-white truncate max-w-lg">
                      {task.title}
                    </h3>
                    <span
                      className={`text-[10px] font-semibold px-2 py-0.5 rounded-md border inline-flex items-center gap-1 ${badge.className}`}
                    >
                      {task.status === "downloading" && <Loader2 className="w-3 h-3 animate-spin" />}
                      {task.status === "completed" && <CheckCircle2 className="w-3 h-3" />}
                      {task.status === "failed" && <AlertTriangle className="w-3 h-3" />}
                      {badge.label}
                    </span>
                  </div>

                  <div className="flex flex-wrap items-center gap-2 text-[11px] text-slate-400">
                    <span>{task.uploader}</span>
                    <span>·</span>
                    <span className="text-slate-300">{task.qualityLabel}</span>
                    {task.totalSize !== "-" && (
                      <>
                        <span>·</span>
                        <span className="font-mono">{task.totalSize}</span>
                      </>
                    )}
                    {task.speed !== "-" && (
                      <>
                        <span>·</span>
                        <span className="font-mono" style={{ color: "var(--tk-primary)" }}>
                          {task.speed}
                        </span>
                      </>
                    )}
                    {task.eta !== "-" && (
                      <>
                        <span>·</span>
                        <span className="font-mono">{task.eta}</span>
                      </>
                    )}
                  </div>

                  <div className="w-full h-1.5 rounded-full bg-white/10 overflow-hidden">
                    <div
                      className={`h-full rounded-full transition-all duration-300 ${
                        task.status === "merging"
                          ? "ciel-progress"
                          : task.status === "completed"
                            ? "bg-emerald-400"
                            : task.status === "failed"
                              ? "bg-rose-500"
                              : task.status === "paused"
                                ? "bg-violet-400"
                                : "slime-progress"
                      }`}
                      style={{ width: `${Math.min(100, Math.max(0, task.progress))}%` }}
                    />
                  </div>

                  {task.errorMessage && (
                    <p className="text-[11px] text-rose-300 bg-rose-500/10 border border-rose-500/20 rounded-lg px-2.5 py-1.5">
                      {task.errorMessage}
                    </p>
                  )}
                </div>

                {/* Instant Actions: Cancel & Remove immediately deletes from list */}
                <div className="flex items-center gap-1.5 shrink-0">
                  {task.status === "completed" && task.filePath && (
                    <>
                      <button
                        type="button"
                        onClick={() => onPlayLocalFile(task)}
                        className="tk-btn-primary h-8 px-3 rounded-lg text-xs flex items-center gap-1 cursor-pointer"
                      >
                        <Play className="w-3.5 h-3.5 fill-current" />
                        <span>{tx("Play", "Oynat")}</span>
                      </button>
                      <button
                        type="button"
                        onClick={() => api.revealInFolder(task.filePath!)}
                        title={tx("Show in Folder", "Klasörde Göster")}
                        className="tk-btn-ghost h-8 px-2.5 rounded-lg text-xs cursor-pointer"
                      >
                        <FolderOpen className="w-3.5 h-3.5" />
                      </button>
                    </>
                  )}

                  {task.status === "failed" && (
                    <CopyButton text={`${task.uploader} - ${task.title}`} label={tx("Copy Name", "Adını Kopyala")} />
                  )}
                  {task.status === "failed" && (
                    <button
                      type="button"
                      onClick={() => onRetry(task)}
                      className="tk-btn-accent h-8 px-2.5 rounded-lg text-xs flex items-center gap-1 cursor-pointer"
                    >
                      <RotateCcw className="w-3.5 h-3.5" />
                      <span>{tx("Retry", "Tekrar")}</span>
                    </button>
                  )}

                  <button
                    type="button"
                    onClick={() => onRemoveTasks([task.id])}
                    title={isRunning ? tx("Cancel and Remove", "İptal Et ve Kaldır") : tx("Remove from List", "Listeden Kaldır")}
                    className="tk-btn-ghost h-8 px-2.5 rounded-lg text-xs hover:text-rose-300 flex items-center gap-1 cursor-pointer"
                  >
                    <Trash2 className="w-3.5 h-3.5" />
                    <span className="hidden sm:inline">{isRunning ? tx("Cancel & Remove", "İptal & Kaldır") : tx("Remove", "Kaldır")}</span>
                  </button>
                </div>
              </div>
            );
          })}
        </div>
      )}
    </div>
  );
};
