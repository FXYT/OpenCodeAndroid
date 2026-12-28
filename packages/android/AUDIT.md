# Android port audit — APK vs official OpenCode source

Status of every claim is explicit. Evidence classes:

- **[device]** — verified on the physical Redmi Note 10S (serial `w4hyzpsszprgibsk`,
  Android 13 / MIUI 14, arm64-v8a) against installed APKs, with logcat / REST /
  CDP / adb-shell evidence quoted below.
- **[emulator]** — verified on the x86_64 AVD (`test33`, API 33).
- **[host]** — verified on the build host (ELF inspection, gradle/bun runs,
  APK entry scans).
- **[source]** — verified by reading the official source in this tree; design
  proven, runtime not exercised.
- **[pending]** / **[n/a]** — honest gaps; nothing unverified is claimed done.

Test dates: prior rounds 2026-10-29 … 2026-11-01 (see the historical rounds at
§8), final evidence round **2026-11-02** (all §7 quotes).

> **Package migration (2.3.0):** the applicationId is now
> `ai.opencode.android` (previously `com.fx.opencode`). References to the old
> identifier below describe the builds and evidence collected at that time and
> are intentionally preserved; the 2.3.0 verification section records the new
> identity. Android treats the rename as a different app, so it installs
> alongside the old build and does not inherit its data.

## 1. What the APK is

One app process (`com.fx.opencode`) hosts:

- the **original engine** — the official `packages/cli` compiled natively for
  Android (`bun build --compile` with the official bionic Android targets in
  `packages/cli/script/build.ts`), shipped as `jniLibs/<abi>/libopencode.so`
  and executed from the app's `nativeLibraryDir` (Android 10+ only executes
  app-packaged executables; the file is a normal bionic ELF, not a JNI lib);
- the **original web UI** — the untouched `packages/app` build, served by the
  engine itself from the UI archive embedded in the engine binary
  (`packages/cli/script/app-assets.ts`), rendered by the in-app Chromium
  (`WebView`; modern-Chromium floor with the ES2023 polyfills for
  WebView 109 stock images, §4 #17 / §5);
- a **thin Android shell** (`MainActivity`/`Bridge`/`EngineService`/
  `PtyBroker`/`UpdateManager`) whose only jobs are platform wiring the desktop
  app gets from Electron/OS: WebView driving, engine supervision, git
  support staging, credentials, file chooser, download manager, mic
  permission, notifications, external links, in-app updates.

The engine, UI, agents, tools, prompts, permissions model, providers, and
sessions are the official source, compiled from this very repository.

### 1.1 Final artifact identity (2026-11-02, [device])

| Fact | Value |
| --- | --- |
| File | `packages/android/app/build/outputs/apk/release/app-release-signed.apk` |
| Bytes | 223,271,277 |
| SHA-256 | `0c3b13d4a6b58ad0e1278cb9f52f90bbfc45d6179e5d19043b304cc8c1505244` |
| Signed with | local debug keystore (CI supplies the real release key, §6); signer cert SHA-256 `32b44b2d6ffd0535ee5df83256b3e74816cd2820a50f9f89a9fa29bcb65cb450` — same cert as every previously installed build, so installs overlay in place with data preserved |
| Identity | package `com.fx.opencode`, `versionCode 3`, `versionName 2.2.1`, minSdk 26, targetSdk 36 (both confirmed via `dumpsys package` on device) |
| ABIs | `arm64-v8a` + `x86_64` |
| Engine self-version | 2.2.0 (= root `package.json`; the build provisions it as `opencode/latest/2.2.0/cli`, §4 #6) — the About panel shows the official UI's version 2.2.0 while the port's release version is 2.2.1 (versionName). Documented triple: engine 2.2.0 / app-versionName 2.2.1 / About panel 2.2.0 (upstream-faithful, no UI change) |
| Cold start (device) | pty broker `127.0.0.1:45467` 16:53:34.196 → `engine spawned` 16:53:34.201 → `server listening on http://127.0.0.1:4096` 16:53:37.806 (+3.6 s) → `page finished: http://127.0.0.1:4096/` 16:53:38.943 (+4.7 s) |

### 1.2 Release artifact 2.2.2 (2026-12-01, host/signature verified; device pending)

| Fact | Value |
| --- | --- |
| File | `C:\Users\FX\Desktop\OpenCode\opencode-v5-2.2.2-signed-arm64dns.apk` (release asset name `opencode-v5-2.2.2.apk`) |
| Bytes | 223,283,565 |
| SHA-256 | `97c417fac8b3bf0b2902cb332e9d4d2dd1f2c475f097ae0dc982fd6ea790936d` |
| GitHub release | `https://github.com/FXYT/OpenCodeAndroid/releases/tag/2.2.2` — one asset `opencode-v5-2.2.2.apk`, published, GitHub digest `sha256:97c417fa…`; unauthenticated `releases/latest` verified 2026-12-01 |
| Signed with | local debug keystore; signer cert SHA-256 `32b44b2d…` (same key as 2.2.1 and every prior build, so PackageInstaller overlays in place with data preserved) |
| Identity | `com.fx.opencode`, versionCode 4, versionName 2.2.2, minSdk 26, targetSdk 36 |
| ABIs / signature | `arm64-v8a` + `x86_64`; APK Signature Scheme v2+v3; `zipalign -c -p 4` exit 0 |
| Delta vs the x86_64-verified `2F586C67…` build | zip-entry CRC comparison shows exactly **two** changed entries: `lib/arm64-v8a/libgit.so` (`613bad3e…` → `3c5b4c60…`) and `lib/arm64-v8a/libgitremote.so` (`495c9a60…` → `0f2ab940…`). Every other entry — `classes.dex`, the engine and pty broker, assets, and both x86_64 git ELFs (`602c86b4…`/`81f620de…`) — is byte-identical |
| Why | the first 2.2.2 build shipped the Nov-2 arm64 git ELFs, which lacked the `OPENCODE_RESOLV_CONF` musl resolver patch that x86_64 already had; HTTPS clones on the Redmi would fall back to `127.0.0.1:53`. Both arm64 ELFs were rebuilt from the same patched musl and verified to contain the string |
| Device status | not yet installed; T20 update and the full battery are pending on the Redmi |

The older `2F586C67313FC166526E28FA0D456FE926A37B9ED0ECBBDC61C4FEE7265E8EC7`
artifact remains the source of the 2026-11-30 x86_64 emulator evidence
(§7): its x86_64 and non-native bytes are identical to this release, so
that evidence still applies to this artifact's x86_64 half. The arm64
git ELFs are new binaries and need the physical-device run.

### 1.3 Candidate 2.2.3 (2026-12-01, host/signature verified; device pending)

| Fact | Value |
| --- | --- |
| File | `C:\Users\FX\Desktop\OpenCode\opencode-v5-2.2.3-signed.apk` (not published) |
| Bytes | 223,283,565 |
| SHA-256 | `46ff0185a7005fe50b98e0e690fb693fc0333b85a433e928a00f0624cf062b82` |
| Identity | `com.fx.opencode`, versionCode 5, versionName 2.2.3, minSdk 26, targetSdk 36 |
| Signed with | the same debug keystore/cert (`32b44b2d…`) as 2.2.1/2.2.2, so it overlays 2.2.2 with data preserved; APK Signature Scheme v2+v3; `zipalign -c -p 4` exit 0 |
| Delta vs 2.2.2 (`97c417fa…`) | zip-entry CRC comparison: exactly **one** changed entry, `classes.dex`. All native libraries — including the DNS-patched arm64 `3c5b4c60…`/`0f2ab940…` and x86_64 `602c86b4…`/`81f620de…` — plus the engine, assets and resources are byte-identical. The new dex contains `renderer gone`, `memory pressure level` and `STABLE_ENGINE_MS`, confirming the renderer-death/`onTrimMemory`/supervisor changes are compiled in |
| Contents | `onRenderProcessGone` rebuilds the WebView on the last loopback route with a 3-per-minute budget and a fresh retry on foreground return; `onDestroy` clears the service callback, poll messages and the WebView; the sync poll and splash pulse stop while invisible; `onTrimMemory` logs pressure levels; the supervisor clears its crash budget after a 60 s stable run and a foreground `onStartCommand` retries a dead engine |
| Device status | not installed; renderer-kill recovery, data preservation over 2.2.2, and the performance/leak checks are pending on the Redmi |

## 2. Feature audit matrix

| # | Feature | Mechanism | Status | Evidence |
| --- | --- | --- | --- | --- |
| 1 | Engine boots on device | `EngineService` execs the bionic ELF, parses the `server listening on` line | [device] | logcat 16:53:34 → 16:53:37 (§1.1); supervisor cycle T18 (§7) |
| 2 | Auth bootstrap | `?auth_token=<base64("opencode:<password>")>`; server cookie takes over (`server/authorization.ts`) | [device] — **token leakage root-caused and fixed**: the page-finished logcat line no longer prints the token (`auth_token-hits: 0` on the final artifact; §4 #13) | logcat `page finished: http://127.0.0.1:4096/` |
| 3 | Original UI renders + themes | Official `packages/app` build; theme-preload inline script | [device] | screenshots `oc-chat-roundtrip.png`, `oc-settings.png`, `oc-about.png` (2026-11-02); prior `oc-pong.png` |
| 4 | Free models (no account) | `OpencodePlugin`: no-key → provider `opencode` force-activated with `apiKey: "public"` | [device] — provider catalog + 8 free models enumerated and a full streaming round-trip on the free provider (§7 T7, T19) | `oc-chat-roundtrip.png`, `oc-settings.png` |
| 5 | OpenCode Console auth (device flow) | OAuth device-code flow; `verification_uri_complete` externalized by `shouldOverrideUrlLoading` → `Bridge.openExternal` | [device] on the flow path (200x rounds); login→paid-models appearance [pending — no paid account] | source: `core/src/plugin/provider/opencode.ts` |
| 6 | API-key providers (Anthropic/OpenAI/custom endpoints) | Engine provider layer, keys via the UI's own auth screen; unchanged by the port | [device] prior round: catalog, key entry, persisted connected state, removal proven (§8 T10); streaming with a real key [pending — no key in the field] | `oc-prov.png`, `oc-key.png`, `oc-anth.png`, `oc-clean.png` |
| 7 | AI streaming in session timeline | SSE/streaming fetch through in-app Chromium; boot-burst warnings are upstream logging noise (§5) | [device] — streamed reply end-to-end (§7 T7: exact `PONG-DEVICE-V3`, finish stop, ~2.9 s, cost 0) | `oc-chat-roundtrip.png` |
| 8 | Sessions (create, list, resume, persistence) | Engine SQLite under `<files>/data` (`XDG_DATA_HOME`) | [device] — sessions survive force-stop, app deaths, and multiple engine respawns; the T7 session tab was still open after ≥4 engine restarts during the battery round | prior `oc-persist.png`; battery round CDP evidence in §7 |
| 9 | File editing by tools (edit/write) | Engine tools write `<files>/workspace`; original permission system intact | [device] prior round: write+shell tools ran, bytes verified (§8 T4) | `oc-edit.png` |
| 10 | Terminal tab | `core/src/pty/pty.android.ts` ↔ `PtyBroker.kt` ↔ `opencodepty.c`; loopback HTTP transport | [device] prior rounds (T5 full round-trip: create/resize/exit, §4 #9); [device] 2026-11-02 REST surface: `POST /api/pty` → real `sh -l` session, `status":"running"`, pid returned, removed after | `.cache/t5-device-evidence.md`; §7 T9-REST |
| 11 | Grep/search tool | `core/src/ripgrep` → `librg.so` from `nativeLibraryDir`; official ripgrep 15.2.0 static musl, hash-pinned | [device] prior round: ripgrep 15.2.0 (rev e89fff89ac), NEON, PCRE2 10.45; Grep tool ran in-session (§8 T13) | `.cache/ripgrep-device-evidence.md` |
| 12 | File watching | `watcher-binding` android branch → `node:fs` watching | [source] upstream android design; in-battery: file create → `vcs.status` poll reflected tree changes on device (functionally exercised); true live event stream [pending] | §7 G-battery |
| 13 | Mic (voice input) | `WebView.onPermissionRequest` grants `RESOURCE_AUDIO_CAPTURE` after RECORD_AUDIO prompt | [device pending] | pending |
| 14 | File chooser (attachments) | `WebChromeClient.onShowFileChooser` → system picker | [device pending] | pending |
| 15 | Downloads | `DownloadListener` → system DownloadManager with engine auth header | [device pending] | pending |
| 16 | Page-driven notifications | `platform/android.ts` → `Bridge.notify` (momentary, auto-cancel); runtime POST_NOTIFICATIONS prompt exists for it | [device pending] | source: Bridge.kt |
| 17 | "Engine running" notification | Foreground service removed in earlier round; plain started service, desktop-parity lifecycle | [device] — `dumpsys activity services` shows `.EngineService` started (no FGS banner); MIUI lifecycle handling documented (§4 #12, §5) | 2026-11-02 dumpsys excerpt in §7 |
| 18 | Background engine | App cached in background → engine child stays alive; swipe-away closes OpenCode like closing a terminal | [device] — root-caused the recurring deaths (§4 #12): MIUI cached-app **freeze** + uid-level process-group kill on this real device (events buffer: `SmartPower … process died`, no OOM); mitigations applied and verified on device (§7); supervised engine respawn verified (T18) | events buffer quotes in §7 |
| 19 | Model catalog freshness | Engine fetches live models.dev catalog at runtime (etag cache in KV), embedded snapshot = boot floor | [device] — `/api/model` returned 8 live free models with the embedded-catalog shapes (§7 T19) | `core/src/models-dev.ts` |
| 20 | Update checks (engine self-update) | `OPENCODE_DISABLE_UPDATE_CHECK=1` — a custom build must not self-update upstream | [host] env set in `EngineService`; [device] 2026-11-02 battery ran straight through the battery with no self-update attempt | §7 |
| 21 | fff syntax search, persistent PTY binaries, parcel watcher native | No bionic builds exist upstream; upstream's own android branches fail them safely | [source] documented limitation — not port-work | §5 |
| 22 | **Git support (init/status/diff/worktrees/clone)** | Static git 2.56.0 cross-compiled from kernel.org-digest-pinned sources, shipped as `jniLibs/<abi>/libgit.so` + `libgitremote.so` (= `git-remote-http`); resolver branch in `core/src/util/git-executable.ts`; symlink farm staged in `EngineService.stageGitSupport()`; PATH + `GIT_EXEC_PATH` + `GIT_CONFIG_SYSTEM` + `GIT_SSL_CAINFO` wired into the engine env | [device] — full battery green on arm64: env probe (PATH leads with bin farm, `git` → `libgit.so`, `git 2.56.0`), init 204, branch detection, status with numstat, commit + author identity (default and user-override precedence), unified diff `mode=working`, re-init 409, HTTPS clone over `git-remote-https` + pinned CA bundle EXIT:0, worktree create/list/remove with git-faithful errors (§7) | §7 quotes; screenshots; [emulator] x86_64 green on `test33` (2026-11-30): local battery `i=0 c=0 r=0 s=0 d=0 w=0 wl=0 v=0`, `git 2.56.0`, HTTPS clone `cl=0` + README under strace with zero SIGSYS (§4 #23); [host] 2026-12-01: arm64 `libgit`/`libgitremote` rebuilt from the patched musl (`3c5b4c60…`/`0f2ab940…`, both contain `OPENCODE_RESOLV_CONF`) — device run pending (§4 #23) |
| 23 | Default git identity (QoL, user-approved) | Lowest-precedence SYSTEM-scope gitconfig: `user.name = OpenCode`, `user.email = opencode@localhost`; user config always wins | [device] — commit `608fb9c` authored `OpenCode <opencode@localhost>`; after `git config --global user.name "F X"` the next commit is `7dcb7fc|F X|f@fx.dev`; unset falls back (§7) | §7 |
| 24 | In-app updates (GitHub Releases) | `UpdateManager.kt`: checks latest release of `FXYT/OpenCodeAndroid`, requires exactly one APK asset + mandatory `asset.digest` (refuses without), PackageInstaller commit; official updater states pushed as `opencode-android-update` events | [device] — error path verified live: `checking` → `error "Could not read the latest OpenCode Android release from GitHub."` + logcat `GitHub releases API returned HTTP 404` (repo has no releases yet); success path [pending — needs a real newer release + user action] | §7 T20; screenshots `oc-update-check-error.png` |
| 25 | x86_64 (second ABI) | Same APK ships `x86_64` engine/ripgrep/git ELFs | [host] final APK native-code badging `'arm64-v8a' 'x86_64'` with the full lib set per ABI (`libopencode.so`, `libopencodepty.so`, `librg.so`, `libgit.so`, `libgitremote.so`); [emulator] `test33` (API 33) verified 2026-11-30 on `opencode-v5-2.2.2-signed-dnsfix.apk` (`2F586C67…`): engine boot + `/api/info` HTTP 200, local git battery green, HTTPS clone `cl=0` under strace with zero SIGSYS + DNS via `10.0.2.3` (§4 #23), logcat clean; APK unzip-scan: x86_64 ELFs `602c86b4…`/`81f620de…`, arm64 `613bad3e…`/`495c9a60…`. The 2.2.2 release rebuild (`97C417FA…`, §1.2) changes only those two arm64 entries to `3c5b4c60…`/`0f2ab940…`, rebuilt from the same patched musl and containing `OPENCODE_RESOLV_CONF`; the x86_64 bytes are identical to the emulator-tested artifact. Arm64 device run pending (§4 #23) | §7 X64 |

## 3. Exact deltas vs the official source

Upstream files the port touches (each is an Android-compatibility change, not a
redesign):

| File | Change |
| --- | --- |
| `packages/cli/script/build.ts` | two android compile targets (bionic ELF); `conditions: ["android"]` for those targets so the `#pty`/`#persistent-pty-binary`/`#fff` condition maps pick the upstream android branches (§4 #7) |
| `packages/cli/script/app-assets.ts` | html entries LF-normalized when archived — fixes the CSP hash mismatch Windows checkouts could produce (§4 #1) |
| `packages/app/vite.pwa.ts` | Workbox `manifestTransforms` folds `.html` entries to LF before hashing their integrity, matching the archive's normalization — otherwise the SRI check rejects every precached HTML response on Windows-built engines and the worker never installs (§4 #18 third layer) |
| `packages/app/src/entry.tsx` | Android-gated: with `window.OpenCodeAndroid` present the page never registers `/sw.js` and instead retires leftover registrations + Cache Storage on load; desktop/web keep upstream PWA behavior byte-for-byte (§4 #18) |
| `packages/app/index.html` | checked in LF (Windows-checkout guard only) |
| `packages/core/src/pty.ts` | `create()` bridges a Promise-returning `#pty` backend (android) with `Effect.promise`; synchronous backends take the original path (§4 #8) |
| `packages/core/src/pty/pty.android.ts` (+ wiring) | engine pty side of the in-process broker protocol; loopback HTTP transport (§4 #9) |
| `packages/core/src/filesystem/watcher.ts` | android `fs.watch` fallback: empty rename-event names dropped instead of joined into a bogus path (§4 #9 predecessor round) |
| `packages/core/src/util/git-executable.ts` | android resolver branch: use the app's staged git (`files/bin`) when present, else upstream's PATH probe — additive; other platforms unchanged |
| `packages/app/src/settings/about/about.tsx` (+ i18n en.ts, settings.css) | official About panel extended in place with the developer/community card; official components and tokens only (§8 T11) |
| pty-binding / watcher-binding android branches | upstream-native fail-safe stubs for missing native pieces |

Port-owned additions (not upstream files):

- `packages/android/*` — the shell (app module), gradle, scripts
  (`populate-jni-libs.ts`, `build-rg-android.ts`, `build-engine.ts`,
  `sync-upstream.ts`), adaptive launcher icon from the official
  `favicon-v3.svg` (§4 #11), splash ported from the desktop `LoadingSplash`
  (§4 #11), jniLibs binaries (`libopencode.so`, `librg.so`, `libgit.so`,
  `libgitremote.so` for both ABIs), this audit, the runbook.
- `Bridge.kt` — the exact surface `runtime/platform/android.ts` declares
  (`openExternal`, `openBrowser`, `notify`) plus the updater methods
  (`startUpdateCheck`, `cancelUpdateCheck`, `installUpdate`) — nothing more.
- `MainActivity.kt` / `EngineService.kt` — Android platform glue only: engine
  supervision and lifecycle resync, git support staging (symlink farm +
  env), chooser/mic/download/notification wiring, token redaction in logs
  (§4 #13). No page-level UI behaviour lives in Kotlin — the About additions
  live in the official app source (§8 T11).
- `UpdateManager.kt` / `UpdateResultReceiver.kt` — the §5 in-app update
  backend (GitHub Releases → PackageInstaller), driven by the official
  updater contract (`packages/plugin/src/gui/updater.ts`).
- `PtyBroker.kt` (+ `OpenCodePtyNative.kt`) — the in-process pty broker
  serving the loopback HTTP transport (§4 #9).

No API keys, no passwords, no keystores, and no private tokens are committed;
the signing keystore stays local (§6 notes CI).

## 4. Root causes found and fixed (evidence per item)

1. **CSP-refused theme-preload script (blank pre-theme UI)** — CRLF archive
   bytes vs browser-normalized LF hashing. Fix: `app-assets.ts` LF-normalizes
   every html entry. Kernel of proof in the prior round: slice = 1184 bytes
   with 33 CRs; raw sha == engine allow-list entry; LF sha == browser value.
2. **Stale engine inside the APK** — gradle `mergeNativeLibs` UP-TO-DATE while
   `jniLibs` moved. Fix: wipe `merged_native_libs` + `stripped_native_libs`
   before final builds (standing practice; kept for both 2026-11-02 builds).
3. **Engine-spawn splash timeout** — password path raced the State publish;
   fixed in `EngineService` (token published before any drain).
4. **"OpenCode engine running" permanent notification** — dataSync FGS
   removed; plain started service with desktop-parity lifecycle.
5. **Custom HTML About screen removed** — FX attribution lives only on the
   **official** Settings → About panel (§8 T11) and the app label.
6. **Free-tier gate "OpenCode 1.18.0 or newer is required"** — unprovisioned
   build stamped `0.0.0-…` into the UA. Fix: `build-engine.ts` provisions
   root version + channel exactly like the official release workflow.
7. **Terminal "Failed to create terminal" (500)** — Bun resolves
   package-exports conditions with the build host's platform; android
   condition never enabled from Windows. Fix: `conditions: ["android"]` on
   the android targets (§2 row 10).
8. **Async android pty backend captured synchronously** — `Effect.sync` stored
   a bare Promise → `pid` undefined + listener attach failure. Fix: `pty.ts`
   bridges Promise backends with `Effect.promise`.
9. **Loopback transport** — bionic kills `Bun.connect` and `node:net`; broker
   redesign on loopback HTTP; then the IPv6-only `ServerSocket` bind root
   cause (further details preserved from the 2026-10-31 rounds). Fix:
   explicit IPv4 bind by address bytes. T5 full round-trip after-proof in §8.
10. **ripgrep arm64 missing** — 15.2.0 publishes static
    `aarch64-unknown-linux-musl`; `build-rg-android.ts` rewritten to the
    pinned official-asset fetcher with double hash verification.
11. **Splash and launcher icon were shell inventions** — replaced by a port
    of the desktop `LoadingSplash` and the official favicon-based adaptive
    icon (+ monochrome layer for Android 13 themed icons); generated mipmap
    PNGs removed.
12. **Recurring app "deaths" on the real device** — this round on the Redmi
    (2026-11-02) captured the definitive records: deliberate swipes are
    `am_kill … SwipeUpClean` (designed teardown, §4 #4); the silent battery
    kills are MIUI **cached-app freezer** + uid-level process-group kills
    (`SmartPower: com.fx.opencode/… state=inactive adj=0 … process died`,
    `ProcessMemoryCleaner … state=hibernation`; no lowmemorykiller/OOM
    record). The engine child shares the app's cgroup, so vendor reaping
    takes it with the app — outside the app's control; documented (§5) with
    durable-session recovery intact and supervised respawn verified (T18).
    Mitigations applied on this device: Doze whitelist, active standby
    bucket, screen stay-on during test batteries.
13. **Auth token in logcat** — `page finished` logged the full
    `?auth_token=…` URL, readable by any adb client. Fix: `redactAuthToken`
    strips the query parameter for the log line only (URL navigation
    unchanged). Verified on the final artifact: full cold-start buffer scan
    → `auth_token-hits: 0` (before: the token was plainly present, §9).
14. **No git on modern Android** — apps can't ship executables
    outside `nativeLibraryDir` and there is no system git for API 26+ runners
    on modern Android ( toybox has none; Termux-style packaging isn't
    available to a normal app). Root fix (user-approved): static git
    2.56.0 cross-compiled from digest-pinned kernel.org sources into
    `libgit.so` + `libgitremote.so`, staged via a symlink farm by
    `EngineService.stageGitSupport()` with `NOFOLLOW_LINKS` guards;
    resolver branch in `git-executable.ts`; env wiring
    (PATH/GIT_EXEC_PATH/GIT_CONFIG_SYSTEM/GIT_SSL_CAINFO). Whole battery §7.
15. **Download crash on `blob:`/`data:` links** — `onDownloadStart` built
    `DownloadManager.Request` outside its try/catch, and the constructor
    throws for every non-http(s) scheme, so a page download link
    (`<a download href="blob:…">`) killed the app (evidence:
    `data_app_crash` 2026-11-01, "Can not handle uri:
    blob:http://127.0.0.1:<port>/…", old `MainActivity.kt:325`). Fix: those
    downloads (and any scheme the installed DownloadManager rejects) are
    fetched by the page itself — `fetchUnknownScheme` evaluateJavascript IIFE
    → fetch → chunked base64 → bridge `saveDownload`, ≤24 MB cap
    (`BRIDGE_DOWNLOAD_MAX`); the bridge saves through MediaStore Downloads
    (API 29+, IS_PENDING flow, delete-on-error) or the app's external dir
    (API < 29), toasting `download_saved` / `download_failed`.
16. **Terminal long-press ANR** ("Input dispatching timed out … waited 5000ms
    for MotionEvent(action=UP)", ANR record pid 8176, 2026-11-02 21:14) — the
    main thread sat >5 s in WebView `SelectionPopupControllerImpl
    .showSelectionMenu` → MIUI `DecorViewStubImpl.createActionMode` →
    `miuix.toolbar.FloatingActionMode` / `FloatingToolbar.<init>` →
    `AnimatedVectorDrawable` inflate → `Path.approximate`, finally blocked in
    in-process allocator slow paths (`je_malloc_mutex_lock_slow`,
    `extent_recycle`) under streaming load. PtyBroker was suspected and then
    DISPROVEN as the main-thread blocker: `controlLoop` blocks in
    `ServerSocket.accept` on its own `pty-broker-cont` thread, `readLoop`
    (JNI read) and `serveEvents` (condvar) run on theirs (record lines
    13737–13790, 14132+). Fix: the terminal takes the long press over on
    Android (`gui-plugins/src/terminal/clipboard-bar.tsx`) — container
    `user-select: none !important` + `contextmenu` preventDefault (no
    WebView selection, so the MIUI pill never inflates), and the port's own
    500 ms pill (Copy/Paste/Select all through ghostty selection/paste with
    `navigator.clipboard` and the `readClipboard`/`writeClipboard` bridge
    fallbacks; closes on move/second finger/pointer release/Escape/scroll/
    resize; 15 ms haptic). Pill verification on a device is pending (§10);
    the ANR mechanism it removes is proven above.
17. **Blank UI on stock API-33 WebView** (emulator `test33`, WebView
    `109.0.5414.123`, 2026-11-25) — the SPA reaches `document.readyState
    = complete` with an empty body and zero buttons. CDP console capture
    (`Runtime.exceptionThrown`) shows `TypeError: r.toReversed is not a
    function` and `TypeError: [...].toSorted is not a function` thrown while
    rendering `context-*.js` / `current-*.js`. Root cause: the bundled UI
    uses ES2023 Array methods (`Array.prototype.toSorted`/`toReversed`),
    which landed in Chrome 110, and stock API-33 emulator images ship
    Chromium 109 — one version below. Grep-verified full surface on the
    build: `toSorted`/`toReversed` are the boot-killers; `toSpliced`/`with`
    are unused but covered anyway; `Object.groupBy` is unused; the `.group(`
    hits are `console.group`; `findLastIndex`/`Object.hasOwn`/
    `structuredClone`/`.at()` already exist on 109; `Map.groupBy`/
    `Promise.withResolvers`/`Promise.try` are already polyfilled upstream.
    Fix: guarded never-overwrite polyfills added at the designated boundary
    `packages/app/src/runtime/polyfills.ts` (next to upstream's Safari
    gaps), committed `a179133c`, shipped by the engine/UI rebuild. This
    lowers the practical WebView floor: previously a blank page on Chromium
    109, now a booting UI (re-verified on the rebuilt canary: `typeof
    Array.prototype.toSorted/toReversed === "function"`, hydrated SPA with
    buttons > 0, no `toReversed`/`toSorted` exceptions in logcat, §10).
18. **Stale UI after an update: a leftover PWA service worker** (emulator
    `test33`, 2026-11-25) — after the canary with the polyfill was installed,
    the page still booted the PREVIOUS build. Evidence: the installed APK's
    `lib/x86_64/libopencode.so` contains only the new bundle names
    (`index-BPioNbox` present; `index-CRNOeG92`/`current-CiEYH2o0` absent),
    yet the page's own `fetch("/", {cache:"no-store"})` returned HTML
    referencing `index-CRNOeG92.js` — reachable only from Cache Storage —
    while `fetch("/_assets/index-BPioNbox.js")` returned 200 from the engine.
    Root cause: `sw.js` (Workbox `generateSW` from `vite.pwa.ts`:
    `navigateFallback: "/index.html"` with a denylist for `api`/`auth`/
    `_assets`/`assets`, per-asset precache integrity, `skipWaiting: false`,
    `registerType: "prompt"`) registered by earlier installs survives in
    preserved app data; its navigation route answers every navigation with
    its precached old `index.html` and its precache route serves the old
    chunks, so the current engine archive is bypassed and the new UI — with
    it the §4 #17 polyfill — never loads. `skipWaiting: false` also means a
    freshly served `sw.js` only waits for old clients, which is why the stale
    state persisted across relaunches. Fix, two Android-gated parts:
    `packages/app/src/entry.tsx` no longer registers `/sw.js` when
    `window.OpenCodeAndroid` is present and instead retires registrations and
    Cache Storage on load; `MainActivity.onPageFinished` evaluates the same
    retirement after every loopback load and reloads only when it removed
    something (transition boot: stale page → retire → reload → current UI;
    steady state: one no-op `evaluateJavascript` roundtrip). Desktop and web
    keep the upstream PWA behavior byte-for-byte.
    **Second-layer defect found in verification (2026-11-26):** the retirement
    itself ran (CDP showed 1 activated registration + a 2,807-entry
    `workbox-precache-v2` cache drop to 0/0 after install), but logcat never
    printed `retired N ... reloading` and no reload happened — WebView's
    `evaluateJavascript` serializes the async IIFE's pending Promise instead
    of awaiting it, so the completion callback received `"{}"`,
    `toIntOrNull()` yielded 0, and the reload branch was dead code. On a real
    v4→v5 update that leaves the user stuck on the stale page. Fix: the script
    now reports the count through the existing JS bridge
    (`window.OpenCodeAndroid.serviceWorkerRetired(n)` → `Bridge` marshals to
    the main thread → `MainActivity.onServiceWorkerRetired` logs and reloads);
    `evaluateJavascript` is called with a `null` callback since it cannot
    deliver the value. Verified end-to-end on `test33` (§10): the genuine
    overlay transition retired 2 then 1 entries through the bridge and
    reloaded onto the current UI.
    **Third-layer root cause found in verification (2026-11-27) — why v4's
    worker can never install on Windows-built APKs:** the SW's precache
    fetch of `index.html` receives HTTP 200 with the full body, yet rejects
    with `TypeError: Failed to fetch` at `sw.js:1:5880` (Workbox's
    `await fetch(r, …)` carrying the manifest's Subresource-Integrity
    option), the worker goes `redundant` within ~120 ms, and the
    registration auto-removes — every boot, so fresh stale state can never
    form on this build. Root cause: our commit `58f05449` ("LF-normalized
    UI archive") folds HTML to LF in `cli/script/app-assets.ts` before
    embedding (it fixed the CSP hash disagreement, §4 #1), while Workbox's
    `manifestTransforms` (`packages/app/vite.pwa.ts`) hashed the RAW
    on-disk file — which on a Windows checkout carries CRLF in the injected
    theme-preload block (current `dist/index.html`: 33 CRLF + 116 bare-LF
    lines). Live proof on v4 (`test33`): manifest declares `index.html`
    integrity `sha256-ybxjcV8PDqy+…`, served bytes (9,610, LF-only) hash
    `sha256-VOU/f7xW…` → mismatch → install rejects; the 6 entries that do
    land are non-HTML files whose raw and served bytes are identical (e.g.
    `web-app-manifest-512x512.png` `sha256-kJ44HJQ9…` matches exactly).
    Current-build proof: `dist/sw.js` declares `sha256-fHmFbS1…` = the raw
    hash of `dist/index.html`, while the archive serves the LF-folded bytes
    (`sha256-u5QIMOg…`). Upstream Linux CI builds are all-LF so they are
    unaffected — that is how the original 2,807-entry state on this
    emulator (from a pre-`58f05449` install) formed. Fix: `vite.pwa.ts`
    now folds `.html` entries to LF before hashing, mirroring
    `app-assets.ts`, so integrity describes the bytes the engine actually
    sends. Consequence for §10: v4 alone cannot produce the registration
    state the transition test needs, so the test boots a **stale-creator
    fixture** — this build with the Android retire paths temporarily
    disabled (clearly marked `TEMPORARY … REVERT before shipping`) so its
    worker registers and precaches exactly like a pre-fix install, then
    overlays the bridge-fixed canary.
19. **PTY broker abort on terminal open (Scudo double-free, SIGABRT)**
    (emulator `test33`, 2026-11-27) — opening a terminal from the session
    header More… → Terminal logged `Failed to create terminal ClientError:
    UnexpectedStatus: 500` and the `pty-broker-http` child aborted:
    tombstone frames `PtyBroker.spawn+314 → process → serveCmd → serve →
    httpLoop`, abort message `Scudo ERROR: invalid chunk state when
    deallocating address 0x6ffa08e08810`. Root cause:
    `app/src/main/native/opencodepty.c` `spawn()` set `argv[0] = path` and
    then called both `free_strings(argv, …)` (which frees `argv[0]` = `path`)
    and `free(path)` — a double free present since the file's first commit
    (`1e731aea`). Fix: the second `free(path)` removed with an ownership
    comment (`argv[0]` owns the string). Rebuild verified live on `test33`:
    `broker response: spawned pid=11742`, data stream (`GET /data/1`) opens,
    no abort in logcat/tombstone afterwards.
20. **Reload after SW retirement dropped engine auth → pairing screen**
    (FIX-A probe, 2026-11-27) — the retirement reload added in §4 #18 used
    `webview.reload()`, but the SPA entry consumes and strips
    `?auth_token=` at boot, so the reloaded URL had no credentials and the
    app fell back to "Connect to a server". Two companion defects found in
    the same probe: (a) the WebView disk cache kept serving the stale
    fixture page (`index-BPioNbox.js`) even after the archive changed, and
    that page re-registered its worker from cache (retirement loop); (b)
    the retire script ran once at `onPageFinished` and lost the race against
    the stale page's own `register()` on load. Fix (all in `MainActivity.kt`):
    `webview.clearCache(true)` on every launch so each boot starts from the
    engine's current archive; `authUrl(baseurl, password, cacheBust)` rebuilds
    the query keeping other parameters, re-appends `auth_token`, and adds an
    `oc_reload` cache-buster; `onServiceWorkerRetired` reloads through
    `authUrl(webview.url, …)` preserving the current route instead of a bare
    `reload()`; the retire script waits 200 ms and sweeps up to 5 passes to
    close the register/retire race.
21. **Shipped APK embedded the fixture-era UI archive (stale engine ELF)**
    (host, found 2026-11-28) — the ptyfix and authfix test APKs served
    `index-BPioNbox.js` (the stale-creator fixture bundle, retire gate
    disabled) with zero `retired` lines and a re-registering worker, i.e.
    every §4 #18 fix appeared broken. Root cause: `packages/app/dist` and
    `jniLibs/<abi>/libopencode.so` were last built 2026-11-27 08:58/09:02
    — *during* the fixture window — and the engine ELF embeds the UI archive
    at build time (`cli/script/build.ts` → `buildAppArchive`); reverting the
    fixture flips changed only source, not the already-built ELF, and the
    subsequent Kotlin-only APK builds (gradle `assembleRelease`) happily
    repackaged the stale ELF. Evidence: unzip-scan of the artifacts —
    `opencode-fixture-stale-creator-signed.apk`, `…-ptyfix.apk`,
    `…-authfix.apk` all contain `index-BPioNbox.js`; only
    `…-canary.apk` (built before the fixture window) contains
    `index-CN2Silb-.js`. Fix: rebuild the engine with
    `bun run script/build-engine.ts` (both ABIs; it re-runs the web build
    and re-embeds the archive) after any UI-source change before signing;
    standing practice — APK builds that touch `packages/app/**` or
    `vite.pwa.ts` are never Kotlin-only rebuilds.
22. **Terminal clipboard pill could never open from a real touch (FIX-A)**
    (emulator `test33`, 2026-11-28) — the pill's document-level `pointerdown`
    closer ran on the *same* bubbling event that arms the container's 500 ms
    hold: while the pill is closed `inside()` is false, so `close()` cleared
    the just-armed timer and no real (bubbling) long press could ever open
    the pill — only a non-bubbling synthetic event did. Fix
    (`gui-plugins/src/terminal/clipboard-bar.tsx`): the closer returns early
    unless the pill is open. Verified on the rebuilt archive
    (`index-B6cB57Cm.js`) with a synthetic 500 ms `pointerdown`
    **`bubbles:true`** on the visible terminal: pill present mid-hold and
    after release (`Copy`/`Paste`/`Select all`), outside press dismisses it;
    `gui-plugins` typecheck clean (1,184 files). A second defect surfaced in
    the same probe: with the pill *open*, a re-press on the terminal armed
    the container's hold first and the document closer (bubble phase) then
    cleared that same event's timer, so every other long press was dead and
    the pill alternated open/closed — real `adb input swipe` long presses
    reproduced it exactly (open, dead, open…). Fix: the closer runs in the
    **capture** phase, so dismissal happens before the next hold arms.
    Copy/Paste route through `androidHost().writeClipboard/readClipboard`
    when the WebView clipboard API denies; the round-trip and repeat
    real-touch long presses are re-run on the rebuilt archive.
23. **x86_64 bundled git died of SIGSYS, then could not resolve hosts
    (two-layer fix)** (emulator `test33`, 2026-11-30) — the local git
    battery was green on arm64 but every x86_64 `git` run died
    `Fatal signal 31 (SIGSYS) SYS_SECCOMP`. Layer 1 root cause: the
    static-musl build's `#ifdef SYS_xxx` branches issue legacy
    x86_64-only syscalls (`SYS_select` 23, `SYS_poll` 7, `SYS_lstat` 6 …)
    that the app's zygote-installed seccomp allowlist kills (policy =
    allowlist → default KILL; bionic installs a SIGSYS→ENOSYS override,
    musl-static has SIG_DFL). A ground-truth probe (`seccprobe.c`, 461
    verdicts / 208 denied, run under the engine's real filter via
    `/api/shell`; probe must live in the app `lib/x86_64` dir because
    `app_data_file` blocks `execute_no_trans`) is the authority over AOSP
    `SYSCALLS.TXT` parsing; aarch64 has none of those legacy syscall
    numbers, so it compiles the modern paths and was green — which is why
    this was missed. Fixes: guard flips in musl (`SYS_poll` and friends
    forced to the modern branch, exactly what aarch64 already compiles)
    + ENOSYS emulation for `faccessat2`/`fchmodat2`, applied idempotently
    by `.cache/git-build/patch-musl.ps1`, rebuilt into
    `jniLibs/x86_64/libgit{,remote}.so` (`602c86b4…`/`81f620de…`).
    Verified: `cl3.strace`/`cl4.strace` show **zero SIGSYS**,
    `ppoll`×16 / raw `poll`×0, DNS resolver threads survive. Layer 2
    root cause (surfaced once SIGSYS was gone: clone exited a clean 128
    with `Could not resolve host: github.com`) — musl's resolver reads
    `/etc/resolv.conf`, absent on Android, and falls back to
    `127.0.0.1:53` where nothing listens → `EAI_AGAIN` (bionic resolved
    the same name fine, so the network was never the problem). Fixes:
    `musl/src/network/resolvconf.c` reads `OPENCODE_RESOLV_CONF` first
    (falls back to `/etc/resolv.conf`), and
    `EngineService.stageResolvConf()` writes `files/resolv.conf` from
    `ConnectivityManager.activeNetwork → getLinkProperties → dnsServers`
    (scope ids stripped), wired as an engine env entry plus
    `ACCESS_NETWORK_STATE`; a stale file is kept when no servers are
    reported (a stale resolver beats 127.0.0.1). Verified on the dnsfix
    build: `files/resolv.conf` = `nameserver fec0::3` + `nameserver
    10.0.2.3`, engine env carries `OPENCODE_RESOLV_CONF`, `cl4.strace`
    DNS `sendto …:53` targets `fec0::3`/`::ffff:10.0.2.3` (never
    127.0.0.1) with the answer read back via `recvmsg`, TLS
    `connect :443` → 20.207.73.82, **`git clone` `cl=0` with README
    present**, local battery green, logcat zero `Fatal signal`/`SIGSYS`.
    The patch set changes aarch64 codegen (`faccessat2`/`fchmodat2` +
    resolvconf), so the arm64 ELFs must be rebuilt from the same musl
    (both-ABI consistency). The first 2.2.2 APK missed this: its arm64
    `libgit.so`/`libgitremote.so` were the Nov-2 originals and lacked
    `OPENCODE_RESOLV_CONF` (caught by scanning the signed APK, not
    assumed from the x86_64 run). Both were rebuilt 2026-12-01 with
    `zig cc --target=aarch64-linux-musl` against the patched musl and
    the existing `sysroot-aarch64` (curl 8.23.0 / mbedTLS 3.6.7 / zlib
    1.3.2), stripped to `3c5b4c60…`/`0f2ab940…`, and verified present in
    the signed APK. The rebuilt APK differs from the x86_64-verified
    `2F586C67…` artifact only in those two entries (§1.2). Arm64 DNS
    behavior still needs the Redmi: there is no arm64 emulator here.

## 5. Honest limitations

- **Git**: binaries are static musl cross-builds of upstream release tarballs
  (digest-pinned); the `templates not found in /share/git-core/templates`
  stderr warning on clone is benign (no man/git-core share tree shipped —
  noted, not suppressed with hacks). `wget` does not exist on this device
  (toybox speaks `wget`-as-curl only; probe recorded `Permission denied`).
- **WebView floor**: the UI build assumes a modern Chromium and uses ES2023
  Array methods natively; stock API-33 emulator images ship WebView 109,
  which predates them and used to boot to a blank page. The port now carries
  guarded polyfills for that surface (`runtime/polyfills.ts`, §4 #17), so
  WebView 109 boots; anything older than 109 is untested and not claimed.
- **No fff syntax search, no persistent terminal binaries, no parcel
  watcher**: upstream provides no bionic builds; upstream android branches
  fail these safely (fs.watch fallback). Only true while the engine build
  enables the `android` export condition (§4 #7).
- **Engine lifecycle = app lifecycle**: swiped-away app stops the engine
  (desktop parity). MIUI battery freezer acts as a third state: cached-app
  freeze + uid process-group kill can take the app+engine even with the
  service started (§4 #12). Returning to the app re-attaches a fresh engine
  through the `onStart` resync; session history survives (proven this round:
  all battery sessions persisted through ≥4 engine restarts). Users can
  exempt the app in MIUI battery settings (guidance in
  `DEVICE-TEST-RUNBOOK.md` / README). OEM behaviour, not an upstream or port
  defect; recorded honestly rather than papered over with a permanent FGS.
- **Phantom-process culling (Android 12+)**: long background sessions on OEM
  ROMs with aggressive culling can end the engine between app reopens —
  reopen respawns it with history intact.
- **API key handling**: keys live only in the engine config on device
  (`XDG_CONFIG_HOME`); this repo ships/commits none.
- **UI freshness across rebuilds**: the WebView profile keeps the first
  install's PWA precache until one full process close after the update lets
  the waiting worker activate (official workbox prompt flow; standard PWA
  behaviour). The engine binary and its reporting are fresh immediately.
- **debug.memory console error on boot**: upstream desktop-debug-only gui
  plugin (`packages/gui-plugins/src/debug/contract.ts` — "off in release
  executions"); its Ipc is legitimately inactive on the web runtime, so the
  embedded web app logs `Unsupported Ipc: debug.memory`. Upstream web
  runtime shows the same; not-applicable to the Android shell, no change.
- **`server-request-queue` boot warning** ("server thrashing detected"):
  engine-side upstream logging noise observed on first boot; settles.
- **packages/app `bun typecheck` halts on an upstream pointer file**:
  `src/custom-elements.d.ts` ships (upstream `dev` unchanged) containing a
  bare path line `../../ui/src/custom-elements.d.ts`, which `bun check`
  parses as a syntax error and stops the whole app package before checking
  anything. Validated locally only by swapping the referenced declaration in
  and reverting byte-for-byte (the audit's Android edits typecheck clean that
  way; gui-plugins typechecks clean normally). Not fixed here because the
  file is outside the port's changed set; worth an upstream PR.
- **In-app updater scope**: `UpdateManager` targets **this port's own GitHub
  repo** (`FXYT/OpenCodeAndroid`); it never self-updates the engine from
  upstream (`OPENCODE_DISABLE_UPDATE_CHECK=1`, §2 row 20). Success path
  requires a published release with one APK asset + digest asset (§2 row 24).

## 6. Update/sync process

Two update flows, both genuine:

1. **Upstream sync (source), manual and non-automatic** —
   `packages/android/script/sync-upstream.ts`: fetch official repo
   (`upstream` remote, `dev`), report distance, preview incoming commits,
   refuse on a dirty tree, merge `--no-edit`, list conflicts; dry-run mode
   previews without merging. Demonstrated [host] previously: clean-tree
   dry-run reported the port vs `upstream/dev` and previewed 10 incoming
   commits without merging. Rebuild chain: engine builds → populate jniLibs
   → gradle → sign → install (README).
2. **In-app updates (§5) — `UpdateManager.kt`** — `check()` queries
   `https://api.github.com/repos/FXYT/OpenCodeAndroid/releases/latest`;
   requires exactly one asset and a publishable digest contract (asset
   `digest` mandatory; refusal without it); compares versions; `install()`
   downloads the APK, verifies the SHA-256 digest, and commits through
   Android's `PackageInstaller` (same signing key → data preserved). Every
   outcome reaches the page as `opencode-android-update` events the official
   updater states consume ([device] error-path evidence §7 T20).

Model catalog updates need no port work (engine fetches live; bundled
snapshot refreshes with upstream via flow 1).

## 7. Device test log (2026-11-02 evidence round)

At-a-glance run plan: `DEVICE-TEST-RUNBOOK.md` (T-numbers there map to the
§2 rows). Device: Redmi Note 10S `w4hyzpsszprgibsk`, Android 13, arm64-v8a;
APK = final v4 artifact on the physical device + canary debug build for CDP
drives (same package/signature; devtools only on debuggable builds by design,
`MainActivity.kt` gate). Engine API driven over `adb forward tcp:4096` with
the per-boot Basic token (derived from the page-load line in canary runs;
the release build no longer logs it — §4 #13).

### Git battery (§2 rows 22–23) — all [device]

- **G0a env probe** (`POST /api/shell`): `PATH` = `/data/user/0/com.fx.opencode/files/bin:/system/bin:/system/xbin` (bin farm first); `command -v git` → `/data/user/0/com.fx.opencode/files/bin/git`; `ls -l` shows the symlink → `<nativeLibraryDir>/lib/arm64/libgit.so`; `git --version` → **git 2.56.0**; `git --exec-path` resolves inside the farm.
- **G0b pre-init detection**: `GET /api/vcs` → `{"branch":{}}` (no provider yet).
- **G1 init**: `POST /api/vcs/init` → **204 No Content**; `ls -la .git` on device: real repo (`HEAD`, `config`, `refs/`, `objects/`); `git symbolic-ref --short HEAD` → `master`.
- **G2 branch info**: engine `vcs.get` with explicit `?directory=` → `{"provider":"git","branch":{"current":"master"}}`. Note: the no-query GET can serve a stale empty snapshot from the location cache — the official UI always sends `directory=`, and the explicit query rebuilds the node; documented as upstream location-cache behavior, not a port defect.
- **S2 status/numstat**: files `hello.txt`, `src/nested/x.js` created on device; `GET /api/vcs/status?directory=…` → `[{"file":"hello.txt","additions":1,"deletions":0,"status":"added"},{"file":"src/nested/x.js",…}]` (engine-internal `status -z` + numstat through `libgit.so`).
- **S2 stage+commit** (device shell via `/api/shell`): `git add -A && git commit -m "init: device battery"` → commit **`608fb9c4eb7133ac051321eb16de1da05be8874d`** authored **`OpenCode|opencode@localhost`** — the SYSTEM-scope default identity wiring works (§2 row 23).
- **S3 user-config precedence**: `git config --global user.name "F X"` + email → second commit **`7dcb7fc|F X|f@fx.dev`**; `--unset` both → `git config` reads back the defaults (`OpenCode`/`opencode@localhost`) — user config wins, defaults restored.
- **S4 diff + restore**: modify `hello.txt` → `GET /api/vcs/diff?directory=…&mode=working` → correct unified patch (`@@ -1 +1,2 @@ / +modified-line`); `git restore hello.txt` → diff `[]`.
- **S7 re-init conflict**: `POST /api/vcs/init` on an existing repo → **409 Conflict**.
- **S5 HTTPS clone**: `git clone --depth 1 https://github.com/octocat/Hello-World <TMPDIR>/clonetest` → **EXIT:0**, `README` present, cleanup done. Transport path = `git-remote-https` (via the `libgitremote.so` symlink) + `cacert` through `GIT_SSL_CAINFO`. Benign `templates not found` stderr (§5).
- **S6 worktrees**: branch-less create → `WorktreeError` with git's own `fatal: invalid reference` message (faithful propagation); create branch `wt-battery` → `POST /api/worktree` → `{"directory":"…/files/data/opencode/worktree/608fb9/quiet-star"}`; on-device `git worktree list`:
  `/storage/.../workspace 7dcb7fc [master]` and `…/worktree/608fb9/quiet-star 7dcb7fc (detached HEAD)`;
  remove with the true directory → success; wrong-directory remove attempt → clean `WorktreeError` (`Worktree directory unavailable…`); branch cleanup verified.

### T7 chat round-trip — [device]

Session `ses_e6426099fffeZ4kxaekTXt6ceg` created via `POST /api/session` with
`{"model":{"providerID":"opencode","id":"deepseek-v4.1-flash-free"}}` (note:
the ref key is `id` — `modelID` is rejected with a schema `InvalidRequestError`,
caught during the battery). Prompt `Reply with exactly this token and nothing
else: PONG-DEVICE-V3` → assistant streamed exactly **`PONG-DEVICE-V3`**,
finish stop, ~2.9 s, cost 0, via the durable-inbox admission path. Engine-side
evidence (messages endpoint reply excerpt quoted in the session log); the
session remained open in the UI and persisted across engine restarts (canary
CDP screenshot `oc-chat-roundtrip.png`).

### T18 engine supervisor respawn — [device]

Controlled kill of the engine child from a same-uid device shell
(`POST /api/shell` → `kill <pid>`); logcat:

```
16:08:35.819 W OpenCodeEngine: engine exited code=130
16:08:36.826 I OpenCodeEngine: engine spawned        (+1.007 s)
16:08:38.112 D OpenCodeEngine: engine: server listening on http://127.0.0.1:4096 (+2.3 s)
```

New engine pid 4093 confirmed in `ps`; token rotation per spawn noted (Basic
token re-derived; a stale token simply gets a clean 401 `Authentication
required`, no crash).

### T19 provider/model catalog — [device]

`GET /api/provider` → built-in provider `opencode`
(`apiKey":"public"`, baseURL `https://opencode.ai/inference/openai/v1`).
`GET /api/model` → **8 free models** with full capability entries (tools,
input/output, temperature, context/IO limits, zero cost rows).

### T20 updater error path — [device] (canary CDP)

`window.OpenCodeAndroid` present in-page (JSI bridge). Direct call
`startUpdateCheck()` → `RESULT:true`; page event log:

```json
[{"status":"checking"},{"status":"error","message":"Could not read the latest OpenCode Android release from GitHub."}]
```

`logcat -s OpenCodeUpdate`: `GitHub releases API returned HTTP 404` (repo has
no releases yet). Screenshot `oc-update-check-error.png`. Success path stays
[pending] until a real newer release exists (§10).

### PTY REST surface — [device]

`POST /api/pty` → `{"id":"pty_19bd46e7b001aJ6ppdZLLW6ZqU","title":"Terminal
6ZqU","command":"/system/bin/sh","args":["-l"],"cwd":"<workspace>","status":"running","pid":1717}`;
removed afterwards (`/api/pty` back to `[]`). (Full transport round-trip:
§8 T5.)

### Lifecycle / MIUI records — [device]

- `dumpsys activity services` on the app: `.EngineService` started with
  `infoAllowStartForeground … PROC_STATE_TOP`, plus the WebView
  `SandboxedProcessService` record — the plain-service + supervision design
  runs as intended on an OEM ROM.
- Kill records in the events buffer: deliberate swipe = `am_kill …
  SwipeUpClean`; silent battery death = `SmartPower: com.fx.opencode/…
  state=inactive adj=0 … process died` while `ProcessMemoryCleaner …
  state=hibernation` compaction ran — cached-app freezer + uid-level
  process-group kill, no OOM/lmkd involvement (§4 #12).
- Mitigations applied and verified on this device during the battery:
  `dumpsys deviceidle whitelist +com.fx.opencode`, `am set-standby-bucket
  com.fx.opencode active`, `svc power stayon true` + `KEYCODE_WAKEUP`.
  User-facing guidance hoisted into the runbook/README.

### Canary / CDP infrastructure — [device]

Canary = debug `app-debug.apk` (239,684,306 B), same package + signing cert;
WebView devtools only on debuggable builds (intentional gate). CDP client at
`%TEMP%\oc_cdp.ps1` (attach, evaluate, screenshot) drives the official UI:
session tabs open, Settings routes (`/settings`), About panel DOM captured
(name/role/buttons/links verified), update-check states captured from the
live `opencode-android-update` events.

### Final artifact install + cold start — [device]

`adb install -r app-release-signed.apk` → **Success** over the canary
(same cert → overlay, data preserved; prior round also proved uninstall +
fresh-install parity). Cold-start timings in §1.1; version
`versionCode=3 / versionName=2.2.1` via `dumpsys`; `auth_token-hits: 0`
(full-buffer scan after boot); engine proc
`u0_a296 2111 1962 … libopencode.so serve --hostname 127.0.0.1`; screenshot
`oc-final-installed.png`.

### Performance / size — [device]

- App process (WebView-heavy): PSS total ≈ 261,388 KB with Graphics (incl GL)
  ≈ 134,732 KB, Native Heap ≈ 30,300 KB (screenshot rendering of the official
  UI dominates; matches the in-app Chromium).
- Engine child: RSS ≈ 240 MB class sample (`ps` RSS 246,560 KB) — the embedded
  UI archive + Bun runtime; a Bun-based process, not a port artifact.
- Installed base.apk 223,271,277 B; external data dir du ≈ 24,565 KB
  (engine SQLite + session artifacts + staged git farm).
- Release-build sizing options (`isMinifyEnabled=false` reviewed;
  resource/zipalign handled by gradle) — any shrink step must not weaken the
  engine/UI fidelity; current artifact size is dominated by the two native
  ELF sets (engine ×2 ABIs + ripgrep ×2 + git ×2), all required by §2.

### x86_64 (§2 row 25) — [emulator verified 2026-11-30]

AVD `test33` (API 33, x86_64) on `opencode-v5-2.2.2-signed-dnsfix.apk`
(sha256 `2F586C67313FC166526E28FA0D456FE926A37B9ED0ECBBDC61C4FEE7265E8EC7`,
223,283,565 B): install success, engine boot, `/api/info` HTTP 200,
local git battery green, HTTPS clone `cl=0` with README under strace
(zero SIGSYS; DNS to `fec0::3`/`10.0.2.3`, TLS `:443` connected),
logcat zero crash signals — the full smoke battery that §10 had queued
(§4 #23 records the SIGSYS + musl-DNS root causes and fixes). APK
unzip-scan: x86_64 `libgit.so`/`libgitremote.so` = `602c86b4…`/
`81f620de…` (poll+DNS fix), arm64 = `613bad3e…`/`495c9a60…` (Nov-2
originals). The 2026-12-01 release rebuild (`97C417FA…`, §1.2) changes
only those two arm64 entries — now `3c5b4c60…`/`0f2ab940…`, both
containing `OPENCODE_RESOLV_CONF`; x86_64 and all non-native bytes are
identical, so the emulator evidence above applies to the release's
x86_64 half. Arm64 device run pending.

## 8. Historical device rounds (2026-10-29 … 2026-11-01)

Kept for evidence completeness; each was device-verified in its round:

- **T5 Terminal transport round-trip** (Redmi 2026-10-31): full radnotu
  create/resize/exit through the official engine API after §4 #9; logcat
  chains in `.cache/t5-device-evidence.md`.
- **T13 ripgrep on-device execution** (2026-10-31): `ripgrep 15.2.0 (rev
  e89fff89ac)`, NEON, PCRE2 10.45; `.cache/ripgrep-device-evidence.md`.
- **T1 boot + version provisioning** (2026-10-29): engine self-reports
  `2.2.0` (before: `0.0.0-opencode-android-…`, §4 #6).
- **T2 free-tier streaming** (2026-10-29): "PONG" streamed on Big Pickle; +
  2026-11-02 T7 on DeepSeek free (both provider gate clean).
- **T3 session persistence** (2026-10-29): force-stop + relaunch preserves
  history (`oc-persist.png`).
- **T4 tool file editing** (2026-10-29): write+shell tools; `pong.txt`
  byte-verified (`PONG`, 4 bytes) (`oc-edit.png`).
- **T10 provider config surface** (2026-10-29): integrations catalog, key
  entry, durable connected state across engine respawn, removal + toast
  (`oc-prov/oc-key/oc-anth/oc-clean.png`).
- **T11 Settings → About** (2026-10-29 … 2026-11-01): official panel + FX
  developer/community content, layout pixel-checked; the Visit Website
  full-width defect was fixed on device evidence (specificity fix) and
  re-verified (`about-device-2026-11-01.png`).
- **T12 event-stream warning settle** (2026-10-29 + re-checked 2026-11-02):
  boot burst of `event stream disconnected` / `server thrashing` warnings
  appears and settles; streaming unaffected. (Runbook "device confirm" item:
  the 2026-11-02 round adds one more observation of the same settle pattern.
  Classified resolved-upstream-noise.)
- Historical emulator round on `emulator-5554` (AVD `test35`, API 35) exists
  for T1–T4; the 2026-11-02 x86_64 row uses `test33` (API 33).

## 9. Final release APK verification (2026-11-02)

- Final artifact facts: §1.1 (v4, signed, installed, cold start verified,
  redaction verified on the artifact itself).
- Prior final round (2026-11-01) facts preserved: v3 artifact
  215 MB SHA `C071629A…D8DC6DB`, install success + boot smoke on the Redmi
  with the then-current token line (which motivated §4 #13).
- 2.2.2 release rebuild (2026-12-01): §1.2 — signed with the same key,
  APK Signature Scheme v2+v3, `zipalign -c -p 4` clean. Zip-level CRC
  comparison against the x86_64-verified `2F586C67…` artifact shows the
  only changed entries are the two arm64 git ELFs, both now carrying the
  musl `OPENCODE_RESOLV_CONF` resolver patch. Device/T20 verification is
  still pending on the Redmi.
- Signing continuity: same debug keystore across all builds → every
  `adb install -r` overlays in place with app data preserved; the CI release
  key will be the production key going forward (§6).

## 10. Master checklist — remaining items (honest, explicit)

| Item | Class | What it needs |
| --- | --- | --- |
| T20 success path | [server side verified 2026-12-01; device pending] | `FXYT/OpenCodeAndroid` release `2.2.2` is published (not draft/prerelease) with exactly one asset, `opencode-v5-2.2.2.apk`, 223,283,565 B, digest `sha256:97c417fa…`; unauthenticated `releases/latest` returns that tag, one asset and the same digest. Device side still pending on the Redmi: install the 2.2.1 baseline (`0C3B13D4…`, versionCode 3), then in-app check → `downloading` → `installing` → PackageInstaller overlay; confirm `dumpsys package` versionCode 4 / 2.2.2 and that sessions/data survived |
| Arm64 git DNS on the Redmi | [device pending] | 2.2.2's arm64 `libgit.so`/`libgitremote.so` now contain `OPENCODE_RESOLV_CONF`; on-device `git clone` an HTTPS repo with DNS from Wi-Fi and mobile data, confirm `cl=0`, README present, no `SIGSYS`; x86_64 was already verified on the byte-identical x86_64 half |
| T6–T9, T18, T19 recheck on 2.2.2 | [device pending] | repeat the terminal/SSE, supervisor respawn, and provider-catalog checks from §7 on the published artifact; re-capture logcat per test |
| Heavy-load stability, RAM, CPU, ANR | [device pending] | reproduce the prior heavy-load renderer deaths under logcat + `dumpsys meminfo`; record cold start, engine/WebView RSS, CPU, `onTrimMemory` levels and any ANR; compare 2.2.2 vs the 2.2.3 candidate |
| 2.2.3 renderer/lifecycle build | [host build/sign verified; device pending] | candidate `46ff0185…` (§1.3), versionCode 5/2.2.3, same key, only `classes.dex` differs from 2.2.2; adds `onRenderProcessGone` rebuild (3/min budget + URL restore), foreground-gated sync poll, `onDestroy` leak cleanup, splash pause, stable-run reset of the respawn budget. Still to do on the Redmi: install over 2.2.2, test renderer kill/return and activity churn |
| Fresh About screenshot (2.2.2) | user decision | capture on the Redmi after the 2.2.2 install; the previous `oc-about.png` predates this release |
| Mic capture, file chooser, downloads, page notifications (§2 rows 13–16) | [device pending] | physical interaction on the Redmi (each has its source path documented) |
| Background-alive engine streaming | [device pending] | streaming prompt while the app is backgrounded-but-alive on the Redmi (previous round root-caused the death records; the flow needs one foreground-triggered run) |
| Real paid-key streaming | [pending — no key] | any real Anthropic/OpenAI key (field device has none) |
| Terminal clipboard pill (§4 #16 → FIX-A) | [emulator verified 2026-11-28] | root cause + fix in §4 #22 (the document closer cleared the just-armed hold on every bubbling pointerdown, so a real touch could never open the pill); rebuilt archive `index-B6cB57Cm.js` on `test33`: synthetic 500 ms `pointerdown` with `bubbles:true` on the visible terminal opens the pill mid-hold and after release with `Copy`/`Paste`/`Select all`, outside press dismisses; clipboard round-trip + real `adb input swipe` long press pending on the dlname build; Redmi real-touch confirmation still outstanding |
| Bridge download save (§4 #15 → FIX-B) | [emulator pending] | CDP-driven `<a download href="blob:…">` eval on canary v5: file lands in Downloads (MediaStore query), toast shown, no crash; old crash record must stay absent |
| ES2023 polyfill on WebView 109 (§4 #17) | [emulator verified 2026-11-27] | canary v5 on `test33` (WebView 109.0.5414.123): CDP probe shows `typeof Array.prototype.toSorted === "function"` and `toReversed === "function"`, hydrated SPA (`document.querySelectorAll("button").length` = 3 first boot / 8 second boot), no `toReversed`/`toSorted` exceptions in logcat (only the pre-existing harmless `[plugin] debug.memory Unsupported Ipc` console line) |
| Stale PWA worker retirement (§4 #18) | [emulator verified 2026-11-27] | genuine stale-state → canary overlay update on `test33`: the **stale-creator fixture** (same build with the Android retire paths temporarily disabled + the `vite.pwa.ts` SRI fix, so its worker registers and precaches like a pre-fix install — v4 itself can never install its worker on a Windows-built APK, §4 #18 third layer) produced CDP state `controlled:true`, 1 `activated` registration, 2,806-entry `workbox-precache-v2` cache (install resumed after one transient failure at 2,672/2,806; retry fetched exactly the 134 missing entries, all HTTP 200, and host-side audit verified all 2,806 manifest hashes against the archive transform); `adb install -r` the bridge-fixed canary (`F25BCE42…4A08EE8`) over it produced logcat `09:55:30.178 retired 2 stale service worker entries, reloading` (1 registration + 1 cache) then `09:55:39.043 retired 1 stale service worker entries, reloading` (the stale page's own `register()` racing the retire — converges, no loop), and the current UI hydrated (`index-CN2Silb-`, buttons > 0, `toSorted`/`toReversed` functions); CDP afterwards: `controller:false`, `getRegistrations()` 0, `caches.keys()` 0; second boot: **0** retirement lines, steady hydrated UI (8 buttons) |
| IME/keyboard input in terminal (BUG-KEYBOARD) | [emulator verified 2026-11-28] | `test33` (kbfix build): real `adb shell input tap` on the terminal focuses the *visible* terminal's textarea (`document.activeElement` inside `[data-component=terminal]`) and opens Gboard (`mInputShown=true` + screenshot; `adjustResize` reflows the WebView above it); IME-commit path: CDP `Input.insertText` (the `beforeinput` insertText a soft keyboard produces) → ghostty `handleBeforeInput` → `onData` → PTY (`POST /data/1`) → shell executed `touch /sdcard/Download/oc-kbd-proof.txt` (file created, app uid); composition path (`compositionstart/update/end` on the textarea, what CJK/suggestion commits take) → same chain → `oc-comp-proof.txt` created; physical keys: Enter reaches the PTY, `adb shell input text` chars reach the shell (the injection itself drops chars at Gboard-open speeds — an adb artifact); `Input.IME.*` is not implemented in WebView 109 (method-not-found) and `Input.insertText` silently no-ops when focus sits on another terminal's textarea (test artifact, not user-reachable); no code change needed — the planned textarea-focus fix is unnecessary |
| CRASH-3 GPU round (RenderThread allocator/GPU) | [analysis pending] | heap-corruption records from 2026-11-02 re-read end-to-end; decide mitigation (surfaceless vs. hardware acceleration) on evidence |
| 2.2.3 candidate install + data preservation | [device pending] | overlay 2.2.3 over 2.2.2 on the Redmi with the same debug keystore; sessions survive, git battery re-runs, renderer-death recovery exercised |

Nothing above is claimed done without its evidence; remaining items are
blocked on external decisions, credentials, or physical-device actions
exactly as the audit instruction requires.

## 11. 2.5.0 security and release-control addendum (2026-12-28)

- **Native companion provenance changed.** The zig/musl static companions are
  retired (musl assumes 4 KB pages; official ripgrep 15.2.0 musl assets fail
  the 16 KB RELRO/alignment check). `librg.so`, `libgit.so` and
  `libgitremote.so` for both ABIs are now NDK r27 bionic ELFs (API 26) built
  from SHA-256-pinned sources (ripgrep 15.2.0 `--features pcre2`, Git 2.56.0,
  zlib 1.3.2, mbedTLS 3.6.7, curl 8.23.0) by `script/build-companions-16k.sh`
  / `.github/workflows/android-companions.yml`, pinned in
  `companions.sha256` (verified: all six match the tree).
- **No protection weakened for 16 KB.** Every companion keeps full RELRO and
  `BIND_NOW` (`-Wl,-z,relro -Wl,-z,now`); `libopencodepty.so` gains the same
  flags plus 16 KB max/common page size in `CMakeLists.txt`. NEEDED is only
  `libc.so` + `libdl.so` (bionic); `check-elf-16k.py` now gates jniLibs, both
  freshly built engines, and all 10 native libraries extracted from the
  assembled release APK. The engine ELFs report `relro=absent` in their
  program headers (unchanged upstream Bun artefacts).
- **Engine x86_64 16 KB is an upstream Bun/JSC limit**, not bypassed or
  binary-patched: `WTF::pageSize` RELEASE_ASSERTs against the compile-time
  4 KB `CeilingOnPageSize` on x86_64 Linux/Android; Bun builds WebKit with
  `USE_64KB_PAGE_BLOCK=0` and needs a cross-built Android ICU to change it.
  The app caps pre-ready startup exits at three, sets an explicit failed
  state, and drops the foreground notification while failed in front. Residual
  risk: the x86_64 engine is non-functional on 16 KB-page kernels until
  upstream Bun supports it; arm64 16 KB is expected (JSC allows 64 KB pages)
  but not device-verified.
- **Attack surface trimmed.** Removed the musl `resolv.conf` staging code and
  `ConnectivityManager` usage from `EngineService` (bionic Git uses Android's
  resolver natively). `GIT_TEMPLATE_DIR` is an empty app-private directory;
  `GIT_CONFIG_SYSTEM` carries the default identity and Android-only
  `safe.directory=*`. No new permissions, exported components or WebView
  settings changes.
- **Release control.** `.github/workflows/android-release.yml` refuses to
  overwrite an already-published release tag (only an unpublished draft from
  an interrupted run is replaced), recompresses deflated entries at zlib 9
  while keeping STORED entries stored, pins the signing certificate
  (`32b44b2d…b65cb450`), asserts `ai.opencode.android` / `versionCode 10` /
  `2.5.0`, and emits `SHA256SUMS.txt`. Matching the prior cycle, 2.5.0 is the
  single consolidated release; no interim versions were published.
- **Residual risks unchanged:** engine-owned provider keys live in
  app-private storage (not Keystore-wrapped unless the engine does so),
  debug signing identity retained for update continuity, best-effort RE
  resistance only, and no physical ARM64 hardware run in this cycle.
