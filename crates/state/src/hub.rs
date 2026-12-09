//! The Local hub: what every connected source holds, read for the page that gathers them.
//!
//! The page does not change the active profile. It asks each account kept live for its playlists
//! and its library, stamps every song with the source it plays from, and lets the page play a
//! provider playlist through that provider's own engine.

use std::sync::Arc;

use gpui::{Context, Entity, Task};
use music::{
    Album, Catalog, GenreItem, HomeFeed, ItemId, MusicApi, Playlist, SavedArtist, Shape, Track,
    TrackSource,
};

use crate::{Io, Origin, Outcome, Playback, Session, Toasts, Whence, join};

/// How many cards one shelf of a source's recommendations shows in the hub.
const SHELF_LIMIT: usize = 20;

/// One row of a source's home feed, reduced to what the hub can play from here: songs, and
/// playlists it can fetch through that source. Albums and artists wait for source-aware pages.
pub struct HubShelf {
    /// The shelf's title, a Fluent key or the provider's own words.
    pub title: String,
    pub tracks: Vec<Track>,
    pub playlists: Vec<Playlist>,
}

/// One source's rows, read once when the page opens.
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

/// Everything the Local hub shows: the playlists and songs of every connected source.
pub struct Hub {
    session: Entity<Session>,
    playback: Entity<Playback>,
    io: Io,
    sections: Vec<HubSection>,
    /// Every source's songs in one list, for the hub's table.
    tracks: Vec<Track>,
    loading: bool,
    task: Option<Task<()>>,
    /// The playlist being fetched to play, kept so it is dropped with the entity.
    playing: Option<Task<()>>,
}

impl Hub {
    pub fn new(
        session: Entity<Session>,
        playback: Entity<Playback>,
        cx: &mut Context<Self>,
    ) -> Self {
        // The page can open before the stored accounts and the local scan have finished. Each
        // one notifies the session as it lands, so the hub reads again once more sources exist.
        cx.observe(&session, |this, _, cx| {
            let session = this.session.read(cx);
            let available =
                session.live_slugs().count() + usize::from(session.local_client().is_some());
            if !this.loading && this.sections.len() < available {
                this.refresh(cx);
            }
        })
        .detach();
        Self {
            session,
            playback,
            io: Io::global(cx),
            sections: Vec::new(),
            tracks: Vec::new(),
            loading: false,
            task: None,
            playing: None,
        }
    }

    pub fn sections(&self) -> &[HubSection] {
        &self.sections
    }

    pub fn tracks(&self) -> &[Track] {
        &self.tracks
    }

    pub fn is_loading(&self) -> bool {
        self.loading
    }

    /// Reads every connected source again. Local comes first, then the accounts by name.
    pub fn refresh(&mut self, cx: &mut Context<Self>) {
        if self.loading {
            return;
        }
        self.loading = true;
        self.sections.clear();
        self.tracks.clear();

        let session = self.session.read(cx);
        let mut sources: Vec<(TrackSource, Arc<dyn MusicApi>, Shape, String)> = Vec::new();
        if let Some(local) = session.local_client() {
            sources.push((
                TrackSource::Local,
                local,
                Shape::Catalog(Catalog::Fixed),
                session.local_provider().name().to_owned(),
            ));
        }
        let mut live: Vec<&'static str> = session.live_slugs().collect();
        live.sort_by_key(|slug| session.name_for_slug(slug).unwrap_or(slug));
        for slug in live {
            let (Some(api), Some(shape)) =
                (session.client_for_slug(slug), session.shape_for_slug(slug))
            else {
                continue;
            };
            let name = session.name_for_slug(slug).unwrap_or(slug).to_owned();
            sources.push((TrackSource::provider(slug), api, shape, name));
        }
        let io = self.io.clone();
        cx.notify();

        self.task = Some(cx.spawn(async move |this, cx| {
            let mut homes = Vec::new();
            for (source, api, shape, name) in sources {
                let read = api.clone();
                let loaded = join(io.spawn(async move {
                    let playlists = read.playlists().await.map_err(|error| format!("{error:#}"));
                    let tracks = match shape {
                        Shape::Saved => read.saved_tracks().await,
                        Shape::Catalog(_) => read.all_tracks().await,
                    }
                    .map_err(|error| format!("{error:#}"));
                    let albums = match shape {
                        Shape::Saved => read.saved_albums().await,
                        Shape::Catalog(_) => read.all_albums().await,
                    }
                    .map_err(|error| format!("{error:#}"));
                    let artists = match shape {
                        Shape::Saved => read.saved_artists().await,
                        Shape::Catalog(_) => read.all_artists().await,
                    }
                    .map_err(|error| format!("{error:#}"));
                    Ok((playlists, tracks, albums, artists))
                }))
                .await;
                homes.push((source.clone(), api, name.clone()));
                this.update(cx, |this, cx| {
                    let (playlists, tracks, albums, artists) = match loaded {
                        Ok((playlists, tracks, albums, artists)) => {
                            (playlists, tracks, albums, artists)
                        }
                        Err(error) => {
                            let error = format!("{error:#}");
                            (
                                Err(error.clone()),
                                Err(error.clone()),
                                Err(error.clone()),
                                Err(error),
                            )
                        }
                    };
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
                    for track in &mut tracks {
                        track.meta.edit(|meta| meta.source = Some(source.clone()));
                    }
                    this.tracks.extend(tracks.iter().cloned());
                    this.sections.push(HubSection {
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
                    });
                    cx.notify();
                })
                .ok();
            }

            // The home feed can take longer than the library, so its shelves land after the
            // source's playlists and songs are already on screen.
            for (source, api, _) in homes {
                let home = join(io.spawn(async move { api.home().await })).await;
                this.update(cx, |this, cx| {
                    let shelves = match home {
                        Ok(home) => shelves_of(home, &source),
                        Err(error) => {
                            log::warn!("hub: cannot read {}'s home feed: {error:#}", source.text());
                            Vec::new()
                        }
                    };
                    if let Some(section) = this
                        .sections
                        .iter_mut()
                        .find(|section| section.source == source)
                    {
                        section.shelves = shelves;
                    }
                    cx.notify();
                })
                .ok();
            }

            this.update(cx, |this, cx| {
                this.loading = false;
                this.task = None;
                let session = this.session.read(cx);
                let available =
                    session.live_slugs().count() + usize::from(session.local_client().is_some());
                if this.sections.len() < available {
                    this.refresh(cx);
                } else {
                    cx.notify();
                }
            })
            .ok();
        }));
    }

    /// Plays a provider playlist through the account it belongs to. The page uses the local
    /// playlist page for the local and mixed lists, which keeps their own menu and order.
    pub fn play_playlist(
        &mut self,
        playlist: Playlist,
        source: TrackSource,
        cx: &mut Context<Self>,
    ) {
        self.play_collection(source, playlist.id, playlist.name, Whence::Playlist, cx);
    }

    /// Plays a provider album through the account that lists it, since its page is not wired to
    /// the source yet.
    pub fn play_album(&mut self, album: Album, source: TrackSource, cx: &mut Context<Self>) {
        self.play_collection(source, album.id, album.name, Whence::Album, cx);
    }

    /// Plays a provider artist's tracks through the account that lists it, for the same reason.
    pub fn play_artist(
        &mut self,
        artist: SavedArtist,
        source: TrackSource,
        cx: &mut Context<Self>,
    ) {
        self.play_collection(source, artist.id, artist.name, Whence::Artist, cx);
    }

    /// Fetches one collection through `source` and starts it here, stamping every song with the
    /// account that knows it.
    fn play_collection(
        &mut self,
        source: TrackSource,
        id: ItemId,
        name: String,
        whence: Whence,
        cx: &mut Context<Self>,
    ) {
        let Some(slug) = source.provider_slug().map(str::to_owned) else {
            return;
        };
        let Some(api) = self.session.read(cx).client_for_slug(&slug) else {
            Toasts::show(Outcome::Failed, "toast-playlist-signed-out", cx);
            return;
        };
        let playback = self.playback.clone();
        let io = self.io.clone();
        self.playing = Some(cx.spawn(async move |this, cx| {
            let fetch_id = id.as_str().to_owned();
            let listed = join(io.spawn(async move {
                match whence {
                    Whence::Playlist => api.playlist_tracks(&fetch_id).await,
                    Whence::Album => api.album_tracks(&fetch_id).await,
                    Whence::Artist => api.artist_tracks(&fetch_id).await,
                    _ => anyhow::bail!("the hub plays no other collection"),
                }
            }))
            .await;
            match listed {
                Ok(mut tracks) => {
                    for track in &mut tracks {
                        track.meta.edit(|meta| meta.source = Some(source.clone()));
                    }
                    let origin = match whence {
                        Whence::Album => Origin::album(id).named(name),
                        Whence::Artist => Origin::artist(id).named(name),
                        _ => Origin::playlist(id).named(name),
                    };
                    playback.update(cx, |playback, cx| {
                        playback.start_any(tracks, Some(origin), cx)
                    });
                }
                Err(error) => {
                    log::warn!("hub: cannot read a collection: {error:#}");
                    this.update(cx, |_this, cx| {
                        Toasts::with_detail(
                            Outcome::Failed,
                            "toast-playlist-failed",
                            None,
                            format!("{error:#}"),
                            cx,
                        );
                    })
                    .ok();
                }
            }
        }));
    }
}

/// Turns a provider's home feed into the shelves the hub can play: quick picks, what the
/// provider lists as played lately, and every feed shelf that holds songs or playlists. Albums,
/// artists and genres wait for source-aware pages, so a shelf of only those adds nothing.
fn shelves_of(home: HomeFeed, source: &TrackSource) -> Vec<HubShelf> {
    let mut shelves = Vec::new();
    if let Some(tracks) = home.quick_picks {
        let tracks = stamped(tracks, source);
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
    (stamped(tracks, source), playlists)
}

/// Stamps `source` on the songs and keeps the shelf to its card limit.
fn stamped(mut tracks: Vec<Track>, source: &TrackSource) -> Vec<Track> {
    tracks.truncate(SHELF_LIMIT);
    for track in &mut tracks {
        track.meta.edit(|meta| meta.source = Some(source.clone()));
    }
    tracks
}
