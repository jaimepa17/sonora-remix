import { describe, expect, it } from "vitest";
import { decodeStatelessPayload, escapeHtml, sanitizeUrl, validatePayload } from "../src/codec";
import worker from "../src/index";
import type { Env, SharedPlaylistPayload } from "../src/types";

function createMockEnv(): Env {
  const store = new Map<string, string>();
  const mockKv = {
    async get(key: string) {
      return store.get(key) ?? null;
    },
    async put(key: string, value: string) {
      store.set(key, value);
    },
  } as unknown as KVNamespace;

  return {
    PLAYLISTS_KV: mockKv,
    ANDROID_CERT_SHA256: "AA:BB:CC:DD",
  };
}

async function encodeStateless(payload: SharedPlaylistPayload): Promise<string> {
  const stream = new Blob([JSON.stringify(payload)])
    .stream()
    .pipeThrough(new CompressionStream("gzip"));
  const buf = new Uint8Array(await new Response(stream).arrayBuffer());
  let bin = "";
  for (const b of buf) bin += String.fromCharCode(b);
  return btoa(bin).replaceAll("+", "-").replaceAll("/", "_").replaceAll("=", "");
}

const SAMPLE_PAYLOAD: SharedPlaylistPayload = {
  v: 1,
  name: 'Roadtrip <script>alert("xss")</script>',
  owner: "Jaime",
  mixed: true,
  source: "LOCAL",
  tracks: [
    {
      source: "SPOTIFY",
      id: "4cOdK2wGLETKBW3PvgPWqT",
      title: "Never Gonna Give You Up",
      artists: "Rick Astley",
      durationMs: 213573,
    },
    {
      source: "YOU_TUBE",
      id: "dQw4w9WgXcQ",
      title: "Song Two",
      artists: "Artist Two",
    },
  ],
};

describe("codec", () => {
  it("escapes HTML special characters", () => {
    expect(escapeHtml(`<script>"a"&'b'</script>`)).toBe(
      "&lt;script&gt;&quot;a&quot;&amp;&#39;b&#39;&lt;/script&gt;",
    );
  });

  it("rejects non-http(s) URLs", () => {
    expect(sanitizeUrl("javascript:alert(1)")).toBeNull();
    expect(sanitizeUrl("https://example.com/a.png")).toBe("https://example.com/a.png");
  });

  it("validates v1 payload and rejects invalid ones", () => {
    expect(validatePayload(SAMPLE_PAYLOAD).ok).toBe(true);
    expect(validatePayload({ ...SAMPLE_PAYLOAD, v: 2 }).ok).toBe(false);
    expect(validatePayload({ ...SAMPLE_PAYLOAD, tracks: [] }).ok).toBe(false);
  });

  it("decodes stateless gzip+base64url payload", async () => {
    const encoded = await encodeStateless(SAMPLE_PAYLOAD);
    const decoded = await decodeStatelessPayload(encoded);
    expect(decoded.name).toBe(SAMPLE_PAYLOAD.name);
    expect(decoded.tracks).toHaveLength(2);
  });
});

describe("worker endpoints", () => {
  it("handles POST /api/playlists, GET /api/playlists/:id, and GET /s/:id", async () => {
    const env = createMockEnv();

    const createRes = await worker.fetch(
      new Request("https://sonoraremix.jgxdigital.com/api/playlists", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(SAMPLE_PAYLOAD),
      }),
      env,
    );
    expect(createRes.status).toBe(201);
    const created = (await createRes.json()) as { id: string; url: string; expiresAt: string };
    expect(created.id).toHaveLength(9);
    expect(created.url).toBe(`https://sonoraremix.jgxdigital.com/s/${created.id}`);

    const getJsonRes = await worker.fetch(
      new Request(`https://sonoraremix.jgxdigital.com/api/playlists/${created.id}`),
      env,
    );
    expect(getJsonRes.status).toBe(200);
    expect(getJsonRes.headers.get("Access-Control-Allow-Origin")).toBe("*");

    const getPageRes = await worker.fetch(
      new Request(`https://sonoraremix.jgxdigital.com/s/${created.id}`),
      env,
    );
    expect(getPageRes.status).toBe(200);
    const html = await getPageRes.text();
    expect(html).toContain("&lt;script&gt;alert(&quot;xss&quot;)&lt;/script&gt;");
    expect(html).not.toContain("<script>alert");
    expect(html).toContain("https://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT");
    expect(html).toContain("https://music.youtube.com/watch?v=dQw4w9WgXcQ");
    expect(html).toContain(`sonoraremix://import?id=${created.id}`);
  });

  it("serves /.well-known/assetlinks.json", async () => {
    const env = createMockEnv();
    const res = await worker.fetch(
      new Request("https://sonoraremix.jgxdigital.com/.well-known/assetlinks.json"),
      env,
    );
    expect(res.status).toBe(200);
    const body = (await res.json()) as Array<{ target: { package_name: string; sha256_cert_fingerprints: string[] } }>;
    expect(body[0].target.package_name).toBe("io.github.jaimepa17.sonoraremix");
    expect(body[0].target.sha256_cert_fingerprints).toEqual(["AA:BB:CC:DD"]);
  });

  it("renders stateless /p?d=...", async () => {
    const env = createMockEnv();
    const encoded = await encodeStateless(SAMPLE_PAYLOAD);
    const res = await worker.fetch(
      new Request(`https://sonoraremix.jgxdigital.com/p?d=${encodeURIComponent(encoded)}`),
      env,
    );
    expect(res.status).toBe(200);
    const html = await res.text();
    expect(html).toContain("Never Gonna Give You Up");
  });

  it("handles CORS preflight", async () => {
    const env = createMockEnv();
    const res = await worker.fetch(
      new Request("https://sonoraremix.jgxdigital.com/api/playlists", { method: "OPTIONS" }),
      env,
    );
    expect(res.status).toBe(204);
    expect(res.headers.get("Access-Control-Allow-Origin")).toBe("*");
  });

  it("renders interactive landing page with all 4 brand themes", async () => {
    const env = createMockEnv();
    const res = await worker.fetch(new Request("https://sonoraremix.jgxdigital.com/"), env);
    expect(res.status).toBe(200);
    const html = await res.text();
    expect(html).toContain("Obsidian Coral");
    expect(html).toContain("Ámbar Hi-Fi");
    expect(html).toContain("Cian Estudio");
    expect(html).toContain("Monocromo");
    expect(html).toContain('id="sim-play"');
  });

  it("serves /favicon.svg with app icon", async () => {
    const env = createMockEnv();
    const res = await worker.fetch(new Request("https://sonoraremix.jgxdigital.com/favicon.svg"), env);
    expect(res.status).toBe(200);
    expect(res.headers.get("Content-Type")).toContain("image/svg+xml");
    const svg = await res.text();
    expect(svg).toContain("<svg");
    expect(svg).toContain("#FB7185");
  });
});
