import React, { useState } from "react";
import { Download } from "lucide-react";
import { api } from "../api";
import { tx } from "../i18n";
import type { AppUpdate } from "../types";

/** A newer version is downloaded: install it now or later. */
export const UpdateCard: React.FC<{
  update: AppUpdate;
  /** Songs are being downloaded; the update would stop them. */
  busy: boolean;
  onLater: () => void;
  onError: (message: string) => void;
}> = ({ update, busy, onLater, onError }) => {
  const [starting, setStarting] = useState(false);
  const install = async () => {
    setStarting(true);
    try {
      await api.installAppUpdate();
    } catch (err) {
      onError(String(err));
      setStarting(false);
    }
  };
  return (
    <div role="status" className="pointer-events-auto tk-panel rounded-xl px-3.5 py-3 shadow-2xl space-y-2.5">
      <div className="flex items-start gap-2.5">
        <Download className="w-4 h-4 mt-0.5 shrink-0" style={{ color: "var(--tk-primary)" }} />
        <div className="min-w-0">
          <p className="text-xs font-semibold text-white">{tx(`TKPlay ${update.version} is ready`, `TKPlay ${update.version} hazır`)}</p>
          {update.notes && <p className="text-[11px] text-slate-300 mt-0.5 leading-snug line-clamp-4">{update.notes}</p>}
          <p className="text-[11px] text-slate-400 mt-1 leading-snug">
            {busy
              ? tx("Downloads are running. Wait for them to finish, because updating closes TKPlay.", "İndirmeler sürüyor. Güncelleme TKPlay'i kapatacağı için bitmelerini bekle.")
              : tx("TKPlay closes, updates and opens again by itself.", "TKPlay kapanır, güncellenir ve kendiliğinden yeniden açılır.")}
          </p>
        </div>
      </div>
      <div className="flex justify-end gap-2">
        <button type="button" onClick={onLater} className="tk-btn-ghost h-8 px-3 rounded-lg text-xs cursor-pointer">
          {tx("Later", "Sonra")}
        </button>
        <button type="button" disabled={starting} onClick={install} className="tk-btn-primary h-8 px-3 rounded-lg text-xs cursor-pointer disabled:opacity-50">
          {tx("Update Now", "Şimdi Güncelle")}
        </button>
      </div>
    </div>
  );
};
