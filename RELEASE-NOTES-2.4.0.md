# OpenCode for Android 2.4.0

Release date: 2026-12-14

This is the public source and binary release of the Android port of OpenCode:
the official engine and original UI, running fully on-device. The APKs are
built from the source in this repository by the public
`.github/workflows/android-release.yml` workflow.

2.4.0 is the consolidated deep-fix release: Git version control on shared
storage, HTML/live preview, clean startup, and the full terminal audit.

## Fixes

- **Git/Changes contradiction resolved.** On Android, repositories on
  shared storage are owned by `media_rw`, never the app UID, so Git's
  dubious-ownership protection rejected them (`fatal: detected dubious
  ownership`, exit 128). Discovery then missed `.git`, the project record
  had no VCS, and the UI offered **Create Git repository** — which the
  backend correctly refused as already-initialized. The engine now passes
  `safe.directory=*` on Android (provider config, core git invocations,
  and the staged system gitconfig); desktop behaviour is unchanged. Init
  on an existing repository is also idempotent and re-resolves the project
  instead of erroring, so UI and filesystem can no longer contradict each
  other. Verified: init → 204, status/diff correct, Changes lists real
  files, stage/commit/log work on-device.
- **HTML preview renders.** WebView 109 never paints sandboxed
  blob:/data: iframe documents (blank pane). HTML artifacts now inline via
  `srcdoc` on Android with the same sandbox (opaque origin, no app
  storage access). Verified with a real page rendering in-pane.
- **Live dev-server preview.** Loopback URLs (e.g. `http://127.0.0.1:8812`)
  now open in a native preview surface inside OpenCode — toolbar with
  title, reload and close, loopback-only, **no shell bridge** inside
  previewed pages, outward links go to the system browser. The upstream
  desktop pane (CDP element picking/comments) is Electron-only and remains
  desktop-only; this is the closest genuine Android surface.
- **Clean startup.** The splash is now mark-only (pulsing OpenCode mark,
  matching the official desktop `LoadingSplash`): no “Starting the local
  engine…” text. The authenticated health gate, recovery and Retry on
  genuine failure are unchanged from 2.3.2.
- **Terminal audit pass.** Full command battery verified on-device:
  `mkdir/touch/cat/ls/cp/mv/grep/find/chmod/rm`, redirects, env vars,
  exit codes, pipes, Ctrl+C/D, `git status/add/commit/log` with colored
  output, Git HTTPS `ls-remote`, landscape resize. Toolchains remain
  honestly absent: W^X at targetSdk 36 only permits APK-packaged
  `lib*.so` executables, so Python/Node/Rust/C++ cannot run from
  app-writable storage; no fake installs are shown (`which` is empty by
  design, documented here and in the report).

## Carried forward from 2.3.x

- Authenticated startup gate (no `ERR_CONNECTION_REFUSED` page), engine
  supervision and token rotation per lifetime.
- Notification foreground policy: panel only while terminals/busy agents/
  background execution require it; Exit and wake-lock actions verified.
- Automatic update checks (foreground + daily alarm), persisted pending
  updates with offline replay, throttled notifications with snooze/toggle,
  SHA-256 + signature + version verification, in-place updates preserving
  data. 2.3.1 → 2.3.2 → 2.4.0 update paths verified end-to-end.
- Terminal clipboard round-trip (long-press word selection, bridge-first
  copy/paste), SAF workspace switching with short prompts and real cwd,
  file preview syntax highlighting on WebView 109, inline-code theme token,
  Android update-dialog copy, hardened WebView, R8/no-bytecode sizing.

## Artifacts

- `OpenCode-2.4.0-universal.apk` — arm64-v8a + x86_64
- `OpenCode-2.4.0-arm64-v8a.apk`
- `OpenCode-2.4.0-x86_64.apk`
- `SHA256SUMS.txt`

Signing certificate SHA-256 (all releases):
`32b44b2d6ffd0535ee5df83256b3e74816cd2820a50f9f89a9fa29bcb65cb450`

## Install / upgrade

Install over any existing `ai.opencode.android` build signed with the same
key (data preserved); first update from this source shows Android's
one-time “allow installs from this source” gate. The old
`com.fx.opencode` package is separate and cannot be updated in place.
Package identity is intentionally unchanged (`ai.opencode.android`,
label **OpenCode**) to preserve update continuity.

## Compatibility / limitations

minSdk 26, targetSdk 36, arm64-v8a + x86_64. Verified here: Android 13
(API 33) x86_64 emulator, WebView 109. Not device-verified: physical
ARM64, API 26–28/34–36 (Redmi offline — no claims made). Python/Node/
Rust/C++ blocked by W^X (above). Provider streaming untested (needs real
credentials). fff search unavailable. Desktop browser-pane extras
(element picking/CDP comments) remain desktop-only.

Full evidence register: `packages/android/FINAL-REPORT.md` §18.

## License

MIT, like upstream OpenCode. See `THIRD-PARTY-NOTICES.md`.
