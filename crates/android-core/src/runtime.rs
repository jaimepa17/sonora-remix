//! Core UniFFI runtime coordinating providers, SAF storage, mixed playlists, lyrics, and audio playback.

use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex, PoisonError};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use anyhow::{Context as _, Result};
use logic::hub;
use logic::lyrics::{gather, ordered};
use logic::queue::{Order, QueuePosition};
use logic::routing::{can_segue, source_of, stamp_found};
use logic::station::{self, Next as StationNext, Station};
use lyric_sources::{kugou::Kugou, lrclib::LrcLib, lrcred::LrcRed, netease::NetEase};
use lyrics::LOCAL;
use music::connect::Repeat;
use music::equalizer::{Curve, Edit, EqualizerWriter};
use music::features::{Dj, MixedPlaylists, Radio};
use music::vault::Vault;
use music::{
    Analyzer, ArtistRef, Ask, CoverSize, Features, Found, GenreItem, HomeFeed, LyricsProvider,
    LyricsQuery, Meter, MusicApi, MusicProvider, PlaybackConfig, PlaybackEvent, PlaybackFactory,
    Player, ProviderSession, Quality, ScanDepth, SignIn, SignInPrompt, Track, TrackId, TrackKey,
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
    SafTrackInput, SearchResultDto, SoloistStatusDto, SourceKind, TrackDto, VaultUsageDto,
};
use crate::saf_store::{SafStore, SafTrackEntry};

const VAULT_CACHE_BYTES: u64 = 2 * 1024 * 1024 * 1024;
const POSITION_INTERVAL: Duration = Duration::from_millis(1000);
const PLAYS_SCOPE: &str = "android";
const PLAYS_LIMIT: usize = 50;
const DUCK_MULTIPLIER: f32 = 0.25;
const HUB_SHELF_LIMIT: usize = 20;
const HUB_ITEM_LIMIT: usize = 24;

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
    PlayRadio {
        seed: Track,
        source: SourceKind,
    },
    LoadMoreRadio,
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
    RadioLoaded {
        radio_gen: u64,
        source: SourceKind,
        seed_id: String,
        initial: bool,
        result: std::result::Result<(Vec<Track>, Option<StationNext>), String>,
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
    offline_mode: Arc<AtomicBool>,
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
    radio_gen: u64,
    station: Option<(SourceKind, Station)>,
    radio_fetching: bool,
    last_recorded: Option<(SourceKind, TrackId)>,
    current_cover: Option<String>,
    spotify_keys_denied: bool,
}

/// Primary UniFFI entry point orchestrating Sonora's multi-source music library and audio engine.
#[derive(uniffi::Object)]
pub struct SonoraCore {
    runtime: Runtime,
    database: Database,
    cache: Cache,
    vault: Arc<Vault>,
    saf_store: SafStore,
    spotify: Arc<SpotifyProvider>,
    youtube: Arc<YouTubeProvider>,
    providers: Arc<RwLock<ProvidersState>>,
    listener: Arc<dyn StateListener>,
    player_tx: mpsc::UnboundedSender<PlayerCmd>,
    snapshot: Arc<Mutex<PlaybackSnapshot>>,
    offline_mode: Arc<AtomicBool>,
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

        let local_provider = local::LocalProvider::new(cache_path, database.clone(), cache.clone());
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
        let offline_mode = Arc::new(AtomicBool::new(false));
        let (player_tx, cmd_rx) = mpsc::unbounded_channel();
        let (event_tx, event_rx) = mpsc::unbounded_channel();

        let runtime_handle = runtime.handle().clone();
        let actor = PlaybackActor::new(ActorInit {
            runtime_handle,
            database: database.clone(),
            vault: vault.clone(),
            providers: providers.clone(),
            spotify_provider: spotify.clone(),
            youtube_provider: youtube.clone(),
            listener: listener.clone(),
            snapshot: snapshot.clone(),
            offline_mode: offline_mode.clone(),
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
            cache,
            vault,
            saf_store,
            spotify,
            youtube,
            providers,
            listener,
            player_tx,
            snapshot,
            offline_mode,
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
        let _ = self.cache.forget(&format!("android:v1:lib:{source:?}:"));
        let _ = self.cache.forget(&format!("android:v1:detail:{source:?}:"));
        let _ = self.cache.forget("android:v1:hub");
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

    /// Returns the last cached Hub sections immediately for instant startup (SWR).
    pub fn cached_hub(&self) -> Vec<HubSectionDto> {
        self.read_cached("android:v2:hub").unwrap_or_default()
    }

    /// Loads the unified home hub across Local (SAF + mixed playlists), Spotify, and YouTube Music.
    pub fn load_hub(&self) -> Result<Vec<HubSectionDto>, CoreError> {
        if self.is_offline_mode() {
            return Ok(self.cached_hub());
        }
        let started_at = now_epoch_secs();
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

            let cached_sp_tracks: Vec<TrackDto> = self
                .read_cached("android:v1:library:tracks:Spotify")
                .unwrap_or_default();
            let spotify_fut = async {
                let session = spotify_session?;
                let src = TrackSource::provider("spotify");
                let (home, extra_picks) = tokio::join!(
                    session.api.home(),
                    spotify_quick_picks(&session, &self.database, cached_sp_tracks),
                );
                Some(match home {
                    Ok(home) => hub_from_home_feed(
                        SourceKind::Spotify,
                        "Spotify",
                        &src,
                        home,
                        extra_picks,
                    ),
                    Err(error) => HubSectionDto {
                        source: SourceKind::Spotify,
                        name: "Spotify".to_owned(),
                        error: Some(format!("{error:#}")),
                        shelves: Vec::new(),
                    },
                })
            };
            let youtube_fut = async {
                let session = youtube_session?;
                let src = TrackSource::provider("youtube");
                let home = load_youtube_home_full(&*session.api).await;
                Some(match home {
                    Ok(home) => hub_from_home_feed(
                        SourceKind::YouTube,
                        "YouTube Music",
                        &src,
                        home,
                        Vec::new(),
                    ),
                    Err(error) => HubSectionDto {
                        source: SourceKind::YouTube,
                        name: "YouTube Music".to_owned(),
                        error: Some(format!("{error:#}")),
                        shelves: Vec::new(),
                    },
                })
            };

            let (sp_sec, yt_sec) = futures::join!(spotify_fut, youtube_fut);
            if let Some(sec) = sp_sec {
                sections.push(sec);
            }
            if let Some(sec) = yt_sec {
                sections.push(sec);
            }
            self.write_cached("android:v2:hub", &sections, started_at);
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

    /// Returns cached library tracks for `source` immediately (SWR).
    pub fn cached_library_tracks(&self, source: SourceKind) -> Vec<TrackDto> {
        self.read_cached(&format!("android:v1:lib:{source:?}:tracks"))
            .unwrap_or_default()
    }

    /// Returns cached library albums for `source` immediately (SWR).
    pub fn cached_library_albums(&self, source: SourceKind) -> Vec<AlbumDto> {
        self.read_cached(&format!("android:v1:lib:{source:?}:albums"))
            .unwrap_or_default()
    }

    /// Returns cached library artists for `source` immediately (SWR).
    pub fn cached_library_artists(&self, source: SourceKind) -> Vec<ArtistDto> {
        self.read_cached(&format!("android:v1:lib:{source:?}:artists"))
            .unwrap_or_default()
    }

    /// Returns cached library playlists for `source` immediately (SWR).
    pub fn cached_library_playlists(&self, source: SourceKind) -> Vec<PlaylistDto> {
        self.read_cached(&format!("android:v1:lib:{source:?}:playlists"))
            .unwrap_or_default()
    }

    /// Returns cached album details immediately (SWR).
    pub fn cached_album_detail(&self, source: SourceKind, id: String) -> Option<AlbumDetailDto> {
        self.read_cached(&format!("android:v1:detail:{source:?}:album:{id}"))
    }

    /// Returns cached artist details immediately (SWR).
    pub fn cached_artist_detail(&self, source: SourceKind, id: String) -> Option<ArtistDetailDto> {
        self.read_cached(&format!("android:v1:detail:{source:?}:artist:{id}"))
    }

    /// Returns cached playlist details immediately (SWR).
    pub fn cached_playlist_detail(
        &self,
        source: SourceKind,
        id: String,
    ) -> Option<PlaylistDetailDto> {
        self.read_cached(&format!("android:v1:detail:{source:?}:playlist:{id}"))
    }

    /// Lists tracks belonging to `source`'s library.
    pub fn library_tracks(&self, source: SourceKind) -> Result<Vec<TrackDto>, CoreError> {
        let started_at = now_epoch_secs();
        let dto = if source == SourceKind::Local {
            let tracks = self.saf_store.tracks()?;
            tracks
                .iter()
                .map(|track| TrackDto::from_track(track, SourceKind::Local))
                .collect::<Vec<_>>()
        } else {
            self.runtime.block_on(async {
                let session = self.require_session(source).await?;
                let tracks = match session.shape {
                    music::Shape::Saved => session.api.saved_tracks().await?,
                    music::Shape::Catalog(_) => session.api.all_tracks().await?,
                };
                Ok::<_, CoreError>(
                    tracks
                        .iter()
                        .map(|track| TrackDto::from_track(track, source))
                        .collect::<Vec<_>>(),
                )
            })?
        };
        self.write_cached(
            &format!("android:v1:lib:{source:?}:tracks"),
            &dto,
            started_at,
        );
        Ok(dto)
    }

    /// Lists albums belonging to `source`'s library.
    pub fn library_albums(&self, source: SourceKind) -> Result<Vec<AlbumDto>, CoreError> {
        let started_at = now_epoch_secs();
        let dto = if source == SourceKind::Local {
            let albums = self.saf_store.albums()?;
            albums
                .iter()
                .map(|album| AlbumDto::from_album(album, SourceKind::Local))
                .collect::<Vec<_>>()
        } else {
            self.runtime.block_on(async {
                let session = self.require_session(source).await?;
                let albums = match session.shape {
                    music::Shape::Saved => session.api.saved_albums().await?,
                    music::Shape::Catalog(_) => session.api.all_albums().await?,
                };
                Ok::<_, CoreError>(
                    albums
                        .iter()
                        .map(|album| AlbumDto::from_album(album, source))
                        .collect::<Vec<_>>(),
                )
            })?
        };
        self.write_cached(
            &format!("android:v1:lib:{source:?}:albums"),
            &dto,
            started_at,
        );
        Ok(dto)
    }

    /// Lists artists belonging to `source`'s library.
    pub fn library_artists(&self, source: SourceKind) -> Result<Vec<ArtistDto>, CoreError> {
        let started_at = now_epoch_secs();
        let dto = if source == SourceKind::Local {
            let artists = self.saf_store.artists()?;
            artists
                .iter()
                .map(|artist| ArtistDto::from_saved(artist, SourceKind::Local))
                .collect::<Vec<_>>()
        } else {
            self.runtime.block_on(async {
                let session = self.require_session(source).await?;
                let artists = match session.shape {
                    music::Shape::Saved => session.api.saved_artists().await?,
                    music::Shape::Catalog(_) => session.api.all_artists().await?,
                };
                Ok::<_, CoreError>(
                    artists
                        .iter()
                        .map(|artist| ArtistDto::from_saved(artist, source))
                        .collect::<Vec<_>>(),
                )
            })?
        };
        self.write_cached(
            &format!("android:v1:lib:{source:?}:artists"),
            &dto,
            started_at,
        );
        Ok(dto)
    }

    /// Lists playlists belonging to `source` (`Local` includes all mixed playlists).
    pub fn library_playlists(&self, source: SourceKind) -> Result<Vec<PlaylistDto>, CoreError> {
        let started_at = now_epoch_secs();
        let dto = self.runtime.block_on(async {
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
            Ok::<_, CoreError>(
                playlists
                    .iter()
                    .map(|playlist| PlaylistDto::from_playlist(playlist, source))
                    .collect::<Vec<_>>(),
            )
        })?;
        self.write_cached(
            &format!("android:v1:lib:{source:?}:playlists"),
            &dto,
            started_at,
        );
        Ok(dto)
    }

    /// Fetches album details and tracks from `source`.
    pub fn album_detail(
        &self,
        source: SourceKind,
        id: String,
    ) -> Result<AlbumDetailDto, CoreError> {
        let started_at = now_epoch_secs();
        let dto = if source == SourceKind::Local {
            let detail = self
                .saf_store
                .album_detail(&id)?
                .ok_or_else(|| CoreError::message(format!("album {id} not found")))?;
            AlbumDetailDto::from_detail(&detail, SourceKind::Local)
        } else {
            self.runtime.block_on(async {
                let session = self.require_session(source).await?;
                let detail = session.api.album(&id).await?;
                Ok::<_, CoreError>(AlbumDetailDto::from_detail(&detail, source))
            })?
        };
        self.write_cached(
            &format!("android:v1:detail:{source:?}:album:{id}"),
            &dto,
            started_at,
        );
        Ok(dto)
    }

    /// Fetches artist details, top tracks, and albums from `source`.
    pub fn artist_detail(
        &self,
        source: SourceKind,
        id: String,
    ) -> Result<ArtistDetailDto, CoreError> {
        let started_at = now_epoch_secs();
        let dto = if source == SourceKind::Local {
            let artist = self
                .saf_store
                .artist_detail(&id)?
                .ok_or_else(|| CoreError::message(format!("artist {id} not found")))?;
            ArtistDetailDto::from_artist(&id, &artist, SourceKind::Local)
        } else {
            self.runtime.block_on(async {
                let session = self.require_session(source).await?;
                let artist = session.api.artist(&id).await?;
                Ok::<_, CoreError>(ArtistDetailDto::from_artist(&id, &artist, source))
            })?
        };
        self.write_cached(
            &format!("android:v1:detail:{source:?}:artist:{id}"),
            &dto,
            started_at,
        );
        Ok(dto)
    }

    /// Fetches playlist metadata and tracks from `source` (including Local mixed playlists).
    pub fn playlist_detail(
        &self,
        source: SourceKind,
        id: String,
    ) -> Result<PlaylistDetailDto, CoreError> {
        let started_at = now_epoch_secs();
        let dto = self.runtime.block_on(async {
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
            Ok::<_, CoreError>(PlaylistDetailDto::from_detail(&detail, source))
        })?;
        self.write_cached(
            &format!("android:v1:detail:{source:?}:playlist:{id}"),
            &dto,
            started_at,
        );
        Ok(dto)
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

    /// Creates a new playlist on `source` (Spotify or YouTube Music).
    pub fn create_provider_playlist(
        &self,
        source: SourceKind,
        name: String,
    ) -> Result<PlaylistDto, CoreError> {
        if source == SourceKind::Local {
            return Err(CoreError::message(
                "usa create_mixed_playlist para playlists locales o mixtas",
            ));
        }
        let trimmed = name.trim().to_owned();
        if trimmed.is_empty() {
            return Err(CoreError::message("el nombre de la playlist no puede estar vacío"));
        }
        let created = self.runtime.block_on(async {
            let session = self.require_session(source).await?;
            let id = session.api.create_playlist(&trimmed).await?;
            let dto = match session.api.playlist(&id).await {
                Ok(detail) => PlaylistDto::from_playlist(&detail.playlist, source),
                Err(_) => {
                    let item_id = music::ItemId::provider(&id);
                    PlaylistDto {
                        id: item_id.to_string(),
                        source,
                        name: trimmed.clone(),
                        owner: session.profile.display_name.clone(),
                        cover_url: None,
                        track_count: 0,
                        mixed: false,
                        editable: true,
                        owned: true,
                        share_url: match source {
                            SourceKind::Spotify => {
                                Some(format!("https://open.spotify.com/playlist/{id}"))
                            }
                            SourceKind::YouTube => {
                                Some(format!("https://music.youtube.com/playlist?list={id}"))
                            }
                            SourceKind::Local => None,
                        },
                    }
                }
            };
            Ok::<_, CoreError>(dto)
        })?;
        self.invalidate_playlist_cache(source, None);
        Ok(created)
    }

    /// Renames an editable playlist on `source` (Spotify or YouTube Music).
    pub fn rename_provider_playlist(
        &self,
        source: SourceKind,
        playlist_id: String,
        name: String,
    ) -> Result<(), CoreError> {
        if source == SourceKind::Local {
            return self.rename_mixed_playlist(playlist_id, name);
        }
        let trimmed = name.trim().to_owned();
        if trimmed.is_empty() {
            return Err(CoreError::message("el nombre de la playlist no puede estar vacío"));
        }
        let raw_id = raw_item_id(&playlist_id);
        self.runtime.block_on(async {
            let session = self.require_session(source).await?;
            session.api.rename_playlist(&raw_id, &trimmed).await?;
            Ok::<_, CoreError>(())
        })?;
        self.invalidate_playlist_cache(source, Some(&playlist_id));
        Ok(())
    }

    /// Deletes an editable playlist on `source` (Spotify or YouTube Music).
    pub fn delete_provider_playlist(
        &self,
        source: SourceKind,
        playlist_id: String,
    ) -> Result<(), CoreError> {
        if source == SourceKind::Local {
            return self.delete_mixed_playlist(playlist_id);
        }
        let raw_id = raw_item_id(&playlist_id);
        self.runtime.block_on(async {
            let session = self.require_session(source).await?;
            session.api.delete_playlist(&raw_id).await?;
            Ok::<_, CoreError>(())
        })?;
        self.invalidate_playlist_cache(source, Some(&playlist_id));
        Ok(())
    }

    /// Adds `track` to an editable playlist on `source` (must match `track.source`).
    pub fn add_track_to_provider_playlist(
        &self,
        source: SourceKind,
        playlist_id: String,
        track: TrackDto,
    ) -> Result<(), CoreError> {
        if source == SourceKind::Local {
            return self.add_tracks_to_mixed_playlist(playlist_id, vec![track]);
        }
        if track.source != source {
            return Err(CoreError::message(
                "Solo puedes añadir canciones de la misma fuente a esta playlist; usa una playlist mixta para combinar fuentes",
            ));
        }
        let raw_pl = raw_item_id(&playlist_id);
        let raw_tr = raw_track_id(&track.id);
        self.runtime.block_on(async {
            let session = self.require_session(source).await?;
            session.api.add_track_to_playlist(&raw_pl, &raw_tr).await?;
            Ok::<_, CoreError>(())
        })?;
        self.invalidate_playlist_cache(source, Some(&playlist_id));
        Ok(())
    }

    /// Removes `track_id` from an editable playlist on `source`.
    pub fn remove_track_from_provider_playlist(
        &self,
        source: SourceKind,
        playlist_id: String,
        track_id: String,
    ) -> Result<(), CoreError> {
        if source == SourceKind::Local {
            return self.remove_track_from_mixed_playlist(playlist_id, source, track_id);
        }
        let raw_pl = raw_item_id(&playlist_id);
        let raw_tr = raw_track_id(&track_id);
        self.runtime.block_on(async {
            let session = self.require_session(source).await?;
            session
                .api
                .remove_track_from_playlist(&raw_pl, &raw_tr)
                .await?;
            Ok::<_, CoreError>(())
        })?;
        self.invalidate_playlist_cache(source, Some(&playlist_id));
        Ok(())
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

    /// Plays `seed` immediately and fills the queue behind it with similar tracks from its provider's radio.
    pub fn play_radio(&self, seed: TrackDto) {
        let source = seed.source;
        let _ = self.player_tx.send(PlayerCmd::PlayRadio {
            seed: seed.to_track(),
            source,
        });
    }

    /// Requests the next batch of similar tracks for the active radio station (or seeds one from the current track).
    pub fn load_more_radio(&self) {
        let _ = self.player_tx.send(PlayerCmd::LoadMoreRadio);
    }

    /// Saves or removes `track_id` in the listener's Spotify or YouTube Music library.
    pub fn set_track_saved(
        &self,
        source: SourceKind,
        track_id: String,
        saved: bool,
    ) -> Result<(), CoreError> {
        if source == SourceKind::Local {
            return Err(CoreError::message(
                "las pistas locales ya están en el dispositivo",
            ));
        }
        self.runtime.block_on(async {
            let session = self.require_session(source).await?;
            session
                .api
                .set_track_saved(&raw_track_id(&track_id), saved)
                .await
                .map_err(CoreError::from)
        })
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

    /// Returns whether `source` supports persistent offline vault downloads.
    /// Enables or disables offline-only playback and Hub/lyrics behavior.
    pub fn set_offline_mode(&self, enabled: bool) {
        self.offline_mode.store(enabled, Ordering::Relaxed);
    }

    /// Retires the active AAudio output stream after an Android audio route change (e.g. Bluetooth).
    pub fn notify_audio_route_changed(&self) {
        sound::output::reopen_active();
    }

    /// Returns whether offline-only mode is active.
    pub fn is_offline_mode(&self) -> bool {
        self.offline_mode.load(Ordering::Relaxed)
    }

    pub fn source_supports_downloads(&self, source: SourceKind) -> bool {
        match source {
            SourceKind::Local => false,
            SourceKind::YouTube => true,
            SourceKind::Spotify => self.runtime.block_on(async {
                let guard = self.providers.read().await;
                let has_yt = guard.youtube.is_some();
                let native_spotify = guard
                    .spotify
                    .as_ref()
                    .is_none_or(|s| !soloist::ready_for(&s.profile.id));
                has_yt || native_spotify
            }),
        }
    }

    /// Downloads `track` into the encrypted offline vault and records its metadata.
    ///
    /// For Spotify tracks when Soloist is active (or native keys are unavailable), resolves an
    /// exact studio match on YouTube Music and stores the encrypted audio in the YouTube vault
    /// shelf mapped back to the original Spotify track.
    pub fn download_track(&self, track: TrackDto) -> Result<(), CoreError> {
        if track.source == SourceKind::Local {
            return Err(CoreError::message(
                "las pistas locales ya están en el dispositivo",
            ));
        }

        let (vault_source, vault_track_id, vault_id_obj) = match track.source {
            SourceKind::YouTube => {
                let id = TrackId::from(track.id.as_str());
                let raw_id = id.provider().unwrap_or(track.id.as_str()).to_owned();
                (SourceKind::YouTube, raw_id, id)
            }
            SourceKind::Spotify => {
                let (has_yt, use_native_spotify) = self.runtime.block_on(async {
                    let guard = self.providers.read().await;
                    let has_yt = guard.youtube.is_some();
                    let native = guard
                        .spotify
                        .as_ref()
                        .is_some_and(|s| !soloist::ready_for(&s.profile.id));
                    (has_yt, native)
                });
                if use_native_spotify {
                    let id = TrackId::from(track.id.as_str());
                    let raw_id = id.provider().unwrap_or(track.id.as_str()).to_owned();
                    (SourceKind::Spotify, raw_id, id)
                } else if has_yt {
                    let query = crate::yt_match::build_youtube_search_query(&track);
                    let matched = self.runtime.block_on(async {
                        let yt = self.require_session(SourceKind::YouTube).await?;
                        let candidates = yt.api.search(&query).await?;
                        let picked = crate::yt_match::find_exact_youtube_match(&track, &candidates)
                            .cloned();
                        Ok::<_, CoreError>(picked)
                    })?;
                    let Some(yt_track) = matched else {
                        return Err(CoreError::message(
                            "[UNAVAILABLE] Descarga no habilitada para esta música (sin coincidencia exacta en YouTube Music)",
                        ));
                    };
                    let Some(yt_id) = yt_track.id else {
                        return Err(CoreError::message(
                            "[UNAVAILABLE] Descarga no habilitada para esta música",
                        ));
                    };
                    let raw_yt = yt_id.provider().unwrap_or_default().to_owned();
                    (SourceKind::YouTube, raw_yt, yt_id)
                } else {
                    return Err(CoreError::message(
                        "Conecta YouTube Music en Ajustes para descargar canciones de Spotify",
                    ));
                }
            }
            SourceKind::Local => unreachable!(),
        };

        let slug = vault_slug(vault_source)
            .ok_or_else(|| CoreError::message("fuente sin soporte de vault"))?;
        let shelf = self.vault.shelf(slug);
        shelf.want(&vault_track_id, None);
        let res = self.runtime.block_on(async {
            let session = self.require_session(vault_source).await?;
            let equalizer = EqualizerWriter::new(false, Curve::bands(&[0.0; 10])).reader();
            let config = PlaybackConfig {
                tuning: Tuning::default(),
                gain: 1.0,
                position_interval: POSITION_INTERVAL,
                equalizer,
                meter: Meter::default(),
                analyzer: Analyzer::default(),
                vault: Some(self.vault.clone()),
            };
            let (player, _) = session.playback.start(config);
            let outcome = player
                .download(&vault_id_obj, Default::default())
                .await
                .map_err(|e| CoreError::message(format!("no se pudo descargar: {e:#}")));
            player.stop();
            outcome
        });
        if res.is_err() {
            shelf.unwant(&vault_track_id);
            return res;
        }
        let conn = self.database.open()?;
        ensure_downloads_table(&conn)?;
        let json = serde_json::to_string(&track).context("cannot serialize downloaded track")?;
        conn.execute(
            "INSERT INTO android_downloads (source, track_id, track_json, saved_at, vault_source, vault_track_id)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6)
             ON CONFLICT(source, track_id) DO UPDATE SET
                track_json = excluded.track_json,
                saved_at = excluded.saved_at,
                vault_source = excluded.vault_source,
                vault_track_id = excluded.vault_track_id",
            params![
                format!("{:?}", track.source),
                track.id,
                json,
                now_epoch_secs(),
                format!("{vault_source:?}"),
                vault_track_id
            ],
        )
        .context("cannot save downloaded track metadata")?;
        let lyrics_key = format!("android:v1:lyrics:{:?}:{}", track.source, track.id);
        if self.read_cached::<LyricsDto>(&lyrics_key).is_none()
            && let Ok(Some(dto)) = self.load_lyrics(track)
        {
            self.write_cached(&lyrics_key, &dto, now_epoch_secs());
        }
        Ok(())
    }

    /// Removes `track_id` from the offline vault (if unshared) and metadata store.
    pub fn remove_download(&self, source: SourceKind, track_id: String) -> Result<(), CoreError> {
        if source == SourceKind::Local {
            return Ok(());
        }
        let conn = self.database.open()?;
        ensure_downloads_table(&conn)?;
        let vault_ref = resolve_download_vault_ref(&conn, source, &track_id);
        conn.execute(
            "DELETE FROM android_downloads WHERE source = ?1 AND track_id = ?2",
            params![format!("{source:?}"), track_id],
        )
        .context("cannot delete downloaded track metadata")?;

        if let Some((v_src, v_id)) = vault_ref
            && let Some(slug) = vault_slug(v_src)
        {
            let remaining: i64 = conn
                .query_row(
                    "SELECT COUNT(*) FROM android_downloads
                     WHERE COALESCE(vault_source, source) = ?1
                       AND COALESCE(vault_track_id, track_id) = ?2",
                    params![format!("{v_src:?}"), v_id],
                    |row| row.get(0),
                )
                .unwrap_or(0);
            if remaining == 0 {
                self.vault.shelf(slug).discard(&v_id);
            }
        }
        Ok(())
    }

    /// Lists all tracks saved in the offline downloads store, verified against the Vault.
    pub fn downloaded_tracks(&self) -> Result<Vec<TrackDto>, CoreError> {
        self.runtime.block_on(async {
            self.vault.shelf("youtube").settle().await;
            self.vault.shelf("spotify").settle().await;
        });
        let conn = self.database.open()?;
        ensure_downloads_table(&conn)?;
        let mut stmt = conn
            .prepare(
                "SELECT source, track_id, track_json, vault_source, vault_track_id
                 FROM android_downloads ORDER BY saved_at DESC",
            )
            .context("cannot query downloaded tracks")?;
        let rows = stmt
            .query_map([], |row| {
                Ok((
                    row.get::<_, String>(0)?,
                    row.get::<_, String>(1)?,
                    row.get::<_, String>(2)?,
                    row.get::<_, Option<String>>(3)?,
                    row.get::<_, Option<String>>(4)?,
                ))
            })
            .context("cannot read downloaded tracks")?;
        let mut tracks = Vec::new();
        let mut stale = Vec::new();
        for row in rows {
            if let Ok((src_str, track_id, json, v_src_str, v_id_opt)) = row {
                if let Ok(track) = serde_json::from_str::<TrackDto>(&json) {
                    let v_src = v_src_str
                        .as_deref()
                        .and_then(parse_source_kind_str)
                        .unwrap_or(track.source);
                    let v_id = v_id_opt.unwrap_or_else(|| raw_track_id(&track.id));
                    if let Some(slug) = vault_slug(v_src)
                        && self.vault.shelf(slug).holds(&v_id)
                    {
                        tracks.push(track);
                        continue;
                    }
                }
                stale.push((src_str, track_id));
            }
        }
        for (src_str, track_id) in stale {
            let _ = conn.execute(
                "DELETE FROM android_downloads WHERE source = ?1 AND track_id = ?2",
                params![src_str, track_id],
            );
        }
        Ok(tracks)
    }

    /// Returns whether `track_id` is present in both the Vault and offline downloads store.
    pub fn is_track_downloaded(&self, source: SourceKind, track_id: String) -> bool {
        let Ok(conn) = self.database.open() else {
            return false;
        };
        if ensure_downloads_table(&conn).is_err() {
            return false;
        }
        let Some((v_src, v_id)) = resolve_download_vault_ref(&conn, source, &track_id) else {
            return false;
        };
        let Some(slug) = vault_slug(v_src) else {
            return false;
        };
        let shelf = self.vault.shelf(slug);
        self.runtime.block_on(shelf.settle());
        shelf.holds(&v_id)
    }

    /// Returns disk usage in bytes for the audio cache and offline downloads.
    pub fn vault_usage(&self) -> VaultUsageDto {
        let (cache_bytes, downloads_bytes) = self.vault.usage();
        VaultUsageDto {
            cache_bytes,
            downloads_bytes,
        }
    }

    /// Clears the streaming audio cache (keeps pinned offline downloads).
    pub fn clear_audio_cache(&self) {
        self.vault.forget();
    }

    /// Clears all offline downloads from the vault and metadata store.
    pub fn clear_downloads(&self) -> Result<(), CoreError> {
        self.vault.forget_downloads();
        let conn = self.database.open()?;
        ensure_downloads_table(&conn)?;
        conn.execute("DELETE FROM android_downloads", [])
            .context("cannot clear downloaded tracks metadata")?;
        Ok(())
    }

    /// Exports a downloaded track's decrypted audio from the Vault to `dest_path`.
    /// Returns `Ok(false)` if the track is not currently downloaded in the Vault.
    pub fn export_downloaded_audio(
        &self,
        source: SourceKind,
        track_id: String,
        dest_path: String,
    ) -> Result<bool, CoreError> {
        use std::io::Read as _;

        if source == SourceKind::Local {
            return Ok(false);
        }
        let conn = self.database.open()?;
        ensure_downloads_table(&conn)?;
        let Some((v_src, v_id)) = resolve_download_vault_ref(&conn, source, &track_id) else {
            return Ok(false);
        };
        let Some(slug) = vault_slug(v_src) else {
            return Ok(false);
        };
        let shelf = self.vault.shelf(slug);
        self.runtime.block_on(shelf.settle());
        let Some((_facts, mut reader)) = shelf.open_pinned(&v_id) else {
            return Ok(false);
        };
        let dest = std::path::PathBuf::from(&dest_path);
        if let Some(parent) = dest.parent() {
            std::fs::create_dir_all(parent).context("cannot create export directory")?;
        }
        let mut out = std::fs::File::create(&dest).context("cannot create exported audio file")?;
        let mut buf = [0u8; 32 * 1024];
        loop {
            let n = reader.read(&mut buf).context("cannot read vault audio")?;
            if n == 0 {
                break;
            }
            std::io::Write::write_all(&mut out, &buf[..n])
                .context("cannot write exported audio file")?;
        }
        Ok(true)
    }

    /// Returns cached lyrics JSON for `(source, track_id)` if available.
    pub fn cached_lyrics_json(&self, source: SourceKind, track_id: String) -> Option<String> {
        let key = format!("android:v1:lyrics:{source:?}:{track_id}");
        self.cache
            .read(&key, |raw| raw.to_owned())
            .ok()
            .flatten()
            .filter(|s| !s.is_empty())
    }

    /// Imports a shared playlist as a new mixed playlist and caches any bundled lyrics.
    pub fn import_shared_playlist(
        &self,
        name: String,
        tracks: Vec<TrackDto>,
        lyrics_entries: Vec<crate::models::ImportedLyricDto>,
    ) -> Result<PlaylistDto, CoreError> {
        let created = self.create_mixed_playlist(name)?;
        if !tracks.is_empty() {
            self.add_tracks_to_mixed_playlist(created.id.clone(), tracks)?;
        }
        let now = now_epoch_secs();
        for entry in lyrics_entries {
            if !entry.lyrics_json.is_empty() {
                let key = format!("android:v1:lyrics:{:?}:{}", entry.source, entry.track_id);
                let _ = self.cache.write_newer(&key, &entry.lyrics_json, now);
            }
        }
        self.runtime.block_on(async {
            let api = self.providers.read().await.local_api.clone();
            let detail = api.playlist(&created.id).await?;
            Ok::<_, CoreError>(PlaylistDto::from_playlist(&detail.playlist, SourceKind::Local))
        })
    }

    /// Resolves an exact YouTube Music equivalent for a Spotify track during playlist import.
    pub fn resolve_youtube_match(&self, track: TrackDto) -> Result<Option<TrackDto>, CoreError> {
        if track.source != SourceKind::Spotify {
            return Ok(Some(track));
        }
        let query = crate::yt_match::build_youtube_search_query(&track);
        self.runtime.block_on(async {
            let yt = self.require_session(SourceKind::YouTube).await?;
            let candidates = yt.api.search(&query).await?;
            let picked = crate::yt_match::find_exact_youtube_match(&track, &candidates)
                .map(|t| TrackDto::from_track(t, SourceKind::YouTube));
            Ok(picked)
        })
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

    /// Resolves and ranks lyrics for `track` across local tags and online providers, with offline cache.
    pub fn load_lyrics(&self, track: TrackDto) -> Result<Option<LyricsDto>, CoreError> {
        let cache_key = format!("android:v1:lyrics:{:?}:{}", track.source, track.id);
        if self.is_offline_mode() {
            return Ok(self.read_cached::<LyricsDto>(&cache_key));
        }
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
            let resolved = ranked
                .into_iter()
                .next()
                .map(|best| LyricsDto::from_lyrics(best.source, &best.lyrics));
            if let Some(dto) = &resolved {
                self.write_cached(&cache_key, dto, now_epoch_secs());
                Ok(Some(dto.clone()))
            } else {
                Ok(self.read_cached::<LyricsDto>(&cache_key))
            }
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
    offline_mode: Arc<AtomicBool>,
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
            offline_mode: init.offline_mode,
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
            radio_gen: 0,
            station: None,
            radio_fetching: false,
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
                self.radio_gen = self.radio_gen.wrapping_add(1);
                self.station = None;
                self.radio_fetching = false;
                let (tracks, start_index) = self.interleave_dj_lead_ins(tracks, start_index).await;
                if let Some(track) = self.order.start(tracks, start_index, origin) {
                    self.load_track(&track, Duration::ZERO, false).await;
                }
            }
            PlayerCmd::PlayRadio { seed, source } => {
                self.radio_gen = self.radio_gen.wrapping_add(1);
                self.station = None;
                self.radio_fetching = false;
                let seed_id = seed.provider_id().map(str::to_owned);
                if let Some(track) = self.order.start(vec![seed], 0, Some(source)) {
                    self.load_track(&track, Duration::ZERO, false).await;
                }
                if let Some(seed_id) = seed_id {
                    self.spawn_radio_fetch(source, seed_id, None, true).await;
                }
            }
            PlayerCmd::LoadMoreRadio => {
                if self.radio_fetching {
                    return;
                }
                if let Some((source, st)) = self.station.as_ref() {
                    let source = *source;
                    let seed = st.seed().to_owned();
                    let token = st.next().provider().map(str::to_owned);
                    self.spawn_radio_fetch(source, seed, token, false).await;
                } else if let Some(track) = self.order.current().cloned()
                    && let Some(source) = self.active_source
                    && let Some(seed_id) = track.provider_id().map(str::to_owned)
                {
                    self.spawn_radio_fetch(source, seed_id, None, true).await;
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
                        self.maybe_top_up_radio().await;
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
                        self.maybe_top_up_radio().await;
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
        let (source, generation, event) = match msg {
            EngineEvent::Playback {
                source,
                generation,
                event,
            } => (source, generation, event),
            EngineEvent::RadioLoaded {
                radio_gen,
                source,
                seed_id,
                initial,
                result,
            } => {
                if radio_gen != self.radio_gen {
                    return;
                }
                self.radio_fetching = false;
                match result {
                    Ok((mut tracks, next)) => {
                        let heard = self.order.ids();
                        station::unheard(&mut tracks, &heard);
                        let fresh = tracks.len();
                        if initial {
                            self.station = next.map(|n| (source, Station::new(seed_id, n)));
                        } else {
                            self.station = self
                                .station
                                .take()
                                .and_then(|(s, st)| st.landed(fresh, next).map(|st| (s, st)));
                        }
                        if !tracks.is_empty() {
                            self.order.extend_similar(tracks, source);
                            self.preload_next().await;
                        }
                    }
                    Err(err) => {
                        log::warn!("radio: cannot load similar tracks for {seed_id}: {err}");
                    }
                }
                self.publish();
                return;
            }
        };
        if let PlaybackEvent::OutputChanged { .. } = &event
            && self
                .engines
                .get(&source)
                .is_some_and(|(current_gen, _, _)| *current_gen == generation)
            && let Some((_, _, old)) = self.engines.remove(&source)
        {
            old.stop();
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
                if let Some((_, _, old)) = self.engines.remove(&source) {
                    old.stop();
                }
                let should_resume = matches!(
                    self.status,
                    PlaybackStatus::Playing | PlaybackStatus::Loading
                );
                if let Some(track) = self.order.current().cloned() {
                    let at = heard
                        .filter(|(id, _)| track.id.as_ref() == Some(id))
                        .map(|(_, at)| at)
                        .unwrap_or(self.position);
                    self.position = at;
                    if should_resume {
                        self.load_track(&track, at, false).await;
                    } else {
                        self.publish();
                    }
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
            self.maybe_top_up_radio().await;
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

        let offline = self.offline_mode.load(Ordering::Relaxed);
        let mut engine_source = target_source;
        let mut playback_track_id = track_id.clone();

        if target_source == SourceKind::Spotify
            && (offline || self.spotify_keys_denied || self.providers.read().await.spotify.is_none())
            && let Ok(conn) = self.database.open()
            && let Some((v_src, v_id)) =
                resolve_download_vault_ref(&conn, SourceKind::Spotify, &track_id.to_string())
            && let Some(slug) = vault_slug(v_src)
        {
            let shelf = self.vault.shelf(slug);
            shelf.settle().await;
            if shelf.holds(&v_id) {
                engine_source = v_src;
                playback_track_id = TrackId::from(v_id.as_str());
            }
        }

        if engine_source == SourceKind::Spotify
            && self.spotify_keys_denied
            && let Some(_id) = playback_track_id.provider()
        {
            let is_speech = self
                .providers
                .read()
                .await
                .spotify
                .as_ref()
                .and_then(|s| s.features.get::<dyn Dj>())
                .is_some_and(|dj| dj.speaks(&playback_track_id));
            if !is_speech {
                self.fail_track("Spotify denied native audio playback on this device");
                return;
            }
        }

        let in_vault = if engine_source != SourceKind::Local
            && let Some(slug) = vault_slug(engine_source)
        {
            let shelf = self.vault.shelf(slug);
            shelf.settle().await;
            let raw = playback_track_id.provider().unwrap_or_default();
            !raw.is_empty() && shelf.holds(raw)
        } else {
            false
        };
        if engine_source != SourceKind::Local && offline && !in_vault {
            self.fail_track("Esta canción no está descargada para modo sin conexión");
            return;
        }

        let Some((generation, _)) = self.ensure_engine(engine_source).await else {
            self.status = PlaybackStatus::Error;
            let msg = format!("{engine_source:?} playback unavailable — sign in first");
            self.error = Some(msg.clone());
            self.listener.on_toast(msg);
            self.publish();
            return;
        };

        self.active_source = Some(engine_source);
        self.active_generation = generation;
        self.status = PlaybackStatus::Loading;
        self.position = at;
        self.duration = track.duration;
        self.error = None;
        self.play_when_ready = true;
        self.preloaded_id = None;
        self.current_cover = if offline {
            track.cover.as_deref().map(str::to_owned)
        } else {
            self.upgrade_cover_url(target_source, track.cover.as_deref())
                .await
        };

        let first_attempt = if let Some((_, _, engine)) = self.engines.get(&engine_source) {
            engine.set_gain(effective_gain(self.volume, self.ducked));
            engine.repeat(self.repeat);
            engine.load(&playback_track_id, at, segue)
        } else {
            Ok(())
        };

        if let Err(error) = first_attempt {
            log::warn!("playback: {engine_source:?} engine closed, respawning: {error:#}");
            self.engines.remove(&engine_source);
            let Some((new_gen, _)) = self.ensure_engine(engine_source).await else {
                self.fail_track(&format!("cannot start track: {error:#}"));
                return;
            };
            self.active_generation = new_gen;
            if let Some((_, _, engine)) = self.engines.get(&engine_source) {
                engine.set_gain(effective_gain(self.volume, self.ducked));
                engine.repeat(self.repeat);
                if let Err(retry_error) = engine.load(&playback_track_id, at, segue) {
                    self.fail_track(&format!("cannot start track: {retry_error:#}"));
                    return;
                }
            }
        }

        self.update_dj_state().await;
        self.publish();
    }

    async fn ensure_engine(&mut self, source: SourceKind) -> Option<(u64, &Box<dyn Player>)> {
        let prefer_offline = source != SourceKind::Local && self.offline_mode.load(Ordering::Relaxed);
        let now_online = match source {
            SourceKind::Local => true,
            SourceKind::Spotify => !prefer_offline && self.providers.read().await.spotify.is_some(),
            SourceKind::YouTube => !prefer_offline && self.providers.read().await.youtube.is_some(),
        };
        if let Some(cached_online) = self.engines.get(&source).map(|(_, online, _)| *online)
            && cached_online != now_online
            && let Some((_, _, old)) = self.engines.remove(&source)
        {
            log::info!(
                "playback: switching {source:?} engine (online: {cached_online} -> {now_online})"
            );
            old.stop();
        }
        if !self.engines.contains_key(&source) {
            let (factory, is_online): (Arc<dyn PlaybackFactory>, bool) = match source {
                SourceKind::Local => (local::playback_factory(), true),
                SourceKind::Spotify => {
                    let guard = self.providers.read().await;
                    if !prefer_offline && let Some(session) = &guard.spotify {
                        (session.playback.clone(), true)
                    } else {
                        (self.spotify_provider.offline_playback()?, false)
                    }
                }
                SourceKind::YouTube => {
                    let guard = self.providers.read().await;
                    if !prefer_offline && let Some(session) = &guard.youtube {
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
        let Some(next_id) = next.id.clone() else {
            return;
        };
        let active_domain = active.to_track_source();
        let next_domain = source_of(next, Some(&active_domain));
        if self.preloaded_id.as_ref() == Some(&next_id) {
            return;
        }
        let target_source = SourceKind::from_track_source(&next_domain).unwrap_or(active);
        if can_segue(Some(&active_domain), &next_domain) {
            if let Some((_, _, engine)) = self.engines.get(&active)
                && engine.preload(&next_id, true).is_ok()
            {
                self.preloaded_id = Some(next_id);
            }
        } else if let Some((_, engine)) = self.ensure_engine(target_source).await
            && engine.preload(&next_id, false).is_ok()
        {
            self.preloaded_id = Some(next_id);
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
            radio_active: self.station.is_some()
                || self.radio_fetching
                || self.order.similar().next().is_some(),
            error: self.error.clone(),
        };
        *self.snapshot.lock().unwrap_or_else(PoisonError::into_inner) = snap.clone();
        self.listener.on_playback_changed(snap);
    }

    async fn maybe_top_up_radio(&mut self) {
        if self.radio_fetching {
            return;
        }
        let Some((source, st)) = self.station.as_ref() else {
            return;
        };
        if !station::runs_low(self.order.ahead()) {
            return;
        }
        let source = *source;
        let seed = st.seed().to_owned();
        let token = st.next().provider().map(str::to_owned);
        self.spawn_radio_fetch(source, seed, token, false).await;
    }

    async fn spawn_radio_fetch(
        &mut self,
        source: SourceKind,
        seed_id: String,
        continuation: Option<String>,
        initial: bool,
    ) {
        let session = {
            let guard = self.providers.read().await;
            guard.session(source)
        };
        let Some(session) = session else {
            return;
        };
        let Some(radio) = session.features.get::<dyn Radio>() else {
            return;
        };
        self.radio_fetching = true;
        let radio_gen = self.radio_gen;
        let tx = self.event_tx.clone();
        let track_source = source.to_track_source();
        self.runtime_handle.spawn(async move {
            let outcome = radio
                .track_radio(&seed_id, continuation.as_deref())
                .await
                .map(|(mut tracks, next)| {
                    hub::stamp_tracks(&mut tracks, &track_source);
                    tracks.retain(|t| t.playable);
                    (tracks, next.map(StationNext::Provider))
                })
                .map_err(|e| format!("{e:#}"));
            let _ = tx.send(EngineEvent::RadioLoaded {
                radio_gen,
                source,
                seed_id,
                initial,
                result: outcome,
            });
        });
        self.publish();
    }
}

fn stamp_genre_item(item: &mut GenreItem, track_source: &TrackSource) {
    if let GenreItem::Track(track) = item {
        hub::stamp_tracks(std::slice::from_mut(track), track_source);
    }
}

fn hub_from_home_feed(
    source: SourceKind,
    name: &str,
    track_source: &TrackSource,
    home: HomeFeed,
    extra_quick_picks: Vec<Track>,
) -> HubSectionDto {
    let mut shelves = Vec::new();
    let mut picks = match home.quick_picks {
        Some(tracks) if !tracks.is_empty() => tracks,
        _ => extra_quick_picks,
    };
    if !picks.is_empty() {
        hub::stamp_tracks(&mut picks, track_source);
        picks.truncate(HUB_ITEM_LIMIT);
        let items = picks
            .into_iter()
            .filter_map(|t| HubItemDto::from_genre_item(&GenreItem::Track(t), source))
            .collect::<Vec<_>>();
        if !items.is_empty() {
            shelves.push(HubShelfDto {
                title: "home-quick-picks".to_owned(),
                source,
                items,
            });
        }
    }

    let recent_items = home
        .listen_again
        .into_iter()
        .filter(|item| !matches!(item, GenreItem::Playlist(p) if p.name.is_empty()))
        .take(HUB_ITEM_LIMIT)
        .filter_map(|mut item| {
            stamp_genre_item(&mut item, track_source);
            HubItemDto::from_genre_item(&item, source)
        })
        .collect::<Vec<_>>();
    if !recent_items.is_empty() {
        shelves.push(HubShelfDto {
            title: "home-recently-played".to_owned(),
            source,
            items: recent_items,
        });
    }

    for section in home.sections {
        if shelves.len() >= HUB_SHELF_LIMIT {
            break;
        }
        let items = section
            .items
            .into_iter()
            .filter(|item| !matches!(item, GenreItem::Playlist(p) if p.name.is_empty()))
            .take(HUB_ITEM_LIMIT)
            .filter_map(|mut item| {
                stamp_genre_item(&mut item, track_source);
                HubItemDto::from_genre_item(&item, source)
            })
            .collect::<Vec<_>>();
        if !items.is_empty() {
            shelves.push(HubShelfDto {
                title: section.title,
                source,
                items,
            });
        }
    }

    HubSectionDto {
        source,
        name: name.to_owned(),
        error: None,
        shelves,
    }
}

async fn load_youtube_home_full(api: &dyn MusicApi) -> Result<HomeFeed> {
    let mut feed = api.home_paged().await?;
    let mut latest = HomeFeed::default();
    let mut first_err = None;
    let _ = tokio::time::timeout(Duration::from_secs(14), async {
        while let Some(lot) = feed.recv().await {
            match lot {
                Ok(page) => latest = page,
                Err(err) => {
                    first_err = Some(err);
                    break;
                }
            }
        }
    })
    .await;
    if latest.quick_picks.is_none()
        && latest.listen_again.is_empty()
        && latest.sections.is_empty()
        && let Some(err) = first_err
    {
        return Err(err);
    }
    Ok(latest)
}

async fn spotify_quick_picks(
    session: &ProviderSession,
    _database: &Database,
    cached_tracks: Vec<TrackDto>,
) -> Vec<Track> {
    let seed_id = cached_tracks
        .first()
        .and_then(|t| t.to_track().provider_id().map(str::to_owned));

    if let Some(seed_id) = seed_id
        && let Some(radio) = session.features.get::<dyn Radio>()
        && let Ok(Ok((mut tracks, _))) =
            tokio::time::timeout(Duration::from_secs(6), radio.track_radio(&seed_id, None)).await
    {
        tracks.retain(|t| t.playable);
        if !tracks.is_empty() {
            tracks.truncate(HUB_ITEM_LIMIT);
            return tracks;
        }
    }

    let pool: Vec<Track> = if !cached_tracks.is_empty() {
        cached_tracks.iter().map(TrackDto::to_track).collect()
    } else if let Some(mut pages) = session.api.saved_collection_paged().await
        && let Ok(Some(Ok(page))) =
            tokio::time::timeout(Duration::from_secs(6), pages.tracks.recv()).await
    {
        page.items
    } else {
        Vec::new()
    };

    let mut seen_artists = std::collections::HashSet::new();
    let mut picks = Vec::new();
    for track in pool {
        if !track.playable || track.id.is_none() {
            continue;
        }
        let artist = if track.artists.is_empty() {
            track.name.clone()
        } else {
            track.artists.to_string()
        };
        if seen_artists.insert(artist) {
            picks.push(track);
            if picks.len() >= HUB_ITEM_LIMIT {
                break;
            }
        }
    }
    picks
}

fn vault_slug(source: SourceKind) -> Option<&'static str> {
    match source {
        SourceKind::Spotify => Some("spotify"),
        SourceKind::YouTube => Some("youtube"),
        SourceKind::Local => None,
    }
}

fn raw_track_id(track_id: &str) -> String {
    let id = TrackId::from(track_id);
    id.provider().unwrap_or(track_id).to_owned()
}

fn raw_item_id(item_id: &str) -> String {
    music::ItemId::read(item_id).to_string()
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

fn ensure_downloads_table(conn: &rusqlite::Connection) -> Result<()> {
    conn.execute_batch(
        "CREATE TABLE IF NOT EXISTS android_downloads (
            source TEXT NOT NULL,
            track_id TEXT NOT NULL,
            track_json TEXT NOT NULL,
            saved_at INTEGER NOT NULL,
            vault_source TEXT,
            vault_track_id TEXT,
            PRIMARY KEY (source, track_id)
        );",
    )
    .context("cannot initialize android_downloads table")?;
    let _ = conn.execute("ALTER TABLE android_downloads ADD COLUMN vault_source TEXT", []);
    let _ = conn.execute("ALTER TABLE android_downloads ADD COLUMN vault_track_id TEXT", []);
    Ok(())
}

fn parse_source_kind_str(raw: &str) -> Option<SourceKind> {
    match raw {
        "Spotify" => Some(SourceKind::Spotify),
        "YouTube" => Some(SourceKind::YouTube),
        "Local" => Some(SourceKind::Local),
        _ => None,
    }
}

fn resolve_download_vault_ref(
    conn: &rusqlite::Connection,
    source: SourceKind,
    track_id: &str,
) -> Option<(SourceKind, String)> {
    conn.query_row(
        "SELECT vault_source, vault_track_id FROM android_downloads WHERE source = ?1 AND track_id = ?2 LIMIT 1",
        params![format!("{source:?}"), track_id],
        |row| Ok((row.get::<_, Option<String>>(0)?, row.get::<_, Option<String>>(1)?)),
    )
    .ok()
    .map(|(v_src, v_id)| {
        let resolved_src = v_src
            .as_deref()
            .and_then(parse_source_kind_str)
            .unwrap_or(source);
        let resolved_id = v_id.unwrap_or_else(|| raw_track_id(track_id));
        (resolved_src, resolved_id)
    })
}

fn now_epoch_secs() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map_or(0, |d| i64::try_from(d.as_secs()).unwrap_or(i64::MAX))
}

impl SonoraCore {
    fn read_cached<T: serde::de::DeserializeOwned>(&self, key: &str) -> Option<T> {
        self.cache
            .read(key, |raw| serde_json::from_str::<T>(raw).ok())
            .ok()
            .flatten()
            .flatten()
    }

    fn write_cached<T: serde::Serialize>(&self, key: &str, value: &T, started_at: i64) {
        if let Ok(json) = serde_json::to_string(value) {
            let _ = self.cache.write_newer(key, &json, started_at);
        }
    }

    fn invalidate_playlist_cache(&self, source: SourceKind, playlist_id: Option<&str>) {
        let _ = self
            .cache
            .write(&format!("android:v1:library:{source:?}:playlists"), "", 0);
        if let Some(id) = playlist_id {
            let _ = self
                .cache
                .write(&format!("android:v1:detail:{source:?}:playlist:{id}"), "", 0);
        }
    }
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

    #[test]
    fn swr_cache_round_trip_and_sign_out_cleanup() {
        let dir = tempfile::tempdir().unwrap();
        let cache = Cache::at(dir.path().join("cache.sqlite"));
        let sample = vec![PlaylistDto {
            id: "mix-1".to_owned(),
            source: SourceKind::Local,
            name: "Mix".to_owned(),
            owner: "Local".to_owned(),
            cover_url: None,
            track_count: 1,
            mixed: true,
            editable: true,
            owned: true,
            share_url: None,
        }];
        let json = serde_json::to_string(&sample).unwrap();
        cache
            .write_newer("android:v1:lib:Local:playlists", &json, 100)
            .unwrap();

        let restored: Option<Vec<PlaylistDto>> = cache
            .read("android:v1:lib:Local:playlists", |raw| {
                serde_json::from_str(raw).ok()
            })
            .unwrap()
            .flatten();
        assert_eq!(restored.unwrap().len(), 1);

        cache.forget("android:v1:lib:Local:").unwrap();
        let after_forget: Option<String> = cache
            .read("android:v1:lib:Local:playlists", str::to_owned)
            .unwrap();
        assert!(after_forget.is_none());
    }

    #[test]
    fn hub_from_home_feed_preserves_all_kinds_and_uses_fallback_quick_picks() {
        let src = TrackSource::provider("spotify");
        let fallback = vec![
            TrackDto {
                id: "sp1".to_owned(),
                source: SourceKind::Spotify,
                title: "Loose Pick".to_owned(),
                artists: "Artist".to_owned(),
                artist_ids: vec![],
                album: String::new(),
                album_id: None,
                track_number: 0,
                duration_ms: 0,
                cover_url: None,
                playable: true,
                explicit: false,
            }
            .to_track(),
        ];
        let home = HomeFeed {
            quick_picks: None,
            listen_again: vec![GenreItem::Album(music::Album {
                id: music::ItemId::provider("alb1"),
                name: "Rec Album".to_owned(),
                artists: String::new(),
                artist_refs: vec![],
                cover: None,
                cover_large: None,
                year: 2024,
                track_count: 10,
                release_type: Default::default(),
                release_date: None,
                added_at: None,
                copyrights: vec![],
                label: String::new(),
            })],
            sections: vec![music::GenreSection {
                title: "Mixed".to_owned(),
                items: vec![GenreItem::Artist(music::SavedArtist {
                    id: music::ItemId::provider("art1"),
                    name: "Fav Artist".to_owned(),
                    cover: None,
                    added_at: None,
                })],
                more: None,
            }],
        };
        let dto = hub_from_home_feed(SourceKind::Spotify, "Spotify", &src, home, fallback);
        assert_eq!(dto.shelves.len(), 3);
        assert_eq!(dto.shelves[0].title, "home-quick-picks");
        assert_eq!(dto.shelves[0].items[0].kind, HubItemKind::Track);
        assert_eq!(dto.shelves[1].items[0].kind, HubItemKind::Album);
        assert_eq!(dto.shelves[2].items[0].kind, HubItemKind::Artist);
    }
}
