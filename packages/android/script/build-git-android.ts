#!/usr/bin/env bun
/**
 * Verifies and stages Git for Android into `app/src/main/jniLibs/`.
 *
 * Unlike ripgrep (build-rg-android.ts), upstream Git publishes no official
 * static-musl release binaries, so the ELFs are cross-compiled from the pinned
 * sources on a build host before this script runs. Reproducibility lives in:
 *
 * 1. verifying every pinned source below against its sha256 — the Git tarball's
 *    digest is cross-checked into kernel.org's signed `sha256sums.asc`, and the
 *    CA bundle against curl.se/ca;
 * 2. validating each locally cross-built ELF's target machine against the ABI
 *    it will ship for;
 * 3. stripping, then copying the results as
 *
 *        git             →  jniLibs/<abi>/libgit.so        # the Git core binary
 *        git-remote-http →  jniLibs/<abi>/libgitremote.so  # URL remote helper
 *
 *    One helper binary serves all URL schemes: remote-curl (git 2.56.0,
 *    remote-curl.c main()) dispatches on the remote's URL, never on argv[0],
 *    and its scheme names are created by EngineService.symlinkGitBin at runtime
 *    under GIT_EXEC_PATH (git-remote-http/https/ftp/ftps → libgitremote.so).
 *
 * Build recipe (run once per ABI on the build host with zig 0.14.1 as CC, the
 * NDK's llvm-ar as AR, GNU make + sh for the Git Makefile; full command lines
 * and per-step verify output live in .cache/git-build/logs):
 *
 *   # toolchain root $b = packages/android/.cache/git-build
 *   # triple/<CC>  aarch64 → aarch64-linux-musl,  x86_64 → x86_64-linux-musl
 *   # 1. zlib 1.3.2 (hand-built per Makefile's own default config)
 *   #    for z in srcs/zlib-1.3.2/*.c: zig cc --target=$C -O2 -fPIC
 *   #      -DZ_HAVE_UNISTD_H -c ... ; llvm-ar rcs sysroot-$arch/lib/libz.a
 *   # 2. mbedTLS 3.6.7 LTS: cmake -DCMAKE_SYSTEM_NAME=Linux
 *   #      -DCMAKE_SYSTEM_PROCESSOR=$arch -DCMAKE_C_COMPILER=shims/$C-gcc.cmd
 *   #      -DCMAKE_BUILD_TYPE=Release -DENABLE_PROGRAMS=OFF -DENABLE_TESTING=OFF
 *   #      -DUSE_SHARED_MBEDTLS_LIBRARY=OFF -DUSE_STATIC_MBEDTLS_LIBRARY=ON
 *   #      -DCMAKE_POSITION_INDEPENDENT_CODE=ON ; cmake --install
 *   # 3. curl 8.23.0: same cmake bases, plus -DBUILD_SHARED_LIBS=OFF
 *   #      -DBUILD_CURL_EXE=OFF -DCURL_USE_MBEDTLS=ON
 *   #      -DMBEDTLS_{INCLUDE_DIR,LIBRARY,MBEDX509_LIBRARY,MBEDCRYPTO_LIBRARY}
 *   #      -DCURL_ZLIB=ON -DZLIB_{INCLUDE_DIR,LIBRARY}
 *   #      -DUSE_LIBIDN2=OFF -DCURL_USE_LIBPSL=OFF -DCURL_USE_LIBSSH2=OFF
 *   #      -DUSE_NGHTTP2=OFF -DCURL_DISABLE_LD[AP]S=ON -DCURL_USE_GSSAPI=OFF
 *   # 4. git: config.mak (both ABIs)
 *   #      NO_GETTEXT/NO_TCLTK/NO_PERL/NO_PYTHON/NO_EXPAT/NO_ICONV/NO_OPENSSL
 *   #      NO_REGEX = NeedsStartEnd   (musl lacks BSD REG_STARTEND)
 *   #      NO_RUST = YesPlease        (libgitcore needs cargo; optional upstream)
 *   #      NO_CROSS_DIRECTORY_HARDLINKS/NO_INSTALL_HARDLINKS = YesPlease
 *   #      CURLDIR/ZLIB_PATH = $b/sysroot-$arch, CURL_LDFLAGS = -lcurl
 *   #      EXTLIBS += -lmbedtls -lmbedx509 -lmbedcrypto
 *   #      CC = zig cc --target=$C, AR = llvm-ar, CFLAGS = -O2 -fPIC,
 *   #      LDFLAGS = -static
 *   #      make git git-remote-http git-remote-https
 *   # 5. place git and git-remote-http into $b/out/$abi/ (git-remote-https is
 *   #    a byte-identical copy of git-remote-http at link time; the scheme
 *   #    names are symlinks, so only one helper ships)
 *   # 6. fetch https://curl.se/ca/cacert.pem into $b/downloads (pin below)
 *
 * Run: bun run script/build-git-android.ts [--abi=arm64-v8a|x86_64]
 * Output: app/src/main/jniLibs/<abi>/libgit.so + libgitremote.so
 */
import { createHash } from "node:crypto"
import { copyFileSync, existsSync, mkdirSync, readFileSync, rmSync } from "node:fs"
import { execFileSync } from "node:child_process"
import path from "node:path"

const VERSION = "2.56.0"
const androidPackage = path.resolve(import.meta.dirname, "..")
const cache = path.join(androidPackage, ".cache", "git-build")
const jniLibs = path.join(androidPackage, "app", "src", "main", "jniLibs")
const assets = path.join(androidPackage, "app", "src", "main", "assets")

// Hash-pinned sources. git: kernel.org sha256sums.asc; the CA bundle: the
// https://curl.se/ca/cacert.pem download (Mozilla certdata of 2026-10-20).
const PINS = {
  "git-2.56.0.tar.xz":
    "26c56c296b38c0695b26fa95f475f1d01704d2d38e73465ca30b0b2f5dc789d3",
  "zlib-1.3.2.tar.xz":
    "d7a0654783a4da529d1bb793b7ad9c3318020af77667bcae35f95d0e42a792f3",
  "curl-8.23.0.tar.xz":
    "8dadd7d2536a314f982ad05a651b713f426bf7d02cc2c76cffb9796f2218e6c5",
  "mbedtls-3.6.7.tar.bz2":
    "a7e8bcbec0e6f761b4af24f25677626b35f762f68eef79c08677a363212d11f6",
  "cacert.pem":
    "796f1389bfea13c0ed78f663b765baaff54a508e5483786bd6ece73c5e3e3cbe",
} as const

// e_machine (ELF header, offset 18, little-endian u16) per shipped ABI.
const ABIS = {
  "arm64-v8a": { machine: 0xb7, out: "aarch64" },
  x86_64: { machine: 0x3e, out: "x86_64" },
} as const

// git-remote-https/ftp/ftps are exact copies of git-remote-http upstream and
// the runtime symlinks cover the scheme names, so only these two ship.
const BINARIES = ["git", "git-remote-http"] as const
const DESTINATIONS: Record<(typeof BINARIES)[number], string> = {
  git: "libgit.so",
  "git-remote-http": "libgitremote.so",
}

const sha256 = (file: string) =>
  createHash("sha256").update(new Uint8Array(readFileSync(file))).digest("hex")

for (const name of Object.keys(PINS) as Array<keyof typeof PINS>) {
  // The CA bundle ships twice: pinned in downloads, staged in app assets.
  const source = name === "cacert.pem"
    ? path.join(assets, name)
    : path.join(cache, "downloads", name)
  const hash = sha256(source)
  if (hash !== PINS[name])
    throw new Error(`${source} sha256 ${hash} does not match the pin ${PINS[name]}`)
}
// Restore the staged bundle from the verified download when it is missing.
if (!existsSync(path.join(assets, "cacert.pem"))) {
  copyFileSync(path.join(cache, "downloads", "cacert.pem"), path.join(assets, "cacert.pem"))
}
console.log("sources: all pins verified including assets/cacert.pem")

const ndk = process.env.ANDROID_NDK_LLVM_BIN ?? path.join(
  process.env.LOCALAPPDATA ?? "", "Android", "Sdk", "ndk", "27.1.12297006",
  "toolchains", "llvm", "prebuilt", process.platform === "win32" ? "windows-x86_64" : "linux-x86_64", "bin")
const strip = path.join(ndk, process.platform === "win32" ? "llvm-strip.exe" : "llvm-strip")
if (!existsSync(strip)) throw new Error(`llvm-strip missing at ${strip}`)

const only = process.argv.find((arg) => arg.startsWith("--abi="))?.slice("--abi=".length)
for (const abi of Object.keys(ABIS)) {
  if (only && abi !== only) continue
  const target = ABIS[abi as keyof typeof ABIS]
  for (const binary of BINARIES) {
    const source = path.join(cache, "out", target.out, binary)
    if (!existsSync(source)) {
      throw new Error(
        `cross-built ${binary} for ${abi} missing at ${source} — follow the recipe in this script's header to produce it`,
      )
    }
    const header = readFileSync(source)
    const machine = header.readUInt16LE(18)
    if (machine !== target.machine)
      throw new Error(`${binary} e_machine 0x${machine.toString(16)} does not match ${abi}`)
    const stripped = path.join(cache, "out", target.out, `${binary}.stripped`)
    rmSync(stripped, { force: true })
    execFileSync(strip, ["--strip-all", source, "-o", stripped])
    const destination = path.join(jniLibs, abi)
    mkdirSync(destination, { recursive: true })
    copyFileSync(stripped, path.join(destination, DESTINATIONS[binary]))
    rmSync(stripped, { force: true })
    const size = (await Bun.file(path.join(destination, DESTINATIONS[binary]))).size
    console.log(`git ${abi}: ${binary} → ${DESTINATIONS[binary]} sha256 ${sha256(path.join(destination, DESTINATIONS[binary]))} (${size} bytes)`)
  }
}
console.log("git for android ready")
