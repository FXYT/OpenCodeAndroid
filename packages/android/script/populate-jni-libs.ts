#!/usr/bin/env bun
/**
 * Populates `app/src/main/jniLibs/` with the engine executable.
 *
 * Android executes native code only from the app's `nativeLibraryDir`, so the
 * port ships the OpenCode engine under a JNI library name:
 *
 *     packages/cli/dist/<target>/bin/opencode  →  jniLibs/<abi>/libopencode.so
 *
 * (`useLegacyPackaging` in app/build.gradle.kts keeps it a real file on disk.)
 *
 * The engine's ripgrep companion (jniLibs/<abi>/librg.so, where
 * core/src/ripgrep/binary.ts looks) ships from the official ripgrep release
 * binaries — placed independently by `bun run script/build-rg-android.ts`.
 * The Git core binary and its URL remote helper (jniLibs/<abi>/libgit.so and
 * libgitremote.so, where core/src/util/git-executable.ts looks) are
 * cross-compiled from pinned sources — staged by `bun run
 * script/build-git-android.ts`.
 *
 * Run the whole engine build (both ABIs, with the release version
 * provisioning) via `bun run script/build-engine.ts`, or copy already-built
 * engines with this script alone afterwards.
 */
import { copyFileSync, existsSync, mkdirSync } from "node:fs"
import path from "node:path"

const androidPackage = path.resolve(import.meta.dirname, "..")
const cli = path.resolve(androidPackage, "../cli")

const copyTargets: Array<[string, string]> = [
  ["arm64-v8a", path.join(cli, "dist", "cli-android-arm64", "bin", "opencode")],
  ["x86_64", path.join(cli, "dist", "cli-android-x64", "bin", "opencode")],
]
const only = process.argv.find((arg) => arg.startsWith("--abi="))?.slice("--abi=".length)
const requested = only ? copyTargets.filter(([abi]) => abi === only) : copyTargets
if (only && requested.length === 0) throw new Error(`unknown abi: ${only}`)

for (const [abi, engine] of requested) {
  const destination = path.join(androidPackage, "app", "src", "main", "jniLibs", abi)
  mkdirSync(destination, { recursive: true })
  if (existsSync(engine)) {
    copyFileSync(engine, path.join(destination, "libopencode.so"))
    console.log(`engine ${abi}: ${engine} -> jniLibs/${abi}/libopencode.so`)
  } else {
    console.log(`engine ${abi}: not built yet (${engine}); skipping`)
  }
}
console.log("jniLibs ready")
