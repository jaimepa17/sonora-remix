//! Core UniFFI runtime coordinating providers, SAF storage, mixed playlists, lyrics, and audio playback.

use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::{Arc, Mutex, PoisonError};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use anyhow::{Context as _, Result};
use logic::hub::{self, HubSection};
use logic::lyrics::{gather, ordered};
use logic::queue::{Order, QueuePosition};
use logic::routing::{can_segue, source_of, stamp_found};
use lyric_sources::{kugou::Kugou, lrclib::LrcLib, lrcred::LrcRed, netease::NetEase};
use lyrics::LOCAL;
use music::connect::Repeat;
use music::equalizer::{Curve, Edit, EqualizerWriter};
use music::features::{Dj, MixedPlaylists};
use music::vault::Vault;
use music::{
    Analyzer, ArtistRef, Ask, CoverSize, Features, Found, LyricsProvider, LyricsQuery, Meter,
    MusicApi, MusicProvider, PlaybackConfig, PlaybackEvent, PlaybackFactory, Player,
    ProviderSession, Quality, ScanDepth, SignIn, SignInPrompt, Track, TrackId, TrackKey,
    TrackSource, Transcode, Tuning,
};
use rusqlite::params;
use spotify::SpotifyProvider;
use storage::{Cache, Database};
use tokio::runtime::{Builder as RuntimeBuilder, Runtime};
use tokio::sync::{RwLock, mpsc};
use youtube::{YouTubeLyrics, YouTubeProvider};

use crate::callbacks::{FileOpener, StateListener};
use crate::models::{
    AlbumDetailDto, AlbumDto, ArtistDetailDto, ArtistDto, AuthState, CoreError, HubItemDto,
    HubItemKind, HubSectionDto, HubShelfDto, LogEntryDto, LogLevel, LyricsDto, PlaybackSnapshot,
    PlaybackStatus, PlaylistDetailDto, PlaylistDto, ProviderStatus, RepeatMode, SafRootDto,
    SafTrackInput, SearchResultDto, SoloistStatusDto, SourceKind, TrackDto,
};
use crate::saf_store::{SafStore, SafTrackEntry};

const VAULT_CACHE_BYTES: u64 = 2 * 1024 * 1024 * 1024;
const POSITION_INTERVAL: Duration = Duration::from_millis(1000);
const PLAYS_SCOPE: &str = "android";
const PLAYS_LIMIT: usize = 50;
const DUCK_MULTIPLIER: f32 = 0.25;
const HUB_SHELF_LIMIT: usize = 15;

struct ProvidersState {
    local_api: Arc<dyn MusicApi>,
    local_features: Features,
    spotify: Option<Arc<ProviderSession>>,
    youtube: Option<Arc<ProviderSession>>,
    spotify_status: ProviderStatus,
    youtube_status: ProviderStatus,
    spotify_login_gen: u64,
}

impl ProvidersState {
    fn statuses(&self) -> Vec<ProviderStatus> {
        vec![
            ProviderStatus {
                source: SourceKind::Local,
                auth_state: AuthState::SignedIn,
                display_name: Some("Local Files".to_owned()),
                error: None,
            },
            self.spotify_status.clone(),
            self.youtube_status.clone(),
        ]
    }

    fn session(&self, source: SourceKind) -> Option<Arc<ProviderSession>> {
        match source {
            SourceKind::Local => None,
            SourceKind::Spotify => self.spotify.clone(),
            SourceKind::YouTube => self.youtube.clone(),
        }
    }
}

enum PlayerCmd {
    PlayTracks {
        tracks: Vec<Track>,
        start_index: usize,
        origin: Option<SourceKind>,
    },
    EnqueueNext {
        track: Track,
    },
    EnqueueTail {
        track: Track,
    },
    JumpToIndex {
        index: usize,
    },
    RemoveQueueIndex {
        index: usize,
    },
    Play,
    Pause,
    TogglePlayPause,
    Stop,
    Next,
    Previous,
    SeekTo {
        position: Duration,
    },
    SetShuffle {
        enabled: bool,
    },
    SetRepeat {
        mode: Repeat,
    },
    CycleRepeat,
    SetVolume {
        volume: f32,
    },
    SetDucking {
        ducked: bool,
    },
    SetNormalization {
        enabled: bool,
    },
    SetEqualizer {
        enabled: bool,
        bands_db: Vec<f32>,
    },
    DjNextSection,
    RefreshProvider {
        source: SourceKind,
    },
}

enum EngineEvent {
    Playback {
        source: SourceKind,
        generation: u64,
        event: PlaybackEvent,
    },
}

struct PlaybackActor {
    runtime_handle: tokio::runtime::Handle,
    database: Database,
    vault: Arc<Vault>,
    providers: Arc<RwLock<ProvidersState>>,
    spotify_provider: Arc<SpotifyProvider>,
    youtube_provider: Arc<YouTubeProvider>,
    listener: Arc<dyn StateListener>,
    snapshot: Arc<Mutex<PlaybackSnapshot>>,
    cmd_rx: mpsc::UnboundedReceiver<PlayerCmd>,
    event_tx: mpsc::UnboundedSender<EngineEvent>,
    event_rx: mpsc::UnboundedReceiver<EngineEvent>,
    order: Order<SourceKind>,
    repeat: Repeat,
    active_source: Option<SourceKind>,
    active_generation: u64,
    next_generation: u64,
    engines: HashMap<SourceKind, (u64, bool, Box<dyn Player>)>,
    eq_writer: EqualizerWriter,
    meter: Meter,
    analyzer: Analyzer,
    tuning: Tuning,
    volume: f32,
    ducked: bool,
    eq_bands: Vec<f32>,
    status: PlaybackStatus,
    position: Duration,
    duration: Duration,
    error: Option<String>,
    play_when_ready: bool,
    preloaded_id: Option<TrackId>,
    can_dj_next: bool,
    last_recorded: Option<(SourceKind, TrackId)>,
    current_cover: Option<String>,
    spotify_keys_denied: bool,
}

/// Primary UniFFI entry point orchestrating Sonora's multi-source music library and audio engine.
#[derive(uniffi::Object)]
pub struct SonoraCore {
    runtime: Runtime,
    database: Database,
    saf_store: SafStore,
    spotify: Arc<SpotifyProvider>,
    youtube: Arc<YouTubeProvider>,
    providers: Arc<RwLock<ProvidersState>>,
    listener: Arc<dyn StateListener>,
    player_tx: mpsc::UnboundedSender<PlayerCmd>,
    snapshot: Arc<Mutex<PlaybackSnapshot>>,
}

#[uniffi::export]
impl SonoraCore {
    /// Initializes Sonora's paths, vault, SQLite stores, providers, and playback actor.
    #[uniffi::constructor]
    pub fn new(
        data_dir: String,
        cache_dir: String,
        vault_master_key: Vec<u8>,
        listener: Arc<dyn StateListener>,
        opener: Arc<dyn FileOpener>,
    ) -> Result<Arc<Self>, CoreError> {
        let data_path = PathBuf::from(&data_dir);
        let cache_path = PathBuf::from(&cache_dir);
        brand::init_paths(data_path.clone(), cache_path.clone());

        let database = Database::at(data_path.join("state.sqlite"));
        let cache = Cache::at(cache_path.join("cache.sqlite"));
        let saf_store = SafStore::new(database.clone())?;

        let vault = Arc::new(Vault::new(
            cache_path.join("vault"),
            data_path.join("downloads"),
            VAULT_CACHE_BYTES,
        ));
        if vault_master_key.len() == 32 {
            vault.unlock(&vault_master_key);
        } else {
            vault.stay_locked();
        }

        register_content_opener(opener);

        let runtime = RuntimeBuilder::new_multi_thread()
            .enable_all()
            .thread_name("sonora-tokio")
            .build()
            .context("cannot start async runtime")?;

        let local_provider = local::LocalProvider::new(cache_path, database.clone(), cache);
        let local_session = runtime
            .block_on(local_provider.scan(
                Vec::new(),
                music::progress::reserve(),
                ScanDepth::Cached,
            ))
            .context("cannot initialize local playlist store")?;

        let spotify = Arc::new(SpotifyProvider::from_env());
        let youtube = Arc::new(YouTubeProvider::new());

        let providers = Arc::new(RwLock::new(ProvidersState {
            local_api: local_session.api,
            local_features: local_session.features,
            spotify: None,
            youtube: None,
            spotify_status: ProviderStatus {
                source: SourceKind::Spotify,
                auth_state: AuthState::SignedOut,
                display_name: None,
                error: None,
            },
            youtube_status: ProviderStatus {
                source: SourceKind::YouTube,
                auth_state: AuthState::SignedOut,
                display_name: None,
                error: None,
            },
            spotify_login_gen: 0,
        }));

        let snapshot = Arc::new(Mutex::new(PlaybackSnapshot::default()));
        let (player_tx, cmd_rx) = mpsc::unbounded_channel();
        let (event_tx, event_rx) = mpsc::unbounded_channel();

        let runtime_handle = runtime.handle().clone();
        let actor = PlaybackActor::new(ActorInit {
            runtime_handle,
            database: database.clone(),
            vault,
            providers: providers.clone(),
            spotify_provider: spotify.clone(),
            youtube_provider: youtube.clone(),
            listener: listener.clone(),
            snapshot: snapshot.clone(),
            cmd_rx,
            event_tx,
            event_rx,
        });
        runtime.spawn(actor.run());

        let potoken_listener = listener.clone();
        runtime.spawn(async move {
            loop {
                music::potoken::asked().await;
                if let Some(binding) = music::potoken::wanted() {
                    potoken_listener.on_po_token_requested(binding);
                }
            }
        });

        Ok(Arc::new(Self {
            runtime,
            database,
            saf_store,
            spotify,
            youtube,
            providers,
            listener,
            player_tx,
            snapshot,
        }))
    }

    /// Attempts to restore persisted Spotify and YouTube Music sessions independently,
    /// publishing each provider as soon as its restore completes.
    pub fn restore_sessions(&self) -> Result<Vec<ProviderStatus>, CoreError> {
        let statuses = self.runtime.block_on(async {
            tokio::join!(
                self.restore_one(SourceKind::Spotify, false, self.spotify.restore()),
                self.restore_one(SourceKind::YouTube, true, self.youtube.restore()),
            );
            self.providers.read().await.statuses()
        });
        Ok(statuses)
    }

    /// Returns the current sign-in status for Local, Spotify, and YouTube Music.
    pub fn provider_statuses(&self) -> Vec<ProviderStatus> {
        self.runtime
            .block_on(async { self.providers.read().await.statuses() })
    }

    /// Runs Spotify's OAuth PKCE flow, notifying Kotlin via `on_auth_url` for Custom Tabs login.
    pub fn sign_in_spotify(&self) -> Result<ProviderStatus, CoreError> {
        self.runtime.block_on(async {
            let my_gen = {
                let mut guard = self.providers.write().await;
                guard.spotify_login_gen = guard.spotify_login_gen.wrapping_add(1);
                guard.spotify_status = ProviderStatus {
                    source: SourceKind::Spotify,
                    auth_state: AuthState::SigningIn,
                    display_name: None,
                    error: None,
                };
                self.listener.on_providers_changed(guard.statuses());
                guard.spotify_login_gen
            };

            let listener = self.listener.clone();
            let prompt: music::PromptSink = Arc::new(move |prompt| match prompt {
                SignInPrompt::Url(url) | SignInPrompt::Window(url) => {
                    listener.on_auth_url(SourceKind::Spotify, url);
                }
                SignInPrompt::Code { url, .. } => {
                    listener.on_auth_url(SourceKind::Spotify, url);
                }
                SignInPrompt::Accounts(_) | SignInPrompt::Secret => {}
            });
            let (_tx, rx) = mpsc::unbounded_channel();
            let outcome = self.spotify.sign_in(SignIn::Default, prompt, rx).await;

            let mut guard = self.providers.write().await;
            if guard.spotify_login_gen != my_gen {
                return Err(CoreError::message(
                    "Spotify sign-in was superseded".to_owned(),
                ));
            }
            let status = match outcome {
                Ok(session) => {
                    let status = ProviderStatus {
                        source: SourceKind::Spotify,
                        auth_state: AuthState::SignedIn,
                        display_name: Some(session.profile.display_name.clone()),
                        error: None,
                    };
                    guard.spotify = Some(Arc::new(session));
                    guard.spotify_status = status.clone();
                    Ok(status)
                }
                Err(error) => {
                    let message = format!("{error:#}");
                    let cancelled = error
                        .chain()
                        .filter_map(|cause| cause.downcast_ref::<music::SignInFailure>())
                        .any(|failure| failure.0 == music::SignInProblem::Cancelled);
                    guard.spotify = None;
                    guard.spotify_status = ProviderStatus {
                        source: SourceKind::Spotify,
                        auth_state: if cancelled {
                            AuthState::SignedOut
                        } else {
                            AuthState::Error
                        },
                        display_name: None,
                        error: if cancelled {
                            None
                        } else {
                            Some(message.clone())
                        },
                    };
                    Err(CoreError::message(message))
                }
            };
            self.listener.on_providers_changed(guard.statuses());
            if status.is_ok() {
                let _ = self.player_tx.send(PlayerCmd::RefreshProvider {
                    source: SourceKind::Spotify,
                });
            }
            status
        })
    }

    /// Cancels an in-flight Spotify PKCE browser login and clears the signing-in status.
    pub fn cancel_spotify_sign_in(&self) {
        self.spotify.abandon();
        self.runtime.block_on(async {
            let mut guard = self.providers.write().await;
            guard.spotify_login_gen = guard.spotify_login_gen.wrapping_add(1);
            guard.spotify = None;
            guard.spotify_status = ProviderStatus {
                source: SourceKind::Spotify,
                auth_state: AuthState::SignedOut,
                display_name: None,
                error: None,
            };
            self.listener.on_providers_changed(guard.statuses());
        });
        let _ = self.player_tx.send(PlayerCmd::RefreshProvider {
            source: SourceKind::Spotify,
        });
    }

    /// Signs into YouTube Music using cookies captured from the in-app WebView dialog.
    pub fn sign_in_youtube_cookies(&self, cookies: String) -> Result<ProviderStatus, CoreError> {
        self.runtime.block_on(async {
            {
                let mut guard = self.providers.write().await;
                guard.youtube_status = ProviderStatus {
                    source: SourceKind::YouTube,
                    auth_state: AuthState::SigningIn,
                    display_name: None,
                    error: None,
                };
                self.listener.on_providers_changed(guard.statuses());
            }

            let (tx, rx) = mpsc::unbounded_channel();
            let cookie_header = cookies;
            let prompt: music::PromptSink = Arc::new(move |prompt| match prompt {
                SignInPrompt::Secret => {
                    let _ = tx.send(cookie_header.clone());
                }
                SignInPrompt::Accounts(choices) => {
                    if let Some(first) = choices.accounts.first() {
                        let _ = tx.send(first.id.clone());
                    }
                }
                SignInPrompt::Url(_) | SignInPrompt::Window(_) | SignInPrompt::Code { .. } => {}
            });

            let outcome = self.youtube.sign_in(SignIn::Secret, prompt, rx).await;
            let mut guard = self.providers.write().await;
            let status = match outcome {
                Ok(session) => {
                    let status = ProviderStatus {
                        source: SourceKind::YouTube,
                        auth_state: AuthState::SignedIn,
                        display_name: Some(session.profile.display_name.clone()),
                        error: None,
                    };
                    guard.youtube = Some(Arc::new(session));
                    guard.youtube_status = status.clone();
                    Ok(status)
                }
                Err(error) => {
                    let message = format!("{error:#}");
                    guard.youtube = None;
                    guard.youtube_status = ProviderStatus {
                        source: SourceKind::YouTube,
                        auth_state: AuthState::Error,
                        display_name: None,
                        error: Some(message.clone()),
                    };
                    Err(CoreError::message(message))
                }
            };
            self.listener.on_providers_changed(guard.statuses());
            if status.is_ok() {
                let _ = self.player_tx.send(PlayerCmd::RefreshProvider {
                    source: SourceKind::YouTube,
                });
            }
            status
        })
    }

    /// Signs out of Spotify or YouTube Music and clears stored credentials.
    pub fn sign_out(&self, source: SourceKind) {
        self.runtime.block_on(async {
            let mut guard = self.providers.write().await;
            match source {
                SourceKind::Local => {}
                SourceKind::Spotify => {
                    self.spotify.sign_out();
                    guard.spotify_login_gen = guard.spotify_login_gen.wrapping_add(1);
                    guard.spotify = None;
                    guard.spotify_status = ProviderStatus {
                        source: SourceKind::Spotify,
                        auth_state: AuthState::SignedOut,
                        display_name: None,
                        error: None,
                    };
                }
                SourceKind::YouTube => {
                    self.youtube.sign_out();
                    guard.youtube = None;
                    guard.youtube_status = ProviderStatus {
                        source: SourceKind::YouTube,
                        auth_state: AuthState::SignedOut,
                        display_name: None,
                        error: None,
                    };
                }
            }
            self.listener.on_providers_changed(guard.statuses());
        });
        let _ = self.player_tx.send(PlayerCmd::RefreshProvider { source });
    }

    /// Marks the Android WebView BotGuard PO token minter as warm or cold.
    pub fn set_po_token_warm(&self, warm: bool) {
        music::potoken::set_warm(warm);
    }

    /// Supplies a freshly minted YouTube PO token for `binding`.
    pub fn submit_po_token(&self, binding: String, token: String) {
        music::potoken::give(&binding, token);
    }

    /// Marks a pending YouTube PO token mint request as failed.
    pub fn fail_po_token(&self) {
        music::potoken::failed();
    }

    /// Loads the unified home hub across Local (SAF + mixed playlists), Spotify, and YouTube Music.
    pub fn load_hub(&self) -> Result<Vec<HubSectionDto>, CoreError> {
        self.runtime.block_on(async {
            let mut sections = Vec::new();
            let (local_api, spotify_session, youtube_session) = {
                let guard = self.providers.read().await;
                (
                    guard.local_api.clone(),
                    guard.spotify.clone(),
                    guard.youtube.clone(),
                )
            };

            sections.push(build_local_hub(&self.saf_store, &*local_api).await);

            let spotify_fut = async {
                let session = spotify_session?;
                let src = TrackSource::provider("spotify");
                // Spotify's home is Casita plus Made For You, which is where the DJ lives, and
                // it is small enough to read whole. YouTube is the source with many pages.
                let home = hub::load_source_home(&*session.api, &src).await;
                Some(hub_home_section(SourceKind::Spotify, "Spotify", src, home))
            };
            let youtube_fut = async {
                let session = youtube_session?;
                let src = TrackSource::provider("youtube");
                let home = hub::load_source_home_page(&*session.api, &src).await;
                Some(hub_home_section(
                    SourceKind::YouTube,
                    "YouTube Music",
                    src,
                    home,
                ))
            };

            let (sp_sec, yt_sec) = futures::join!(spotify_fut, youtube_fut);
            if let Some(sec) = sp_sec {
                sections.push(sec);
            }
            if let Some(sec) = yt_sec {
                sections.push(sec);
            }
            Ok(sections)
        })
    }

    /// Searches across all connected sources or one selected `source_filter`.
    pub fn search(
        &self,
        query: String,
        source_filter: Option<SourceKind>,
    ) -> Result<SearchResultDto, CoreError> {
        self.runtime.block_on(async {
            let trimmed = query.trim();
            if trimmed.is_empty() {
                return Ok(SearchResultDto {
                    tracks: Vec::new(),
                    albums: Vec::new(),
                    artists: Vec::new(),
                    playlists: Vec::new(),
                    errors: Vec::new(),
                });
            }

            let (local_api, spotify_session, youtube_session) = {
                let guard = self.providers.read().await;
                (
                    guard.local_api.clone(),
                    guard.spotify.clone(),
                    guard.youtube.clone(),
                )
            };

            let include_local = matches!(source_filter, None | Some(SourceKind::Local));
            let include_spotify = matches!(source_filter, None | Some(SourceKind::Spotify));
            let include_youtube = matches!(source_filter, None | Some(SourceKind::YouTube));

            let mut out = SearchResultDto {
                tracks: Vec::new(),
                albums: Vec::new(),
                artists: Vec::new(),
                playlists: Vec::new(),
                errors: Vec::new(),
            };

            if include_local {
                match self.saf_store.search(trimmed) {
                    Ok((tracks, albums, artists)) => {
                        out.tracks.extend(
                            tracks
                                .iter()
                                .map(|track| TrackDto::from_track(track, SourceKind::Local)),
                        );
                        out.albums.extend(
                            albums
                                .iter()
                                .map(|album| AlbumDto::from_album(album, SourceKind::Local)),
                        );
                        out.artists.extend(
                            artists
                                .iter()
                                .map(|artist| ArtistDto::from_saved(artist, SourceKind::Local)),
                        );
                    }
                    Err(error) => out.errors.push(format!("Local: {error:#}")),
                }
                if let Ok(playlists) = local_api.playlists().await {
                    let needle = trimmed.to_lowercase();
                    out.playlists.extend(
                        playlists
                            .iter()
                            .filter(|playlist| playlist.name.to_lowercase().contains(&needle))
                            .map(|playlist| {
                                PlaylistDto::from_playlist(playlist, SourceKind::Local)
                            }),
                    );
                }
            }

            let sp_fut = async {
                if !include_spotify {
                    return None;
                }
                let session = spotify_session?;
                let found = session.api.search_all(trimmed).await;
                Some((
                    SourceKind::Spotify,
                    stamp_found(found, &TrackSource::provider("spotify")),
                ))
            };
            let yt_fut = async {
                if !include_youtube {
                    return None;
                }
                let session = youtube_session?;
                let found = session.api.search_all(trimmed).await;
                Some((
                    SourceKind::YouTube,
                    stamp_found(found, &TrackSource::provider("youtube")),
                ))
            };

            let (sp_res, yt_res) = futures::join!(sp_fut, yt_fut);
            for (kind, found) in sp_res.into_iter().chain(yt_res) {
                collect_found(&mut out, kind, found);
            }

            Ok(out)
        })
    }

    /// Reads recently played tracks stored across sources.
    pub fn recent_plays(&self, limit: u32) -> Result<Vec<TrackDto>, CoreError> {
        let cap = usize::try_from(limit).unwrap_or(PLAYS_LIMIT).max(1);
        let conn = self.database.open()?;
        let mut stmt = conn
            .prepare(
                "SELECT provider, track_id, name, playable, artists, artist_refs, album, album_id,
                        cover, duration_ms, explicit
                 FROM plays
                 WHERE scope = ?1
                 ORDER BY played_at DESC
                 LIMIT ?2",
            )
            .context("cannot query recent plays")?;
        let mut seen = std::collections::HashSet::new();
        let mut rows_out = Vec::new();
        let mapped = stmt
            .query_map(
                params![
                    PLAYS_SCOPE,
                    i64::try_from(cap.saturating_mul(2)).unwrap_or(100)
                ],
                |row| {
                    let provider: String = row.get(0)?;
                    let track_id: String = row.get(1)?;
                    let name: String = row.get(2)?;
                    let playable: i64 = row.get(3)?;
                    let artists: String = row.get(4)?;
                    let artist_refs_json: String = row.get(5)?;
                    let album: String = row.get(6)?;
                    let album_id: Option<String> = row.get(7)?;
                    let cover: Option<String> = row.get(8)?;
                    let duration_ms: i64 = row.get(9)?;
                    let explicit: i64 = row.get(10)?;
                    Ok((
                        provider,
                        track_id,
                        name,
                        playable != 0,
                        artists,
                        artist_refs_json,
                        album,
                        album_id,
                        cover,
                        u64::try_from(duration_ms).unwrap_or(0),
                        explicit != 0,
                    ))
                },
            )
            .context("cannot decode recent plays")?;

        let dj = self.runtime.block_on(async {
            self.providers
                .read()
                .await
                .spotify
                .as_ref()
                .and_then(|s| s.features.get::<dyn Dj>())
        });
        let mut stale_dj_ids = Vec::new();
        for row in mapped {
            let (
                provider,
                track_id,
                name,
                playable,
                artists,
                artist_refs_json,
                album,
                album_id,
                cover,
                duration_ms,
                explicit,
            ) = row.context("cannot read play row")?;
            let domain_source = TrackSource::read(&provider);
            let Some(source_kind) = SourceKind::from_track_source(&domain_source) else {
                continue;
            };
            if source_kind == SourceKind::Spotify
                && dj
                    .as_ref()
                    .is_some_and(|dj| dj.speaks(&TrackId::from(track_id.clone())))
            {
                stale_dj_ids.push(track_id);
                continue;
            }
            if !seen.insert((source_kind, track_id.clone())) {
                continue;
            }
            let parsed_refs: Vec<ArtistRef> =
                serde_json::from_str(&artist_refs_json).unwrap_or_default();
            let artist_ids = parsed_refs
                .into_iter()
                .filter(|artist| !artist.channel)
                .map(|artist| crate::models::ArtistRefDto {
                    id: artist.id.map(|id| id.to_string()),
                    name: artist.name,
                })
                .collect();
            rows_out.push(TrackDto {
                id: track_id,
                source: source_kind,
                title: name,
                artists,
                artist_ids,
                album,
                album_id,
                cover_url: cover,
                duration_ms,
                explicit,
                playable,
                track_number: 0,
            });
            if rows_out.len() >= cap {
                break;
            }
        }
        drop(stmt);
        for stale_id in stale_dj_ids {
            let _ = conn.execute(
                "DELETE FROM plays WHERE scope = ?1 AND track_id = ?2",
                params![PLAYS_SCOPE, stale_id],
            );
        }
        Ok(rows_out)
    }

    /// Lists tracks belonging to `source`'s library.
    pub fn library_tracks(&self, source: SourceKind) -> Result<Vec<TrackDto>, CoreError> {
        if source == SourceKind::Local {
            let tracks = self.saf_store.tracks()?;
            return Ok(tracks
                .iter()
                .map(|track| TrackDto::from_track(track, SourceKind::Local))
                .collect());
        }
        self.runtime.block_on(async {
            let session = self.require_session(source).await?;
            let tracks = match session.shape {
                music::Shape::Saved => session.api.saved_tracks().await?,
                music::Shape::Catalog(_) => session.api.all_tracks().await?,
            };
            Ok(tracks
                .iter()
                .map(|track| TrackDto::from_track(track, source))
                .collect())
        })
    }

    /// Lists albums belonging to `source`'s library.
    pub fn library_albums(&self, source: SourceKind) -> Result<Vec<AlbumDto>, CoreError> {
        if source == SourceKind::Local {
            let albums = self.saf_store.albums()?;
            return Ok(albums
                .iter()
                .map(|album| AlbumDto::from_album(album, SourceKind::Local))
                .collect());
        }
        self.runtime.block_on(async {
            let session = self.require_session(source).await?;
            let albums = match session.shape {
                music::Shape::Saved => session.api.saved_albums().await?,
                music::Shape::Catalog(_) => session.api.all_albums().await?,
            };
            Ok(albums
                .iter()
                .map(|album| AlbumDto::from_album(album, source))
                .collect())
        })
    }

    /// Lists artists belonging to `source`'s library.
    pub fn library_artists(&self, source: SourceKind) -> Result<Vec<ArtistDto>, CoreError> {
        if source == SourceKind::Local {
            let artists = self.saf_store.artists()?;
            return Ok(artists
                .iter()
                .map(|artist| ArtistDto::from_saved(artist, SourceKind::Local))
                .collect());
        }
        self.runtime.block_on(async {
            let session = self.require_session(source).await?;
            let artists = match session.shape {
                music::Shape::Saved => session.api.saved_artists().await?,
                music::Shape::Catalog(_) => session.api.all_artists().await?,
            };
            Ok(artists
                .iter()
                .map(|artist| ArtistDto::from_saved(artist, source))
                .collect())
        })
    }

    /// Lists playlists belonging to `source` (`Local` includes all mixed playlists).
    pub fn library_playlists(&self, source: SourceKind) -> Result<Vec<PlaylistDto>, CoreError> {
        self.runtime.block_on(async {
            let playlists = match source {
                SourceKind::Local => {
                    let api = self.providers.read().await.local_api.clone();
                    api.playlists().await?
                }
                _ => {
                    let session = self.require_session(source).await?;
                    session.api.playlists().await?
                }
            };
            Ok(playlists
                .iter()
                .map(|playlist| PlaylistDto::from_playlist(playlist, source))
                .collect())
        })
    }

    /// Fetches album details and tracks from `source`.
    pub fn album_detail(
        &self,
        source: SourceKind,
        id: String,
    ) -> Result<AlbumDetailDto, CoreError> {
        if source == SourceKind::Local {
            let detail = self
                .saf_store
                .album_detail(&id)?
                .ok_or_else(|| CoreError::message(format!("album {id} not found")))?;
            return Ok(AlbumDetailDto::from_detail(&detail, SourceKind::Local));
        }
        self.runtime.block_on(async {
            let session = self.require_session(source).await?;
            let detail = session.api.album(&id).await?;
            Ok(AlbumDetailDto::from_detail(&detail, source))
        })
    }

    /// Fetches artist details, top tracks, and albums from `source`.
    pub fn artist_detail(
        &self,
        source: SourceKind,
        id: String,
    ) -> Result<ArtistDetailDto, CoreError> {
        if source == SourceKind::Local {
            let artist = self
                .saf_store
                .artist_detail(&id)?
                .ok_or_else(|| CoreError::message(format!("artist {id} not found")))?;
            return Ok(ArtistDetailDto::from_artist(
                &id,
                &artist,
                SourceKind::Local,
            ));
        }
        self.runtime.block_on(async {
            let session = self.require_session(source).await?;
            let artist = session.api.artist(&id).await?;
            Ok(ArtistDetailDto::from_artist(&id, &artist, source))
        })
    }

    /// Fetches playlist metadata and tracks from `source` (including Local mixed playlists).
    pub fn playlist_detail(
        &self,
        source: SourceKind,
        id: String,
    ) -> Result<PlaylistDetailDto, CoreError> {
        self.runtime.block_on(async {
            let detail = match source {
                SourceKind::Local => {
                    let api = self.providers.read().await.local_api.clone();
                    api.playlist(&id).await?
                }
                _ => {
                    let session = self.require_session(source).await?;
                    session.api.playlist(&id).await?
                }
            };
            Ok(PlaylistDetailDto::from_detail(&detail, source))
        })
    }

    /// Lists every local mixed playlist stored on this device.
    pub fn list_mixed_playlists(&self) -> Result<Vec<PlaylistDto>, CoreError> {
        self.runtime.block_on(async {
            let api = self.providers.read().await.local_api.clone();
            let playlists = api.playlists().await?;
            Ok(playlists
                .iter()
                .filter(|playlist| playlist.mixed)
                .map(|playlist| PlaylistDto::from_playlist(playlist, SourceKind::Local))
                .collect())
        })
    }

    /// Creates a new mixed playlist able to hold Local, Spotify, and YouTube tracks together.
    pub fn create_mixed_playlist(&self, name: String) -> Result<PlaylistDto, CoreError> {
        let trimmed = name.trim();
        if trimmed.is_empty() {
            return Err(CoreError::message("playlist name cannot be empty"));
        }
        self.runtime.block_on(async {
            let (api, features) = {
                let guard = self.providers.read().await;
                (guard.local_api.clone(), guard.local_features.clone())
            };
            let mixed = features
                .get::<dyn MixedPlaylists>()
                .ok_or_else(|| CoreError::message("mixed playlists are unavailable"))?;
            let id = mixed.create_mixed_playlist(trimmed).await?;
            let detail = api.playlist(&id).await?;
            Ok(PlaylistDto::from_playlist(
                &detail.playlist,
                SourceKind::Local,
            ))
        })
    }

    /// Renames a local or mixed playlist.
    pub fn rename_mixed_playlist(&self, id: String, name: String) -> Result<(), CoreError> {
        let trimmed = name.trim();
        if trimmed.is_empty() {
            return Err(CoreError::message("playlist name cannot be empty"));
        }
        self.runtime.block_on(async {
            let api = self.providers.read().await.local_api.clone();
            api.rename_playlist(&id, trimmed).await?;
            Ok(())
        })
    }

    /// Deletes a local or mixed playlist.
    pub fn delete_mixed_playlist(&self, id: String) -> Result<(), CoreError> {
        self.runtime.block_on(async {
            let api = self.providers.read().await.local_api.clone();
            api.delete_playlist(&id).await?;
            Ok(())
        })
    }

    /// Adds multi-source tracks into a mixed playlist, preserving each track's source.
    pub fn add_tracks_to_mixed_playlist(
        &self,
        playlist_id: String,
        tracks: Vec<TrackDto>,
    ) -> Result<(), CoreError> {
        if tracks.is_empty() {
            return Ok(());
        }
        let domain_tracks: Vec<Track> = tracks.iter().map(TrackDto::to_track).collect();
        self.runtime.block_on(async {
            let features = self.providers.read().await.local_features.clone();
            let mixed = features
                .get::<dyn MixedPlaylists>()
                .ok_or_else(|| CoreError::message("mixed playlists are unavailable"))?;
            mixed.add_mixed_tracks(&playlist_id, &domain_tracks).await?;
            Ok(())
        })
    }

    /// Removes one `(source, track_id)` entry from a mixed playlist.
    pub fn remove_track_from_mixed_playlist(
        &self,
        playlist_id: String,
        source: SourceKind,
        track_id: String,
    ) -> Result<(), CoreError> {
        let mut target = Track {
            id: Some(TrackId::from(track_id.as_str())),
            ..Track::default()
        };
        let domain_source = source.to_track_source();
        target.meta.edit(|meta| meta.source = Some(domain_source));
        self.runtime.block_on(async {
            let features = self.providers.read().await.local_features.clone();
            let mixed = features
                .get::<dyn MixedPlaylists>()
                .ok_or_else(|| CoreError::message("mixed playlists are unavailable"))?;
            mixed.remove_mixed_tracks(&playlist_id, &[target]).await?;
            Ok(())
        })
    }

    /// Lists SAF folders or file batches imported by the listener.
    pub fn list_saf_roots(&self) -> Result<Vec<SafRootDto>, CoreError> {
        Ok(self
            .saf_store
            .list_roots()?
            .into_iter()
            .map(SafRootDto::from)
            .collect())
    }

    /// Persists tracks extracted after the listener explicitly picks a SAF folder or audio files.
    pub fn import_saf_tracks(
        &self,
        root_uri: String,
        root_label: String,
        tracks: Vec<SafTrackInput>,
    ) -> Result<u32, CoreError> {
        let entries: Vec<SafTrackEntry> = tracks.into_iter().map(SafTrackEntry::from).collect();
        Ok(self
            .saf_store
            .import_tracks(&root_uri, &root_label, &entries)?)
    }

    /// Removes a previously imported SAF root and its tracks.
    pub fn remove_saf_root(&self, root_uri: String) -> Result<(), CoreError> {
        Ok(self.saf_store.remove_root(&root_uri)?)
    }

    /// Replaces the queue with `tracks` and starts playing from `start_index`.
    pub fn play_tracks(&self, tracks: Vec<TrackDto>, start_index: u32) {
        if tracks.is_empty() {
            return;
        }
        let origin = tracks
            .get(usize::try_from(start_index).unwrap_or(0))
            .map(|track| track.source);
        let domain_tracks: Vec<Track> = tracks.iter().map(TrackDto::to_track).collect();
        let idx = usize::try_from(start_index).unwrap_or(0);
        let _ = self.player_tx.send(PlayerCmd::PlayTracks {
            tracks: domain_tracks,
            start_index: idx,
            origin,
        });
    }

    /// Inserts `track` right after the currently playing track.
    pub fn enqueue_next(&self, track: TrackDto) {
        let _ = self.player_tx.send(PlayerCmd::EnqueueNext {
            track: track.to_track(),
        });
    }

    /// Appends `track` after manually queued tracks.
    pub fn enqueue_tail(&self, track: TrackDto) {
        let _ = self.player_tx.send(PlayerCmd::EnqueueTail {
            track: track.to_track(),
        });
    }

    /// Jumps to `index` in `[past..., current, upcoming...]`.
    pub fn jump_to_queue_index(&self, index: u32) {
        let _ = self.player_tx.send(PlayerCmd::JumpToIndex {
            index: usize::try_from(index).unwrap_or(0),
        });
    }

    /// Removes the item at `index` from the upcoming queue (past/current items are left untouched).
    pub fn remove_queue_index(&self, index: u32) {
        let _ = self.player_tx.send(PlayerCmd::RemoveQueueIndex {
            index: usize::try_from(index).unwrap_or(0),
        });
    }

    /// Resumes playback.
    pub fn play(&self) {
        let _ = self.player_tx.send(PlayerCmd::Play);
    }

    /// Pauses playback.
    pub fn pause(&self) {
        let _ = self.player_tx.send(PlayerCmd::Pause);
    }

    /// Toggles between playing and paused.
    pub fn toggle_play_pause(&self) {
        let _ = self.player_tx.send(PlayerCmd::TogglePlayPause);
    }

    /// Stops playback and drops active stream buffering.
    pub fn stop(&self) {
        let _ = self.player_tx.send(PlayerCmd::Stop);
    }

    /// Advances to the next track in the queue.
    pub fn next_track(&self) {
        let _ = self.player_tx.send(PlayerCmd::Next);
    }

    /// Steps back to the previous track or restarts if past the opening threshold.
    pub fn previous_track(&self) {
        let _ = self.player_tx.send(PlayerCmd::Previous);
    }

    /// Seeks playback to `position_ms`.
    pub fn seek_to(&self, position_ms: u64) {
        let _ = self.player_tx.send(PlayerCmd::SeekTo {
            position: Duration::from_millis(position_ms),
        });
    }

    /// Enables or disables queue shuffle.
    pub fn set_shuffle(&self, enabled: bool) {
        let _ = self.player_tx.send(PlayerCmd::SetShuffle { enabled });
    }

    /// Sets repeat mode explicitly.
    pub fn set_repeat(&self, mode: RepeatMode) {
        let _ = self
            .player_tx
            .send(PlayerCmd::SetRepeat { mode: mode.into() });
    }

    /// Cycles repeat mode (`Off -> All -> One -> Off`).
    pub fn cycle_repeat(&self) {
        let _ = self.player_tx.send(PlayerCmd::CycleRepeat);
    }

    /// Sets user playback volume (`0.0..=1.0`).
    pub fn set_volume(&self, volume: f32) {
        let _ = self.player_tx.send(PlayerCmd::SetVolume { volume });
    }

    /// Temporarily attenuates playback gain when Android requests audio ducking.
    pub fn set_ducking(&self, ducked: bool) {
        let _ = self.player_tx.send(PlayerCmd::SetDucking { ducked });
    }

    /// Enables or disables replay-gain / loudness normalization.
    pub fn set_normalization(&self, enabled: bool) {
        let _ = self.player_tx.send(PlayerCmd::SetNormalization { enabled });
    }

    /// Updates the 10-band parametric equalizer state and gains in decibels.
    pub fn set_equalizer(&self, enabled: bool, bands_db: Vec<f32>) {
        let _ = self
            .player_tx
            .send(PlayerCmd::SetEqualizer { enabled, bands_db });
    }

    /// Jumps to the next Spotify DJ section opener when playing a DJ set, or skips next.
    pub fn dj_next_section(&self) {
        let _ = self.player_tx.send(PlayerCmd::DjNextSection);
    }

    /// Configures the Android glibc/memfd/FIFO runtime paths for Spotify Soloist.
    pub fn configure_soloist_android(
        &self,
        native_lib_dir: String,
        lib_dir: String,
        ca_pem: String,
        work_dir: String,
        tmp_dir: String,
        pcm_fifo: String,
    ) {
        #[cfg(target_os = "android")]
        soloist::configure_android(soloist::AndroidRuntime {
            native_lib_dir: PathBuf::from(native_lib_dir),
            lib_dir: PathBuf::from(lib_dir),
            ca_pem: PathBuf::from(ca_pem),
            work_dir: PathBuf::from(work_dir),
            tmp_dir: PathBuf::from(tmp_dir),
            pcm_fifo: PathBuf::from(pcm_fifo),
        });
        #[cfg(not(target_os = "android"))]
        let _ = (native_lib_dir, lib_dir, ca_pem, work_dir, tmp_dir, pcm_fifo);
    }

    /// Returns the current Spotify Soloist installation and pairing status.
    pub fn soloist_status(&self) -> SoloistStatusDto {
        let username = self.runtime.block_on(async {
            self.providers
                .read()
                .await
                .spotify
                .as_ref()
                .map(|s| s.profile.id.clone())
        });
        build_soloist_status(username.as_deref())
    }

    /// Downloads (if needed) and pairs Spotify Soloist using the user's Developer Dashboard API key.
    pub fn soloist_setup(&self, api_key: String) -> Result<SoloistStatusDto, CoreError> {
        let key = api_key.trim().to_owned();
        if key.is_empty() {
            return Err(CoreError::Message {
                detail: "Ingresa tu API key de Spotify Soloist".to_owned(),
            });
        }
        if !soloist::supported() {
            return Err(CoreError::Message {
                detail: "Spotify Soloist solo está disponible en dispositivos arm64".to_owned(),
            });
        }
        let listener = self.listener.clone();
        self.runtime.block_on(async move {
            if soloist::installed().is_none() {
                soloist::fetch().await.map_err(|e| CoreError::Message {
                    detail: format!("No se pudo descargar Soloist: {e:#}"),
                })?;
            }
            let session = {
                let guard = self.providers.read().await;
                guard.spotify.clone()
            };
            let account = session.as_ref().map(|s| s.profile.id.clone());
            let signer: Option<soloist::Signer> = session.as_ref().map(|s| {
                let api = s.api.clone();
                let f: soloist::Signer = Box::new(move |pairing| {
                    let api = api.clone();
                    Box::pin(async move { api.pairing_code(&pairing).await })
                });
                f
            });
            let (listening_tx, _listening_rx) = tokio::sync::oneshot::channel();
            let (manual_tx, manual_rx) = tokio::sync::oneshot::channel();
            let toast_listener = listener.clone();
            let manual_task = tokio::spawn(async move {
                if manual_rx.await.is_ok() {
                    toast_listener.on_toast(
                        "Abre la app oficial de Spotify y selecciona 'Sonora Soloist' en Dispositivos".to_owned(),
                    );
                }
            });
            let pair_res = soloist::pair(key, account.clone(), signer, listening_tx, manual_tx).await;
            manual_task.abort();
            pair_res.map_err(|trouble| {
                let detail = match trouble {
                    soloist::Trouble::Key => "Spotify rechazó la API key de Soloist".to_owned(),
                    soloist::Trouble::Account(other) => {
                        format!("Soloist se emparejó con otra cuenta ({other})")
                    }
                    soloist::Trouble::Waited => {
                        "Tiempo agotado esperando emparejamiento en Spotify Connect".to_owned()
                    }
                    soloist::Trouble::Failed(msg) => format!("Error al emparejar Soloist: {msg}"),
                };
                CoreError::Message { detail }
            })?;
            let _ = soloist::enable(true);
            let _ = self.player_tx.send(PlayerCmd::RefreshProvider {
                source: SourceKind::Spotify,
            });
            listener.on_toast("Spotify Soloist activado correctamente".to_owned());
            Ok(build_soloist_status(account.as_deref()))
        })
    }

    /// Enables or disables Soloist playback without removing its pairing.
    pub fn soloist_set_enabled(&self, enabled: bool) -> Result<SoloistStatusDto, CoreError> {
        soloist::enable(enabled).map_err(|e| CoreError::Message {
            detail: format!("No se pudo cambiar el estado de Soloist: {e:#}"),
        })?;
        let _ = self.player_tx.send(PlayerCmd::RefreshProvider {
            source: SourceKind::Spotify,
        });
        Ok(self.soloist_status())
    }

    /// Uninstalls Soloist binary, key, and pairing data.
    pub fn soloist_remove(&self) -> Result<SoloistStatusDto, CoreError> {
        soloist::remove().map_err(|e| CoreError::Message {
            detail: format!("No se pudo desinstalar Soloist: {e:#}"),
        })?;
        let _ = self.player_tx.send(PlayerCmd::RefreshProvider {
            source: SourceKind::Spotify,
        });
        Ok(self.soloist_status())
    }

    /// Returns the latest playback state snapshot immediately.
    pub fn playback_snapshot(&self) -> PlaybackSnapshot {
        self.snapshot
            .lock()
            .unwrap_or_else(PoisonError::into_inner)
            .clone()
    }

    /// Returns captured diagnostic log entries from Rust and Kotlin.
    pub fn recent_logs(&self) -> Vec<LogEntryDto> {
        crate::logs::snapshot()
    }

    /// Clears captured diagnostic log entries.
    pub fn clear_logs(&self) {
        crate::logs::clear();
    }

    /// Appends one diagnostic log entry from Kotlin.
    pub fn append_log(&self, level: LogLevel, tag: String, message: String) {
        crate::logs::record(level, &tag, message);
    }

    /// Resolves and ranks lyrics for `track` across local tags and online providers.
    pub fn load_lyrics(&self, track: TrackDto) -> Result<Option<LyricsDto>, CoreError> {
        let domain = track.to_track();
        let track_key = domain.id.as_ref().and_then(|id| {
            if id.is_station() {
                return None;
            }
            let kind = match track.source {
                SourceKind::Local => LOCAL,
                SourceKind::Spotify => "spotify",
                SourceKind::YouTube => "youtube",
            };
            Some(TrackKey {
                provider: kind,
                kind,
                id: id.to_string(),
            })
        });
        let query = LyricsQuery {
            title: track.title,
            artist: track.artists,
            album: (!track.album.trim().is_empty()).then_some(track.album),
            duration: Duration::from_millis(track.duration_ms),
            track: track_key,
        };

        self.runtime.block_on(async {
            let guard = self.providers.read().await;
            if track.source == SourceKind::Spotify
                && let Some(id) = domain.id.as_ref()
                && let Some(spotify) = guard.spotify.as_ref()
                && let Some(dj) = spotify.features.get::<dyn Dj>()
                && dj.speaks(id)
            {
                return Ok(None);
            }
            let http = music::tls::client();
            let mut providers: Vec<Arc<dyn LyricsProvider>> = Vec::new();
            if track.source == SourceKind::Local {
                providers.push(Arc::new(local::LocalLyrics));
            }
            if guard.spotify.is_some() {
                providers.push(Arc::new(self.spotify.lyrics()));
            }
            if guard.youtube.is_some() || track.source == SourceKind::YouTube {
                providers.push(Arc::new(YouTubeLyrics::new()));
            }
            providers.push(Arc::new(LrcRed::new(http.clone())));
            providers.push(Arc::new(LrcLib::new(http.clone())));
            providers.push(Arc::new(NetEase::new(http.clone())));
            providers.push(Arc::new(Kugou::new(http)));
            drop(guard);

            let (tx, mut rx) = mpsc::unbounded_channel();
            let _answered = gather(providers, query.clone(), tx).await?;
            let mut hits = Vec::new();
            while let Ok((_, batch)) = rx.try_recv() {
                hits.extend(batch);
            }
            let ranked = ordered(&query, hits, &[], false);
            Ok(ranked
                .into_iter()
                .next()
                .map(|best| LyricsDto::from_lyrics(best.source, &best.lyrics)))
        })
    }
}

impl SonoraCore {
    async fn restore_one(
        &self,
        source: SourceKind,
        require_authenticated: bool,
        restore: impl std::future::Future<Output = Result<Option<ProviderSession>>>,
    ) {
        let res = restore.await;
        let statuses = {
            let mut guard = self.providers.write().await;
            let state = &mut *guard;
            let (slot, status_slot) = match source {
                SourceKind::Spotify => (&mut state.spotify, &mut state.spotify_status),
                SourceKind::YouTube => (&mut state.youtube, &mut state.youtube_status),
                SourceKind::Local => return,
            };
            match res {
                Ok(Some(session)) if !require_authenticated || session.authenticated => {
                    let name = Some(session.profile.display_name.clone());
                    *slot = Some(Arc::new(session));
                    *status_slot = ProviderStatus {
                        source,
                        auth_state: AuthState::SignedIn,
                        display_name: name,
                        error: None,
                    };
                }
                Ok(_) => {
                    *slot = None;
                    *status_slot = ProviderStatus {
                        source,
                        auth_state: AuthState::SignedOut,
                        display_name: None,
                        error: None,
                    };
                }
                Err(error) => {
                    *slot = None;
                    *status_slot = ProviderStatus {
                        source,
                        auth_state: AuthState::Error,
                        display_name: None,
                        error: Some(format!("{error:#}")),
                    };
                }
            }
            guard.statuses()
        };
        let _ = self.player_tx.send(PlayerCmd::RefreshProvider { source });
        self.listener.on_providers_changed(statuses);
    }

    async fn require_session(&self, source: SourceKind) -> Result<Arc<ProviderSession>, CoreError> {
        self.providers
            .read()
            .await
            .session(source)
            .ok_or_else(|| CoreError::message(format!("{source:?} is not signed in")))
    }
}

struct ActorInit {
    runtime_handle: tokio::runtime::Handle,
    database: Database,
    vault: Arc<Vault>,
    providers: Arc<RwLock<ProvidersState>>,
    spotify_provider: Arc<SpotifyProvider>,
    youtube_provider: Arc<YouTubeProvider>,
    listener: Arc<dyn StateListener>,
    snapshot: Arc<Mutex<PlaybackSnapshot>>,
    cmd_rx: mpsc::UnboundedReceiver<PlayerCmd>,
    event_tx: mpsc::UnboundedSender<EngineEvent>,
    event_rx: mpsc::UnboundedReceiver<EngineEvent>,
}

impl PlaybackActor {
    fn new(init: ActorInit) -> Self {
        let eq_bands = vec![0.0; 10];
        let eq_writer = EqualizerWriter::new(false, Curve::bands(&[0.0; 10]));
        let tuning = Tuning {
            normalisation: true,
            gapless: true,
            ask: Ask {
                quality: Quality::High,
                transcode: Transcode::default(),
            },
        };
        Self {
            runtime_handle: init.runtime_handle,
            database: init.database,
            vault: init.vault,
            providers: init.providers,
            spotify_provider: init.spotify_provider,
            youtube_provider: init.youtube_provider,
            listener: init.listener,
            snapshot: init.snapshot,
            cmd_rx: init.cmd_rx,
            event_tx: init.event_tx,
            event_rx: init.event_rx,
            order: Order::new(false),
            repeat: Repeat::Off,
            active_source: None,
            active_generation: 0,
            next_generation: 1,
            engines: HashMap::new(),
            eq_writer,
            meter: Meter::default(),
            analyzer: Analyzer::default(),
            tuning,
            volume: 1.0,
            ducked: false,
            eq_bands,
            status: PlaybackStatus::Stopped,
            position: Duration::ZERO,
            duration: Duration::ZERO,
            error: None,
            play_when_ready: false,
            preloaded_id: None,
            can_dj_next: false,
            last_recorded: None,
            current_cover: None,
            spotify_keys_denied: false,
        }
    }

    async fn run(mut self) {
        self.publish();
        loop {
            tokio::select! {
                cmd = self.cmd_rx.recv() => {
                    let Some(cmd) = cmd else { break };
                    self.handle_command(cmd).await;
                }
                event = self.event_rx.recv() => {
                    let Some(event) = event else { break };
                    self.handle_engine_event(event).await;
                }
            }
        }
    }

    async fn handle_command(&mut self, cmd: PlayerCmd) {
        match cmd {
            PlayerCmd::PlayTracks {
                tracks,
                start_index,
                origin,
            } => {
                let (tracks, start_index) = self.interleave_dj_lead_ins(tracks, start_index).await;
                if let Some(track) = self.order.start(tracks, start_index, origin) {
                    self.load_track(&track, Duration::ZERO, false).await;
                }
            }
            PlayerCmd::EnqueueNext { track } => {
                self.order.insert(
                    std::iter::once(track),
                    self.active_source,
                    logic::queue::QueuePlacement::Next,
                );
                self.update_dj_state().await;
                self.preload_next().await;
                self.publish();
            }
            PlayerCmd::EnqueueTail { track } => {
                self.order.insert(
                    std::iter::once(track),
                    self.active_source,
                    logic::queue::QueuePlacement::End,
                );
                self.update_dj_state().await;
                self.preload_next().await;
                self.publish();
            }
            PlayerCmd::JumpToIndex { index } => {
                let past_len = self.order.past().len();
                if index < past_len {
                    if let Some(track) = self.order.select(QueuePosition::Past(index)) {
                        self.load_track(&track, Duration::ZERO, false).await;
                    }
                } else if self.order.current().is_some() && index == past_len {
                    if let Some(source) = self.active_source
                        && let Some((_, _, engine)) = self.engines.get(&source)
                    {
                        engine.seek(Duration::ZERO);
                        engine.play();
                        self.play_when_ready = true;
                        self.position = Duration::ZERO;
                        self.publish();
                    }
                } else {
                    let current_offset = usize::from(self.order.current().is_some());
                    let upcoming_index = index.saturating_sub(past_len + current_offset);
                    if let Some(track) = self.order.select(QueuePosition::Upcoming(upcoming_index))
                    {
                        self.load_track(&track, Duration::ZERO, false).await;
                    }
                }
            }
            PlayerCmd::RemoveQueueIndex { index } => {
                let past_len = self.order.past().len();
                let current_offset = usize::from(self.order.current().is_some());
                if index >= past_len + current_offset {
                    let upcoming_index = index - (past_len + current_offset);
                    if self
                        .order
                        .remove(QueuePosition::Upcoming(upcoming_index))
                        .is_some()
                    {
                        self.update_dj_state().await;
                        self.publish();
                    }
                }
            }
            PlayerCmd::Play => {
                self.play_when_ready = true;
                if let Some(source) = self.active_source
                    && let Some((_, _, engine)) = self.engines.get(&source)
                {
                    engine.play();
                    if self.order.current().is_some() && self.status == PlaybackStatus::Paused {
                        self.status = PlaybackStatus::Playing;
                    }
                    self.publish();
                } else if let Some(track) = self.order.current().cloned() {
                    self.load_track(&track, self.position, false).await;
                }
            }
            PlayerCmd::Pause => {
                self.play_when_ready = false;
                if let Some(source) = self.active_source
                    && let Some((_, _, engine)) = self.engines.get(&source)
                {
                    engine.pause();
                    if self.status == PlaybackStatus::Playing
                        || self.status == PlaybackStatus::Loading
                    {
                        self.status = PlaybackStatus::Paused;
                    }
                    self.publish();
                }
            }
            PlayerCmd::TogglePlayPause => {
                if self.status == PlaybackStatus::Playing {
                    Box::pin(self.handle_command(PlayerCmd::Pause)).await;
                } else {
                    Box::pin(self.handle_command(PlayerCmd::Play)).await;
                }
            }
            PlayerCmd::Stop => {
                self.play_when_ready = false;
                if let Some(source) = self.active_source
                    && let Some((_, _, engine)) = self.engines.get(&source)
                {
                    engine.stop();
                }
                self.status = PlaybackStatus::Stopped;
                self.position = Duration::ZERO;
                self.publish();
            }
            PlayerCmd::Next => {
                if self.repeat == Repeat::One
                    && let Some(track) = self.order.current().cloned()
                {
                    self.load_track(&track, Duration::ZERO, false).await;
                    return;
                }
                self.advance_queue(false).await;
            }
            PlayerCmd::Previous => {
                if (self.position >= Duration::from_secs(3) || !self.order.has_previous())
                    && let Some(source) = self.active_source
                    && let Some((_, _, engine)) = self.engines.get(&source)
                {
                    engine.seek(Duration::ZERO);
                    self.position = Duration::ZERO;
                    self.publish();
                    return;
                }
                if let Some(track) = self.order.previous() {
                    self.load_track(&track, Duration::ZERO, false).await;
                }
            }
            PlayerCmd::SeekTo { position } => {
                self.position = position;
                if let Some(source) = self.active_source
                    && let Some((_, _, engine)) = self.engines.get(&source)
                {
                    engine.seek(position);
                }
                self.publish();
            }
            PlayerCmd::SetShuffle { enabled } => {
                self.order.set_shuffle(enabled);
                self.update_dj_state().await;
                self.preload_next().await;
                self.publish();
            }
            PlayerCmd::SetRepeat { mode } => {
                self.repeat = mode;
                self.preloaded_id = None;
                if let Some(source) = self.active_source
                    && let Some((_, _, engine)) = self.engines.get(&source)
                {
                    engine.unline();
                    engine.repeat(mode);
                }
                self.preload_next().await;
                self.publish();
            }
            PlayerCmd::CycleRepeat => {
                let next = match self.repeat {
                    Repeat::Off => Repeat::All,
                    Repeat::All => Repeat::One,
                    Repeat::One => Repeat::Off,
                };
                Box::pin(self.handle_command(PlayerCmd::SetRepeat { mode: next })).await;
            }
            PlayerCmd::SetVolume { volume } => {
                self.volume = volume.clamp(0.0, 1.0);
                self.apply_gain();
                self.publish();
            }
            PlayerCmd::SetDucking { ducked } => {
                self.ducked = ducked;
                self.apply_gain();
            }
            PlayerCmd::SetNormalization { enabled } => {
                self.tuning.normalisation = enabled;
                for (_, _, engine) in self.engines.values() {
                    engine.retune(self.tuning);
                }
                self.publish();
            }
            PlayerCmd::SetEqualizer { enabled, bands_db } => {
                let mut padded = vec![0.0f32; 10];
                for (slot, val) in padded.iter_mut().zip(bands_db) {
                    *slot = val.clamp(-24.0, 24.0);
                }
                let gains_f64: Vec<f64> = padded.iter().map(|value| f64::from(*value)).collect();
                self.eq_bands = padded;
                self.eq_writer.set_enabled(enabled);
                self.eq_writer
                    .set_curve(Curve::bands(&gains_f64), Edit::Replace);
                self.publish();
            }
            PlayerCmd::DjNextSection => {
                let opener = self.dj_next_index().await;
                if let Some(idx) = opener
                    && let Some(track) = self.order.select(QueuePosition::Upcoming(idx))
                {
                    self.load_track(&track, Duration::ZERO, false).await;
                } else {
                    self.advance_queue(false).await;
                }
            }
            PlayerCmd::RefreshProvider { source } => {
                if source == SourceKind::Spotify {
                    self.spotify_keys_denied = false;
                }
                if let Some((_, _, engine)) = self.engines.remove(&source) {
                    engine.stop();
                }
            }
        }
    }

    async fn handle_engine_event(&mut self, msg: EngineEvent) {
        let EngineEvent::Playback {
            source,
            generation,
            event,
        } = msg;
        if let PlaybackEvent::OutputChanged { .. } = &event
            && self
                .engines
                .get(&source)
                .is_some_and(|(current_gen, _, _)| *current_gen == generation)
        {
            self.engines.remove(&source);
        }
        if self.active_source != Some(source) || self.active_generation != generation {
            return;
        }
        match event {
            PlaybackEvent::Loading { at, .. } => {
                self.status = PlaybackStatus::Loading;
                self.position = at;
                self.error = None;
                self.publish();
            }
            PlaybackEvent::Playing { at, .. } => {
                self.status = PlaybackStatus::Playing;
                self.position = at;
                self.error = None;
                if let Some(track) = self.order.current().cloned() {
                    self.record_play_if_new(source, &track).await;
                }
                self.preload_next().await;
                self.publish();
            }
            PlaybackEvent::Paused { at, .. } => {
                self.status = PlaybackStatus::Paused;
                self.position = at;
                self.publish();
            }
            PlaybackEvent::Position { at, .. } => {
                self.position = at;
                let pos_ms = u64::try_from(self.position.as_millis()).unwrap_or(u64::MAX);
                let dur_ms = u64::try_from(self.duration.as_millis()).unwrap_or(u64::MAX);
                {
                    let mut snap = self.snapshot.lock().unwrap_or_else(PoisonError::into_inner);
                    snap.position_ms = pos_ms;
                    snap.duration_ms = dur_ms;
                }
                self.listener.on_position_changed(pos_ms, dur_ms);
            }
            PlaybackEvent::Seeked { at, .. } => {
                self.position = at;
                self.publish();
            }
            PlaybackEvent::Length { duration, .. } => {
                self.duration = duration;
                self.publish();
            }
            PlaybackEvent::Ended { .. } => {
                if self.repeat == Repeat::One
                    && let Some(track) = self.order.current().cloned()
                {
                    self.load_track(&track, Duration::ZERO, true).await;
                    return;
                }
                self.advance_queue(true).await;
            }
            PlaybackEvent::OutputChanged { heard } => {
                self.engines.remove(&source);
                if let Some(track) = self.order.current().cloned() {
                    let at = heard
                        .filter(|(id, _)| track.id.as_ref() == Some(id))
                        .map(|(_, at)| at)
                        .unwrap_or(self.position);
                    self.load_track(&track, at, false).await;
                }
            }
            PlaybackEvent::Unavailable { timed_out, .. } => {
                let message = match (timed_out, source) {
                    (true, _) => "playback timed out waiting for audio stream",
                    (false, SourceKind::Spotify) => {
                        "track is unavailable or blocked on this network"
                    }
                    (false, _) => "track is unavailable on this source",
                };
                self.fail_track(message);
            }
            PlaybackEvent::Throttled { .. } => {
                self.fail_track("provider temporarily rate-limited playback");
            }
            PlaybackEvent::Refused => {
                if source == SourceKind::Spotify && soloist::supported() {
                    let ready = self
                        .providers
                        .read()
                        .await
                        .spotify
                        .as_ref()
                        .is_some_and(|s| soloist::ready_for(&s.profile.id));
                    if !ready {
                        self.fail_track(
                            "Spotify rechazó las llaves nativas. Activa Spotify Soloist en Ajustes.",
                        );
                        return;
                    }
                }
                self.fail_track("Spotify denied native audio playback on this device");
            }
            PlaybackEvent::Gated => {
                self.fail_track("account sign-in is required to stream this track");
            }
            PlaybackEvent::Unsubscribed { .. } => {
                self.fail_track("an active subscription is required to stream this track");
            }
            PlaybackEvent::Blocked => {
                self.fail_track("provider refused playback from this network");
            }
            PlaybackEvent::SteppedBack { .. }
            | PlaybackEvent::Downloaded { .. }
            | PlaybackEvent::Titled { .. }
            | PlaybackEvent::Signal { .. }
            | PlaybackEvent::Commanded(_) => {}
        }
    }

    async fn advance_queue(&mut self, automatic: bool) {
        let prev_source = self.active_source.map(SourceKind::to_track_source);
        if self.repeat == Repeat::All
            && self.order.ahead() == 0
            && let Some(track) = self.order.rewind()
        {
            let next_source = source_of(&track, prev_source.as_ref());
            let segue = automatic && can_segue(prev_source.as_ref(), &next_source);
            self.load_track(&track, Duration::ZERO, segue).await;
            return;
        }
        if let Some(track) = self.order.advance() {
            let next_source = source_of(&track, prev_source.as_ref());
            let segue = automatic && can_segue(prev_source.as_ref(), &next_source);
            self.load_track(&track, Duration::ZERO, segue).await;
            return;
        }
        if self.repeat == Repeat::All
            && let Some(track) = self.order.rewind()
        {
            let next_source = source_of(&track, prev_source.as_ref());
            let segue = automatic && can_segue(prev_source.as_ref(), &next_source);
            self.load_track(&track, Duration::ZERO, segue).await;
            return;
        }
        self.order.finish();
        if let Some(source) = self.active_source
            && let Some((_, _, engine)) = self.engines.get(&source)
        {
            engine.stop();
        }
        self.status = PlaybackStatus::Stopped;
        self.position = Duration::ZERO;
        self.duration = Duration::ZERO;
        self.can_dj_next = false;
        self.current_cover = None;
        self.publish();
    }

    async fn load_track(&mut self, track: &Track, at: Duration, segue: bool) {
        let Some(track_id) = track.id.clone() else {
            self.fail_track("track has no playable identifier");
            return;
        };
        let active_domain = self.active_source.map(SourceKind::to_track_source);
        let target_domain = source_of(track, active_domain.as_ref());
        let Some(target_source) = SourceKind::from_track_source(&target_domain) else {
            self.fail_track("unsupported audio source for Android");
            return;
        };

        if let Some(prev) = self.active_source
            && prev != target_source
            && let Some((_, _, prev_engine)) = self.engines.get(&prev)
        {
            prev_engine.stop();
        }

        if target_source == SourceKind::Spotify
            && self.spotify_keys_denied
            && let Some(_id) = track_id.provider()
        {
            let is_speech = self
                .providers
                .read()
                .await
                .spotify
                .as_ref()
                .and_then(|s| s.features.get::<dyn Dj>())
                .is_some_and(|dj| dj.speaks(&track_id));
            if !is_speech {
                self.fail_track("Spotify denied native audio playback on this device");
                return;
            }
        }

        let Some((generation, _)) = self.ensure_engine(target_source).await else {
            self.status = PlaybackStatus::Error;
            let msg = format!("{target_source:?} playback unavailable — sign in first");
            self.error = Some(msg.clone());
            self.listener.on_toast(msg);
            self.publish();
            return;
        };

        self.active_source = Some(target_source);
        self.active_generation = generation;
        self.status = PlaybackStatus::Loading;
        self.position = at;
        self.duration = track.duration;
        self.error = None;
        self.play_when_ready = true;
        self.preloaded_id = None;
        self.current_cover = self
            .upgrade_cover_url(target_source, track.cover.as_deref())
            .await;

        let first_attempt = if let Some((_, _, engine)) = self.engines.get(&target_source) {
            engine.set_gain(effective_gain(self.volume, self.ducked));
            engine.repeat(self.repeat);
            engine.load(&track_id, at, segue)
        } else {
            Ok(())
        };

        if let Err(error) = first_attempt {
            log::warn!("playback: {target_source:?} engine closed, respawning: {error:#}");
            self.engines.remove(&target_source);
            let Some((new_gen, _)) = self.ensure_engine(target_source).await else {
                self.fail_track(&format!("cannot start track: {error:#}"));
                return;
            };
            self.active_generation = new_gen;
            if let Some((_, _, engine)) = self.engines.get(&target_source) {
                engine.set_gain(effective_gain(self.volume, self.ducked));
                engine.repeat(self.repeat);
                if let Err(retry_error) = engine.load(&track_id, at, segue) {
                    self.fail_track(&format!("cannot start track: {retry_error:#}"));
                    return;
                }
            }
        }

        self.update_dj_state().await;
        self.publish();
    }

    async fn ensure_engine(&mut self, source: SourceKind) -> Option<(u64, &Box<dyn Player>)> {
        let now_online = match source {
            SourceKind::Local => true,
            SourceKind::Spotify => self.providers.read().await.spotify.is_some(),
            SourceKind::YouTube => self.providers.read().await.youtube.is_some(),
        };
        if let Some((_, cached_online, _)) = self.engines.get(&source)
            && !*cached_online
            && now_online
            && let Some((_, _, old)) = self.engines.remove(&source)
        {
            log::info!("playback: upgrading {source:?} engine from offline to signed-in session");
            old.stop();
        }
        if !self.engines.contains_key(&source) {
            let (factory, is_online): (Arc<dyn PlaybackFactory>, bool) = match source {
                SourceKind::Local => (local::playback_factory(), true),
                SourceKind::Spotify => {
                    let guard = self.providers.read().await;
                    if let Some(session) = &guard.spotify {
                        (session.playback.clone(), true)
                    } else {
                        (self.spotify_provider.offline_playback()?, false)
                    }
                }
                SourceKind::YouTube => {
                    let guard = self.providers.read().await;
                    if let Some(session) = &guard.youtube {
                        (session.playback.clone(), true)
                    } else {
                        (self.youtube_provider.offline_playback()?, false)
                    }
                }
            };
            let config = PlaybackConfig {
                tuning: self.tuning,
                position_interval: POSITION_INTERVAL,
                gain: effective_gain(self.volume, self.ducked),
                equalizer: self.eq_writer.reader(),
                meter: self.meter.clone(),
                analyzer: self.analyzer.clone(),
                vault: Some(self.vault.clone()),
            };
            let (player, mut events) = factory.start(config);
            let generation = self.next_generation;
            self.next_generation = self.next_generation.wrapping_add(1);
            let tx = self.event_tx.clone();
            self.runtime_handle.spawn(async move {
                while let Some(event) = events.next().await {
                    if tx
                        .send(EngineEvent::Playback {
                            source,
                            generation,
                            event,
                        })
                        .is_err()
                    {
                        break;
                    }
                }
            });
            self.engines.insert(source, (generation, is_online, player));
        }
        self.engines
            .get(&source)
            .map(|(generation, _, player)| (*generation, player))
    }

    async fn preload_next(&mut self) {
        let Some(active) = self.active_source else {
            return;
        };
        let next = match self.repeat {
            Repeat::One => self.order.current(),
            Repeat::All => self
                .order
                .upcoming()
                .next()
                .or_else(|| self.order.past().next())
                .or_else(|| self.order.current()),
            Repeat::Off => self.order.upcoming().next(),
        };
        let Some(next) = next else {
            return;
        };
        let Some(next_id) = next.id.as_ref() else {
            return;
        };
        let active_domain = active.to_track_source();
        let next_domain = source_of(next, Some(&active_domain));
        if !can_segue(Some(&active_domain), &next_domain) {
            return;
        }
        if self.preloaded_id.as_ref() == Some(next_id) {
            return;
        }
        if let Some((_, _, engine)) = self.engines.get(&active)
            && engine.preload(next_id, true).is_ok()
        {
            self.preloaded_id = Some(next_id.clone());
        }
    }

    fn apply_gain(&self) {
        let gain = effective_gain(self.volume, self.ducked);
        for (_, _, engine) in self.engines.values() {
            engine.set_gain(gain);
        }
    }

    fn fail_track(&mut self, message: &str) {
        log::error!("playback: {message}");
        self.status = PlaybackStatus::Error;
        self.error = Some(message.to_owned());
        self.listener.on_toast(message.to_owned());
        self.publish();
    }

    async fn interleave_dj_lead_ins(
        &self,
        tracks: Vec<Track>,
        index: usize,
    ) -> (Vec<Track>, usize) {
        let Some(spotify) = self.providers.read().await.spotify.clone() else {
            return (tracks, index);
        };
        let Some(dj) = spotify.features.get::<dyn Dj>() else {
            return (tracks, index);
        };
        let has_speech = tracks
            .iter()
            .any(|track| track.id.as_ref().is_some_and(|id| dj.speaks(id)));
        if has_speech {
            return (tracks, index);
        }
        let mut voiced = Vec::with_capacity(tracks.len() * 2);
        let mut start = index;
        let mut added = 0usize;
        for (at, track) in tracks.into_iter().enumerate() {
            if at == index {
                start = voiced.len();
            }
            let source = track.meta.source.clone();
            if let Some(id) = &track.id {
                for mut lead in dj.lead_in(id) {
                    if lead.meta.source.is_none() {
                        lead.meta.edit(|meta| meta.source = source.clone());
                    }
                    added += 1;
                    voiced.push(lead);
                }
            }
            voiced.push(track);
        }
        if added > 0 {
            log::info!("dj: interleaved {added} spoken intro links into queue");
        }
        (voiced, start)
    }

    async fn upgrade_cover_url(&self, source: SourceKind, cover: Option<&str>) -> Option<String> {
        let raw = cover?;
        let guard = self.providers.read().await;
        let upgraded = match source {
            SourceKind::Spotify => guard
                .spotify
                .as_ref()
                .and_then(|s| s.api.cover_at(raw, CoverSize::Full)),
            SourceKind::YouTube => guard
                .youtube
                .as_ref()
                .and_then(|s| s.api.cover_at(raw, CoverSize::Full)),
            SourceKind::Local => None,
        };
        Some(upgraded.unwrap_or_else(|| raw.to_owned()))
    }

    async fn dj_next_index(&self) -> Option<usize> {
        let spotify = self.providers.read().await.spotify.clone()?;
        let dj = spotify.features.get::<dyn Dj>()?;
        self.order
            .upcoming()
            .position(|track| track.id.as_ref().is_some_and(|id| dj.opens_section(id)))
    }

    async fn update_dj_state(&mut self) {
        self.can_dj_next = if self.active_source == Some(SourceKind::Spotify) {
            self.dj_next_index().await.is_some()
        } else {
            false
        };
    }

    async fn record_play_if_new(&mut self, source: SourceKind, track: &Track) {
        let Some(track_id) = track.id.clone().filter(|id| !id.is_station()) else {
            return;
        };
        if source == SourceKind::Spotify
            && self
                .providers
                .read()
                .await
                .spotify
                .as_ref()
                .and_then(|s| s.features.get::<dyn Dj>())
                .is_some_and(|dj| dj.speaks(&track_id))
        {
            return;
        }
        if self.last_recorded.as_ref() == Some(&(source, track_id.clone())) {
            return;
        }
        self.last_recorded = Some((source, track_id));
        let db = self.database.clone();
        let track = track.clone();
        let domain_source = source.to_track_source();
        self.runtime_handle.spawn_blocking(move || {
            if let Err(error) = write_play_row(&db, &domain_source, &track) {
                log::warn!("android-core: cannot record recent play: {error:#}");
            }
        });
    }

    fn publish(&self) {
        let default_source = self.active_source.unwrap_or(SourceKind::Local);
        let past: Vec<TrackDto> = self
            .order
            .past()
            .map(|track| TrackDto::from_track(track, default_source))
            .collect();
        let mut current = self
            .order
            .current()
            .map(|track| TrackDto::from_track(track, default_source));
        if let (Some(cur), Some(cover)) = (current.as_mut(), self.current_cover.as_ref()) {
            cur.cover_url = Some(cover.clone());
        }
        let upcoming: Vec<TrackDto> = self
            .order
            .upcoming()
            .map(|track| TrackDto::from_track(track, default_source))
            .collect();
        let queue_index = current
            .as_ref()
            .and_then(|_| u32::try_from(past.len()).ok());

        let mut queue =
            Vec::with_capacity(past.len() + usize::from(current.is_some()) + upcoming.len());
        queue.extend(past);
        if let Some(ref cur) = current {
            queue.push(cur.clone());
        }
        queue.extend(upcoming);

        let snap = PlaybackSnapshot {
            status: self.status,
            current_track: current,
            position_ms: u64::try_from(self.position.as_millis()).unwrap_or(u64::MAX),
            duration_ms: u64::try_from(self.duration.as_millis()).unwrap_or(u64::MAX),
            buffered_ms: 0,
            queue,
            queue_index,
            shuffle: self.order.shuffle(),
            repeat: self.repeat.into(),
            volume: self.volume,
            normalized: self.tuning.normalisation,
            eq_enabled: self.eq_writer.enabled(),
            eq_bands_db: self.eq_bands.clone(),
            can_dj_next: self.can_dj_next,
            error: self.error.clone(),
        };
        *self.snapshot.lock().unwrap_or_else(PoisonError::into_inner) = snap.clone();
        self.listener.on_playback_changed(snap);
    }
}

fn register_content_opener(opener: Arc<dyn FileOpener>) {
    #[cfg(unix)]
    {
        use std::os::fd::FromRawFd;
        local::set_content_opener(Arc::new(move |uri| {
            let fd = opener
                .open_content_fd(uri.to_owned())
                .with_context(|| format!("cannot open content URI {uri}"))?;
            anyhow::ensure!(fd >= 0, "cannot use negative descriptor for {uri}");
            // SAFETY: Kotlin detached ownership of this read-only descriptor before returning it.
            Ok(unsafe { std::fs::File::from_raw_fd(fd) })
        }));
    }
    #[cfg(not(unix))]
    {
        let _ = opener;
    }
}

async fn build_local_hub(saf_store: &SafStore, local_api: &dyn MusicApi) -> HubSectionDto {
    let mut shelves = Vec::new();
    match saf_store.tracks() {
        Ok(tracks) if !tracks.is_empty() => {
            let items: Vec<HubItemDto> = tracks
                .iter()
                .take(HUB_SHELF_LIMIT)
                .map(|track| HubItemDto {
                    kind: HubItemKind::Track,
                    title: track.name.clone(),
                    subtitle: track.artists.to_string(),
                    cover_url: track.cover.as_deref().map(str::to_owned),
                    track: Some(TrackDto::from_track(track, SourceKind::Local)),
                    album: None,
                    artist: None,
                    playlist: None,
                })
                .collect();
            if !items.is_empty() {
                shelves.push(HubShelfDto {
                    title: "Imported songs".to_owned(),
                    source: SourceKind::Local,
                    items,
                });
            }
        }
        Ok(_) => {}
        Err(error) => log::warn!("android-core: cannot read SAF hub tracks: {error:#}"),
    }

    if let Ok(albums) = saf_store.albums()
        && !albums.is_empty()
    {
        let items: Vec<HubItemDto> = albums
            .iter()
            .take(HUB_SHELF_LIMIT)
            .map(|album| {
                let dto = AlbumDto::from_album(album, SourceKind::Local);
                HubItemDto {
                    kind: HubItemKind::Album,
                    title: dto.name.clone(),
                    subtitle: dto.artists.clone(),
                    cover_url: dto.cover_url.clone(),
                    track: None,
                    album: Some(dto),
                    artist: None,
                    playlist: None,
                }
            })
            .collect();
        if !items.is_empty() {
            shelves.push(HubShelfDto {
                title: "Local albums".to_owned(),
                source: SourceKind::Local,
                items,
            });
        }
    }

    if let Ok(playlists) = local_api.playlists().await
        && !playlists.is_empty()
    {
        let items: Vec<HubItemDto> = playlists
            .iter()
            .take(HUB_SHELF_LIMIT)
            .map(|playlist| {
                let dto = PlaylistDto::from_playlist(playlist, SourceKind::Local);
                HubItemDto {
                    kind: HubItemKind::Playlist,
                    title: dto.name.clone(),
                    subtitle: if dto.mixed {
                        "Mixed playlist".to_owned()
                    } else {
                        dto.owner.clone()
                    },
                    cover_url: dto.cover_url.clone(),
                    track: None,
                    album: None,
                    artist: None,
                    playlist: Some(dto),
                }
            })
            .collect();
        if !items.is_empty() {
            shelves.push(HubShelfDto {
                title: "Mixed & local playlists".to_owned(),
                source: SourceKind::Local,
                items,
            });
        }
    }

    HubSectionDto {
        source: SourceKind::Local,
        name: "Local & Mixed".to_owned(),
        error: None,
        shelves,
    }
}

/// Builds the Android hub section from a source's home feed only.
///
/// The hub DTO has no library fields: loading the full saved library here only burns memory
/// and API calls. Keep the home shelves bounded so a large account cannot exhaust the app heap.
fn hub_home_section(
    source: SourceKind,
    name: &str,
    track_source: TrackSource,
    home: Result<Vec<hub::HubShelf>>,
) -> HubSectionDto {
    match home {
        Ok(mut shelves) => {
            shelves.truncate(HUB_SHELF_LIMIT);
            for shelf in &mut shelves {
                shelf.tracks.truncate(hub::SHELF_LIMIT);
                shelf.playlists.truncate(hub::SHELF_LIMIT);
            }
            let section = HubSection {
                source: track_source,
                name: name.to_owned(),
                playlists: Vec::new(),
                tracks: Vec::new(),
                albums: Vec::new(),
                artists: Vec::new(),
                shelves,
                error: None,
                albums_error: None,
                artists_error: None,
            };
            HubSectionDto::from_section(&section, source)
        }
        Err(error) => HubSectionDto {
            source,
            name: name.to_owned(),
            error: Some(format!("{error:#}")),
            shelves: Vec::new(),
        },
    }
}

fn collect_found(out: &mut SearchResultDto, source: SourceKind, found: Found) {
    match found.tracks {
        Ok(tracks) => out.tracks.extend(
            tracks
                .iter()
                .map(|track| TrackDto::from_track(track, source)),
        ),
        Err(error) => out.errors.push(format!("{source:?} tracks: {error:#}")),
    }
    match found.albums {
        Ok(albums) => out.albums.extend(
            albums
                .iter()
                .map(|album| AlbumDto::from_album(album, source)),
        ),
        Err(error) => out.errors.push(format!("{source:?} albums: {error:#}")),
    }
    match found.artists {
        Ok(artists) => out.artists.extend(
            artists
                .iter()
                .map(|artist| ArtistDto::from_saved(artist, source)),
        ),
        Err(error) => out.errors.push(format!("{source:?} artists: {error:#}")),
    }
    match found.playlists {
        Ok(playlists) => out.playlists.extend(
            playlists
                .iter()
                .map(|playlist| PlaylistDto::from_playlist(playlist, source)),
        ),
        Err(error) => out.errors.push(format!("{source:?} playlists: {error:#}")),
    }
}

fn effective_gain(volume: f32, ducked: bool) -> f32 {
    let base = volume.clamp(0.0, 1.0);
    if ducked { base * DUCK_MULTIPLIER } else { base }
}

fn write_play_row(db: &Database, source: &TrackSource, track: &Track) -> Result<()> {
    let Some(track_id) = track.id.as_ref().map(TrackId::to_string) else {
        return Ok(());
    };
    let played_at = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| i64::try_from(d.as_millis()).unwrap_or(i64::MAX))
        .unwrap_or(0);
    let artist_refs = serde_json::to_string(&*track.artist_refs)?;
    let album_id = track.album_id.as_ref().map(|id| id.as_str().to_owned());
    let cover = track.cover.as_deref();
    let duration_ms = i64::try_from(track.duration.as_millis()).unwrap_or(i64::MAX);
    db.open()?
        .execute(
            "INSERT OR REPLACE INTO plays (
                scope, provider, track_id, played_at, name, playable, artists, artist_refs,
                album, album_id, cover, duration_ms, explicit
             ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13)",
            params![
                PLAYS_SCOPE,
                source.text(),
                track_id,
                played_at,
                track.name,
                i64::from(track.playable),
                track.artists.as_ref(),
                artist_refs,
                track.album.as_ref(),
                album_id,
                cover,
                duration_ms,
                i64::from(track.explicit),
            ],
        )
        .context("cannot store play history row")?;
    Ok(())
}

fn build_soloist_status(username: Option<&str>) -> SoloistStatusDto {
    let supported = soloist::supported();
    let build = if supported {
        soloist::installed()
    } else {
        None
    };
    let paired = soloist::paired_user().is_some();
    let enabled = soloist::enabled();
    let ready = username.is_some_and(soloist::ready_for);
    SoloistStatusDto {
        supported,
        installed: build.is_some(),
        version: build.as_ref().map(|b| b.version.clone()),
        days_left: build.as_ref().and_then(|b| b.days_left()),
        paired,
        enabled,
        ready,
        wanted: soloist::wanted(),
        dashboard_url: soloist::DASHBOARD.to_owned(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    struct TestListener {
        playback: Mutex<Option<PlaybackSnapshot>>,
    }

    impl TestListener {
        fn new() -> Arc<Self> {
            Arc::new(Self {
                playback: Mutex::new(None),
            })
        }
    }

    impl StateListener for TestListener {
        fn on_playback_changed(&self, snapshot: PlaybackSnapshot) {
            *self.playback.lock().unwrap_or_else(PoisonError::into_inner) = Some(snapshot);
        }

        fn on_position_changed(&self, _position_ms: u64, _duration_ms: u64) {}

        fn on_providers_changed(&self, _providers: Vec<ProviderStatus>) {}
        fn on_auth_url(&self, _source: SourceKind, _url: String) {}
        fn on_po_token_requested(&self, _binding: String) {}
        fn on_toast(&self, _message: String) {}
    }

    struct TestOpener;

    impl FileOpener for TestOpener {
        fn open_content_fd(&self, _uri: String) -> Option<i32> {
            None
        }
    }

    #[test]
    fn mixed_playlists_saf_and_settings_round_trip() {
        let root = tempfile::tempdir().unwrap();
        let data = root.path().join("data");
        let cache = root.path().join("cache");
        let listener = TestListener::new();
        let core = SonoraCore::new(
            data.to_string_lossy().into_owned(),
            cache.to_string_lossy().into_owned(),
            vec![7; 32],
            listener,
            Arc::new(TestOpener),
        )
        .unwrap();

        let imported = core
            .import_saf_tracks(
                "content://tree/albums".to_owned(),
                "Albums".to_owned(),
                vec![SafTrackInput {
                    uri: "content://tree/albums/1".to_owned(),
                    root_uri: "content://tree/albums".to_owned(),
                    title: "Local Song".to_owned(),
                    artist: "Local Artist".to_owned(),
                    album: "Local Album".to_owned(),
                    duration_ms: 205_000,
                    track_number: Some(1),
                    cover_path: None,
                }],
            )
            .unwrap();
        assert_eq!(imported, 1);

        let local_tracks = core.library_tracks(SourceKind::Local).unwrap();
        assert_eq!(local_tracks.len(), 1);

        let mixed = core
            .create_mixed_playlist("Cross Source".to_owned())
            .unwrap();
        assert!(mixed.mixed);

        let spotify_track = TrackDto {
            id: "sp123".to_owned(),
            source: SourceKind::Spotify,
            title: "Stream Song".to_owned(),
            artists: "Stream Artist".to_owned(),
            artist_ids: Vec::new(),
            album: "Stream Album".to_owned(),
            album_id: None,
            cover_url: None,
            duration_ms: 190_000,
            explicit: false,
            playable: true,
            track_number: 2,
        };
        core.add_tracks_to_mixed_playlist(
            mixed.id.clone(),
            vec![local_tracks[0].clone(), spotify_track.clone()],
        )
        .unwrap();

        let detail = core
            .playlist_detail(SourceKind::Local, mixed.id.clone())
            .unwrap();
        assert_eq!(detail.tracks.len(), 2);
        assert_eq!(detail.tracks[0].source, SourceKind::Local);
        assert_eq!(detail.tracks[1].source, SourceKind::Spotify);

        core.remove_track_from_mixed_playlist(
            mixed.id.clone(),
            SourceKind::Spotify,
            spotify_track.id,
        )
        .unwrap();
        let detail_after = core
            .playlist_detail(SourceKind::Local, mixed.id.clone())
            .unwrap();
        assert_eq!(detail_after.tracks.len(), 1);

        core.rename_mixed_playlist(mixed.id.clone(), "Renamed Mix".to_owned())
            .unwrap();
        let listed = core.list_mixed_playlists().unwrap();
        assert_eq!(listed.len(), 1);
        assert_eq!(listed[0].name, "Renamed Mix");

        core.delete_mixed_playlist(mixed.id).unwrap();
        assert!(core.list_mixed_playlists().unwrap().is_empty());

        let snap = core.playback_snapshot();
        assert_eq!(snap.status, PlaybackStatus::Stopped);
        assert_eq!(snap.eq_bands_db.len(), 10);
    }

    #[test]
    fn repeat_all_rewinds_playlist_from_last_track() {
        let make = |id: &str| Track {
            id: Some(TrackId::from(id)),
            name: id.to_owned(),
            playable: true,
            ..Track::default()
        };
        let mut order: Order<SourceKind> = Order::new(false);
        let first = order
            .start(
                vec![make("a"), make("b"), make("c")],
                0,
                Some(SourceKind::Local),
            )
            .unwrap();
        assert_eq!(first.name, "a");
        assert_eq!(order.advance().unwrap().name, "b");
        assert_eq!(order.advance().unwrap().name, "c");
        assert_eq!(order.ahead(), 0);

        let wrapped = order.rewind().unwrap();
        assert_eq!(wrapped.name, "a");
        assert_eq!(order.advance().unwrap().name, "b");
        assert_eq!(order.advance().unwrap().name, "c");
        assert_eq!(order.rewind().unwrap().name, "a");
    }
}
