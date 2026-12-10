//! Foreign callback interfaces implemented in Kotlin and invoked from Rust core tasks.

use crate::models::{PlaybackSnapshot, ProviderStatus, SourceKind};

/// Receives reactive state changes, browser auth prompts, PO token requests and toast messages.
#[uniffi::export(with_foreign)]
pub trait StateListener: Send + Sync {
    /// Called whenever playback state, queue, position, or audio settings change.
    fn on_playback_changed(&self, snapshot: PlaybackSnapshot);

    /// Called on lightweight playback position ticks without resending the full queue.
    fn on_position_changed(&self, position_ms: u64, duration_ms: u64);

    /// Called whenever any provider's sign-in status changes.
    fn on_providers_changed(&self, providers: Vec<ProviderStatus>);

    /// Asks Android to open `url` in a browser tab so `source` sign-in can complete.
    fn on_auth_url(&self, source: SourceKind, url: String);

    /// Asks Android's offscreen BotGuard minter to produce a YouTube PO token for `binding`.
    fn on_po_token_requested(&self, binding: String);

    /// Delivers a short user-visible message.
    fn on_toast(&self, message: String);
}

/// Opens Android SAF `content://` URIs as detached read-only file descriptors for `crates/local`.
#[uniffi::export(with_foreign)]
pub trait FileOpener: Send + Sync {
    /// Returns a detached POSIX file descriptor (`ContentResolver.openFileDescriptor(uri, "r")?.detachFd()`).
    fn open_content_fd(&self, uri: String) -> Option<i32>;
}
