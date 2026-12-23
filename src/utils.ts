export function isLikelyUrl(input: string): boolean {
  const s = input.trim();
  if (!s) return false;
  if (/^https?:\/\//i.test(s)) return true;
  return /^(www\.)?(youtube\.com|youtu\.be|music\.youtube\.com|soundcloud\.com|tiktok\.com|instagram\.com|x\.com|twitter\.com|vimeo\.com|dailymotion\.com|twitch\.tv|bandcamp\.com|facebook\.com|fb\.watch)/i.test(
    s
  );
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

/** Sırayı karıştırır; çalan parça başta kalır ki kalan tüm parçalar birer kez çalsın. */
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
  if (!bytes || bytes <= 0) return "Tahmini yok";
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
  if (views >= 1_000_000_000) return `${(views / 1_000_000_000).toFixed(1)}B izlenme`;
  if (views >= 1_000_000) return `${(views / 1_000_000).toFixed(1)}M izlenme`;
  if (views >= 1_000) return `${(views / 1_000).toFixed(1)}K izlenme`;
  return `${views} izlenme`;
}

/** Türkçe karakterleri ve aksanları sadeleştirir: "Şarkı Çalış" -> "sarki calis". */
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
 * Kelime sırası önemsiz arama: sorgudaki her kelime alanlardan birinde geçiyorsa eşleşir.
 * "tarkan simarik" hem "Tarkan - Şımarık" hem "Şımarık (Tarkan)" ile eşleşir.
 */
export function matchesSearch(query: string, ...fields: (string | null | undefined)[]): boolean {
  const tokens = foldText(query).split(/\s+/).filter(Boolean);
  if (tokens.length === 0) return true;
  const haystack = foldText(fields.filter(Boolean).join(" "));
  return tokens.every((t) => haystack.includes(t));
}
