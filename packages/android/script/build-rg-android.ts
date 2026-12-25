#!/usr/bin/env bun
/**
 * Deprecated: official ripgrep release binaries are not 16 KB page compatible.
 *
 * The ripgrep 15.2.0 static musl assets publish 16 KB-aligned PT_LOAD headers,
 * but their GNU_RELRO ends are not 16 KB aligned (arm64 `0x851000`, x86_64
 * `0x727000`) and the writable load's p_align is `0x1000` on x86_64. Bionic on
 * Android 15+ devices with 16 KB memory pages rejects such ELFs.
 *
 * `librg.so` is therefore rebuilt from the pinned ripgrep 15.2.0 source with
 * `-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384 -Wl,-z,relro
 * -Wl,-z,now` (keeping the PCRE2 feature and musl static linkage) by
 * `script/build-companions-16k.sh`, normally through the
 * `.github/workflows/android-companions.yml` workflow. Every output is checked
 * with `script/check-elf-16k.py` before it is committed and hashed in
 * `companions.sha256`.
 */
console.error(
  "build-rg-android.ts is retired: official ripgrep 15.2.0 binaries fail the 16 KB page-size RELRO/alignment checks.\n" +
    "Build and verify 16 KB companions with script/build-companions-16k.sh (see .github/workflows/android-companions.yml).",
)
process.exit(1)
