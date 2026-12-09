# Source snapshot notes

This repository contains the complete source used to build OpenCode for
Android 2.3.0. It is published as a clean source snapshot rather than the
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

The small companion executables (`librg.so`, `libgit.so`, `libgitremote.so`)
are included for both ABIs so that the repository builds without a host
cross-toolchain. Their SHA-256 values are pinned in
`packages/android/companions.sha256`; the recipes that regenerate them are
`packages/android/script/build-rg-android.ts` (official hash-pinned ripgrep
release) and `packages/android/script/build-git-android.ts` (Git 2.56.0
cross-compiled from hash-pinned sources).

The engine binary is built from the source in this tree by
`script/build-engine.ts`, not downloaded prebuilt. The UI is embedded in that
engine build by the upstream CLI build script.

## Building

See [`README.md`](README.md) and
[`packages/android/README.md`](packages/android/README.md) for the complete
build chain, prerequisites and verification workflow.
