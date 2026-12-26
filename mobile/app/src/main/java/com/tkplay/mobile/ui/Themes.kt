package com.tkplay.mobile.ui

import com.tkplay.mobile.data.tx

/** The same colors as src/themes.ts of the desktop. */
class ThemeSeed(
    val id: String, val name: String, val category: String,
    val bg: Long, val bg2: Long, val primary: Long, val secondary: Long, val glowA: Long, val glowB: Long,
)

val THEMES get() = listOf(
    ThemeSeed("ciel-tempest", "Ciel", "Tensura", 0xFF050A14, 0xFF09152B, 0xFF22D3EE, 0xFFFBBF24, 0xFF00D4FF, 0xFF8B5CF6),
    ThemeSeed("rimuru-slime", "Rimuru Slime", "Tensura", 0xFF04111D, 0xFF082038, 0xFF38BDF8, 0xFFA5F3FC, 0xFF0EA5E9, 0xFF22D3EE),
    ThemeSeed("veldora-storm", tx("Veldora Storm", "Veldora Fırtına"), "Tensura", 0xFF080614, 0xFF140F2D, 0xFFA78BFA, 0xFF38BDF8, 0xFF7C3AED, 0xFF06B6D4),
    ThemeSeed("milim-crimson", "Milim Nava", "Tensura", 0xFF13060D, 0xFF240A18, 0xFFFB7185, 0xFFFACC15, 0xFFE11D48, 0xFFF59E0B),
    ThemeSeed("diablo-noir", "Diablo Noir", "Tensura", 0xFF09070B, 0xFF18111C, 0xFFF59E0B, 0xFFF43F5E, 0xFFD97706, 0xFFBE123C),
    ThemeSeed("shion-violet", tx("Shion Purple", "Shion Moru"), "Tensura", 0xFF0F071A, 0xFF1C0E30, 0xFFC084FC, 0xFFF472B6, 0xFF9333EA, 0xFFEC4899),
    ThemeSeed("hinata-prism", tx("Hinata Prism", "Hinata Prizma"), "Tensura", 0xFF090E1C, 0xFF121B33, 0xFFE2E8F0, 0xFF38BDF8, 0xFF60A5FA, 0xFFF8FAFC),
    ThemeSeed("cyber-cyan", tx("Cyber Cyan", "Siber Camgöbeği"), "Neon", 0xFF040D14, 0xFF071B29, 0xFF06B6D4, 0xFF2DD4BF, 0xFF00F5D4, 0xFF0284C7),
    ThemeSeed("synthwave-sunset", "Synthwave 2077", "Neon", 0xFF12061C, 0xFF230A36, 0xFFF472B6, 0xFF22D3EE, 0xFFEC4899, 0xFF06B6D4),
    ThemeSeed("matrix-emerald", tx("Matrix Emerald", "Matrix Zümrüt"), "Neon", 0xFF03110B, 0xFF062115, 0xFF10B981, 0xFFA3E635, 0xFF059669, 0xFF84CC16),
    ThemeSeed("plasma-magenta", tx("Plasma Fuchsia", "Plazma Fuşya"), "Neon", 0xFF140514, 0xFF260926, 0xFFE879F9, 0xFF38BDF8, 0xFFD946EF, 0xFF6366F1),
    ThemeSeed("electric-cobalt", tx("Electric Cobalt", "Elektrik Kobalt"), "Neon", 0xFF050B1F, 0xFF0B163B, 0xFF60A5FA, 0xFF34D399, 0xFF2563EB, 0xFF14B8A6),
    ThemeSeed("laser-amber", tx("Laser Amber", "Lazer Kehribar"), "Neon", 0xFF120C04, 0xFF241807, 0xFFFBBF24, 0xFFFB923C, 0xFFF59E0B, 0xFFEA580C),
    ThemeSeed("deep-abyss", tx("Deep Ocean", "Derin Okyanus"), tx("Nature", "Doğa"), 0xFF030B14, 0xFF071829, 0xFF0EA5E9, 0xFF2DD4BF, 0xFF0369A1, 0xFF0D9488),
    ThemeSeed("aurora-borealis", tx("Northern Lights", "Kuzey Işıkları"), tx("Nature", "Doğa"), 0xFF041214, 0xFF082426, 0xFF2DD4BF, 0xFF818CF8, 0xFF14B8A6, 0xFF6366F1),
    ThemeSeed("sakura-night", tx("Night Sakura", "Gece Sakurası"), tx("Nature", "Doğa"), 0xFF130812, 0xFF240F22, 0xFFF9A8D4, 0xFFFBBF24, 0xFFEC4899, 0xFFA855F7),
    ThemeSeed("nebula-indigo", tx("Cosmic Nebula", "Kozmik Nebula"), tx("Nature", "Doğa"), 0xFF07081A, 0xFF101233, 0xFF818CF8, 0xFF38BDF8, 0xFF4F46E5, 0xFF0284C7),
    ThemeSeed("forest-moss", tx("Forest Moss", "Orman Yosunu"), tx("Nature", "Doğa"), 0xFF071009, 0xFF0E2012, 0xFF4ADE80, 0xFFA3E635, 0xFF16A34A, 0xFF65A30D),
    ThemeSeed("volcanic-ember", tx("Volcanic Ember", "Volkanik Köz"), tx("Nature", "Doğa"), 0xFF140705, 0xFF260D09, 0xFFFB923C, 0xFFF87171, 0xFFEA580C, 0xFFDC2626),
    ThemeSeed("obsidian-slate", tx("Obsidian Slate", "Obsidyen Arduvaz"), "Minimal", 0xFF090D14, 0xFF111824, 0xFF38BDF8, 0xFFCBD5E1, 0xFF475569, 0xFF0EA5E9),
    ThemeSeed("nordic-frost", tx("Arctic Glacier", "Kuzey Buzulu"), "Minimal", 0xFF0A1118, 0xFF131F2B, 0xFF7DD3FC, 0xFF5EEAD4, 0xFF0284C7, 0xFF0F766E),
    ThemeSeed("graphite-gold", tx("Graphite & Gold", "Grafit & Altın"), "Minimal", 0xFF0C0C0F, 0xFF17171C, 0xFFFACC15, 0xFFE2E8F0, 0xFFCA8A04, 0xFF52525B),
    ThemeSeed("midnight-sapphire", tx("Night Sapphire", "Gece Safiri"), "Minimal", 0xFF060B18, 0xFF0D162E, 0xFF60A5FA, 0xFF93C5FD, 0xFF1D4ED8, 0xFF0284C7),
    ThemeSeed("monochrome-ice", tx("Monochrome Ice", "Monokrom Buz"), "Minimal", 0xFF0A0A0C, 0xFF151519, 0xFFF4F4F5, 0xFFA1A1AA, 0xFF71717A, 0xFF3F3F46),
    ThemeSeed("royal-burgundy", tx("Royal Burgundy", "Kraliyet Bordo"), tx("Warm", "Sıcak"), 0xFF14060C, 0xFF260B16, 0xFFFB7185, 0xFFFDE047, 0xFFBE123C, 0xFFD97706),
    ThemeSeed("copper-espresso", tx("Copper Espresso", "Bakır Espresso"), tx("Warm", "Sıcak"), 0xFF120C08, 0xFF221710, 0xFFFDBA74, 0xFFFBBF24, 0xFFC2410C, 0xFFB45309),
    ThemeSeed("champagne-dusk", tx("Champagne Dawn", "Şampanya Şafağı"), tx("Warm", "Sıcak"), 0xFF110E16, 0xFF201A29, 0xFFFDE68A, 0xFFF9A8D4, 0xFFD97706, 0xFF9333EA),
    ThemeSeed("sunset-terracotta", tx("Sunset Terracotta", "Gün Batımı Terracotta"), tx("Warm", "Sıcak"), 0xFF150908, 0xFF291210, 0xFFF87171, 0xFFFB923C, 0xFFDC2626, 0xFFEA580C),
)
