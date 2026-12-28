import React, { useState } from "react";
import { percent, tx } from "../i18n";

/** The volume as a number next to the slider: click it, type 0–100 and press Enter. `volume` is 0–1. */
export const VolumeBox: React.FC<{ volume: number; onChange: (volume: number) => void }> = ({ volume, onChange }) => {
  // null: not being typed in, so the box shows the real volume.
  const [draft, setDraft] = useState<string | null>(null);
  const now = Math.round(volume * 100);

  const apply = () => {
    if (draft) onChange(Math.min(100, Number(draft)) / 100);
  };

  const onKeyDown = (e: React.KeyboardEvent<HTMLInputElement>) => {
    if (e.key === "Enter") {
      e.currentTarget.blur(); // onBlur applies it, and the player's keyboard shortcuts work again
    } else if (e.key === "Escape") {
      const box = e.currentTarget;
      setDraft(null);
      setTimeout(() => box.blur());
    } else if (e.key === "ArrowUp" || e.key === "ArrowDown") {
      e.preventDefault();
      const from = draft ? Number(draft) : now;
      onChange(Math.min(100, Math.max(0, from + (e.key === "ArrowUp" ? 1 : -1))) / 100);
      setDraft("");
    }
  };

  return (
    <label
      title={tx("Volume: click, type 0–100 and press Enter", "Ses: tıkla, 0–100 arası yaz ve Enter'a bas")}
      className="h-8 px-2 rounded-lg bg-slate-900 border border-cyan-500/25 focus-within:border-cyan-400 text-xs font-mono text-cyan-200 flex items-center cursor-text"
    >
      {tx("", "%")}
      <input
        type="text"
        inputMode="numeric"
        aria-label={tx("Volume percentage", "Ses yüzdesi")}
        aria-valuetext={percent(now)}
        value={draft ?? now}
        placeholder={String(now)}
        onFocus={() => setDraft("")}
        onChange={(e) => setDraft(e.target.value.replace(/\D/g, "").slice(0, 3))}
        onKeyDown={onKeyDown}
        onBlur={() => {
          apply();
          setDraft(null);
        }}
        className={`w-6 bg-transparent outline-none placeholder:text-slate-500 ${tx("text-right", "text-left")}`}
      />
      {tx("%", "")}
    </label>
  );
};
