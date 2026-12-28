# Source snapshot notes

This repository contains the complete source used to build OpenCode for
Android 2.5.0. It is published as a clean source snapshot rather than the
full upstream development history: the port tracks `sst/opencode` as a fork,
and the complete history can be reproduced by cloning upstream and applying
this tree.

## What is included

- `packages/android` — the complete Android shell, native PTY code, Gradle
  project, build scripts, resources and documentation.
- `packages/app`, `packages/core`, `packages/cli`, `packages/session-ui`,
  `packages/ui` and the other packages — full source, including every Android
  port change.
- Root build files, lockfile, license and notices.

## What is not included

| Omitted | Why | How to reproduce |
| --- | --- | --- |
| `libopencode.so` | ~180 MB build artifact per ABI; exceeds practical repository size | `bun run script/build-engine.ts --abi=<abi>` |
| Console marketing videos (`*.mp4`) | ~42 MB of website media, not used by the Android app | Available in the upstream `sst/opencode` repository |
| Build outputs, APKs, screenshots, caches | Generated locally | `gradlew assembleRelease` |

The small companion libraries (`librg.so`, `libgit.so`, `libgitremote.so`) are
included for both ABIs so that the repository builds without a host
cross-toolchain. Their SHA-256 values are pinned in
`packages/android/companions.sha256`. Since 2.5.0 they are Android NDK r27
bionic ELFs built for 16 KB pages (ripgrep 15.2.0 + Git 2.56.0 from
hash-pinned sources, with zlib 1.3.2, mbedTLS 3.6.7 and curl 8.23.0) by
`packages/android/script/build-companions-16k.sh` /
`.github/workflows/android-companions.yml`; `script/build-git-android.ts`
re-verifies the pins and stages the Git binaries. The former zig/musl static
companions are retired (musl assumes 4 KB pages and fails the 16 KB check).

The engine binary is built from the source in this tree by
`script/build-engine.ts`, not downloaded prebuilt. The UI is embedded in that
engine build by the upstream CLI build script.

## Building

See [`README.md`](README.md) and
[`packages/android/README.md`](packages/android/README.md) for the complete
build chain, prerequisites and verification workflow.
