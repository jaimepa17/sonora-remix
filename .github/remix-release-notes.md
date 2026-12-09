# Sonora Remix v0.53.0-remix.1

The first public release of Sonora Remix, based on [Sonora v0.53.0](https://github.com/sonorahq/sonora/releases/tag/v0.53.0).

Sonora Remix treats Spotify, YouTube Music and local files as **sources of one library**, not as separate profiles. The Local profile is the hub where they meet.

## Highlights

- **Local hub:** Home, Songs, Albums, Artists and Playlists gathered from every connected source.
- **One Home, one Recent, one Search:** recommendations, listening history and search results are merged and badged with the source of each song.
- **Mixed playlists:** a playlist can hold songs from Spotify, YouTube Music and local files. Each track plays through the account or folder that owns it.
- **Source column:** every song list names the source next to the album, including old rows that predate the feature.
- **Curated local files:** add folders or individual files. Only those are indexed, the index is cached, and opening the app no longer walks the disk.
- **Spotify DJ:** Spotify's DJ plays with its voice between songs, with a player-bar button to ask for another section. Ported from [sonorahq/sonora#2170](https://github.com/sonorahq/sonora/pull/2170) by [u0f](https://github.com/u0f).
- **YouTube Music session notice:** if a stored session expires, the app says so and offers a way to sign in again.
- **No upstream install ping:** the fork sends no usage data to Sonora's stats server.

## Windows

Choose one:

- **Installer (recommended):** download `Sonora-Remix-Setup-0.53.0-remix.1.exe` and run it. It installs for the current user, adds shortcuts and lists Sonora Remix in Windows' "Open with" menu. No administrator rights are required.
- **Portable:** download `sonora-remix-v0.53.0-remix.1-windows-x64.zip`, unzip it anywhere and run `sonora-remix.exe`.

Both builds need Windows 10 or 11 with WebView2. Spotify playback requires Spotify Premium. Data and settings stay in `%LOCALAPPDATA%\sonora-remix` and `%APPDATA%\sonora-remix`; the build does not touch Sonora's data. Each `.sha256` file beside an asset is its SHA-256 checksum.

> The Windows builds are unsigned, so SmartScreen may warn about an unknown publisher. Choose **More info → Run anyway** if you trust the build and the checksum published with it.

## Known limitations

- Album, artist and provider-playlist **detail pages** are not source-aware yet. They can be played from the Local hub, but opening their full page still follows the active profile.
- Search gathers **songs** from every source. Provider albums, artists and playlists in search come next.
- This is an experimental fork. Expect rough edges and breaking changes.

## Credits and license

- [Sonora](https://github.com/sonorahq/sonora) and its contributors for the original app, provider crates and design system.
- [u0f](https://github.com/u0f) for the Spotify DJ implementation.
- Sonora Remix is free software under the GNU GPL v3 or later. See `LICENSE` in the archive and `COPYING` in the repository.
