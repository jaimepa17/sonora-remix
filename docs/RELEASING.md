# Releases and CI

This page is for anyone changing the release pipeline or cutting a release of Sonora Remix. It
describes what each workflow builds, why the caches live on the default branch, and what a release
has to contain for the Android app to update itself.

## What runs when

| Workflow | Trigger | What it does |
| --- | --- | --- |
| `ci.yml` | pull request, manual | `cargo fmt`, clippy and the test suite, plus clippy for Windows and macOS. |
| `release-cache.yml` | push to `sonoraremix`, weekly, manual | Runs both release workflows with publishing off, to save the caches a tag restores. |
| `windows-release.yml` | tag `v*`, manual, called | Portable zip, installer, SHA-256 and a GitHub release. |
| `android-release.yml` | tag `android-v*`, manual, called | Signed APK, SHA-256 and a GitHub release. |
| `buildbox-cache.yml` | push to `main` | Upstream's shared buildbox image. There is no `main` in this fork, so the job never runs. |

A push to `sonoraremix` starts no `ci` run: open a pull request to get one. `ci.yml` only builds
binaries outside a pull request, and its `push` trigger names `main`, so the binaries this fork
publishes come from the release workflows alone. The cache workflow is the one thing a push starts,
and it only builds; it never lints or tests.

Both release workflows are reusable (`on.workflow_call`) so `release-cache.yml` can run them with
`publish: false`. Only the last step that creates the release is gated; the build is identical.

## Tags

- `v<version>` publishes the Windows release, for example `v0.53.0-remix.2`.
- `android-v<version>` publishes the Android release, for example `android-v0.1.2`.

The version the app shows comes from the tag: the Android workflow passes the tag without its
prefix to Gradle as `versionName`, and the workflow run number as `versionCode`. Never move or reuse
a tag. The updater compares versions and the caches key on the commit, so a moved tag confuses both.

## Why the caches live on the default branch

An Actions cache belongs to the ref that wrote it. A run on a tag can read the **default branch's**
caches, but never another tag's: `android-v0.1.1` cannot read what `android-v0.1.0` saved. A
pipeline that only runs on tags therefore starts every release from scratch, which is what used to
make these builds take twenty minutes.

`release-cache.yml` fixes that by running the release workflows themselves on `sonoraremix` with
publishing off. The caches land in the default branch's scope, and the tag restores them.

- A push warms only the platform whose inputs it changed. A `changes` job reads the files in the
  push: `Cargo.toml`, `Cargo.lock`, `rust-toolchain.toml` and `.cargo/**` warm both, `android/**`
  warms Android, `packaging/windows/**` warms Windows.
- A scheduled or manual run warms both. The schedule exists because a cache unused for seven days
  is evicted.
- `save-if` in both release workflows restricts writes to the default branch, so a tag release never
  fills its own short-lived scope.
- The caller grants `contents: write` because a called workflow can never ask for more than the
  caller's token allows. Without it the run fails at startup with
  `The workflow is requesting 'contents: write', but is only allowed 'contents: read'`.

### When the cache looks wrong

- **A tag build is cold although warm runs exist.** The key includes `Cargo.lock`, the toolchain and
  the environment, so any lock change invalidates it. The next warm run, whether the schedule, a
  manual run or the push that changed the lock, repopulates it.
- **The cache is smaller than expected.** `rust-cache` restores the registry and the target
  directory under one key and only writes when it misses. A cancelled job can leave a registry-only
  entry behind, and every later run hits it and skips the save. Delete that entry under
  *Actions → Caches* and run this workflow manually to rebuild it.
- **Windows ran when only Android changed.** It should not any more. Check the `changes` job, which
  prints what it decided. The release workflows are not part of the push `paths`, so editing them
  warms nothing; the next release validates them.

## Cutting a release

1. Land the change on `sonoraremix`, with a line under `## [Unreleased]` in `CHANGELOG.md` when
   someone using the app can observe it.
2. Tag the commit and push the tag:

   ```sh
   git tag android-v0.1.3
   git push origin android-v0.1.3
   ```

3. Watch the run. It publishes a non-draft, non-prerelease GitHub release with the artifact and a
   `.sha256` file beside it.

Windows tags build `sonora-remix-<tag>-windows-x64.zip` and `Sonora-Remix-Setup-<tag>.exe`. Android
tags build `sonora-remix-android-<version>.apk`. The Windows builds are unsigned, so SmartScreen
warns about an unknown publisher. The Android build is self-signed with the repository's keystore.

### What a release must contain for the Android updater

`android/app/src/main/kotlin/io/github/jaimepa17/sonoraremix/update/UpdateManager.kt` asks
`https://api.github.com/repos/jaimepa17/sonora-remix/releases?per_page=15` and picks a release when:

- the tag starts with `android-v`, and the release is neither a draft nor a prerelease;
- it carries an `.apk` asset whose name does not end in `-unsigned.apk`;
- its version compares greater than `BuildConfig.VERSION_NAME`, which is the tag without the prefix.

It then downloads the asset and hands it to the package installer, sending the user to the
"Install unknown apps" screen the first time. An app can only be updated in place when the new APK
is signed with the same key as the installed one, so a locally built debug APK has to be
uninstalled first, and that wipes its data.

Android releases are signed from four repository secrets: `ANDROID_KEYSTORE_BASE64`,
`ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS` and `ANDROID_KEY_PASSWORD`. Without them the
workflow still builds, but it packages `app-release-unsigned.apk` and names the asset
`-unsigned.apk`, which the updater ignores on purpose.

### How the Windows job lays out its build

Cargo on the runner's NTFS disk spends much of a release in the filesystem and in Defender, so the
job copies the checkout to a ReFS Dev Drive and runs every build step in `DEV_DRIVE_WORKSPACE`.
That is why the packaging and publishing steps use paths under that variable rather than the
working directory: the checkout that Actions made is not where the build happens.

## Building Android locally

The workflow runs the same two commands a developer runs:

```sh
./scripts/build-android-core.sh --release --abis "arm64-v8a armeabi-v7a"
cd android && ./gradlew assembleRelease
```

You need JDK 17 or later, the Android SDK with platform 36 and build-tools 36, NDK
`28.2.13676358`, `cargo-ndk` (the workflow pins 4.1.2) and the Rust targets
`aarch64-linux-android` and `armv7-linux-androideabi`, plus `x86_64-linux-android` for an emulator.
The core also needs `cmake`, `ninja` and `libasound2-dev` on the host, because `opusic-sys` builds
Opus with CMake and the host bindgen build compiles the playback path.

The bindings generator is the third compile of the crate. After the two ABIs, the script builds
`uniffi-bindgen` for the host with `profile.bindgen`, which skips optimisation and debug info
because the binary only has to run once. It needs a `libclang` that bindgen can load: the script
points `LIBCLANG_PATH` at the NDK's when the NDK ships one, and bindgen falls back to the system
library otherwise.

## Conventions

- Conventional Commits, imperative, lowercase, no body, no trailing period.
- One `## Summary` heading and a list of lower-case imperative bullets per pull request, with
  before/after screenshots for anything a reviewer would judge by looking at it. The full rules are
  in [`.github/CONTRIBUTING.md`](../.github/CONTRIBUTING.md).
- `cargo fmt`, `cargo test --workspace` and `cargo clippy --workspace --all-targets` before opening
  a pull request.
