import type { SharedPlaylistPayload, SharedTrack, TrackSource } from "./types";

const VALID_SOURCES = new Set<TrackSource>(["SPOTIFY", "YOU_TUBE", "LOCAL"]);
const ID_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";

/** Escapes HTML special characters to prevent XSS in SSR templates. */
export function escapeHtml(input: string): string {
  return input
    .replaceAll("&", "&amp;")
    .replaceAll("<", "&lt;")
    .replaceAll(">", "&gt;")
    .replaceAll('"', "&quot;")
    .replaceAll("'", "&#39;");
}

/** Validates that a URL uses http or https, returning null otherwise. */
export function sanitizeUrl(url: string | null | undefined): string | null {
  if (!url || typeof url !== "string") return null;
  try {
    const parsed = new URL(url.trim());
    if (parsed.protocol === "https:" || parsed.protocol === "http:") {
      return parsed.toString();
    }
    return null;
  } catch {
    return null;
  }
}

/** Generates a cryptographically random URL-safe ID of the given length. */
export function generateShortId(length = 9): string {
  const bytes = new Uint8Array(length);
  crypto.getRandomValues(bytes);
  let out = "";
  for (let i = 0; i < length; i++) {
    out += ID_ALPHABET[bytes[i] % ID_ALPHABET.length];
  }
  return out;
}

/** Formats duration in milliseconds as m:ss. */
export function formatDuration(ms: number | null | undefined): string {
  if (!ms || !Number.isFinite(ms) || ms <= 0) return "";
  const totalSeconds = Math.floor(ms / 1000);
  const minutes = Math.floor(totalSeconds / 60);
  const seconds = totalSeconds % 60;
  return `${minutes}:${seconds.toString().padStart(2, "0")}`;
}

/** Returns a direct web link for a track based on its source and id. */
export function trackExternalUrl(track: SharedTrack): string | null {
  const safeUrl = sanitizeUrl(track.url);
  if (safeUrl) return safeUrl;
  if (track.source === "SPOTIFY" && track.id) {
    return `https://open.spotify.com/track/${encodeURIComponent(track.id)}`;
  }
  if (track.source === "YOU_TUBE" && track.id) {
    return `https://music.youtube.com/watch?v=${encodeURIComponent(track.id)}`;
  }
  return null;
}

/** Validates an untrusted JSON object against the SharedPlaylistPayload v1 schema. */
export function validatePayload(
  data: unknown,
): { ok: true; payload: SharedPlaylistPayload } | { ok: false; error: string } {
  if (!data || typeof data !== "object" || Array.isArray(data)) {
    return { ok: false, error: "Payload must be a JSON object" };
  }

  const obj = data as Record<string, unknown>;
  if (obj.v !== 1) {
    return { ok: false, error: "Unsupported payload version (expected v === 1)" };
  }

  if (typeof obj.name !== "string" || obj.name.trim().length === 0) {
    return { ok: false, error: "Playlist name is required" };
  }

  if (!Array.isArray(obj.tracks) || obj.tracks.length < 1 || obj.tracks.length > 500) {
    return { ok: false, error: "tracks must contain between 1 and 500 items" };
  }

  const tracks: SharedTrack[] = [];
  for (let i = 0; i < obj.tracks.length; i++) {
    const raw = obj.tracks[i];
    if (!raw || typeof raw !== "object" || Array.isArray(raw)) {
      return { ok: false, error: `tracks[${i}] must be an object` };
    }
    const t = raw as Record<string, unknown>;
    const source = typeof t.source === "string" && VALID_SOURCES.has(t.source as TrackSource)
      ? (t.source as TrackSource)
      : null;
    if (!source) {
      return { ok: false, error: `tracks[${i}].source must be SPOTIFY, YOU_TUBE, or LOCAL` };
    }
    if (typeof t.id !== "string" || t.id.length === 0) {
      return { ok: false, error: `tracks[${i}].id is required` };
    }
    if (typeof t.title !== "string" || t.title.length === 0) {
      return { ok: false, error: `tracks[${i}].title is required` };
    }
    tracks.push({
      source,
      id: t.id,
      title: t.title,
      artists: typeof t.artists === "string" ? t.artists : "",
      album: typeof t.album === "string" ? t.album : null,
      durationMs: typeof t.durationMs === "number" ? t.durationMs : null,
      coverUrl: sanitizeUrl(typeof t.coverUrl === "string" ? t.coverUrl : null),
      url: sanitizeUrl(typeof t.url === "string" ? t.url : null),
      packAudio: typeof t.packAudio === "string" ? t.packAudio : null,
      packCover: typeof t.packCover === "string" ? t.packCover : null,
      packLyrics: typeof t.packLyrics === "string" ? t.packLyrics : null,
    });
  }

  const source =
    typeof obj.source === "string" && VALID_SOURCES.has(obj.source as TrackSource)
      ? (obj.source as TrackSource)
      : undefined;

  return {
    ok: true,
    payload: {
      v: 1,
      name: obj.name.trim(),
      owner: typeof obj.owner === "string" ? obj.owner.trim() : null,
      mixed: typeof obj.mixed === "boolean" ? obj.mixed : undefined,
      source,
      sourcePlaylistId: typeof obj.sourcePlaylistId === "string" ? obj.sourcePlaylistId : null,
      sourceUrl: sanitizeUrl(typeof obj.sourceUrl === "string" ? obj.sourceUrl : null),
      coverUrl: sanitizeUrl(typeof obj.coverUrl === "string" ? obj.coverUrl : null),
      createdAt: typeof obj.createdAt === "number" ? obj.createdAt : null,
      tracks,
    },
  };
}

/** Decodes a base64url(gzip(json)) stateless payload string. */
export async function decodeStatelessPayload(encoded: string): Promise<SharedPlaylistPayload> {
  const base64 = encoded.replaceAll("-", "+").replaceAll("_", "/");
  const pad = base64.length % 4 === 0 ? "" : "=".repeat(4 - (base64.length % 4));
  const binary = atob(base64 + pad);
  const bytes = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i++) {
    bytes[i] = binary.charCodeAt(i);
  }

  const stream = new Blob([bytes]).stream().pipeThrough(new DecompressionStream("gzip"));
  const text = await new Response(stream).text();
  const parsed: unknown = JSON.parse(text);
  const validated = validatePayload(parsed);
  if (!validated.ok) {
    throw new Error(validated.error);
  }
  return validated.payload;
}
