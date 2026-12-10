//! The name and folders this fork runs under.
//!
//! Sonora Remix is a fork that adds playlists spanning several sources and a Local hub that
//! gathers them. It keeps its own data, cache, settings, credentials and instance socket, so the
//! installed Sonora and this one can be opened side by side without either reading the other's
//! library.

use std::path::PathBuf;
use std::sync::OnceLock;

/// What the window, the tray and the About page call the app.
pub const NAME: &str = "Sonora Remix";
/// The folder under the user's data, cache and config roots.
pub const DIR: &str = "sonora-remix";
/// The name the system uses for the app on Wayland and in desktop entries.
pub const APP_ID: &str = "io.github.jaimepa17.sonora-remix";
/// The name of the control socket the command line talks to.
pub const SOCKET: &str = "sonora-remix.sock";
/// The control socket of a debug build, kept apart from a release one as upstream does.
pub const DEV_SOCKET: &str = "sonora-remix-dev.sock";
/// What HTTP requests name themselves.
pub const USER_AGENT: &str = "sonora-remix";
/// Whether this build looks for and installs upstream Sonora releases. It never does: an
/// upstream update would replace this fork with the app it forked from.
pub const UPDATES: bool = false;
/// Whether the app reports an anonymous install count to the upstream project's stats server.
/// The fork reports nothing, so no usage data leaves the app.
pub const USAGE: bool = false;

static DATA_DIR: OnceLock<PathBuf> = OnceLock::new();
static CACHE_DIR: OnceLock<PathBuf> = OnceLock::new();

/// Registers explicit app data and cache folders once at process startup.
///
/// Platforms where `dirs::data_local_dir` and `dirs::cache_dir` return `None` (such as Android)
/// must call this before any storage, vault, credential, or streaming cache lookup runs.
pub fn init_paths(data_dir: PathBuf, cache_dir: PathBuf) {
    let _ = DATA_DIR.set(data_dir);
    let _ = CACHE_DIR.set(cache_dir);
}

/// The private root under which credentials must reside, or `None` when the platform exposes none
/// and [`init_paths`] was not called.
pub fn private_root() -> Option<PathBuf> {
    DATA_DIR.get().cloned().or_else(dirs::data_local_dir)
}

/// The application data directory, or `None` when the platform exposes none and [`init_paths`]
/// was not called.
pub fn data_dir() -> Option<PathBuf> {
    DATA_DIR
        .get()
        .cloned()
        .or_else(|| dirs::data_local_dir().map(|dir| dir.join(DIR)))
}

/// The application data directory, falling back to a branded subfolder under the system temp dir.
pub fn data_dir_or_temp() -> PathBuf {
    data_dir().unwrap_or_else(|| std::env::temp_dir().join(DIR))
}

/// The application cache directory, falling back to a branded subfolder under the system temp dir.
pub fn cache_dir() -> PathBuf {
    CACHE_DIR.get().cloned().unwrap_or_else(|| {
        dirs::cache_dir()
            .unwrap_or_else(std::env::temp_dir)
            .join(DIR)
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn desktop_paths_match_branded_dirs() {
        assert_eq!(data_dir(), dirs::data_local_dir().map(|d| d.join(DIR)));
        assert_eq!(
            data_dir_or_temp(),
            dirs::data_local_dir()
                .unwrap_or_else(std::env::temp_dir)
                .join(DIR)
        );
        assert_eq!(
            cache_dir(),
            dirs::cache_dir()
                .unwrap_or_else(std::env::temp_dir)
                .join(DIR)
        );
        assert_eq!(private_root(), dirs::data_local_dir());
    }
}
