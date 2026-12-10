//! Persistent SQLite index of Android Storage Access Framework (SAF) roots and audio files.
//!
//! Nothing is scanned at startup: roots and tracks enter this store only when the listener picks a
//! folder or audio files through Android's document picker.

use std::collections::{BTreeMap, HashMap};
use std::path::PathBuf;
use std::sync::Arc;
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use anyhow::{Context as _, Result};
use music::{
    Album, AlbumDetail, Artist, ArtistRef, ItemId, SavedArtist, Track, TrackId, TrackSource,
};
use rusqlite::{Connection, params};
use storage::Database;

const SAF_SCHEMA: &str = "
    CREATE TABLE IF NOT EXISTS saf_roots (
        uri TEXT PRIMARY KEY,
        label TEXT NOT NULL,
        added_at INTEGER NOT NULL
    );
    CREATE TABLE IF NOT EXISTS saf_tracks (
        uri TEXT PRIMARY KEY,
        root_uri TEXT NOT NULL,
        title TEXT NOT NULL,
        artist TEXT NOT NULL,
        album TEXT NOT NULL,
        duration_ms INTEGER NOT NULL,
        track_number INTEGER,
        cover_path TEXT,
        added_at INTEGER NOT NULL
    );
    CREATE INDEX IF NOT EXISTS saf_tracks_root
        ON saf_tracks (root_uri);
";

/// Metadata for one SAF root folder or single-file collection registered by the listener.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct SafRoot {
    pub uri: String,
    pub label: String,
    pub track_count: u32,
}

/// Raw audio metadata extracted on Android after the listener selects a `content://` URI.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct SafTrackEntry {
    pub uri: String,
    pub root_uri: String,
    pub title: String,
    pub artist: String,
    pub album: String,
    pub duration_ms: u64,
    pub track_number: Option<u32>,
    pub cover_path: Option<String>,
}

/// SQLite-backed library storage for listener-imported Android SAF tracks, albums and artists.
#[derive(Clone)]
pub struct SafStore {
    database: Database,
}

impl SafStore {
    /// Opens the SAF index inside Sonora's application `database` and ensures its tables exist.
    pub fn new(database: Database) -> Result<Self> {
        let store = Self { database };
        store.ensure_schema()?;
        Ok(store)
    }

    fn ensure_schema(&self) -> Result<()> {
        self.database
            .open()?
            .execute_batch(SAF_SCHEMA)
            .context("cannot initialize SAF library tables")
    }

    fn open(&self) -> Result<Connection> {
        let conn = self.database.open()?;
        conn.execute_batch(SAF_SCHEMA)
            .context("cannot initialize SAF library tables")?;
        Ok(conn)
    }

    /// Registers `root_uri` (`root_label`) and upserts `entries` into the SAF library index.
    pub fn import_tracks(
        &self,
        root_uri: &str,
        root_label: &str,
        entries: &[SafTrackEntry],
    ) -> Result<u32> {
        let now = unix_seconds();
        let mut conn = self.open()?;
        let tx = conn.transaction().context("cannot begin SAF import")?;
        tx.execute(
            "INSERT INTO saf_roots (uri, label, added_at)
             VALUES (?1, ?2, ?3)
             ON CONFLICT(uri) DO UPDATE SET label = excluded.label",
            params![root_uri, root_label, now],
        )
        .context("cannot save SAF root folder")?;

        let mut inserted = 0u32;
        for entry in entries {
            let track_number = entry.track_number.map(i64::from);
            let duration_ms = i64::try_from(entry.duration_ms).unwrap_or(i64::MAX);
            tx.execute(
                "INSERT INTO saf_tracks (
                    uri, root_uri, title, artist, album, duration_ms, track_number, cover_path, added_at
                 ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9)
                 ON CONFLICT(uri) DO UPDATE SET
                    root_uri = excluded.root_uri,
                    title = excluded.title,
                    artist = excluded.artist,
                    album = excluded.album,
                    duration_ms = excluded.duration_ms,
                    track_number = excluded.track_number,
                    cover_path = excluded.cover_path",
                params![
                    entry.uri,
                    entry.root_uri,
                    clean_text(&entry.title, "Unknown track"),
                    clean_text(&entry.artist, "Unknown artist"),
                    clean_text(&entry.album, "Unknown album"),
                    duration_ms,
                    track_number,
                    entry.cover_path,
                    now,
                ],
            )
            .context("cannot save imported SAF track")?;
            inserted = inserted.saturating_add(1);
        }
        tx.commit().context("cannot commit SAF import")?;
        Ok(inserted)
    }

    /// Lists every SAF root registered by the listener with its current indexed track count.
    pub fn list_roots(&self) -> Result<Vec<SafRoot>> {
        let conn = self.open()?;
        let mut stmt = conn
            .prepare(
                "SELECT r.uri, r.label, COUNT(t.uri)
                 FROM saf_roots r
                 LEFT JOIN saf_tracks t ON t.root_uri = r.uri
                 GROUP BY r.uri, r.label, r.added_at
                 ORDER BY r.added_at DESC",
            )
            .context("cannot query SAF roots")?;
        let rows = stmt
            .query_map([], |row| {
                let count: i64 = row.get(2)?;
                Ok(SafRoot {
                    uri: row.get(0)?,
                    label: row.get(1)?,
                    track_count: u32::try_from(count).unwrap_or(u32::MAX),
                })
            })
            .context("cannot read SAF roots")?;
        rows.collect::<rusqlite::Result<Vec<_>>>()
            .context("cannot collect SAF roots")
    }

    /// Removes `root_uri` and every SAF track belonging to it from the local index.
    pub fn remove_root(&self, root_uri: &str) -> Result<()> {
        let mut conn = self.open()?;
        let tx = conn
            .transaction()
            .context("cannot begin SAF root removal")?;
        tx.execute(
            "DELETE FROM saf_tracks WHERE root_uri = ?1",
            params![root_uri],
        )
        .context("cannot remove SAF tracks")?;
        tx.execute("DELETE FROM saf_roots WHERE uri = ?1", params![root_uri])
            .context("cannot remove SAF root")?;
        tx.commit().context("cannot commit SAF root removal")
    }

    /// Reads every imported SAF track ordered newest import first.
    pub fn tracks(&self) -> Result<Vec<Track>> {
        let conn = self.open()?;
        let mut stmt = conn
            .prepare(
                "SELECT uri, title, artist, album, duration_ms, track_number, cover_path, added_at
                 FROM saf_tracks
                 ORDER BY added_at DESC, album COLLATE NOCASE ASC, track_number ASC, title COLLATE NOCASE ASC",
            )
            .context("cannot query SAF tracks")?;
        let rows = stmt
            .query_map([], |row| {
                let uri: String = row.get(0)?;
                let title: String = row.get(1)?;
                let artist: String = row.get(2)?;
                let album: String = row.get(3)?;
                let duration_ms: i64 = row.get(4)?;
                let track_number: Option<i64> = row.get(5)?;
                let cover_path: Option<String> = row.get(6)?;
                let added_at: i64 = row.get(7)?;
                Ok(build_track(
                    StoredTrack {
                        uri,
                        title,
                        artist,
                        album,
                        duration_ms: u64::try_from(duration_ms).unwrap_or(0),
                        track_number: track_number
                            .and_then(|n| u32::try_from(n).ok())
                            .unwrap_or(0),
                        cover_path,
                    },
                    added_at,
                ))
            })
            .context("cannot read SAF tracks")?;
        rows.collect::<rusqlite::Result<Vec<_>>>()
            .context("cannot collect SAF tracks")
    }

    /// Looks up one imported SAF track by its `content://` URI string.
    pub fn track_by_uri(&self, uri: &str) -> Result<Option<Track>> {
        let tracks = self.tracks()?;
        Ok(tracks.into_iter().find(|track| {
            track
                .id
                .as_ref()
                .and_then(TrackId::local)
                .is_some_and(|path| path.to_string_lossy() == uri)
        }))
    }

    /// Groups indexed SAF tracks into local albums.
    pub fn albums(&self) -> Result<Vec<Album>> {
        let tracks = self.tracks()?;
        Ok(group_albums(&tracks))
    }

    /// Resolves one SAF local album and its sorted tracks by `album_id`.
    pub fn album_detail(&self, album_id: &str) -> Result<Option<AlbumDetail>> {
        let tracks = self.tracks()?;
        let Some(album) = group_albums(&tracks)
            .into_iter()
            .find(|album| album.id.as_str() == album_id)
        else {
            return Ok(None);
        };
        let mut album_tracks: Vec<Track> = tracks
            .into_iter()
            .filter(|track| track.album_id.as_ref().map(ItemId::as_str) == Some(album_id))
            .collect();
        album_tracks.sort_by(|a, b| {
            (a.disc_number, a.track_number, &a.name).cmp(&(b.disc_number, b.track_number, &b.name))
        });
        Ok(Some(AlbumDetail {
            album,
            tracks: album_tracks,
            release_at: None,
        }))
    }

    /// Groups indexed SAF tracks into local artists.
    pub fn artists(&self) -> Result<Vec<SavedArtist>> {
        let tracks = self.tracks()?;
        Ok(group_artists(&tracks))
    }

    /// Resolves one SAF local artist and their tracks/albums by `artist_id`.
    pub fn artist_detail(&self, artist_id: &str) -> Result<Option<Artist>> {
        let tracks = self.tracks()?;
        let matching_tracks: Vec<Track> = tracks
            .iter()
            .filter(|track| {
                track
                    .artist_refs
                    .iter()
                    .any(|artist| artist.id.as_ref().map(ItemId::as_str) == Some(artist_id))
            })
            .cloned()
            .collect();
        let Some(first) = matching_tracks.first() else {
            return Ok(None);
        };
        let name = first
            .artist_refs
            .iter()
            .find(|artist| artist.id.as_ref().map(ItemId::as_str) == Some(artist_id))
            .map(|artist| artist.name.clone())
            .unwrap_or_else(|| first.artists.to_string());
        let cover = matching_tracks
            .iter()
            .find_map(|track| track.cover.as_deref().map(str::to_owned));
        let albums = group_albums(&matching_tracks);
        Ok(Some(Artist {
            name,
            cover_large: cover,
            banner: None,
            biography: None,
            monthly_listeners: None,
            followers: None,
            top_tracks: matching_tracks,
            albums,
            upcoming_release: None,
        }))
    }

    /// Searches indexed SAF tracks, albums and artists matching `query` case-insensitively.
    pub fn search(&self, query: &str) -> Result<(Vec<Track>, Vec<Album>, Vec<SavedArtist>)> {
        let needle = query.trim().to_lowercase();
        if needle.is_empty() {
            return Ok((Vec::new(), Vec::new(), Vec::new()));
        }
        let all_tracks = self.tracks()?;
        let tracks: Vec<Track> = all_tracks
            .iter()
            .filter(|track| {
                track.name.to_lowercase().contains(&needle)
                    || track.artists.to_lowercase().contains(&needle)
                    || track.album.to_lowercase().contains(&needle)
            })
            .cloned()
            .collect();
        let albums: Vec<Album> = group_albums(&all_tracks)
            .into_iter()
            .filter(|album| {
                album.name.to_lowercase().contains(&needle)
                    || album.artists.to_lowercase().contains(&needle)
            })
            .collect();
        let artists: Vec<SavedArtist> = group_artists(&all_tracks)
            .into_iter()
            .filter(|artist| artist.name.to_lowercase().contains(&needle))
            .collect();
        Ok((tracks, albums, artists))
    }
}

struct StoredTrack {
    uri: String,
    title: String,
    artist: String,
    album: String,
    duration_ms: u64,
    track_number: u32,
    cover_path: Option<String>,
}

fn build_track(row: StoredTrack, added_at: i64) -> Track {
    let artist_id = saf_artist_id(&row.artist);
    let album_id = saf_album_id(&row.artist, &row.album);
    let cover = row.cover_path.map(|path| format!("file://{path}").into());
    let mut track = Track {
        id: Some(TrackId::Local(PathBuf::from(row.uri))),
        name: row.title,
        subtitle_len: 0,
        playable: true,
        artists: Arc::from(row.artist.as_str()),
        artist_refs: Arc::from(vec![ArtistRef {
            name: row.artist.clone(),
            id: Some(ItemId::local(artist_id)),
            channel: false,
        }]),
        album: Arc::from(row.album.as_str()),
        album_artist: Arc::from(row.artist.as_str()),
        album_id: Some(ItemId::local(album_id)),
        cover,
        duration: Duration::from_millis(row.duration_ms),
        added_at: Some(added_at),
        release_date: None,
        popularity: 0,
        explicit: false,
        track_number: row.track_number,
        disc_number: 1,
        genres: Vec::new(),
        meta: Default::default(),
    };
    track
        .meta
        .edit(|meta| meta.source = Some(TrackSource::Local));
    track
}

fn group_albums(tracks: &[Track]) -> Vec<Album> {
    let mut by_id: BTreeMap<String, Vec<&Track>> = BTreeMap::new();
    for track in tracks {
        let Some(album_id) = track.album_id.as_ref().map(ItemId::as_str) else {
            continue;
        };
        by_id.entry(album_id.to_owned()).or_default().push(track);
    }
    by_id
        .into_iter()
        .filter_map(|(id, group)| {
            let first = *group.first()?;
            let cover = group
                .iter()
                .find_map(|track| track.cover.as_deref().map(str::to_owned));
            let added_at = group.iter().filter_map(|track| track.added_at).max();
            Some(Album {
                id: ItemId::local(id),
                name: first.album.to_string(),
                artists: first.album_artist.to_string(),
                artist_refs: first.artist_refs.iter().cloned().collect(),
                cover: cover.clone(),
                cover_large: cover,
                release_type: Default::default(),
                year: 0,
                track_count: u32::try_from(group.len()).unwrap_or(u32::MAX),
                release_date: None,
                label: String::new(),
                copyrights: Vec::new(),
                added_at,
            })
        })
        .collect()
}

fn group_artists(tracks: &[Track]) -> Vec<SavedArtist> {
    let mut by_id: HashMap<String, SavedArtist> = HashMap::new();
    for track in tracks {
        for artist in track.artist_refs.iter() {
            let Some(id) = artist.id.as_ref().map(ItemId::as_str) else {
                continue;
            };
            by_id.entry(id.to_owned()).or_insert_with(|| SavedArtist {
                id: ItemId::local(id),
                name: artist.name.clone(),
                cover: track.cover.as_deref().map(str::to_owned),
                added_at: track.added_at,
            });
        }
    }
    let mut artists: Vec<SavedArtist> = by_id.into_values().collect();
    artists.sort_by_key(|a| a.name.to_lowercase());
    artists
}

fn clean_text(raw: &str, fallback: &str) -> String {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        fallback.to_owned()
    } else {
        trimmed.to_owned()
    }
}

fn saf_artist_id(artist: &str) -> String {
    format!(
        "{}saf-{:016x}",
        music::LOCAL_ARTIST_PREFIX,
        fnv1a_lower(artist)
    )
}

fn saf_album_id(artist: &str, album: &str) -> String {
    let combined = format!("{}\0{}", artist.trim(), album.trim());
    format!(
        "{}saf-{:016x}",
        music::LOCAL_ALBUM_PREFIX,
        fnv1a_lower(&combined)
    )
}

fn fnv1a_lower(text: &str) -> u64 {
    let mut hash = 0xcbf2_9ce4_8422_2325u64;
    for byte in text.trim().to_lowercase().as_bytes() {
        hash ^= u64::from(*byte);
        hash = hash.wrapping_mul(0x0100_0000_01b3);
    }
    hash
}

fn unix_seconds() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|duration| i64::try_from(duration.as_secs()).unwrap_or(i64::MAX))
        .unwrap_or(0)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn imports_queries_and_removes_saf_roots() {
        let dir = tempfile::tempdir().unwrap();
        let db = Database::at(dir.path().join("state.sqlite"));
        let store = SafStore::new(db).unwrap();

        let count = store
            .import_tracks(
                "content://tree/music",
                "Music",
                &[
                    SafTrackEntry {
                        uri: "content://tree/music/doc/1".to_owned(),
                        root_uri: "content://tree/music".to_owned(),
                        title: "Intro".to_owned(),
                        artist: "Artist One".to_owned(),
                        album: "First Record".to_owned(),
                        duration_ms: 180_000,
                        track_number: Some(1),
                        cover_path: None,
                    },
                    SafTrackEntry {
                        uri: "content://tree/music/doc/2".to_owned(),
                        root_uri: "content://tree/music".to_owned(),
                        title: "Finale".to_owned(),
                        artist: "Artist One".to_owned(),
                        album: "First Record".to_owned(),
                        duration_ms: 240_000,
                        track_number: Some(2),
                        cover_path: None,
                    },
                ],
            )
            .unwrap();
        assert_eq!(count, 2);

        let roots = store.list_roots().unwrap();
        assert_eq!(roots.len(), 1);
        assert_eq!(roots[0].track_count, 2);

        let tracks = store.tracks().unwrap();
        assert_eq!(tracks.len(), 2);
        assert_eq!(tracks[0].meta.source, Some(TrackSource::Local));

        let albums = store.albums().unwrap();
        assert_eq!(albums.len(), 1);
        let detail = store.album_detail(albums[0].id.as_str()).unwrap().unwrap();
        assert_eq!(detail.tracks.len(), 2);
        assert_eq!(detail.tracks[0].name, "Intro");
        assert_eq!(detail.tracks[1].name, "Finale");

        let (matched_tracks, _, _) = store.search("finale").unwrap();
        assert_eq!(matched_tracks.len(), 1);
        assert_eq!(matched_tracks[0].name, "Finale");

        store.remove_root("content://tree/music").unwrap();
        assert!(store.roots_empty_check());
    }

    impl SafStore {
        fn roots_empty_check(&self) -> bool {
            self.list_roots().unwrap().is_empty() && self.tracks().unwrap().is_empty()
        }
    }
}
