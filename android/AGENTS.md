# AGENTS.md — Sonora Remix Android (Local PC + ADB Debugging)

> Notas de la sesión actual: [`DEBUGGING.md`](DEBUGGING.md).

## Contexto del entorno
- Proyecto: monorepo Rust + Kotlin/Jetpack Compose (`crates/android-core` + `android/`).
- Dispositivo de pruebas conectado por USB/Wi-Fi ADB (ej. Samsung SM-S936B, `arm64-v8a`, Android API 36).
- Emulador AVD `medium_phone` (`emulator-5554`, API 36, `x86_64`, Play Store) para iterar sin ocupar el teléfono.
- **Regla de oro:** nunca lanzar un release ni tocar `.github/workflows/` mientras se depura un bug. Mientras el teléfono esté en uso, compilar, instalar y verificar primero en `emulator-5554`; reservar el teléfono para validación real de auth/audio/Bluetooth/OEM.

## Mapa rápido de archivos Android
- `crates/android-core/src/runtime.rs`: `SonoraCore`, `restore_sessions`, `sign_in_*`, `PlaybackActor`, `load_track`, `ensure_engine`.
- `crates/android-core/src/android_init.rs`: JNI bootstrap (`ndk_context`, `rustls-platform-verifier`, `logs::install()`).
- `crates/android-core/src/logs.rs`: logger `RingLogger` (tag `SonoraCore` en logcat + buffer circular en memoria) y panic hook.
- `android/app/src/main/kotlin/io/github/jaimepa17/sonoraremix/core/SonoraCoreHolder.kt`: singleton del proceso que inicializa `SonoraCore` y lanza `restoreSessions()`.
- `android/app/src/main/kotlin/io/github/jaimepa17/sonoraremix/playback/SonoraMediaService.kt`: `MediaLibraryService` (Media3) y puente con `SonoraCoreHolder`.
- `android/app/src/main/kotlin/io/github/jaimepa17/sonoraremix/ui/SonoraViewModel.kt`: estado UI, navegación, actualización, logs.
- `android/app/src/main/kotlin/io/github/jaimepa17/sonoraremix/ui/screens/`: Compose UI (`HubScreen`, `SearchScreen`, `LibraryScreen`, `DetailScreen`, `NowPlayingSheet`, `SettingsScreen`, `LogsSheet`).

## Ciclo rápido de compilación e instalación (solo `arm64-v8a`)
Compilar solo `arm64-v8a` evita compilar `armeabi-v7a` y `x86_64` durante desarrollo:

```bash
# 1. Verificar que el teléfono está conectado
adb devices

# 2. Compilar libsonora_android_core.so (debug) + regenerar bindings UniFFI solo para arm64-v8a
./scripts/build-android-core.sh --abis "arm64-v8a"

# 3. Compilar e instalar el APK debug directo al teléfono
cd android
./gradlew installDebug --no-daemon

# 4. Abrir la app desde ADB
adb shell am start -n io.github.jaimepa17.sonoraremix/.MainActivity
```

Si solo cambiaste código Kotlin/Compose (sin tocar `crates/`), basta con:

```bash
cd android && ./gradlew installDebug --no-daemon
```

## Comandos de depuración por ADB

```bash
# Limpiar logcat antes de reproducir un fallo
adb logcat -c

# Ver logs en tiempo real de Rust (SonoraCore), crashes, Media3 y audio AAudio
adb logcat -v time SonoraCore:V AndroidRuntime:E MediaSession:V AAudio:W *:S

# Ver todo lo del proceso actual de la app
PID=$(adb shell pidof -s io.github.jaimepa17.sonoraremix)
adb logcat --pid="$PID" -v time

# Forzar cierre completo (matar app + servicio Media3) para probar arranque en frío
adb shell am force-stop io.github.jaimepa17.sonoraremix

# Inspeccionar archivos persistidos (credenciales, state.sqlite, cache.sqlite) en debug build
adb shell run-as io.github.jaimepa17.sonoraremix ls -la files/ cache/
adb shell run-as io.github.jaimepa17.sonoraremix ls -la files/accounts/ 2>/dev/null || true

# Copiar los logs o bases de datos a tu PC si hace falta inspeccionarlos
adb exec-out run-as io.github.jaimepa17.sonoraremix cat files/state.sqlite > /tmp/state.sqlite
```

## Qué revisar primero ante fallos de sesión o reproducción
1. **Sesiones que desaparecen o tardan al abrir:**
   - Revisar `SonoraCoreHolder.initialize` + `SonoraCore::restore_sessions` en `crates/android-core/src/runtime.rs`.
   - Restaurar Spotify y YouTube de forma **independiente** (sin bloquear uno al otro con `futures::join!`) y publicar cada proveedor en cuanto termine.
   - Distinguir errores transitorios de red de credenciales inválidas para no borrar/botar la sesión si el fallo fue temporal de red.
   - Verificar en `files/` con `adb shell run-as` si el archivo de credenciales de Spotify y YouTube se escribió y sobrevive tras `am force-stop`.
2. **Reproducción / audio:**
   - Confirmar en `logcat` qué `Factory` se usó (online vs offline) y si `AAudio` abrió sin errores.
   - En Linux, si `.cargo/config.toml` fuerza `-fuse-ld=mold` y `mold` no está en el PATH, usar `RUSTFLAGS=""` para comandos `cargo` de host.

## Verificación antes de hacer commit/push

```bash
cargo fmt --all --check
RUSTFLAGS="" cargo clippy -p sonora_android_core -p sound -p youtube -p spotify --all-targets -- -D warnings
RUSTFLAGS="" cargo test -p sonora_android_core -p sound
./scripts/build-android-core.sh --abis "arm64-v8a"
cd android && ./gradlew testDebugUnitTest installDebug --no-daemon
```
