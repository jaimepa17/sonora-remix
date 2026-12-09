//! The Local hub: what every connected source holds, read for the page that gathers them.
//!
//! The page does not change the active profile. It asks each account kept live for its playlists
//! and its library, stamps every song with the source it plays from, and lets the page play a
//! provider playlist through that provider's own engine.

use std::sync::Arc;

use gpui::{Context, Entity, Task};
use music::{Catalog, MusicApi, Playlist, Shape, Track, TrackSource};

use crate::{Io, Origin, Outcome, Playback, Session, Toasts, join};

/// One source's rows, read once when the page opens.
pub struct HubSection {
    pub source: TrackSource,
    pub name: String,
    pub playlists: Vec<Playlist>,
    pub tracks: Vec<Track>,
    /// Why the source's playlists or library could not be read, if it failed.
    pub error: Option<String>,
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
            for (source, api, shape, name) in sources {
                let loaded = join(io.spawn(async move {
                    let playlists = api.playlists().await.map_err(|error| format!("{error:#}"));
                    let tracks = match shape {
                        Shape::Saved => api.saved_tracks().await,
                        Shape::Catalog(_) => api.all_tracks().await,
                    }
                    .map_err(|error| format!("{error:#}"));
                    Ok((playlists, tracks))
                }))
                .await;
                this.update(cx, |this, cx| {
                    let (playlists, tracks) = match loaded {
                        Ok((playlists, tracks)) => (playlists, tracks),
                        Err(error) => (Err(format!("{error:#}")), Err(format!("{error:#}"))),
                    };
                    let error = playlists
                        .as_ref()
                        .err()
                        .or_else(|| tracks.as_ref().err())
                        .cloned();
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
                        error,
                    });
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
        let Some(slug) = source.provider_slug().map(str::to_owned) else {
            return;
        };
        let Some(api) = self.session.read(cx).client_for_slug(&slug) else {
            Toasts::show(Outcome::Failed, "toast-playlist-signed-out", cx);
            return;
        };
        let playback = self.playback.clone();
        let io = self.io.clone();
        let name = playlist.name.clone();
        let id = playlist.id.clone();
        let requested = source.clone();
        self.playing = Some(cx.spawn(async move |this, cx| {
            let fetch_id = id.clone();
            let listed =
                join(io.spawn(async move { api.playlist_tracks(fetch_id.as_str()).await })).await;
            match listed {
                Ok(mut tracks) => {
                    for track in &mut tracks {
                        track
                            .meta
                            .edit(|meta| meta.source = Some(requested.clone()));
                    }
                    let origin = Origin::playlist(id).named(name);
                    playback.update(cx, |playback, cx| {
                        playback.start_any(tracks, Some(origin), cx)
                    });
                }
                Err(error) => {
                    log::warn!("hub: cannot read a playlist: {error:#}");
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
