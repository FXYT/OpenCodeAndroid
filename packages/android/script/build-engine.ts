#!/usr/bin/env bun
/**
 * Builds the official CLI engine for the Android targets and populates jniLibs.
 *
 * This wraps `packages/cli/script/build.ts` (the official release build) with
 * the same version provisioning the release pipeline supplies: every official
 * engine build runs with OPENCODE_VERSION and OPENCODE_CHANNEL set
 * (.github/workflows/release.yml env, planned by plan-release.sh). Without
 * them the build script stamps a prerelease version (`0.0.0-<branch>-<run>`
 * from packages/script/src/index.ts) into the compiled defines
 * (OPENCODE_VERSION/OPENCODE_CHANNEL via packages/cli/src/version.ts), and the
 * engine then labels its free-tier requests with that prerelease - which
 * opencode.ai rejects with "OpenCode 1.18.0 or newer is required to use the
 * free tier".
 *
 * The version comes from the repository root package.json (the same value the
 * shell reports as versionName); the channel is `latest`, matching a stable
 * release. Run:
 *
 *   bun run script/build-engine.ts            # both ABIs (arm64-v8a, x86_64)
 *   bun run script/build-engine.ts --abi=arm64-v8a
 *
 * Gradle repackaging happens separately (README build section). The engine
 * output consumed afterwards is where the official build left it:
 *   packages/cli/dist/cli-android-arm64/bin/opencode
 *   packages/cli/dist/cli-android-x64/bin/opencode
 */
import { $ } from "bun"
import path from "node:path"

const androidPackage = path.resolve(import.meta.dirname, "..")
const cli = path.resolve(androidPackage, "../cli")
const root = path.resolve(androidPackage, "../..")

// A stable x.y.z version keeps the engine's User-Agent past the opencode.ai
// free-tier gate (it requires 1.18.0 or newer). The prerelease fallback of an
// unprovisioned build is exactly what the gate rejects.
const version = (await Bun.file(path.join(root, "package.json")).json()).version as string
if (!/^\d+\.\d+\.\d+$/.test(version))
  throw new Error(`root package.json version is '${version}'; a stable x.y.z version is required`)

// jniLibs ABI naming (populate-jni-libs.ts) with build-target spellings allowed.
const normalize = new Map([
  ["arm64", "arm64-v8a"],
  ["arm64-v8a", "arm64-v8a"],
  ["x64", "x86_64"],
  ["x86_64", "x86_64"],
])
const requested = process.argv.find((arg) => arg.startsWith("--abi="))?.slice("--abi=".length)
if (requested && !normalize.has(requested)) throw new Error(`unknown abi: ${requested}`)
const abiName = requested ? normalize.get(requested) : undefined
const pairs: Array<[string, string]> = abiName
  ? [[abiName, abiName === "arm64-v8a" ? "android-arm64" : "android-x64"]]
  : [
      ["arm64-v8a", "android-arm64"],
      ["x86_64", "android-x64"],
    ]

for (const [abi, target] of pairs) {
  console.log(`engine build: ${target} version=${version} channel=latest`)
  process.env.OPENCODE_VERSION = version
  process.env.OPENCODE_CHANNEL = "latest"
  process.env.OPENCODE_TARGET = target
  // --skip-install: Windows Smart App Control hosts cannot run the unsigned
  // node_modules shims behind the optional native-package install (README,
  // "Building the engine"); the full dependency set is installed beforehand.
  // Never --skip-web-ui: the ELF embeds the compiled UI archive.
  const build = await $`bun run script/build.ts --skip-install`.cwd(cli).nothrow()
  if (build.exitCode !== 0) throw new Error(`engine build failed for ${target}`)
  // Each build run wipes packages/cli/dist, so the finished ELF must be
  // copied into jniLibs before the next build erases it.
  const populate = await $`bun run script/populate-jni-libs.ts --abi=${abi}`
    .cwd(androidPackage)
    .nothrow()
  if (populate.exitCode !== 0) throw new Error("populating jniLibs failed")
}
console.log("BUILD-ENGINE-DONE")
