# OpenCode for Android 2.5.0

Release date: 2026-12-28

This is the public source and binary release of the Android port of OpenCode:
the official engine and original UI, running fully on-device. The APKs are
built from the source in this repository by the public
`.github/workflows/android-release.yml` workflow.

2.5.0 is the 16 KB page-size and runtime-hardening release: every bundled
native library is rebuilt or linked for 16 KB pages, startup failures now end
on an explicit error screen instead of a loading loop, and the engine, PTY
broker, updater and Git staging were hardened. The full 16 KB story, including
the one part upstream Bun blocks, is stated below without rounding up.

## 16 KB page-size support (Android 15+ 16 KB devices)

Every native library shipped in the APK is checked in CI by
`script/check-elf-16k.py` (PT_LOAD `p_align` 0x4000 on all load segments, and
GNU_RELRO end 16 KB-aligned unless RELRO is absent):

| Library | 16 KB ELF | On-device (x86_64 16 KB emulator) |
| --- | --- | --- |
| `libopencodepty.so` (both ABIs) | Pass, linked explicitly with `-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384 -Wl,-z,relro -Wl,-z,now` | ELF check only (16 KB end-to-end terminal not reachable: engine aborts before the UI); terminal PTY spawn/Ctrl+C verified on 4 KB emulator |
| `librg.so` ripgrep 15.2.0 (both ABIs) | Pass, RELRO end aligned | `--version`, `--pcre2` lookahead/backreferences, `-n` all exit 0 |
| `libgit.so` Git 2.56.0 (both ABIs) | Pass, RELRO end aligned | `--version`, init/add/commit/status/diff/log, HTTPS clone exit 0 |
| `libgitremote.so` git-remote-http (both ABIs) | Pass, RELRO end aligned | HTTPS `clone` / `ls-remote` against GitHub exit 0 |
| `libopencode.so` engine (both ABIs) | Pass (`p_align` 0x4000/0x10000, RELRO absent) | **x86_64 16 KB kernel: aborts at startup (upstream Bun/JSC limit, see below)** |

### What changed

- The three companion binaries per ABI are no longer zig/musl static builds.
  musl's allocator assumes 4 KB pages and crashes on a 16 KB kernel, and the
  old ELFs failed the alignment/RELRO check. They are now rebuilt from the
  pinned sources (ripgrep 15.2.0 source, Git 2.56.0, zlib 1.3.2, mbedTLS 3.6.7,
  curl 8.23.0) against Android NDK r27 bionic (API 26) by
  `script/build-companions-16k.sh`, in the reproducible
  `android-companions.yml` workflow. Resulting ELFs are dynamic bionic ELFs
  linked with full RELRO and 16 KB max/common page size.
- Git uses Android's native resolver (the musl `resolv.conf` shim is gone),
  and the app stages `git-upload-pack`, `git-receive-pack` and
  `git-upload-archive` symlinks plus an empty `GIT_TEMPLATE_DIR` so local
  clones and maintenance commands work without template warnings.
- `libopencodepty.so` is linked for 16 KB pages in the app CMake build.
- The engine binaries (`libopencode.so`) already have 16 KB-aligned load
  segments.

### Known upstream limitation: engine on x86_64 16 KB pages

Bun 1.4.4's JavaScriptCore has a compile-time page-size ceiling of 4 KB on
x86_64 Linux/Android (`WTF::Config::initialize` calls `WTF::pageSize`, which
RELEASE_ASSERTs against `CeilingOnPageSize`). Bun's own WebKit build sets
`USE_64KB_PAGE_BLOCK=0`, so the Android x86_64 runtime aborts before serving.
Rebuilding Bun/WebKit for Android x86_64 16 KB requires a cross-built Android
ICU and a custom engine build, which is out of scope for this release. This
is **not** bypassed or binary-patched; the app treats it as a genuine boot
failure.

What the app now does on that device: the supervisor gives up after three
pre-ready engine exits and enters an explicit failed state
(`Engine stopped — retry in OpenCode`); the UI shows the mark splash with an
error and a Retry action instead of waiting forever. There is no
"Starting the local engine..." status text.

Expected but **not device-verified**: Linux arm64 JSC allows 64 KB pages and
Bun's arm64 runtime has no x86_64 page-size ceiling, so the arm64-v8a engine
should run on 16 KB arm64 devices. No arm64 runtime was available in this
cycle, so this release makes no verified claim for arm64 16 KB runtime.

Practical scope of 2.5.0:

- 4 KB-page devices (the vast majority of Android devices today): full
  functionality. This cycle verified engine boot, Home UI, terminal, Git
  HTTPS, ripgrep and notifications on an Android 15 (API 35) x86_64 emulator
  at 4 KB pages; the 2.4.0 full UI, preview and updater runs were on Android
  13 (API 33) x86_64.
- 16 KB-page x86_64 devices (emulators/dev kits): bionic companions
  (`librg.so`, `libgit.so`, `libgitremote.so`) verified on-device;
  `libopencodepty.so` is ELF-compliant. The engine cannot start until
  upstream Bun supports 16 KB x86_64 pages.
  The supervisor stops after three pre-ready exits and enters an explicit
  failed state (logcat-verified on the 16 KB image; a failure-screen
  screenshot was not captured because that emulator image was unstable).
- 16 KB-page arm64 devices: all ELFs are compliant; runtime unverified here.

## Runtime and stability fixes

- **Fast, honest engine failure.** Pre-ready engine exits are capped at three
  attempts (mid-run crashes still get the larger backoff budget), the failed
  phase is explicit and surfaced immediately to the UI as error + Retry.
- **Teardown hardening.** Notification Exit, swipe-away and service destroy
  share one one-shot asynchronous teardown path; `killEngine()` waits for an
  in-flight spawn so teardown cannot leave an orphan engine child. A failed
  engine no longer holds a foreground notification while the app is in front.
- **Foreground-service compliance.** Non-action starts promote immediately so
  Android cannot kill the app with `ForegroundServiceDidNotStartInTime`, then
  apply the foreground policy; a rejected background start is logged, not an
  uncaught crash.
- **PTY broker robustness.** Malformed requests return an error frame instead
  of killing the connection; duplicate terminal ids are rejected (race-safe);
  null `cwd` is handled; the `spawned` frame precedes reader/reaper output;
  idle/half-written HTTP requests time out after 15 s; event streams close
  cleanly when a terminal terminates.
- **Notification taps.** Taps that arrive before the page is loaded are queued
  and delivered once the UI is ready; the extra is consumed once so a
  configuration change cannot replay it.
- **Update cache hygiene and ABI selection.** Cached update APKs are deleted
  after install/check (previously tens of MB could accumulate). The updater
  now prefers the per-ABI APK matching `Build.SUPPORTED_ABIS`
  (`OpenCode-<version>-<abi>.apk`), falling back to the universal APK and
  then a sole APK, roughly halving the download size on devices with a
  published ABI build.
- **Smaller APKs.** All deflated APK entries are recompressed at zlib level 9
  during release assembly (stored entries such as `resources.arsc` are kept
  stored); this removes several hundred KB per APK with identical contents.

## Carried forward from 2.4.0

- Mark-only splash matching the official desktop `LoadingSplash` (no
  "Starting the local engine..." text); authenticated startup gate.
- Git on shared storage: `safe.directory=*` on Android, idempotent init,
  worktree/stage/commit/diff/refresh working in UI and terminal.
- HTML preview via `srcdoc` sandbox on WebView 109; native loopback-only
  `PreviewActivity` for live URLs (desktop Electron-only element pick/comments
  remain desktop-only).
- Terminal: real PTY with files, pipes, redirects, env, exit codes, Ctrl+C/D,
  resize, Git HTTPS; toolchains Python/Node/Rust/C++ remain blocked by W^X at
  targetSdk 36 (no bypasses).
- Workspace SAF picker authoritative with short prompt and real cwd; restore
  default.
- Notification foreground policy, Exit and wake-lock actions, update checks
  with SHA-256/signature/version/package verification and data-preserving
  installs.

## Artifacts

- `OpenCode-2.5.0-universal.apk` - arm64-v8a + x86_64
- `OpenCode-2.5.0-arm64-v8a.apk`
- `OpenCode-2.5.0-x86_64.apk`
- `SHA256SUMS.txt`

Signing certificate SHA-256 (all releases, unchanged for update continuity):
`32b44b2d6ffd0535ee5df83256b3e74816cd2820a50f9f89a9fa29bcb65cb450`

## Install / upgrade

Install over any existing `ai.opencode.android` build signed with the same key
(data preserved). Updating from 2.4.0 or earlier works in-app; first update
from this source shows Android's one-time "allow installs from this source"
gate. The old `com.fx.opencode` package is separate and cannot be updated in
place. Package identity is intentionally unchanged (`ai.opencode.android`,
label **OpenCode**) to preserve update continuity.

## Compatibility / limitations

minSdk 26, targetSdk 36, arm64-v8a + x86_64. Verified in this cycle on x86_64
Android 15 (API 35) images: at 4 KB pages, engine boot, Home UI, terminal,
Git HTTPS, ripgrep and notification behavior; at 16 KB pages, bionic
companions (ripgrep + Git including HTTPS clone) and the 3-attempt engine
failure state for the Bun x86_64 limit (`libopencodepty.so` checked as ELF
only; terminal PTY verified on the 4 KB emulator). Preview, updater flows and
the wider UI matrix were last verified on the Android 13 (API 33) x86_64
emulator in 2.4.0; the 2.5.0 failure-screen UI and live in-app update were
not device-captured. Not device-verified: physical ARM64 devices, arm64
16 KB runtime, API 26-28 and 34-36 (no hardware). Python/Node/Rust/C++
blocked by W^X (above). Provider streaming untested (no credentials). fff
search unavailable.

Full evidence register: `packages/android/FINAL-REPORT.md` section 19.

## License

MIT, like upstream OpenCode. See `THIRD-PARTY-NOTICES.md`.
