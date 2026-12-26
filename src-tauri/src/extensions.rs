use crate::i18n::pick;
use crate::models::BrowserExtension;
use chrono::Utc;
use std::path::Path;
use uuid::Uuid;

const AD_DOMAINS: &[&str] = &[
    "doubleclick.net",
    "googlesyndication.com",
    "googleadservices.com",
    "adservice.google.com",
    "pagead2.googlesyndication.com",
    "tpc.googlesyndication.com",
    "ads.youtube.com",
    "adclick.g.doubleclick.net",
    "static.doubleclick.net",
    "m.doubleclick.net",
    "mediavisor.doubleclick.net",
    "google-analytics.com",
    "googletagmanager.com",
    "adnxs.com",
    "taboola.com",
    "outbrain.com",
    "criteo.com",
    "criteo.net",
    "pubmatic.com",
    "rubiconproject.com",
    "openx.net",
    "casalemedia.com",
    "advertising.com",
    "adsystem.com",
    "amazon-adsystem.com",
    "moatads.com",
    "scorecardresearch.com",
    "quantserve.com",
    "zedo.com",
    "popads.net",
    "popcash.net",
    "propellerads.com",
    "adsterra.com",
    "exoclick.com",
    "juicyads.com",
    "mgid.com",
    "revcontent.com",
    "bidvertiser.com",
    "adroll.com",
    "adsrvr.org",
    "smartadserver.com",
    "yieldmo.com",
    "sharethrough.com",
    "33across.com",
    "contextweb.com",
    "lijit.com",
    "spotxchange.com",
    "teads.tv",
    "aniview.com",
    "track.adform.net",
    "adform.net",
    "hotjar.com",
    "clarity.ms",
    "connect.facebook.net",
    "pixel.facebook.com",
    "ads.tiktok.com",
    "analytics.tiktok.com",
    "ads.twitter.com",
    "ads-api.twitter.com",
];

pub fn is_ad_domain(host: &str) -> bool {
    let lower = host.to_ascii_lowercase();
    AD_DOMAINS
        .iter()
        .any(|d| lower == *d || lower.ends_with(&format!(".{d}")))
}

const CIEL_DOWNLOADER_JS: &str = r#"
(function() {
  if (window.__TKPLAY_CIEL_DL_INJECTED__) return;
  window.__TKPLAY_CIEL_DL_INJECTED__ = true;

  // Never mount or sniff on extension stores, search engines, or normal file-host/doc portals
  const NON_MEDIA_HOST_RE = /(^|\.)(chromewebstore\.google\.com|chrome\.google\.com|addons\.mozilla\.org|microsoftedge\.microsoft\.com|greasyfork\.org|openuserjs\.org|github\.com|google\.com|duckduckgo\.com|bing\.com|mail\.google\.com|drive\.google\.com|docs\.google\.com)$/i;
  if (NON_MEDIA_HOST_RE.test(location.hostname || '')) return;

  function tx(en, tr) { return __TK_TURKISH__ ? tr : en; }

  // Universal Media Sniffer (runs in top frame AND nested video player iframes!)
  const MEDIA_URL_RE = /\.(m3u8|mpd|mp4|webm|mkv|mov|mp3|m4a|opus|ogg|flac)(\?|#|$)/i;
  const SKIP_RE = /(googlevideo\.com|doubleclick\.net|googlesyndication\.com|\/seg-\d+|\.ts(\?|$)|\.m4s(\?|$)|preview_sprite|storyboard)/i;

  function looksLikeMediaUrl(raw) {
    if (!raw || typeof raw !== 'string') return false;
    if (!raw.startsWith('http://') && !raw.startsWith('https://')) return false;
    if (SKIP_RE.test(raw)) return false;
    if (MEDIA_URL_RE.test(raw)) return true;
    const low = raw.toLowerCase();
    if (low.includes('fbcdn.net') && (low.includes('/v/') || low.includes('video'))) return true;
    if (low.includes('video.twimg.com') || low.includes('v.redd.it')) return true;
    return false;
  }

  function mediaPriority(u) {
    const low = u.toLowerCase();
    if (low.includes('.m3u8')) return 100;
    if (low.includes('.mpd')) return 90;
    if (low.includes('.mp4')) return 80;
    if (low.includes('.webm')) return 70;
    if (low.includes('.mp3') || low.includes('.m4a')) return 60;
    return 40;
  }

  const sniffedMap = new Map();

  function recordSniffed(url, referer) {
    if (!looksLikeMediaUrl(url)) return;
    if (window !== window.top) {
      try {
        window.top.postMessage({ __tkplaySniffed: true, url: url, referer: referer || window.location.href }, '*');
      } catch(_) {}
      return;
    }
    if (!sniffedMap.has(url)) {
      sniffedMap.set(url, { url: url, referer: referer || window.location.href, score: mediaPriority(url), ts: Date.now() });
      if (sniffedMap.size > 16) {
        const firstKey = sniffedMap.keys().next().value;
        sniffedMap.delete(firstKey);
      }
      if (typeof window.__tkRefreshCielBadge === 'function') {
        window.__tkRefreshCielBadge();
      }
    }
  }

  // Hook fetch & XHR passively to catch HLS/DASH/MP4 streams on ANY site
  try {
    const origFetch = window.fetch;
    if (typeof origFetch === 'function') {
      window.fetch = function(input) {
        try {
          const u = typeof input === 'string' ? input : (input && input.url ? input.url : '');
          if (looksLikeMediaUrl(u)) recordSniffed(u, window.location.href);
        } catch(_) {}
        return origFetch.apply(this, arguments);
      };
    }
  } catch(_) {}

  try {
    const origOpen = XMLHttpRequest.prototype.open;
    XMLHttpRequest.prototype.open = function(method, url) {
      try {
        if (typeof url === 'string' && looksLikeMediaUrl(url)) {
          recordSniffed(url, window.location.href);
        }
      } catch(_) {}
      return origOpen.apply(this, arguments);
    };
  } catch(_) {}

  function scanDomMediaElements() {
    try {
      const els = document.querySelectorAll('video, audio, video source, audio source');
      for (const el of els) {
        const candidates = [el.currentSrc, el.src, el.getAttribute && el.getAttribute('src')];
        for (const c of candidates) {
          if (c && looksLikeMediaUrl(c)) {
            recordSniffed(c, window.location.href);
          }
        }
      }
    } catch(_) {}
  }

  setInterval(scanDomMediaElements, 1800);

  // Stop here for iframes — only the top window mounts the visible Ciel Dock!
  if (window !== window.top) return;

  window.addEventListener('message', function(ev) {
    if (ev && ev.data && ev.data.__tkplaySniffed && ev.data.url) {
      recordSniffed(ev.data.url, ev.data.referer || window.location.href);
    }
  });

  function getBestSniffed() {
    const list = Array.from(sniffedMap.values());
    if (list.length === 0) return null;
    list.sort(function(a, b) {
      if (b.score !== a.score) return b.score - a.score;
      return b.ts - a.ts;
    });
    return list[0];
  }

  function detectKind(href) {
    const u = (href || '').toLowerCase();
    if (/^https:\/\/(open\.spotify\.com|(www\.)?deezer\.com|music\.apple\.com|(www\.|listen\.)?tidal\.com)\//.test(u)) {
      if (/\/(track|song)\/|[?&]i=\d/.test(u)) return { kind: 'video', label: tx('Song (from YouTube)', 'Şarkı (YouTube\'dan)') };
      if (/\/(playlist|album|artist)\//.test(u)) return { kind: 'playlist', label: tx('Playlist (from YouTube)', 'Liste (YouTube\'dan)') };
      return { kind: 'page', label: tx('Open a song or playlist', 'Bir şarkı ya da liste aç') };
    }
    if ((u.includes('/playlist') && u.includes('list=')) || u.includes('/sets/') || u.includes('/album/')) {
      return { kind: 'playlist', label: tx('Playlist', 'Oynatma Listesi') };
    }
    if (u.includes('youtube.com/watch') && u.includes('list=')) {
      return { kind: 'video_in_list', label: tx('Video + Playlist', 'Video + Liste') };
    }
    if (u.includes('youtube.com/watch') || u.includes('youtube.com/shorts/') || u.includes('youtu.be/') || u.includes('music.youtube.com/watch')) {
      return { kind: 'video', label: tx('Video / Music', 'Video / Müzik') };
    }
    if (u.includes('tiktok.com/') && (u.includes('/video/') || u.includes('/photo/'))) {
      return { kind: 'video', label: tx('TikTok Media', 'TikTok Medya') };
    }
    if (u.includes('instagram.com/') && (u.includes('/reel/') || u.includes('/p/') || u.includes('/tv/'))) {
      return { kind: 'video', label: 'Instagram Reel' };
    }
    if (u.includes('soundcloud.com/') && u.split('/').filter(Boolean).length >= 4) {
      return { kind: 'video', label: tx('SoundCloud Track', 'SoundCloud Parça') };
    }
    if (u.includes('facebook.com/') || u.includes('fb.watch/') || u.includes('x.com/') || u.includes('twitter.com/') || u.includes('vimeo.com/') || u.includes('dailymotion.com/') || u.includes('twitch.tv/') || u.includes('reddit.com/')) {
      return { kind: 'video', label: tx('Media Page', 'Medya Sayfası') };
    }
    if (sniffedMap.size > 0) {
      return { kind: 'sniffed', label: sniffedMap.size + tx(' Streams Found', ' Akış Yakalandı') };
    }
    return { kind: 'page', label: tx('This Page', 'Bu Sayfa') };
  }

  function getBestMediaUrl() {
    const href = window.location.href || '';
    try {
      if (location.hostname.includes('music.youtube.com') && !href.includes('watch?v=') && !href.includes('list=')) {
        const link =
          document.querySelector('ytmusic-player-bar a[href*="watch?v="]') ||
          document.querySelector('a.ytp-title-link[href*="watch?v="]') ||
          document.querySelector('#movie_player a[href*="watch?v="]');
        if (link && link.href) return link.href;
      }
    } catch(_) {}
    return href;
  }

  function triggerAction(action, targetUrl, refererUrl) {
    const currentUrl = targetUrl || getBestMediaUrl();
    let dest = 'https://tkplay.internal/action?type=' + encodeURIComponent(action) + '&url=' + encodeURIComponent(currentUrl);
    if (refererUrl) {
      dest += '&referer=' + encodeURIComponent(refererUrl);
    }
    window.location.href = dest;
  }

  function injectYouTubeActionButton() {
    if (!location.hostname.includes('youtube.com')) return;
    if (!location.pathname.startsWith('/watch')) return;
    const container =
      document.querySelector('#top-level-buttons-computed') ||
      document.querySelector('ytd-watch-metadata #actions #menu-container') ||
      document.querySelector('#actions-inner #top-level-buttons-computed');
    if (!container || document.getElementById('tkplay-yt-inline-btn')) return;

    const btn = document.createElement('button');
    btn.id = 'tkplay-yt-inline-btn';
    btn.type = 'button';
    btn.textContent = tx('⬇ Ciel Download', '⬇ Ciel İndir');
    btn.title = tx('Download with TKPlay Ciel (Quality / Ratio / Subtitles)', 'TKPlay Ciel ile indir (Kalite / Oran / Altyazı)');
    btn.style.cssText = [
      'display:inline-flex',
      'align-items:center',
      'gap:6px',
      'height:36px',
      'padding:0 14px',
      'margin-left:8px',
      'border-radius:18px',
      'border:1px solid rgba(56,189,248,0.65)',
      'background:linear-gradient(135deg,#0891b2,#0284c7)',
      'color:#ffffff',
      'font-size:13px',
      'font-weight:700',
      'cursor:pointer',
      'white-space:nowrap',
      'box-shadow:0 4px 14px rgba(6,182,212,0.35)'
    ].join(';');
    btn.onclick = function(e) {
      e.preventDefault();
      e.stopPropagation();
      triggerAction('inspect');
    };
    container.appendChild(btn);
  }

  function mountCielDock() {
    if (!document.body || document.getElementById('tkplay-ciel-dock')) return;

    const host = document.createElement('div');
    host.id = 'tkplay-ciel-dock';
    host.style.cssText = [
      'position:fixed',
      'right:18px',
      'bottom:18px',
      'z-index:2147483647',
      'font-family:system-ui,-apple-system,Segoe UI,sans-serif',
      'display:flex',
      'flex-direction:column',
      'align-items:flex-end',
      'gap:8px',
      'pointer-events:auto'
    ].join(';');

    const panel = document.createElement('div');
    panel.style.cssText = [
      'display:none',
      'flex-direction:column',
      'gap:6px',
      'padding:10px',
      'min-width:265px',
      'border-radius:18px',
      'background:linear-gradient(145deg,rgba(8,18,36,0.96),rgba(5,11,24,0.98))',
      'border:1px solid rgba(34,211,238,0.45)',
      'box-shadow:0 18px 42px rgba(0,0,0,0.72),0 0 24px rgba(0,212,255,0.25)',
      'backdrop-filter:blur(16px)',
      'color:#f1f5f9'
    ].join(';');

    const header = document.createElement('div');
    header.style.cssText = 'display:flex;align-items:center;justify-content:space-between;padding:2px 4px 6px;border-bottom:1px solid rgba(56,189,248,0.2);font-size:11px;font-weight:700;color:#fde68a;letter-spacing:0.04em;';
    // Don't use innerHTML: sites like YouTube (Trusted Types) block it and the button never shows up.
    const headTitle = document.createElement('span');
    headTitle.textContent = tx('« CIEL EXTENSION »', '« CIEL EKLENTİSİ »');
    const headKind = document.createElement('span');
    headKind.id = 'tkplay-ciel-kind';
    headKind.textContent = tx('Ready', 'Hazır');
    headKind.style.cssText = 'color:#67e8f9;font-weight:600;';
    header.append(headTitle, headKind);
    panel.appendChild(header);

    function makeBtn(text, bg, border, color, onClickFn) {
      const b = document.createElement('button');
      b.type = 'button';
      b.textContent = text;
      b.style.cssText = [
        'width:100%',
        'padding:9px 12px',
        'border-radius:12px',
        'border:1px solid ' + border,
        'background:' + bg,
        'color:' + color,
        'font-size:12px',
        'font-weight:700',
        'cursor:pointer',
        'text-align:left',
        'transition:transform .15s ease,filter .15s ease'
      ].join(';');
      b.onmouseenter = function() { b.style.filter = 'brightness(1.15)'; };
      b.onmouseleave = function() { b.style.filter = 'none'; };
      b.onclick = function(e) {
        e.preventDefault();
        e.stopPropagation();
        panel.style.display = 'none';
        onClickFn();
      };
      return b;
    }

    const btnInspect = makeBtn(tx('⬇ Send Page to Downloader (Quality/Subtitles)', '⬇ Sayfayı İndiriciye Gönder (Kalite/Altyazı)'), 'linear-gradient(135deg,#06b6d4,#0284c7)', 'rgba(103,232,249,0.55)', '#ffffff', function() {
      triggerAction('inspect');
    });
    const btnSniffed = makeBtn(tx('🎯 Download the Found Video (Direct Stream)', '🎯 Yakalanan Videoyu İndir (Doğrudan Akış)'), 'linear-gradient(135deg,#10b981,#059669)', 'rgba(110,231,183,0.55)', '#ffffff', function() {
      const best = getBestSniffed();
      if (best) triggerAction('inspect', best.url, best.referer);
      else triggerAction('inspect');
    });
    const btnQuickMp3 = makeBtn(tx('🎵 Quick MP3 (320 kbps)', '🎵 Hızlı MP3 (320 kbps) İndir'), 'rgba(34,211,238,0.16)', 'rgba(34,211,238,0.38)', '#cffafe', function() {
      triggerAction('quick_audio');
    });
    const btnPlaylist = makeBtn(tx('📑 Send Playlist to Downloader', '📑 Oynatma Listesini İndiriciye Gönder'), 'rgba(251,191,36,0.18)', 'rgba(251,191,36,0.5)', '#fef3c7', function() {
      triggerAction('playlist');
    });
    const btnSavePlaylist = makeBtn(tx('⭐ Save Playlist (Listen Without Downloading)', '⭐ Oynatma Listesini Kaydet (İndirmeden Dinle)'), 'rgba(16,185,129,0.2)', 'rgba(52,211,153,0.48)', '#d1fae5', function() {
      triggerAction('save_playlist');
    });
    const btnStream = makeBtn(tx('▶ Open in TKPlay Player', '▶ TKPlay Oynatıcıda Aç'), 'rgba(139,92,246,0.2)', 'rgba(167,139,250,0.45)', '#ede9fe', function() {
      triggerAction('stream');
    });

    panel.appendChild(btnInspect);
    panel.appendChild(btnSniffed);
    panel.appendChild(btnQuickMp3);
    panel.appendChild(btnPlaylist);
    panel.appendChild(btnSavePlaylist);
    panel.appendChild(btnStream);

    const row = document.createElement('div');
    row.style.cssText = 'display:flex;align-items:center;gap:8px;';

    const mainFab = document.createElement('button');
    mainFab.type = 'button';
    mainFab.style.cssText = [
      'display:flex',
      'align-items:center',
      'gap:8px',
      'padding:10px 16px',
      'border-radius:9999px',
      'border:1.5px solid rgba(251,191,36,0.75)',
      'background:linear-gradient(135deg,#0891b2 0%,#0284c7 55%,#1d4ed8 100%)',
      'color:#ffffff',
      'font-size:12.5px',
      'font-weight:800',
      'cursor:pointer',
      'box-shadow:0 10px 28px rgba(0,212,255,0.48),0 0 0 3px rgba(6,182,212,0.16)',
      'transition:transform .18s ease'
    ].join(';');
    const fabIcon = document.createElement('span');
    fabIcon.textContent = '⬇';
    fabIcon.style.cssText = 'font-size:14px;';
    const fabLabel = document.createElement('span');
    fabLabel.id = 'tkplay-fab-text';
    fabLabel.textContent = tx('Ciel · Download', 'Ciel · İndir');
    mainFab.append(fabIcon, fabLabel);
    mainFab.onmouseenter = function() { mainFab.style.transform = 'scale(1.04)'; };
    mainFab.onmouseleave = function() { mainFab.style.transform = 'scale(1)'; };
    mainFab.onclick = function(e) {
      e.preventDefault();
      e.stopPropagation();
      panel.style.display = panel.style.display === 'flex' ? 'none' : 'flex';
    };

    const quickTrigger = document.createElement('button');
    quickTrigger.type = 'button';
    quickTrigger.title = tx('Send Straight to Downloader', 'Doğrudan İndiriciye Gönder');
    quickTrigger.textContent = '⚡';
    quickTrigger.style.cssText = [
      'width:38px',
      'height:38px',
      'border-radius:9999px',
      'border:1.5px solid rgba(251,191,36,0.7)',
      'background:rgba(10,20,38,0.92)',
      'color:#fde047',
      'font-size:15px',
      'cursor:pointer',
      'box-shadow:0 8px 22px rgba(0,0,0,0.6)'
    ].join(';');
    quickTrigger.onclick = function(e) {
      e.preventDefault();
      e.stopPropagation();
      const info = detectKind(window.location.href);
      if (info.kind === 'sniffed') {
        const best = getBestSniffed();
        if (best) {
          triggerAction('inspect', best.url, best.referer);
          return;
        }
      }
      triggerAction(info.kind === 'playlist' ? 'playlist' : 'inspect');
    };

    row.appendChild(quickTrigger);
    row.appendChild(mainFab);
    host.appendChild(panel);
    host.appendChild(row);
    document.body.appendChild(host);

    function refreshBadge() {
      const info = detectKind(window.location.href);
      const kindEl = document.getElementById('tkplay-ciel-kind');
      const fabText = document.getElementById('tkplay-fab-text');
      if (kindEl) kindEl.textContent = info.label;
      if (fabText) {
        if (info.kind === 'playlist') fabText.textContent = tx('Ciel · Download Playlist', 'Ciel · Listeyi İndir');
        else if (info.kind === 'video_in_list') fabText.textContent = tx('Ciel · Video / Playlist', 'Ciel · Video / Liste');
        else if (sniffedMap.size > 0 && !location.hostname.includes('youtube.com')) {
          fabText.textContent = tx('Ciel · Download (', 'Ciel · İndir (') + sniffedMap.size + ')';
        } else {
          fabText.textContent = tx('Ciel · Download', 'Ciel · İndir');
        }
      }
      const isListCapable = info.kind === 'playlist' || info.kind === 'video_in_list' || window.location.href.includes('youtube.com/@') || window.location.href.includes('soundcloud.com');
      btnPlaylist.style.display = isListCapable ? 'block' : 'none';
      btnSavePlaylist.style.display = isListCapable ? 'block' : 'none';
      btnSniffed.style.display = sniffedMap.size > 0 ? 'block' : 'none';
      injectYouTubeActionButton();
    }

    window.__tkRefreshCielBadge = refreshBadge;
    refreshBadge();
    if (window.__tkCielTimer) return; // Don't start a second timer when the button is added again.
    let lastHref = window.location.href;
    window.__tkCielTimer = setInterval(function() {
      if (!document.getElementById('tkplay-ciel-dock')) {
        mountCielDock();
      }
      injectYouTubeActionButton();
      if (window.location.href !== lastHref) {
        lastHref = window.location.href;
        sniffedMap.clear();
        refreshBadge();
      }
    }, 900);
  }

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', mountCielDock);
  } else {
    mountCielDock();
  }
})();
"#;

const CIEL_ADSHIELD_CSS: &str = r#"
/* YouTube Ads & Promotions */
ytd-ad-slot-renderer,
ytd-in-feed-ad-layout-renderer,
ytd-display-ad-renderer,
ytd-promoted-sparkles-web-renderer,
ytd-promoted-sparkles-text-search-renderer,
ytd-promoted-video-renderer,
ytd-compact-promoted-video-renderer,
ytd-banner-promo-renderer,
ytd-statement-banner-renderer,
ytd-video-masthead-ad-v3-renderer,
ytd-primetime-promo-renderer,
ytd-mealbar-promo-renderer,
ytd-companion-slot-renderer,
#masthead-ad,
#player-ads,
.ytp-ad-overlay-container,
.ytp-ad-text-overlay,
.ytp-ad-module .ytp-ad-overlay-slot,
.ytd-merch-shelf-renderer,
ytd-enforcement-message-view-model,
/* General Web Ads */
ins.adsbygoogle,
iframe[src*="doubleclick.net"],
iframe[src*="googlesyndication.com"],
iframe[src*="adservice.google"],
iframe[src*="amazon-adsystem.com"],
iframe[src*="taboola.com"],
iframe[src*="outbrain.com"],
[id^="google_ads_iframe"],
[class*="sponsored-ad"],
.ad-banner,
.ad-container,
.adsbox {
  display: none !important;
  visibility: hidden !important;
  opacity: 0 !important;
  pointer-events: none !important;
  height: 0 !important;
  min-height: 0 !important;
}
"#;

const CIEL_ADSHIELD_JS: &str = r#"
(function() {
  if (window.__TKPLAY_ADSHIELD__) return;
  window.__TKPLAY_ADSHIELD__ = true;

  // Block fetch/XHR to obvious ad endpoints silently (no DOM/iframe churn)
  const adPattern = /(doubleclick\.net|googlesyndication\.com|googleadservices\.com|adservice\.google\.com|pagead\/|\/api\/stats\/ads|youtube\.com\/pagead|taboola\.com|outbrain\.com|criteo\.|adnxs\.com|popads\.net|propellerads\.com|adsterra\.com)/i;

  try {
    const origFetch = window.fetch;
    if (typeof origFetch === 'function') {
      window.fetch = function(input, init) {
        const url = typeof input === 'string' ? input : (input && input.url ? input.url : '');
        if (adPattern.test(url)) {
          return Promise.resolve(new Response('', { status: 204 }));
        }
        return origFetch.apply(this, arguments);
      };
    }
  } catch(_) {}

  try {
    const origOpen = XMLHttpRequest.prototype.open;
    XMLHttpRequest.prototype.open = function(method, url) {
      if (typeof url === 'string' && adPattern.test(url)) {
        this.__tkplayBlocked = true;
        return;
      }
      return origOpen.apply(this, arguments);
    };
    const origSend = XMLHttpRequest.prototype.send;
    XMLHttpRequest.prototype.send = function() {
      if (this.__tkplayBlocked) {
        return;
      }
      return origSend.apply(this, arguments);
    };
  } catch(_) {}

  // YouTube video ad skipper & anti-adblock popup killer
  if (location.hostname.includes('youtube.com')) {
    let savedMuted = null;

    function handleYouTubeAds() {
      const player = document.querySelector('#movie_player');
      const video = document.querySelector('video.html5-main-video');

      if (player && (player.classList.contains('ad-showing') || player.classList.contains('ad-interrupting'))) {
        if (video) {
          if (savedMuted === null) savedMuted = video.muted;
          video.muted = true;
          try {
            if (isFinite(video.duration) && video.duration > 0) {
              video.currentTime = video.duration;
            }
            video.playbackRate = 16;
          } catch(_) {}
        }
        const skipSelectors = [
          '.ytp-ad-skip-button',
          '.ytp-ad-skip-button-modern',
          '.ytp-skip-ad-button',
          'button.ytp-ad-skip-button-modern',
          '.ytp-ad-overlay-close-button'
        ];
        for (const sel of skipSelectors) {
          const btn = document.querySelector(sel);
          if (btn) {
            try { btn.click(); } catch(_) {}
          }
        }
      } else if (video && savedMuted !== null) {
        video.muted = savedMuted;
        if (video.playbackRate > 4) video.playbackRate = 1;
        savedMuted = null;
      }

      // Dismiss YouTube anti-adblock enforcement dialog
      const enforcement = document.querySelector('ytd-enforcement-message-view-model');
      if (enforcement) {
        const dialog = enforcement.closest('tp-yt-paper-dialog');
        if (dialog) dialog.remove();
        else enforcement.remove();
        const backdrop = document.querySelector('tp-yt-iron-overlay-backdrop');
        if (backdrop) backdrop.remove();
        if (video && video.paused) {
          try { video.play(); } catch(_) {}
        }
      }
    }

    setInterval(handleYouTubeAds, 500);
  }
})();
"#;

const CIEL_CLEANWEB_CSS: &str = r#"
[id*="cookie-banner"],
[class*="cookie-banner"],
[id*="cookie-consent"],
[class*="cookie-consent"],
[id*="onetrust-banner"],
#onetrust-consent-sdk,
.fc-consent-root,
.qc-cmp2-container {
  display: none !important;
}
"#;

pub fn builtin_extensions() -> Vec<BrowserExtension> {
    let now = Utc::now().to_rfc3339();
    vec![
        BrowserExtension {
            id: "ciel-downloader".to_string(),
            name: tx!("Ciel Universal Video & Music Catcher", "Ciel Evrensel Video & Müzik Yakalayıcı"),
            description: tx!("One-click downloads from YouTube, Facebook, Instagram, TikTok and other video/music sites (including iframe players and .m3u8/.mp4 streams).", "YouTube, Facebook, Instagram, TikTok ve internetteki tüm video/müzik sitelerinden (iframe oynatıcılar ve .m3u8/.mp4 akışları dahil) tek tıkla indirme sağlar."),
            version: "1.7.0".to_string(),
            author: "TKPlay · Ciel".to_string(),
            match_pattern: "*".to_string(),
            js_code: CIEL_DOWNLOADER_JS.replace("__TK_TURKISH__", if crate::i18n::is_turkish() { "true" } else { "false" }),
            css_code: String::new(),
            enabled: true,
            is_builtin: true,
            created_at: now.clone(),
        },
        BrowserExtension {
            id: "ciel-adshield".to_string(),
            name: tx!("Ciel Shield — Ad Blocker", "Ciel Shield — Reklam Engelleyici"),
            description: tx!("Skips YouTube video ads at once, removes ad blocker warnings, and blocks ads and trackers across the web.", "YouTube video reklamlarını anında atlar, reklam engelleyici uyarılarını kaldırır ve web genelinde reklam/izleyicileri engeller."),
            version: "1.4.0".to_string(),
            author: "TKPlay · Ciel".to_string(),
            match_pattern: "*".to_string(),
            js_code: CIEL_ADSHIELD_JS.to_string(),
            css_code: CIEL_ADSHIELD_CSS.to_string(),
            enabled: true,
            is_builtin: true,
            created_at: now.clone(),
        },
        BrowserExtension {
            id: "ciel-cleanweb".to_string(),
            name: tx!("Ciel Cookie & Distraction Cleaner", "Ciel Çerez & Dikkat Dağıtıcı Temizleyici"),
            description: tx!("Hides annoying cookie banners and pop-ups on websites.", "Sitelerdeki rahatsız edici çerez onay şeritlerini ve açılır kutuları gizler."),
            version: "1.4.0".to_string(),
            author: "TKPlay · Ciel".to_string(),
            match_pattern: "*".to_string(),
            js_code: String::new(),
            css_code: CIEL_CLEANWEB_CSS.to_string(),
            enabled: true,
            is_builtin: true,
            created_at: now,
        },
    ]
}

fn parse_userscript_headers(code: &str, fallback_name: &str) -> (String, String, String, String, String) {
    let mut name = fallback_name.to_string();
    let mut description = String::from(pick("Custom user extension", "Özel kullanıcı eklentisi"));
    let mut version = String::from("1.0.0");
    let mut author = String::from(pick("User", "Kullanıcı"));
    let mut matches: Vec<String> = Vec::new();

    for line in code.lines().take(80) {
        let trimmed = line.trim();
        if let Some(rest) = trimmed.strip_prefix("//") {
            let r = rest.trim();
            if let Some(v) = r.strip_prefix("@name") {
                let v = v.trim();
                if !v.is_empty() {
                    name = v.to_string();
                }
            } else if let Some(v) = r.strip_prefix("@description") {
                let v = v.trim();
                if !v.is_empty() {
                    description = v.to_string();
                }
            } else if let Some(v) = r.strip_prefix("@version") {
                let v = v.trim();
                if !v.is_empty() {
                    version = v.to_string();
                }
            } else if let Some(v) = r.strip_prefix("@author") {
                let v = v.trim();
                if !v.is_empty() {
                    author = v.to_string();
                }
            } else if let Some(v) = r.strip_prefix("@match").or_else(|| r.strip_prefix("@include")) {
                let v = v.trim();
                if !v.is_empty() {
                    matches.push(v.to_string());
                }
            }
        }
    }

    let match_pattern = if matches.is_empty() {
        "*".to_string()
    } else {
        matches.join(",")
    };
    (name, description, version, author, match_pattern)
}

pub fn import_extension_file(file_path: &str) -> Result<BrowserExtension, String> {
    let path = Path::new(file_path);
    if !path.is_file() {
        return Err(tx!("The chosen extension file wasn't found.", "Seçilen eklenti dosyası bulunamadı."));
    }
    let content = std::fs::read_to_string(path)
        .map_err(|e| tx!("Couldn't read the file: {e}", "Dosya okunamadı: {e}"))?;
    let ext_lower = path
        .extension()
        .and_then(|e| e.to_str())
        .unwrap_or("")
        .to_ascii_lowercase();
    let stem = path
        .file_stem()
        .and_then(|s| s.to_str())
        .unwrap_or(pick("Custom Extension", "Özel Eklenti"))
        .trim_end_matches(".user")
        .to_string();

    if ext_lower == "css" {
        return Ok(BrowserExtension {
            id: format!("user-{}", Uuid::new_v4()),
            name: stem,
            description: tx!("Custom CSS theme / look extension", "Özel CSS tema / görünüm eklentisi"),
            version: "1.0.0".to_string(),
            author: tx!("User", "Kullanıcı"),
            match_pattern: "*".to_string(),
            js_code: String::new(),
            css_code: content,
            enabled: true,
            is_builtin: false,
            created_at: Utc::now().to_rfc3339(),
        });
    }

    let (name, description, version, author, match_pattern) =
        parse_userscript_headers(&content, &stem);

    Ok(BrowserExtension {
        id: format!("user-{}", Uuid::new_v4()),
        name,
        description,
        version,
        author,
        match_pattern,
        js_code: content,
        css_code: String::new(),
        enabled: true,
        is_builtin: false,
        created_at: Utc::now().to_rfc3339(),
    })
}

pub fn import_extension_folder(folder_path: &str) -> Result<BrowserExtension, String> {
    let dir = Path::new(folder_path);
    if !dir.is_dir() {
        return Err(tx!("The chosen extension folder isn't valid.", "Seçilen eklenti klasörü geçerli değil."));
    }
    let manifest_path = dir.join("manifest.json");
    if !manifest_path.is_file() {
        return Err(tx!("No manifest.json was found in the folder.", "Klasör içinde manifest.json bulunamadı."));
    }
    let raw = std::fs::read_to_string(&manifest_path)
        .map_err(|e| tx!("Couldn't read manifest.json: {e}", "manifest.json okunamadı: {e}"))?;
    let manifest: serde_json::Value = serde_json::from_str(&raw)
        .map_err(|e| tx!("manifest.json is not valid JSON: {e}", "manifest.json geçersiz JSON: {e}"))?;

    let name = manifest
        .get("name")
        .and_then(|v| v.as_str())
        .unwrap_or(pick("Folder Extension", "Klasör Eklentisi"))
        .to_string();
    let description = manifest
        .get("description")
        .and_then(|v| v.as_str())
        .unwrap_or(pick("Imported from a Manifest v2/v3 package", "Manifest v2/v3 paketinden içe aktarıldı"))
        .to_string();
    let version = manifest
        .get("version")
        .and_then(|v| v.as_str())
        .unwrap_or("1.0.0")
        .to_string();
    let author = manifest
        .get("author")
        .and_then(|v| v.as_str())
        .unwrap_or(pick("Extension Package", "Eklenti Paketi"))
        .to_string();

    let mut js_parts: Vec<String> = Vec::new();
    let mut css_parts: Vec<String> = Vec::new();
    let mut match_parts: Vec<String> = Vec::new();

    if let Some(scripts) = manifest.get("content_scripts").and_then(|v| v.as_array()) {
        for cs in scripts {
            if let Some(matches) = cs.get("matches").and_then(|v| v.as_array()) {
                for m in matches.iter().filter_map(|x| x.as_str()) {
                    if !match_parts.contains(&m.to_string()) {
                        match_parts.push(m.to_string());
                    }
                }
            }
            if let Some(js_files) = cs.get("js").and_then(|v| v.as_array()) {
                for f in js_files.iter().filter_map(|x| x.as_str()) {
                    if let Ok(code) = std::fs::read_to_string(dir.join(f)) {
                        js_parts.push(format!("// {f}\n{code}"));
                    }
                }
            }
            if let Some(css_files) = cs.get("css").and_then(|v| v.as_array()) {
                for f in css_files.iter().filter_map(|x| x.as_str()) {
                    if let Ok(code) = std::fs::read_to_string(dir.join(f)) {
                        css_parts.push(format!("/* {f} */\n{code}"));
                    }
                }
            }
        }
    }

    if js_parts.is_empty() && css_parts.is_empty() {
        return Err(tx!("manifest.json has no supported content_scripts (JS/CSS).", "manifest.json içinde desteklenen content_scripts (JS/CSS) bulunamadı."));
    }

    let match_pattern = if match_parts.is_empty() {
        "*".to_string()
    } else {
        match_parts.join(",")
    };

    Ok(BrowserExtension {
        id: format!("ext-{}", Uuid::new_v4()),
        name,
        description,
        version,
        author,
        match_pattern,
        js_code: js_parts.join("\n\n"),
        css_code: css_parts.join("\n\n"),
        enabled: true,
        is_builtin: false,
        created_at: Utc::now().to_rfc3339(),
    })
}

pub async fn install_extension_from_url(url: &str) -> Result<BrowserExtension, String> {
    let trimmed = url.trim();
    if !trimmed.starts_with("http://") && !trimmed.starts_with("https://") {
        return Err(tx!("Enter a valid http:// or https:// extension address.", "Lütfen geçerli bir http:// veya https:// eklenti adresi girin."));
    }

    let resp = reqwest::Client::builder()
        .timeout(std::time::Duration::from_secs(30))
        .build()
        .map_err(|e| e.to_string())?
        .get(trimmed)
        .send()
        .await
        .map_err(|e| tx!("Couldn't download the extension: {e}", "Eklenti indirilemedi: {e}"))?;
    if !resp.status().is_success() {
        return Err(tx!("The server returned an error: HTTP {}", "Sunucu hata döndürdü: HTTP {}", resp.status()));
    }
    let content = resp
        .text()
        .await
        .map_err(|e| tx!("Couldn't read the extension: {e}", "Eklenti içeriği okunamadı: {e}"))?;

    let fallback_name = trimmed
        .rsplit('/')
        .next()
        .unwrap_or(pick("Web Extension", "Web Eklentisi"))
        .split('?')
        .next()
        .unwrap_or(pick("Web Extension", "Web Eklentisi"))
        .trim_end_matches(".user.js")
        .trim_end_matches(".js")
        .trim_end_matches(".css")
        .to_string();

    if trimmed.to_ascii_lowercase().ends_with(".css") {
        return Ok(BrowserExtension {
            id: format!("url-{}", Uuid::new_v4()),
            name: fallback_name,
            description: tx!("Installed from URL: {trimmed}", "URL'den yüklendi: {trimmed}"),
            version: "1.0.0".to_string(),
            author: "Web".to_string(),
            match_pattern: "*".to_string(),
            js_code: String::new(),
            css_code: content,
            enabled: true,
            is_builtin: false,
            created_at: Utc::now().to_rfc3339(),
        });
    }

    let (name, description, version, author, match_pattern) =
        parse_userscript_headers(&content, &fallback_name);

    Ok(BrowserExtension {
        id: format!("url-{}", Uuid::new_v4()),
        name,
        description,
        version,
        author,
        match_pattern,
        js_code: content,
        css_code: String::new(),
        enabled: true,
        is_builtin: false,
        created_at: Utc::now().to_rfc3339(),
    })
}

/// Each extension is its own script: a typo in one can't break the ad blocker or the download button.
pub fn build_init_scripts(exts: &[BrowserExtension]) -> Vec<String> {
    exts.iter().filter(|e| e.enabled).map(build_init_script).collect()
}

fn build_init_script(ext: &BrowserExtension) -> String {
    let mut script = String::from(
        r#"
(function() {
  function __tkMatch(patterns) {
    if (!patterns || patterns === '*' || patterns === '<all_urls>') return true;
    const href = window.location.href || '';
    const host = window.location.hostname || '';
    const list = patterns.split(',').map(s => s.trim()).filter(Boolean);
    if (list.length === 0) return true;
    return list.some(p => {
      if (p === '*' || p === '<all_urls>' || p === '*://*/*') return true;
      try {
        const escaped = p.replace(/[.+?^${}()|[\]\\]/g, '\\$&').replace(/\*/g, '.*');
        return new RegExp('^' + escaped + '$', 'i').test(href) || host.toLowerCase().includes(p.replace(/\*/g, '').toLowerCase());
      } catch(_) {
        return href.includes(p.replace(/\*/g, ''));
      }
    });
  }
  function __tkInjectCss(id, css) {
    if (!css) return;
    function apply() {
      const target = document.head || document.documentElement;
      if (!target || document.getElementById(id)) return;
      const style = document.createElement('style');
      style.id = id;
      style.textContent = css;
      target.appendChild(style);
    }
    if (document.head || document.documentElement) apply();
    else document.addEventListener('DOMContentLoaded', apply);
  }
"#,
    );

    let pat_json = serde_json::to_string(&ext.match_pattern).unwrap_or_else(|_| "\"*\"".into());
    let id_json = serde_json::to_string(&format!("tk-ext-css-{}", ext.id))
        .unwrap_or_else(|_| "\"tk-ext-css\"".into());
    let css_json = serde_json::to_string(&ext.css_code).unwrap_or_else(|_| "\"\"".into());

    script.push_str(&format!("\n  if (__tkMatch({pat_json})) {{\n"));
    if !ext.css_code.trim().is_empty() {
        script.push_str(&format!("    try {{ __tkInjectCss({id_json}, {css_json}); }} catch(_) {{}}\n"));
    }
    if !ext.js_code.trim().is_empty() {
        script.push_str("    try {\n");
        script.push_str(&ext.js_code);
        script.push_str("\n    } catch(e) { console.warn('[TKPlay Ext Error]', e); }\n");
    }
    script.push_str("  }\n");

    script.push_str("\n})();\n");
    script
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn each_extension_is_its_own_script_and_builtins_avoid_inner_html() {
        let mut exts = builtin_extensions();
        assert!(CIEL_DOWNLOADER_JS.contains("__TK_TURKISH__") && !exts[0].js_code.contains("__TK_TURKISH__"));
        exts[2].js_code = "function (".into();
        let scripts = build_init_scripts(&exts);
        assert_eq!(scripts.len(), 3);
        assert_eq!(scripts.iter().filter(|s| s.contains("function (\n")).count(), 1);
        assert!(!CIEL_DOWNLOADER_JS.contains(".innerHTML ="));
        assert!(!CIEL_ADSHIELD_JS.contains(".innerHTML ="));
        exts[0].enabled = false;
        assert_eq!(build_init_scripts(&exts).len(), 2);
    }
}
