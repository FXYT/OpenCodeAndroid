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
| `script/build-rg-android.ts` | Ships ripgrep for Android from the official 15.2.0 static musl release assets (both ABIs, hash-pinned) |
| `script/build-git-android.ts` | Verifies the hash-pinned Git 2.56.0 sources and stages the cross-built static `libgit.so`/`libgitremote.so` ELFs into jniLibs |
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

## Building the ripgrep companion

The engine uses ripgrep for file search (`packages/core/src/ripgrep`). Android
executes it from `nativeLibraryDir` as `librg.so`, which is exactly where the
engine's android resolver looks. Since ripgrep **15.2.0** the official
releases include static `aarch64-unknown-linux-musl` assets — self-contained
ELF binaries that run natively under the Android (bionic) loader — so no
NDK/rust toolchain is involved (the former 15.1.0 NDK source build is gone;
it could not even run on Windows Smart App Control hosts, which block cargo's
unsigned build scripts with `os error 4551`):

| ABI | Official 15.2.0 asset | tarball sha256 (pinned constant + sidecar) |
| --- | --- | --- |
| arm64-v8a | `aarch64-unknown-linux-musl` | `800b1e7206afe799dfb5a6901f23147cfaabe0e52210538100f61e86e1740915` |
| x86_64 | `x86_64-unknown-linux-musl` | `33e15bcf1624b25cdd2a55813a47a2f95dbe126268203e76aa6a585d1e7b149c` |

```sh
bun run script/build-rg-android.ts        # or: --abi=arm64-v8a / --abi=x86_64
```

The script downloads the pinned assets (cached under `.cache/`), verifies each
download against the release's own `.sha256` sidecar AND the pinned constant,
extracts, and installs the binary as `jniLibs/<abi>/librg.so`. Cached archives
are re-verified against the pin on every run, so replaced release assets cannot
slip through. (`core/src/ripgrep/binary.ts` still pins 15.1.0 for its runtime
download on other host platforms; the android branch never downloads — it only
takes `librg.so` from `nativeLibraryDir`.)

## Building the git companion

Upstream diff/review/worktree support is Git-powered (`core/src/git.ts`,
`plugin/vcs/git.ts`). Android has no preinstalled git and executes native code
only from `nativeLibraryDir`, so the port cross-compiles Git **2.56.0** from the
pinned upstream tarball (digest from kernel.org's signed `sha256sums.asc`) into
two fully static musl ELFs, shipped as:

| jniLibs entry | Produced from | Role |
| --- | --- | --- |
| `libgit.so` | the core git binary | engine git operations (`gitExecutable()` resolves it next to the engine, like ripgrep) |
| `libgitremote.so` | `git-remote-http` | URL remote helper; at boot `EngineService` symlinks `git-remote-{http,https,ftp,ftps}` onto it under `GIT_EXEC_PATH` (remote-curl dispatches on the remote's URL, not argv[0]) |

Link strategy: static links of pinned zlib 1.3.2 → mbedTLS 3.6.7 LTS → curl
8.23.0 (all built from their own upstream sources through zig 0.14.1 as the
cross-compiler plus the NDK's llvm-ar/llvm-strip); no dynamic dependencies, so
the bionic loader runs them directly. The full recipe is in the header of
[`script/build-git-android.ts`](script/build-git-android.ts), with per-ABI
`config.mak` knobs documented there (`NO_REGEX=NeedsStartEnd`, `NO_RUST`, ...).

```sh
bun run script/build-git-android.ts        # or: --abi=arm64-v8a / --abi=x86_64
```

The repository snapshot already ships these ELFs for both ABIs so a plain
checkout builds without a host git toolchain. They are pinned in
[`companions.sha256`](companions.sha256); run `sha256sum -c companions.sha256`
to verify them, and regenerate with the script above if you change any pinned
source or compiler version.

`EngineService.stageGitSupport()` then prepares Git's runtime needs at boot:
the engine env gets `GIT_CONFIG_SYSTEM` (a lowest-precedence default identity
"OpenCode <opencode@localhost>" so commits work on stock devices — any user
configuration wins), `GIT_SSL_CAINFO` (Mozilla's CA bundle, hash-pinned in
`assets/cacert.pem`), and `PATH`/`GIT_EXEC_PATH` pointing at the
`bin/<git-name> → lib*.so` symlink farm. Git helpers the app does not ship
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
  Stopping), the live terminal count, an **Exit** action that gracefully stops
  the engine, PTYs and process while preserving on-disk data, and an
  **Acquire/Release wake lock** toggle backed by a real partial wake lock.
  Actions work from the shade without opening the app. Swiping the app away
  stops it like closing a terminal (`onTaskRemoved` tears down cleanly).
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
  repo (`FXYT/OpenCodeAndroid` GitHub Releases). A release may publish
  universal, arm64 and x86_64 APKs; the updater deliberately picks the
  universal asset so every device can install the same update. It refuses
  assets without GitHub's SHA-256 `digest`, re-hashes the download locally,
  checks the package name, signing certificate and version code, then installs
  through Android's `PackageInstaller`. Same key + same package means app
  data survives the overlay.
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
