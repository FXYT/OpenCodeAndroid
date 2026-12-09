import { For } from "solid-js"
import { Dialog, DialogBody, DialogHeader, DialogTitleGroup } from "@opencode/ui/dialog"
import { Icon } from "@opencode/ui/icon"
import { useLanguage } from "@/runtime/i18n/language"
import { usePlatform } from "@/runtime/platform/platform"
import { links } from "@/runtime/links"
import "./support-dialog.css"

export function DialogHelp() {
  const language = useLanguage()
  const platform = usePlatform()

  const options = () => [
    {
      href: links.discord,
      icon: "discord" as const,
      title: language.t("home.help.discord.title"),
      body: language.t("home.help.discord.body"),
    },
    {
      href: links.telegram,
      icon: "telegram" as const,
      title: language.t("home.help.telegram.title"),
      body: language.t("home.help.telegram.body"),
    },
  ]

  return (
    <Dialog size="normal">
      <DialogHeader>
        <DialogTitleGroup
          title={language.t("home.help.title")}
          description={language.t("home.help.description")}
        />
      </DialogHeader>
      <DialogBody>
        <div class="help-options">
          <For each={options()}>
            {(option) => (
              <button
                type="button"
                class="help-option"
                onClick={() => platform.openExternal(option.href)}
              >
                <span class="help-option-icon" aria-hidden="true">
                  <Icon name={option.icon} />
                </span>
                <span class="help-option-copy">
                  <span class="help-option-title">{option.title}</span>
                  <span class="help-option-body">{option.body}</span>
                </span>
                <span class="help-option-action">
                  {language.t("home.help.open")}
                  <Icon name="outline-arrow-up-right" size="small" />
                </span>
              </button>
            )}
          </For>
        </div>
      </DialogBody>
    </Dialog>
  )
}
