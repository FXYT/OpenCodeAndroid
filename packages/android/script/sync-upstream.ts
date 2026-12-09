#!/usr/bin/env bun
/**
 * Syncs this Android port with the official OpenCode repository.
 *
 * The port keeps every Android-specific change as real commits on the local
 * branch, so syncing is a plain git merge against the official repo. Nothing
 * here rewrites, patches, or regenerates code: if the official repo moves,
 * the engine, the web UI, and the tools all move with it, and merge conflicts
 * land exactly where the port touches upstream code.
 *
 * Workflow:
 *
 *     cd upstream/packages/android
 *     bun run script/sync-upstream.ts              # fetch + merge + report
 *     bun run script/sync-upstream.ts --dry-run    # fetch + preview, no merge
 *
 * After a clean merge, rebuild and reinstall (documented in README.md):
 *
 *   from packages/cli:  OPENCODE_TARGET=android-x64   bun run script/build.ts --skip-install
 *                       OPENCODE_TARGET=android-arm64 bun run script/build.ts --skip-install
 *   from packages/android: bun run script/populate-jni-libs.ts (right after each build)
 *   from packages/android: gradle assembleDebug
 */
import { $ } from "bun"
import path from "node:path"

const androidRoot = path.resolve(import.meta.dirname, "..")
const repo = path.resolve(androidRoot, "../..")

const dryRun = process.argv.includes("--dry-run")
const officialBranch = process.argv.find((arg) => arg.startsWith("--branch="))?.slice("--branch=".length) ?? "dev"
const officialRemote = process.argv.find((arg) => arg.startsWith("--remote="))?.slice("--remote=".length) ?? "upstream"

// Every command is an exact, controlled literal (paths, branch names, git
// options) handed to Bun's shell as an argv array; nothing external is interpolated raw.
async function git(args: string[]) {
  return await $`git -C ${repo} ${args}`.quiet().nothrow()
}

const inside = await git(["rev-parse", "--is-inside-work-tree"])
if (inside.exitCode !== 0 || (await inside.stdout.toString().trim()) !== "true") {
  console.error(`not a git work tree: ${repo}`)
  process.exit(1)
}

// The official repository must exist as a named remote so the merge commits
// record where the update came from; add the documented name if absent.
const remotes = await git(["remote", "-v"])
const hasUpstreamRemote = remotes.stdout
  .toString()
  .split("\n")
  .some((line) => line.startsWith(`${officialRemote}\t`))
if (!hasUpstreamRemote) {
  console.log(`adding remote '${officialRemote}' -> https://github.com/sst/opencode.git`)
  // Adding the remote is metadata-only and read-only-safe, so a dry run can
  // still fetch and preview a real update.
  const added = await git(["remote", "add", officialRemote, "https://github.com/sst/opencode.git"])
  if (added.exitCode !== 0) {
    console.error((added.stderr.toString().trim() || added.stdout.toString().trim()) + "\n")
    process.exit(1)
  }
}

console.log(`fetching ${officialRemote}/${officialBranch} ...`)
const fetched = await git(["fetch", "--prune", officialRemote, officialBranch])
if (fetched.exitCode !== 0) {
  console.error(fetched.stderr.toString().trim())
  process.exit(1)
}

const branch = (await git(["rev-parse", "--abbrev-ref", "HEAD"])).stdout.toString().trim()
const local = (await git(["rev-parse", "HEAD"])).stdout.toString().trim()
const official = (await git(["rev-parse", `${officialRemote}/${officialBranch}`])).stdout.toString().trim()
console.log(`local    ${branch} @ ${local}`)
console.log(`official ${officialRemote}/${officialBranch} @ ${official}`)

const dirty = (await git(["status", "--porcelain"])).stdout.toString().trim()
if (dirty) {
  console.error("\nworking tree has uncommitted changes; commit or stash them first:")
  console.error(dirty)
  process.exit(1)
}

const behind = Number((await git(["rev-list", "--count", `HEAD..${officialRemote}/${officialBranch}`])).stdout.toString().trim() || 0)
if (behind === 0) {
  console.log("\nalready up to date with the official repository.")
  process.exit(0)
}
console.log(`\n${behind} official commit(s) behind.`)

// Skip the documentation site alone; code-relevant commits are what matter here.
const preview = await git([
  "log",
  "--oneline",
  "--max-count=24",
  `HEAD..${officialRemote}/${officialBranch}`,
  "--",
  ":!packages/web",
  ":!packages/docs",
])
console.log(preview.stdout.toString().trim())

const androidTouch = (await git(["diff", "--name-only", `HEAD...${officialRemote}/${officialBranch}`, "--", "packages/android"])).stdout
  .toString()
  .trim()
// Upstream never owns packages/android; entries here signal divergence the
// sync alone cannot resolve.
if (androidTouch) {
  console.log("\nnote: official commits also touch packages/android (the port's own tree):")
  console.log(androidTouch)
}

if (dryRun) {
  console.log("\ndry run only; no merge performed. run without --dry-run to sync.")
  process.exit(0)
}

console.log(`\nmerging ${officialRemote}/${officialBranch} ...`)
const merged = await git(["merge", "--no-edit", `${officialRemote}/${officialBranch}`])
if (merged.exitCode !== 0) {
  const conflicts = (await git(["diff", "--name-only", "--diff-filter=U"])).stdout.toString().trim()
  console.error("\nmerge conflicts; resolve them, then rebuild:")
  console.error(conflicts || merged.stderr.toString().trim())
  console.error("\nfinish with: git merge --continue   (or: git merge --abort to back out)")
  process.exit(1)
}
console.log("synced. next: engine rebuild (both ABIs) -> populate-jni-libs -> gradle assembleDebug -> install.")
