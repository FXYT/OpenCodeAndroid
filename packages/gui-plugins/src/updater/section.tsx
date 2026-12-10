import { createMemo, createSignal, Show, type JSX } from "solid-js"
import { Button } from "@opencode/ui/button"
import { Switch } from "@opencode/ui/switch"
import { usePlugin } from "@opencode/plugin/gui"
import { androidHost } from "./android-host"
import { updaterAction } from "./action"
import type { UpdaterState } from "@opencode/plugin/gui/updater"
import type definition from "./index"

export default function UpdatesSection(props: { state: () => UpdaterState | undefined; run: () => void }) {
  const ctx = usePlugin<typeof definition>()
  const releaseNotes = ctx.stores.releaseNotes
  const action = createMemo(() => updaterAction(props.state()))
  // Android-only: the shell owns background update notifications, so the
  // preference lives there; absent on desktop/web, where the row never shows.
  const host = androidHost()
  const android = !!host?.updateNotificationsEnabled && !!host.setUpdateNotificationsEnabled
  const [notifyEnabled, setNotifyEnabled] = createSignal(host?.updateNotificationsEnabled?.() ?? true)

  return (
    <div class="settings-section">
      <h3 class="settings-section-title">{ctx.t("section.title")}</h3>

      <div data-component="settings-list">
        <Row title={ctx.t("releaseNotes.title")} description={ctx.t("releaseNotes.description")}>
          <div data-action="settings-release-notes">
            <Switch
              checked={releaseNotes.value.enabled}
              onChange={(checked) =>
                releaseNotes.update((draft) => {
                  draft.enabled = checked
                })
              }
            />
          </div>
        </Row>

        <Show when={android}>
          <Row title={ctx.t("notifications.title")} description={ctx.t("notifications.description")}>
            <div data-action="settings-update-notifications">
              <Switch
                checked={notifyEnabled()}
                onChange={(checked) => {
                  host?.setUpdateNotificationsEnabled?.(checked)
                  setNotifyEnabled(checked)
                }}
              />
            </div>
          </Row>
        </Show>

        <Row title={ctx.t("check.title")} description={ctx.t("check.description")}>
          <Button
            data-action="settings-check-updates"
            size="normal"
            variant="neutral"
            disabled={!action().run}
            onClick={() => props.run()}
          >
            {ctx.t(action().label)}
          </Button>
        </Row>
      </div>
    </div>
  )
}

// The host's settings row markup; its stylesheet is loaded with the settings screen.
function Row(props: { title: string; description: string; children: JSX.Element }) {
  return (
    <div data-component="settings-row">
      <div data-slot="settings-row-copy">
        <div data-slot="settings-row-title">{props.title}</div>
        <div data-slot="settings-row-description">{props.description}</div>
      </div>
      <div data-slot="settings-row-control">{props.children}</div>
    </div>
  )
}
