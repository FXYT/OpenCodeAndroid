# OpenCode for Android

Runs the official OpenCode engine and its original web UI fully on-device, in
the Electron pattern: an embedded runtime in the app process serves the UI and
an in-app Chromium (`WebView`) renders it. Nothing is a re-implementation: the
engine binary is compiled out of this repository with the official Bun
cross-compile target, and the UI is the untouched `packages/app` build.

```
┌─────────────────────────────────────────────────────────────────┐
│  Android app process (ai.opencode.android)                      │
│                                                                 │
│  MainActivity (WebView=Chromium)  ←  http://127.0.0.1:<port>    │
│         │  window.OpenCodeAndroid bridge (Bridge.kt)            │
│         ▼                                                       │
│  EngineService (foreground service + control notification)      │
│         │  exec(nativeLibraryDir/libopencode.so serve)          │
│         ▼                                                       │
│  OpenCode engine (packages/cli compiled bionic ELF)             │
│   · HTTP API + UI server   · providers via user API keys        │
│   · agents, tools, sessions  · terminal PTYs via PtyBroker      │
│   · free models (no key)   · live models.dev catalog refresh    │
│                                                                 │
│  PtyBroker (PtyBroker.kt + opencodepty.c, in-process)           │
│   loopback TCP control channel, raw data channel per terminal   │
└─────────────────────────────────────────────────────────────────┘
```

## Layout

| Entry | Purpose |
| --- | --- |
| `app/src/main/native/opencodepty.c` | Native pty spawner (fork + pty master), the JNI surface `OpenCodePtyNative` binds |
| `app/src/main/java/.../OpenCodePtyNative.kt` | JNI declarations for the above |
| `.../PtyBroker.kt` | Engine-side pty wire protocol host (see `core/src/pty/pty.android.ts`) |
| `.../EngineService.kt` | Engine supervisor: engine spawn, env, restart budget, lifecycle, foreground notification (status, terminal count, Exit, wake lock) |
| `.../MainActivity.kt` | WebView shell: engine URL + credentials, chooser/mic perm, downloads |
| `.../Bridge.kt` | `window.OpenCodeAndroid` (`notify`, `openExternal`, `openBrowser`) |
| `script/build-engine.ts` | Runs the official CLI build for both Android ABIs with release version provisioning, then populates jniLibs |
| `script/populate-jni-libs.ts` | Places the engine ELF into jniLibs after engine builds |
| `script/build-rg-android.ts` | Retired: the official 15.2.0 static musl release binaries fail the 16 KB page-size RELRO/alignment check (see `build-companions-16k.sh`) |
| `script/build-git-android.ts` | Verifies the pinned Git 2.56.0 / curl / mbedTLS / zlib / cacert sources, checks each ELF's machine, strips and stages the NDK-built `libgit.so`/`libgitremote.so` into jniLibs (invoked by `build-companions-16k.sh`) |
| `script/build-companions-16k.sh` | Builds ripgrep 15.2.0 + Git 2.56.0 companions from pinned sources against NDK r27 bionic with 16 KB page-size + full RELRO flags (run by `.github/workflows/android-companions.yml`) |
| `script/check-elf-16k.py` | CI gate: verifies PT_LOAD 16 KB alignment and 16 KB-aligned RELRO end on every bundled ELF (jniLibs, built engines, APK extracts) |
| `script/trim-apk.py` | Release helper: zlib-level-9 recompression of deflated APK entries and per-ABI APK extraction (keeps STORED entries stored) |
| `script/sync-upstream.ts` | Fetches + merges the official OpenCode repo into this port's branch |
| `settings.gradle.kts`, `build.gradle.kts`, `app/build.gradle.kts` | Gradle build definition |

Android-only changes land in separate `*.android.ts` files or narrow branches,
selected by export conditions (`#pty`, `#fff`, `#persistent-pty-binary`) or
existing `process.platform === "android"` branches, so the engine keeps every
other runtime intact.

## Engine targets

`packages/cli` build script got the android targets (both stable in Bun 1.4.4):

| Target | `OPENCODE_TARGET` | Binary target | Engine output |
| --- | --- | --- | --- |
| real phones | `android-arm64` | `bun-linux-aarch64-android` | `packages/cli/dist/cli-android-arm64/bin/opencode` |
| emulator | `android-x64` | `bun-linux-x64-android` | `packages/cli/dist/cli-android-x64/bin/opencode` |

## Building the engine (host = Windows/macOS/Linux)

Prerequisites: Bun >= 1.4.4 (`bun upgrade`).

```sh
# from the repository root
bun install --ignore-scripts

# restore the post-install wiring the official flow runs
bun run --cwd packages/core fix-node-pty

# both ELFs, with the release version provisioning (see below), then
# populate jniLibs - in packages/android, on PATH with bun available:
bun run script/build-engine.ts          # or: --abi=arm64-v8a / --abi=x86_64
```

Selected Android notes:

- Each `build.ts` run deletes the entire `packages/cli/dist` first (upstream
  behaviour). `build-engine.ts` populates each ABI into `jniLibs` right after
  its build for this reason; copies already in the app package survive the
  next run's wipe.
- Version provisioning (`build-engine.ts`): official engine builds receive
  `OPENCODE_VERSION` + `OPENCODE_CHANNEL` from the release pipeline
  (`.github/workflows/release.yml`). The wrapper passes the repository's
  declared version (root `package.json`, the same `versionName` the shell
  reports) and `channel=latest`, so the engine's request `User-Agent`
  (`opencode/latest/<version>/cli`) matches a stable release. A build without
  this provisioning stamps `0.0.0-<branch>-<run>` prerelease versions, and
  opencode.ai then rejects the build's free-tier (zero-cost model) requests
  with "OpenCode 1.18.0 or newer is required to use the free tier".
- Export conditions: `build.ts` additionally passes the `android` export
  condition when compiling android targets (see AUDIT §4 #7). Package-exports
  conditions resolve with the *build host's* platform, so the engine's
  condition-mapped imports in `packages/core` (`#pty`, `#persistent-pty-binary`,
  `#fff`) would otherwise bundle their glibc backends, which cannot load on
  bionic (`libc.so.6` not found on terminal create). With the condition, the
  engine bundles the upstream android branches: the PtyBroker pty adapter,
  and the documented-safe degradations for fff/persistent PTYs.
- `--skip-install`: the embedded web UI is part of the compiled ELF, so do NOT
  pass `--skip-web-ui` for the published binaries. The optional starter install
  behind `--skip-install` (extra-libc native packages at `build.ts`) additionally
  triggers the root `prepare` script, which fails on machines where the
  `node_modules/.bin` shims cannot run — Windows Smart App Control blocks those
  unsigned shims entirely ("unknown error"). On such machines `--skip-install`
  is always the correct value; the installs behind
  `bun install --ignore-scripts` + `bun run --cwd packages/core fix-node-pty`
  are the whole dependency set, and the `prepare` script (husky) is not needed
  by the build.
- `bun run build` style invocations resolve `node_modules/.bin` shims; on
  Windows machines with Smart App Control those unsigned shims cannot run at
  all. This port already calls vite directly (`bun node_modules/vite/bin/vite.js`)
  inside `build.ts`'s UI step, so `--skip-install` builds run shim-free.
- The embedded UI archive LF-normalizes every html entry
  (`packages/cli/script/app-assets.ts`): browsers hash inline scripts over the
  HTML parser-normalized content (CRLF folds to LF) while a runtime CSP hash
  computed over raw CRLF bytes disagrees, which would refuse the
  theme-preload script and blank the first paint. The archive carries the
  normalized bytes, so both sides hash the same content regardless of the
  checkout's line endings.

## Building the native companions (16 KB pages)

The engine uses ripgrep for file search (`packages/core/src/ripgrep`) and Git for
diff/review/worktree support (`core/src/git.ts`, `plugin/vcs/git.ts`). Android
has no preinstalled git and `nativeLibraryDir` is the only executable location,
so the port ships three native companions per ABI:

| jniLibs entry | Built from | Role |
| --- | --- | --- |
| `librg.so` | ripgrep 15.2.0 source (`--features pcre2`) | file search; the engine's android resolver takes `librg.so` from `nativeLibraryDir` (it is not symlinked into the terminal `PATH`) |
| `libgit.so` | Git 2.56.0 | engine git operations (`gitExecutable()` resolves it next to the engine) and the terminal's `git` symlink |
| `libgitremote.so` | `git-remote-http` | URL remote helper; `EngineService` symlinks `git-remote-{http,https,ftp,ftps}` onto it under `GIT_EXEC_PATH` (remote-curl dispatches on the URL, not argv[0]) |

**Why bionic, not musl:** the official ripgrep 15.2.0 static musl assets
failed Android 15's 16 KB page check (RELRO end and/or PT_LOAD alignment not
16 KB-aligned), and musl's allocator assumes 4 KB pages. 2.5.0 therefore
rebuilds all three companions from pinned sources against Android NDK r27
clang + bionic (API 26) with
`-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384 -Wl,-z,relro
-Wl,-z,now`. The resulting ELFs are dynamic bionic shared objects (`NEEDED`
only `libc.so`, `libdl.so`) with full RELRO / `BIND_NOW`.

Pinned sources (SHA-256 verified inside the script): ripgrep 15.2.0, Git
2.56.0 (digest cross-checked against kernel.org's signed `sha256sums.asc`),
zlib 1.3.2, mbedTLS 3.6.7, curl 8.23.0, plus the Mozilla CA bundle in
`assets/cacert.pem` (hash-pinned in `build-git-android.ts`).

```sh
# on a Linux host with the NDK r27 installed (CI runs this in
# .github/workflows/android-companions.yml and uploads the ELFs):
ANDROID_NDK_LLVM_BIN=/path/to/ndk/.../bin bash script/build-companions-16k.sh   # or: ... arm64-v8a / x86_64
```

Build notes:

- bionic folds pthreads into libc, so `PTHREAD_LIBS` is empty and
  `bionic-compat.h` provides a no-op `pthread_setcancelstate` shim for Git.
- bionic only exposes `getrandom(2)` from API 28 and minSdk is 26, so Git uses
  `CSPRNG_METHOD = /dev/urandom` (upstream wrapper.c fallback).
- Git resolves through Android's native resolver; there is no `resolv.conf`
  shim (`OPENCODE_RESOLV_CONF` was removed in 2.5.0).
- The `cacert.pem` staged for `GIT_SSL_CAINFO` is a public bundle; no private
  keys are shipped.

The repository already ships the resulting ELFs for both ABIs so a plain
checkout builds without a host companion toolchain. They are pinned in
[`companions.sha256`](companions.sha256); run
`python3 script/check-elf-16k.py app/src/main/jniLibs/*/*.so` and compare
`sha256sum` output against it to verify them. Regenerate through the
workflow/script above when a pinned source or toolchain changes.

`EngineService.stageGitSupport()` then prepares Git's runtime needs at boot:
the engine env gets `GIT_CONFIG_SYSTEM` (lowest-precedence default identity
"OpenCode <opencode@localhost>" plus `safe.directory=*` on Android so
shared-storage repos do not trip Git's dubious-ownership check),
`GIT_SSL_CAINFO`, `GIT_TEMPLATE_DIR` (an empty staged directory, since the
compiled-in template path points at the CI build directory), and
`PATH`/`GIT_EXEC_PATH` pointing at the `bin/<git-name> → lib*.so` symlink farm
(`git`, `git-upload-pack`, `git-receive-pack`, `git-upload-archive`, and
`git-remote-{http,https,ftp,ftps}`). Git helpers the app does not ship
(ssh-style remotes, credential managers, per-remote tools) are intentionally
absent.

## Building the APK

Prerequisites: JDK 17+ and an Android SDK (platform 36, build-tools 35+,
NDK 27.0.12077973, cmake 3.22.1 - `sdkmanager "cmake;3.22.1"`). The gradle
wrapper is committed (`gradlew.bat`/`gradlew`, 8.14.3), so no local gradle
install is needed - the wrapper downloads its distribution on first use. The
same chain runs in the repository's
[`android-release.yml`](../../.github/workflows/android-release.yml) workflow.

```sh
cd packages/android
gradlew.bat assembleDebug                              # Windows (./gradlew on unix)
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

If jniLibs changed (every engine rebuild does) and the build reports
`mergeDebugNativeLibs UP-TO-DATE`, delete the stale intermediates first:
`app/build/intermediates/merged_native_libs` and
`app/build/intermediates/stripped_native_libs` — then re-run `assembleDebug`,
and verify the APK's `libopencode.so` entries hash-match `jniLibs`.

The first `assembleDebug` downloads the Gradle Kotlin/Android plugins from
Google's Maven; keep network access enabled.

Release packaging (`.github/workflows/android-release.yml`) additionally checks
every ELF (jniLibs, freshly built engines, and all 10 native libraries
extracted from the assembled APK) with `script/check-elf-16k.py`, recompresses
the unsigned APK's deflated entries at zlib level 9 via `script/trim-apk.py`,
derives the per-ABI APKs from that same recompressed archive, zipaligns and
signs them, verifies the signing certificate (`32b44b2d…b65cb450`) and
badging (`ai.opencode.android`, `versionCode` / `versionName`), and refuses to
overwrite an already-published release tag.

## Runtime notes

- The engine serves its real origin on `http://127.0.0.1:<port>`; the WebView
  loads it with `?auth_token=<base64("opencode:"+password)>` as the official
  server authorization expects (a session cookie takes over after bootstrap).
  `cleartextTrafficPermitted` is scoped to loopback only
  (`res/xml/network_security_config.xml`).
- Web UI platform floor: `packages/app/vite.config.ts` builds the UI with
  vite's `target: "esnext"`, and its runtime uses ES2023 array methods
  (`toSorted`, `toReversed`). The port carries guarded polyfills for that
  surface (`packages/app/src/runtime/polyfills.ts`), so the UI boots on
  Chromium 109 (stock API-33 WebView) and newer; anything older than 109 is
  untested and not claimed.
- The engine's data directory is `<files>/data` (`XDG_DATA_HOME`), projects
  open in `<files>/workspace`, cache and config under the app dirs.
- Engine lifecycle: the engine is a child of the app process, supervised by a
  foreground service (`specialUse`) with one ongoing, silent notification. The
  notification is a control panel: engine status (Starting/Running/Restarting/
  Stopping/Failed), the live terminal count, an **Exit** action that gracefully
  stops the engine, PTYs and process while preserving on-disk data, and an
  **Acquire/Release wake lock** toggle backed by a real partial wake lock.
  Actions work from the shade without opening the app. Swiping the app away
  stops it like closing a terminal (`onTaskRemoved` tears down off the main
  thread, waiting for the engine child). Pre-ready engine crashes are capped at
  three attempts; after that the phase becomes explicit **Failed**
  (`Engine stopped — retry in OpenCode`), the foreground notification is
  dropped while the app is in front, and the UI shows the failed state with a
  Retry action instead of waiting out a startup timeout.
  The momentary notifications the original UI posts (`platform/android.ts` →
  `Bridge.notify`) keep working with their own runtime permission prompt.
- Executables land in `nativeLibraryDir` (`useLegacyPackaging` keeps them as
  real files). Terminal processes run through the broker; helpers that other
  platforms exec from app-writable directories are unavailable by Android
  policy, which is why these rides are in-process.
- Ergonomics degrade under Android policy with notes: file watching is
  `node:fs` based (backend "fs.watch"), fff syntax search is absent and the
  app's UI paths that need it report it, persistent terminals (terminal
  handoff across engine restart) are unavailable because their binary has no
  bionic build.
- Update checking is disabled (`OPENCODE_DISABLE_UPDATE_CHECK=1`); a custom
  build does not receive upstream channel updates. The model catalog is a
  separate thing: the engine refreshes the live models.dev catalog at runtime
  (etag-cached), so new models reach the app without any port-side code.
- In-app updates run through `UpdateManager.kt` against this port's own
  repo (`FXYT/OpenCodeAndroid` GitHub Releases). A release publishes universal,
  arm64-v8a and x86_64 APKs; the updater prefers the per-ABI asset matching
  `Build.SUPPORTED_ABIS` (`OpenCode-<version>-<abi>.apk`), falls back to the
  universal APK and then a sole APK. It refuses assets without GitHub's SHA-256
  `digest`, re-hashes the download locally, checks the package name, signing
  certificate and version code, then installs through Android's
  `PackageInstaller`. Same key + same package means app data survives the
  overlay. Cached update APKs are deleted after check/install/exit.
- **16 KB page sizes (Android 15+):** every bundled ELF (`libopencode.so`,
  `libopencodepty.so`, `librg.so`, `libgit.so`, `libgitremote.so` for both
  ABIs) passes `script/check-elf-16k.py` in CI. The companions and
  `libopencodepty.so` link for 16 KB pages; the engine binaries already carry
  16 KB-aligned load segments. **Known upstream limit:** Bun 1.4.4's
  JavaScriptCore aborts on a 16 KB-page x86_64 kernel (`WTF::pageSize`
  RELEASE_ASSERT against the 4 KB `CeilingOnPageSize`; `USE_64KB_PAGE_BLOCK=0`
  in Bun's WebKit build), so the x86_64 engine cannot start there; the app
  fails after three attempts with the explicit Failed state. Rebuilding
  Bun/WebKit for Android x86_64 is out of scope. arm64 (JSC allows 64 KB
  pages) is expected to work but is not device-verified in this tree. 4 KB
  devices are unaffected.
- MIUI/battery note: MIUI's cached-app freezer can stop cached apps at the
  uid process-group level (engine child included; sessions survive — the
  engine resyncs on reopen and the supervisor respawns within its budget).
  For long unattended runs exempt the app in MIUI battery settings, or use
  the adb hygiene commands in `DEVICE-TEST-RUNBOOK.md`.

## Syncing official updates

The port keeps every Android-specific change as real commits on its branch,
so upstream updates sync as a git merge (no patches, no regeneration):

```sh
cd packages/android
bun run script/sync-upstream.ts --dry-run   # fetch + preview incoming commits
bun run script/sync-upstream.ts             # fetch + merge (refuses a dirty tree)
```

The script adds the `upstream` remote (https://github.com/sst/opencode) on
first run, previews what arrives (excluding the docs site), and lists any
merge conflicts; conflicts can only appear in the few files listed in
`AUDIT.md §3` (the port's upstream touchpoints). Model-catalog updates need
no port work — the engine refreshes the live models.dev catalog at runtime —
while catalog *source* snapshot changes arrive with the merge itself. After a
clean merge, run the documented rebuild chain: both engine ABIs →
`populate-jni-libs` → `gradle assembleDebug` → install.

## Provider configuration

The engine's official provider layer drives everything; the port changes no
provider behaviour.

- **Free models, no account**: with no key configured, the engine's own
  `OpencodePlugin` activates the `opencode` provider with the public key and
  leaves only its zero-cost (`-free`) models enabled — dozens of models with
  tool support come up inside the normal model picker.
- **OpenCode Console account (paid/all models)**: Settings → auth →
  OpenCode Console device login; the verification link opens in the system
  browser and the engine polls for the grant (official device flow).
- **API keys (Anthropic, OpenAI, custom...) / custom endpoints**: the same
  UI auth screen writes them into the engine config under
  `XDG_CONFIG_HOME/opencode/` on device; arbitrary OpenAI-compatible
  endpoints work through the engine's own provider config there too. Keys
  live only on the device; this repository ships and commits none.

## Branding

Launcher icons come from `packages/desktop/icons/prod/android` (copied into
`app/src/main/res`). The app label is exactly **OpenCode**, with no build tag
or variant suffix. The engine's official Settings → About panel carries the
port attribution and the developer/community links; its components, fonts and
styling are the original app's own. Keep the attribution visible when
redistributing this build.
