# AGENTS.md — Sonora Remix Android (Local PC + ADB Debugging)

> Notas de la sesión actual: [`DEBUGGING.md`](DEBUGGING.md). Licencias del runtime Soloist: [`SOLOIST_THIRD_PARTY.md`](SOLOIST_THIRD_PARTY.md).

## Contexto del entorno
- Proyecto: monorepo Rust + Kotlin/Jetpack Compose (`crates/android-core` + `android/`).
- Dispositivo de pruebas conectado por USB/Wi-Fi ADB (ej. Samsung SM-S936B `R5CY51WZ2ZV`, `arm64-v8a`, Android API 36).
- Emulador AVD `medium_phone` (`emulator-5554`, API 36, `x86_64`, Play Store) para iterar sin ocupar el teléfono.
- **Regla de oro:** nunca lanzar un release ni tocar `.github/workflows/` mientras se depura un bug. Compilar siempre con `--platform 26` (por `libaaudio.so`) y verificar que `cargo check -p sonora` (escritorio) siga limpio.

## Mapa rápido de archivos Android
- `crates/android-core/src/runtime.rs`: `SonoraCore`, `restore_sessions` independiente (`tokio::join!`), `sign_in_*`, `PlaybackActor`, `soloist_*`, `PlaybackEvent`.
- `crates/android-core/src/android_init.rs`: JNI bootstrap (`ndk_context`, `logs::install()`).
- `crates/android-core/src/logs.rs`: logger `RingLogger` (tag `SonoraCore` en logcat + buffer circular en memoria), `redact_url_queries` y panic hook.
- `crates/net/src/{android_dns.rs,tls.rs,lib.rs}`: `Ipv4FirstResolver`, `net::connect_tcp`, TLS con `webpki-roots` en Android y `preconfigure_http1` para HTTP/1.1 / WebSockets.
- `crates/soloist/src/{lib.rs,binary.rs,daemon.rs}`: soporte de Spotify Soloist oficial en `("android", "aarch64")` vía `configure_android(...)`.
- `android/app/src/soloist/jniLibs/arm64-v8a/`: runtime `libsq*.so` (`glibc 2.41` + `libsqlaunch.so` + `libsqpulse.so` + `seccomp`, patrón `Lelonio/Square`) empaquetado con `useLegacyPackaging = true`.
- `android/app/src/main/kotlin/io/github/jaimepa17/sonoraremix/SonoraApplication.kt`: `SingletonImageLoader.Factory` (Coil 3) con `Ipv4FirstDns`.
- `android/app/src/main/kotlin/io/github/jaimepa17/sonoraremix/core/SonoraCoreHolder.kt`: singleton del proceso que inicializa `SoloistRuntime` + `SoloistAudio`, `SonoraCore` y `restoreSessions()`.
- `android/app/src/main/kotlin/io/github/jaimepa17/sonoraremix/playback/{SoloistRuntime.kt,SoloistAudio.kt,SonoraMediaService.kt}`: entorno `glibc`/`memfd`/FIFO de Soloist, `AudioTrack` para frames `SQPC`, y `MediaLibraryService` (Media3).
- `android/app/src/main/kotlin/io/github/jaimepa17/sonoraremix/auth/PoTokenMinter.kt`: WebView offscreen para PO tokens de YouTube (con auto-release tras 5 min inactivo).
- `android/app/src/main/kotlin/io/github/jaimepa17/sonoraremix/ui/SonoraViewModel.kt`: estado UI, navegación, actualización, logs y acciones de Soloist.
- `android/app/src/main/kotlin/io/github/jaimepa17/sonoraremix/ui/screens/`: Compose UI (`HubScreen`, `SearchScreen`, `LibraryScreen`, `DetailScreen`, `NowPlayingSheet`, `SettingsScreen`, `LogsSheet`).

## Decisiones de arquitectura y alternativas ya evaluadas
1. **TLS y DNS en Android:**
   - **No usar `rustls-platform-verifier` en Android:** descarga/parsea CRLs en el heap Java y provoca `OutOfMemoryError` bajo carga. `crates/net/src/tls.rs` usa `webpki-roots` en Android (escritorio mantiene el verificador del sistema).
   - **DNS dual-stack IPv4-primero:** en redes móviles con IMS IPv6 (`rmnet_data`), `getaddrinfo` con `AI_ADDRCONFIG` puede devolver `EAI_NODATA`. `crates/net/src/android_dns.rs` (`Ipv4FirstResolver` + `net::connect_tcp`) resuelve `AF_INET` primero y cae a `AF_UNSPEC` preservando `flowinfo`/`scope_id`.
   - **Nota `ytmusic-rs`:** la dependencia externa `ytmusic-rs` construye su propio `reqwest::Client` sin `Ipv4FirstResolver`; en LTE dual-stack puede sufrir `EAI_NODATA` puntual en `googlevideo.com` hasta añadir hook en upstream.
2. **Spotify OAuth:**
   - Custom Tabs devuelve HTML con deep link `sonoraremix://auth/spotify` hacia `MainActivity` (`singleTask` + `onNewIntent`).
   - `bind_callback()` en `crates/spotifyapis/src/auth.rs` despierta listeners previos en `127.0.0.1:8989` ante `AddrInUse`, `Account::cancel_login` llama a `release()`, y `spotify_login_gen` evita colisiones entre intentos cancelados y nuevos.
3. **Reproducción de Spotify (Access Point + Soloist oficial):**
   - **Access Point:** `crates/spotifyapis/src/access_point.rs` fija `"android" | "linux" => Os::Linux` junto con `Platform::LinuxArm` (no usar `Platform::AndroidArm`, provoca `TryAnotherAP` en ARM64).
   - **Alternativa descartada (`MediaDrm` / `ExoPlayer`):** probada y revertida. `TrackV4` en `extended_metadata` no incluye streams Widevine MP4 (`Spotify has no Widevine MP4 stream for this track`) y el endpoint Widevine rechaza clientes OAuth de terceros. **No reintentar.**
   - **Solución adoptada (patrón `Lelonio/Square`):** **Spotify Soloist oficial (`arm64-v8a`)** ejecutado mediante `libsqlaunch.so` + `libsqld.so` + `libsqpulse.so` (`SQUARE_PCM_FIFO`) hacia `SoloistAudio.kt` (`AudioTrack`), configurable desde **Ajustes → Spotify Soloist (reproductor oficial)** con emparejamiento automático vía `api.pairing_code`.
4. **Rendimiento y UX:**
   - Ticks de posición a `1000 ms` por callback ligero `on_position_changed(pos, dur)` (sin clonar la cola por JNI) y progreso/letras aislados en composables dedicados (`SonoraAppRoot.kt`, `NowPlayingSheet.kt`).
   - Intros habladas del DJ excluidas de `load_lyrics` (`400 Bad Request`) y de `recent_plays` (incluyendo limpieza de filas viejas en SQLite); `PlayerCmd::Next` respeta `Repeat::One`.

## Ciclo rápido de compilación e instalación (solo `arm64-v8a`)

```bash
# 1. Compilar libsonora_android_core.so + bindings UniFFI (Linux/macOS; en Windows usar cargo ndk --platform 26)
./scripts/build-android-core.sh --abis "arm64-v8a"

# 2. Compilar e instalar el APK debug en el S25+
cd android
./gradlew testDebugUnitTest :app:assembleDebug
adb -s R5CY51WZ2ZV install -r app/build/outputs/apk/debug/app-debug.apk
```

En Windows (host actual): añadir WinLibs al `PATH`, definir `CARGO_TARGET_X86_64_PC_WINDOWS_GNU_LINKER`, `LIBCLANG_PATH`, `ANDROID_HOME`, `ANDROID_NDK_HOME`, `JAVA_HOME`, y ejecutar `cargo ndk -t arm64-v8a -t x86_64 --platform 26 -o android/app/src/main/jniLibs build -p sonora_android_core --release`.

## Comandos de depuración por ADB

```bash
# Ver logs en tiempo real de Rust, Soloist, crashes, Media3 y audio
adb -s R5CY51WZ2ZV logcat -v time SonoraCore:V SoloistAudio:V SoloistRuntime:V AndroidRuntime:E AAudio:W *:S

# Inspeccionar archivos persistidos en debug build
adb -s R5CY51WZ2ZV shell run-as io.github.jaimepa17.sonoraremix ls -la files/sonora/accounts/
```

## Verificación antes de hacer commit/push

```bash
cargo fmt --all --check
cargo clippy -p spotifyapis -p soloist -p spotify -p sonora_android_core --all-targets -- -D warnings -A clippy::missing-const-for-thread-local
cargo test -p spotifyapis -p soloist -p sonora_android_core
cargo check -p sonora
cd android && ./gradlew testDebugUnitTest :app:assembleDebug
```
