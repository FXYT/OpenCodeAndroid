# OpenCode Android 2.3.1 — Terminal, Workspace, Help and About

Status report for the overhaul build. Date: 2026-12-08 (size/security pass);
2.3.1 patch record in §16.

- Package: `ai.opencode.android` (renamed from `com.fx.opencode`)
- Version: `2.3.1` (`versionCode 7`)
- Visible label: `OpenCode`
- minSdk 26, targetSdk 36, compileSdk 36
- Native ABIs: `arm64-v8a`, `x86_64`

Nothing in this report is marked "verified" without a screenshot, a device
read-back or a build artifact. Items that were only source-reviewed say so.

---

## 1. Terminal root-cause analysis

### 1.1 Symptom

The terminal showed a prompt, but typing appeared to do nothing. The prompt was
often a restored scrollback buffer, not a live shell. On other runs the app
showed a white page until the engine finished warming up.

### 1.2 Root causes

**A. The engine service was stopped by Android while the app was backgrounded.**

Logcat showed:

```
ActivityManager: Stopping service due to app idle ... EngineService
```

The service was a background service. Android killed it, the engine child died,
and every PTY died with it. The terminal UI restored its serialized buffer, so
the prompt still looked alive. Keystrokes went to a dead websocket.

Fix: `EngineService` is now a foreground service with type `specialUse` and an
ongoing, low-importance notification. Verified on the emulator:

```
isForeground=true foregroundId=1
foregroundNoti=Notification(channel=opencode-engine ...)
```

It survives Home, and swipe-away removes the service, notification and engine
child together.

**B. Android cannot use the desktop PTY backend.**

- `bun-pty` has no bionic build.
- Android 10+ W^X blocks executing binaries from app-writable storage at
  targetSdk 29+. Only APK-bundled `lib*.so` files can be executed.
- The engine's bionic build cannot open raw TCP sockets (`Bun.connect` rejects
  even a live loopback listener; `node:net` never completes a connect).

Fix: the app hosts an in-process PTY broker (`PtyBroker.kt` +
`libopencodepty.so`). The engine talks to it over loopback HTTP with NDJSON
control frames and raw byte streams. The broker owns the real pty master and
spawns `/system/bin/sh -l`. Every broker request now carries a per-process
256-bit token (`x-opencode-pty-token`, generated in `PtyBroker`, passed to the
engine only via `OPENCODE_ANDROID_PTY_BROKER_TOKEN`); unauthenticated requests
get `401`. Verified end-to-end: Terminal 1 prompt `~/workspace $` on the new
build (`emu-71-terminal.png`).

**C. Cold start could leave `#root` empty.**

The engine published its bind line while the UI assets were still warming. The
WebView's module-script requests were reset (`net::ERR_CONNECTION_RESET`) and the
page never mounted. A `verifyUiMounted` check now runs 2 s after
`onPageFinished`, reloads with a cache-busting query up to twice, and resets its
retry budget for each new engine lifetime. Cold start now reaches Home on the
emulator (about 2 minutes on this 2 GB, 2-vCPU AVD).

**D. The prompt showed a long internal Android path.**

Android's mksh does not expand bash-style `\w` in `PS1`. `HOME` is anchored at
the parent of the selected workspace and `PS1` calls a small mksh function that
prints `~`, `~/Documents` or the real path. The shell's cwd is unchanged; only
the display is shortened.

**E. The UI's implicit project cwd overrode the workspace setting.**

`packages/core/src/pty.ts` now reads the Terminal & Workspace sync file for
every new terminal on Android and gives it precedence over the cwd sent by the
UI. A change applies without restarting the engine.

**F. Input on the 2 GB emulator was delayed, not lost.**

During one run, text and Enter appeared to be ignored for several minutes.
Logcat showed the global event stream reconnecting repeatedly and
`server thrashing detected`. The emulator was starved (2 vCPU, 2 GB, software
GPU). After it settled, every queued key event executed:

```
~/workspace $ echo INPUT_OK_123
INPUT_OK_123
~/workspace $
```

This is recorded as an emulator performance limitation, not a proven input
defect. Physical-device input is still the acceptance test.

### 1.3 Terminal architecture

```
WebView (Solid UI, ghostty-web 0.3.0 canvas terminal)
  │  onData → websocket /api/pty/:id/connect
  ▼
libopencode.so (Bun engine, separate process)
  │  HTTP loopback, NDJSON control + raw data streams
  ▼
PtyBroker.kt (app process) ── JNI ── libopencodepty.so
  │  forkpty + exec
  ▼
/system/bin/sh -l   (mksh, TERM=xterm-256color)
```

- PTY output is retained in a 2 MB ring buffer per session and replayed from an
  absolute cursor; exited sessions stay observable up to 25 entries.
- WebView input uses a hidden textarea inside a `contenteditable` container.
  `keydown` handles hardware keys, `beforeinput`/composition handles the Android
  IME, and duplicate events are suppressed.
- WebView 109 needs runtime polyfills (`Map.groupBy`, `Promise.withResolvers`,
  `Promise.try`, ES2023 array methods, `URL.canParse`, `AbortSignal.any`).

### 1.4 Evidence

| What | Evidence |
| --- | --- |
| Short prompt, live shell | `test-screenshots/emu-42-term.png` |
| Text + Enter + command output | `test-screenshots/emu-46-a.png` |
| Git in terminal | `test-screenshots/emu-48-git.png` |
| Bundled git helpers | `test-screenshots/emu-49-bin.png` |
| Toolchain probe | `test-screenshots/emu-47-tools.png` |
| Before (long path prompt) | `test-screenshots/emu-25-terminal1.png`, `emu-27-pwd.png` |
| Custom workspace prompt | `test-screenshots/emu-33-term-default.png` |
| Inaccessible workspace error | `test-screenshots/emu-34-inacc.png` |

Earlier websocket-level PTY tests (not UI) verified pipes, redirection,
background jobs, heavy output, resize, Ctrl+C, and separate stdout/stderr.

---

## 2. Terminal & Workspace

- Settings → Preferences → **Terminal & Workspace**.
- Native Android directory picker (SAF). The tree id is mapped back to a real
  filesystem path; the shell needs a POSIX path, not a document URI.
- The chosen folder is persisted in `shared_prefs/opencode-android.xml`
  (`terminal.workspace`) and mirrored to
  `files/terminal-workspace` for the engine.
- The active directory is shown as a readable label (`Internal storage/Documents`).
- **Restore default** returns to `~/workspace` and clears the sync file.
- Inaccessible or revoked folders produce an explicit error:
  "The shell cannot access this folder. Choose it again, or restore the default
  workspace." There is no silent fallback.
- Verified on the emulator: pick Documents → new terminal shows `~/Documents $`;
  restart app → still `~/Documents $`; restore default → `~/workspace $`;
  persistence file cleared.

Android storage note shown in the UI: shared-storage folders can be readable
while still refusing `access(X_OK)` through FUSE, so validation uses
`statSync().isDirectory()` and lets spawn report the real failure.

Evidence: `emu-33-*`, `emu-34-inacc.png`, `emu-33-persist-term.png`.

---

## 3. Help & support

- Every Help entry point (drawer and mobile titlebar) opens the same
  "Help & support" dialog.
- Two destinations, each with its authentic logo:
  - **Discord** → `https://discord.com/invite/opencode`
  - **Telegram** → `https://t.me/OpenCodeAndroid`
- Links use the system browser as a fallback when the app is not installed.
  The Discord destination is unchanged.
- Verified on the emulator by opening both from the dialog; Telegram resolved to
  `t.me/OpenCodeAndroid` in Chrome.

Evidence: `test-screenshots/emu-34-help.png`, `emu-30-help.png`,
`emu-30-discord*.png`, `emu-30-telegram*.png`.

---

## 4. About

- Ground-up layout: wordmark, "ANDROID" divider, one-line description,
  version / engine / license chips, feature cards, developer card, link tiles,
  project section.
- Authentic brand SVGs: GitHub mark, Telegram paper plane, Instagram camera,
  OpenCode identity. No generic Lucide substitutes.
- Developer: Raushan, "Independent developer building OpenCode for Android",
  avatar, GitHub, Telegram, Instagram.
- Project: OpenCode Android, MIT, source repository, official OpenCode and
  upstream source links.
- Technical details: app version from `PackageManager` (`2.3.0 (6)`), engine
  version `2.2.0`, Android 13 / API 33, WebView `109.0.5414.123` on the emulator.

- Project body reworded: "An Android build that tracks the official OpenCode
  source…" (no "custom build" branding anywhere; no Custom-build badge).
- All four destinations re-verified clickable on the emulator build:
  GitHub `FXYT/OpenCodeAndroid`, Telegram `@OpenCodeAndroid`, Instagram
  `@_raushan_yt_`, Website `opencodeandroid.space-z.ai`.

**Approval status: APPROVED by explicit user sign-off (2026-12-09)** on the
final 2.3.1 captures (`about-231-top.png`, `about-231-dev.png`,
`about-231-project.png`; see §16.5). Earlier captures:
`emu-77-about-top.png`, `emu-78-about-dev.png`, `emu-79-about-project.png`.

---

## 5. Website link and domain-change strategy

- Tile label: `opencodeandroid.space-z.ai`, globe icon, opens the site in the
  browser.
- Resolution is in `packages/app/src/runtime/links.ts`:
  1. compiled-in HTTPS URL is the safe default;
  2. last valid value is cached locally;
  3. a GitHub-hosted JSON config
     (`https://raw.githubusercontent.com/FXYT/OpenCodeAndroid/main/website.json`)
     can change the URL without rebuilding the APK;
  4. only HTTPS URLs on the allowlist are accepted;
  5. offline or invalid config falls back to the cached/compiled value.
- End-to-end verified in both directions without an APK rebuild: temporarily
  pointed the config at `https://example.com/`, remounted About, saw `example.com`;
  reverted to the real domain, saw `opencodeandroid.space-z.ai` again.

Evidence: `emu-35-about-web2.png`, `emu-36-about-dev.png`, `emu-61-about-web.png`.

---

## 6. Runtimes and toolchains

Verified inside the app terminal on the emulator:

| Tool | Status | Evidence |
| --- | --- | --- |
| `/system/bin/sh` (mksh) | Working | prompt + commands |
| Toybox / Android system utilities | Working | `ls`, `pwd`, `echo` |
| Git 2.56.0 | Working | `git --version` |
| Git HTTP(S)/FTP remotes | Bundled | `files/bin/git-remote-*` |
| Python / pip | Not available | `which python3` empty |
| Node / npm | Not available | `which node` empty |
| Rust / cargo | Not available | `which rustc cargo` empty |
| GCC / Clang | Not available | `which gcc clang` empty |
| CMake / Make | Not available | `which cmake make` empty |

Why the rest are not bundled:

- Android 10+ W^X at targetSdk 29+ blocks `exec` from app-writable storage.
  A downloaded or extracted toolchain cannot run. Only APK-bundled `lib*.so`
  binaries can be executed.
- Shipping Python + Node + Rust + LLVM as `lib*.so` would add hundreds of MB and
  a large maintenance surface. It is not implemented in this build.
- There are therefore no `pip`, `npm` or `cargo` package managers in the
  terminal. This is stated here rather than hidden.
- Rust/C++ profiling for hot paths was not performed; there is no measured
  justification yet, so no native rewrite was attempted.

The engine itself is a Bun-compiled native library; that does not expose a
`node` or `bun` CLI in the terminal.

---

## 7. Security and platform behavior

Implemented and verified in source/build (2026-12-08 pass):

- Foreground service with `specialUse` type and ongoing notification.
- `android:allowBackup="false"`, network security config, non-exported service
  and receivers, exported launcher activity only.
- **PTY broker token authentication** (see §1.2B): per-process secret, `401` on
  missing/wrong token, engine is the only holder.
- **WebView hardening** (`MainActivity.kt`): `allowFileAccess=false`,
  `allowContentAccess=false`, file-URL access off, universal access off,
  automatic windows off, geolocation off, `MIXED_CONTENT_NEVER_ALLOW`.
  Release builds no longer forward WebView console messages to logcat
  (debug builds only); page-finish logging keeps the auth token redacted.
- **External-link scheme allowlist** (`Bridge.openUrl`): only
  `http/https/mailto/tel` are handed to the system; `intent:`, `file:` and
  `javascript:` URIs from page content are dropped.
- **R8 release shrinking**: `isMinifyEnabled=true`, `isShrinkResources=true`,
  packaging excludes for `META-INF/*.version` and Kotlin tooling metadata.
  Keep rules for the `@JavascriptInterface` Bridge methods and the JNI
  `OpenCodePtyNative` class. `classes.dex` fell from 2,169 KB to 95 KB.
  Native `.so` files were already stripped (no `.symtab`/`.debug_*`); release
  symbol stripping (`stripReleaseDebugSymbols`) also runs.
- WebView debugging remains gated behind `FLAG_DEBUGGABLE` (release off).
- Updater hardening in `UpdateManager.kt`:
  - HTTPS-only download;
  - package name must be `ai.opencode.android`;
  - signing certificate digest must match;
  - incoming `versionCode` must be newer;
  - explicit `PENDING_USER_ACTION` handling.
- Package rename across manifest, Gradle namespace/applicationId, Kotlin
  packages, JNI symbols, ProGuard, FileProvider authority, deep links, updater,
  notifications and docs.

Not implemented / residual risk:

- No Android Keystore or `EncryptedSharedPreferences` wrapper. Provider API keys
  are stored by the engine in app-private storage (`auth.json`), protected by the
  Android app sandbox, not by a hardware-backed key.
- The remote `website.json` config is trusted via GitHub TLS + HTTPS-only
  allowlist validation in `links.ts`; there is no additional signature check on
  the JSON. A compromised repo could point the About tile at an arbitrary
  HTTPS site (the tile only opens a browser; it grants no app privileges).
- The build artifacts in this report are signed with the Android **debug**
  keystore, not a production release key.

---

## 8. Build artifacts

Built 2026-12-08 with both engines compiled **without JSC bytecode**
(`OPENCODE_BYTECODE=0`, env-gated in `packages/cli/script/build.ts`, default
still bytecode upstream) plus R8 shrinking:

Engine `libopencode.so` (uncompressed):

| ABI | Bytecode build | No-bytecode build | Δ |
| --- | ---: | ---: | ---: |
| x86_64 | 234,379,600 | 185,436,784 | −48,942,816 (−20.9%) |
| arm64-v8a | 228,991,352 | 179,970,424 | −49,020,928 (−21.4%) |

The `.bun` section shrank from ~109 MB to ~62 MB (x86_64), consistent with
dropping the duplicated JSC bytecode copy of the bundle + 24.5 MB brotli web
archive. Cold start on the emulator still reaches Home (see §9); no startup
regression was measurable on the 2 GB AVD and none is claimed for hardware.

Signed APKs (zipalign `-p 4`, apksigner v2+v3, debug keystore):

| Artifact | Size (bytes) | Before | ABIs | SHA-256 |
| --- | ---: | ---: | --- | --- |
| `app-release-universal-signed.apk` | 175,896,867 | 223,304,045 (−21.2%) | arm64-v8a + x86_64 | `71455737…9e1` |
| `app-release-arm64-v8a-signed.apk` | 86,661,063 | 110,680,081 (−21.7%) | arm64-v8a | `dd6ac503…ee4` |
| `app-release-x86_64-signed.apk` | 89,425,848 | 113,448,962 (−21.2%) | x86_64 | `bed8598d…3b9634` |

Hashes above are the final 2026-12-08 artifacts (PTY native fixes, SAF Open
Project picker, updater asset/cancel, `GIT_PAGER=cat`, Preview shiki-js
fallback); sizes unchanged because the native/dex deltas are small.

x86_64 APK composition (top entries, uncompressed/compressed in the trimmed
per-ABI APK): `libopencode.so` 185,362,768 / 83,012,859, `librg.so`
5,408,904 / 2,156,737, `libgit.so` 4,083,008 / 2,048,036, `libgitremote.so`
3,981,064 / 2,011,597, `classes.dex` 95,144 / 45,284. The engine ELF
dominates; further large wins would need upstream bundle/web-archive
reductions, not app-side stripping (already stripped, minified, R8-shrunk).

Common badging: `package=ai.opencode.android`, `versionCode=6`,
`versionName=2.3.0`, label `OpenCode`, minSdk 26, targetSdk 36.
Certificate SHA-256:
`32b44b2d6ffd0535ee5df83256b3e74816cd2820a50f9f89a9fa29bcb65cb450`.

Install notes:

- The old universal 223 MB APK previously failed to install on the 2 GB
  emulator with `Failure calling service package: Broken pipe (32)`. The
  per-ABI x86_64 APK (89.4 MB) installs cleanly (`Success`, data preserved)
  and is the emulator test artifact. Universal install on this AVD was not
  re-attempted.
- The arm64 APK has not been installed on physical hardware in this session;
  the Redmi was offline.

---

## 9. Test matrix

| Test | Environment | Result | Evidence |
| --- | --- | --- | --- |
| Terminal text + Enter + output | Android 13 x86_64 emulator | Pass (after emulator lag cleared) | `emu-46-a.png` |
| Short prompt `~/workspace` | same | Pass | `emu-42-term.png` |
| Custom workspace + persistence | same | Pass | `emu-33-persist-term.png` |
| Restore default | same | Pass | `emu-33-reset.png` |
| Inaccessible folder error | same | Pass | `emu-34-inacc.png` |
| Help dialog Discord/Telegram | same | Pass | `emu-34-help.png` |
| Git init/add/commit/log/status in terminal | same (PTY websocket) | Pass; `git log` initially failed on missing `less` pager, fixed with `GIT_PAGER=cat`/`PAGER=cat` in engine env, retest shows `6b65ccb (HEAD -> master) init`, clean status | `pty-git-test2.py` run 2026-12-08 |
| Open Project via native SAF picker | same | Pass; picker now uses Android DocumentsUI (shared storage visible), picked Documents → project added, Home filtered to Documents. Previously the in-server dialog started at the engine HOME and could only show the workspace subtree | `emu-82-projects-menu.png`, `emu-84-saf-picker2.png`, `emu-85-saf-allow.png`, `emu-86-project-added.png` |
| PTY native EINTR/EAGAIN/wait/close | same | Implemented (retry loops, heap-buffer read, blocking reap in close); terminal spawn + Git flow exercised on the new native lib | Git flow above; signal-interrupt unit scenario not isolated |
| Idle memory | same | App process PSS 54,124 KB; engine process PSS 396,428 KB at Home idle (2 GB AVD; includes mmap-shared engine image) | `dumpsys meminfo` 2026-12-08 |
| File Preview (Changes → Open file) | same | Was blank: Pierre `highlights` wasm sync-compile refused on Chrome 109 main thread. Fixed via shiki-js fallback + TextMate theme registration; content now renders in debug and final release builds | `emu-99-preview.png` (blank, before), `emu-108-preview-fixed2.png` (debug, after), `emu-109-preview-release.png` (release, after) |
| Terminal clipboard pill (real long-press) | same | Pill (Copy/Paste/Select all) opens under adb long-press; app pid constant throughout, no ANR/crash. Content round-trip not conclusively shown under synthetic tap timing | `emu-92-longpress2.png`, `emu-94-copypaste.png` |
| About website remote config | same | Pass, both directions | `emu-35-about-web2.png`, `emu-61-about-web.png` |
| Foreground engine service | same | Pass | `dumpsys activity services` |
| Swipe-away cleanup | same | Pass | service/notification/child gone |
| Renderer crash recovery | same | Pass | `onRenderProcessGone` rebuild + `?oc_reload` |
| Cold start Home | same | Pass, ~2 min | `emu-40-home.png` |
| Cold start, no-bytecode + R8 build | same | Pass; `am start -W` TotalTime 8967 ms, engine spawned, `page finished` then Home rendered with data intact (arm64 engine build running concurrently, so absolute times are contention-inflated) | `emu-68-coldstart.png`, `emu-69-coldstart2.png` |
| PTY broker token auth | same | Pass; terminal spawns with token, prompt `~/workspace $` | `emu-71-terminal.png` |
| About (clean, reworded) | same | Pass; top/developer/project sections, no "Custom build" | `emu-77-about-top.png`, `emu-78-about-dev.png`, `emu-79-about-project.png` |
| Help dialog on new build | same | Pass | `emu-80-help.png` |
| Universal APK install | same | Blocked historically (broken pipe at 223 MB); not re-attempted at 175.9 MB | install log |
| Physical Redmi install | Redmi Note 10S | Blocked, USB offline | `adb devices` |
| ARM64 runtime | none | Not tested | build only |
| Updater guards | source + prior T20 run | Implemented, new guards not E2E | T20 evidence for old flow |
| Python/Node/Rust/C++ | terminal | Not available | `emu-47-tools.png` |

Emulator limits: 2 vCPU, 2 GB RAM, software GPU, 720×1560 @320. It produced
multi-minute input/render stalls and repeated event-stream reconnects under
load. Those are recorded as environment limitations; they must not be presented
as hardware results.

---

## 10. Modified files

Git status at the time of this report (the repository was already dirty; nothing
was reset or overwritten):

```
 M packages/android/AUDIT.md
 M packages/android/DEVICE-TEST-RUNBOOK.md
 M packages/android/README.md
 M packages/android/app/build.gradle.kts
 M packages/android/app/proguard-rules.pro
 M packages/android/app/src/main/AndroidManifest.xml
 D packages/android/app/src/main/java/com/fx/opencode/Bridge.kt
 D packages/android/app/src/main/java/com/fx/opencode/EngineService.kt
 D packages/android/app/src/main/java/com/fx/opencode/MainActivity.kt
 D packages/android/app/src/main/java/com/fx/opencode/OpenCodePtyNative.kt
 D packages/android/app/src/main/java/com/fx/opencode/PtyBroker.kt
 D packages/android/app/src/main/java/com/fx/opencode/UpdateManager.kt
 D packages/android/app/src/main/java/com/fx/opencode/UpdateResultReceiver.kt
 M packages/android/app/src/main/native/opencodepty.c
 M packages/android/app/src/main/res/values/strings.xml
 M packages/app/src/custom-elements.d.ts
 M packages/app/src/home/projects/controller.tsx
 M packages/app/src/runtime/i18n/en.ts
 M packages/app/src/runtime/platform/android.ts
 M packages/app/src/runtime/polyfills.ts
 M packages/app/src/settings/about/about.tsx
 M packages/app/src/settings/pages.ts
 M packages/app/src/settings/route.ts
 M packages/app/src/settings/settings.css
 M packages/app/src/settings/shell.tsx
 M packages/app/src/shell/titlebar/titlebar.tsx
 M packages/app/vite.config.ts
 M packages/core/src/pty.ts
 M packages/core/src/pty/pty.android.ts
 M packages/ui/src/icons/icon/additional-icons.ts
?? packages/android/app/src/main/java/ai/          (renamed package)
?? packages/app/src/help/                          (support dialog)
?? packages/app/src/runtime/links.ts               (website resolution)
?? packages/app/src/runtime/terminal-workspace.ts  (Android workspace bridge)
?? packages/app/src/settings/terminal/             (Terminal & Workspace page)
?? website.json
```

New Kotlin files: `Bridge.kt`, `EngineService.kt`, `MainActivity.kt`,
`OpenCodePtyNative.kt`, `PtyBroker.kt`, `TerminalWorkspace.kt`,
`UpdateManager.kt`, `UpdateResultReceiver.kt` under
`app/src/main/java/ai/opencode/android/`.

New UI files: `help/support-dialog.tsx`, `help/support-dialog.css`,
`settings/terminal/terminal.tsx`, `settings/terminal/terminal.css`,
`runtime/links.ts`, `runtime/terminal-workspace.ts`.

---

## 11. Status table

| Area | Status | Notes |
| --- | --- | --- |
| Foreground engine service | **COMPLETED AND VERIFIED** | emulator, survives background |
| PTY transport (broker) | **COMPLETED AND VERIFIED** | websocket tests + UI commands |
| Terminal keyboard input | **COMPLETED AND VERIFIED** | text, Enter, output; emulator lag documented |
| Short workspace prompt | **COMPLETED AND VERIFIED** | `~/workspace`, `~/Documents` |
| Terminal & Workspace picker | **COMPLETED AND VERIFIED** | persist, reset, error state |
| Help dialog (Discord/Telegram) | **COMPLETED AND VERIFIED** | both links open |
| About redesign | **COMPLETED AND VERIFIED (emulator)** | approved by explicit user sign-off 2026-12-09 on final 2.3.1 captures |
| Website remote config | **COMPLETED AND VERIFIED** | both directions, no rebuild |
| Package rename | **COMPLETED AND VERIFIED (build)** | no stale `com.fx.opencode` in app sources |
| Per-ABI builds | **COMPLETED AND VERIFIED (build)** | arm64 + x86_64 signed |
| Updater guards | **COMPLETED AND VERIFIED (emulator)** | live E2E 2.2.3→2.3.0 and 2.3.0→2.3.1; see §16 |
| Physical Redmi verification | **BLOCKED** | USB offline |
| ARM64 runtime verification | **BLOCKED** | no device attached |
| Universal APK emulator install | **BLOCKED** | 223 MB install broken pipe; 175.9 MB not re-attempted |
| Python/Node/Rust/C++ toolchains | **NOT STARTED** | W^X + size; documented |
| Git toolchain | **COMPLETED AND VERIFIED (emulator)** | init/add/commit/log/status in terminal; HTTPS clone not retested this pass |
| Open Project picker | **COMPLETED AND VERIFIED (emulator)** | native SAF picker replaces HOME-bound server dialog; Documents added as project |
| Updater asset selection + cancel | **COMPLETED AND VERIFIED (emulator)** | universal-asset selection proven live against the multi-APK 2.3.0/2.3.1 releases; real disconnect-on-cancel (no contract cancel status, emits terminal error) |
| Keystore-backed API keys | **NOT STARTED** | app-private storage only |
| PTY broker authentication | **COMPLETED AND VERIFIED** | per-process token, terminal spawns on new build |
| APK size optimization | **COMPLETED AND VERIFIED (build+emulator)** | −21% all artifacts; no-bytecode engines both ABIs |
| WebView/file-access hardening | **IMPLEMENTED, TESTING PENDING (hardware)** | source + emulator smoke (Home/terminal/About/Help work) |
| R8 minify/shrink | **COMPLETED AND VERIFIED (build+emulator)** | dex 2,169 KB → 95 KB; bridge/JNI keeps verified by running app |
| Rust/C++ profiling | **NOT STARTED** | no measured justification |
| About explicit approval | **COMPLETED** | user sign-off recorded 2026-12-09 |

---

## 12. Blockers and next steps

1. Reconnect the Redmi (`w4hyzpsszprgibsk` was `offline`).
2. Resolve the existing `ai.opencode.android` signer/installer conflict without
   destructive uninstall; verify whether the installed 0.1.1 app can be updated
   or must be removed with user consent.
3. Install the arm64 APK and re-run: terminal input, workspace picker, Help,
   About, foreground service, cold start.
4. Re-run the updater end-to-end with the new package/signer/version guards.
5. Broker authentication is done. Decide whether to add Keystore-backed
   secrets storage for provider API keys.
6. Only after hardware verification: mark ARM64 and physical-device rows as
   verified, and publish. Re-run the no-bytecode startup comparison on the
   Redmi (the emulator AVD is too slow/contention-bound for a fair A/B).
7. Obtain explicit approval for the About design before calling it accepted.
8. The truncated size/security requirement was superseded by the full master
   directive received 2026-12-08 (§14 register below); no remainder is outstanding.

---

## 14. Master register (directive of 2026-12-08, §§2–28)

Consolidated against source, this report, AUDIT.md and emulator evidence.
Statuses use the directive vocabulary. Nothing below is silently dropped.

| Directive area | Implementation | Observed behaviour | Status |
| --- | --- | --- | --- |
| §2 Local engine, no Termux/PC/VPS dependency | Bundled Bun engine `libopencode.so` via foreground service; WebView UI served from engine loopback | Runs standalone on emulator from sideloaded APK | Completed and physically verified (emulator only) |
| §3 Full OpenCode functionality preserved | Upstream UI/engine unchanged except Android platform layer | Sessions/models/providers are upstream code paths; provider streaming not retested this pass (real provider credentials) | Implemented but not physically verified (this pass) |
| §4 Terminal: real exec, PTY, signals, resize | `PtyBroker` + `libopencodepty.so`, token-authenticated; EINTR/EAGAIN/wait/close defects fixed 2026-12-08 | Commands execute, Git flow works, prompt `~/workspace $`; long-running/interactive apps not exhaustively retested | Completed and physically verified (emulator, core paths) |
| §4.3 Python/Node/Rust/C/C++ toolchains | Not bundled | `which python3/node/rustc/gcc/cmake` empty (documented §6). W^X at targetSdk 36 blocks exec from writable storage; only APK `lib*.so` executables run — a future on-demand module would have to ship signed `lib*.so` runtimes, hundreds of MB | Blocked by documented technical limitation |
| §5/6 Workspace + Open Project | Terminal workspace via SAF + All-files grant (verified earlier); Open Project now also SAF (2026-12-08) | Both pickers show shared storage; chosen folder becomes cwd/project; persistence/restore verified earlier for terminal | Completed and physically verified (emulator) |
| §7 Performance, Rust/C++ profiling | No rewrite; native PTY only | Idle PSS measured (§9); no benchmark justifies a Rust/C++ rewrite yet; cold start TotalTime 4586–5083 ms on AVD (contention-dependent) | Partially implemented |
| §8 Crashes/Preview/clipboard | Clipboard pill fix in tree (AUDIT §4 #16/#22); renderer recovery verified. Preview root cause found 2026-12-08: Pierre's `highlights` backend synchronously compiles wasm on the main thread, refused by Chrome 109 (`WebAssembly.Compile is disallowed on the main thread`); pane stayed blank. Fix in `packages/session-ui/src/pierre/index.ts`: detect the refusal and fall back to Pierre's pure-JS `shiki-js` backend with the OpenCode palette registered as a TextMate theme | Preview reproduced blank, then fixed: file content renders with line numbers, no wasm/theme console errors (`emu-108`). Real-touch long-press opens the clipboard pill with no crash (pid constant); copy/paste content round-trip inconclusive under synthetic timing | Completed and physically verified (emulator, preview + pill open); clipboard round-trip partially implemented |
| §9 About | Redesign, authentic icons, Raushan identity, no "Custom build" copy | Renders correctly; all 4 links verified opening correct destinations; final 2.3.1 captures approved by explicit user sign-off 2026-12-09 | Completed and physically verified (emulator) |
| §10 Help Discord+Telegram | Support dialog, authentic icons, web fallback | Both destinations verified | Completed and physically verified (emulator) |
| §11 Website remote config | GitHub-hosted `website.json`, HTTPS allowlist, cache, offline fallback | Domain change exercised both directions without rebuild | Completed and physically verified (emulator) |
| §12 Package `ai.opencode.android` | Renamed everywhere (manifest/Gradle/Kotlin/JNI/R8/docs); label stays `OpenCode` | Build + badging verified; update-in-place across the ID change is impossible by Android design (new identity) — documented, not claimed otherwise | Completed and physically verified (build+emulator install) |
| §13 APK size | No-bytecode engines (−21%), R8/shrink, stripped natives, per-ABI APKs | Measured before/after in §8; emulator runs the x86_64 artifact | Completed and physically verified (build+emulator) |
| §14 Security/RE resistance | R8 keep-rule obfuscation, stripped symbols, token PTY auth, WebView hardening, scheme allowlist, updater signature+digest checks, `allowBackup=false` | Source/build verified; emulator smoke passes. No Keystore-backed API-key storage (engine `auth.json` in app sandbox only); `MANAGE_EXTERNAL_STORAGE`/`REQUEST_INSTALL_PACKAGES` are broad permissions justified in manifest comments | Partially implemented |
| §15 Updater | GitHub Releases via `UpdateManager` | Live E2E completed 2026-12-09 on both legs (2.2.3→2.3.0 baseline, then 2.3.0→2.3.1): discovery, download, SHA-256 + signature + version guards, PackageInstaller update, data preserved (§16) | Completed and physically verified (emulator) |
| §16 Git | Bundled Git 2.56 + helpers, `GIT_PAGER=cat` | init/add/commit/log/status real in terminal; clone/HTTPS/push not retested this pass | Completed and physically verified (emulator, local ops) |
| §17 Providers/models | Upstream provider layer untouched | Free-tier models/endpoints not probed this pass; no key required by design for free models | Implemented but not physically verified |
| §18 MCP/LSP/skills/commands | Upstream features untouched | Not exercised this pass | Implemented but not physically verified |
| §19 Android compatibility | minSdk 26 / targetSdk 36 | Verified only Android 13 x86_64 emulator; Android 10–12/14/15 + ARM64 hardware unverified | Partially implemented |
| §20 UI/UX | Upstream UI preserved; Android drawer/dialogs | Responsive on 720×1560 portrait; landscape/external keyboard not reverified this pass | Partially implemented |
| §21/22 Historical concerns | PTY EINTR/EAGAIN/wait/close fixed; supervisor `restarts` made `@Volatile`; ProGuard updated; filename encoding not re-audited | See §1.2B, §7 | Partially implemented |
| §23 Perf measurements | Cold start + idle PSS measured on 2 GB AVD | Battery/heavy-load/CPU profiles not measured; no invented numbers | Partially implemented |
| §24 Docs | This report + AUDIT/README updated; stale "exactly one APK asset" note superseded by universal-asset selection | — | Currently in progress (living document) |
| §27 Hardware verification | Redmi offline throughout | ARM64 runtime, real-touch clipboard, physical workspace/storage behaviour all pending | Blocked (device unavailable) |

Over-claims corrected in this pass: updater "asset count == 1" assumption
(which would silently never update a multi-APK release), PTY broker
"unauthenticated" residual (now token-authenticated), `git log` pager
failure, and Open Project HOME-bound picker.

---

## 15. Reproduction commands

```powershell
# Build (both ABIs)
.\gradlew.bat :app:assembleRelease --no-daemon

# Align + sign
& "$bt\zipalign.exe" -p -f 4 app-release-unsigned.apk app-release-universal-aligned.apk
& "$bt\apksigner.bat" sign --ks "$env:USERPROFILE\.android\debug.keystore" `
  --ks-pass pass:android --key-pass pass:android --ks-key-alias androiddebugkey `
  --out app-release-universal-signed.apk app-release-universal-aligned.apk

# Verify
& "$bt\aapt.exe" dump badging app-release-universal-signed.apk
& "$bt\apksigner.bat" verify --print-certs app-release-universal-signed.apk

# Terminal API (emulator)
adb root; adb forward tcp:4096 tcp:4096
# read OPENCODE_PASSWORD from /proc/$(pidof libopencode.so)/environ
```

---

## 16. 2.3.1 patch record (2026-12-09)

Version `2.3.1` (`versionCode 7`), commit `ee8e3a3`, built and published by
[workflow run 48260305522](https://github.com/FXYT/OpenCodeAndroid/actions/runs/48260305522)
(success) at `2026-12-09T08:28:22Z`:
[release 2.3.1](https://github.com/FXYT/OpenCodeAndroid/releases/tag/2.3.1).

| Asset | Bytes | SHA-256 |
| --- | --- | --- |
| `OpenCode-2.3.1-universal.apk` | 175,905,115 | `02462945252dda1c656d647ea7f54d2dee80e005a5d84b376d555a554c279af9` |
| `OpenCode-2.3.1-x86_64.apk` | 89,434,096 | `e5053886d9e4d149d22e9bbd8f5b4792928d1dfad5740040feeed7fe7e8a7f87` |
| `OpenCode-2.3.1-arm64-v8a.apk` | 86,669,311 | `81834ccd127eb22057ed5eb6ead36f7ab8963271f4fd9d56070e5e6e58898a2f` |

`SHA256SUMS.txt` (attached to the release) covers all three. Locally
re-verified after download: universal hash matches `SHA256SUMS.txt` and the
GitHub asset digest; `apksigner verify` certificate SHA-256
`32b44b2d6ffd0535ee5df83256b3e74816cd2820a50f9f89a9fa29bcb65cb450`; badging
`ai.opencode.android`, `versionCode='7'`, `versionName='2.3.1'`, minSdk 26,
targetSdk 36. Universal is 4,096 B smaller than 2.3.0 (removed CSS fallback);
no features removed.

### 16.1 Inline-code fix (WebView 109)

Root cause carried from 2.3.0 triage: the `chrome109` CSS target lowered
`color-mix()` to `background: var(--v2-text-text-base)` (solid #fafafa), so
inline code was invisible on stock Android 13 WebView. Fix:
`--v2-background-bg-inline-code` token (`--v2-alpha-dark-8` light /
`--v2-alpha-light-8` dark) used directly by
`packages/session-ui/src/components/markdown.css`; verified in compiled CSS
(fallback-free `background: var(--v2-background-bg-inline-code)`) and on the
shipping build: `preview-smoke.md` inline code computes to
`rgba(255, 255, 255, 0.08)` background vs `rgb(250, 250, 250)` text
(`upd-39.png`).

### 16.2 Android update-dialog copy

2.3.0's UI showed the desktop "Move from Beta to Stable … disk image" dialog
for Android updates (`upd-28.png`, reproduced live during the E2E below).
`packages/gui-plugins/src/updater/actions.tsx` now branches on
`ctx.app.platform !== "desktop" && ctx.app.packaged` to Android copy
("Update available — Download OpenCode {{version}} now. Android will ask you
to install it, and your sessions and settings are kept."). Verified on the
shipping 2.3.1 UI by dispatching the same `opencode-android-update`
`download-required` event the shell sends (`upd-40.png`); desktop copy and
behaviour unchanged. `packages/plugin` icon catalog regenerated
(`instagram`, `opencode`, `telegram` were missing from the shipped snapshot).

### 16.3 Updater E2E — 2.3.0 → 2.3.1 (emulator, CI artifact)

Settings → Preferences → Updates → Check now on the installed 2.3.0
discovered 2.3.1 (`upd-28.png`); Download fetched exactly 175,905,115 B to
`cache/opencode-2.3.1.apk` (in-app SHA-256/signature/version guards passed);
Android's PackageInstaller asked "Do you want to update this app?"
(`upd-32.png`; the one-time "allow installs from this source" gate was
already granted during the 2.2.3→2.3.0 leg). Result: `versionCode=7`,
`versionName=2.3.1`, `firstInstallTime` preserved (2026-12-03), installed
`base.apk` SHA-256 byte-identical to the published universal asset
(`02462945252dda1c656d647ea7f54d2dee80e005a5d84b376d555a554c279af9`).
The 2.2.3→2.3.0 baseline leg passed earlier the same day (`upd-14`–`upd-21`).
Data preserved across the update: "Terminal test" workspace/session and tabs
(`upd-33.png`).

### 16.4 Notification control panel — shipping-build smoke

On the CI 2.3.1 build (Android 13 emulator): collapsed shade shows
"OpenCode — Engine running · No active terminals" (`notif-01.png`); expanded
shows **Acquire wake lock** / **Exit** actions (`notif-02.png`).
Acquire → label flips to "Release wake lock" and `dumpsys power` shows the
wake lock held (ref count 1) (`notif-03.png`); Release → label flips back and
ref count 0 (`notif-04.png`). After respawning Terminal 1 (`echo` executed,
`notif-07.png`) the shade reads "Engine running · 1 active terminal"
(`notif-09.png`, `notif-10.png`; `android.text` confirmed via
`dumpsys notification`). **Exit** from the shade stopped app (pid 7845) and
engine (pid 8023), removed the notification record, and left no zombie entry
(`notif-11.png`). Cold relaunch respawned cleanly (app 8614, engine 8691,
notification "Engine running"); after a full emulator restart the app
relaunched again (3249/3397) with Home, the "Terminal test" session and tabs
intact (`about-231-home.png`).

### 16.5 About / Help (2.3.1)

Final captures on the shipping build for approval:
`about-231-top.png` (v2.3.1 chip), `about-231-dev.png` (Raushan developer
card; GitHub/Telegram/Instagram authentic icons and handles),
`about-231-project.png` (Technical details: App version 2.3.1 (7), Engine
2.2.0, Android 13 · API 33, x86_64, WebView 109.0.5414.123), `help-231.png`
(Discord + Telegram). **Approval status: APPROVED** — the user explicitly
approved the About design as-is on these captures (2026-12-09).

Unchanged limitations from §13/§14 stand (W^X toolchains, fff, provider
streaming untested without credentials, no physical ARM64/Redmi verification;
Redmi remained offline).

---

## 17. 2.3.2 consolidated fix record (2026-12-10)

Version `2.3.2` (`versionCode 8`). One release for the whole cycle; no
intermediate bumps were published.

### 17.1 Startup: ERR_CONNECTION_REFUSED gate + recovery

Root causes: (a) the WebView navigated as soon as the engine printed its
bind line, before authenticated readiness; (b) `lastLoaded` was recorded
before loading, so a transient refusal within one engine lifetime never
retried and the Chromium error page (URL + `auth_token` visible) stayed up;
(c) `onReceivedError` only logged. Fix in `MainActivity.kt`: startup state
machine — splash (logo + phase text) → authenticated health gate
(`GET /api/info`, Basic `opencode:<lifetime token>`, 250 ms polls, 120 s
budget) → navigate only on 200; main-frame errors/5xx re-enter the gate
(WebView hidden, splash shown); first-boot deadline shows error + Retry
while polling continues. Verified: cold launches ready in 17,378 ms /
18,684 ms / 21,685 ms (logcat `engine ready in`), Home reached, no error
page (`start-01/02/06/08.png`); `kill -9` of the engine recovers through
the supervisor + gate (`start-05/07/09.png` — splash correctly centered
with dark readable text after the color fix below). Token rotation proven:
old token `401`, new token `200` on `/api/info` after respawn. Bind check:
`/proc/net/tcp` shows only `127.0.0.1:4096` LISTEN.

Splash defects found by screenshot + pixel sampling and fixed: text views
lacked `Gravity.CENTER` (rendered at top), and `splash_text`/`splash_bg`
were authored `#RRGGBBAA` while Android parses `#AARRGGBB`
(`#161616ff` = alpha 0x16 pale lavender at 9% opacity; darkest text pixel
sampled #E2E2FA). Colors corrected in both day/night values; retested dark
on light (`start-09.png`).

### 17.2 Notification foreground policy

`EngineService` now promotes/demotes by requirement: terminals > 0, busy
agent sessions (`/api/session/active` polled every 30 s), engine not
running, wake lock held, or app backgrounded. Verified matrix on the
emulator: app visible + 0 terminals → no notification record, clean shade
(`policy-01.png`); backgrounded → "Engine running" (`policy-02.png`);
visible + terminal open → "Engine running · 1 active terminal"
(`policy-04/05.png` + `dumpsys notification` text). Exit/wake-lock verified
in §16.4 (unchanged code paths).

### 17.3 Automatic update checks + notifications

`UpdateManager`: persisted pending update (version/url/digest/name/notes)
survives process death; `check()` preserves a pending offer on network
error; `autoCheck()` on foreground return (15-min throttle); daily
inexact `AlarmManager` (`ELAPSED_REALTIME_WAKEUP`, 86,400,000 ms —
verified in `dumpsys alarm` as `ai.opencode.android.PERIODIC_UPDATE_CHECK`)
fires `UpdateAlarmReceiver` → blocking check; notifications throttled
(once per version per 7 days), 24 h "Later" snooze receiver, permission-
and setting-gated (`canPostNotifications`), download progress
notifications during install download. Settings → Updates gained an
"Update notifications" Switch (Bridge `updateNotificationsEnabled` /
`setUpdateNotificationsEnabled`): flipping writes
`notifications_enabled` to `opencode-updates` prefs (verified false→true
round-trip, `toggle-01.png`).

Offline replay verified: with TCP/443 dropped and a persisted simulated
pending (9.9.9), relaunch offers "Download OpenCode" with the Android
dialog (`pend-03/04.png`) and retains pending; a genuine online
up-to-date check clears it (prefs inspected). SHA-256/signature/version
guards and "never claim installed before PackageInstaller" unchanged from
§16.3. A startup crash found during testing (eager `getSharedPreferences`
in the `UpdateManager` property initializer, before Activity attach) was
fixed by lazy prefs + deferred `loadPending()`.

### 17.4 Terminal + workspace retest

- `pwd` → `/storage/emulated/0/Android/data/ai.opencode.android/files/workspace`
  behind `~/workspace $` prompt (`policy-04.png`).
- Pipes (`echo abc|tr a-z A-Z` → `ABC`), stderr (`ls: /nonexistent`), exit
  code (`EXIT:1`), Ctrl+C interrupts `sleep 30` (`^C`), Ctrl+D ends `cat`
  (`term-01…03.png`).
- Toolchains: `uname -m` = x86_64; `which python3 node rustc gcc g++`
  empty — W^X limitation stands, documented in release notes (§17.6).
- Git HTTPS: `git ls-remote https://github.com/octocat/Hello-World.git`
  returned refs on-device (`term-04.png`).
- Heavy load: 15 s `while true` spin + Ctrl+C; app pid constant
  (4951→4951), prompt responsive; PSS app 80,380 KB under load, 82,056 KB
  idle-ish; engine PSS 321,687 KB this run (2 GB AVD).
- Workspace: SAF picker (DocumentsUI) → Documents allowed → settings =
  Internal storage/Documents; new terminal `~/Documents $`,
  `pwd=/storage/emulated/0/Documents` (`ws-03/04/05.png`); Restore default
  → `~/workspace` verified. Picker initially paints blank for ~10 s on
  this AVD (DocumentsUI cold start) then lists normally.

### 17.5 Clipboard round-trip (was inconclusive since §9)

Root causes: (1) ghostty clears click-without-drag selections on mouseup,
so a long-press created no selection and Copy always failed with "no
selection"; (2) UI clipboard order trusted `navigator.clipboard` first —
WebView `writeText` can resolve without storing and `readText` can resolve
empty, skipping the working shell bridge (proven via CDP:
`writeClipboard`/`readClipboard` round-tripped `roundtrip-test-42`).
Fixes in `clipboard-bar.tsx`: bridge-first copy/paste; on pill-open
pointer-up, programmatically select the word at the press point
(`selectLines` + word-span `select`, deferred 50 ms past ghostty's
mouseup clear; a synthetic double-click was tried and rejected because
ghostty's click handler auto-copies and clobbered the clipboard with the
prompt word). Verified: long-press selects `clipboard-marker-123`
(highlighted, `clip-17.png`), pill Copy puts the exact word in the system
clipboard (bridge read-back), pill Paste inserts it at the prompt
(`clip-18.png`). `gui-plugins` typecheck clean (1,185 files); oxlint
native binding is broken in this environment (`MODULE_NOT_FOUND`), so
lint could not run locally — CI does not gate on it either.

### 17.6 Security notes for this cycle

- Auth token: per-engine-lifetime random secret (43 chars), rotated on
  every spawn; screenshot exposure is bounded to that lifetime and to
  loopback; old tokens verified `401`. Error/log paths now redact
  `auth_token` and Basic credentials (WebView client + engine stdout
  scrub). Recommended rotation = restart the engine (any respawn rotates).
- Keystore-backed API keys: still not implemented — engine `auth.json`
  lives in app-private storage; implementing sealed storage around the
  engine's own credential files was assessed and deferred (would require
  engine-side changes; no fake claims made). Signing identity remains the
  long-lived release key (CI secret) for in-place updates.

### 17.7 Limitations carried into 2.3.2

Physical ARM64/Redmi and API 26–28/34–36 remain unverified (Redmi
offline). Toolchains remain blocked by W^X (documented, with `which`
evidence). Provider streaming untested (no credentials). Daily alarm is
inexact under battery policy. No Rust/C++ additions: the measurable costs
are the Bun engine image/startup (≈18–22 s to authenticated readiness on
the 2 GB AVD) and WebView rendering; the PTY path is already native C, and
no separable hot spot justified new native surface this cycle.

### 17.8 Published-artifact verification (addendum, 2026-12-10)

CI [run 48529177890](https://github.com/FXYT/OpenCodeAndroid/actions/runs/48529177890)
succeeded; [release 2.3.2](https://github.com/FXYT/OpenCodeAndroid/releases/tag/2.3.2)
published 2026-12-10T10:56:22Z from `22bb7c9`:

| Asset | Bytes | SHA-256 |
| --- | --- | --- |
| `OpenCode-2.3.2-universal.apk` | 175,913,307 | `cd366cd7b9ced8588909800837df78875c2f6e0090822cccb2380adcdd024bd9` |
| `OpenCode-2.3.2-x86_64.apk` | 89,442,288 | `2815f8146be3fa55e64520ef970b5ea6217743e4dc5b1f1dfd513d977a9ec362` |
| `OpenCode-2.3.2-arm64-v8a.apk` | 86,673,407 | `f99b4267d843a70593e6d54d35cb9b8040d9e9ce7517b00d2cf22fa71f9be3e3` |

Locally re-verified after download: universal hash matches
`SHA256SUMS.txt` and the GitHub asset digest; certificate
`32b44b2d…a50f9f89a9fa29bcb65cb450`; badging `versionCode='8'`,
`versionName='2.3.2'`, minSdk 26, targetSdk 36. Universal grew 4,096 B vs
2.3.1 (new native code/resources); no features removed.

**Update notification (live):** with the 2.3.1-versioned new-code build
installed, a foreground check discovered 2.3.2 and posted "OpenCode 2.3.2
is available" with release-name text and full notes in big-text
(`upd-notif-01.png`, `dumpsys notification` android.title/text/bigText).
Tapping **Update now** opened the app onto the persisted "Download
OpenCode" offer; **Later** set `snooze_until` (+24 h) and dismissed the
notification (prefs inspected, `upd-notif-04/05.png`). One nuance found:
after clearing the notified throttle keys, the repost needed an explicit
check trigger in this test (the page-start check is deduped against the
replayed state); foreground `autoCheck`, the daily alarm and manual
checks all post through the same path.

**Updater E2E 2.3.1 → 2.3.2 (published artifacts):** installed published
2.3.1 universal (`02462945252dda1c…`, hash-verified), Settings → Updates →
Check now discovered 2.3.2, downloaded exactly 175,913,307 B (cache file
size polled), in-app guards passed, PackageInstaller "Do you want to
update this app?" → Update (`e2e-01…03.png`). Result: `versionCode=8`,
`versionName=2.3.2`, `firstInstallTime` preserved (2026-12-03), installed
`base.apk` SHA-256 byte-identical to the published universal asset
(`cd366cd7b9ced8588909800837df78875c2f6e0090822cccb2380adcdd024bd9`), About
shows v2.3.2 (`e2e-04.png`), Home + "Terminal test" session intact.

---

## 18. Deep-audit cycle record (2026-12-14) — master register addendum

Full re-audit against current source + live device. Supersedes §14 rows
where marked. Evidence screenshots in `test-screenshots/`.

| # | Requirement | Implementation now | Root cause (where broken) | Evidence | Status |
| --- | --- | --- | --- | --- | --- |
| 1 | Startup text | Mark-only pulsing splash (official desktop `LoadingSplash` parity); error+Retry only on failed boot | Android-only status strings (`splash_starting`/`splash_restarting`) | Source; old text removed | Fixed (pending final visual confirm on RC) |
| 2 | Startup gate | Authenticated `/api/info` gate, supervisor respawn, main-frame recovery | §17.1 | §17.1 logs/photos | Completed (emulator) |
| 3 | Git VCS contradiction | safe.directory=`*` on Android (provider cfg, core exec/worktree/repo args, staged system gitconfig); init conflict = success + re-resolve | git “dubious ownership” (exit 128) on media_rw-owned shared-storage repos → discover/resolve missed `.git` → DB record had no `vcs` → UI offered Create → init conflicted (409) or 503 after creating repo | Reproduced live (`git-10/11.png`); after fix: init 204 (twice), resolve `global`+branch, status/diff correct, Changes shows a.txt (`git-08.png`) | Fixed + verified (emulator) |
| 4 | Git status/diff/stage/commit | Adapter via embedded libgit.so | Same ownership cause (#3) | Terminal add/commit/log/status exit 0 (`term-09.png`); API diff patches | Completed (emulator) |
| 5 | Preview: files | Pierre/shiki-js fallback (§16) | Chrome 109 wasm refusal | §9/§16 | Completed (emulator) |
| 6 | Preview: HTML files | Sandboxed iframe; Android uses `srcdoc` | WebView 109 never paints sandboxed blob:/data: subframe docs (blank pane); srcdoc renders | Before blank (`prev-03/04.png`), data-URL blank (`prev-06.png`), srcdoc renders (`prev-07.png`); fixed build renders `hello-preview` (`prev-08.png`) | Fixed + verified |
| 7 | Preview: live URL/dev server | Native `PreviewActivity` (loopback-only, no JS bridge, reload/close, outward links → system) via `Bridge.openBrowser` | Upstream pane is desktop-Electron/CDP only; Android had external-browser fallback only | Second engine on :8812 served 200; preview opened its UI (`prev-20/21.png`), close returns cleanly | Implemented + verified (emulator, loopback) |
| 8 | Terminal commands | mksh + PTY broker (token auth) | — | `mkdir/touch/cat/ls/cp/mv/grep/find/chmod/rm`, redirects, env, exit codes (`term-08.png`); pipes/Ctrl+C/D (§17.4); Git HTTPS (§17.4) | Completed (emulator) |
| 9 | Toolchains Python/Node/Rust/C++ | Not bundled | W^X at targetSdk 36: only APK `lib*.so` in nativeLibraryDir may exec; writable-storage ELF/interpreter binaries are refused by the kernel. Legit shape would be signed `lib*.so` runtimes (hundreds of MB each) shipped in-APK — assessed, not shippable responsibly this cycle. `which python3 node rustc gcc g++` empty on-device; no fake installs shown | §17.4 + release notes | Blocked by platform (documented) |
| 10 | Workspace/SAF | SAF picker + persisted grant; new terminals use it, existing keep cwd | — | Documents switch + restore (§17.4) | Completed (emulator) |
| 11 | Prompt | Short `~/… $` via prompt fn; real cwd intact | — | `~/workspace`, `~/Documents`, `~/privtest/t $` | Completed |
| 12 | Notifications/FGS | Policy promote/demote (§17.2) | — | §17.2 matrix | Completed (emulator) |
| 13 | Updates | Auto-checks + persisted pending + notifications (§17.3) | — | Live notify 2.3.2 + E2E 2.3.1→2.3.2 (§17.8) | Completed (emulator) |
| 14 | Clipboard | Word-select on long-press + bridge-first (§17.5) | Ghostty mouseup clear + WebView clipboard quirks | Round-trip (`clip-17/18.png`) | Completed (emulator) |
| 15 | Perf/size | No-bytecode engine, R8/shrink, per-ABI splits | — | §17.7 sizes/measures; no separable hotspot justified new native code (PTY already C) | Measured; no Rust/C++ added (justified) |
| 16 | Security | Per-lifetime tokens, loopback, broker auth, WebView hardening, scrubbed logs, release-key CI secret | §17.6 | §17.6 + 401/200 rotation proof | Partially implemented (Keystore API-key store deferred — see §18.1) |
| 17 | About/branding | Approved design unchanged; website via GitHub-hosted `website.json` | — | §16.5 + approval | Completed |
| 18 | Package ID | `ai.opencode.android` retained | Changing it would break update continuity/data for zero user benefit | §12 | Assessed: keep |
| 19 | Physical ARM64 / API 26–28, 34–36 | — | Redmi offline throughout | `adb devices` (emulator only) | **Blocked (no hardware)** |

### 18.1 Security audit notes (this cycle)

- Loopback-only bind verified in `/proc/net/tcp`; engine creds rotate per
  lifetime; updater verifies SHA-256 + signer + version before install;
  CI signing key only as Actions secret; no secrets in repo (scan clean
  at publish time).
- Residual risks: API keys in engine app-private storage (Keystore-backed
  sealing deferred — engine owns the files; a shell-side wrapper would
  need engine cooperation), debug-identity release cert (intentional, for
  update continuity), RE resistance is best-effort only.
- Token in the user-reported screenshot: bounded to that engine lifetime
  and loopback; rotation = engine respawn (proven 401 for old token).

### 18.2 Performance/size notes

Cold ready ≈18–22 s on the 2 GB AVD (engine image dominates); app PSS
≈82 MB, engine ≈322 MB at idle this cycle. No measurable bottleneck
justified new Rust/C++ surface: startup is dominated by the Bun engine
image, PTY is already native C, and search/index paths are upstream JS
over the same engine.

### 18.3 Remaining blockers (honest)

Physical ARM64 + non-33 API levels unverified (no hardware). Toolchains
blocked by W^X (above). Provider streaming untested (no credentials).
Desktop browser-pane parity (element picking/comments/CDP) is
Electron-only upstream; Android gets the native loopback preview +
file/HTML preview instead — closest genuine surface, documented.

### 18.4 Published-artifact verification (addendum, 2026-12-15)

CI [run 49311172554](https://github.com/FXYT/OpenCodeAndroid/actions/runs/49311172554)
succeeded; [release 2.4.0](https://github.com/FXYT/OpenCodeAndroid/releases/tag/2.4.0)
published 2026-12-14T14:42:39Z from `e4094a9`:

| Asset | Bytes | SHA-256 |
| --- | --- | --- |
| `OpenCode-2.4.0-universal.apk` | 175,917,403 | `c6861b1ee72576e2f60a3f1d7a2a6a4979f02733bb60cf14600f6d25334e5638` |
| `OpenCode-2.4.0-x86_64.apk` | 89,446,384 | `459b229412498928d5f90741b87e2c9a8b0c99ccae043a129fbed615ac843db7` |
| `OpenCode-2.4.0-arm64-v8a.apk` | 86,677,503 | `716af635a2d87d5bd0156ad202dfa57abc58615f22e938e36570b0c1192ff507` |

Locally re-verified: universal hash = `SHA256SUMS.txt` = GitHub digest;
certificate `32b44b2d…a50f9f89a9fa29bcb65cb450`; badging
`versionCode='9'`, `versionName='2.4.0'`. Universal +4,096 B vs 2.3.2.

**Updater E2E 2.3.2 → 2.4.0 (published artifacts):** installed published
2.3.2 universal (hash-verified `cd366cd7…`), Check now discovered 2.4.0,
downloaded 175,917,403 B in-app (SHA-256/signature/version guards passed),
PackageInstaller confirmed (`e2e240-01/02.png`). Result: `versionCode=9`,
`firstInstallTime` preserved (2026-12-03), installed `base.apk` SHA-256
byte-identical to the published universal asset. Splash on the published
build is mark-only (`splash240-01.png`, no status text); About shows
v2.4.0. Row #1 in the register above is therefore fully verified.

## 19. 2.5.0 cycle record (2026-12-28) - 16 KB page sizes + runtime hardening

Release 2.5.0 (`versionCode 10`) targets Android 15+ 16 KB page-size
compliance and the runtime issues found in the 2.4.0 forensic pass. Every
claim below names what was measured on the emulators and what remains
unverified.

### 19.1 Master register (2.5.0)

| # | Requirement | Root cause (where broken) | Fix | Evidence | Status |
| --- | --- | --- | --- | --- | --- |
| 1 | 16 KB ELF compliance for all bundled libraries (arm64-v8a + x86_64) | 2.4.0 companions were zig/musl static ELFs: PT_LOAD p_align 0x1000 and/or RELRO end not 16 KB aligned; `libopencodepty.so` built with NDK CMake default 4 KB page size | Companions rebuilt from pinned sources against NDK r27 bionic (API 26) with `-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384 -Wl,-z,relro -Wl,-z,now` (`script/build-companions-16k.sh`, `android-companions.yml`); opencodepty CMake link flags added; CI `script/check-elf-16k.py` now gates jniLibs, built engines and every ELF extracted from the release APK | Checker PASS on all 10 APK ELFs (table 19.2); companions verified on 16 KB x86_64 emulator | Fixed + verified (x86_64 on-device; arm64 ELF verified only) |
| 2 | Engine runtime on 16 KB x86_64 | Upstream Bun 1.4.4 / JSC: `WTF::pageSize` RELEASE_ASSERT against `CeilingOnPageSize` (4 KB on x86_64 Linux/Android); Bun builds WebKit with `["USE_64KB_PAGE_BLOCK", 0]` and its Android build needs a cross-built Android ICU. npm `@oven/bun-linux-x64-android` 1.5.0 and canary 1.5.1 still abort | None possible in-scope (rebuilding Bun/WebKit out of scope; no binary patching / assertion bypass). App now caps pre-ready startup exits at 3, sets explicit `PHASE_FAILED`, stops the restart loop immediately, and drops the foreground notification when failed in front | 16 KB emulator logcat: 3 spawns, exit code 134 each (`Bun v1.4.4 (38afee6c8) Android x64`), `engine restart budget exhausted; giving up`, Bun report URL in log, failed-engine notification demoted when in front | **Blocked upstream on x86_64 16 KB**; failure state logcat-verified (error+Retry UI screenshot not captured on 16 KB, see 19.3); arm64 16 KB expected (JSC 64 KB ceiling on Linux arm64) but **not device-verified** |
| 3 | No "Starting the local engine..." text / no infinite loading | 2.4.0 already mark-only splash; remaining gap was crashes before first bind waiting out the full startup deadline | Failed phase is surfaced immediately (`EngineService.State.engineFailed`); startup budget capped at 3 pre-ready exits | Source; 16 KB logcat (3 attempts then `PHASE_FAILED`); splash mark-only on 16 KB screenshots (`shot16k-4.png`) | Fixed; failure state logcat-verified; clean error+Retry screenshot on a failed engine not captured (see 19.3) |
| 4 | Git HTTPS/local reliability in app sandbox | 2.4.0 companions were musl static; musl mallocng crashes on 16 KB; first HTTPS DNS after boot flaked; `git-template` path pointed at CI build dir; helper symlinks missing for local transport | Bionic companions use Android's resolver (resolv.conf shim deleted); empty `GIT_TEMPLATE_DIR`; symlinks for `git-upload-pack`, `git-receive-pack`, `git-upload-archive`; bionic `libcurl`+`mbedTLS`+`zlib` inside the ELF (NEEDED only `libc.so`, `libdl.so`) | 4 KB app terminal: init/add/commit/status/diff + `clone https://github.com/octocat/Hello-World.git` rc=0, README present; 16 KB emulator: same plus `ls-remote HEAD` = `7fd1a60b...` | Fixed + verified (both emulators) |
| 5 | ripgrep availability | Official 15.2.0 musl assets fail 16 KB RELRO/alignment; `build-rg-android.ts` retired | `librg.so` built from pinned ripgrep 15.2.0 source with `--features pcre2` for bionic; `check-elf-16k.py` gate | 16 KB & 4 KB emulator: `ripgrep 15.2.0 (rev 76b39011ce)`, `--pcre2` lookahead `(foo(?=\d+))` = `foo`, backref `(abc)\1` = `abcabc`, `foo\d+` = `foo123`, `-n` all rc=0 | Fixed + verified (both emulators) |
| 6 | Engine/teardown hardening | `onTaskRemoved`/`onDestroy` both ran teardown on main thread (waiting up to 5 s); `killEngine` did not wait for in-flight spawn (orphan risk); Exit action marked teardown inconsistently; `startForegroundService` restriction could throw uncaught | One-shot `teardownAsync` off main thread; `killEngine` takes `spawnLock` and waits 1.5 s + 1 s force; `shutdownFromNotification` shares the one-shot guard; `startForegroundService` wrapped; non-action `onStartCommand` promotes immediately then applies policy; failed engine demoted when in front | Source review; process checks after terminal + notification policy (engine pid 4477 under app 4094 on 4 KB; notify promoted with `terminals=1`) | Fixed; regression-tested on 4 KB emulator (no double teardown / no orphan observed) |
| 7 | PTY broker robustness | Malformed JSON fields threw out of the HTTP handler; duplicate ids overwrote live `Terminal` entries (leaking child/fd); `spawned` raced reader/reaper exit frames; null `cwd` treated as string; idle sockets held threads; events stream could loop forever after terminate | try/catch -> error frame with id; containsKey + `putIfAbsent` race-safe reject/close; null-safe cwd; `spawned` before reader/reaper start; `soTimeout=15000`; events loop ends on `terminated` and flushes chunked end | Source review; terminal spawn + Ctrl+C + exit on 4 KB emulator (new broker active) | Fixed; core path regression-tested |
| 8 | Notification tap replay / cold-start drop | Cold-start extra was read before page ready and never replayed; `onNewIntent` did not call `setIntent`; extra was not consumed | Queue title in `pendingNotificationTitle`, deliver on `onPageFinished` when page is the engine page, consume once, `setIntent(intent)` in `onNewIntent` | Source review | Fixed (code-verified; no device tap test this cycle) |
| 9 | Updater cache growth + download size | Cache APKs never deleted after install/check; updater always picked universal APK | Delete cached `opencode-*.apk` on check/download/exit; keep only target during download; delete after commit; `pickApkAsset` prefers first `Build.SUPPORTED_ABIS` match `-<abi>.apk`, then universal, then sole APK; clearer error text | Source review; live 2.4.0 -> 2.5.0 update E2E not run this cycle (emulator host lost WHPX; see 19.5) | Fixed; code-verified, live E2E pending |
| 10 | APK size | Deflated entries used Gradle default zlib level; 2.4.0 x86_64 89,446,384 B | `trim-apk.py` recompresses all deflated entries at zlib level 9, keeps STORED entries (resources.arsc), per-ABI splits from the same recompressed universal; zipalign + apksigner unchanged | Local 2.4.0 x86_64 experiment: 89,446,384 -> 89,142,863 B (-303,521 B, 22 s); published 2.5.0 sizes and deltas in 19.5 | Fixed; published sizes verified (19.5) |
| 11 | 16 KB build reproducibility | Companion build needed pthread shim, /dev/urandom CSPRNG, no `-lpthread` on bionic | `bionic-compat.h` + `CSPRNG_METHOD=/dev/urandom` + `PTHREAD_LIBS=`; pinned sources verified in script and staging; `android-companions.yml` run 51807835086 produced all six ELFs | CI run 51807835086 success; `companions.sha256` matches jniLibs (verified with Python) | Completed (CI-built) |
| 12 | Physical ARM64 / 16 KB arm64 / API 26-28, 34-36 | No hardware / arm64 runtime | - | `adb devices` (x86_64 emulators only) | **Blocked (no hardware)** |

### 19.2 Bundled ELF facts (2.5.0, `jniLibs` in tree)

All ten APK ELFs pass `script/check-elf-16k.py` (per-ABI: 5 libraries;
`libopencodepty.so` is produced by CMake during the Gradle build and was
checked from the built APK as well).

| File | Bytes | SHA-256 | Checker |
| --- | --- | --- | --- |
| `arm64-v8a/libopencode.so` | 179,970,424 | `a7e580f461d0f0398d249db1e9be4e039dc9a77f123790df4dd0f1bd61cfd6e4` | PASS load-aligns `[0x4000,0x10000]` relro=absent |
| `arm64-v8a/libgit.so` | 4,003,584 | `90eae20230d3c90025f43212513e75b9b73bd179c7b2e31ac3b10ad5db414575` | PASS `[0x4000 x4]` relro=end-16k-aligned |
| `arm64-v8a/libgitremote.so` | 3,991,360 | `20e2302e79f37e80664c9ba70f4444e90f649b92ea0e9eae8c8f35d8c2dbafe3` | PASS `[0x4000 x4]` relro=end-16k-aligned |
| `arm64-v8a/librg.so` | 4,232,808 | `a736285d66adf5b7c733def0e47d4ed543e053460442f8f03a8b12e668a2022d` | PASS `[0x4000 x4]` relro=end-16k-aligned |
| `arm64-v8a/libopencodepty.so` | 14,088 (debug APK) | built in Gradle | PASS `[0x4000 x3]` relro=end-16k-aligned |
| `x86_64/libopencode.so` | 185,436,784 | `25e303c3a4ed14fbe1b1f8ef605010ec5725f12e3eb1398adb702b1ba4e4e450` | PASS relro=absent |
| `x86_64/libgit.so` | 4,288,944 | `e4f0e91ed1a7a46242c3f5c7548d3e49e3fbef750428521370feb0f144393fb2` | PASS `[0x4000 x4]` relro=end-16k-aligned |
| `x86_64/libgitremote.so` | 4,132,472 | `d5c9208b5b8062b122895c81afeed62531ea8e34ded3393855139d366ff8e303` | PASS `[0x4000 x4]` relro=end-16k-aligned |
| `x86_64/librg.so` | 4,927,856 | `c2ce4f2d5b9838fc34bc5ce08be03dcb9870b4fa88e969d9adf745e6a49a8c41` | PASS `[0x4000 x4]` relro=end-16k-aligned |
| `x86_64/libopencodepty.so` | 13,704 (debug APK) | built in Gradle | PASS `[0x4000 x3]` relro=end-16k-aligned |

All six companion ELFs declare `BIND_NOW`, `FLAGS_1 NOW PIE`, and NEEDED only
`libdl.so` and `libc.so` (bionic, API 26). `companions.sha256` matches the
files in tree. The `libopencode*.so` rows above were measured from the local
pre-CI tree/debug APK; the final CI-built values extracted from the published
APKs are recorded in 19.5.

### 19.3 Device evidence

**16 KB emulator (`test35_16k`, x86_64, `getconf PAGE_SIZE` = 16384):**

- Companions unpacked to `/data/local/tmp` and run there: `librg.so --version`
  -> `ripgrep 15.2.0 (rev 76b39011ce)`, `+pcre2`, PCRE2 10.45 JIT; lookahead,
  `foo\d+`, `bar[0-9]+`, `-n` all rc=0; `libgit.so --version` -> `git version
  2.56.0`; init/add/commit/status/diff/log/rev-parse rc=0; local clone rc=0
  once the three `git-*pack`/`archive` symlinks exist; `git clone -q --depth 1
  https://github.com/octocat/Hello-World.git` rc=0 with README present and
  `ls-remote HEAD` -> `7fd1a60b...` once `GIT_TEMPLATE_DIR` is set; the very
  first HTTPS request after boot failed DNS transiently ("Could not resolve
  host"), subsequent requests succeeded.
- App installed from the 2.5.0 debug build: splash -> engine spawn (`Bun
  v1.4.4 (38afee6c8) Android x64`, `jsc`) -> exit code 134; logs show
  `WTF::pageSize` assertion and Bun crash report URL; with the new cap the
  supervisor stops after 3 attempts (logcat 21:34:09-21:35:16: three
  `engine spawned`/`engine exited code=134` pairs, then `engine restart budget
  exhausted; giving up`). Test environment note: this emulator's
  `system_server` restarted several times under memory pressure while 16 KB,
  so a clean failure-screen screenshot could not be captured there; `shot16k-4.png`
  shows the app at the mark-only splash, and `shot16k-3.png` shows the launcher
  after the system restart. The error+Retry UI rendering on a failed engine
  therefore has no device screenshot this cycle; the failure state itself
  (3-attempt cap, `PHASE_FAILED`, notification demotion) is logcat-verified
  above and the pre-ready kill path was not re-run on the 4 KB emulator
  because the host lost WHPX acceleration before that test (`HvHost` stopped,
  no elevation available to restart it).
- Bun/WebKit root-cause sources saved as `WTF-PageBlock.h` and `bun-webkit.ts`
  (upstream `oven-sh/WebKit` `PageBlock.h` lines 35-63: `CeilingOnPageSize` is
  4 KB on x86_64, 64 KB on Linux ARM64, overridable with
  `USE(64KB_PAGE_BLOCK)`; Bun's `scripts/build/deps/webkit.ts` sets
  `["USE_64KB_PAGE_BLOCK", 0]`; Bun Android build requires
  `BUN_ANDROID_ICU_ROOT`).

**4 KB emulator (`test35`, x86_64, Android 15 / API 35), 2.5.0 debug build:**

- Clean install/boot: Home UI loads (`shot4k-4.png`), engine `server listening
  on http://127.0.0.1:4096`, app pid 4094 and engine child pid 4477 stable.
- Terminal opened through the command palette ("Toggle terminal", available
  after a routed session exists); prompt `~/workspace $`.
- Scripted terminal battery (`~/t25.sh`, `~/t25b.sh`, `~/t25c.sh` pushed to
  app external files dir): pwd/home/path/id printed; redirects/pipes/loops/env
  work; `(exit 7)` -> `exit7=7`; `sleep 30 &` -> bg pid; Ctrl+C interrupts
  `sleep 30` (`^C`, prompt returns); `git init/add/commit/status/diff` rc=0
  (`4cd631e first`, `M a.txt`, `1 file changed`); `git clone -q --depth 1
  https://github.com/octocat/Hello-World.git` rc=0 with README present; `git
  config --system --list` -> `user.name=OpenCode`, `user.email=opencode@localhost`,
  `safe.directory=*`; `bin/` has 8 symlinks (git, git-upload-archive,
  git-upload-pack, git-receive-pack, git-remote-{http,https,ftp,ftps});
  `templates/` exists and `git init` emits no template warning.
- `librg.so` invoked from `nativeLibraryDir` inside the app sandbox:
  `--version` = ripgrep 15.2.0; `--pcre2 -o 'foo(?=\d+)'` = `foo`; `--pcre2 -o
  '(abc)\1'` = `abcabc`; `foo\d+` = `foo123`; all rc=0. (`rg` is intentionally
  not on the terminal PATH; the engine resolves `librg.so` next to its own
  executable; the test resolved the native dir from the `git` symlink target.)
- Notification panel promoted with `Engine running · 1 active terminal` while
  the terminal session existed; demoted when no terminals/busy work.
- Failure path: not exercised on this emulator this cycle (see the note under
  19.3 above).

### 19.4 Security / performance / size notes

- Security: bionic companions are built only from pinned sources verified by
  SHA-256 in `build-companions-16k.sh`; RELRO (`-z relro -z now`) stays
  enabled on every companion (no weakening to gain 16 KB compliance);
  `check-elf-16k.py` runs in CI on jniLibs, built engines and every ELF
  extracted from the unsigned release APK; release signing certificate is
  checked per APK; no new permissions or WebView changes. Residual risks
  unchanged from §18.1 (engine-owned API keys in app-private storage, debug
  signing identity for update continuity, best-effort RE resistance).
- Performance: the 2.5.0 changes add no startup latency beyond the existing
  engine boot (the engine ELF is unchanged; companions are spawned on demand).
  Companions have no dynamic dependencies beyond bionic `libc.so`/`libdl.so`;
  zlib-9 recompression adds a one-time ~20 s in CI per APK. No Rust/C++ code
  was added to the app shell; `libopencodepty.so` is unchanged in logic and
  only relinked with 16 KB/RELRO flags.
- Size: companion sizes are listed in 19.2 (x86_64: librg 5,408,904 ->
  4,927,856 B in 2.4.0 -> 2.5.0; git grew from 4,083,008 -> 4,288,944 B and
  gitremote 3,981,064 -> 4,132,472 B because bionic static archives replace
  zig/musl). Published 2.5.0 APK sizes and SHA-256 are recorded in 19.5.

### 19.5 Published-artifact verification (2026-12-28)

Workflow run [`52298183550`](https://github.com/FXYT/OpenCodeAndroid/actions/runs/52298183550)
(`Android release build`, `workflow_dispatch`, `publish=true`) on commit
`1d1ff7055c30dc156b71c738d1a98196553db523` completed **success**
(2026-12-28T12:48:06Z -> 12:55:12Z); every step passed: companion `sha256sum -c`
+ 16 KB ELF check, Bun load, both-engine 16 KB check, release APK build, all
10 extracted APK ELFs 16 KB check, zlib-9 trim / per-ABI split / sign / cert +
badging assertions, publish. GitHub release
[`2.5.0`](https://github.com/FXYT/OpenCodeAndroid/releases/tag/2.5.0) is
published (not draft, not prerelease, 2026-12-28T12:55:09Z) with the notes from
`RELEASE-NOTES-2.5.0.md` plus the `## SHA-256` block.

Published assets (downloaded, re-hashed and verified against both
`SHA256SUMS.txt` and GitHub's API digests):

| Asset | Bytes | Delta vs 2.4.0 | SHA-256 |
| --- | --- | --- | --- |
| `OpenCode-2.5.0-universal.apk` | 175,040,859 | -876,544 B (-0.50%) | `f35cef70069e83d397d60a330fff639fe89f05c13d8e41794296ca2aa146039a` |
| `OpenCode-2.5.0-arm64-v8a.apk` | 86,333,439 | -344,064 B (-0.40%) | `e79b2ab6c6e7745408a64d0341fc50bac058f6e013e303e3e3ec434458f902c9` |
| `OpenCode-2.5.0-x86_64.apk` | 88,913,904 | -532,480 B (-0.60%) | `9c5650c0f32b0ea37f1742582751d77a327e84a72b6a17236fa7a0d455fe6ecd` |
| `SHA256SUMS.txt` | 282 | - | `1aa4fa3075236288e39a887a2a0c8d351ee35d77bb4ac2889740752c5e432b3b` |

2.4.0 baselines: universal 175,917,403 B, arm64-v8a 86,677,503 B, x86_64
89,446,384 B. The x86_64 reduction splits into ~303.5 KB from zlib-9
recompression (measured on the 2.4.0 APK) plus companion delta (bionic ELFs:
`librg.so` 5,408,904 -> 4,927,856; `libgit.so` 4,083,008 -> 4,288,944;
`libgitremote.so` 3,981,064 -> 4,132,472) and engine/package differences.
No feature was removed.

Per-APK checks on the downloaded assets:

- `aapt2 dump badging`: `package: name='ai.opencode.android'
  versionCode='10' versionName='2.5.0' ... compileSdkVersion='36'`.
- `apksigner verify --verbose --print-certs`: APK Signature Scheme v2 + v3
  verified on all three; one signer, certificate SHA-256
  `32b44b2d6ffd0535ee5df83256b3e74816cd2820a50f9f89a9fa29bcb65cb450` (unchanged
  debug identity for update continuity).
- `resources.arsc` is STORED (compress_type 0) in all three APKs.
- Native libraries: universal has 10 (5 per ABI), each split has 5. All pass
  `script/check-elf-16k.py`:
  - `libgit.so`, `libgitremote.so`, `librg.so`, `libopencodepty.so` (both
    ABIs): `load-aligns=[0x4000,0x4000,0x4000,0x4000]` (pty: 3), `relro=end-16k-aligned`.
  - `libopencode.so` arm64-v8a: `[0x4000,0x10000]` `relro=absent`;
    x86_64: `[0x4000,0x4000]` `relro=absent`.
- Published release-built sizes (vs the debug-APK/jniLibs values in 19.2,
  which were measured before the final CI build): `libopencode.so` arm64
  179,898,704 / x86_64 185,366,864; `libopencodepty.so` release 11,728 /
  11,712 (debug 14,088 / 13,704). The published artifacts are authoritative.

Release-control note: the workflow now refuses to overwrite a published
release tag (only an unpublished draft from an interrupted run is replaced);
this run created `2.5.0` fresh. Per-cycle rule held: one consolidated release,
no interim version bumps, 2.4.0 assets untouched.

Still not verified (honest scope): live 2.4.0 -> 2.5.0 in-app update E2E and
installing the published x86_64 APK on the 4 KB emulator were not run after
publish because the host lost WHPX acceleration (`HvHost` service stopped; the
session has no elevation to restart it). Physical ARM64 devices, arm64 16 KB
runtime, a failure-screen screenshot on 16 KB, and API 26-28 / 34-36 remain
unverified as listed in 19.1.
