<div align="center">

# Sonora Remix

**A Sonora fork that treats Spotify, YouTube Music and local files as sources of one library, not as separate profiles.**

[Why this fork](#why-this-fork) · [What works](#what-works-today) · [Roadmap](#roadmap) · [Android](#a-native-android-app) · [Build](#building) · [Contributing](#contributing) · [License](#license)

</div>

> [!NOTE]
> Sonora Remix is an experimental, personal fork of [Sonora](https://github.com/sonorahq/sonora). It is not affiliated with or endorsed by the Sonora project, Spotify or YouTube. It is not a piracy tool and does not bypass subscriptions or DRM.

**Download:** the latest Windows portable build is on the [Releases](https://github.com/jaimepa17/sonora-remix/releases) page. Other platforms build from source.

## Why this fork

Sonora is built around profiles. You sign into one provider at a time, and that provider's library, home, search and queue become the app. For many listeners that is exactly the right model. It is not the model we want.

Our music is spread across services. A playlist may start with a song that only exists on YouTube, continue with one from Spotify, and end with a file on disk. Switching profiles to hear the next track breaks the listening experience, and a "Local" profile that only sees local files is not a hub — it is a silo.

Sonora Remix starts from a different premise:

- **Providers are sources, not destinations.** Spotify, YouTube Music and the music folder feed one library.
- **Local is the center.** The Local profile becomes the hub where every connected source is visible and playable, without switching accounts.
- **One Home, one Recent, one Search.** Recommendations, listening history and search results are gathered from every source and badged with where each song plays from.
- **Playlists can mix sources.** A single playlist can hold songs from any connected account or the music folder; each track plays through the source that owns it.
- **You choose what the folder scans.** Only the folders and files you add are indexed. Opening the app does not walk the disk.

The goal is not to replace Spotify or YouTube Music. It is to let them coexist in one native desktop player, with the local library as the place where they meet.

## What works today

| Area | Status |
| --- | --- |
| Local hub with Home, Songs, Albums, Artists and Playlists | Works across every connected source |
| Multi-source Home | Quick picks, recently played and shelves from each source |
| Multi-source Recent | One list, badged with the source of every play |
| Multi-source Search | Songs from every live source, named and played through that source |
| Mixed playlists | A playlist can hold tracks from Spotify, YouTube Music and local files |
| Per-track routing | Each song plays through its own account or the music folder |
| Source column | Every song list names the source next to the album |
| Local files | Add folders or individual files; the index is cached and opening the app does not rescan |
| Spotify DJ | Plays Spotify's DJ with its voice between songs and a button to ask for another section |
| YouTube Music | Sign-in by cookie, with a warning when a stored session expires |
| Native desktop UI | GPUI, no Electron or web wrapper |

### Known limitations

- Album, artist and provider-playlist **detail pages** still open through the active profile. Playing them from the Local hub works, but the full source-aware detail navigation is the next milestone.
- Search currently gathers **songs** from every source. Albums, artists and playlists from providers will follow with the source-aware pages.
- Provider-specific features that depend on the active account (some device and Connect flows) may still assume that account.
- The fork is experimental. Breaking changes and rough edges are expected.

## Design principles

1. **Native first.** The desktop app is Rust and GPUI. The future Android app should be native too, not a web wrapper.
2. **Local-first privacy.** No telemetry, no analytics. Credentials and cookies stay on the device, under the app's own data folders.
3. **One library.** A song is a song regardless of where it comes from. The source is metadata, not a mode the listener has to switch into.
4. **Provider-agnostic core.** The `music` and `logic` crates know nothing about GPUI or the desktop. That is what makes another client — including Android — possible without rewriting the provider rules.
5. **Open source.** GPLv3, like upstream Sonora. Improvements stay available to everyone.

## Architecture

The desktop app is a Cargo workspace:

```
sonora (binary, GPUI shell, assets, tray, window)
  views   screens, chrome, shared elements
  state   entities, async orchestration, playback
  logic   play order, station rules, lyrics ranking (no GPUI)
  music   provider traits, models, mixed-playlist feature traits
  engine  the playback engine
  sound   decoding, output, equalizer, spectrum
  spotify youtube apple tidal deezer subsonic jellyfin plex local
          one crate per provider
  router, ui, input, i18n, icons, storage, lyrics, scrobble, ...
```

Two details matter for the future:

- `music` holds the provider contracts and models, including the source a track plays from. It has no GPUI dependency.
- `logic` holds the rules both apps share. It was deliberately kept free of UI and desktop assumptions.

The Android app would reuse those crates through a Rust core, while its UI and platform integration are native Android.

## Roadmap

### Now

- Source-aware detail pages for albums, artists and provider playlists.
- Album and artist results in multi-source search.
- Better merging of the same song across sources, without duplicates in Home, Recent and Search.
- Library management for sources: show, hide, reorder and choose which provider feeds the hub.

### Next

- Mixed playlists that stay live: a provider playlist inside a mixed playlist, not only a snapshot.
- Unified likes and favorites across sources.
- Optional sync between desktop and Android through [Sonora Sessions](https://github.com/sonorahq/sonora-sessions).
- More providers in the Local hub: Apple Music, Tidal, Deezer and self-hosted servers.

### Later

- A native Android app (see below).
- Android Auto, background playback and offline downloads.
- Shared playlists and listening sessions across devices.

## A native Android app

The native Android app MVP now lives in this repository under [`android/`](android/) backed by [`crates/android-core/`](crates/android-core/), with dedicated Android-only releases triggered by `android-v*` tags.

### Why native

- GPUI is a desktop UI framework. It does not target Android, and a web wrapper would lose background playback, media notifications, Android Auto, battery efficiency and the platform's file access.
- Android needs its own lifecycle, media session, storage permission model and playback service.
- The provider logic, however, is reusable. That is the point of keeping `music` and `logic` free of GPUI.

### Current architecture

- **UI:** Kotlin and Jetpack Compose, Material 3 (`android/`), with adaptive navigation (`NavigationBar` / `NavigationRail`), Hub, Search, Library, Detail pages, Settings, and a Now Playing sheet with queue and synced lyrics.
- **Core:** [`crates/android-core`](crates/android-core/) exposes `music`, `logic`, `sound`, `engine`, `spotify`, `youtube`, `local` and `lyric-sources` to Kotlin via UniFFI (`0.33`).
- **Playback:** Rust `engine`/`sound` (`cpal` AAudio) wrapped in Android Media3 `MediaLibraryService` + `SimpleBasePlayer`, with audio focus, ducking, noisy-disconnect handling, media notifications, 10-band EQ and loudness normalization.
- **Local files:** Storage Access Framework (`OpenDocumentTree` / `OpenMultipleDocuments`) + SQLite `SafStore`. Opening the app never scans storage automatically.
- **Credentials:** Android Keystore AES-256-GCM wrapping key for `music::vault::Vault`, Spotify PKCE via Chrome Custom Tabs, and YouTube Music WebView cookies + offscreen BotGuard PO token minter.

### Remaining milestones

1. **Full Android Auto browse & search:** expand the `MediaLibraryService` browse tree beyond Recents and Mixed Playlists.
2. **Sonora Sessions & sync:** optional sync between desktop and Android.
3. **Additional providers & DRM:** Tidal, Deezer, self-hosted servers, and Android MediaDrm path.

## Install

### Windows

Download the latest **installer** `Sonora-Remix-Setup-...exe` from [Releases](https://github.com/jaimepa17/sonora-remix/releases) and run it. It installs for the current user, adds Start Menu and desktop shortcuts, and lists Sonora Remix in Windows' "Open with" menu. No administrator rights are required.

If you prefer a portable copy, download `sonora-remix-...-windows-x64.zip` instead, unzip it anywhere and run `sonora-remix.exe`.

The Windows builds are unsigned, so SmartScreen may warn about an unknown publisher. Choose **More info → Run anyway** if you trust the build and the checksum published with it.

- Windows 10 or 11 with WebView2 (included in current Windows builds).
- Spotify playback requires Spotify Premium. YouTube Music uses the account you sign in with.
- Data and settings live in `%LOCALAPPDATA%\sonora-remix` and `%APPDATA%\sonora-remix`.
- It does not read or replace Sonora's library, sessions or settings. Both apps can be installed side by side.

### macOS and Linux

Build from source with the instructions below. The fork does not publish packaged builds for those platforms yet.

## Building

### Windows

Requirements:

- Rust stable (see `rust-toolchain.toml`).
- A MinGW GCC with `libgcc` for the GNU target. The helper script looks for WinLibs under WinGet; LLVM-MinGW alone is not enough.

```powershell
# Debug build and install into %LOCALAPPDATA%\Programs\Sonora Remix
.\scripts\install-remix.ps1

# Release build and install
.\scripts\install-remix.ps1 -Release
```

Or build directly:

```powershell
$env:CC = "x86_64-w64-mingw32-gcc"
$env:CXX = "x86_64-w64-mingw32-g++"
cargo build -p sonora --release
```

The portable release is `target\release\sonora-remix.exe` plus the MinGW runtime DLLs (`libgcc_s_seh-1.dll`, `libstdc++-6.dll`, `libwinpthread-1.dll`). The installer script copies them for you.

### macOS and Linux

The fork builds like upstream Sonora; see the [upstream documentation](https://sonorahq.org/docs) for the platform dependencies. No packaged Remix releases are provided for those platforms yet.

### Android

Requirements:

- Rust targets: `aarch64-linux-android`, `x86_64-linux-android` (and `armv7-linux-androideabi` for 32-bit ARM).
- Android SDK (API 36), NDK (`28.2.13676358`), Java 21, and `cargo-ndk`.

```sh
./scripts/build-android-core.sh
cd android && ./gradlew assembleDebug testDebugUnitTest
```

To publish an Android-only GitHub Release, push a tag matching `android-v*` (for example `android-v0.1.0`), which triggers [`.github/workflows/android-release.yml`](.github/workflows/android-release.yml).

Both release workflows also run on `sonoraremix` through [`.github/workflows/release-cache.yml`](.github/workflows/release-cache.yml), which saves the cargo target directories and the Gradle caches that the next tag restores. A tag can read the default branch's caches but never another tag's, so building only on tags would start every release cold.

### Checks

```sh
cargo test --workspace
cargo clippy --workspace --all-targets
```

## Contributing

Pull requests go against `sonoraremix`, the branch this fork builds from. Run `cargo fmt`,
`cargo test --workspace` and `cargo clippy --workspace --all-targets` before opening one, keep
commits in Conventional Commits form with no body, and add a line under `## [Unreleased]` in
[`CHANGELOG.md`](CHANGELOG.md) for anything someone using the app can observe. The rest of the
conventions, including the screenshot rule, the accessibility bar and the translation workflow, is
in [`.github/CONTRIBUTING.md`](.github/CONTRIBUTING.md).

How CI, the release caches and the tags work, what a release must contain for the Android app to
update itself, and how to build the Android core locally are documented in
[`docs/RELEASING.md`](docs/RELEASING.md).

## Privacy and data

- No telemetry or analytics are sent anywhere. The fork disables the upstream install-count ping, so no usage data leaves the app.
- Provider credentials, cookies, caches and settings live under the app's own folders:
  - Windows: `%LOCALAPPDATA%\sonora-remix` and `%APPDATA%\sonora-remix`
  - macOS/Linux: the usual `sonora-remix` data, cache and config folders
- The repository contains no accounts, cookies, logs, listening history or local paths. Do not commit those files.
- Logs can contain track and artist names. Review them before sharing.

## Project status

Sonora Remix is an experimental personal fork, based on Sonora v0.53.0. It is maintained on a best-effort basis. There is no official support, no update channel from upstream, and the data folders are deliberately separate from Sonora's. Issues and pull requests are welcome, especially around source-aware navigation, mixed playback and the Android core.

## Credits

- [Sonora](https://github.com/sonorahq/sonora) and its contributors, for the original app, the provider crates and the design system.
- [u0f](https://github.com/u0f) for the Spotify DJ implementation, ported from [sonorahq/sonora#2170](https://github.com/sonorahq/sonora/pull/2170).
- Every third-party library listed in [`docs/THIRD-PARTY.md`](docs/THIRD-PARTY.md).

## License

Sonora Remix is free software under the GNU General Public License, version 3 or later. See [`COPYING`](COPYING). The original Sonora copyright and license notices are preserved. If you distribute a build, you must also make the corresponding source available under the same license.

Sonora Remix is an unofficial client and is not affiliated with, endorsed by or sponsored by Spotify AB, Google or the Sonora project.

---

## En español

**Sonora Remix** es un fork experimental de Sonora para un caso de uso concreto: **tratar Spotify, YouTube Music y los archivos locales como fuentes de una sola biblioteca**, en lugar de perfiles separados.

La idea es sencilla: tu música no debería obligarte a cambiar de perfil. El perfil **Centro local** reúne todas las fuentes; Inicio, Recientes y Buscar mezclan sus resultados y cada canción se reproduce desde el proveedor al que pertenece. Las playlists pueden combinar canciones de cualquier fuente. Los archivos locales solo se indexan de las carpetas o archivos que tú agregas, y abrir la app no recorre el disco.

**Estado:** funciona en escritorio (Windows, macOS y Linux) y cuenta con un MVP nativo para Android (`android/` + `crates/android-core`) en Kotlin/Jetpack Compose con reproducción en segundo plano sobre Media3 + Rust AAudio, archivos locales vía SAF, Spotify, YouTube Music y playlists mixtas.

**Licencia:** GPLv3. Sonora Remix no está afiliado a Spotify, Google ni al proyecto Sonora original.
