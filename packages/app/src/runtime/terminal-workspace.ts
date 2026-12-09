export type TerminalWorkspaceInfo = {
  directory: string
  defaultDirectory: string
  custom: boolean
  accessible: boolean
  storageAccess: boolean
  cancelled?: boolean
  error?: "unsupported" | "inaccessible" | "permission"
}

type WorkspaceEvent = TerminalWorkspaceInfo

function parse(value: unknown): TerminalWorkspaceInfo | undefined {
  if (typeof value !== "string") return
  try {
    const info = JSON.parse(value)
    if (!info || typeof info !== "object") return
    if (typeof info.directory !== "string" || typeof info.defaultDirectory !== "string") return
    return info as TerminalWorkspaceInfo
  } catch {
    return
  }
}

/** Reads the shell's current folder state, or undefined outside the Android app. */
export function readTerminalWorkspace() {
  return parse(window.OpenCodeAndroid?.terminalWorkspace?.())
}

/**
 * Opens Android's folder picker and resolves with its result. A dismissed
 * picker resolves with `cancelled`; a shell that cannot open one resolves
 * undefined.
 */
export function chooseTerminalWorkspace() {
  return new Promise<TerminalWorkspaceInfo | undefined>((resolve) => {
    const finish = (value: TerminalWorkspaceInfo | undefined) => {
      window.removeEventListener("opencode-android-workspace", listener)
      resolve(value)
    }
    const listener = (event: Event) => {
      const detail = (event as CustomEvent<WorkspaceEvent>).detail
      if (!detail || typeof detail.directory !== "string") return
      finish(detail)
    }
    window.addEventListener("opencode-android-workspace", listener)
    const started = window.OpenCodeAndroid?.chooseTerminalWorkspace?.() ?? false
    if (!started) finish(undefined)
  })
}

/** Returns to the built-in workspace; undefined when the bridge is absent. */
export function resetTerminalWorkspace() {
  return parse(window.OpenCodeAndroid?.resetTerminalWorkspace?.())
}

/** Opens the Android grant shared folders need; false when the shell cannot. */
export function openTerminalWorkspaceSettings() {
  return window.OpenCodeAndroid?.openTerminalWorkspaceSettings?.() ?? false
}

const PRIMARY = "/storage/emulated/0/"

/** A path suitable for display: never the package-private storage prefix. */
export function workspaceLabel(info: TerminalWorkspaceInfo) {
  if (!info.custom) return "~/workspace"
  if (info.directory.startsWith(PRIMARY)) return `Internal storage/${info.directory.slice(PRIMARY.length)}`
  return info.directory.replace(/^\/data\/(?:user\/\d+|data)\/[^/]+\/files\//, "App storage/")
}
