# Soloist Android Runtime Third-Party Notices

The `arm64-v8a` runtime binaries under `android/app/src/soloist/jniLibs/arm64-v8a/` are sourced from [Lelonio/Square](https://github.com/Lelonio/Square) (`app/src/soloist/jniLibs/arm64-v8a/` and `soloist/`):

- **`libsqld.so`, `libsqc.so`, `libsqm.so`, `libsqpthread.so`, `libsqdl.so`, `libsqrt.so`**:
  GNU C Library (`glibc 2.41-12+deb13u5`, `arm64`) from Debian, licensed under **LGPL-2.1-or-later**, with Square's documented seccomp/resolver patches.
- **`libsqgcc.so`, `libsqatomic.so`**:
  `libgcc_s` and `libatomic` from the same Debian release, licensed under **GPL-3.0-or-later WITH GCC-exception-3.1**.
- **`libsqlaunch.so`, `libsqpulse.so`, `libsqaudit.so`, `libsqguard.so`**:
  Built from Square's `soloist/{launch,pulse,seccomp}/*.c`, licensed under **GPL-3.0-or-later**.

Spotify's `soloist` binary itself is **not** redistributed; it is downloaded directly from `soloist-builds.spotifycdn.com` on the user's device when enabled.
