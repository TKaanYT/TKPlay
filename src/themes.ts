import { tx } from "./i18n";

export type ThemeCategory = "Tensura" | "Neon" | "Nature" | "Minimal" | "Warm";

export function categoryLabel(category: "All" | "AMOLED" | ThemeCategory): string {
  if (category === "All") return tx("All", "Tümü");
  if (category === "Nature") return tx("Nature", "Doğa");
  if (category === "Warm") return tx("Warm", "Sıcak");
  return category;
}

export interface ThemeDefinition {
  id: string;
  baseId: string;
  name: string;
  category: ThemeCategory;
  isAmoled: boolean;
  bg: string;
  bgSecondary: string;
  surface: string;
  surfaceCard: string;
  border: string;
  primary: string;
  secondary: string;
  glowA: string;
  glowB: string;
}

interface BaseThemeSeed {
  id: string;
  name: string;
  category: ThemeCategory;
  bg: string;
  bgSecondary: string;
  surface: string;
  surfaceCard: string;
  border: string;
  primary: string;
  secondary: string;
  glowA: string;
  glowB: string;
}

const BASE_THEMES: BaseThemeSeed[] = [
  // Tensura (7)
  {
    id: "ciel-tempest",
    name: "Ciel",
    category: "Tensura",
    bg: "#050a14",
    bgSecondary: "#09152b",
    surface: "rgba(9, 20, 42, 0.86)",
    surfaceCard: "rgba(12, 26, 52, 0.78)",
    border: "rgba(56, 189, 248, 0.22)",
    primary: "#22d3ee",
    secondary: "#fbbf24",
    glowA: "#00d4ff",
    glowB: "#8b5cf6",
  },
  {
    id: "rimuru-slime",
    name: "Rimuru Slime",
    category: "Tensura",
    bg: "#04111d",
    bgSecondary: "#082038",
    surface: "rgba(7, 27, 48, 0.86)",
    surfaceCard: "rgba(9, 34, 58, 0.76)",
    border: "rgba(34, 211, 238, 0.26)",
    primary: "#38bdf8",
    secondary: "#a5f3fc",
    glowA: "#0ea5e9",
    glowB: "#22d3ee",
  },
  {
    id: "veldora-storm",
    name: tx("Veldora Storm", "Veldora Fırtına"),
    category: "Tensura",
    bg: "#080614",
    bgSecondary: "#140f2d",
    surface: "rgba(18, 14, 42, 0.86)",
    surfaceCard: "rgba(24, 18, 54, 0.78)",
    border: "rgba(167, 139, 250, 0.26)",
    primary: "#a78bfa",
    secondary: "#38bdf8",
    glowA: "#7c3aed",
    glowB: "#06b6d4",
  },
  {
    id: "milim-crimson",
    name: "Milim Nava",
    category: "Tensura",
    bg: "#13060d",
    bgSecondary: "#240a18",
    surface: "rgba(32, 10, 22, 0.86)",
    surfaceCard: "rgba(42, 14, 29, 0.78)",
    border: "rgba(244, 63, 94, 0.28)",
    primary: "#fb7185",
    secondary: "#facc15",
    glowA: "#e11d48",
    glowB: "#f59e0b",
  },
  {
    id: "diablo-noir",
    name: "Diablo Noir",
    category: "Tensura",
    bg: "#09070b",
    bgSecondary: "#18111c",
    surface: "rgba(20, 15, 24, 0.88)",
    surfaceCard: "rgba(28, 20, 34, 0.8)",
    border: "rgba(251, 191, 36, 0.26)",
    primary: "#f59e0b",
    secondary: "#f43f5e",
    glowA: "#d97706",
    glowB: "#be123c",
  },
  {
    id: "shion-violet",
    name: tx("Shion Purple", "Shion Moru"),
    category: "Tensura",
    bg: "#0f071a",
    bgSecondary: "#1c0e30",
    surface: "rgba(26, 13, 46, 0.86)",
    surfaceCard: "rgba(34, 18, 58, 0.78)",
    border: "rgba(192, 132, 252, 0.26)",
    primary: "#c084fc",
    secondary: "#f472b6",
    glowA: "#9333ea",
    glowB: "#ec4899",
  },
  {
    id: "hinata-prism",
    name: tx("Hinata Prism", "Hinata Prizma"),
    category: "Tensura",
    bg: "#090e1c",
    bgSecondary: "#121b33",
    surface: "rgba(16, 25, 48, 0.86)",
    surfaceCard: "rgba(22, 33, 62, 0.78)",
    border: "rgba(226, 232, 240, 0.22)",
    primary: "#e2e8f0",
    secondary: "#38bdf8",
    glowA: "#60a5fa",
    glowB: "#f8fafc",
  },

  // Neon & Cyberpunk (6)
  {
    id: "cyber-cyan",
    name: tx("Cyber Cyan", "Siber Camgöbeği"),
    category: "Neon",
    bg: "#040d14",
    bgSecondary: "#071b29",
    surface: "rgba(6, 24, 38, 0.86)",
    surfaceCard: "rgba(9, 31, 48, 0.78)",
    border: "rgba(6, 182, 212, 0.3)",
    primary: "#06b6d4",
    secondary: "#2dd4bf",
    glowA: "#00f5d4",
    glowB: "#0284c7",
  },
  {
    id: "synthwave-sunset",
    name: "Synthwave 2077",
    category: "Neon",
    bg: "#12061c",
    bgSecondary: "#230a36",
    surface: "rgba(30, 10, 48, 0.86)",
    surfaceCard: "rgba(40, 14, 62, 0.78)",
    border: "rgba(236, 72, 153, 0.3)",
    primary: "#f472b6",
    secondary: "#22d3ee",
    glowA: "#ec4899",
    glowB: "#06b6d4",
  },
  {
    id: "matrix-emerald",
    name: tx("Matrix Emerald", "Matrix Zümrüt"),
    category: "Neon",
    bg: "#03110b",
    bgSecondary: "#062115",
    surface: "rgba(6, 29, 19, 0.86)",
    surfaceCard: "rgba(9, 39, 25, 0.78)",
    border: "rgba(16, 185, 129, 0.28)",
    primary: "#10b981",
    secondary: "#a3e635",
    glowA: "#059669",
    glowB: "#84cc16",
  },
  {
    id: "plasma-magenta",
    name: tx("Plasma Fuchsia", "Plazma Fuşya"),
    category: "Neon",
    bg: "#140514",
    bgSecondary: "#260926",
    surface: "rgba(34, 9, 35, 0.86)",
    surfaceCard: "rgba(44, 13, 46, 0.78)",
    border: "rgba(217, 70, 239, 0.28)",
    primary: "#e879f9",
    secondary: "#38bdf8",
    glowA: "#d946ef",
    glowB: "#6366f1",
  },
  {
    id: "electric-cobalt",
    name: tx("Electric Cobalt", "Elektrik Kobalt"),
    category: "Neon",
    bg: "#050b1f",
    bgSecondary: "#0b163b",
    surface: "rgba(10, 20, 54, 0.86)",
    surfaceCard: "rgba(14, 27, 70, 0.78)",
    border: "rgba(59, 130, 246, 0.3)",
    primary: "#60a5fa",
    secondary: "#34d399",
    glowA: "#2563eb",
    glowB: "#14b8a6",
  },
  {
    id: "laser-amber",
    name: tx("Laser Amber", "Lazer Kehribar"),
    category: "Neon",
    bg: "#120c04",
    bgSecondary: "#241807",
    surface: "rgba(32, 22, 8, 0.86)",
    surfaceCard: "rgba(42, 29, 11, 0.78)",
    border: "rgba(245, 158, 11, 0.3)",
    primary: "#fbbf24",
    secondary: "#fb923c",
    glowA: "#f59e0b",
    glowB: "#ea580c",
  },

  // Nature & Cosmos (6)
  {
    id: "deep-abyss",
    name: tx("Deep Ocean", "Derin Okyanus"),
    category: "Nature",
    bg: "#030b14",
    bgSecondary: "#071829",
    surface: "rgba(6, 22, 38, 0.86)",
    surfaceCard: "rgba(10, 30, 50, 0.78)",
    border: "rgba(14, 165, 233, 0.24)",
    primary: "#0ea5e9",
    secondary: "#2dd4bf",
    glowA: "#0369a1",
    glowB: "#0d9488",
  },
  {
    id: "aurora-borealis",
    name: tx("Northern Lights", "Kuzey Işıkları"),
    category: "Nature",
    bg: "#041214",
    bgSecondary: "#082426",
    surface: "rgba(8, 32, 35, 0.86)",
    surfaceCard: "rgba(11, 42, 46, 0.78)",
    border: "rgba(45, 212, 191, 0.26)",
    primary: "#2dd4bf",
    secondary: "#818cf8",
    glowA: "#14b8a6",
    glowB: "#6366f1",
  },
  {
    id: "sakura-night",
    name: tx("Night Sakura", "Gece Sakurası"),
    category: "Nature",
    bg: "#130812",
    bgSecondary: "#240f22",
    surface: "rgba(32, 14, 31, 0.86)",
    surfaceCard: "rgba(42, 19, 41, 0.78)",
    border: "rgba(249, 168, 212, 0.25)",
    primary: "#f9a8d4",
    secondary: "#fbbf24",
    glowA: "#ec4899",
    glowB: "#a855f7",
  },
  {
    id: "nebula-indigo",
    name: tx("Cosmic Nebula", "Kozmik Nebula"),
    category: "Nature",
    bg: "#07081a",
    bgSecondary: "#101233",
    surface: "rgba(15, 17, 48, 0.86)",
    surfaceCard: "rgba(20, 23, 62, 0.78)",
    border: "rgba(129, 140, 248, 0.26)",
    primary: "#818cf8",
    secondary: "#38bdf8",
    glowA: "#4f46e5",
    glowB: "#0284c7",
  },
  {
    id: "forest-moss",
    name: tx("Forest Moss", "Orman Yosunu"),
    category: "Nature",
    bg: "#071009",
    bgSecondary: "#0e2012",
    surface: "rgba(13, 28, 17, 0.86)",
    surfaceCard: "rgba(17, 36, 22, 0.78)",
    border: "rgba(74, 222, 128, 0.24)",
    primary: "#4ade80",
    secondary: "#a3e635",
    glowA: "#16a34a",
    glowB: "#65a30d",
  },
  {
    id: "volcanic-ember",
    name: tx("Volcanic Ember", "Volkanik Köz"),
    category: "Nature",
    bg: "#140705",
    bgSecondary: "#260d09",
    surface: "rgba(35, 12, 9, 0.86)",
    surfaceCard: "rgba(46, 16, 12, 0.78)",
    border: "rgba(249, 115, 22, 0.28)",
    primary: "#fb923c",
    secondary: "#f87171",
    glowA: "#ea580c",
    glowB: "#dc2626",
  },

  // Minimal & Zarif (5)
  {
    id: "obsidian-slate",
    name: tx("Obsidian Slate", "Obsidyen Arduvaz"),
    category: "Minimal",
    bg: "#090d14",
    bgSecondary: "#111824",
    surface: "rgba(16, 23, 35, 0.88)",
    surfaceCard: "rgba(22, 30, 45, 0.8)",
    border: "rgba(148, 163, 184, 0.22)",
    primary: "#38bdf8",
    secondary: "#cbd5e1",
    glowA: "#475569",
    glowB: "#0ea5e9",
  },
  {
    id: "nordic-frost",
    name: tx("Nordic Glacier", "Kuzey Buzulu"),
    category: "Minimal",
    bg: "#0a1118",
    bgSecondary: "#131f2b",
    surface: "rgba(18, 29, 41, 0.86)",
    surfaceCard: "rgba(24, 38, 54, 0.78)",
    border: "rgba(125, 211, 252, 0.22)",
    primary: "#7dd3fc",
    secondary: "#5eead4",
    glowA: "#0284c7",
    glowB: "#0f766e",
  },
  {
    id: "graphite-gold",
    name: tx("Graphite & Gold", "Grafit & Altın"),
    category: "Minimal",
    bg: "#0c0c0f",
    bgSecondary: "#17171c",
    surface: "rgba(22, 22, 27, 0.88)",
    surfaceCard: "rgba(30, 30, 37, 0.8)",
    border: "rgba(250, 204, 21, 0.24)",
    primary: "#facc15",
    secondary: "#e2e8f0",
    glowA: "#ca8a04",
    glowB: "#52525b",
  },
  {
    id: "midnight-sapphire",
    name: tx("Midnight Sapphire", "Gece Safiri"),
    category: "Minimal",
    bg: "#060b18",
    bgSecondary: "#0d162e",
    surface: "rgba(12, 21, 44, 0.88)",
    surfaceCard: "rgba(17, 29, 59, 0.8)",
    border: "rgba(96, 165, 250, 0.24)",
    primary: "#60a5fa",
    secondary: "#93c5fd",
    glowA: "#1d4ed8",
    glowB: "#0284c7",
  },
  {
    id: "monochrome-ice",
    name: tx("Monochrome Ice", "Monokrom Buz"),
    category: "Minimal",
    bg: "#0a0a0c",
    bgSecondary: "#151519",
    surface: "rgba(20, 20, 25, 0.88)",
    surfaceCard: "rgba(28, 28, 34, 0.8)",
    border: "rgba(228, 228, 231, 0.2)",
    primary: "#f4f4f5",
    secondary: "#a1a1aa",
    glowA: "#71717a",
    glowB: "#3f3f46",
  },

  // Warm & Luxury (4)
  {
    id: "royal-burgundy",
    name: tx("Royal Burgundy", "Kraliyet Bordo"),
    category: "Warm",
    bg: "#14060c",
    bgSecondary: "#260b16",
    surface: "rgba(34, 10, 20, 0.88)",
    surfaceCard: "rgba(46, 14, 27, 0.8)",
    border: "rgba(251, 113, 133, 0.25)",
    primary: "#fb7185",
    secondary: "#fde047",
    glowA: "#be123c",
    glowB: "#d97706",
  },
  {
    id: "copper-espresso",
    name: tx("Copper Espresso", "Bakır Espresso"),
    category: "Warm",
    bg: "#120c08",
    bgSecondary: "#221710",
    surface: "rgba(31, 21, 15, 0.88)",
    surfaceCard: "rgba(41, 28, 20, 0.8)",
    border: "rgba(253, 186, 116, 0.24)",
    primary: "#fdba74",
    secondary: "#fbbf24",
    glowA: "#c2410c",
    glowB: "#b45309",
  },
  {
    id: "champagne-dusk",
    name: tx("Champagne Dawn", "Şampanya Şafağı"),
    category: "Warm",
    bg: "#110e16",
    bgSecondary: "#201a29",
    surface: "rgba(29, 24, 38, 0.88)",
    surfaceCard: "rgba(38, 31, 50, 0.8)",
    border: "rgba(253, 230, 138, 0.24)",
    primary: "#fde68a",
    secondary: "#f9a8d4",
    glowA: "#d97706",
    glowB: "#9333ea",
  },
  {
    id: "sunset-terracotta",
    name: tx("Sunset Terracotta", "Gün Batımı Terracotta"),
    category: "Warm",
    bg: "#150908",
    bgSecondary: "#291210",
    surface: "rgba(38, 17, 15, 0.88)",
    surfaceCard: "rgba(50, 22, 19, 0.8)",
    border: "rgba(248, 113, 113, 0.26)",
    primary: "#f87171",
    secondary: "#fb923c",
    glowA: "#dc2626",
    glowB: "#ea580c",
  },
];

// 28 Base Themes + 28 Pure #000000 AMOLED Twins = 56 Selectable Themes!
export const ALL_THEMES: ThemeDefinition[] = BASE_THEMES.flatMap((base) => {
  const normal: ThemeDefinition = {
    ...base,
    baseId: base.id,
    isAmoled: false,
  };
  const amoled: ThemeDefinition = {
    ...base,
    id: `${base.id}-amoled`,
    baseId: base.id,
    name: `${base.name} AMOLED`,
    isAmoled: true,
    bg: "#000000",
    bgSecondary: "#040406",
    surface: "rgba(7, 7, 11, 0.94)",
    surfaceCard: "rgba(12, 12, 18, 0.9)",
    border: base.border.replace(/0\.\d+\)$/, "0.34)"),
  };
  return [normal, amoled];
});

export function resolveTheme(themeId: string, forceAmoled = false): ThemeDefinition {
  const found = ALL_THEMES.find((t) => t.id === themeId) || ALL_THEMES[0];
  if (forceAmoled && !found.isAmoled) {
    return ALL_THEMES.find((t) => t.id === `${found.baseId}-amoled`) || found;
  }
  return found;
}

export function applyThemeToDocument(
  themeId: string,
  forceAmoled = false,
  options?: { cardOpacity?: number; uiRadius?: string; uiDensity?: string }
): ThemeDefinition {
  const theme = resolveTheme(themeId, forceAmoled);
  const root = document.documentElement;
  root.style.setProperty("--tk-bg", theme.bg);
  root.style.setProperty("--tk-bg-2", theme.bgSecondary);
  root.style.setProperty("--tk-sidebar", theme.isAmoled ? "#040406" : theme.bgSecondary);
  const opacity = Math.min(0.98, Math.max(0.4, (options?.cardOpacity ?? 80) / 100));
  root.style.setProperty(
    "--tk-surface",
    theme.isAmoled
      ? `rgba(7, 7, 11, ${Math.min(0.96, opacity + 0.1)})`
      : `color-mix(in srgb, ${theme.bgSecondary} ${Math.round(opacity * 100)}%, transparent)`
  );
  root.style.setProperty(
    "--tk-card",
    theme.isAmoled
      ? `rgba(12, 12, 18, ${opacity})`
      : `color-mix(in srgb, ${theme.bgSecondary} ${Math.round(Math.max(40, opacity * 100 - 10))}%, transparent)`
  );
  root.style.setProperty(
    "--tk-border",
    theme.isAmoled ? "rgba(255, 255, 255, 0.085)" : "rgba(255, 255, 255, 0.08)"
  );
  root.style.setProperty("--tk-border-accent", theme.border);
  root.style.setProperty("--tk-primary", theme.primary);
  root.style.setProperty("--tk-secondary", theme.secondary);
  root.style.setProperty("--tk-glow-a", theme.glowA);
  root.style.setProperty("--tk-glow-b", theme.glowB);

  const radiusVal =
    options?.uiRadius === "sharp" ? "8px" : options?.uiRadius === "soft" ? "20px" : "14px";
  root.style.setProperty("--tk-radius", radiusVal);
  root.dataset.density = options?.uiDensity || "normal";
  return theme;
}
