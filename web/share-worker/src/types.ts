export type TrackSource = "SPOTIFY" | "YOU_TUBE" | "LOCAL";

export interface SharedTrack {
  source: TrackSource;
  id: string;
  title: string;
  artists: string;
  album?: string | null;
  durationMs?: number | null;
  coverUrl?: string | null;
  url?: string | null;
  packAudio?: string | null;
  packCover?: string | null;
  packLyrics?: string | null;
}

export interface SharedPlaylistPayload {
  v: 1;
  name: string;
  owner?: string | null;
  mixed?: boolean;
  source?: TrackSource;
  sourcePlaylistId?: string | null;
  sourceUrl?: string | null;
  coverUrl?: string | null;
  createdAt?: number | null;
  tracks: SharedTrack[];
}

export interface CreatePlaylistResponse {
  id: string;
  url: string;
  expiresAt: string;
}

export interface LatestReleaseInfo {
  version: string;
  downloadUrl: string;
  releaseUrl: string;
  apkName?: string;
  sizeMb?: string;
  publishedAt?: string;
  sha256Url?: string;
}

export interface Env {
  PLAYLISTS_KV: KVNamespace;
  ANDROID_CERT_SHA256: string;
}
