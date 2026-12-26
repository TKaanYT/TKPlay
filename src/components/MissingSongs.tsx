import React, { useState } from "react";
import { AlertTriangle, Check, Copy } from "lucide-react";
import type { MissingSong } from "../types";
import { tx } from "../i18n";

export const CopyButton: React.FC<{ text: string; label: string; className?: string }> = ({ text, label, className }) => {
  const [copied, setCopied] = useState(false);
  return (
    <button
      type="button"
      title={text}
      onClick={async () => {
        await navigator.clipboard.writeText(text);
        setCopied(true);
        window.setTimeout(() => setCopied(false), 1500);
      }}
      className={`tk-btn-ghost h-8 px-2.5 rounded-lg text-xs flex items-center gap-1 shrink-0 cursor-pointer ${className || ""}`}
    >
      {copied ? <Check className="w-3.5 h-3.5 text-emerald-300" /> : <Copy className="w-3.5 h-3.5" />}
      <span>{copied ? tx("Copied", "Kopyalandı") : label}</span>
    </button>
  );
};

const nameOf = (s: MissingSong) => (s.artist ? `${s.artist} - ${s.title}` : s.title);

/** The warning above a Spotify-like list: which songs can't be downloaded, and why. */
export const MissingSongs: React.FC<{ songs: MissingSong[]; listCut: boolean; unchecked: number }> = ({ songs, listCut, unchecked }) => {
  if (songs.length === 0 && !listCut && !unchecked) return null;
  return (
    <div role="alert" className="rounded-xl border border-amber-400/40 bg-amber-500/10 p-3 space-y-2 text-xs">
      {listCut && (
        <p className="flex items-start gap-2 text-amber-100">
          <AlertTriangle className="w-4 h-4 text-amber-300 shrink-0" />
          <span>
            {tx(
              "This site shows only the first part of long lists (100 songs on Spotify). For the rest, move those songs to a second list there and paste its link too.",
              "Bu site uzun listelerin yalnızca başını gösteriyor (Spotify'da 100 şarkı). Kalanlar için o şarkıları orada ikinci bir listeye taşıyıp onun bağlantısını da yapıştır."
            )}
          </span>
        </p>
      )}
      {unchecked > 0 && (
        <p className="flex items-start gap-2 text-amber-100">
          <AlertTriangle className="w-4 h-4 text-amber-300 shrink-0" />
          <span>
            {tx(
              `Songs not searched on YouTube yet: ${unchecked}. They are searched while they download; any that aren't there will show in the Download Queue.`,
              `YouTube'da henüz aranmayan şarkı: ${unchecked}. İndirilirken aranırlar; bulunamayanlar İndirme Kuyruğu'nda görünür.`
            )}
          </span>
        </p>
      )}
      {songs.length > 0 && (
        <>
          <div className="flex flex-wrap items-center justify-between gap-2">
            <p className="flex items-center gap-2 font-semibold text-amber-100">
              <AlertTriangle className="w-4 h-4 text-amber-300 shrink-0" />
              {songs.length === 1
                ? tx("1 song wasn't found on YouTube, so it can't be downloaded", "1 şarkı YouTube'da bulunamadığı için indirilemiyor")
                : tx(`${songs.length} songs weren't found on YouTube, so they can't be downloaded`, `${songs.length} şarkı YouTube'da bulunamadığı için indirilemiyor`)}
            </p>
            {songs.length > 1 && (
              <CopyButton text={songs.map(nameOf).join("\n")} label={tx("Copy All Names", "Tüm Adları Kopyala")} />
            )}
          </div>
          <ul className="max-h-44 overflow-y-auto space-y-1 pr-1">
            {songs.map((s, i) => (
              <li key={i} className="flex items-center gap-2 rounded-lg bg-black/25 pl-2.5">
                <span className="flex-1 min-w-0 truncate text-white" title={nameOf(s)}>{nameOf(s)}</span>
                <CopyButton text={nameOf(s)} label={tx("Copy Name", "Adını Kopyala")} />
              </li>
            ))}
          </ul>
        </>
      )}
    </div>
  );
};
