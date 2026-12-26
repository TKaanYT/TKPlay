import { tx } from "./i18n";
import type { MediaInfo } from "./types";

export function isLikelyUrl(input: string): boolean {
  const s = input.trim();
  if (!s) return false;
  if (/^https?:\/\//i.test(s)) return true;
  return /^(www\.)?(youtube\.com|youtu\.be|music\.youtube\.com|soundcloud\.com|tiktok\.com|instagram\.com|x\.com|twitter\.com|vimeo\.com|dailymotion\.com|twitch\.tv|bandcamp\.com|facebook\.com|fb\.watch|open\.spotify\.com|spotify\.link|deezer\.com|link\.deezer\.com|music\.apple\.com|tidal\.com|listen\.tidal\.com)/i.test(
    s
  );
}

/** A list on a site that locks its audio; its songs come from YouTube. */
export function isSongListUrl(url: string): boolean {
  return (
    /^https?:\/\/(open\.spotify\.com|(www\.)?deezer\.com|music\.apple\.com|(www\.|listen\.)?tidal\.com)\/(.*\/)?(playlist|album|artist)\//i.test(url) &&
    !/[?&]i=\d/.test(url)
  );
}

/** The on-screen warning for the songs of a list that can't be downloaded. */
export function missingNotice(info: MediaInfo): [title: string, message: string] | null {
  const n = info.missing.length;
  if (n === 0) return null;
  const names = info.missing.slice(0, 3).map((s) => `${s.artist} - ${s.title}`).join(", ") + (n > 3 ? "…" : "");
  return [
    n === 1 ? tx("1 Song Not Found on YouTube", "1 Şarkı YouTube'da Bulunamadı") : tx(`${n} Songs Not Found on YouTube`, `${n} Şarkı YouTube'da Bulunamadı`),
    tx(`${info.entries.length} songs are ready. Not found: ${names}`, `${info.entries.length} şarkı hazır. Bulunamayan: ${names}`),
  ];
}

export function normalizeUrl(input: string): string {
  const s = input.trim();
  if (/^https?:\/\//i.test(s)) return s;
  return `https://${s}`;
}

export function formatDuration(seconds?: number | null): string {
  if (seconds === null || seconds === undefined || Number.isNaN(seconds) || seconds < 0) {
    return "--:--";
  }
  const total = Math.floor(seconds);
  const h = Math.floor(total / 3600);
  const m = Math.floor((total % 3600) / 60);
  const s = total % 60;
  if (h > 0) {
    return `${h}:${String(m).padStart(2, "0")}:${String(s).padStart(2, "0")}`;
  }
  return `${m}:${String(s).padStart(2, "0")}`;
}

export const MEDIA_EXTENSIONS = [
  "mp3", "wav", "flac", "m4a", "ogg", "opus", "aac", "mp4", "mkv", "webm", "mov", "avi",
];

/** Shuffles the queue; the playing track stays first so every remaining track plays once. */
export function shuffleTracks<T extends { id: string }>(tracks: T[], currentId?: string): T[] {
  const currentIdx = tracks.findIndex((t) => t.id === currentId);
  const rest = tracks.filter((_, i) => i !== currentIdx);
  for (let i = rest.length - 1; i > 0; i--) {
    const j = Math.floor(Math.random() * (i + 1));
    [rest[i], rest[j]] = [rest[j], rest[i]];
  }
  return currentIdx >= 0 ? [tracks[currentIdx], ...rest] : rest;
}

export function formatBytes(bytes?: number | null): string {
  if (!bytes || bytes <= 0) return tx("No estimate", "Tahmini yok");
  const units = ["B", "KB", "MB", "GB"];
  let val = bytes;
  let i = 0;
  while (val >= 1024 && i < units.length - 1) {
    val /= 1024;
    i++;
  }
  return `${val.toFixed(i === 0 ? 0 : 1)} ${units[i]}`;
}

export function formatViews(views?: number | null): string {
  if (!views) return "";
  if (views >= 1_000_000_000) return tx(`${(views / 1_000_000_000).toFixed(1)}B views`, `${(views / 1_000_000_000).toFixed(1)}B izlenme`);
  if (views >= 1_000_000) return tx(`${(views / 1_000_000).toFixed(1)}M views`, `${(views / 1_000_000).toFixed(1)}M izlenme`);
  if (views >= 1_000) return tx(`${(views / 1_000).toFixed(1)}K views`, `${(views / 1_000).toFixed(1)}K izlenme`);
  return tx(`${views} views`, `${views} izlenme`);
}

/** Simplifies Turkish letters and accents: "Şarkı Çalış" -> "sarki calis". */
export function foldText(value: string): string {
  return (value || "")
    .toLocaleLowerCase("tr")
    .replace(/ı/g, "i")
    .replace(/ş/g, "s")
    .replace(/ğ/g, "g")
    .replace(/ü/g, "u")
    .replace(/ö/g, "o")
    .replace(/ç/g, "c")
    .normalize("NFD")
    .replace(/[̀-ͯ]/g, "");
}

/**
 * Search where word order doesn't matter: it matches if every word of the query is in one of the fields.
 * "tarkan simarik" matches both "Tarkan - Şımarık" and "Şımarık (Tarkan)".
 */
export function matchesSearch(query: string, ...fields: (string | null | undefined)[]): boolean {
  const tokens = foldText(query).split(/\s+/).filter(Boolean);
  if (tokens.length === 0) return true;
  const haystack = foldText(fields.filter(Boolean).join(" "));
  return tokens.every((t) => haystack.includes(t));
}
