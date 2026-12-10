# Android debugging notes

Status: work in progress, 2026-12-10. Branch: `android/debug-session`.

This branch exists only to debug the native Android app. Do not cut a release, push a tag, or
change `.github/workflows/` from here. Test everything on the emulator first; use a physical
phone only when the issue needs real audio, real Google/Spotify auth, Bluetooth, or OEM
background behavior.

## Devices and target

| Role | Model | Android | ABI | Notes |
| --- | --- | --- | --- | --- |
| Primary phone | Galaxy S25+ (SM-S936B) | 16 / API 36 | arm64-v8a | Release 0.1.3 installed. The user may be using it for calls; do not touch it unless asked. |
| Spare phone | Galaxy Note10+ 5G (SM-N976U) | 12 / API 31 | arm64-v8a | Not used in this session yet. |
| Emulator | AVD `medium_phone` | 36 | x86_64 | Play Store image, created with Android CLI. Preferred target while the phone is busy. |

When more than one device is connected, always pass the emulator explicitly:

```powershell
adb -s emulator-5554 ...
android layout --device emulator-5554
```

Never let an `adb` or `android` command auto-select the phone while the user is using it.

## Host toolchain

Installed on 2026-12-10:

- Android CLI `1.1.17123800` from WinGet (`Google.AndroidCLI`).
- Official Android skills installed for the agent (`android init`): `android-cli`,
  `android-profiler`, `anr-audit-and-fix`, `testing-setup`, `android-jni-security`.
- JDK 21 (Eclipse Temurin).
- Android SDK at `%LOCALAPPDATA%\Android\Sdk`:
  - `platform-tools` 37.0.3
  - `platforms/android-36`
  - `build-tools/36.0.0`
  - `ndk/28.2.13676358`
  - `emulator` 37.3.10
  - `system-images/android-36/google_apis_playstore/x86_64`
- AVD `medium_phone` (API 36, x86_64, Play Store).
- Rust 1.100.0 host `x86_64-pc-windows-gnu`, Android targets
  `aarch64-linux-android` and `x86_64-linux-android`.
- `cargo-ndk` 4.1.2 (prebuilt MSVC binary in `%USERPROFILE%\.cargo\bin`).
- WinLibs GCC 16.2.0 used as the host GNU linker.
- `libclang` 18.1.1 via `pip install --user libclang`, under
  `%APPDATA%\Python\Python314\site-packages\clang\native`. The Windows NDK does not ship it.
- `android/local.properties` is local and ignored; it points Gradle at the SDK.

### Project-local Android skills

OpenCode discovers project skills from `.opencode/skills/` at the repository root. The curated
official set was copied from [`android/skills`](https://github.com/android/skills) at commit
`3b5552a`:

- `android-cli`
- `android-profiler`
- `anr-audit-and-fix`
- `testing-setup`
- `android-jni-security`
- `android-permissions-security`
- `jetpack-compose-performance`

The Apache-2.0 license is kept at `.opencode/skills/android-skills-LICENSE.txt` and the source,
update procedure and rationale are in `.opencode/skills/README.md`. `opencode.jsonc` also lists
the directory explicitly for sessions opened at the repository root.

OpenCode may need a config reload (or a server restart) to discover skill files added after the
session started. Once registered, the skill tool reports the project path, for example:

```text
Base directory for this skill: ...\sonora\.opencode\skills\android-permissions-security
```

There is no official Google MCP server dedicated to Android app debugging. Android Studio
supports MCP as a host for external servers, but does not expose its device/debugger tools as an
MCP server. The official agent-first path remains Android CLI plus these skills; no third-party
ADB MCP is installed.

### libclang

The Windows NDK package does not ship `libclang.dll`, and `bindgen` in `rquickjs-sys` needs it.

The lightweight option used here is the PyPI wheel:

```powershell
pip install --user libclang
# DLL: %APPDATA%\Python\Python314\site-packages\clang\native\libclang.dll
$env:LIBCLANG_PATH = "$env:APPDATA\Python\Python314\site-packages\clang\native"
```

If the wheel is not enough, install LLVM and point `LIBCLANG_PATH` at its `bin` directory:

```powershell
winget install --id LLVM.LLVM --exact --silent
# Usually: C:\Program Files\LLVM\bin\libclang.dll
```

## Build a debuggable APK

The published APK only contains `libsonora_android_core.so` for `arm64-v8a` and
`armeabi-v7a`. The x86_64 emulator therefore needs a local debug build with an x86_64 core.

From Git Bash, with the SDK, NDK, LLVM, and WinLibs GCC available:

```bash
export ANDROID_HOME="$LOCALAPPDATA/Android/Sdk"
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/28.2.13676358"
export LIBCLANG_PATH="/c/Users/jaime_luna/AppData/Roaming/Python/Python314/site-packages/clang/native"
export WINLIBS="/c/Users/jaime_luna/AppData/Local/Microsoft/WinGet/Packages/BrechtSanders.WinLibs.POSIX.UCRT_Microsoft.Winget.Source_8wekyb3d8bbwe/mingw64/bin"
export CARGO_TARGET_X86_64_PC_WINDOWS_GNU_LINKER="$WINLIBS/x86_64-w64-mingw32-gcc.exe"
export PATH="$WINLIBS:$PATH"

./scripts/build-android-core.sh --abis "arm64-v8a x86_64"
```

Do not let the LLVM-MinGW `x86_64-w64-mingw32-gcc` come first: it ships compiler-rt instead of
`libgcc`, and the Windows GNU host link fails with `unable to find library -lgcc_eh`. WinLibs is
the host linker.

Then build the debug APK:

```powershell
cd android
$env:JAVA_HOME = "C:\Program Files\Eclipse Adoptium\jdk-21.0.13.10002-hotspot"
.\gradlew.bat :app:assembleDebug --no-configuration-cache
```

Output: `android/app/build/outputs/apk/debug/app-debug.apk`.

The native build has succeeded with both `arm64-v8a` and `x86_64` libraries and generated the
UniFFI Kotlin bindings. The only warning is that `ktlint` is not installed, which affects
formatting only; the generated file compiles without it.

If Gradle cannot resolve `maven-central.storage-download.googleapis.com`, retry: that mirror's
DNS can be transient on the campus Wi-Fi, and `mavenCentral()` is already configured as the next
repository. Add `--no-configuration-cache` if AGP 9 reports a configuration-cache serialization
error; it is a local build workaround, not a release change.

Install on the emulator only:

```powershell
adb -s emulator-5554 install -r android/app/build/outputs/apk/debug/app-debug.apk
adb -s emulator-5554 shell monkey -p io.github.jaimepa17.sonoraremix -c android.intent.category.LAUNCHER 1
```

The debug APK is debuggable, so `run-as` works for app-private data:

```powershell
adb -s emulator-5554 shell run-as io.github.jaimepa17.sonoraremix ls
```

## Emulator workflow

Current status: `medium_phone` booted as `emulator-5554` on 2026-12-10. API 36, x86_64,
Play Store image, setup complete. `ping accounts.spotify.com` resolves, but ICMP is dropped;
test TCP/HTTP instead of ICMP.

`android emulator start` waits for the boot, and a shell timeout can kill QEMU with it. In agent
sessions, start the emulator detached instead:

```powershell
$emu = "$env:LOCALAPPDATA\Android\Sdk\emulator\emulator.exe"
Start-Process -FilePath $emu `
  -ArgumentList @('-avd','medium_phone','-no-window','-no-boot-anim','-gpu','swiftshader_indirect','-no-snapshot') `
  -WindowStyle Hidden
```

```powershell
# List and start
android emulator list --long
android emulator start --cold --headless medium_phone

# GUI mirror/control (opens a desktop window; works for AVDs and physical phones)
android device hub --device medium_phone

# Inspect and drive
android layout --device emulator-5554
android screen capture --device emulator-5554 -o emulator.png
adb -s emulator-5554 shell input tap X Y
adb -s emulator-5554 shell input swipe X1 Y1 X2 Y2 500
```

`android layout` does not expose text inside a WebView (Spotify/Google login). Use
`android screen capture` and read the image for those screens.

## Debug loop

```powershell
# Dart logs
adb -s emulator-5554 logcat -c
adb -s emulator-5554 logcat -v threadtime -s SonoraCore:V AndroidRuntime:E libc:F

# Media session, notifications and service
adb -s emulator-5554 shell dumpsys media_session
adb -s emulator-5554 shell dumpsys notification --noredact
adb -s emulator-5554 shell dumpsys activity services io.github.jaimepa17.sonoraremix

# Restart cleanly
adb -s emulator-5554 shell am force-stop io.github.jaimepa17.sonoraremix
adb -s emulator-5554 shell monkey -p io.github.jaimepa17.sonoraremix -c android.intent.category.LAUNCHER 1

# Native crash symbols (debug build)
ndk-stack -sym android/app/src/main/jniLibs/x86_64 -dump crash.txt

# Performance
android profiler systemtrace --device emulator-5554
android profiler heapdump --device emulator-5554
```

## Findings

### 0. Emulator network baseline

- The x86_64 Rust helper run as the emulator shell user resolves
  `accounts.spotify.com` to eight addresses and opens TCP 443 successfully.
- `ping` resolves too; ICMP is dropped, so use the helper/TCP for network checks.
- This is the control case for the app-UID tests.

### 1. Spotify is blocked on the university Wi-Fi

- On `WIFI/UNANLEON`, Chrome opens `accounts.spotify.com` and gets
  `ERR_CONNECTION_RESET`.
- On Tigo mobile data, the Spotify authorization page loads and shows the account picker.
- The PC reaches `accounts.spotify.com` with curl, so this is the phone's Wi-Fi network, not the
  app.
- Do not chase this as an app bug. Use mobile data or another network for auth tests.

### 2. OAuth callback arrives, but the Rust token exchange cannot resolve DNS

Flow observed:

1. The app opens `https://accounts.spotify.com/authorize` with redirect
   `http://127.0.0.1:8989/login`.
2. The browser reaches the callback and the app answers `HTTP 400`.
3. The app returns to Settings with:

   ```text
   Error
   the provider could not be reached: cannot reach Spotify Accounts:
   error sending request: client error (Connect):
   dns error: error resolving DNS: failed to lookup address information:
   No address associated with hostname
   ```

Evidence gathered:

- The system resolver works on the phone: `ping accounts.spotify.com` resolves and replies.
- A C `getaddrinfo(host, "0")` helper works as the shell user.
- A minimal Rust `ToSocketAddrs` binary works as the shell user and opens a TCP connection to
  port 443.
- `ip route get 199.232.95.42 uid 10425` uses `rmnet_data0`, table 1030, source
  `10.122.35.247`; routing is correct.
- The app has `INTERNET` and `ACCESS_NETWORK_STATE` granted.
- The published app is not debuggable (`run-as` fails).
- On the emulator, the debug app's UID resolves DNS and pings Spotify successfully:
  `run-as ... /system/bin/ping -c 1 accounts.spotify.com`. Executing a custom binary from
  `/data/local/tmp` is denied by SELinux, but the system `ping` proves app-UID DNS works there.
- On the emulator, the Rust client also restored the injected Spotify session; the next failure
  was the hub OOM below, not DNS.

The phone failure is therefore specific to the phone/native context or its network, not DNS in
general. The debug build and `run-as` are the tools to compare the phone UID against the emulator.

### 3. Signed-in Spotify hub exhausts the Java heap

With the desktop Spotify refresh token injected into the debug app, the app stayed on the splash
screen and looped in GC until:

```text
java.lang.OutOfMemoryError: Failed to allocate a 96 byte allocation ...
  at io.github.jaimepa17.sonoraremix.ui.SonoraViewModel$refreshHub$1.invokeSuspend(SonoraViewModel.kt:295)
```

Without the token the onboarding screen renders normally. `HubSectionDto` only carries the home
`shelves`; the Android `load_hub` was still calling `hub::load_source_library`, which fetches the
entire saved library (tracks, albums, artists, playlists) for nothing. A large account fills the
small Android heap while the UI builds the hub.

Fix applied on this branch:

- `load_hub` now calls only `hub::load_source_home_page` for Spotify and YouTube.
- `hub_home_section` caps the result at `HUB_SHELF_LIMIT` (15) shelves and `SHELF_LIMIT` (20)
  tracks/playlists per shelf.
- The full library stays in the separate Library tabs, which load on demand.

### 3b. The Spotify “TLS verifier” failure was an OutOfMemoryError

After injecting a fresh token on 2026-12-10 Spotify signed in as `jaimeparedes2000`, but every
Spotify request failed with:

```text
rustls_platform_verifier::verification::android: failed to verify TLS certificate:
unexpected error: failed to call native verifier: Error
```

A temporary Kotlin probe performed a real TLS handshake and called
`org.rustls.platformverifier.CertificateVerifier.verifyCertificateChain` directly. It returned a
normal `VerificationResult` (`code=6`, `InvalidExtension`, expected because the probe passed an
empty EKU list), so the AAR, class, method signature and JNI bootstrap are correct.

The verifier's `Error` type hides the JNI exception, but it calls `exception_describe()` first.
The full logcat `System.err` block showed:

```text
java.lang.OutOfMemoryError: Failed to allocate a 32 byte allocation ...
  at sun.security.util.DerInputBuffer.getBigInteger(DerInputBuffer.java:170)
  ...
  at org.rustls.platformverifier.CertificateVerifier.verifyCertificateChain(SourceFile:1202)
  at uniffi.sonora_android_core.UniffiLib.uniffi_sonora_android_core_fn_method_sonoracore_restore_sessions(Native Method)
```

The Java heap was at 191/192 MB while `restore_sessions` validated Spotify; the verifier's
revocation check (CRL parsing) was only the allocation that crossed the limit. The real cause was
the home feed: `YouTubeClient::home()` drains up to 8 continuation pages and returns the cumulative
`HomeFeed`, and `load_hub` truncated it to 15 shelves × 20 items only afterwards. Two overlapping
hub refreshes (session-ready plus the provider flow) made the spike worse and the app later died
with `OutOfMemoryError` while Compose recomposed.

The hub fix alone was not enough: a single Spotify handshake still downloaded and parsed CRLs in
Java, and the verifier itself exhausted the 192 MB heap. The platform verifier is therefore not
used on Android any more.

Fix applied:

- `crates/net/src/tls.rs` builds the Android verifier from the compiled-in Mozilla roots
  (`webpki-roots`), using `rustls::client::WebPkiServerVerifier`. Desktop keeps
  `rustls-platform-verifier` and the system trust store. This removes the JNI verifier and its
  per-handshake CRL fetch from the Android path.
- The setup lives in a leaf `net` crate so every client the Android core links can take it:
  `spotifyapis`, `sound` streams, `soloist` downloads, YouTube cast and short-link following.
  Reqwest 0.13 otherwise installs `rustls-platform-verifier` on any builder that does not receive
  a preconfigured TLS config.
- YouTube now uses `hub::load_source_home_page`, which calls `api.home_paged()` and keeps only the
  opening page. Dropping the receiver stops the producer at its next page, so YouTube no longer
  walks the whole feed. Spotify keeps the full `hub::load_source_home` because Made For You, and
  with it the DJ, arrives after the opening page; the desktop hub keeps the full read too.
- `SonoraViewModel.refreshHub` cancels the previous job and waits 250 ms, coalescing the burst of
  refreshes after a restored session.
- `sessionReadyEvents` no longer calls `refreshAll()`; the provider flow owns hub/library reloads,
  while the session signal only refreshes local recent/mixed lists.

### 4. Cancel does not reset the Spotify state

`crates/android-core/src/runtime.rs`:

```rust
pub fn cancel_spotify_sign_in(&self) {
    self.spotify.abandon();
}
```

It cancels the pending browser attempt but does not update `spotify_status` or notify
`on_providers_changed`. The Settings screen can remain on “Iniciando sesión…” after Cancel.

Fix applied: set the status back to `SignedOut`, notify the listener, refresh the provider, and
treat a `SignInFailure(Cancelled)` result as `SignedOut` instead of `Error`.

### 5. Release ABI gap

The published APK has `libsonora_android_core.so` only for `arm64-v8a` and `armeabi-v7a`.
The x86_64 emulator needs a local core build. This is why the emulator uses a debug APK, not the
release APK.

### 6. Desktop credentials are available, but are a last resort

The desktop app stores plain JSON under its local data folder:

```text
%LOCALAPPDATA%\sonora-remix\accounts\spotify\spotify-oauth.json
%LOCALAPPDATA%\sonora-remix\accounts\youtube\credentials.json
%LOCALAPPDATA%\sonora-remix\accounts\youtube\cookies.json
```

- Spotify: `client_id`, `username`, `refresh_token`.
- YouTube: cookie blob plus the rotating cookie store.

The Android core uses the same `accounts/<provider>/` layout under
`files/sonora/accounts/` (the data dir passed by `SonoraCoreHolder` is `files/sonora`). The
release APK is not debuggable, so credentials can only be injected into a debug build with
`run-as`.

Rules for this work:

- Never print, commit, or paste token values into logs or the repo.
- Copy only into a temp folder outside the repo, and delete it after use.
- The `vault/spotify` and `vault/youtube` folders are cached audio tracks, not credentials.
- Copying a rotating YouTube cookie jar to a second client can invalidate the other session.
- Prefer the normal browser login once the DNS issue is fixed.

### 7. Premium Spotify account is denied native audio keys

After the TLS and hub fixes, Spotify signs in and the hub renders: the account is **Premium
Familiar** (checked on Spotify's account page), the token carries the `streaming` scope, and the
Java heap stays around 18 MB with no OOM.

Playback still stops after the head file (about six seconds). The app log shows:

```text
spotify: asking the access point for an audio key
spotify: the access point refused an audio key with code Some(1)
playback: cannot load 69kOkLUCkxIZYexIgSG8rq: Spotify denied the audio key
```

The access-point login succeeds and the refusal is the per-track code 1 (`Denied`). It survives a
fresh OAuth token and token rotation, so it is not scopes, TLS or the hub. Sending `Os::Android` in
the access-point login instead of `Os::Unknown` did not change it on the x86_64 emulator, so this
may still be an emulator/platform limitation; verify on the arm64 phone before changing the native
player. The app writes an empty `files/sonora/accounts/spotify/soloist/denied` marker and reports
the generic "account sign-in is required to stream this track". The desktop app's Soloist path is
not available on this x86_64 Android build, so there is no fallback player.

Next step is a product decision: either obtain the reusable access-point credential / Soloist path
on Android, or show a specific "Spotify playback is unavailable in this build" message instead of
a sign-in error. Login, browsing, search, the hub and the DJ detail are unaffected.

### 8. Spotify DJ chain repeats its first page

Tapping the DJ card failed with `cannot resolve the Spotify DJ: Spotify repeated a context page`.
Spotify closes the DJ chain by pointing the last page back at one already read; the resolver
treated that as an error. It now stops the chain and uses the rows already loaded. Verified on the
emulator after the rebuild: the DJ detail opens with **60 canciones** and its track list. Playback
still depends on the audio-key limitation above.

### 9. Service, notification and MediaSession

With a Spotify track selected, the media session reached `PLAYING`, the Media3 notification showed
title, artist and the three transport actions, and `SonoraMediaService` stayed foreground in the
background. The notification belongs to the media service (`isForeground=true`,
`foregroundId=1001`). This part works.

## Work plan

- [x] Create the `android/debug-session` branch and document the setup/findings.
- [x] Install `libclang` (pip wheel) and start the native core build for `x86_64` and `arm64-v8a`.
- [x] Start `medium_phone`, verify boot (`emulator-5554`, API 36, x86_64).
- [x] Confirm emulator network baseline with the x86_64 Rust helper (DNS + TCP 443).
- [x] Install the official Android debugging skills project-locally and verify skill discovery/CLI.
- [x] Build/install the debug APK on the emulator and confirm the x86_64 core loads.
- [x] Test app-UID DNS on the emulator (`run-as /system/bin/ping` resolves); the phone DNS failure
      is not reproduced on the emulator yet.
- [ ] Fix the phone-specific native DNS failure once the phone is free.
- [x] Fix the signed-in hub OOM by loading only the home feed and bounding shelves/items.
- [x] Fix the remaining startup heap spike by loading only the first home page and coalescing
      hub refreshes; the Spotify TLS error was an OutOfMemoryError inside the verifier.
- [x] Use webpki roots on Android so certificate validation never downloads or parses CRLs in
      the Java heap; desktop keeps the platform verifier.
- [x] Fix `cancel_spotify_sign_in` state handling.
- [x] Restore Spotify on the emulator with a fresh token (Premium account, display name
      `Pataconconqueso`); the old PC token was invalidated by refresh-token rotation.
- [x] Verify Spotify login, hub, search, MediaSession, notification and foreground service on the
      emulator.
- [x] Fix the DJ repeated-page resolution; verified the DJ detail opens with 60 songs.
- [ ] Fix the native Spotify audio-key denial (access point code 1) or show a specific unsupported
      message; DJ playback depends on it. `Os::Android` alone did not change it on the emulator.
- [ ] Verify YouTube playback again after the `net` TLS change (the earlier test passed before it).
- [ ] Test local SAF playback and the remaining audio/Bluetooth/OEM behavior.
- [ ] Commit the fixes and record the results here.
- [ ] Validate auth/audio/Bluetooth/OEM behavior on the phone when it is free.

## Known emulator limits

- Google sign-in inside WebView may be blocked; Spotify may need Chrome/Play Store.
- Emulator audio does not represent real latency, Bluetooth, headset or speaker quality.
- Samsung background killing, Doze, and OEM notification behavior need the phone.
- The self-updater downloads an ARM release APK; it cannot be validated on x86_64.
