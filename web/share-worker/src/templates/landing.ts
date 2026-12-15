import { escapeHtml, sanitizeUrl } from "../codec";
import type { LatestReleaseInfo } from "../types";

export function renderLandingPage(release: LatestReleaseInfo): string {
  const version = escapeHtml(release.version);
  const downloadUrl = escapeHtml(
    sanitizeUrl(release.downloadUrl) ?? "https://github.com/jaimepa17/sonora-remix/releases/latest",
  );
  const releaseUrl = escapeHtml(
    sanitizeUrl(release.releaseUrl) ?? "https://github.com/jaimepa17/sonora-remix/releases",
  );
  const apkName = release.apkName ? escapeHtml(release.apkName) : `sonora-remix-android-${version}.apk`;
  const sizeBadge = release.sizeMb ? ` · ${escapeHtml(release.sizeMb)}` : "";
  const publishedBadge = release.publishedAt ? ` · ${escapeHtml(release.publishedAt)}` : "";
  const shaUrl = release.sha256Url ? escapeHtml(sanitizeUrl(release.sha256Url) ?? "") : "";

  return `<!doctype html>
<html lang="es" data-theme="coral">
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <title>Sonora Remix — Reproductor de música nativo para Android</title>
  <meta name="description" content="Playlists mixtas de Spotify, YouTube Music y archivos locales con motor Rust nativo, bóveda offline cifrada y Android Auto.">
  <meta property="og:title" content="Sonora Remix">
  <meta property="og:description" content="Playlists mixtas, motor de audio Rust nativo, descargas offline cifradas y Android Auto.">
  <meta property="og:type" content="website">
  <meta property="og:url" content="https://sonoraremix.jgxdigital.com/">
  <meta name="theme-color" content="#09090B">
  <link id="app-favicon" rel="icon" type="image/svg+xml" href="/favicon.svg">
  <link rel="shortcut icon" href="/favicon.svg">
  <style>
    :root, html[data-theme="coral"] {
      --primary: #FF5C77;
      --container: #4C1120;
      --secondary: #FFB86C;
      --on-primary: #FFFFFF;
      --glow: rgba(255, 92, 119, 0.22);
    }
    html[data-theme="amber"] {
      --primary: #F59E0B;
      --container: #452806;
      --secondary: #FDE68A;
      --on-primary: #140D02;
      --glow: rgba(245, 158, 11, 0.22);
    }
    html[data-theme="cyan"] {
      --primary: #2DD4BF;
      --container: #0B3B36;
      --secondary: #38BDF8;
      --on-primary: #031917;
      --glow: rgba(45, 212, 191, 0.22);
    }
    html[data-theme="mono"] {
      --primary: #F4F4F5;
      --container: #27272A;
      --secondary: #EF4444;
      --on-primary: #09090B;
      --glow: rgba(244, 244, 245, 0.14);
    }
    :root {
      --bg: #09090B;
      --surface: #111115;
      --surface-container: #18181E;
      --surface-high: #22222A;
      --text: #F4F4F6;
      --muted: #A1A1AA;
      --outline: #2E2E38;
      --spotify: #1DB954;
      --youtube: #FF4E45;
      --local: #34D399;
    }
    * { box-sizing: border-box; margin: 0; padding: 0; }
    html { scroll-behavior: smooth; }
    body {
      font-family: system-ui, -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
      background:
        radial-gradient(950px 520px at 14% -8%, var(--glow), transparent 62%),
        radial-gradient(760px 440px at 88% 4%, rgba(56, 189, 248, 0.08), transparent 60%),
        var(--bg);
      color: var(--text);
      line-height: 1.55;
      min-height: 100vh;
      transition: background 0.25s ease;
    }
    a { color: inherit; }
    .topbar {
      position: sticky;
      top: 0;
      z-index: 40;
      backdrop-filter: blur(18px);
      -webkit-backdrop-filter: blur(18px);
      background: rgba(9, 9, 11, 0.78);
      border-bottom: 1px solid var(--outline);
    }
    .topbar-inner {
      max-width: 1140px;
      margin: 0 auto;
      padding: 12px 20px;
      display: flex;
      align-items: center;
      justify-content: space-between;
      gap: 14px;
      flex-wrap: wrap;
    }
    .brand {
      display: flex;
      align-items: center;
      gap: 10px;
      font-weight: 700;
      font-size: 1.08rem;
      letter-spacing: -0.02em;
      text-decoration: none;
    }
    .brand-dot {
      width: 13px;
      height: 13px;
      border-radius: 999px;
      background: linear-gradient(135deg, var(--primary), var(--secondary));
      box-shadow: 0 0 18px var(--glow);
    }
    .nav-links {
      display: flex;
      align-items: center;
      gap: 18px;
      font-size: 0.9rem;
      color: var(--muted);
    }
    .nav-links a { text-decoration: none; transition: color 0.15s ease; }
    .nav-links a:hover { color: var(--text); }
    .topbar-right { display: flex; align-items: center; gap: 12px; }
    .theme-dots {
      display: inline-flex;
      align-items: center;
      gap: 6px;
      padding: 4px 8px;
      border-radius: 999px;
      background: var(--surface-container);
      border: 1px solid var(--outline);
    }
    .theme-dot {
      width: 16px;
      height: 16px;
      border-radius: 999px;
      border: 2px solid transparent;
      cursor: pointer;
      transition: transform 0.12s ease, border-color 0.15s ease;
    }
    .theme-dot:hover { transform: scale(1.12); }
    .theme-dot.active { border-color: #fff; transform: scale(1.12); }
    .btn {
      display: inline-flex;
      align-items: center;
      justify-content: center;
      gap: 8px;
      padding: 12px 20px;
      border-radius: 14px;
      font-weight: 600;
      font-size: 0.94rem;
      text-decoration: none;
      border: 1px solid transparent;
      cursor: pointer;
      transition: transform 0.12s ease, opacity 0.15s ease, border-color 0.15s ease;
    }
    .btn:hover { transform: translateY(-1px); }
    .btn-sm { padding: 8px 14px; border-radius: 10px; font-size: 0.85rem; }
    .btn-primary {
      background: var(--primary);
      color: var(--on-primary);
      box-shadow: 0 10px 28px var(--glow);
    }
    .btn-secondary {
      background: var(--surface-container);
      color: var(--text);
      border-color: var(--outline);
    }
    .container { max-width: 1140px; margin: 0 auto; padding: 36px 20px 72px; }
    .hero {
      display: grid;
      grid-template-columns: 1.08fr 0.92fr;
      gap: 40px;
      align-items: center;
      padding: 18px 0 64px;
    }
    .version-pill {
      display: inline-flex;
      align-items: center;
      gap: 8px;
      padding: 6px 12px;
      border-radius: 999px;
      background: var(--container);
      border: 1px solid var(--outline);
      color: var(--primary);
      font-size: 0.82rem;
      font-weight: 600;
      margin-bottom: 18px;
    }
    h1 {
      font-size: clamp(2.2rem, 4.6vw, 3.45rem);
      line-height: 1.07;
      letter-spacing: -0.03em;
      margin-bottom: 18px;
    }
    .gradient-text {
      background: linear-gradient(90deg, var(--primary), var(--secondary));
      -webkit-background-clip: text;
      background-clip: text;
      color: transparent;
    }
    .lead {
      color: var(--muted);
      font-size: 1.08rem;
      margin-bottom: 26px;
      max-width: 560px;
    }
    .cta-row { display: flex; flex-wrap: wrap; gap: 12px; margin-bottom: 20px; }
    .trust-chips { display: flex; flex-wrap: wrap; gap: 8px; }
    .chip {
      font-size: 0.78rem;
      color: var(--muted);
      background: var(--surface);
      border: 1px solid var(--outline);
      padding: 5px 10px;
      border-radius: 999px;
    }
    /* Phone Simulator */
    .phone-frame {
      background: var(--surface);
      border: 1px solid var(--outline);
      border-radius: 28px;
      padding: 16px;
      box-shadow: 0 24px 60px rgba(0, 0, 0, 0.55), 0 0 50px var(--glow);
    }
    .phone-tabs {
      display: grid;
      grid-template-columns: repeat(4, 1fr);
      gap: 6px;
      background: var(--bg);
      padding: 5px;
      border-radius: 14px;
      border: 1px solid var(--outline);
      margin-bottom: 14px;
    }
    .phone-tab {
      background: transparent;
      color: var(--muted);
      border: none;
      padding: 8px 6px;
      border-radius: 10px;
      font-size: 0.78rem;
      font-weight: 600;
      cursor: pointer;
      transition: background 0.15s ease, color 0.15s ease;
    }
    .phone-tab.active {
      background: var(--surface-high);
      color: var(--primary);
    }
    .phone-screen {
      background: var(--bg);
      border: 1px solid var(--outline);
      border-radius: 20px;
      padding: 18px;
      min-height: 410px;
      display: flex;
      flex-direction: column;
      justify-content: space-between;
    }
    .phone-panel { display: none; flex-direction: column; gap: 14px; height: 100%; }
    .phone-panel.active { display: flex; }
    .np-header {
      display: flex;
      justify-content: space-between;
      align-items: center;
      font-size: 0.74rem;
      color: var(--muted);
      letter-spacing: 0.06em;
      text-transform: uppercase;
    }
    .np-source {
      background: rgba(29, 185, 84, 0.14);
      color: var(--spotify);
      padding: 2px 8px;
      border-radius: 999px;
      font-weight: 700;
      text-transform: none;
      letter-spacing: 0;
    }
    .np-art {
      width: 150px;
      height: 150px;
      margin: 4px auto;
      border-radius: 20px;
      background: radial-gradient(circle at 30% 30%, var(--primary), var(--container) 70%, var(--surface-high));
      box-shadow: 0 14px 36px var(--glow);
      display: flex;
      align-items: center;
      justify-content: center;
      font-size: 2.8rem;
      color: rgba(255,255,255,0.9);
      position: relative;
      overflow: hidden;
    }
    .eq-bars {
      position: absolute;
      bottom: 12px;
      right: 12px;
      display: flex;
      align-items: flex-end;
      gap: 3px;
      height: 18px;
    }
    .eq-bar {
      width: 3px;
      background: #fff;
      border-radius: 2px;
      height: 6px;
      transition: height 0.18s ease;
    }
    .lyric-pill {
      background: var(--surface-container);
      border: 1px solid var(--outline);
      border-radius: 999px;
      padding: 7px 14px;
      font-size: 0.8rem;
      color: var(--secondary);
      text-align: center;
      white-space: nowrap;
      overflow: hidden;
      text-overflow: ellipsis;
    }
    .np-title { font-size: 1.15rem; font-weight: 700; }
    .np-sub { font-size: 0.85rem; color: var(--muted); }
    .progress-wrap { display: flex; flex-direction: column; gap: 6px; }
    .progress-slider { width: 100%; accent-color: var(--primary); cursor: pointer; }
    .progress-times { display: flex; justify-content: space-between; font-size: 0.74rem; color: var(--muted); }
    .np-controls {
      display: flex;
      align-items: center;
      justify-content: space-around;
      padding: 4px 0;
    }
    .ctrl-btn {
      background: transparent;
      border: none;
      color: var(--muted);
      font-size: 1.05rem;
      cursor: pointer;
      padding: 6px;
    }
    .play-fab {
      width: 48px;
      height: 48px;
      border-radius: 16px;
      border: none;
      background: var(--primary);
      color: var(--on-primary);
      font-size: 1.15rem;
      font-weight: 700;
      cursor: pointer;
      box-shadow: 0 8px 22px var(--glow);
    }
    .np-pills { display: flex; gap: 6px; justify-content: center; flex-wrap: wrap; }
    .mini-pill {
      background: var(--surface-container);
      border: 1px solid var(--outline);
      color: var(--text);
      border-radius: 999px;
      padding: 5px 10px;
      font-size: 0.74rem;
      font-weight: 600;
    }
    .sim-list { display: flex; flex-direction: column; gap: 8px; }
    .sim-row {
      display: flex;
      align-items: center;
      justify-content: space-between;
      gap: 10px;
      padding: 10px 12px;
      border-radius: 12px;
      background: var(--surface-container);
      border: 1px solid var(--outline);
    }
    .sim-row-title { font-size: 0.88rem; font-weight: 600; }
    .sim-row-sub { font-size: 0.75rem; color: var(--muted); }
    .src-tag {
      font-size: 0.7rem;
      font-weight: 700;
      padding: 3px 8px;
      border-radius: 999px;
      flex-shrink: 0;
    }
    .src-sp { background: rgba(29, 185, 84, 0.14); color: var(--spotify); }
    .src-yt { background: rgba(255, 78, 69, 0.14); color: var(--youtube); }
    .src-lo { background: rgba(52, 211, 153, 0.14); color: var(--local); }
    /* Bento Grid */
    .section-title {
      font-size: 1.65rem;
      letter-spacing: -0.02em;
      margin-bottom: 8px;
    }
    .section-sub { color: var(--muted); margin-bottom: 24px; max-width: 640px; }
    .bento {
      display: grid;
      grid-template-columns: repeat(3, 1fr);
      gap: 16px;
      margin-bottom: 56px;
    }
    .bento-wide { grid-column: span 2; }
    .panel {
      background: var(--surface);
      border: 1px solid var(--outline);
      border-radius: 20px;
      padding: 24px;
      transition: border-color 0.18s ease, transform 0.15s ease;
    }
    .panel:hover { border-color: var(--primary); transform: translateY(-2px); }
    .panel-kicker {
      display: inline-block;
      font-size: 0.74rem;
      font-weight: 700;
      text-transform: uppercase;
      letter-spacing: 0.08em;
      color: var(--primary);
      margin-bottom: 10px;
    }
    .panel h3 { font-size: 1.14rem; margin-bottom: 8px; letter-spacing: -0.01em; }
    .panel p { color: var(--muted); font-size: 0.92rem; }
    .theme-cards {
      display: grid;
      grid-template-columns: repeat(2, 1fr);
      gap: 8px;
      margin-top: 14px;
    }
    .theme-btn {
      display: flex;
      align-items: center;
      gap: 8px;
      padding: 8px 10px;
      border-radius: 10px;
      background: var(--surface-container);
      border: 1px solid var(--outline);
      color: var(--text);
      font-size: 0.8rem;
      font-weight: 600;
      cursor: pointer;
    }
    .theme-btn.active { border-color: var(--primary); background: var(--surface-high); }
    .download-panel {
      background: linear-gradient(135deg, var(--surface), var(--surface-container));
      border: 1px solid var(--outline);
      border-radius: 24px;
      padding: 28px;
      display: grid;
      grid-template-columns: 1.1fr 0.9fr;
      gap: 24px;
      align-items: center;
    }
    .steps-list { display: flex; flex-direction: column; gap: 10px; }
    .step-item {
      background: var(--bg);
      border: 1px solid var(--outline);
      border-radius: 14px;
      padding: 12px 14px;
      font-size: 0.88rem;
    }
    .step-item strong { color: var(--primary); }
    footer {
      margin-top: 56px;
      padding-top: 24px;
      border-top: 1px solid var(--outline);
      color: var(--muted);
      font-size: 0.85rem;
      display: flex;
      justify-content: space-between;
      flex-wrap: wrap;
      gap: 12px;
    }
    @media (max-width: 920px) {
      .hero, .download-panel { grid-template-columns: 1fr; }
      .bento { grid-template-columns: 1fr; }
      .bento-wide { grid-column: span 1; }
      .nav-links { display: none; }
    }
  </style>
</head>
<body>
  <header class="topbar">
    <div class="topbar-inner">
      <a class="brand" href="/">
        <svg width="26" height="26" viewBox="0 0 64 64" aria-hidden="true">
          <rect width="64" height="64" rx="16" fill="#0F0F12" stroke="#2E2E38" stroke-width="2"/>
          <path d="M13.33 27.33V36.67" stroke="#FAFAFA" stroke-width="4.6" stroke-linecap="round"/>
          <path d="M22.67 20.33V43.67" stroke="#FAFAFA" stroke-width="4.6" stroke-linecap="round"/>
          <path d="M32 13.33V50.67" stroke="var(--primary)" stroke-width="4.6" stroke-linecap="round"/>
          <path d="M41.33 20.33V43.67" stroke="#FAFAFA" stroke-width="4.6" stroke-linecap="round"/>
          <path d="M50.67 27.33V36.67" stroke="#FAFAFA" stroke-width="4.6" stroke-linecap="round"/>
        </svg>
        <span>Sonora Remix</span>
      </a>
      <nav class="nav-links" aria-label="Navegación principal">
        <a href="#preview">Vista previa</a>
        <a href="#features">Funciones</a>
        <a href="#download">Descargar</a>
      </nav>
      <div class="topbar-right">
        <div class="theme-dots" role="group" aria-label="Selector de tema">
          <button class="theme-dot active" data-set-theme="coral" title="Obsidian Coral" style="background:#FF5C77"></button>
          <button class="theme-dot" data-set-theme="amber" title="Ámbar Hi-Fi" style="background:#F59E0B"></button>
          <button class="theme-dot" data-set-theme="cyan" title="Cian Estudio" style="background:#2DD4BF"></button>
          <button class="theme-dot" data-set-theme="mono" title="Monocromo Editorial" style="background:#F4F4F5"></button>
        </div>
        <a class="btn btn-primary btn-sm" href="${downloadUrl}">APK ${version}</a>
      </div>
    </div>
  </header>

  <main class="container">
    <section class="hero" id="preview">
      <div>
        <div class="version-pill">Android · ${version}${sizeBadge}${publishedBadge}</div>
        <h1>Tu música, unida en un <span class="gradient-text">motor nativo</span>.</h1>
        <p class="lead">
          Combina Spotify, YouTube Music y tu biblioteca local en playlists mixtas.
          Reproducción de baja latencia en Rust, bóveda offline cifrada, letras sincronizadas y Android Auto.
        </p>
        <div class="cta-row">
          <a class="btn btn-primary" href="${downloadUrl}">Descargar APK (${version})</a>
          <a class="btn btn-secondary" href="${releaseUrl}" target="_blank" rel="noopener noreferrer">GitHub Releases</a>
        </div>
        <div class="trust-chips">
          <span class="chip">Motor Rust + AAudio</span>
          <span class="chip">Playlists Mixtas</span>
          <span class="chip">Match Exacto Offline</span>
          <span class="chip">Android Auto</span>
        </div>
      </div>

      <div class="phone-frame" aria-label="Simulador interactivo de Sonora Remix">
        <div class="phone-tabs" role="tablist">
          <button class="phone-tab active" data-tab="player" role="tab">Reproductor</button>
          <button class="phone-tab" data-tab="mixed" role="tab">Mixtas</button>
          <button class="phone-tab" data-tab="radio" role="tab">Radio</button>
          <button class="phone-tab" data-tab="offline" role="tab">Offline</button>
        </div>
        <div class="phone-screen">
          <div class="phone-panel active" data-panel="player">
            <div class="np-header">
              <span>REPRODUCIENDO</span>
              <span class="np-source">Spotify</span>
            </div>
            <div class="np-art">
              <span>♫</span>
              <div class="eq-bars" id="eq-bars">
                <div class="eq-bar"></div>
                <div class="eq-bar"></div>
                <div class="eq-bar"></div>
              </div>
            </div>
            <div class="lyric-pill" id="lyric-pill">♪ Neon lights reflect on wet asphalt</div>
            <div>
              <div class="np-title">Midnight Horizon</div>
              <div class="np-sub">Kairo &amp; Solis · Afterglow</div>
            </div>
            <div class="progress-wrap">
              <input id="sim-slider" class="progress-slider" type="range" min="0" max="204" value="48" aria-label="Progreso">
              <div class="progress-times">
                <span id="sim-cur">0:48</span>
                <span>3:24</span>
              </div>
            </div>
            <div class="np-controls">
              <button class="ctrl-btn" aria-label="Aleatorio">⇄</button>
              <button class="ctrl-btn" aria-label="Anterior">⏮</button>
              <button class="play-fab" id="sim-play" aria-label="Reproducir o pausar">▶</button>
              <button class="ctrl-btn" aria-label="Siguiente">⏭</button>
              <button class="ctrl-btn" aria-label="Repetir">↻</button>
            </div>
            <div class="np-pills">
              <span class="mini-pill">♥ Me gusta</span>
              <span class="mini-pill">↓ Descargar</span>
              <span class="mini-pill">Radio · Similares</span>
            </div>
          </div>

          <div class="phone-panel" data-panel="mixed">
            <div class="np-header"><span>PLAYLIST MIXTA</span><span>3 fuentes</span></div>
            <div class="sim-list">
              <div class="sim-row">
                <div><div class="sim-row-title">Midnight Horizon</div><div class="sim-row-sub">Kairo · Match YT listo</div></div>
                <span class="src-tag src-sp">Spotify</span>
              </div>
              <div class="sim-row">
                <div><div class="sim-row-title">Canción Animal</div><div class="sim-row-sub">Soda Stereo · Bóveda AES</div></div>
                <span class="src-tag src-yt">YouTube</span>
              </div>
              <div class="sim-row">
                <div><div class="sim-row-title">Studio Master.flac</div><div class="sim-row-sub">Carpeta SAF local</div></div>
                <span class="src-tag src-lo">Local</span>
              </div>
            </div>
            <div class="np-pills">
              <span class="mini-pill">Enlace /s/</span>
              <span class="mini-pill">Código QR</span>
              <span class="mini-pill">.sonorapack</span>
            </div>
          </div>

          <div class="phone-panel" data-panel="radio">
            <div class="np-header"><span>RADIO INTELIGENTE</span><span>Auto-cola</span></div>
            <div class="np-pills" style="justify-content:flex-start">
              <span class="mini-pill" style="border-color:var(--primary);color:var(--primary)">Nueva radio desde aquí</span>
              <span class="mini-pill">Cargar más</span>
            </div>
            <div class="sim-list">
              <div class="sim-row">
                <div><div class="sim-row-title">Solaris Drive</div><div class="sim-row-sub">Synthwave · 3:41</div></div>
                <span class="src-tag src-sp">Spotify</span>
              </div>
              <div class="sim-row">
                <div><div class="sim-row-title">Echoes in Glass</div><div class="sim-row-sub">Electronic · 4:08</div></div>
                <span class="src-tag src-yt">YouTube</span>
              </div>
            </div>
          </div>

          <div class="phone-panel" data-panel="offline">
            <div class="np-header"><span>BÓVEDA &amp; AUTO</span><span>AES Cifrado</span></div>
            <div class="sim-list">
              <div class="sim-row">
                <div><div class="sim-row-title">Match Exacto Spotify → YT</div><div class="sim-row-sub">±8s · Sin Live/Remix/Cover</div></div>
                <span class="src-tag src-yt">Activo</span>
              </div>
              <div class="sim-row">
                <div><div class="sim-row-title">Paquete .sonorapack</div><div class="sim-row-sub">Audios + letras offline</div></div>
                <span class="src-tag src-lo">Listo</span>
              </div>
              <div class="sim-row">
                <div><div class="sim-row-title">Android Auto</div><div class="sim-row-sub">MediaLibraryService</div></div>
                <span class="src-tag src-sp">Conectado</span>
              </div>
            </div>
          </div>
        </div>
      </div>
    </section>

    <section id="features">
      <h2 class="section-title">Diseñado para escuchar sin fricción</h2>
      <p class="section-sub">Cada pantalla de Sonora Remix combina estética OLED Obsidian con un core en Rust.</p>
      <div class="bento">
        <article class="panel bento-wide">
          <span class="panel-kicker">Playlists Mixtas &amp; Edición</span>
          <h3>Edita Spotify, YouTube Music o mezcla todo</h3>
          <p>Crea, renombra, añade y quita canciones directamente en tus playlists de Spotify o YouTube Music, o arma playlists mixtas con pistas locales.</p>
        </article>
        <article class="panel">
          <span class="panel-kicker">Motor Rust + AAudio</span>
          <h3>Audio nativo de baja latencia</h3>
          <p>Decodificación Symphonia, normalización de volumen y ecualizador de 10 bandas sin cortes.</p>
        </article>
        <article class="panel">
          <span class="panel-kicker">Bóveda Offline</span>
          <h3>Descargas cifradas + Match Exacto</h3>
          <p>Descarga pistas de YouTube Music y de Spotify buscando su equivalente exacto de estudio en YouTube.</p>
        </article>
        <article class="panel bento-wide">
          <span class="panel-kicker">Componente Social &amp; .sonorapack</span>
          <h3>Comparte online con Open Graph o sin internet</h3>
          <p>Genera enlaces cortos en <code>sonoraremix.jgxdigital.com/s/&lt;id&gt;</code>, códigos QR, archivos <code>.sonora</code> o paquetes <code>.sonorapack</code> con audios y letras listos para Quick Share.</p>
        </article>
        <article class="panel bento-wide">
          <span class="panel-kicker">Android Auto &amp; Letras</span>
          <h3>Letras sincronizadas y ruta lista</h3>
          <p>Letras LRC/TTML en vivo desde el reproductor y catálogo completo navegable desde Android Auto.</p>
        </article>
        <article class="panel">
          <span class="panel-kicker">Identidad</span>
          <h3>4 temas de la app</h3>
          <p>Prueba en vivo las paletas oficiales de Sonora Remix:</p>
          <div class="theme-cards">
            <button class="theme-btn active" data-set-theme="coral"><span class="theme-dot" style="background:#FF5C77"></span>Obsidian Coral</button>
            <button class="theme-btn" data-set-theme="amber"><span class="theme-dot" style="background:#F59E0B"></span>Ámbar Hi-Fi</button>
            <button class="theme-btn" data-set-theme="cyan"><span class="theme-dot" style="background:#2DD4BF"></span>Cian Estudio</button>
            <button class="theme-btn" data-set-theme="mono"><span class="theme-dot" style="background:#F4F4F5"></span>Monocromo</button>
          </div>
        </article>
      </div>
    </section>

    <section class="download-panel" id="download">
      <div>
        <span class="panel-kicker">Descarga Oficial</span>
        <h2 class="section-title">Sonora Remix ${version}</h2>
        <p class="section-sub" style="margin-bottom:18px">
          Archivo: <code>${apkName}</code>${sizeBadge}${publishedBadge}
        </p>
        <div class="cta-row">
          <a class="btn btn-primary" href="${downloadUrl}">Descargar APK</a>
          ${shaUrl ? `<a class="btn btn-secondary" href="${shaUrl}" target="_blank" rel="noopener noreferrer">SHA-256</a>` : ""}
        </div>
      </div>
      <div class="steps-list">
        <div class="step-item"><strong>1. Instala el APK:</strong> compatible con Android 8.0+ (arm64-v8a y armeabi-v7a).</div>
        <div class="step-item"><strong>2. Conecta tus fuentes:</strong> Spotify, YouTube Music o carpetas locales SAF.</div>
        <div class="step-item"><strong>3. Auto-Update:</strong> recibe nuevas versiones directo desde Ajustes.</div>
      </div>
    </section>

    <footer>
      <span>Sonora Remix · sonoraremix.jgxdigital.com</span>
      <a href="${releaseUrl}" target="_blank" rel="noopener noreferrer">jaimepa17/sonora-remix</a>
    </footer>
  </main>

  <script>
  (function () {
    const html = document.documentElement;
    const themeBtns = document.querySelectorAll("[data-set-theme]");
    const faviconEl = document.getElementById("app-favicon");
    function applyTheme(t) {
      html.setAttribute("data-theme", t);
      themeBtns.forEach((b) => b.classList.toggle("active", b.getAttribute("data-set-theme") === t));
      if (faviconEl) faviconEl.setAttribute("href", "/favicon.svg?theme=" + encodeURIComponent(t));
    }
    themeBtns.forEach((btn) => {
      btn.addEventListener("click", () => applyTheme(btn.getAttribute("data-set-theme") || "coral"));
    });

    const tabs = document.querySelectorAll(".phone-tab");
    const panels = document.querySelectorAll(".phone-panel");
    tabs.forEach((tab) => {
      tab.addEventListener("click", () => {
        const target = tab.getAttribute("data-tab");
        tabs.forEach((t) => t.classList.toggle("active", t === tab));
        panels.forEach((p) => p.classList.toggle("active", p.getAttribute("data-panel") === target));
      });
    });

    const lyrics = [
      "♪ Neon lights reflect on wet asphalt",
      "♪ Turn the dial up past midnight",
      "♪ Every frequency in crystal Rust",
      "♪ Driving through the static till dawn"
    ];
    const slider = document.getElementById("sim-slider");
    const curEl = document.getElementById("sim-cur");
    const lyricEl = document.getElementById("lyric-pill");
    const playBtn = document.getElementById("sim-play");
    const bars = document.querySelectorAll("#eq-bars .eq-bar");
    let playing = false;
    let timer = null;

    function fmt(sec) {
      const m = Math.floor(sec / 60);
      const s = sec % 60;
      return m + ":" + (s < 10 ? "0" + s : s);
    }
    function syncUi() {
      if (!slider || !curEl || !lyricEl) return;
      const val = Number(slider.value);
      curEl.textContent = fmt(val);
      lyricEl.textContent = lyrics[Math.floor(val / 52) % lyrics.length];
    }
    if (slider) slider.addEventListener("input", syncUi);
    if (playBtn) {
      playBtn.addEventListener("click", () => {
        playing = !playing;
        playBtn.textContent = playing ? "⏸" : "▶";
        if (playing) {
          timer = setInterval(() => {
            if (!slider) return;
            const next = (Number(slider.value) + 1) % 205;
            slider.value = String(next);
            syncUi();
            bars.forEach((b) => { b.style.height = (5 + Math.floor(Math.random() * 13)) + "px"; });
          }, 1000);
        } else {
          clearInterval(timer);
          bars.forEach((b) => { b.style.height = "6px"; });
        }
      });
    }
  })();
  </script>
</body>
</html>`;
}
