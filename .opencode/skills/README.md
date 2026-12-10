# Project-local Android skills

These are curated copies of the official Android skills published by Google in
[`android/skills`](https://github.com/android/skills).

- Source commit: `3b5552a` (2026-12-10)
- License: Apache-2.0, see [`android-skills-LICENSE.txt`](android-skills-LICENSE.txt)
- Location: `.opencode/skills/`, auto-discovered by OpenCode from the project root
- These are instructions and references, not an MCP server or executable tool.

## Installed skills

| ID | Why |
| --- | --- |
| `android-cli` | Android CLI: emulator/device control, layout, screenshots, input, profiling, APK analysis |
| `android-profiler` | Perfetto traces, CPU/GPU frames, heap dumps, ANR investigation |
| `anr-audit-and-fix` | ANR and main-thread blocking analysis |
| `testing-setup` | Instrumentation/Compose tests and device test setup |
| `android-jni-security` | JNI/native boundary review for the Rust core |
| `android-permissions-security` | Runtime permissions, notifications, SAF/URI access |
| `jetpack-compose-performance` | Compose recomposition and jank checks |

The remaining official skills cover migrations, Play policy, Wear, TV, XR, cars,
billing and other areas that are not part of this debugging session. Add one of
them only when the task needs it, using the same copy procedure.

## Updating

Re-clone the official repository and copy the same directories again. Do not
edit the vendored skill files unless the change is also proposed upstream,
because an update will overwrite them.

```powershell
git clone --depth 1 https://github.com/android/skills.git $env:TEMP\android-skills
# copy devtools/android-cli, profilers/android-profiler, performance/anr-audit-and-fix,
# testing/testing-setup, security/android-jni-security,
# security/android-permissions-security, jetpack-compose/jetpack-compose-performance
# into .opencode/skills/<id> and refresh android-skills-LICENSE.txt
```

## MCP note

There is no official Google MCP server dedicated to Android app debugging.
Android Studio supports MCP as a host for external servers, and the Android
Management API has an official MCP server, but neither exposes the Android
debugger to this agent. The official agent-first path is Android CLI plus these
skills. Third-party ADB MCP servers exist but are not vendored here.
