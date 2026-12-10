//! Multi-source library and home feed aggregation for the Local hub.
//!
//! Each connected source provides playlists, tracks, albums, artists, and a home feed. Tracks
//! are stamped with the [`TrackSource`] they belong to so callers can display and play them
//! through the source that owns them without switching active profiles.

use music::{
    Album, Catalog, GenreItem, HomeFeed, MusicApi, Playlist, SavedArtist, Shape, Track, TrackSource,
};

/// How many cards one shelf of a source's recommendations shows in the hub.
pub const SHELF_LIMIT: usize = 20;

/// One row of a source's home feed, reduced to what the hub can play directly: songs, and
/// playlists it can fetch through that source.
#[derive(Clone, Debug, Default, PartialEq)]
pub struct HubShelf {
    /// The shelf's title, a Fluent key or the provider's own words.
    pub title: String,
    pub tracks: Vec<Track>,
    pub playlists: Vec<Playlist>,
}

/// One source's library rows and home shelves, gathered for the Local hub.
#[derive(Clone, Debug)]
pub struct HubSection {
    pub source: TrackSource,
    pub name: String,
    pub playlists: Vec<Playlist>,
    pub tracks: Vec<Track>,
    pub albums: Vec<Album>,
    pub artists: Vec<SavedArtist>,
    /// The source's home feed, shelf by shelf, which the Home tab draws above its playlists.
    pub shelves: Vec<HubShelf>,
    /// Why the source's playlists or songs could not be read, if it failed.
    pub error: Option<String>,
    /// Why the source's albums could not be read, kept apart so a failed artist list does not
    /// mark the album tab, and the other way round.
    pub albums_error: Option<String>,
    pub artists_error: Option<String>,
}

impl HubSection {
    /// Builds an empty failed section when spawning or joining a source read fails completely.
    pub fn failed(source: TrackSource, name: String, error: String) -> Self {
        Self {
            source,
            name,
            playlists: Vec::new(),
            tracks: Vec::new(),
            albums: Vec::new(),
            artists: Vec::new(),
            shelves: Vec::new(),
            error: Some(error.clone()),
            albums_error: Some(error.clone()),
            artists_error: Some(error),
        }
    }
}

/// Stamps `source` onto every track in `tracks` so downstream routing plays each track from its
/// originating provider or local library.
pub fn stamp_tracks(tracks: &mut [Track], source: &TrackSource) {
    for track in tracks {
        track.meta.edit(|meta| meta.source = Some(source.clone()));
    }
}

/// Reads playlists, tracks, albums, and artists from `api` according to `shape`, stamps every
/// track with `source`, and preserves per-category errors independently.
pub async fn load_source_library(
    api: &dyn MusicApi,
    shape: Shape,
    source: TrackSource,
    name: String,
) -> HubSection {
    let playlists = api.playlists().await.map_err(|error| format!("{error:#}"));
    let tracks = match shape {
        Shape::Saved => api.saved_tracks().await,
        Shape::Catalog(_) => api.all_tracks().await,
    }
    .map_err(|error| format!("{error:#}"));
    let albums = match shape {
        Shape::Saved => api.saved_albums().await,
        Shape::Catalog(_) => api.all_albums().await,
    }
    .map_err(|error| format!("{error:#}"));
    let artists = match shape {
        Shape::Saved => api.saved_artists().await,
        Shape::Catalog(_) => api.all_artists().await,
    }
    .map_err(|error| format!("{error:#}"));

    let error = playlists
        .as_ref()
        .err()
        .or_else(|| tracks.as_ref().err())
        .cloned();
    let albums_error = albums.as_ref().err().cloned();
    let artists_error = artists.as_ref().err().cloned();
    if let Some(error) = &error {
        log::warn!("hub: cannot read {}'s library: {error}", source.text());
    }
    if let Some(error) = &albums_error {
        log::warn!("hub: cannot read {}'s albums: {error}", source.text());
    }
    if let Some(error) = &artists_error {
        log::warn!("hub: cannot read {}'s artists: {error}", source.text());
    }

    let mut tracks = tracks.unwrap_or_default();
    stamp_tracks(&mut tracks, &source);
    HubSection {
        source,
        name,
        playlists: playlists.unwrap_or_default(),
        tracks,
        albums: albums.unwrap_or_default(),
        artists: artists.unwrap_or_default(),
        shelves: Vec::new(),
        error,
        albums_error,
        artists_error,
    }
}

/// Reads `api`'s home feed and reduces it to playable hub shelves stamped with `source`.
pub async fn load_source_home(
    api: &dyn MusicApi,
    source: &TrackSource,
) -> anyhow::Result<Vec<HubShelf>> {
    let home = api.home().await?;
    Ok(shelves_of(home, source))
}

/// Reads only the opening page of `api`'s home feed and reduces it to playable hub shelves
/// stamped with `source`.
///
/// The Android hub draws a bounded set of shelves, so walking every continuation, as `home`
/// does, only spends memory: YouTube alone follows up to eight pages and returns the cumulative
/// feed. Dropping the receiver stops the producer at its next page.
pub async fn load_source_home_page(
    api: &dyn MusicApi,
    source: &TrackSource,
) -> anyhow::Result<Vec<HubShelf>> {
    let mut feed = api.home_paged().await?;
    let home = match feed.recv().await {
        Some(page) => page?,
        None => HomeFeed::default(),
    };
    drop(feed);
    Ok(shelves_of(home, source))
}

/// Returns the catalog shape used by the local files source.
pub fn local_shape() -> Shape {
    Shape::Catalog(Catalog::Fixed)
}

/// Turns a provider's home feed into the shelves the hub can play: quick picks, what the
/// provider lists as played lately, and every feed shelf that holds songs or playlists. Albums,
/// artists and genres wait for source-aware pages, so a shelf of only those adds nothing.
pub fn shelves_of(home: HomeFeed, source: &TrackSource) -> Vec<HubShelf> {
    let mut shelves = Vec::new();
    if let Some(tracks) = home.quick_picks {
        let tracks = stamped_truncated(tracks, source);
        if !tracks.is_empty() {
            shelves.push(HubShelf {
                title: "home-quick-picks".to_owned(),
                tracks,
                playlists: Vec::new(),
            });
        }
    }

    let (tracks, playlists) = split_items(home.listen_again, source);
    if !tracks.is_empty() || !playlists.is_empty() {
        shelves.push(HubShelf {
            title: "home-recently-played".to_owned(),
            tracks,
            playlists,
        });
    }

    for section in home.sections {
        let (tracks, playlists) = split_items(section.items, source);
        if !tracks.is_empty() || !playlists.is_empty() {
            shelves.push(HubShelf {
                title: section.title,
                tracks,
                playlists,
            });
        }
    }
    shelves
}

/// Splits a feed shelf into the songs and playlists the hub can play, dropping the rest.
fn split_items(items: Vec<GenreItem>, source: &TrackSource) -> (Vec<Track>, Vec<Playlist>) {
    let mut tracks = Vec::new();
    let mut playlists = Vec::new();
    for item in items {
        match item {
            GenreItem::Track(track) => tracks.push(track),
            GenreItem::Playlist(playlist) => playlists.push(playlist),
            GenreItem::Album(_) | GenreItem::Artist(_) | GenreItem::Genre(_) => {}
        }
    }
    playlists.truncate(SHELF_LIMIT);
    (stamped_truncated(tracks, source), playlists)
}

/// Stamps `source` on the songs and keeps the shelf to its card limit.
fn stamped_truncated(mut tracks: Vec<Track>, source: &TrackSource) -> Vec<Track> {
    tracks.truncate(SHELF_LIMIT);
    stamp_tracks(&mut tracks, source);
    tracks
}

#[cfg(test)]
mod tests {
    use music::{Album, GenreItem, GenreSection, HomeFeed, Playlist, Track, TrackId, TrackSource};

    use super::{SHELF_LIMIT, shelves_of, stamp_tracks};

    fn track(id: &str) -> Track {
        Track {
            id: Some(TrackId::from(id)),
            name: id.to_owned(),
            playable: true,
            ..Track::default()
        }
    }

    #[test]
    fn stamps_tracks_and_truncates_shelves() {
        let source = TrackSource::provider("spotify");
        let many_tracks = (0..=SHELF_LIMIT)
            .map(|idx| track(&format!("t-{idx}")))
            .collect();
        let home = HomeFeed {
            quick_picks: Some(many_tracks),
            listen_again: vec![
                GenreItem::Album(Album::default()),
                GenreItem::Playlist(Playlist {
                    name: "Mix".to_owned(),
                    ..Playlist::default()
                }),
            ],
            sections: vec![
                GenreSection {
                    title: "Albums only".to_owned(),
                    items: vec![GenreItem::Album(Album::default())],
                    more: None,
                },
                GenreSection {
                    title: "Fresh".to_owned(),
                    items: vec![GenreItem::Track(track("s1"))],
                    more: None,
                },
            ],
        };

        let shelves = shelves_of(home, &source);
        assert_eq!(shelves.len(), 3);
        assert_eq!(shelves[0].title, "home-quick-picks");
        assert_eq!(shelves[0].tracks.len(), SHELF_LIMIT);
        assert!(
            shelves[0]
                .tracks
                .iter()
                .all(|t| t.meta.source.as_ref() == Some(&source))
        );
        assert_eq!(shelves[1].title, "home-recently-played");
        assert_eq!(shelves[1].playlists.len(), 1);
        assert_eq!(shelves[2].title, "Fresh");
        assert_eq!(shelves[2].tracks[0].meta.source.as_ref(), Some(&source));
    }

    #[test]
    fn stamp_tracks_sets_source_on_slice() {
        let mut tracks = vec![track("a"), track("b")];
        stamp_tracks(&mut tracks, &TrackSource::Local);
        assert!(
            tracks
                .iter()
                .all(|t| t.meta.source == Some(TrackSource::Local))
        );
    }
}
