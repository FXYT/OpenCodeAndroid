# On-device verification runbook

Run on the device (`w4hyzpsszprgibsk` — Redmi Note 10S, Android 13,
arm64-v8a) whenever it is reachable over adb. Each item records the command,
the expected outcome, and what evidence goes into `AUDIT.md`. An item without
recorded evidence stays "pending" — never "done".

## Setup

```sh
adb devices                       # device must be listed before every item
adb install -r app/build/outputs/apk/release/app-release-signed.apk
```

## Battery-test hygiene on MIUI (Redmi Note 10S)

MIUI's cached-app freezer and SmartPower kill backgrounded apps at the uid
level (engine child included; the events buffer records
`SmartPower … process died`, deliberately with no crash trace). Before any
battery run:

```sh
adb shell dumpsys deviceidle whitelist +ai.opencode.android   # Doze exemption
adb shell am set-standby-bucket ai.opencode.android active     # no app-standby
adb shell input keyevent KEYCODE_WAKEUP                    # wake screen
adb shell svc power stayon true                            # keep it awake on USB
```

Keep the app foregrounded while driving tests. Long-run users should exempt
the app in MIUI battery settings (App battery saver → No restrictions, plus
Autostart) — sessions still survive every kill; the engine just respawns on
reopen via `onStart` resync and the supervisor budget (T18).

## Canary + CDP (UI automation)

The debug build (`app-debug.apk`, same package `ai.opencode.android` and signing
cert, installed in place of the release one for UI rounds only) enables
WebView devtools by design (`MainActivity` gates the `setWebContentsDebuggingEnabled`
call on `FLAG_DEBUGGABLE`; release builds have no CDP).

```sh
adb shell pidof ai.opencode.android                       # = <pid>
adb forward tcp:9222 localabstract:webview_devtools_remote_<pid>
curl http://127.0.0.1:9222/json/list                  # page targets
```

`%TEMP%\oc_cdp.ps1` (PowerShell 5, dot-source it) wraps attach/evaluate/
screenshot: `New-Tab`, `Ev "<js>"`, `Screenshot-View <path>`. The UI is
driven like a user: open the "Tabs" drawer first, then Settings/About/Check
now, etc.

Engine REST driver (`adb forward tcp:4096 tcp:4096`): derive the per-boot
Basic token from the canary's page-finished logcat line
(`auth_token=<urlencoded base64 of "opencode:<password>">` — decode with
`[uri]::UnescapeDataString` then `FromBase64String`; release builds do not
log it). A stale token just 401s — re-derive after any engine respawn.

## T6–T9 — core round-trips

| ID | Check | Command / action | Expected |
| -- | ----- | ---------------- | -------- |
| T6 | cold start | launch app | engine bind line in logcat, UI loads at `127.0.0.1:4096` with the official interface |
| T7 | chat round-trip | free-tier model prompt | streamed reply, no version-gate error |
| T8 | workspaces | open a workspace dir | file tree + reads work |
| T9 | pty | run a command in the in-app terminal | output streams; process survives task-away |

## Git battery (the shipped `libgit.so`)

Inside a workspace directory the user opened:

1. `vcs.init` via the app: logcat shows `git init` spawn from `.../bin/git`;
   repo is created.
2. Existing-repo detection: open a directory that already has a repo — the
   app shows status without re-initializing.
3. AI/shell `git status`, then stage one file (`git add`), then `git commit`
   — commits must succeed with the default identity `OpenCode
   <opencode@localhost>` (verify with `git log --format='%an %ae'`).
4. `git config --global user.name "F X"` then a second commit: author/source
   must switch (proves the SYSTEM-scope fallback yields to user config).
5. Worktrees: create a worktree from the app's workspace menu; then remove.
6. HTTPS remote: `git clone https://github.com/sst/opencode` into the
   workspace (exercises `git-remote-https` symlink + CA bundle
   `files/cacert.pem`).

Capture logcat for every item: `adb logcat -d -s OpenCode* engine* pty*`.

## T18 — engine exit budget

Suspend the engine (background the app for >30 min, or `adb shell am kill ai.opencode.android`).
Expected: logcat records the exit with a code, the supervisor backoff-respawns
within its budget of 5, UI reconnects.

## T19 — model catalog refresh

Open Settings → Providers/Models refreshed from the live catalog. Expected:
requests hit `opencode.ai`/models.dev and the catalog list updates (or a
graceful offline fallback).

## T20 — in-app updates (GitHub Releases)

Release side: create a **newer** versionCode release in `FXYT/OpenCodeAndroid`
with the signed APK asset (GitHub auto-attaches the `digest` the updater
reads; a release whose asset has no digest must be REFUSED by the app — test
that refusal with a digest-stripped asset first, then the real one).

In app: Settings → Updates → Check → Download → Install → Profile pause confirmation →
device reboots the installer → app relaunches on the new version with user
data intact (sessions list still present = data preserved).

## Performance

Record after everything else passes:

- cold start time: tap icon → first paint (`logcat` ActivityManager start)
- RSS of engine process: `adb shell dumpsys meminfo ai.opencode.android`
- APK / installed / native lib sizes: `adb shell pm path` + `du`-equivalent.

## Only after all evidence lands

Rewrite `AUDIT.md` with per-item evidence (device-verified / source-reviewed /
pending / not-applicable), re-verify the fresh signed release APK checksum
matches the installed artifact, and finalize the release on GitHub.
