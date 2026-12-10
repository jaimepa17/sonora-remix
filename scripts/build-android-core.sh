#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

MODE="debug"
ABIS="${ABIS:-arm64-v8a x86_64}"

while [[ $# -gt 0 ]]; do
  case "$1" in
    --release)
      MODE="release"
      shift
      ;;
    --abis)
      ABIS="$2"
      shift 2
      ;;
    *)
      echo "Unknown argument: $1" >&2
      echo "Usage: $0 [--release] [--abis \"arm64-v8a x86_64\"]" >&2
      exit 1
      ;;
  esac
done

if [[ -z "${ANDROID_NDK_HOME:-}" ]]; then
  if [[ -d "/opt/android-sdk/ndk/28.2.13676358" ]]; then
    export ANDROID_NDK_HOME="/opt/android-sdk/ndk/28.2.13676358"
  elif [[ -n "${ANDROID_HOME:-}" && -d "${ANDROID_HOME}/ndk" ]]; then
    LATEST_NDK="$(ls -1 "${ANDROID_HOME}/ndk" | sort -V | tail -n 1 || true)"
    if [[ -n "$LATEST_NDK" ]]; then
      export ANDROID_NDK_HOME="${ANDROID_HOME}/ndk/${LATEST_NDK}"
    fi
  fi
fi

if [[ -z "${ANDROID_NDK_HOME:-}" || ! -d "$ANDROID_NDK_HOME" ]]; then
  echo "Error: ANDROID_NDK_HOME is not set and could not be auto-detected." >&2
  exit 1
fi

export ANDROID_NDK_ROOT="${ANDROID_NDK_ROOT:-$ANDROID_NDK_HOME}"

if [[ -z "${LIBCLANG_PATH:-}" ]]; then
  for host_tag in linux-x86_64 darwin-arm64 darwin-x86_64; do
    CANDIDATE_LIBCLANG="${ANDROID_NDK_HOME}/toolchains/llvm/prebuilt/${host_tag}/lib"
    if [[ -f "${CANDIDATE_LIBCLANG}/libclang.so" || -f "${CANDIDATE_LIBCLANG}/libclang.dylib" ]]; then
      export LIBCLANG_PATH="${CANDIDATE_LIBCLANG}"
      break
    fi
  done
fi

NDK_ARGS=()
FIRST_RUST_TARGET=""
for abi in $ABIS; do
  NDK_ARGS+=(-t "$abi")
  if [[ -z "$FIRST_RUST_TARGET" ]]; then
    case "$abi" in
      arm64-v8a) FIRST_RUST_TARGET="aarch64-linux-android" ;;
      armeabi-v7a) FIRST_RUST_TARGET="armv7-linux-androideabi" ;;
      x86_64) FIRST_RUST_TARGET="x86_64-linux-android" ;;
      x86) FIRST_RUST_TARGET="i686-linux-android" ;;
      *)
        echo "Unsupported ABI: $abi" >&2
        exit 1
        ;;
    esac
  fi
done

if [[ -z "$FIRST_RUST_TARGET" ]]; then
  echo "Error: at least one ABI must be provided." >&2
  exit 1
fi

CARGO_PROFILE_ARGS=()
if [[ "$MODE" == "release" ]]; then
  CARGO_PROFILE_ARGS+=(--release)
fi

JNI_OUT="${ROOT_DIR}/android/app/src/main/jniLibs"
KOTLIN_OUT="${ROOT_DIR}/android/app/src/main/kotlin"

mkdir -p "$JNI_OUT" "$KOTLIN_OUT"

echo "Building libsonora_android_core.so ($MODE) for ABIs: $ABIS"
echo "Using ANDROID_NDK_HOME=$ANDROID_NDK_HOME"

cargo ndk "${NDK_ARGS[@]}" --platform 26 -o "$JNI_OUT" build -p sonora_android_core "${CARGO_PROFILE_ARGS[@]}"

LIB_PATH="${ROOT_DIR}/target/${FIRST_RUST_TARGET}/${MODE}/libsonora_android_core.so"
if [[ ! -f "$LIB_PATH" ]]; then
  echo "Error: expected native library not found at $LIB_PATH" >&2
  exit 1
fi

echo "Generating UniFFI Kotlin bindings from $LIB_PATH"
# The bindgen binary only runs once, on the build host, so `profile.bindgen` builds it without
# optimisation or debug info instead of the optimised host build the `dev` profile would produce.
RUSTFLAGS="" cargo run --profile bindgen -p sonora_android_core --features bindgen-cli --bin uniffi-bindgen -- \
  generate \
  --library "$LIB_PATH" \
  --language kotlin \
  --out-dir "$KOTLIN_OUT"

echo "Done. Native libs in $JNI_OUT and Kotlin bindings in $KOTLIN_OUT"
