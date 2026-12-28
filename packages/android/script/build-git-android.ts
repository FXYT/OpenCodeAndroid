#!/usr/bin/env bun
/**
 * Verifies and stages Git for Android into `app/src/main/jniLibs/`.
 *
 * Upstream Git publishes no official Android binaries, so the ELFs are
 * compiled from the pinned sources on a build host by
 * `script/build-companions-16k.sh` (Android NDK r27 bionic, API 26,
 * `-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384 -Wl,-z,relro
 * -Wl,-z,now`); this script then re-verifies every pin, checks the ELF and
 * stages the stripped binaries. Reproducibility lives in:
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
 * Build recipe: `script/build-companions-16k.sh` (Git 2.56.0, zlib 1.3.2,
 * mbedTLS 3.6.7, curl 8.23.0; NDK r27 clang, API 26; bionic-compat.h shim for
 * pthread_setcancelstate; CSPRNG_METHOD=/dev/urandom; PTHREAD_LIBS empty; CI
 * `.github/workflows/android-companions.yml`). It leaves `git` and
 * `git-remote-http` in `.cache/git-build/out/<arch>/` and `cacert.pem` in
 * `.cache/git-build/downloads/`, then invokes this script per ABI.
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
