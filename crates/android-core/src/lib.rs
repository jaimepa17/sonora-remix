//! UniFFI and JNI bridge exposing Sonora's multi-source music engine and audio pipeline to Android.

mod android_init;
pub mod callbacks;
pub mod logs;
pub mod models;
pub mod runtime;
pub mod saf_store;
pub mod yt_match;

uniffi::setup_scaffolding!();

pub use callbacks::{FileOpener, StateListener};
pub use models::{
    AlbumDetailDto, AlbumDto, ArtistDetailDto, ArtistDto, ArtistRefDto, AuthState, CoreError,
    HubItemDto, HubItemKind, HubSectionDto, HubShelfDto, ImportedLyricDto, LogEntryDto, LogLevel,
    LyricLineDto,
    LyricWordDto, LyricsDto, PlaybackSnapshot, PlaybackStatus, PlaylistDetailDto, PlaylistDto,
    ProviderStatus, RepeatMode, SafRootDto, SafTrackInput, SearchResultDto, SoloistStatusDto,
    SourceKind, TrackDto, VaultUsageDto,
};
pub use runtime::SonoraCore;
