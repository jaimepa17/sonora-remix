//! UniFFI data transfer types and conversions between Sonora domain models and Android DTOs.

use std::fmt;
use std::sync::Arc;
use std::time::Duration;

use logic::hub::{HubSection, HubShelf};
use music::connect::Repeat;
use music::{
    Album, AlbumDetail, Artist, ArtistRef, GenreItem, ItemId, Lyrics, Playlist, PlaylistDetail,
    SavedArtist, Track, TrackId, TrackSource,
};

use crate::saf_store::{SafRoot, SafTrackEntry};

/// Streaming or local source owning a track, album, artist, or playlist.
#[derive(
    Clone, Copy, Debug, PartialEq, Eq, Hash, serde::Serialize, serde::Deserialize, uniffi::Enum,
)]
pub enum SourceKind {
    Local,
    Spotify,
    YouTube,
}

impl SourceKind {
    /// Converts a UI source selection into a domain [`TrackSource`].
    pub fn to_track_source(self) -> TrackSource {
        match self {
            Self::Local => TrackSource::Local,
            Self::Spotify => TrackSource::provider("spotify"),
            Self::YouTube => TrackSource::provider("youtube"),
        }
    }

    /// Maps a domain [`TrackSource`] onto the supported Android MVP sources.
    pub fn from_track_source(source: &TrackSource) -> Option<Self> {
        match source {
            TrackSource::Local => Some(Self::Local),
            TrackSource::Provider(slug) if slug.as_ref() == "spotify" => Some(Self::Spotify),
            TrackSource::Provider(slug) if slug.as_ref() == "youtube" => Some(Self::YouTube),
            TrackSource::Provider(_) => None,
        }
    }
}

/// Sign-in lifecycle state reported for a streaming provider.
#[derive(Clone, Copy, Debug, PartialEq, Eq, uniffi::Enum)]
pub enum AuthState {
    SignedOut,
    SigningIn,
    SignedIn,
    Error,
}

/// Current authentication status of one supported audio source.
#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct ProviderStatus {
    pub source: SourceKind,
    pub auth_state: AuthState,
    pub display_name: Option<String>,
    pub error: Option<String>,
}

/// Artist credit attached to a track or release.
#[derive(Clone, Debug, PartialEq, Eq, serde::Serialize, serde::Deserialize, uniffi::Record)]
pub struct ArtistRefDto {
    pub id: Option<String>,
    pub name: String,
}

/// Playable or catalog track exposed across UniFFI.
#[derive(Clone, Debug, PartialEq, Eq, serde::Serialize, serde::Deserialize, uniffi::Record)]
pub struct TrackDto {
    pub id: String,
    pub source: SourceKind,
    pub title: String,
    pub artists: String,
    pub artist_ids: Vec<ArtistRefDto>,
    pub album: String,
    pub album_id: Option<String>,
    pub cover_url: Option<String>,
    pub duration_ms: u64,
    pub explicit: bool,
    pub playable: bool,
    pub track_number: u32,
}

impl TrackDto {
    /// Builds a transfer record from a domain [`Track`] belonging to `source`.
    pub fn from_track(track: &Track, default_source: SourceKind) -> Self {
        let source = track
            .meta
            .source
            .as_ref()
            .and_then(SourceKind::from_track_source)
            .unwrap_or(default_source);
        let id = track
            .id
            .as_ref()
            .map(TrackId::to_string)
            .unwrap_or_default();
        let artist_ids = track
            .artist_refs
            .iter()
            .filter(|artist| !artist.channel)
            .map(|artist| ArtistRefDto {
                id: artist.id.as_ref().map(ToString::to_string),
                name: artist.name.clone(),
            })
            .collect();
        Self {
            id,
            source,
            title: track.name.clone(),
            artists: track.artists.to_string(),
            artist_ids,
            album: track.album.to_string(),
            album_id: track.album_id.as_ref().map(ToString::to_string),
            cover_url: track.cover.as_deref().map(str::to_owned),
            duration_ms: u64::try_from(track.duration.as_millis()).unwrap_or(u64::MAX),
            explicit: track.explicit,
            playable: track.playable,
            track_number: track.track_number,
        }
    }

    /// Converts a boundary transfer record back into a domain [`Track`].
    pub fn to_track(&self) -> Track {
        let item_id = |id: &str| match self.source {
            SourceKind::Local => ItemId::local(id),
            SourceKind::Spotify | SourceKind::YouTube => ItemId::provider(id),
        };
        let artist_refs: Vec<ArtistRef> = self
            .artist_ids
            .iter()
            .map(|artist| ArtistRef {
                name: artist.name.clone(),
                id: artist.id.as_deref().map(item_id),
                channel: false,
            })
            .collect();
        let id = (!self.id.trim().is_empty()).then(|| TrackId::from(self.id.as_str()));
        let mut track = Track {
            id,
            name: self.title.clone(),
            subtitle_len: 0,
            playable: self.playable,
            artists: Arc::from(self.artists.as_str()),
            artist_refs: Arc::from(artist_refs),
            album: Arc::from(self.album.as_str()),
            album_artist: Arc::from(self.artists.as_str()),
            album_id: self.album_id.as_deref().map(item_id),
            cover: self.cover_url.as_deref().map(Into::into),
            duration: Duration::from_millis(self.duration_ms),
            added_at: None,
            release_date: None,
            popularity: 0,
            explicit: self.explicit,
            track_number: self.track_number,
            disc_number: 1,
            genres: Vec::new(),
            meta: Default::default(),
        };
        let source = self.source.to_track_source();
        track.meta.edit(|meta| meta.source = Some(source));
        track
    }
}

/// Summary of an album or single from any source.
#[derive(Clone, Debug, PartialEq, Eq, serde::Serialize, serde::Deserialize, uniffi::Record)]
pub struct AlbumDto {
    pub id: String,
    pub source: SourceKind,
    pub name: String,
    pub artists: String,
    pub cover_url: Option<String>,
    pub year: i32,
    pub track_count: u32,
}

impl AlbumDto {
    /// Builds a transfer record from a domain [`Album`].
    pub fn from_album(album: &Album, source: SourceKind) -> Self {
        Self {
            id: album.id.to_string(),
            source,
            name: album.name.clone(),
            artists: album.artists.clone(),
            cover_url: album.cover_large.clone().or_else(|| album.cover.clone()),
            year: album.year,
            track_count: album.track_count,
        }
    }
}

/// Summary of an artist profile from any source.
#[derive(Clone, Debug, PartialEq, Eq, serde::Serialize, serde::Deserialize, uniffi::Record)]
pub struct ArtistDto {
    pub id: String,
    pub source: SourceKind,
    pub name: String,
    pub cover_url: Option<String>,
}

impl ArtistDto {
    /// Builds a transfer record from a saved domain artist.
    pub fn from_saved(artist: &SavedArtist, source: SourceKind) -> Self {
        Self {
            id: artist.id.to_string(),
            source,
            name: artist.name.clone(),
            cover_url: artist.cover.clone(),
        }
    }
}

/// Summary of a source-owned or mixed playlist.
#[derive(Clone, Debug, PartialEq, Eq, serde::Serialize, serde::Deserialize, uniffi::Record)]
pub struct PlaylistDto {
    pub id: String,
    pub source: SourceKind,
    pub name: String,
    pub owner: String,
    pub cover_url: Option<String>,
    pub track_count: u32,
    pub mixed: bool,
    pub editable: bool,
    pub owned: bool,
    pub share_url: Option<String>,
}

impl PlaylistDto {
    /// Builds a transfer record from a domain [`Playlist`].
    pub fn from_playlist(playlist: &Playlist, source: SourceKind) -> Self {
        Self {
            id: playlist.id.to_string(),
            source,
            name: playlist.name.clone(),
            owner: playlist.owner.clone(),
            cover_url: playlist.cover.clone(),
            track_count: playlist.track_count,
            mixed: playlist.mixed,
            editable: playlist.mixed || playlist.takes_tracks(),
            owned: playlist.owned || playlist.mixed,
            share_url: playlist_share_url(source, &playlist.id, playlist.mixed),
        }
    }
}

fn playlist_share_url(source: SourceKind, id: &music::ItemId, mixed: bool) -> Option<String> {
    if mixed || source == SourceKind::Local {
        return None;
    }
    let raw = id.to_string();
    match source {
        SourceKind::Spotify => Some(format!("https://open.spotify.com/playlist/{raw}")),
        SourceKind::YouTube => Some(format!("https://music.youtube.com/playlist?list={raw}")),
        SourceKind::Local => None,
    }
}

/// Full album details and ordered tracks.
#[derive(Clone, Debug, PartialEq, Eq, serde::Serialize, serde::Deserialize, uniffi::Record)]
pub struct AlbumDetailDto {
    pub album: AlbumDto,
    pub tracks: Vec<TrackDto>,
}

impl AlbumDetailDto {
    /// Builds an album detail transfer record from `detail`.
    pub fn from_detail(detail: &AlbumDetail, source: SourceKind) -> Self {
        Self {
            album: AlbumDto::from_album(&detail.album, source),
            tracks: detail
                .tracks
                .iter()
                .map(|track| TrackDto::from_track(track, source))
                .collect(),
        }
    }
}

/// Full artist profile, top tracks, and discography.
#[derive(Clone, Debug, PartialEq, Eq, serde::Serialize, serde::Deserialize, uniffi::Record)]
pub struct ArtistDetailDto {
    pub artist: ArtistDto,
    pub banner_url: Option<String>,
    pub biography: Option<String>,
    pub top_tracks: Vec<TrackDto>,
    pub albums: Vec<AlbumDto>,
}

impl ArtistDetailDto {
    /// Builds an artist detail transfer record from `artist`.
    pub fn from_artist(id: &str, artist: &Artist, source: SourceKind) -> Self {
        Self {
            artist: ArtistDto {
                id: id.to_owned(),
                source,
                name: artist.name.clone(),
                cover_url: artist.cover_large.clone(),
            },
            banner_url: artist.banner.clone(),
            biography: artist.biography.clone(),
            top_tracks: artist
                .top_tracks
                .iter()
                .map(|track| TrackDto::from_track(track, source))
                .collect(),
            albums: artist
                .albums
                .iter()
                .map(|album| AlbumDto::from_album(album, source))
                .collect(),
        }
    }
}

/// Full playlist metadata and tracks (preserving mixed-source track attribution).
#[derive(Clone, Debug, PartialEq, Eq, serde::Serialize, serde::Deserialize, uniffi::Record)]
pub struct PlaylistDetailDto {
    pub playlist: PlaylistDto,
    pub tracks: Vec<TrackDto>,
}

/// Status of Spotify's official Soloist player on this device.
#[derive(Clone, Debug, uniffi::Record)]
pub struct SoloistStatusDto {
    pub supported: bool,
    pub installed: bool,
    pub version: Option<String>,
    pub days_left: Option<u64>,
    pub paired: bool,
    pub enabled: bool,
    pub ready: bool,
    pub wanted: bool,
    pub dashboard_url: String,
}

/// Serialized lyrics entry bundled inside a `.sonorapack` offline playlist archive.
#[derive(Clone, Debug, PartialEq, Eq, serde::Serialize, serde::Deserialize, uniffi::Record)]
pub struct ImportedLyricDto {
    pub source: SourceKind,
    pub track_id: String,
    pub lyrics_json: String,
}

impl PlaylistDetailDto {
    /// Builds a playlist detail transfer record from `detail`.
    pub fn from_detail(detail: &PlaylistDetail, source: SourceKind) -> Self {
        Self {
            playlist: PlaylistDto::from_playlist(&detail.playlist, source),
            tracks: detail
                .tracks
                .iter()
                .map(|track| TrackDto::from_track(track, source))
                .collect(),
        }
    }
}

/// Discriminator for a card inside a hub shelf.
#[derive(Clone, Copy, Debug, PartialEq, Eq, serde::Serialize, serde::Deserialize, uniffi::Enum)]
pub enum HubItemKind {
    Track,
    Album,
    Artist,
    Playlist,
}

/// One card displayed in a hub shelf row.
#[derive(Clone, Debug, PartialEq, Eq, serde::Serialize, serde::Deserialize, uniffi::Record)]
pub struct HubItemDto {
    pub kind: HubItemKind,
    pub title: String,
    pub subtitle: String,
    pub cover_url: Option<String>,
    pub track: Option<TrackDto>,
    pub album: Option<AlbumDto>,
    pub artist: Option<ArtistDto>,
    pub playlist: Option<PlaylistDto>,
}

impl HubItemDto {
    /// Converts a domain [`GenreItem`] into a hub card, skipping non-browsable genre categories.
    pub fn from_genre_item(item: &GenreItem, source: SourceKind) -> Option<Self> {
        match item {
            GenreItem::Track(track) => {
                let dto = TrackDto::from_track(track, source);
                Some(Self {
                    kind: HubItemKind::Track,
                    title: dto.title.clone(),
                    subtitle: dto.artists.clone(),
                    cover_url: dto.cover_url.clone(),
                    track: Some(dto),
                    album: None,
                    artist: None,
                    playlist: None,
                })
            }
            GenreItem::Album(album) => {
                let dto = AlbumDto::from_album(album, source);
                Some(Self {
                    kind: HubItemKind::Album,
                    title: dto.name.clone(),
                    subtitle: dto.artists.clone(),
                    cover_url: dto.cover_url.clone(),
                    track: None,
                    album: Some(dto),
                    artist: None,
                    playlist: None,
                })
            }
            GenreItem::Artist(artist) => {
                let dto = ArtistDto::from_saved(artist, source);
                Some(Self {
                    kind: HubItemKind::Artist,
                    title: dto.name.clone(),
                    subtitle: String::new(),
                    cover_url: dto.cover_url.clone(),
                    track: None,
                    album: None,
                    artist: Some(dto),
                    playlist: None,
                })
            }
            GenreItem::Playlist(playlist) => {
                let dto = PlaylistDto::from_playlist(playlist, source);
                Some(Self {
                    kind: HubItemKind::Playlist,
                    title: dto.name.clone(),
                    subtitle: dto.owner.clone(),
                    cover_url: dto.cover_url.clone(),
                    track: None,
                    album: None,
                    artist: None,
                    playlist: Some(dto),
                })
            }
            GenreItem::Genre(_) => None,
        }
    }
}

/// Horizontal carousel shelf on the home hub.
#[derive(Clone, Debug, PartialEq, Eq, serde::Serialize, serde::Deserialize, uniffi::Record)]
pub struct HubShelfDto {
    pub title: String,
    pub source: SourceKind,
    pub items: Vec<HubItemDto>,
}

/// Source group shown on the home hub.
#[derive(Clone, Debug, PartialEq, Eq, serde::Serialize, serde::Deserialize, uniffi::Record)]
pub struct HubSectionDto {
    pub source: SourceKind,
    pub name: String,
    pub error: Option<String>,
    pub shelves: Vec<HubShelfDto>,
}

impl HubSectionDto {
    /// Converts a domain [`HubSection`] for `source`.
    pub fn from_section(section: &HubSection, source: SourceKind) -> Self {
        let shelves = section
            .shelves
            .iter()
            .filter_map(|shelf| hub_shelf_dto(shelf, source))
            .collect();
        Self {
            source,
            name: section.name.clone(),
            error: section.error.clone(),
            shelves,
        }
    }
}

/// Combined multi-source search response.
#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct SearchResultDto {
    pub tracks: Vec<TrackDto>,
    pub albums: Vec<AlbumDto>,
    pub artists: Vec<ArtistDto>,
    pub playlists: Vec<PlaylistDto>,
    pub errors: Vec<String>,
}

/// Persisted Android SAF folder or file-picker batch registered by the listener.
#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct SafRootDto {
    pub uri: String,
    pub label: String,
    pub track_count: u32,
}

impl From<SafRoot> for SafRootDto {
    fn from(root: SafRoot) -> Self {
        Self {
            uri: root.uri,
            label: root.label,
            track_count: root.track_count,
        }
    }
}

/// Metadata extracted on Android for a listener-picked SAF `content://` audio file.
#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct SafTrackInput {
    pub uri: String,
    pub root_uri: String,
    pub title: String,
    pub artist: String,
    pub album: String,
    pub duration_ms: u64,
    pub track_number: Option<u32>,
    pub cover_path: Option<String>,
}

impl From<SafTrackInput> for SafTrackEntry {
    fn from(input: SafTrackInput) -> Self {
        Self {
            uri: input.uri,
            root_uri: input.root_uri,
            title: input.title,
            artist: input.artist,
            album: input.album,
            duration_ms: input.duration_ms,
            track_number: input.track_number,
            cover_path: input.cover_path,
        }
    }
}

/// Playback transport state.
#[derive(Clone, Copy, Debug, PartialEq, Eq, uniffi::Enum)]
pub enum PlaybackStatus {
    Stopped,
    Loading,
    Playing,
    Paused,
    Error,
}

/// Queue repeat mode.
#[derive(Clone, Copy, Debug, PartialEq, Eq, uniffi::Enum)]
pub enum RepeatMode {
    Off,
    All,
    One,
}

impl From<Repeat> for RepeatMode {
    fn from(mode: Repeat) -> Self {
        match mode {
            Repeat::Off => Self::Off,
            Repeat::All => Self::All,
            Repeat::One => Self::One,
        }
    }
}

impl From<RepeatMode> for Repeat {
    fn from(mode: RepeatMode) -> Self {
        match mode {
            RepeatMode::Off => Self::Off,
            RepeatMode::All => Self::All,
            RepeatMode::One => Self::One,
        }
    }
}

/// Complete playback state pushed to Kotlin Media3 and Jetpack Compose UI.
#[derive(Clone, Debug, PartialEq, uniffi::Record)]
pub struct PlaybackSnapshot {
    pub status: PlaybackStatus,
    pub current_track: Option<TrackDto>,
    pub position_ms: u64,
    pub duration_ms: u64,
    pub buffered_ms: u64,
    pub queue: Vec<TrackDto>,
    pub queue_index: Option<u32>,
    pub shuffle: bool,
    pub repeat: RepeatMode,
    pub volume: f32,
    pub normalized: bool,
    pub eq_enabled: bool,
    pub eq_bands_db: Vec<f32>,
    pub can_dj_next: bool,
    pub radio_active: bool,
    pub error: Option<String>,
}

impl Default for PlaybackSnapshot {
    fn default() -> Self {
        Self {
            status: PlaybackStatus::Stopped,
            current_track: None,
            position_ms: 0,
            duration_ms: 0,
            buffered_ms: 0,
            queue: Vec::new(),
            queue_index: None,
            shuffle: false,
            repeat: RepeatMode::Off,
            volume: 1.0,
            normalized: true,
            eq_enabled: false,
            eq_bands_db: vec![0.0; 10],
            can_dj_next: false,
            radio_active: false,
            error: None,
        }
    }
}

/// Single word timing span inside a synced lyric line.
#[derive(Clone, Debug, PartialEq, Eq, serde::Serialize, serde::Deserialize, uniffi::Record)]
pub struct LyricWordDto {
    pub start_ms: u64,
    pub end_ms: u64,
    pub text: String,
}

/// Single plain or timestamped lyric line.
#[derive(Clone, Debug, PartialEq, Eq, serde::Serialize, serde::Deserialize, uniffi::Record)]
pub struct LyricLineDto {
    pub time_ms: Option<u64>,
    pub text: String,
    pub romanized: Option<String>,
    pub words: Vec<LyricWordDto>,
}

/// Disk usage of the audio cache and offline downloads vault.
#[derive(Clone, Copy, Debug, PartialEq, Eq, uniffi::Record)]
pub struct VaultUsageDto {
    pub cache_bytes: u64,
    pub downloads_bytes: u64,
}

/// Resolved lyrics sheet ranked across available providers.
#[derive(Clone, Debug, PartialEq, Eq, serde::Serialize, serde::Deserialize, uniffi::Record)]
pub struct LyricsDto {
    pub synced: bool,
    pub lines: Vec<LyricLineDto>,
    pub source: String,
}

impl LyricsDto {
    /// Converts a ranked domain [`Lyrics`] sheet into Kotlin DTO lines.
    pub fn from_lyrics(source: &str, sheet: &Lyrics) -> Self {
        match sheet {
            Lyrics::Synced { lines } => Self {
                synced: true,
                lines: lines
                    .iter()
                    .map(|line| LyricLineDto {
                        time_ms: Some(u64::try_from(line.start.as_millis()).unwrap_or(u64::MAX)),
                        text: line.text.clone(),
                        romanized: line
                            .romanized
                            .as_ref()
                            .map(|romanized| romanized.text.clone()),
                        words: line
                            .words
                            .as_ref()
                            .map(|words| {
                                words
                                    .iter()
                                    .map(|word| LyricWordDto {
                                        start_ms: u64::try_from(word.start.as_millis())
                                            .unwrap_or(u64::MAX),
                                        end_ms: u64::try_from(word.end.as_millis())
                                            .unwrap_or(u64::MAX),
                                        text: word.text.clone(),
                                    })
                                    .collect()
                            })
                            .unwrap_or_default(),
                    })
                    .collect(),
                source: source.to_owned(),
            },
            Lyrics::Plain { text, romanized } => {
                let mut romanized_lines = romanized
                    .as_ref()
                    .map(|value| value.text.lines().collect::<Vec<_>>())
                    .unwrap_or_default();
                let lines = text
                    .lines()
                    .enumerate()
                    .map(|(idx, line)| {
                        let rom = romanized_lines
                            .get_mut(idx)
                            .map(|item| std::mem::take(item).trim().to_owned())
                            .filter(|item| !item.is_empty());
                        LyricLineDto {
                            time_ms: None,
                            text: line.to_owned(),
                            romanized: rom,
                            words: Vec::new(),
                        }
                    })
                    .collect();
                Self {
                    synced: false,
                    lines,
                    source: source.to_owned(),
                }
            }
        }
    }
}

/// Error raised across UniFFI calls into Kotlin.
#[derive(Debug, uniffi::Error)]
pub enum CoreError {
    Message { detail: String },
}

impl CoreError {
    /// Builds a [`CoreError`] formatting any `anyhow::Error` chain cleanly.
    pub fn from_anyhow(error: anyhow::Error) -> Self {
        Self::Message {
            detail: format!("{error:#}"),
        }
    }

    /// Builds a [`CoreError`] from plain message text.
    pub fn message(detail: impl Into<String>) -> Self {
        Self::Message {
            detail: detail.into(),
        }
    }
}

impl fmt::Display for CoreError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::Message { detail } => f.write_str(detail),
        }
    }
}

impl std::error::Error for CoreError {}

impl From<anyhow::Error> for CoreError {
    fn from(error: anyhow::Error) -> Self {
        Self::from_anyhow(error)
    }
}

fn hub_shelf_dto(shelf: &HubShelf, source: SourceKind) -> Option<HubShelfDto> {
    let mut items = Vec::with_capacity(shelf.tracks.len() + shelf.playlists.len());
    for track in &shelf.tracks {
        let dto = TrackDto::from_track(track, source);
        items.push(HubItemDto {
            kind: HubItemKind::Track,
            title: dto.title.clone(),
            subtitle: dto.artists.clone(),
            cover_url: dto.cover_url.clone(),
            track: Some(dto),
            album: None,
            artist: None,
            playlist: None,
        });
    }
    for playlist in &shelf.playlists {
        let dto = PlaylistDto::from_playlist(playlist, source);
        items.push(HubItemDto {
            kind: HubItemKind::Playlist,
            title: dto.name.clone(),
            subtitle: dto.owner.clone(),
            cover_url: dto.cover_url.clone(),
            track: None,
            album: None,
            artist: None,
            playlist: Some(dto),
        });
    }
    if items.is_empty() {
        return None;
    }
    Some(HubShelfDto {
        title: shelf.title.clone(),
        source,
        items,
    })
}

/// Severity level for an entry in the in-app diagnostic log buffer.
#[derive(Clone, Copy, Debug, PartialEq, Eq, uniffi::Enum)]
pub enum LogLevel {
    Error,
    Warn,
    Info,
}

/// One captured diagnostic log entry from Rust or Kotlin.
#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct LogEntryDto {
    pub timestamp_ms: u64,
    pub level: LogLevel,
    pub tag: String,
    pub message: String,
}
