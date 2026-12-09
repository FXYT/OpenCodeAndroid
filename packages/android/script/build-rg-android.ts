#!/usr/bin/env bun
/**
 * Ships ripgrep for Android from the official release binaries.
 *
 * ripgrep 15.2.0 adds static `*-unknown-linux-musl` assets for arm64 and
 * x86_64. These musl executables are self-contained ELF binaries; Android's
 * bionic loader runs them natively, so no host toolchain and no cargo
 * environment is involved. Placing them as `jniLibs/<abi>/librg.so` puts each
 * one inside the APK's `nativeLibraryDir`, exactly where the engine's resolver
 * looks for it (core/src/ripgrep/binary.ts searches process.execPath's
 * directory).
 *
 * Run: bun run script/build-rg-android.ts [--abi=arm64-v8a|x86_64]
 * Output: app/src/main/jniLibs/<abi>/librg.so
 */
import { createHash } from "node:crypto"
import { execFileSync } from "node:child_process"
import { copyFileSync, existsSync, mkdirSync, readdirSync, rmSync } from "node:fs"
import path from "node:path"

const VERSION = "15.2.0"
const androidPackage = path.resolve(import.meta.dirname, "..")
const cache = path.join(androidPackage, ".cache")
const jniLibs = path.join(androidPackage, "app", "src", "main", "jniLibs")

// Pinned official release assets: the hash is from each asset's own .sha256
// sidecar. Every run verifies the archive on disk against the pin, and a fresh
// download additionally cross-checks the published sidecar against the pin, so
// replaced release assets cannot slip through.
const ASSETS = {
  "arm64-v8a": {
    triple: "aarch64-unknown-linux-musl",
    sha256: "800b1e7206afe799dfb5a6901f23147cfaabe0e52210538100f61e86e1740915",
  },
  "x86_64": {
    triple: "x86_64-unknown-linux-musl",
    sha256: "33e15bcf1624b25cdd2a55813a47a2f95dbe126268203e76aa6a585d1e7b149c",
  },
} as const

// The hash-pinned musl binaries execute on bionic; nothing builds here, and
// promoteAndroid pairs never need the NDK cargo path that 15.1.0 forced.
const only = process.argv.find((arg) => arg.startsWith("--abi="))?.slice("--abi=".length)
const hostTar = process.platform === "win32"
  ? path.join(process.env.SystemRoot ?? "C:\\Windows", "System32", "tar.exe")
  : "tar"

for (const key of Object.keys(ASSETS)) {
  if (only && key !== only) continue
  const asset = ASSETS[key as keyof typeof ASSETS]
  const name = `ripgrep-${VERSION}-${asset.triple}.tar.gz`
  const archive = path.join(cache, `rg-${key}.tar.gz`)
  mkdirSync(cache, { recursive: true })
  if (!existsSync(archive)) {
    const base = `https://github.com/BurntSushi/ripgrep/releases/download/${VERSION}`
    const [tarball, sidecar] = await Promise.all([
      fetch(`${base}/${name}`),
      fetch(`${base}/${name}.sha256`),
    ])
    if (!tarball.ok) throw new Error(`${name} download failed: ${tarball.status}`)
    if (!sidecar.ok) throw new Error(`${name}.sha256 download failed: ${sidecar.status}`)
    // Sidecar lines are "<hash>  <filename>"; the hash is the first token.
    const published = (await sidecar.text()).trim().split(/\s+/)[0]
    if (published !== asset.sha256)
      throw new Error(`published ${name} hash ${published} does not match the pinned ${asset.sha256}`)
    const bytes = new Uint8Array(await tarball.arrayBuffer())
    const computed = createHash("sha256").update(bytes).digest("hex")
    if (computed !== asset.sha256)
      throw new Error(`${name} bytes hash ${computed} does not match ${asset.sha256}`)
    await Bun.write(archive, bytes)
  }

  const hash = createHash("sha256")
    .update(new Uint8Array(await Bun.file(archive).arrayBuffer()))
    .digest("hex")
  if (hash !== asset.sha256)
    throw new Error(`cached ${path.basename(archive)} hash ${hash} does not match ${asset.sha256}`)

  const extract = path.join(cache, `rg-${key}-extract`)
  rmSync(extract, { recursive: true, force: true })
  mkdirSync(extract, { recursive: true })
  execFileSync(hostTar, ["-xzf", archive, "-C", extract])

  // The archive unpacks to ripgrep-<version>-<triple>/rg plus docs. Find the
  // directory that contains the binary rather than hardcoding the layout.
  const tops = readdirSync(extract).filter((entry) => existsSync(path.join(extract, entry, "rg")))
  if (tops.length !== 1) throw new Error(`rg missing after extracting ${name}`)
  const binary = path.join(extract, tops[0], "rg")

  const destination = path.join(jniLibs, key)
  mkdirSync(destination, { recursive: true })
  copyFileSync(binary, path.join(destination, "librg.so"))
  console.log(`ripgrep ${key}: ${VERSION} ${asset.triple} (sha256 ${hash}) -> jniLibs/${key}/librg.so`)
}
console.log("ripgrep for android ready")
