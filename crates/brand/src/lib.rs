//! The name and folders this fork runs under.
//!
//! Sonora Remix is a fork that adds playlists spanning several sources and a Local hub that
//! gathers them. It keeps its own data, cache, settings, credentials and instance socket, so the
//! installed Sonora and this one can be opened side by side without either reading the other's
//! library.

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
