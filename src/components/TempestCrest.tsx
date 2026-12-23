import React from "react";
import type { AppSettings } from "../types";

export const TempestLogo: React.FC<{ size?: number; className?: string }> = ({
  size = 38,
  className = "",
}) => (
  <svg
    width={size}
    height={size}
    viewBox="0 0 128 128"
    fill="none"
    xmlns="http://www.w3.org/2000/svg"
    className={className}
  >
    <defs>
      <radialGradient id="tkSlime" cx="40%" cy="30%" r="70%">
        <stop offset="0%" stopColor="#a5f3fc" />
        <stop offset="35%" stopColor="#22d3ee" />
        <stop offset="75%" stopColor="#0284c7" />
        <stop offset="100%" stopColor="#1e3a8a" />
      </radialGradient>
      <linearGradient id="tkGold" x1="0%" y1="0%" x2="100%" y2="100%">
        <stop offset="0%" stopColor="#fef08a" />
        <stop offset="50%" stopColor="#fbbf24" />
        <stop offset="100%" stopColor="#d97706" />
      </linearGradient>
    </defs>
    <circle
      cx="64"
      cy="64"
      r="58"
      stroke="url(#tkGold)"
      strokeWidth="2"
      strokeDasharray="6 4"
      strokeOpacity="0.65"
    />
    <rect
      x="28"
      y="28"
      width="72"
      height="72"
      rx="6"
      stroke="url(#tkGold)"
      strokeWidth="1.6"
      strokeOpacity="0.55"
      transform="rotate(45 64 64)"
    />
    <path
      d="M64 24C84 24 102 44 102 66C102 86 89 99 64 99C39 99 26 86 26 66C26 44 44 24 64 24Z"
      fill="url(#tkSlime)"
      stroke="#7dd3fc"
      strokeWidth="2.5"
    />
    <path
      d="M58 31C44 33 34 45 32 59C31 63 36 65 39 60C43 53 50 42 61 38C65 37 63 31 58 31Z"
      fill="white"
      fillOpacity="0.55"
    />
    <path
      d="M55 50L81 65.5C83 66.7 83 69.5 81 70.7L55 86C53 87.2 50.5 85.7 50.5 83.4V52.6C50.5 50.3 53 48.8 55 50Z"
      fill="white"
      stroke="#fbbf24"
      strokeWidth="1.6"
      strokeLinejoin="round"
    />
  </svg>
);

export const MagicCircleRing: React.FC<{ className?: string; size?: number }> = ({
  className = "",
  size = 280,
}) => (
  <svg
    width={size}
    height={size}
    viewBox="0 0 300 300"
    fill="none"
    xmlns="http://www.w3.org/2000/svg"
    className={className}
  >
    <circle
      cx="150"
      cy="150"
      r="142"
      stroke="var(--tk-secondary)"
      strokeWidth="1.2"
      strokeOpacity="0.45"
      strokeDasharray="8 6"
    />
    <circle
      cx="150"
      cy="150"
      r="128"
      stroke="var(--tk-primary)"
      strokeWidth="1.5"
      strokeOpacity="0.5"
    />
    <circle
      cx="150"
      cy="150"
      r="102"
      stroke="var(--tk-secondary)"
      strokeWidth="1"
      strokeOpacity="0.35"
    />
    <rect
      x="62"
      y="62"
      width="176"
      height="176"
      rx="6"
      stroke="var(--tk-primary)"
      strokeWidth="1.2"
      strokeOpacity="0.4"
    />
    <rect
      x="62"
      y="62"
      width="176"
      height="176"
      rx="6"
      stroke="var(--tk-secondary)"
      strokeWidth="1.2"
      strokeOpacity="0.45"
      transform="rotate(45 150 150)"
    />
    <polygon
      points="150,24 260,214 40,214"
      stroke="var(--tk-primary)"
      strokeWidth="1"
      strokeOpacity="0.3"
    />
    <polygon
      points="150,276 260,86 40,86"
      stroke="var(--tk-secondary)"
      strokeWidth="1"
      strokeOpacity="0.3"
    />
    {[0, 45, 90, 135, 180, 225, 270, 315].map((deg) => {
      const rad = (deg * Math.PI) / 180;
      const x = 150 + Math.cos(rad) * 128;
      const y = 150 + Math.sin(rad) * 128;
      return (
        <circle
          key={deg}
          cx={x}
          cy={y}
          r="3.2"
          fill="var(--tk-secondary)"
          fillOpacity="0.8"
        />
      );
    })}
  </svg>
);

/**
 * Default Built-in Tensura Artwork Wallpaper (Jura Tempest Night Sky + Rimuru Slime Silhouette + Ciel Astral Seal)
 */
const TensuraArtworkWallpaper: React.FC<{ dim: number; blur: number }> = ({ dim, blur }) => (
  <div className="pointer-events-none fixed inset-0 z-0 overflow-hidden bg-[#040914]">
    <svg
      viewBox="0 0 1920 1080"
      preserveAspectRatio="xMidYMid slice"
      className="w-full h-full object-cover"
      style={{ filter: blur > 0 ? `blur(${Math.min(12, blur * 0.5)}px)` : undefined }}
    >
      <defs>
        <radialGradient id="tensuraSky" cx="68%" cy="28%" r="75%">
          <stop offset="0%" stopColor="#0f3460" />
          <stop offset="42%" stopColor="#071a34" />
          <stop offset="100%" stopColor="#030712" />
        </radialGradient>
        <radialGradient id="rimuruAura" cx="76%" cy="56%" r="42%">
          <stop offset="0%" stopColor="#00d4ff" stopOpacity="0.45" />
          <stop offset="45%" stopColor="#0284c7" stopOpacity="0.18" />
          <stop offset="100%" stopColor="#0284c7" stopOpacity="0" />
        </radialGradient>
        <radialGradient id="cielGoldAura" cx="24%" cy="22%" r="38%">
          <stop offset="0%" stopColor="#fbbf24" stopOpacity="0.22" />
          <stop offset="55%" stopColor="#7c3aed" stopOpacity="0.12" />
          <stop offset="100%" stopColor="#000000" stopOpacity="0" />
        </radialGradient>
        <radialGradient id="slimeCoreArt" cx="42%" cy="35%" r="65%">
          <stop offset="0%" stopColor="#cffafe" stopOpacity="0.85" />
          <stop offset="38%" stopColor="#22d3ee" stopOpacity="0.58" />
          <stop offset="82%" stopColor="#0284c7" stopOpacity="0.35" />
          <stop offset="100%" stopColor="#1e3a8a" stopOpacity="0.18" />
        </radialGradient>
        <linearGradient id="tempestWave" x1="0%" y1="0%" x2="100%" y2="0%">
          <stop offset="0%" stopColor="#0284c7" stopOpacity="0.18" />
          <stop offset="50%" stopColor="#22d3ee" stopOpacity="0.28" />
          <stop offset="100%" stopColor="#8b5cf6" stopOpacity="0.14" />
        </linearGradient>
      </defs>

      {/* Deep Jura Tempest Night Sky */}
      <rect width="1920" height="1080" fill="url(#tensuraSky)" />
      <rect width="1920" height="1080" fill="url(#rimuruAura)" />
      <rect width="1920" height="1080" fill="url(#cielGoldAura)" />

      {/* Distant Tempest Mountain Silhouette */}
      <path
        d="M0 860 L260 720 L510 810 L820 660 L1140 790 L1460 675 L1720 760 L1920 690 L1920 1080 L0 1080 Z"
        fill="#050d1c"
        fillOpacity="0.72"
      />
      {/* Luminous Magicule Lake Horizon Wave */}
      <path
        d="M0 915 C320 860, 620 960, 960 900 C1300 840, 1600 940, 1920 885 L1920 1080 L0 1080 Z"
        fill="url(#tempestWave)"
      />

      {/* Giant Ciel Astral Magic Circle Crest (Top-Right) */}
      <g transform="translate(1450, 440)" opacity="0.28">
        <circle r="310" fill="none" stroke="#fbbf24" strokeWidth="2" strokeDasharray="14 10" />
        <circle r="275" fill="none" stroke="#22d3ee" strokeWidth="2.5" />
        <circle r="215" fill="none" stroke="#fbbf24" strokeWidth="1.5" />
        <rect x="-195" y="-195" width="390" height="390" fill="none" stroke="#38bdf8" strokeWidth="1.8" />
        <rect
          x="-195"
          y="-195"
          width="390"
          height="390"
          fill="none"
          stroke="#fbbf24"
          strokeWidth="1.8"
          transform="rotate(45)"
        />
        <polygon points="0,-265 230,132 -230,132" fill="none" stroke="#67e8f9" strokeWidth="1.4" />
        <polygon points="0,265 230,-132 -230,-132" fill="none" stroke="#fde68a" strokeWidth="1.4" />
      </g>

      {/* Stylized Rimuru Slime Silhouette resting peacefully on the lower-right horizon */}
      <g transform="translate(1450, 745)" opacity="0.52">
        <ellipse cx="0" cy="78" rx="185" ry="26" fill="#00d4ff" fillOpacity="0.25" />
        <path
          d="M 0 -92 C 92 -92, 162 -15, 166 56 C 168 104, 108 118, 0 118 C -108 118, -168 104, -166 56 C -162 -15, -92 -92, 0 -92 Z"
          fill="url(#slimeCoreArt)"
          stroke="#7dd3fc"
          strokeWidth="3"
        />
        {/* Rimuru's Iconic Closed-Eye Happy Expression */}
        <path
          d="M -66 28 Q -42 12 -18 28"
          fill="none"
          stroke="#061428"
          strokeWidth="5"
          strokeLinecap="round"
        />
        <path
          d="M 18 28 Q 42 12 66 28"
          fill="none"
          stroke="#061428"
          strokeWidth="5"
          strokeLinecap="round"
        />
        {/* Liquid Gloss */}
        <path
          d="M -28 -68 C -80 -62, -120 -18, -130 30 C -132 42, -112 48, -104 34 C -88 8, -56 -32, -14 -44 C -2 -48, -10 -70, -28 -68 Z"
          fill="#ffffff"
          fillOpacity="0.45"
        />
      </g>

      {/* Floating Starry Magicules */}
      <g fill="#67e8f9">
        <circle cx="240" cy="180" r="2.5" opacity="0.7" />
        <circle cx="420" cy="310" r="1.8" opacity="0.55" />
        <circle cx="690" cy="145" r="3" opacity="0.65" />
        <circle cx="980" cy="240" r="2" opacity="0.5" />
        <circle cx="1180" cy="160" r="2.8" opacity="0.75" />
        <circle cx="1640" cy="190" r="2.2" opacity="0.6" />
        <circle cx="310" cy="540" r="2.2" opacity="0.5" />
        <circle cx="860" cy="490" r="1.8" opacity="0.45" />
      </g>
      <g fill="#fde047">
        <circle cx="540" cy="220" r="2.2" opacity="0.65" />
        <circle cx="1290" cy="310" r="2.5" opacity="0.75" />
        <circle cx="1740" cy="520" r="2" opacity="0.6" />
        <circle cx="190" cy="420" r="1.8" opacity="0.5" />
      </g>
    </svg>
    {/* Dark Readability Overlay */}
    <div
      className="absolute inset-0"
      style={{
        backgroundColor: `rgba(3, 7, 16, ${Math.min(0.88, Math.max(0.2, (dim - 15) / 100))})`,
      }}
    />
  </div>
);

export const AmbientTempestBackdrop: React.FC<{
  settings: AppSettings;
  bgImageUrl?: string;
}> = ({ settings, bgImageUrl }) => {
  if (settings.bgMode === "amoled" || settings.amoledMode) {
    return <div className="pointer-events-none fixed inset-0 z-0 bg-black" />;
  }

  if (settings.bgMode === "solid") {
    return (
      <div
        className="pointer-events-none fixed inset-0 z-0"
        style={{ backgroundColor: settings.bgColor || "#050a14" }}
      />
    );
  }

  if (settings.bgMode === "image" && bgImageUrl) {
    return (
      <div className="pointer-events-none fixed inset-0 z-0 overflow-hidden bg-black">
        <img
          src={bgImageUrl}
          alt=""
          className="w-full h-full object-cover scale-105"
          style={{ filter: `blur(${settings.bgBlur}px)` }}
        />
        <div
          className="absolute inset-0"
          style={{
            backgroundColor: `rgba(0, 0, 0, ${Math.min(0.95, Math.max(0.1, settings.bgDim / 100))})`,
          }}
        />
      </div>
    );
  }

  if (settings.bgMode === "tensura") {
    return <TensuraArtworkWallpaper dim={settings.bgDim} blur={settings.bgBlur} />;
  }

  if (!settings.ambientEffects) return null;

  return (
    <div className="pointer-events-none fixed inset-0 overflow-hidden z-0">
      <div
        className="absolute -top-40 -left-32 w-[480px] h-[480px] rounded-full opacity-[0.11] blur-[120px]"
        style={{ background: "radial-gradient(circle, var(--tk-glow-a) 0%, transparent 72%)" }}
      />
      <div
        className="absolute -bottom-44 -right-32 w-[500px] h-[500px] rounded-full opacity-[0.1] blur-[130px]"
        style={{ background: "radial-gradient(circle, var(--tk-glow-b) 0%, transparent 72%)" }}
      />
      <div className="absolute -right-28 -top-28 opacity-[0.035] magic-spin">
        <MagicCircleRing size={440} />
      </div>
    </div>
  );
};
