import { createBrowserDraftStore } from "@/runtime/persistence/drafts"
import type { Platform } from "./platform"
import type { Bridge, BridgeMessage, BridgePluginGuis, Installed } from "@opencode/plugin/gui/host"
import type { UpdaterState } from "@opencode/plugin/gui/updater"

// The Android shell exposes a narrow bridge the same way the desktop preload
// exposes `window.electron`: the page runs on the engine's own origin inside
// the app's Chromium view, so everything stays browser-standard and whatever
// the shell does not implement falls back to the web behaviour.
type AndroidBridge = {
  openExternal(url: string): void
  openBrowser(url: string): void
  notify(title: string, description?: string): void
  // Optional members: the page feature-detects them, so a UI bundle built
  // after its shell (in-app updates) keeps the plain web fallback.
  readClipboard?(): string | null
  writeClipboard?(text: string): boolean
  saveDownload?(name: string, mime: string, base64: string): void
  // JSON facts for the About panel; absent on shells that predate it.
  deviceInfo?(): string
  // Terminal & Workspace settings; the picker result arrives as a window event.
  terminalWorkspace?(): string
  chooseTerminalWorkspace?(): boolean
  chooseProjectDirectory?(): boolean
  resetTerminalWorkspace?(): string
  openTerminalWorkspaceSettings?(): boolean
  startUpdateCheck(): boolean
  cancelUpdateCheck(): boolean
  installUpdate(): boolean
  updateNotificationsEnabled?: () => boolean
  setUpdateNotificationsEnabled?: (enabled: boolean) => boolean
}

declare global {
  interface Window {
    OpenCodeAndroid?: AndroidBridge
  }
}

// The shell's update backend does the GitHub check, the APK download, the
// digest verification and the PackageInstaller commit itself, and pushes every
// updater state change back here as a `opencode-android-update` event. The page
// sees the official updater contract and statuses (packages/plugin/src/gui/updater.ts).
export function createAndroidPlatform(version: string) {
  const listeners = new Set<(state: UpdaterState) => void>()
  let currentState: UpdaterState | undefined
  let checkPromise: Promise<UpdaterState> | undefined
  let installPromise: Promise<void> | undefined

  const dispatchState = (state: UpdaterState) => {
    currentState = state
    listeners.forEach((listener) => listener(state))
  }

  const waitFor = (accept: (state: UpdaterState) => boolean) =>
    new Promise<UpdaterState>((resolve) => {
      const listener = (state: UpdaterState) => {
        if (!accept(state)) return
        listeners.delete(listener)
        resolve(state)
      }

      // A state that arrived before this registration counts; the shell never
      // dispatches the same state twice, so replaying the latest is the whole history.
      if (currentState && accept(currentState)) listener(currentState)
      listeners.add(listener)
    })

  const check = (): Promise<UpdaterState> => {
    checkPromise ??= (() => {
      const started = window.OpenCodeAndroid?.startUpdateCheck() ?? false

      // SAFETY: both branches must produce the updater contract's terminal
      // states; `waitFor` returns one, and a shell without a check in flight
      // synthesizes the declared error state instead of hanging forever.
      const terminal = started
        ? waitFor((state) =>
            state.status === "up-to-date" ||
            state.status === "download-required" ||
            state.status === "error",
          )
        : Promise.resolve({ status: "error", message: "The app update entry did not answer." } as UpdaterState)

      return terminal.finally(() => {
        checkPromise = undefined
      })
    })()

    return checkPromise
  }

  const install = (): Promise<void> => {
    installPromise ??= (() => {
      const started = window.OpenCodeAndroid?.installUpdate() ?? false

      // SAFETY: same contract as check above; an install that never started
      // synthesizes the declared error state the page already handles.
      const done = started
        ? waitFor((state) => state.status === "installing" || state.status === "error")
        : Promise.resolve({ status: "error", message: "No update is ready to install." } as UpdaterState)

      return done.then((state) => {
        if (state.status === "error") throw new Error(state.message)
      }).finally(() => {
        installPromise = undefined
      })
    })()

    return installPromise
  }

  // The shell pushes `JSON.parse(payload)` of each official updater status here.
  window.addEventListener("opencode-android-update", (event) => {
    // SAFETY: the shell dispatches only `CustomEvent<UpdaterState>` on this event name
    // (MainActivity.evaluateJavascript); the listener's typed parameter would also
    // need a cast either way.
    const detail = (event as CustomEvent<UpdaterState>).detail

    if (detail?.status) dispatchState(detail)
  })

  const bridge: Bridge = {
    packaged: true,
    call: async (input, signal) => {
      if (signal?.aborted) throw new Error("Aborted")

      if (input.ipc !== "updater") throw new Error(`Unsupported Ipc: ${input.ipc}`)

      if (input.method === "check") return check()

      if (input.method === "install") return install()
      throw new Error(`Unsupported updater method: ${input.method}`)
    },
    subscribe: async (ipc) => {
      if (ipc !== "updater") throw new Error(`Unsupported Ipc: ${ipc}`)

      return { available: true, state: currentState }
    },
    on: (listener) => {
      // The host's own store listens here; every shell status change is a message.

      // SAFETY: this bridge subscribes across the updater Ipcs the host knows; a
      // message on a Ipc-less channel still carries `type`/`ipc`, which is all
      // BridgeMessage requires.
      const forward = (state: UpdaterState) => listener({ type: "state", ipc: "updater", state } as BridgeMessage)

      if (currentState) forward(currentState)
      listeners.add(forward)

      return () => {
        listeners.delete(forward)
      }
    },
    embed: () => {},
    capture: async () => undefined,
    runMenubarItem: () => {},
    configure: () => {},
    pluginGuis: async (): Promise<BridgePluginGuis> => ({ plugins: [], reserved: [] }),
    manager: {
      initial: Promise.resolve(undefined),
      list: async (): Promise<readonly Installed[]> => [],
      enable: async () => {},
      disable: async () => {},
      reload: async () => {},
    },
  }

  const platform: Platform = {
    platform: "web",
    draftStore: createBrowserDraftStore(),
    version,
    openExternal(value) {
      if (!URL.canParse(value)) return
      const url = new URL(value)

      if (url.protocol !== "http:" && url.protocol !== "https:" && url.protocol !== "mailto:") return
      window.OpenCodeAndroid?.openExternal(url.href)
    },
    restart: async () => window.location.reload(),
    async notify(title, description, onClick) {
      // Notifications render through the app's channels, not the unavailable
      // web Notification API. Click callbacks arrive as a synthetic window
      // event the shell fires when the user taps the notification.
      if (onClick) {
        const handler = (event: Event) => {
          if (!(event instanceof CustomEvent)) return

          if (event.detail !== title) return
          window.removeEventListener("opencode-android-notification-click", handler)
          onClick()
        }

        window.addEventListener("opencode-android-notification-click", handler)
      }

      window.OpenCodeAndroid?.notify(title, description)
    },
    openBrowser: async (url) => {
      if (!window.OpenCodeAndroid) return false
      window.OpenCodeAndroid.openBrowser(url)

      return true
    },
    // Android's Storage Access Framework picker: the in-app server dialog can
    // only browse under the engine's private HOME, so Open Project uses the
    // native picker (which sees shared storage) and the shell maps the tree
    // URI back to a real POSIX path the engine can open.
    openDirectoryPickerDialog: () =>
      new Promise<string | string[] | null>((resolve) => {
        if (!window.OpenCodeAndroid?.chooseProjectDirectory) {
          resolve(null)
          return
        }
        const finish = (value: string | null) => {
          window.removeEventListener("opencode-android-project", listener)
          resolve(value)
        }
        const listener = (event: Event) => {
          const detail = (event as CustomEvent<{ directory?: unknown; cancelled?: unknown }>).detail
          if (!detail || typeof detail !== "object") return
          finish(typeof detail.directory === "string" && detail.directory ? detail.directory : null)
        }
        window.addEventListener("opencode-android-project", listener)
        if (!window.OpenCodeAndroid.chooseProjectDirectory()) finish(null)
      }),
    plugins: bridge,
  }

  return {
    platform,
    currentServerUrl: location.origin,
  }
}
