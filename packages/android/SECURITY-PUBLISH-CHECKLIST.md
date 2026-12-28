# Security checklist before publishing this repository

Requirement this audit answers: everything below must go public without
shipping API keys, passwords, signing keystores, tokens, or other secrets.
Scope: every file the publish commit makes visible (tracked files plus the
android-port additions), and the settings files the build reads.

## Method

- filename sweep of `git ls-files` for keystore/key/env/credential artifacts
- content scans of the tracked tree (`git grep`) for private-key blocks and
  key-shaped literals (`sk-ant`, `sk-proj`, `ghp_`, `github_pat_`, `AKIA`,
  `AIza`, `xox*`, `glpat-`)
- the same patterns over every added line of the android port
  (`git diff -U0`)
- ignore-policy verification (`git check-ignore`) for machine-local and
  regenerable artifacts

## Findings

| # | Area | Result |
| - | ---- | ------ |
| 1 | Keystore / JKS / P12 / PFX files | None tracked, none staged. The signing keystore lives outside the repository (`%USERPROFILE%\.android\debug.keystore`) and is gitignored by policy; it must never be copied into the tree. No committed release `signingConfig` exists in `app/build.gradle.kts`. |
| 2 | PEM / private key blocks | None. `cacert.pem` in `app/src/main/assets/` is Mozilla's public certificate bundle (pinned by sha256 in `script/build-git-android.ts`), not a private key. |
| 3 | API keys / tokens | Only upstream's own public test strings remain: `AKIAIOSFODNN7EXAMPLE` (Amazon's documented example access key) in the bedrock provider tests, and one key-shaped literal inside the http-recorder redaction test fixture — both shipped public in the upstream repository already. No bearer tokens, no personal PATs, no provider keys. |
| 4 | User credentials / runtime state | Engine auth is runtime-only: the supervision token is generated per engine boot, held in memory (`EngineService.State`), and never persisted or committed. Provider keys entered in the app live in the device `/data-user` files, never in the source tree. |
| 5 | Machine-local build settings | `local.properties` (SDK path) is gitignored. Tracked `gradle.properties` holds only build flags (`jvmargs`, `parallel`, `caching`, styling). |
| 6 | Regenerable/local artifacts | Root `.gitignore` covers `.cache` (toolchain, sources, logs, device diagnostic capture); `packages/android/.gitignore` covers `app/build/`, `.gradle/`, `local.properties`, `*.log`, `*.apk`, and `test-screenshots/` (screenshots are reviewed and added individually). The 200+ MB engine ELFs stay untracked by design (`libopencode.so`); the regenerable-but-small companions (`librg.so`, `libgit.so`, `libgitremote.so`) are committed so builds reproduce. |
| 7 | Shipped binaries | `libopencode.so` (official engine build), `librg.so` (ripgrep 15.2.0 source, `--features pcre2`), `libgit.so`/`libgitremote.so` (Git 2.56.0 + zlib 1.3.2 + mbedTLS 3.6.7 + curl 8.23.0 from sha256-pinned sources), all rebuilt as NDK r27 bionic ELFs for 16 KB pages via `script/build-companions-16k.sh` / `android-companions.yml`; companions pinned in `companions.sha256`, checker `script/check-elf-16k.py` runs in CI on jniLibs, engines and APK extracts. None embed user credentials. |

## Signing identity (permanent process)

- The app is signed with the user's local Android keystore under
  `%USERPROFILE%\.android\debug.keystore` (password is Android's public
  default; the non-secret part that matters is the certificate sha256
  recorded in `AUDIT.md`).
- Rule 1: that file must never enter the repository; a separate offline
  backup should be kept, since losing it would break future in-place updates.
- Rule 2: in-app updates require byte-identical certificate continuity, so
  every published release must be signed with this same keystore. Switching
  to a new key is a one-way door that would force every user to reinstall —
  only do it with an announced migration.
- Release procedure: build, sign, verify sha256, publish the APK as a GitHub
  Release asset of this repository; GitHub computes the asset `digest` the
  in-app updater requires (digest-missing releases are refused by design).

## Residual notes

- The early history of this repository is a fork of the public upstream
  `sst/opencode`; its already-public history is not re-audited here. All
  local commits (the android port) were scanned as part of this audit.
- Before `git push`, rerun the two content scans (`git ls-files` filename
  sweep and `git grep` pattern sweep) so an accidental local file cannot slip
  into the publish commit.
