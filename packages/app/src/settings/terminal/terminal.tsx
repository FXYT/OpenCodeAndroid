import { createStore } from "solid-js/store"
import { onMount, Show } from "solid-js"
import { Button } from "@opencode/ui/button"
import { Icon } from "@opencode/ui/icon"
import { useLanguage } from "@/runtime/i18n/language"
import {
  chooseTerminalWorkspace,
  openTerminalWorkspaceSettings,
  readTerminalWorkspace,
  resetTerminalWorkspace,
  workspaceLabel,
  type TerminalWorkspaceInfo,
} from "@/runtime/terminal-workspace"
import "@/settings/settings.css"
import "./terminal.css"

export function SettingsTerminal() {
  const language = useLanguage()
  const [state, setState] = createStore<{
    info: TerminalWorkspaceInfo | undefined
    busy: boolean
    error: "unsupported" | "inaccessible" | "unavailable" | "permission" | undefined
  }>({ info: readTerminalWorkspace(), busy: false, error: undefined })

  const refresh = () => setState("info", readTerminalWorkspace())

  onMount(() => {
    refresh()
    const listener = (event: Event) => {
      const detail = (event as CustomEvent<TerminalWorkspaceInfo>).detail
      if (!detail || typeof detail.directory !== "string") return
      setState("info", detail)
      setState("error", detail.error)
      setState("busy", false)
    }
    // Returning from the system grant or the folder picker leaves the page
    // mounted; refresh from the shell so a revoked or granted folder is
    // reflected without reopening Settings.
    const refreshOnReturn = () => refresh()
    window.addEventListener("opencode-android-workspace", listener)
    window.addEventListener("focus", refreshOnReturn)
    document.addEventListener("visibilitychange", refreshOnReturn)
    return () => {
      window.removeEventListener("opencode-android-workspace", listener)
      window.removeEventListener("focus", refreshOnReturn)
      document.removeEventListener("visibilitychange", refreshOnReturn)
    }
  })

  const choose = async () => {
    setState({ busy: true, error: undefined })
    const result = await chooseTerminalWorkspace()
    if (!result) {
      setState({ busy: false, error: "unavailable" })
      return
    }
    setState({ info: result, busy: false, error: result.error })
  }

  const reset = () => {
    const result = resetTerminalWorkspace()
    if (!result) {
      setState("error", "unavailable")
      return
    }
    setState({ info: result, error: undefined })
  }

  const grant = () => {
    if (!openTerminalWorkspaceSettings()) {
      setState("error", "unavailable")
      return
    }
    setState("busy", true)
  }

  const label = () => {
    const info = state.info
    return info ? workspaceLabel(info) : "~/workspace"
  }

  const error = () => {
    if (state.error === "permission") return
    if (state.error === "inaccessible") return language.t("settings.terminal.error.inaccessible")
    if (state.error === "unsupported") return language.t("settings.terminal.error.unsupported")
    if (state.error === "unavailable") return language.t("settings.terminal.error.unavailable")
    if (state.info && !state.info.accessible) return language.t("settings.terminal.error.inaccessible")
    return
  }

  return (
    <>
      <div class="settings-tab-header">
        <div class="settings-tab-header-row">
          <div class="flex flex-col gap-1">
            <h2 class="settings-tab-title">{language.t("settings.tab.terminal")}</h2>
            <span class="text-11-regular text-v2-text-text-muted">
              {language.t("settings.terminal.description")}
            </span>
          </div>
        </div>
      </div>

      <div class="settings-tab-body">
        <div class="settings-section">
          <div class="settings-section-title">{language.t("settings.terminal.workspace.title")}</div>
          <div class="terminal-workspace-card">
            <div class="terminal-workspace-copy">
              <span class="terminal-workspace-label">{language.t("settings.terminal.workspace.active")}</span>
              <code class="terminal-workspace-path">{label()}</code>
              <span class="terminal-workspace-meta">
                {state.info?.custom
                  ? language.t("settings.terminal.workspace.custom")
                  : language.t("settings.terminal.workspace.default")}
              </span>
            </div>
            <div class="terminal-workspace-actions">
              <Button variant="outline" size="normal" disabled={state.busy} onClick={() => void choose()}>
                <Icon name="folder" size="small" />
                {language.t("settings.terminal.workspace.choose")}
              </Button>
              <Show when={state.info?.custom}>
                <Button variant="ghost" size="normal" disabled={state.busy} onClick={reset}>
                  {language.t("settings.terminal.workspace.reset")}
                </Button>
              </Show>
            </div>
            <p class="terminal-workspace-note">{language.t("settings.terminal.workspace.description")}</p>
            <Show when={state.info && (!state.info.storageAccess || state.error === "permission")}>
              <div class="terminal-workspace-alert terminal-workspace-permission" role="alert">
                <Icon name="info" size="small" />
                <div class="terminal-workspace-alert-body">
                  <span>{language.t("settings.terminal.permission.body")}</span>
                  <Button variant="outline" size="small" disabled={state.busy} onClick={grant}>
                    {language.t("settings.terminal.permission.action")}
                  </Button>
                </div>
              </div>
            </Show>
            <Show when={error()}>
              {(message) => (
                <div class="terminal-workspace-alert" role="alert">
                  <Icon name="info" size="small" />
                  <span>{message()}</span>
                </div>
              )}
            </Show>
          </div>
        </div>

        <div class="settings-section">
          <div class="settings-section-title">{language.t("settings.terminal.prompt.title")}</div>
          <p class="terminal-section-copy">{language.t("settings.terminal.prompt.body")}</p>
        </div>

        <div class="settings-section">
          <div class="settings-section-title">{language.t("settings.terminal.restrictions.title")}</div>
          <p class="terminal-section-copy">{language.t("settings.terminal.restrictions.body")}</p>
        </div>
      </div>
    </>
  )
}
