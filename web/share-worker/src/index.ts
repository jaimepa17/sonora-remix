import { decodeStatelessPayload, generateShortId, validatePayload } from "./codec";
import { renderLandingPage } from "./templates/landing";
import { renderPlaylistPage } from "./templates/playlist";
import type { CreatePlaylistResponse, Env, LatestReleaseInfo, SharedPlaylistPayload } from "./types";

const MAX_BODY_BYTES = 256 * 1024;
const PLAYLIST_TTL_SECONDS = 15_552_000; // 180 days
const DOMAIN = "https://sonoraremix.jgxdigital.com";
const GITHUB_LATEST_URL = "https://api.github.com/repos/jaimepa17/sonora-remix/releases/latest";

const CORS_HEADERS: Record<string, string> = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
  "Access-Control-Allow-Headers": "Content-Type",
};

function jsonResponse(data: unknown, status = 200, extraHeaders: Record<string, string> = {}): Response {
  return new Response(JSON.stringify(data), {
    status,
    headers: {
      "Content-Type": "application/json; charset=utf-8",
      ...CORS_HEADERS,
      ...extraHeaders,
    },
  });
}

function htmlResponse(html: string, status = 200): Response {
  return new Response(html, {
    status,
    headers: {
      "Content-Type": "text/html; charset=utf-8",
      "X-Content-Type-Options": "nosniff",
    },
  });
}

async function fetchLatestRelease(): Promise<LatestReleaseInfo> {
  const fallback: LatestReleaseInfo = {
    version: "latest",
    downloadUrl: "https://github.com/jaimepa17/sonora-remix/releases/latest",
    releaseUrl: "https://github.com/jaimepa17/sonora-remix/releases/latest",
  };

  try {
    const res = await fetch(GITHUB_LATEST_URL, {
      headers: {
        "User-Agent": "sonora-remix-share-worker",
        Accept: "application/vnd.github+json",
      },
      cf: {
        cacheEverything: true,
        cacheTtl: 600,
      },
    });
    if (!res.ok) return fallback;

    const data = (await res.json()) as {
      tag_name?: string;
      html_url?: string;
      published_at?: string;
      assets?: Array<{ name?: string; size?: number; browser_download_url?: string }>;
    };
    const apkAsset = data.assets?.find((a) => a.name?.endsWith(".apk"));
    const shaAsset = data.assets?.find((a) => a.name?.endsWith(".sha256"));
    const sizeMb =
      typeof apkAsset?.size === "number" && apkAsset.size > 0
        ? `${(apkAsset.size / (1024 * 1024)).toFixed(1)} MB`
        : undefined;
    const publishedAt = data.published_at ? data.published_at.slice(0, 10) : undefined;
    return {
      version: data.tag_name ?? fallback.version,
      downloadUrl: apkAsset?.browser_download_url ?? data.html_url ?? fallback.downloadUrl,
      releaseUrl: data.html_url ?? fallback.releaseUrl,
      apkName: apkAsset?.name,
      sizeMb,
      publishedAt,
      sha256Url: shaAsset?.browser_download_url,
    };
  } catch {
    return fallback;
  }
}

async function handleCreatePlaylist(request: Request, env: Env): Promise<Response> {
  const contentLength = request.headers.get("Content-Length");
  if (contentLength && Number(contentLength) > MAX_BODY_BYTES) {
    return jsonResponse({ error: "Payload exceeds 256 KB limit" }, 413);
  }

  const rawText = await request.text();
  if (new TextEncoder().encode(rawText).byteLength > MAX_BODY_BYTES) {
    return jsonResponse({ error: "Payload exceeds 256 KB limit" }, 413);
  }

  let parsed: unknown;
  try {
    parsed = JSON.parse(rawText);
  } catch {
    return jsonResponse({ error: "Invalid JSON body" }, 400);
  }

  const validation = validatePayload(parsed);
  if (!validation.ok) {
    return jsonResponse({ error: validation.error }, 400);
  }

  const id = generateShortId(9);
  await env.PLAYLISTS_KV.put(`pl:${id}`, JSON.stringify(validation.payload), {
    expirationTtl: PLAYLIST_TTL_SECONDS,
  });

  const expiresAt = new Date(Date.now() + PLAYLIST_TTL_SECONDS * 1000).toISOString();
  const body: CreatePlaylistResponse = {
    id,
    url: `${DOMAIN}/s/${id}`,
    expiresAt,
  };
  return jsonResponse(body, 201);
}

async function handleGetPlaylistJson(id: string, env: Env): Promise<Response> {
  const raw = await env.PLAYLISTS_KV.get(`pl:${id}`);
  if (!raw) {
    return jsonResponse({ error: "Playlist not found" }, 404);
  }
  return new Response(raw, {
    status: 200,
    headers: {
      "Content-Type": "application/json; charset=utf-8",
      ...CORS_HEADERS,
    },
  });
}

async function handleGetPlaylistPage(id: string, env: Env): Promise<Response> {
  const raw = await env.PLAYLISTS_KV.get(`pl:${id}`);
  if (!raw) {
    return htmlResponse(
      renderPlaylistPage({
        playlist: null,
        pageUrl: `${DOMAIN}/s/${encodeURIComponent(id)}`,
        shareId: id,
      }),
      404,
    );
  }

  const playlist = JSON.parse(raw) as SharedPlaylistPayload;
  return htmlResponse(
    renderPlaylistPage({
      playlist,
      pageUrl: `${DOMAIN}/s/${encodeURIComponent(id)}`,
      shareId: id,
    }),
  );
}

async function handleStatelessPlaylistPage(url: URL): Promise<Response> {
  const d = url.searchParams.get("d");
  if (!d) {
    return htmlResponse(
      renderPlaylistPage({
        playlist: null,
        pageUrl: `${DOMAIN}/p`,
        isClientHashMode: true,
      }),
    );
  }

  try {
    const playlist = await decodeStatelessPayload(d);
    return htmlResponse(
      renderPlaylistPage({
        playlist,
        pageUrl: `${DOMAIN}/p?d=${encodeURIComponent(d)}`,
        statelessEncoded: d,
      }),
    );
  } catch {
    return htmlResponse(
      renderPlaylistPage({
        playlist: null,
        pageUrl: `${DOMAIN}/p`,
        isClientHashMode: true,
      }),
      400,
    );
  }
}

function handleAssetLinks(env: Env): Response {
  const fingerprint = env.ANDROID_CERT_SHA256?.trim();
  const payload = [
    {
      relation: ["delegate_permission/common.handle_all_urls"],
      target: {
        namespace: "android_app",
        package_name: "io.github.jaimepa17.sonoraremix",
        sha256_cert_fingerprints: fingerprint ? [fingerprint] : [],
      },
    },
  ];
  return new Response(JSON.stringify(payload, null, 2), {
    status: 200,
    headers: {
      "Content-Type": "application/json; charset=utf-8",
      "Cache-Control": "public, max-age=300",
    },
  });
}

function handleFavicon(url: URL): Response {
  const theme = url.searchParams.get("theme");
  const accent =
    theme === "amber"
      ? "#F59E0B"
      : theme === "cyan"
        ? "#2DD4BF"
        : theme === "mono"
          ? "#EF4444"
          : "#FB7185";
  const svg = `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64" width="64" height="64">
  <rect width="64" height="64" rx="16" fill="#0F0F12"/>
  <path d="M13.33 27.33V36.67" stroke="#FAFAFA" stroke-width="4.4" stroke-linecap="round"/>
  <path d="M22.67 20.33V43.67" stroke="#FAFAFA" stroke-width="4.4" stroke-linecap="round"/>
  <path d="M32 13.33V50.67" stroke="${accent}" stroke-width="4.4" stroke-linecap="round"/>
  <path d="M41.33 20.33V43.67" stroke="#FAFAFA" stroke-width="4.4" stroke-linecap="round"/>
  <path d="M50.67 27.33V36.67" stroke="#FAFAFA" stroke-width="4.4" stroke-linecap="round"/>
</svg>`;
  return new Response(svg, {
    status: 200,
    headers: {
      "Content-Type": "image/svg+xml; charset=utf-8",
      "Cache-Control": "public, max-age=86400",
    },
  });
}

export default {
  async fetch(request: Request, env: Env): Promise<Response> {
    const url = new URL(request.url);
    const { pathname } = url;

    if (request.method === "OPTIONS" && pathname.startsWith("/api/")) {
      return new Response(null, { status: 204, headers: CORS_HEADERS });
    }

    if (request.method === "GET" && pathname === "/") {
      const release = await fetchLatestRelease();
      return htmlResponse(renderLandingPage(release));
    }

    if (request.method === "GET" && (pathname === "/favicon.svg" || pathname === "/favicon.ico")) {
      return handleFavicon(url);
    }

    if (request.method === "GET" && pathname === "/.well-known/assetlinks.json") {
      return handleAssetLinks(env);
    }

    if (request.method === "POST" && pathname === "/api/playlists") {
      return handleCreatePlaylist(request, env);
    }

    if (request.method === "GET" && pathname.startsWith("/api/playlists/")) {
      const id = pathname.slice("/api/playlists/".length).trim();
      if (!id || id.includes("/")) {
        return jsonResponse({ error: "Invalid playlist id" }, 400);
      }
      return handleGetPlaylistJson(id, env);
    }

    if (request.method === "GET" && pathname.startsWith("/s/")) {
      const id = pathname.slice("/s/".length).trim();
      if (!id || id.includes("/")) {
        return htmlResponse("Not found", 404);
      }
      return handleGetPlaylistPage(id, env);
    }

    if (request.method === "GET" && pathname === "/p") {
      return handleStatelessPlaylistPage(url);
    }

    return new Response("Not Found", { status: 404 });
  },
} satisfies ExportedHandler<Env>;
