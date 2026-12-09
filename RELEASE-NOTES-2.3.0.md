# OpenCode for Android 2.3.0

Release date: 2026-12-08

This is the public source and binary release of the Android port of OpenCode:
the official engine and original UI, running fully on-device.

## Highlights

- **Notification control panel** — one ongoing, silent notification with live
  engine status (Starting/Running/Restarting/Stopping), the active terminal
  count, a graceful **Exit** action and a real **Acquire/Release wake lock**
  toggle. Both actions work from the notification shade without opening the
  app. Exit stops the engine, PTYs and app process while preserving all
  on-disk sessions and settings.
- **Terminal** — native PTY broker with persistent sessions, pipes,
  redirection, signals and resize. Real workspace cwd and a clean
  `~/workspace $` prompt. Broker requests are authenticated with a per-process
  256-bit token.
- **Workspace** — native SAF folder picker; the chosen project is authoritative
  and persists across restarts and reinstall.
- **Preview** — file preview now renders on stock Android 13 WebView
  (Chromium 109) via a wasm-refusal fallback and the OpenCode TextMate theme.
- **Git** — static Git 2.56.0 bundled and wired into the engine; init, add,
  commit, log, diff and worktrees work on-device.
- **Clipboard** — long-press selection pill with real system clipboard copy and
  paste.
- **About / Help** — clean About panel with authentic GitHub, Telegram,
  Instagram and website icons and tested destinations; Help includes Discord
  and Telegram with browser fallbacks.
- **Security and size** — Keystore-independent random engine credentials,
  PTY broker token auth, hardened WebView, HTTPS-only updates with SHA-256 and
  signature verification. Release builds use R8, resource shrinking and
  packaging excludes; the no-bytecode engine saves roughly 21% over the
  bytecode build. The universal APK is 175.9 MB; per-ABI APKs are 89.4 MB
  (x86_64) and 86.7 MB (arm64).
- **In-app updates** — GitHub Releases check, universal-APK selection,
  SHA-256 digest verification, package/signature/version checks and
  `PackageInstaller` installation. App data survives updates.

## Artifacts

| File | Size (bytes) | SHA-256 |
| --- | ---: | --- |
| `OpenCode-2.3.0-universal.apk` | 175901019 | `28ecffa912489972f6a875fceed04f1bfc4929c6a8d1f1d2315a38f3a54af28c` |
| `OpenCode-2.3.0-x86_64.apk` | 89430000 | `1ad971ac0628ec2bba61c749909a0396bc54c951d7db75b59ab38b4efad3517c` |
| `OpenCode-2.3.0-arm64-v8a.apk` | 86665215 | `df21df0436af8317d44d3cfd45ba489fc5410e89c4df675fefbe580e99ad83ce` |

Signing certificate SHA-256 (all releases):
`32b44b2d6ffd0535ee5df83256b3e74816cd2820a50f9f89a9fa29bcb65cb450`

## Install / upgrade

- Fresh install: open the universal APK (or the APK matching your ABI), allow
  installs from OpenCode when prompted.
- Upgrade: install over an existing `ai.opencode.android` build signed by the
  same key. Data, sessions, workspaces and settings are preserved. In-app
  update (Settings → About/Updates) uses the universal asset.
- Coming from the old `com.fx.opencode` package: that is a separate package and
  cannot be updated in place. Export anything you need, uninstall it, then
  install 2.3.0. Data migration between package names is not automatic.

## Compatibility

- Build: minSdk 26, targetSdk 36, compileSdk 36, arm64-v8a + x86_64.
- Verified in this release: Android 13 (API 33), x86_64 emulator, 720×1560,
  WebView 109.
- Not device-verified here: API 26–28, API 34–36, physical ARM64 phones.
  Those are supported by the build but should be treated as untested until a
  device report says otherwise.

## Known limitations

- W^X at targetSdk 36 prevents Python/Node/Rust/C/C++ user toolchains from
  running out of app-writable storage. Only APK-packaged shared libraries can
  execute. This is documented, not bypassed.
- No persistent terminal handoff across engine restarts (no bionic build of
  the upstream helper).
- fff syntax search is unavailable; UI paths that need it report it.
- Provider streaming requires real credentials and was not exercised in this
  release's automated checks.
- Physical Redmi/ARM64 testing was unavailable (device offline). No ARM64
  runtime claims are made here.

## Verification

`SHA256SUMS.txt` is attached to the release and covers all three APKs. Every
APK was verified with `apksigner verify` against the certificate above. The
release was installed and exercised on the API 33 emulator: cold start,
terminal, Git, workspace picker, Preview, clipboard long-press, notification
actions (wake lock acquire/release, Exit, cold relaunch) and the in-app
updater end-to-end. The full evidence register is in
[`packages/android/FINAL-REPORT.md`](packages/android/FINAL-REPORT.md).

## License

MIT, like upstream OpenCode. Bundled components and their licenses are listed
in [`THIRD-PARTY-NOTICES.md`](THIRD-PARTY-NOTICES.md). Git is GPL-2.0; its
corresponding source and build recipe are identified there.
