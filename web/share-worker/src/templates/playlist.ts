import { escapeHtml, formatDuration, sanitizeUrl, trackExternalUrl } from "../codec";
import type { SharedPlaylistPayload, TrackSource } from "../types";

export interface PlaylistPageOptions {
  playlist: SharedPlaylistPayload | null;
  pageUrl: string;
  shareId?: string;
  statelessEncoded?: string;
  isClientHashMode?: boolean;
}

function sourceBadge(source: TrackSource): { label: string; cls: string } {
  switch (source) {
    case "SPOTIFY":
      return { label: "Spotify", cls: "badge-spotify" };
    case "YOU_TUBE":
      return { label: "YouTube Music", cls: "badge-youtube" };
    case "LOCAL":
      return { label: "Local", cls: "badge-local" };
  }
}

/** Renders the SSR (or client-hash-hydrated) playlist card page. */
export function renderPlaylistPage(opts: PlaylistPageOptions): string {
  const { playlist, pageUrl, shareId, statelessEncoded, isClientHashMode } = opts;

  const title = playlist ? `${playlist.name} — Sonora Remix` : "Playlist compartida — Sonora Remix";
  const trackCount = playlist ? playlist.tracks.length : 0;
  const ownerPart = playlist?.owner ? ` · por ${playlist.owner}` : "";
  const description = playlist
    ? `${trackCount} ${trackCount === 1 ? "canción" : "canciones"}${ownerPart} en Sonora Remix`
    : "Abre esta playlist en Sonora Remix para Android.";
  const ogImage = sanitizeUrl(playlist?.coverUrl) ?? sanitizeUrl(playlist?.tracks[0]?.coverUrl);
  const totalMs = playlist
    ? playlist.tracks.reduce((acc, t) => acc + (typeof t.durationMs === "number" ? t.durationMs : 0), 0)
    : 0;
  const totalDur = formatDuration(totalMs);
  const spCount = playlist ? playlist.tracks.filter((t) => t.source === "SPOTIFY").length : 0;
  const ytCount = playlist ? playlist.tracks.filter((t) => t.source === "YOU_TUBE").length : 0;
  const loCount = playlist ? playlist.tracks.filter((t) => t.source === "LOCAL").length : 0;
  const sourceChips = [
    spCount > 0 ? `<span class="source-badge badge-spotify">${spCount} Spotify</span>` : "",
    ytCount > 0 ? `<span class="source-badge badge-youtube">${ytCount} YouTube Music</span>` : "",
    loCount > 0 ? `<span class="source-badge badge-local">${loCount} Local</span>` : "",
    totalDur ? `<span class="source-badge" style="background:var(--surface-2);color:var(--muted)">${escapeHtml(totalDur)}</span>` : "",
  ]
    .filter(Boolean)
    .join("");

  const deepLink = shareId
    ? `sonoraremix://import?id=${encodeURIComponent(shareId)}`
    : statelessEncoded
      ? `sonoraremix://import?d=${encodeURIComponent(statelessEncoded)}`
      : "sonoraremix://import";

  const intentUrl = shareId
    ? `intent://sonoraremix.jgxdigital.com/s/${encodeURIComponent(shareId)}#Intent;scheme=https;package=io.github.jaimepa17.sonoraremix;S.browser_fallback_url=https%3A%2F%2Fsonoraremix.jgxdigital.com%2F;end`
    : `intent://sonoraremix.jgxdigital.com/p${statelessEncoded ? `?d=${encodeURIComponent(statelessEncoded)}` : ""}#Intent;scheme=https;package=io.github.jaimepa17.sonoraremix;S.browser_fallback_url=https%3A%2F%2Fsonoraremix.jgxdigital.com%2F;end`;

  const tracksHtml = playlist
    ? playlist.tracks
        .map((track, idx) => {
          const badge = sourceBadge(track.source);
          const extUrl = trackExternalUrl(track);
          const dur = formatDuration(track.durationMs);
          const cover = sanitizeUrl(track.coverUrl);
          return `<li class="track">
            <span class="track-idx">${idx + 1}</span>
            ${
              cover
                ? `<img class="track-cover" src="${escapeHtml(cover)}" alt="" loading="lazy">`
                : `<div class="track-cover track-cover-placeholder" aria-hidden="true">♪</div>`
            }
            <div class="track-meta">
              <div class="track-title">${escapeHtml(track.title)}</div>
              <div class="track-sub">${escapeHtml(track.artists || "Artista desconocido")}${track.album ? ` · ${escapeHtml(track.album)}` : ""}</div>
            </div>
            <span class="source-badge ${badge.cls}">${badge.label}</span>
            ${dur ? `<span class="track-dur">${escapeHtml(dur)}</span>` : ""}
            ${
              extUrl
                ? `<a class="track-link" href="${escapeHtml(extUrl)}" target="_blank" rel="noopener noreferrer" aria-label="Abrir ${escapeHtml(track.title)}">↗</a>`
                : ""
            }
          </li>`;
        })
        .join("\n")
    : "";

  const clientHashScript = isClientHashMode
    ? `<script>
(async function () {
  const hash = location.hash || "";
  if (!hash.startsWith("#d=")) return;
  const encoded = hash.slice(3);
  if (!encoded) return;
  try {
    const b64 = encoded.replaceAll("-", "+").replaceAll("_", "/");
    const pad = b64.length % 4 === 0 ? "" : "=".repeat(4 - (b64.length % 4));
    const bin = atob(b64 + pad);
    const bytes = new Uint8Array(bin.length);
    for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
    const stream = new Blob([bytes]).stream().pipeThrough(new DecompressionStream("gzip"));
    const json = await new Response(stream).text();
    const data = JSON.parse(json);
    if (!data || data.v !== 1 || !Array.isArray(data.tracks)) return;

    const titleEl = document.getElementById("pl-title");
    const metaEl = document.getElementById("pl-meta");
    const listEl = document.getElementById("pl-tracks");
    const openIntent = document.getElementById("cta-intent");
    const openScheme = document.getElementById("cta-scheme");
    if (titleEl) titleEl.textContent = data.name || "Playlist compartida";
    if (metaEl) {
      const count = data.tracks.length;
      const owner = data.owner ? " · por " + data.owner : "";
      metaEl.textContent = count + (count === 1 ? " canción" : " canciones") + owner;
    }
    if (openScheme) openScheme.href = "sonoraremix://import?d=" + encodeURIComponent(encoded);
    if (openIntent) {
      openIntent.href = "intent://sonoraremix.jgxdigital.com/p?d=" + encodeURIComponent(encoded) + "#Intent;scheme=https;package=io.github.jaimepa17.sonoraremix;S.browser_fallback_url=https%3A%2F%2Fsonoraremix.jgxdigital.com%2F;end";
    }
    if (listEl) {
      listEl.textContent = "";
      data.tracks.forEach((t, i) => {
        const li = document.createElement("li");
        li.className = "track";

        const idx = document.createElement("span");
        idx.className = "track-idx";
        idx.textContent = String(i + 1);
        li.appendChild(idx);

        const ph = document.createElement("div");
        ph.className = "track-cover track-cover-placeholder";
        ph.textContent = "♪";
        li.appendChild(ph);

        const meta = document.createElement("div");
        meta.className = "track-meta";
        const tt = document.createElement("div");
        tt.className = "track-title";
        tt.textContent = t.title || "";
        const ts = document.createElement("div");
        ts.className = "track-sub";
        ts.textContent = (t.artists || "Artista desconocido") + (t.album ? " · " + t.album : "");
        meta.appendChild(tt);
        meta.appendChild(ts);
        li.appendChild(meta);

        const badge = document.createElement("span");
        badge.className = "source-badge " + (t.source === "SPOTIFY" ? "badge-spotify" : t.source === "YOU_TUBE" ? "badge-youtube" : "badge-local");
        badge.textContent = t.source === "SPOTIFY" ? "Spotify" : t.source === "YOU_TUBE" ? "YouTube Music" : "Local";
        li.appendChild(badge);

        listEl.appendChild(li);
      });
    }
  } catch (e) {
    console.error("Failed to decode stateless playlist", e);
  }
})();
</script>`
    : "";

  return `<!doctype html>
<html lang="es">
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <title>${escapeHtml(title)}</title>
  <meta name="description" content="${escapeHtml(description)}">
  <meta property="og:title" content="${escapeHtml(playlist?.name ?? "Playlist compartida")}">
  <meta property="og:description" content="${escapeHtml(description)}">
  <meta property="og:type" content="music.playlist">
  <meta property="og:url" content="${escapeHtml(pageUrl)}">
  ${ogImage ? `<meta property="og:image" content="${escapeHtml(ogImage)}">` : ""}
  <meta name="twitter:card" content="${ogImage ? "summary_large_image" : "summary"}">
  <meta name="theme-color" content="#0B0B0F">
  <link rel="icon" type="image/svg+xml" href="/favicon.svg">
  <link rel="shortcut icon" href="/favicon.svg">
  <style>
    :root {
      --bg: #09090B;
      --surface: #111115;
      --surface-2: #18181E;
      --border: #2E2E38;
      --text: #F4F4F6;
      --muted: #A1A1AA;
      --coral: #FF5C77;
      --amber: #F59E0B;
      --cyan: #2DD4BF;
      --spotify: #1DB954;
      --youtube: #FF4E45;
      --local: #34D399;
    }
    * { box-sizing: border-box; margin: 0; padding: 0; }
    body {
      font-family: system-ui, -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
      background:
        radial-gradient(800px 450px at 20% -10%, rgba(255, 94, 108, 0.16), transparent 60%),
        var(--bg);
      color: var(--text);
      line-height: 1.5;
      min-height: 100vh;
    }
    .container { max-width: 780px; margin: 0 auto; padding: 28px 18px 64px; }
    .topbar {
      display: flex;
      justify-content: space-between;
      align-items: center;
      margin-bottom: 28px;
    }
    .brand {
      display: flex;
      align-items: center;
      gap: 10px;
      color: var(--text);
      text-decoration: none;
      font-weight: 700;
    }
    .brand-dot {
      width: 12px; height: 12px; border-radius: 999px;
      background: linear-gradient(135deg, var(--coral), var(--amber));
    }
    .hero-card {
      background: var(--surface);
      border: 1px solid var(--border);
      border-radius: 20px;
      padding: 24px;
      margin-bottom: 20px;
    }
    .hero-top {
      display: flex;
      gap: 18px;
      align-items: center;
      flex-wrap: wrap;
    }
    .cover {
      width: 88px; height: 88px; border-radius: 14px;
      object-fit: cover;
      background: var(--surface-2);
      display: flex; align-items: center; justify-content: center;
      font-size: 2rem; color: var(--coral);
      flex-shrink: 0;
    }
    h1 { font-size: 1.65rem; letter-spacing: -0.02em; margin-bottom: 4px; }
    .meta { color: var(--muted); font-size: 0.92rem; }
    .cta-row { display: flex; flex-wrap: wrap; gap: 10px; margin-top: 20px; }
    .btn {
      display: inline-flex; align-items: center; justify-content: center;
      padding: 12px 18px; border-radius: 12px;
      font-weight: 600; font-size: 0.94rem; text-decoration: none;
    }
    .btn-primary {
      background: linear-gradient(135deg, var(--coral), #FF3D5A);
      color: #fff;
    }
    .btn-secondary {
      background: var(--surface-2);
      color: var(--text);
      border: 1px solid var(--border);
    }
    .scheme-hint {
      margin-top: 10px;
      font-size: 0.82rem;
      color: var(--muted);
    }
    .scheme-hint a { color: var(--cyan); text-decoration: none; }
    .tracks {
      list-style: none;
      background: var(--surface);
      border: 1px solid var(--border);
      border-radius: 18px;
      overflow: hidden;
    }
    .track {
      display: flex;
      align-items: center;
      gap: 12px;
      padding: 12px 16px;
      border-bottom: 1px solid var(--border);
    }
    .track:last-child { border-bottom: none; }
    .track-idx { width: 22px; text-align: right; color: var(--muted); font-size: 0.85rem; flex-shrink: 0; }
    .track-cover { width: 42px; height: 42px; border-radius: 8px; object-fit: cover; flex-shrink: 0; }
    .track-cover-placeholder {
      background: var(--surface-2); color: var(--muted);
      display: flex; align-items: center; justify-content: center;
    }
    .track-meta { min-width: 0; flex: 1; }
    .track-title { font-weight: 600; font-size: 0.95rem; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
    .track-sub { color: var(--muted); font-size: 0.82rem; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
    .source-badge {
      font-size: 0.72rem; font-weight: 700; padding: 3px 8px; border-radius: 999px; flex-shrink: 0;
    }
    .badge-spotify { background: rgba(29, 185, 84, 0.14); color: var(--spotify); }
    .badge-youtube { background: rgba(255, 78, 69, 0.14); color: var(--youtube); }
    .badge-local { background: rgba(52, 211, 153, 0.14); color: var(--local); }
    .track-dur { color: var(--muted); font-size: 0.82rem; flex-shrink: 0; }
    .track-link {
      color: var(--muted); text-decoration: none; padding: 6px 8px; border-radius: 8px;
      border: 1px solid var(--border); font-size: 0.85rem; flex-shrink: 0;
    }
    .track-link:hover { color: var(--text); border-color: rgba(255,255,255,0.22); }
  </style>
</head>
<body>
  <div class="container">
    <nav class="topbar">
      <a class="brand" href="/">
        <svg width="24" height="24" viewBox="0 0 64 64" aria-hidden="true">
          <rect width="64" height="64" rx="16" fill="#0F0F12" stroke="#2E2E38" stroke-width="2"/>
          <path d="M13.33 27.33V36.67" stroke="#FAFAFA" stroke-width="4.6" stroke-linecap="round"/>
          <path d="M22.67 20.33V43.67" stroke="#FAFAFA" stroke-width="4.6" stroke-linecap="round"/>
          <path d="M32 13.33V50.67" stroke="#FF5C77" stroke-width="4.6" stroke-linecap="round"/>
          <path d="M41.33 20.33V43.67" stroke="#FAFAFA" stroke-width="4.6" stroke-linecap="round"/>
          <path d="M50.67 27.33V36.67" stroke="#FAFAFA" stroke-width="4.6" stroke-linecap="round"/>
        </svg>
        <span>Sonora Remix</span>
      </a>
      <a class="btn btn-secondary" href="/" style="padding: 8px 14px; font-size: 0.85rem;">Descargar app</a>
    </nav>

    <section class="hero-card">
      <div class="hero-top">
        ${
          ogImage
            ? `<img class="cover" src="${escapeHtml(ogImage)}" alt="">`
            : `<div class="cover" aria-hidden="true">♫</div>`
        }
        <div>
          <h1 id="pl-title">${escapeHtml(playlist?.name ?? "Playlist compartida")}</h1>
          <p id="pl-meta" class="meta">${escapeHtml(description)}</p>
          ${sourceChips ? `<div style="display:flex;flex-wrap:wrap;gap:6px;margin-top:10px">${sourceChips}</div>` : ""}
        </div>
      </div>
      <div class="cta-row">
        <a id="cta-intent" class="btn btn-primary" href="${escapeHtml(intentUrl)}">Abrir en Sonora Remix</a>
        <button id="cta-copy" type="button" class="btn btn-secondary" style="cursor:pointer">Copiar enlace</button>
        <a class="btn btn-secondary" href="/">Descargar Sonora Remix</a>
      </div>
      <p class="scheme-hint">
        Si el botón no abre la app, prueba el <a id="cta-scheme" href="${escapeHtml(deepLink)}">enlace directo</a>.
      </p>
    </section>

    <ul id="pl-tracks" class="tracks">
      ${tracksHtml}
    </ul>
  </div>
  ${clientHashScript}
  <script>
  (function () {
    const copyBtn = document.getElementById("cta-copy");
    if (!copyBtn || !navigator.clipboard) return;
    copyBtn.addEventListener("click", async () => {
      try {
        await navigator.clipboard.writeText(location.href);
        copyBtn.textContent = "¡Copiado!";
        setTimeout(() => { copyBtn.textContent = "Copiar enlace"; }, 1800);
      } catch {}
    });
  })();
  </script>
</body>
</html>`;
}
