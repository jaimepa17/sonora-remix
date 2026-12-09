use std::collections::{HashMap, HashSet};
use std::path::{Path, PathBuf};

use anyhow::{Context as _, Result};
use music::{
    ItemId, LOCAL_MIX_PREFIX, LOCAL_PLAYLIST_PREFIX, ScanReport, Track, TrackId, TrackSource,
};
use rusqlite::{Connection, OptionalExtension as _, params};
use storage::Database;

pub struct Stored {
    pub id: String,
    pub name: String,
    pub modified_at: i64,
    /// The picture the listener gave the playlist, if any.
    pub cover: Option<PathBuf>,
    /// A playlist Sonora keeps itself, which may hold tracks of any connected source.
    pub mixed: bool,
}

/// Which local favorites table a star lands in.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Starred {
    Tracks,
    Albums,
    Artists,
}

impl Starred {
    fn table(self) -> &'static str {
        match self {
            Self::Tracks => "favorites",
            Self::Albums => "favorite_albums",
            Self::Artists => "favorite_artists",
        }
    }

    fn column(self) -> &'static str {
        match self {
            Self::Tracks => "track_id",
            Self::Albums => "album_id",
            Self::Artists => "artist_id",
        }
    }
}

pub struct Store {
    database: Database,
}

impl Store {
    pub fn new(database: Database) -> Self {
        Self { database }
    }

    fn open(&self) -> Result<rusqlite::Connection> {
        self.database.open().context("cannot open local playlists")
    }

    /// Repairs durable references only for exact moves whose old paths are no longer indexed.
    pub fn reconcile(&self, report: &ScanReport, tracks: &[Track]) -> Result<()> {
        if report.moved.is_empty() && report.moved_albums.is_empty() {
            return Ok(());
        }
        let ids: HashSet<&TrackId> = tracks
            .iter()
            .filter_map(|track| track.id.as_ref())
            .collect();
        let albums: HashSet<&str> = tracks
            .iter()
            .filter_map(|track| track.album_id.as_ref().map(ItemId::as_str))
            .collect();
        let mut connection = self.open()?;
        let transaction = connection
            .transaction()
            .context("cannot repair moved music references")?;
        for (from, to) in &report.moved {
            if ids.contains(&TrackId::from(from.as_str()))
                || !ids.contains(&TrackId::from(to.as_str()))
            {
                continue;
            }
            transaction.execute(
                "UPDATE OR IGNORE playlist_tracks SET track_id = ?2 WHERE track_id = ?1",
                params![from, to],
            )?;
            transaction.execute("DELETE FROM playlist_tracks WHERE track_id = ?1", [from])?;
            transaction.execute(
                "UPDATE OR IGNORE mixed_playlist_tracks SET track_id = ?2
                 WHERE source = 'local' AND track_id = ?1",
                params![from, to],
            )?;
            transaction.execute(
                "DELETE FROM mixed_playlist_tracks WHERE source = 'local' AND track_id = ?1",
                [from],
            )?;
            transaction.execute("INSERT OR IGNORE INTO favorites (track_id, added_at) SELECT ?2, added_at FROM favorites WHERE track_id = ?1", params![from, to])?;
            transaction.execute("DELETE FROM favorites WHERE track_id = ?1", [from])?;
            transaction.execute("UPDATE OR REPLACE plays SET track_id = ?2 WHERE provider = 'local' AND track_id = ?1", params![from, to])?;
        }
        for (from, to) in &report.moved_albums {
            if albums.contains(from.as_str()) || !albums.contains(to.as_str()) {
                continue;
            }
            transaction.execute("INSERT OR IGNORE INTO favorite_albums (album_id, added_at) SELECT ?2, added_at FROM favorite_albums WHERE album_id = ?1", params![from, to])?;
            transaction.execute("DELETE FROM favorite_albums WHERE album_id = ?1", [from])?;
        }
        transaction
            .commit()
            .context("cannot commit moved music references")
    }

    /// Drops a deleted track, under each of its ids, from every playlist and from the favorites,
    /// so a later scan does not report it missing.
    pub fn forget_track(&self, track_ids: &[String]) -> Result<()> {
        let mut connection = self.open()?;
        let transaction = connection.transaction()?;
        for track_id in track_ids {
            transaction.execute(
                "DELETE FROM playlist_tracks WHERE track_id = ?1",
                [track_id],
            )?;
            transaction.execute(
                "DELETE FROM mixed_playlist_tracks WHERE source = 'local' AND track_id = ?1",
                [track_id],
            )?;
            transaction.execute("DELETE FROM favorites WHERE track_id = ?1", [track_id])?;
        }
        transaction
            .commit()
            .context("cannot forget a deleted local track")
    }

    /// Counts the playlist and favorite references whose file is gone from the configured music
    /// folders. The rows stay stored, so a file that returns takes its old place again.
    pub fn missing_tracks(&self, tracks: &[Track], roots: &[PathBuf]) -> Result<usize> {
        let ids: HashSet<&TrackId> = tracks
            .iter()
            .filter_map(|track| track.id.as_ref())
            .collect();
        let connection = self.open()?;
        let mut query = connection.prepare(
            "SELECT track_id FROM favorites
             UNION SELECT track_id FROM playlist_tracks
             UNION SELECT track_id FROM mixed_playlist_tracks WHERE source = 'local'",
        )?;
        let rows = query.query_map([], |row| row.get::<_, String>(0))?;
        let mut missing = 0;
        for id in rows {
            let id = id?;
            if !ids.contains(&TrackId::from(id.as_str()))
                && let Some(path) = super::wire::path_from_track_id(&id)
                && roots.iter().any(|root| path.starts_with(root))
            {
                missing += 1;
            }
        }
        Ok(missing)
    }

    /// The starred ids of one kind, newest first, with the moment each was starred.
    pub fn starred(&self, kind: Starred) -> Result<Vec<(String, i64)>> {
        let connection = self.open()?;
        let mut query = connection
            .prepare(&format!(
                "SELECT {}, added_at FROM {} ORDER BY added_at DESC",
                kind.column(),
                kind.table()
            ))
            .context("cannot read local favorites")?;
        let rows = query
            .query_map([], |row| Ok((row.get(0)?, row.get(1)?)))
            .context("cannot read local favorites")?;

        rows.collect::<rusqlite::Result<Vec<_>>>()
            .context("cannot read local favorites")
    }

    /// Local track IDs ordered by play count, then most recent play.
    pub fn most_played(&self, limit: usize) -> Result<Vec<String>> {
        let connection = self.open()?;
        let mut query = connection
            .prepare(
                "SELECT track_id, COUNT(*) as count
                 FROM plays
                 WHERE track_id LIKE 'local:%'
                 GROUP BY track_id
                 ORDER BY count DESC, MAX(played_at) DESC
                 LIMIT ?",
            )
            .context("cannot read most played local tracks")?;
        let rows = query
            .query_map(params![limit as i64], |row| row.get::<_, String>(0))
            .context("cannot read most played local tracks")?;

        rows.collect::<rusqlite::Result<Vec<_>>>()
            .context("cannot read most played local tracks")
    }

    pub fn set_starred(&self, kind: Starred, ids: &[String], saved: bool) -> Result<()> {
        if ids.is_empty() {
            return Ok(());
        }
        let mut connection = self.open()?;
        let transaction = connection.transaction()?;
        match saved {
            true => {
                let mut add = transaction
                    .prepare(&format!(
                        "INSERT OR REPLACE INTO {} ({}, added_at) VALUES (?, ?)",
                        kind.table(),
                        kind.column()
                    ))
                    .context("cannot add a local favorite")?;
                for id in ids {
                    add.execute(params![id, stamp()])?;
                }
            }
            false => {
                let mut remove = transaction.prepare(&format!(
                    "DELETE FROM {} WHERE {} = ?",
                    kind.table(),
                    kind.column()
                ))?;
                for id in ids {
                    remove.execute(params![id])?;
                }
            }
        }
        transaction
            .commit()
            .context("cannot update local favorites")
    }

    pub fn list(&self) -> Result<Vec<Stored>> {
        let connection = self.open()?;
        let mut query = connection
            .prepare(
                "SELECT id, name, modified_at, path, 0 FROM playlists
                 LEFT JOIN playlist_covers ON playlist_id = id
                 UNION ALL
                 SELECT id, name, modified_at, path, 1 FROM mixed_playlists
                 LEFT JOIN playlist_covers ON playlist_id = id
                 ORDER BY modified_at DESC",
            )
            .context("cannot read local playlists")?;
        let rows = query
            .query_map([], |row| {
                Ok(Stored {
                    id: row.get(0)?,
                    name: row.get(1)?,
                    modified_at: row.get(2)?,
                    cover: row.get::<_, Option<String>>(3)?.map(PathBuf::from),
                    mixed: row.get::<_, i64>(4)? != 0,
                })
            })
            .context("cannot read local playlists")?;

        rows.collect::<rusqlite::Result<Vec<_>>>()
            .context("cannot read local playlists")
    }

    pub fn one(&self, id: &str) -> Result<Stored> {
        let (table, mixed) = playlist_kind(id);
        self.open()?
            .query_row(
                &format!(
                    "SELECT id, name, modified_at, path FROM {table}
                     LEFT JOIN playlist_covers ON playlist_id = id
                     WHERE id = ?"
                ),
                params![id],
                |row| {
                    Ok(Stored {
                        id: row.get(0)?,
                        name: row.get(1)?,
                        modified_at: row.get(2)?,
                        cover: row.get::<_, Option<String>>(3)?.map(PathBuf::from),
                        mixed,
                    })
                },
            )
            .with_context(|| format!("cannot find local playlist {id}"))
    }

    pub fn create(&self, name: &str) -> Result<String> {
        let id = format!("{LOCAL_PLAYLIST_PREFIX}{}-{}", stamp(), minted());
        self.open()?
            .execute(
                "INSERT INTO playlists (id, name, modified_at) VALUES (?, ?, ?)",
                params![id, name, stamp()],
            )
            .context("cannot create a local playlist")?;
        Ok(id)
    }

    /// Makes an empty playlist Sonora keeps itself, which may hold tracks of any source.
    pub fn create_mixed(&self, name: &str) -> Result<String> {
        let id = format!("{LOCAL_MIX_PREFIX}{}-{}", stamp(), minted());
        self.open()?
            .execute(
                "INSERT INTO mixed_playlists (id, name, modified_at) VALUES (?, ?, ?)",
                params![id, name, stamp()],
            )
            .context("cannot create a mixed playlist")?;
        Ok(id)
    }

    pub fn rename(&self, id: &str, name: &str) -> Result<()> {
        let (table, _) = playlist_kind(id);
        self.open()?
            .execute(
                &format!("UPDATE {table} SET name = ?, modified_at = ? WHERE id = ?"),
                params![name, stamp(), id],
            )
            .context("cannot rename a local playlist")?;
        Ok(())
    }

    pub fn delete(&self, id: &str) -> Result<()> {
        let (table, mixed) = playlist_kind(id);
        let tracks = match mixed {
            true => "mixed_playlist_tracks",
            false => "playlist_tracks",
        };
        let connection = self.open()?;
        connection
            .execute(
                &format!("DELETE FROM {tracks} WHERE playlist_id = ?"),
                params![id],
            )
            .context("cannot empty a local playlist")?;
        connection
            .execute(&format!("DELETE FROM {table} WHERE id = ?"), params![id])
            .context("cannot delete a local playlist")?;
        Ok(())
    }

    /// Records `cover` as the playlist's own picture, or forgets it when `None`. Answers the
    /// picture it replaces, so the caller can delete that file.
    pub fn set_cover(&self, id: &str, cover: Option<&Path>) -> Result<Option<PathBuf>> {
        let connection = self.open()?;
        let previous = connection
            .query_row(
                "SELECT path FROM playlist_covers WHERE playlist_id = ?",
                params![id],
                |row| row.get::<_, String>(0),
            )
            .optional()
            .context("cannot read a local playlist cover")?;
        match cover {
            Some(path) => connection.execute(
                "INSERT OR REPLACE INTO playlist_covers (playlist_id, path) VALUES (?, ?)",
                params![id, path.to_string_lossy()],
            ),
            None => connection.execute(
                "DELETE FROM playlist_covers WHERE playlist_id = ?",
                params![id],
            ),
        }
        .context("cannot change a local playlist cover")?;
        touch(&connection, id)?;
        Ok(previous.map(PathBuf::from))
    }

    pub fn add(&self, id: &str, track_id: &str) -> Result<()> {
        anyhow::ensure!(
            !playlist_kind(id).1,
            "a mixed playlist takes tracks with their source"
        );
        let connection = self.open()?;
        let position: i64 = connection
            .query_row(
                "SELECT COALESCE(MAX(position), -1) + 1 FROM playlist_tracks WHERE playlist_id = ?",
                params![id],
                |row| row.get(0),
            )
            .context("cannot place a track in a local playlist")?;
        connection
            .execute(
                "INSERT OR IGNORE INTO playlist_tracks (playlist_id, track_id, position)
                 VALUES (?, ?, ?)",
                params![id, track_id, position],
            )
            .context("cannot add a track to a local playlist")?;
        touch(&connection, id)
    }

    /// Adds `track_ids` to the end of a playlist in order, in one write. A track it holds
    /// already stays where it is.
    pub fn extend(&self, id: &str, track_ids: &[String]) -> Result<()> {
        anyhow::ensure!(
            !playlist_kind(id).1,
            "a mixed playlist takes tracks with their source"
        );
        let mut connection = self.open()?;
        let transaction = connection
            .transaction()
            .context("cannot add tracks to a local playlist")?;
        let start: i64 = transaction
            .query_row(
                "SELECT COALESCE(MAX(position), -1) + 1 FROM playlist_tracks WHERE playlist_id = ?",
                params![id],
                |row| row.get(0),
            )
            .context("cannot place a track in a local playlist")?;
        for (position, track_id) in (start..).zip(track_ids) {
            transaction
                .execute(
                    "INSERT OR IGNORE INTO playlist_tracks (playlist_id, track_id, position)
                     VALUES (?, ?, ?)",
                    params![id, track_id, position],
                )
                .context("cannot add a track to a local playlist")?;
        }
        touch(&transaction, id)?;
        transaction
            .commit()
            .context("cannot add tracks to a local playlist")
    }

    /// Adds `tracks` to the end of a mixed playlist in order, in one write. Each track is stored
    /// whole, so the list can show it without a network call, and keeps the source it plays
    /// from. A track the list already holds for the same source stays where it is.
    pub fn add_mixed(&self, id: &str, tracks: &[Track]) -> Result<()> {
        let mut connection = self.open()?;
        let transaction = connection
            .transaction()
            .context("cannot add tracks to a mixed playlist")?;
        let mut position: i64 = transaction
            .query_row(
                "SELECT COALESCE(MAX(position), -1) + 1 FROM mixed_playlist_tracks
                 WHERE playlist_id = ?",
                params![id],
                |row| row.get(0),
            )
            .context("cannot place a track in a mixed playlist")?;
        {
            let mut add = transaction
                .prepare(
                    "INSERT OR IGNORE INTO mixed_playlist_tracks
                     (playlist_id, source, track_id, position, track)
                     VALUES (?, ?, ?, ?, ?)",
                )
                .context("cannot add a track to a mixed playlist")?;
            for track in tracks {
                let track_id = track
                    .id
                    .as_ref()
                    .context("a mixed playlist needs a track with an id")?;
                let source = track
                    .meta
                    .source
                    .as_ref()
                    .context("a mixed playlist needs a track with a source")?;
                let stored =
                    serde_json::to_string(track).context("cannot store a mixed playlist track")?;
                add.execute(params![
                    id,
                    source.text(),
                    track_id.to_string(),
                    position,
                    stored
                ])
                .context("cannot add a track to a mixed playlist")?;
                position += 1;
            }
        }
        touch_mixed(&transaction, id)?;
        transaction
            .commit()
            .context("cannot add tracks to a mixed playlist")
    }

    /// The tracks of a mixed playlist in order, read back from their stored copies.
    pub fn mixed_tracks(&self, id: &str) -> Result<Vec<Track>> {
        let connection = self.open()?;
        let mut query = connection
            .prepare(
                "SELECT source, track_id, track FROM mixed_playlist_tracks
                 WHERE playlist_id = ? ORDER BY position",
            )
            .context("cannot read a mixed playlist")?;
        let rows = query
            .query_map(params![id], |row| {
                Ok((
                    row.get::<_, String>(0)?,
                    row.get::<_, String>(1)?,
                    row.get::<_, String>(2)?,
                ))
            })
            .context("cannot read a mixed playlist")?;
        let mut tracks = Vec::new();
        for row in rows {
            let (source, track_id, stored) = row.context("cannot read a mixed playlist")?;
            if let Some(track) = restore_mixed_track(&source, &track_id, &stored) {
                tracks.push(track);
            }
        }
        Ok(tracks)
    }

    /// Every mixed playlist's tracks in order, by playlist id, read in one query.
    pub fn every_mixed_track(&self) -> Result<HashMap<String, Vec<Track>>> {
        let connection = self.open()?;
        let mut query = connection
            .prepare(
                "SELECT playlist_id, source, track_id, track FROM mixed_playlist_tracks
                 ORDER BY playlist_id, position",
            )
            .context("cannot read the mixed playlists")?;
        let rows = query
            .query_map([], |row| {
                Ok((
                    row.get::<_, String>(0)?,
                    row.get::<_, String>(1)?,
                    row.get::<_, String>(2)?,
                    row.get::<_, String>(3)?,
                ))
            })
            .context("cannot read the mixed playlists")?;
        let mut lists: HashMap<String, Vec<Track>> = HashMap::new();
        for row in rows {
            let (playlist, source, track_id, stored) =
                row.context("cannot read the mixed playlists")?;
            if let Some(track) = restore_mixed_track(&source, &track_id, &stored) {
                lists.entry(playlist).or_default().push(track);
            }
        }
        Ok(lists)
    }

    /// Removes the entries of a mixed playlist named by source and track id.
    pub fn remove_mixed(&self, id: &str, entries: &[(String, String)]) -> Result<()> {
        let mut connection = self.open()?;
        let transaction = connection.transaction()?;
        {
            let mut remove = transaction.prepare(
                "DELETE FROM mixed_playlist_tracks
                 WHERE playlist_id = ? AND source = ? AND track_id = ?",
            )?;
            for (source, track_id) in entries {
                remove.execute(params![id, source, track_id])?;
            }
        }
        touch_mixed(&transaction, id)?;
        transaction
            .commit()
            .context("cannot remove a track from a mixed playlist")
    }

    /// Removes every entry of a mixed playlist whose track id is one of `track_ids`, whichever
    /// source it came from.
    pub fn remove_mixed_ids(&self, id: &str, track_ids: &[String]) -> Result<()> {
        let mut connection = self.open()?;
        let transaction = connection.transaction()?;
        {
            let mut remove = transaction.prepare(
                "DELETE FROM mixed_playlist_tracks WHERE playlist_id = ? AND track_id = ?",
            )?;
            for track_id in track_ids {
                remove.execute(params![id, track_id])?;
            }
        }
        touch_mixed(&transaction, id)?;
        transaction
            .commit()
            .context("cannot remove a track from a mixed playlist")
    }

    /// Writes `track_ids` as a mixed playlist's whole order. A list holding the same track from
    /// two sources keeps them in their relative order, since only their positions change.
    pub fn reorder_mixed(&self, id: &str, track_ids: &[String]) -> Result<()> {
        let mut connection = self.open()?;
        let transaction = connection
            .transaction()
            .context("cannot reorder a mixed playlist")?;
        for (position, track_id) in (0_i64..).zip(track_ids) {
            transaction
                .execute(
                    "UPDATE mixed_playlist_tracks SET position = ?
                     WHERE playlist_id = ? AND track_id = ?",
                    params![position, id, track_id],
                )
                .context("cannot reorder a mixed playlist")?;
        }
        touch_mixed(&transaction, id)?;
        transaction
            .commit()
            .context("cannot reorder a mixed playlist")
    }

    /// Removes the track and its old aliases together, preserving unrelated playlist members.
    pub fn remove(&self, id: &str, track_ids: &[String]) -> Result<()> {
        if playlist_kind(id).1 {
            return self.remove_mixed_ids(id, track_ids);
        }
        let mut connection = self.open()?;
        let transaction = connection.transaction()?;
        {
            let mut remove = transaction
                .prepare("DELETE FROM playlist_tracks WHERE playlist_id = ? AND track_id = ?")?;
            for track_id in track_ids {
                remove.execute(params![id, track_id])?;
            }
        }
        touch(&transaction, id)?;
        transaction
            .commit()
            .context("cannot remove a track from a local playlist")
    }

    /// Writes `track_ids` as the playlist's whole order, in one write. They have to be the
    /// tracks it already holds, since only their positions change.
    pub fn reorder(&self, id: &str, track_ids: &[String]) -> Result<()> {
        if playlist_kind(id).1 {
            return self.reorder_mixed(id, track_ids);
        }
        let mut connection = self.open()?;
        let transaction = connection
            .transaction()
            .context("cannot reorder a local playlist")?;
        for (position, track_id) in (0_i64..).zip(track_ids) {
            transaction
                .execute(
                    "UPDATE playlist_tracks SET position = ? WHERE playlist_id = ? AND track_id = ?",
                    params![position, id, track_id],
                )
                .context("cannot reorder a local playlist")?;
        }
        touch(&transaction, id)?;
        transaction
            .commit()
            .context("cannot reorder a local playlist")
    }

    pub fn tracks(&self, id: &str) -> Result<Vec<String>> {
        let table = match playlist_kind(id).1 {
            true => "mixed_playlist_tracks",
            false => "playlist_tracks",
        };
        let connection = self.open()?;
        let mut query = connection
            .prepare(&format!(
                "SELECT track_id FROM {table} WHERE playlist_id = ? ORDER BY position"
            ))
            .context("cannot read a local playlist")?;
        let rows = query
            .query_map(params![id], |row| row.get::<_, String>(0))
            .context("cannot read a local playlist")?;

        rows.collect::<rusqlite::Result<Vec<_>>>()
            .context("cannot read a local playlist")
    }

    /// The tracks of every playlist in order, by playlist id, read in one query.
    pub fn every_track(&self) -> Result<HashMap<String, Vec<String>>> {
        let connection = self.open()?;
        let mut query = connection
            .prepare(
                "SELECT playlist_id, track_id FROM playlist_tracks ORDER BY playlist_id, position",
            )
            .context("cannot read the local playlists")?;
        let rows = query
            .query_map([], |row| {
                Ok((row.get::<_, String>(0)?, row.get::<_, String>(1)?))
            })
            .context("cannot read the local playlists")?;
        let mut tracks: HashMap<String, Vec<String>> = HashMap::new();
        for row in rows {
            let (playlist, track) = row.context("cannot read the local playlists")?;
            tracks.entry(playlist).or_default().push(track);
        }
        Ok(tracks)
    }
}

/// Which table a local playlist lives in, and whether it is a mixed one, by the prefix its id
/// was minted with. Only this crate reads its own id text, and both kinds share one store.
fn playlist_kind(id: &str) -> (&'static str, bool) {
    match id.starts_with(LOCAL_MIX_PREFIX) {
        true => ("mixed_playlists", true),
        false => ("playlists", false),
    }
}

fn touch(connection: &Connection, id: &str) -> Result<()> {
    let (table, _) = playlist_kind(id);
    connection
        .execute(
            &format!("UPDATE {table} SET modified_at = ? WHERE id = ?"),
            params![stamp(), id],
        )
        .context("cannot stamp a local playlist")?;
    Ok(())
}

fn touch_mixed(connection: &Connection, id: &str) -> Result<()> {
    touch(connection, id)
}

/// Reads a mixed playlist entry back, taking its identity from the columns that hold it rather
/// than from the copy stored for display, so a moved or re-sourced entry stays reachable.
fn restore_mixed_track(source: &str, track_id: &str, stored: &str) -> Option<Track> {
    let mut track: Track = match serde_json::from_str(stored) {
        Ok(track) => track,
        Err(error) => {
            log::warn!("local: cannot read the stored track of a mixed playlist: {error:#}");
            return None;
        }
    };
    track.id = Some(TrackId::from(track_id));
    track
        .meta
        .edit(|meta| meta.source = Some(TrackSource::read(source)));
    Some(track)
}

fn minted() -> u64 {
    static NEXT: std::sync::atomic::AtomicU64 = std::sync::atomic::AtomicU64::new(0);
    NEXT.fetch_add(1, std::sync::atomic::Ordering::Relaxed)
}

fn stamp() -> i64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .unwrap_or_default()
        .as_millis()
        .min(i64::MAX as u128) as i64
}
