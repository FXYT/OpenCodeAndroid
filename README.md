<p align="center">
  <picture>
    <source srcset="packages/console/app/src/asset/logo-ornate-dark.svg" media="(prefers-color-scheme: dark)">
    <source srcset="packages/console/app/src/asset/logo-ornate-light.svg" media="(prefers-color-scheme: light)">
    <img src="packages/console/app/src/asset/logo-ornate-light.svg" alt="OpenCode" width="420">
  </picture>
</p>

<h1 align="center">OpenCode for Android</h1>

<p align="center">
  The official OpenCode engine and its original UI, running fully on-device.
</p>

<p align="center">
  <a href="https://github.com/FXYT/OpenCodeAndroid/releases/latest"><img alt="Latest release" src="https://img.shields.io/github/v/release/FXYT/OpenCodeAndroid?style=flat-square"></a>
  <a href="https://github.com/FXYT/OpenCodeAndroid/actions"><img alt="Build" src="https://img.shields.io/badge/build-local%20Gradle-informational?style=flat-square"></a>
  <a href="LICENSE"><img alt="License" src="https://img.shields.io/badge/license-MIT-blue?style=flat-square"></a>
  <a href="https://t.me/OpenCodeAndroid"><img alt="Telegram" src="https://img.shields.io/badge/Telegram-OpenCodeAndroid-26A5E4?style=flat-square&logo=telegram&logoColor=white"></a>
</p>

---

OpenCode Android is not a rewrite or a remote client. The app packages the
official OpenCode engine (compiled from this repository for Android) and the
original `packages/app` web UI. A foreground service supervises the engine, the
WebView loads the official UI from loopback, and native bridges provide the
Android pieces the web app cannot reach: a real PTY host, SAF workspace
selection, clipboard, downloads, notifications and in-app updates.

| | |
| --- | --- |
| Package | `ai.opencode.android` |
| Version | `2.5.0` (`versionCode 10`) |
| Min / target SDK | 26 / 36 |
| ABIs | `arm64-v8a`, `x86_64` |
| Label | **OpenCode** |

## Download

Grab the latest APK from
[GitHub Releases](https://github.com/FXYT/OpenCodeAndroid/releases/latest).

| Artifact | Use |
| --- | --- |
| `OpenCode-2.5.0-universal.apk` | Any device; fallback asset for the in-app updater |
| `OpenCode-2.5.0-arm64-v8a.apk` | Phones/tablets, smallest download; preferred by the updater on arm64 |
| `OpenCode-2.5.0-x86_64.apk` | Emulators and x86 tablets; preferred by the updater on x86_64 |

Verify downloads against `SHA256SUMS.txt` attached to the same release:

```sh
sha256sum -c SHA256SUMS.txt
```

The APKs are signed with the same certificate as every prior release, so
in-place updates keep app data. Android may ask you to allow installs from
OpenCode the first time.

**Requirements:** Android 8.0+ (API 26), a WebView based on Chromium 109 or
newer, and roughly 1 GB free storage during first start. ARM64 is recommended
for real devices. All bundled native libraries are 16 KB-page-compliant; see
the known limitations for the upstream Bun/JSC x86_64 16 KB engine limit.

## Screenshots

| Home | Terminal | Preview |
| --- | --- | --- |
| ![Home](docs/screenshots/home.png) | ![Terminal](docs/screenshots/terminal.png) | ![Preview](docs/screenshots/preview.png) |

| Notification controls | About | Help |
| --- | --- | --- |
| ![Notification control panel](docs/screenshots/notification-controls.png) | ![About](docs/screenshots/about-top.png) | ![Help](docs/screenshots/help.png) |

More: [developer links](docs/screenshots/about-developer.png),
[project details](docs/screenshots/about-project.png),
[wake lock acquired](docs/screenshots/notification-wakelock.png).

## What works

- **Official engine + UI** — agents, sessions, tools, providers, model picker,
  themes, settings and keybinds are upstream OpenCode, built from source.
- **Terminal** — real PTY sessions through an in-process native broker, with
  pipes, redirection, signals, resize, persistent scrollback and the real
  workspace as cwd. The prompt is `~/workspace $` (or the selected project),
  never an internal app path.
- **Workspace** — the native SAF folder picker chooses the project root; the
  choice is authoritative and survives restarts and reinstall.
- **Preview** — syntax-highlighted file preview works on stock Android WebView
  (109) thanks to a wasm-refusal fallback and the OpenCode TextMate palette.
- **Clipboard** — long-press opens the selection/clipboard pill; copy and
  paste work with the system clipboard.
- **Git** — a bionic Git 2.56.0 is bundled and wired into the engine, so
  Changes, diffs, commits, HTTPS clones and worktrees work on-device.
- **Notifications** — one ongoing control panel shows engine status and the
  live terminal count, with working **Exit** and **Acquire/Release wake lock**
  actions available from the shade.
- **In-app updates** — checks GitHub Releases, verifies GitHub's SHA-256 asset
  digest, the package name, signing certificate and version code, then installs
  through `PackageInstaller`.
- **About / Help** — authentic GitHub, Telegram, Instagram and website links,
  plus tested Discord and Telegram community links.

### Known limitations

- Android 10+ blocks executing binaries from app-writable storage (`W^X`) at
  this target SDK. Python, Node, Rust and C/C++ toolchains therefore cannot be
  installed as ordinary user binaries; only APK-packaged `lib*.so` executables
  run. Termux solves this with a much lower target SDK; this port does not
  weaken its target SDK to bypass the platform policy.
- Persistent terminal handoff across engine restarts is unavailable (the
  upstream helper has no bionic build).
- File watching uses `node:fs`; fff syntax search is absent and the UI reports
  it.
- **16 KB pages (Android 15+):** every bundled ELF is 16 KB-page compliant
  (companions and `libopencodepty.so` rebuilt/linked for 16 KB with full
  RELRO). Upstream Bun 1.4.4 / JavaScriptCore aborts on 16 KB-page **x86_64**
  kernels (`CeilingOnPageSize` is 4 KB there); the x86_64 engine therefore
  cannot start on that configuration and the app fails after three attempts
  with an explicit error + Retry. arm64 (JSC allows 64 KB pages) is expected
  to work on 16 KB devices but is not device-verified in this release. 4 KB
  devices are unaffected.
- Runtime verification for 2.5.0 was done on Android 15 (API 35) x86_64
  emulators: at 4 KB pages (engine, UI, terminal, Git HTTPS, ripgrep,
  notifications) and 16 KB pages (bionic companions, engine failure state);
  the wider UI, preview and updater flows were last verified on Android 13
  (API 33). The build compiles for API 26–36, but API 26–28, 34 and 36 and
  physical ARM64 devices are not claimed as device-tested here.
- Provider streaming needs real credentials; no provider key is shipped.

## Build from source

The complete source is in this repository. Build instructions, pinned tool
versions and the native companion recipes live in
[`packages/android/README.md`](packages/android/README.md), with the
verification workflow in
[`packages/android/DEVICE-TEST-RUNBOOK.md`](packages/android/DEVICE-TEST-RUNBOOK.md)
and the audit/report in
[`packages/android/FINAL-REPORT.md`](packages/android/FINAL-REPORT.md).

Short version, from the repository root:

```sh
bun install --ignore-scripts
bun run --cwd packages/core fix-node-pty

cd packages/android
bun run script/build-engine.ts   # both ABIs (or --abi=arm64-v8a / --abi=x86_64)

# JDK 17+, Android SDK 36, NDK 27.0.12077973, CMake 3.22.1
./gradlew assembleRelease
```

`libopencode.so` is intentionally not committed (it is a ~180 MB build
artifact per ABI); `script/build-engine.ts` compiles it from the source in
this repository. The `librg.so`, `libgit.so` and `libgitremote.so` companions
are committed for both ABIs so the build is self-contained, and are pinned in
[`packages/android/companions.sha256`](packages/android/companions.sha256);
they are 16 KB-page-compliant bionic ELFs built by
`packages/android/script/build-companions-16k.sh`
(`.github/workflows/android-companions.yml`), which re-verifies every pinned
source and ELF. The same chain plus 16 KB ELF checks, zlib-9 APK trimming and
per-ABI splits runs in
[`.github/workflows/android-release.yml`](.github/workflows/android-release.yml).
See [`SOURCE-NOTES.md`](SOURCE-NOTES.md) for the source-snapshot contents.

Signing: use your own keystore for a fork, and keep it outside the tree.
In-place updates require the same certificate for every release.

## Repository layout

| Path | Contents |
| --- | --- |
| `packages/android` | Android shell: service, WebView host, PTY broker, native code, Gradle project, build scripts |
| `packages/app` | Official web UI (with Android platform branches, Preview fix, About/Help surfaces) |
| `packages/core` | Official engine core (with the Android PTY transport) |
| `packages/cli` | Official CLI/engine build, including Android targets |
| `packages/session-ui` | Session UI, including the Preview highlighter fallback |
| `docs/` | Release screenshots and notices |

## Security

- API keys and engine credentials are entered by the user and stay on device;
  the repository ships none.
- Engine authentication is a per-boot random password; the PTY broker requires
  a separate per-process 256-bit token on every request.
- The WebView has file/content access disabled, mixed content blocked, no
  universal file access and a strict URL scheme allowlist in the bridge.
- Cleartext HTTP is permitted only for loopback (`127.0.0.1`/`localhost`).
- Release downloads require HTTPS + GitHub's SHA-256 digest + a matching APK
  signing certificate + a newer version code.
- Residual risk is documented honestly in
  [`packages/android/AUDIT.md`](packages/android/AUDIT.md): a rooted or
  compromised device can read app-private data, as with any Android app.

The full pre-publication scan is in
[`packages/android/SECURITY-PUBLISH-CHECKLIST.md`](packages/android/SECURITY-PUBLISH-CHECKLIST.md).

## Community

- GitHub: <https://github.com/FXYT/OpenCodeAndroid>
- Telegram: <https://t.me/OpenCodeAndroid>
- Instagram: <https://instagram.com/_raushan_yt_>
- Website: <https://opencodeandroid.space-z.ai/>
- Discord: <https://discord.gg/opencode>
- Upstream: <https://github.com/sst/opencode> and <https://opencode.ai>

## License and attribution

This port is MIT-licensed, like upstream OpenCode; see [LICENSE](LICENSE) and
[THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md). OpenCode is created by the
OpenCode team (SST). Android-specific code in this repository is maintained by
FX / FXYT. The official UI, engine and branding remain the property of their
respective owners.
