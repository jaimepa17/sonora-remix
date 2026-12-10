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
export LIBCLANG_PATH="/c/Program Files/LLVM/bin"
export CARGO_TARGET_X86_64_PC_WINDOWS_GNU_LINKER="/c/.../WinLibs/mingw64/bin/x86_64-w64-mingw32-gcc.exe"
export PATH="/c/.../WinLibs/mingw64/bin:$PATH"

./scripts/build-android-core.sh --abis "arm64-v8a x86_64"
```

Then build the debug APK:

```powershell
cd android
$env:JAVA_HOME = "C:\Program Files\Eclipse Adoptium\jdk-21.0.13.10002-hotspot"
.\gradlew.bat :app:assembleDebug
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

The failure is therefore specific to the app/native context, not to DNS in general. The debug
build and `run-as` are needed to test `getaddrinfo`/`ping` as the app UID and to instrument the
reqwest client.

### 3. Cancel does not reset the Spotify state

`crates/android-core/src/runtime.rs`:

```rust
pub fn cancel_spotify_sign_in(&self) {
    self.spotify.abandon();
}
```

It cancels the pending browser attempt but does not update `spotify_status` or notify
`on_providers_changed`. The Settings screen can remain on “Iniciando sesión…” after Cancel.

Fix: set the status back to `SignedOut` (or an explicit cancelled error), notify the listener,
and refresh the provider, matching the other sign-in error paths.

### 4. Release ABI gap

The published APK has `libsonora_android_core.so` only for `arm64-v8a` and `armeabi-v7a`.
The x86_64 emulator needs a local core build. This is why the emulator uses a debug APK, not the
release APK.

### 5. Desktop credentials are available, but are a last resort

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

## Work plan

- [x] Create the `android/debug-session` branch and document the setup/findings.
- [x] Install `libclang` (pip wheel) and start the native core build for `x86_64` and `arm64-v8a`.
- [x] Start `medium_phone`, verify boot (`emulator-5554`, API 36, x86_64).
- [x] Confirm emulator network baseline with the x86_64 Rust helper (DNS + TCP 443).
- [x] Install the official Android debugging skills project-locally and verify skill discovery/CLI.
- [ ] Build/install the debug APK on the emulator and confirm the core loads.
- [ ] Reproduce the Rust DNS failure on the emulator; test `run-as ping` and a Rust DNS helper as
      the app UID.
- [ ] Fix the native DNS resolution (likely process/network binding or a custom reqwest resolver).
- [ ] Fix `cancel_spotify_sign_in` state handling.
- [ ] Test Spotify login on the emulator; then YouTube WebView/cookie login.
- [ ] Test service, notifications, MediaSession, local playback and DJ on the emulator.
- [ ] Commit the fixes and record the results here.
- [ ] Validate auth/audio/Bluetooth/OEM behavior on the phone when it is free.

## Known emulator limits

- Google sign-in inside WebView may be blocked; Spotify may need Chrome/Play Store.
- Emulator audio does not represent real latency, Bluetooth, headset or speaker quality.
- Samsung background killing, Doze, and OEM notification behavior need the phone.
- The self-updater downloads an ARM release APK; it cannot be validated on x86_64.
