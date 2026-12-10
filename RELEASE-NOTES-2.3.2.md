# OpenCode for Android 2.3.2

Release date: 2026-12-10

This is the public source and binary release of the Android port of OpenCode:
the official engine and original UI, running fully on-device. The APKs are
built from the source in this repository by the public
`.github/workflows/android-release.yml` workflow.

2.3.2 is a consolidated fix release on top of 2.3.1: startup reliability,
notification behaviour, automatic update checks, and terminal clipboard.

## Fixes

- **No more `ERR_CONNECTION_REFUSED` startup page.** The WebView now loads
  only after the engine passes an authenticated health check
  (`GET /api/info` with this engine lifetime's token), instead of navigating
  the moment the engine prints its bind line. Transient refusals, engine
  crashes and restarts re-enter the gate automatically behind the splash
  surface ("Starting the local engine…" / "Engine restarting…"); a genuinely
  failed first boot (120 s deadline) shows an explanation with a Retry
  button while checks continue in the background. The splash text views are
  properly centered, and the splash colors are fixed (they were authored as
  `#RRGGBBAA` but Android parses `#AARRGGBB`, which made the text nearly
  transparent).
- **Notification only when foreground execution is required.** The engine
  notification is no longer persistent on first open: while the app is in
  front with no open terminal and no busy agent session, the foreground
  service demotes and the shade stays clean. It promotes (with the live
  terminal count, or "Agent session running") whenever a terminal is open,
  an agent session is busy (polled via `/api/session/active`), the wake lock
  is held, or the app is backgrounded. Exit and wake-lock actions are
  unchanged and verified.
- **Automatic update checks with notifications.** Updates are now checked on
  app start/foreground return (15-minute throttle), by a daily inexact
  alarm in the background, and manually as before. A discovered release is
  persisted (version, URL, SHA-256 digest, release name and notes), posted
  as a notification (at most once per version per 7 days, with a 24 h
  "Later" snooze and a Settings → Updates toggle), replayed into the in-app
  prompt on the next open — including offline, where a failed re-check no
  longer erases the pending offer — and downloaded with progress
  notifications. SHA-256, signing-certificate and package/version checks
  before install are unchanged; nothing is reported installed until
  PackageInstaller confirms.
- **Terminal clipboard round-trip fixed.** Long-press now actually selects
  the word under the finger (ghostty clears click-without-drag selections
  on mouse-up, which silently broke Copy), Copy writes through the shell
  bridge first (WebView's `navigator.clipboard` can resolve without
  storing), and Paste reads the bridge first (WebView's `readText` can
  resolve empty). Verified end-to-end: word copied to the system clipboard
  verbatim and pasted back at the prompt.
- Startup error logging no longer prints URLs that may carry `auth_token`,
  and engine stdout lines are scrubbed for credential-shaped content.

## Carried forward from 2.3.1 / 2.3.0

- **Terminal** — native PTY broker with persistent sessions, pipes,
  redirection, signals (Ctrl+C/Ctrl+D), resize and exit codes. Real
  workspace cwd behind a clean `~/workspace $` prompt. Broker requests are
  authenticated with a per-process 256-bit token.
- **Workspace** — native SAF folder picker; the chosen project is
  authoritative for new terminals, persists across restarts, and existing
  terminals keep their folder. Verified this cycle:
  Documents → new terminal `~/Documents $` with real cwd
  `/storage/emulated/0/Documents`, then restored to default.
- **Preview** — file preview renders on stock Android 13 WebView
  (Chromium 109); inline code uses the `--v2-background-bg-inline-code`
  theme token (8% tint) instead of the broken `color-mix()` fallback.
- **Git** — static Git 2.56.0 bundled; init/add/commit/log/diff/worktrees
  and unauthenticated HTTPS `ls-remote` verified on-device.
- **About / Help** — approved design unchanged: authentic GitHub, Telegram,
  Instagram and website icons; Help includes Discord and Telegram.
- **Update dialog** — Android-appropriate "Update available" copy (no
  desktop disk-image wording); desktop behaviour unchanged.
- **Security and size** — per-lifetime random engine credentials (old
  tokens verified invalid after rotation: `401` vs `200`), loopback-only
  binding, PTY broker token auth, hardened WebView, HTTPS-only updates,
  R8 + resource shrinking, no-bytecode engine (~21% smaller).

## Artifacts

The release attaches:

- `OpenCode-2.3.2-universal.apk` — arm64-v8a + x86_64
- `OpenCode-2.3.2-arm64-v8a.apk`
- `OpenCode-2.3.2-x86_64.apk`
- `SHA256SUMS.txt`

The exact size and SHA-256 of each APK are listed in `SHA256SUMS.txt` and on
the release's asset list.

Signing certificate SHA-256 (all releases):
`32b44b2d6ffd0535ee5df83256b3e74816cd2820a50f9f89a9fa29bcb65cb450`

## Install / upgrade

- Fresh install: open the universal APK (or the APK matching your ABI), allow
  installs from OpenCode when prompted. First update from this source shows
  Android's one-time "allow installs from this source" gate.
- Upgrade: install over an existing `ai.opencode.android` build signed by the
  same key (2.3.x and earlier `com.fx.opencode` is a separate package — see
  below). Data, sessions, workspaces and settings are preserved. The in-app
  updater (and the new automatic notifications) use the universal asset.
- Coming from the old `com.fx.opencode` package: that is a separate package
  and cannot be updated in place. Export anything you need, uninstall it,
  then install 2.3.2. Data migration between package names is not automatic.

## Compatibility

- Build: minSdk 26, targetSdk 36, compileSdk 36, arm64-v8a + x86_64.
- Verified in this cycle: Android 13 (API 33), x86_64 emulator, 720×1560,
  WebView 109 — cold launches, engine-kill recovery, terminal, workspace
  picker, clipboard, notification policy states, update persistence/replay,
  daily alarm scheduling.
- Not device-verified: physical ARM64 phones (Redmi remained offline),
  API 26–28 and 34–36. Treat those as untested until a device report says
  otherwise.

## Known limitations

- W^X at targetSdk 36 prevents Python/Node/Rust/C/C++ user toolchains from
  running out of app-writable storage (`which python3 node rustc gcc` is
  empty on-device; verified this cycle). Only APK-packaged shared libraries
  can execute. This is documented, not bypassed; no fake toolchain installs
  are shown.
- No persistent terminal handoff across engine restarts (no bionic build of
  the upstream helper); tabs restore, shells respawn.
- fff syntax search is unavailable; UI paths that need it report it.
- Provider streaming requires real credentials and was not exercised here.
- API keys remain in the engine's app-private storage (no Keystore-backed
  store); the signing identity is the long-lived release key preserved for
  in-place updates.
- The daily update alarm is inexact (Android battery policy may defer it);
  foreground-return checks cover the gap.

## Verification

Every APK is verified with `apksigner verify` against the certificate above
by the release workflow, and `SHA256SUMS.txt` covers all three assets. The
startup gate, notification policy matrix, clipboard round-trip, workspace
switch, and update persistence/replay were exercised on the API 33
emulator against this build. The full evidence register is in
[`packages/android/FINAL-REPORT.md`](packages/android/FINAL-REPORT.md).

## License

MIT, like upstream OpenCode. Bundled components and their licenses are listed
in [`THIRD-PARTY-NOTICES.md`](THIRD-PARTY-NOTICES.md). Git is GPL-2.0; its
corresponding source and build recipe are identified there.
