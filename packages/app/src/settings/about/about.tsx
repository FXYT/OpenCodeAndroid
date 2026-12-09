import { createResource, For } from "solid-js"
import { Avatar } from "@opencode/ui/avatar"
import { Icon } from "@opencode/ui/icon"
import { useDialog } from "@opencode/ui/context/dialog"
import { useLanguage } from "@/runtime/i18n/language"
import { usePlatform } from "@/runtime/platform/platform"
import { ExternalLink } from "@/runtime/platform/external-link"
import { showToast } from "@/shell/notifications/toast"
import { cachedWebsite, fetchWebsite, links as destinations, websiteLabel } from "@/runtime/links"
import legal from "./legal.svg"
import anomalyBrush from "./anomaly-brush.svg"
import { AnimatedWordmark } from "./animated-wordmark"
import { FALLBACK_OTHER_CONTRIBUTORS, loadOtherContributorCount } from "./contributors"

const writers = [
  "thdxr",
  "adamdotdev",
  "rekram1-node",
  "kitlangton",
  "iamdavidhill",
  "jayair",
  "fwang",
  "brendonovich",
  "nexxeln",
  "hona",
  "kommander",
  "jlongster",
  "vimtor",
  "r44vcorp",
  "simonklee",
  "arvsrn",
] as const

const illustrators = ["usrnk1", "ludvigrask_", "arvsrn", "iamdavidhill"] as const

const developer = {
  avatar: "https://github.com/FXYT.png",
}

// The shell reports these facts through the same bridge the updater uses; the
// page feature-detects it so a plain web build still renders with the engine
// version alone.
type DeviceInfo = {
  appVersion?: string
  appVersionCode?: number
  model?: string
  manufacturer?: string
  androidRelease?: string
  sdkInt?: number
  abi?: string
  webView?: string
}

function readDeviceInfo(): DeviceInfo {
  try {
    const raw = window.OpenCodeAndroid?.deviceInfo?.()

    if (!raw) return {}
    const parsed = JSON.parse(raw)

    if (!parsed || typeof parsed !== "object") return {}
    return parsed as DeviceInfo
  } catch {
    return {}
  }
}

export function SettingsAbout(props: { active: boolean }) {
  const language = useLanguage()
  const platform = usePlatform()
  const dialog = useDialog()
  const device = readDeviceInfo()

  const [otherContributors] = createResource(
    () => props.active || undefined,
    () => loadOtherContributorCount(platform.fetch ?? fetch),
    { initialValue: FALLBACK_OTHER_CONTRIBUTORS },
  )

  // The compiled-in URL renders immediately; the GitHub config refreshes the
  // last-known destination in the background, so About never waits on network.
  const [website] = createResource(
    () => props.active || undefined,
    () => fetchWebsite(),
    { initialValue: cachedWebsite() },
  )

  const credit = (name: string) => (
    <bdi dir="ltr">
      <ExternalLink href={profile(name)}>{name}</ExternalLink>
    </bdi>
  )

  const writerCredits = () => [
    ...writers.map(credit),
    <ExternalLink href="https://github.com/anomalyco/opencode/graphs/contributors">
      {language.plural("settings.about.otherContributor", otherContributors.latest, {
        count: otherContributors.latest,
      })}
    </ExternalLink>,
  ]

  const appVersion = () => device.appVersion || platform.version
  const appVersionLabel = () => {
    const version = appVersion()

    if (!version) return language.t("settings.about.devVersion")
    if (!device.appVersionCode) return version
    return `${version} (${device.appVersionCode})`
  }

  const features = () => [
    {
      icon: "code-slash",
      title: language.t("settings.about.feature.engine.title"),
      body: language.t("settings.about.feature.engine.body"),
    },
    {
      icon: "terminal",
      title: language.t("settings.about.feature.terminal.title"),
      body: language.t("settings.about.feature.terminal.body"),
    },
    {
      icon: "branch",
      title: language.t("settings.about.feature.git.title"),
      body: language.t("settings.about.feature.git.body"),
    },
    {
      icon: "shield",
      title: language.t("settings.about.feature.local.title"),
      body: language.t("settings.about.feature.local.body"),
    },
  ]

  const links = () => [
    {
      href: destinations.repository,
      icon: "github",
      label: language.t("settings.about.links.github"),
      detail: "FXYT/OpenCodeAndroid",
    },
    {
      href: destinations.telegram,
      icon: "telegram",
      label: language.t("settings.about.links.telegram"),
      detail: "@OpenCodeAndroid",
    },
    {
      href: destinations.instagram,
      icon: "instagram",
      label: language.t("settings.about.links.instagram"),
      detail: "@_raushan_yt_",
    },
    {
      href: website.latest,
      icon: "globe",
      label: language.t("settings.about.links.website"),
      detail: websiteLabel(website.latest),
    },
  ]

  const facts = () => {
    const android = device.androidRelease
      ? `${device.androidRelease}${device.sdkInt ? ` · API ${device.sdkInt}` : ""}`
      : undefined
    const deviceName = [device.manufacturer, device.model].filter(Boolean).join(" ")

    return [
      { label: language.t("settings.about.detail.app"), value: appVersionLabel() },
      {
        label: language.t("settings.about.detail.engine"),
        value: platform.version ?? language.t("settings.about.detail.unavailable"),
      },
      { label: language.t("settings.about.detail.android"), value: android },
      { label: language.t("settings.about.detail.device"), value: deviceName || undefined },
      { label: language.t("settings.about.detail.abi"), value: device.abi },
      { label: language.t("settings.about.detail.webview"), value: device.webView },
    ].filter((fact): fact is { label: string; value: string } => !!fact.value)
  }

  const showNotices = async () => {
    // The license texts load only when someone reads them.
    const loaded = await import("./notices/dialog").catch(() => undefined)

    if (!loaded) {
      showToast({ variant: "error", title: language.t("settings.about.notices.loadFailed") })

      return
    }

    void dialog.show(() => <loaded.default />)
  }

  return (
    <div class="settings-about-content">
      <section class="settings-about-intro">
        <div class="settings-about-aura" aria-hidden="true" />
        <div class="settings-about-mark">
          <AnimatedWordmark active={props.active} />
          <span class="settings-about-platform">{language.t("settings.about.android")}</span>
        </div>
        <p class="settings-about-lede">{language.t("settings.about.hero.body")}</p>
        <div class="settings-about-chips">
          <span class="settings-about-chip" data-tone="strong">
            v{appVersion()}
          </span>
          <span class="settings-about-chip">{language.t("settings.about.officialEngine")}</span>
          <span class="settings-about-chip">{language.t("settings.about.licenseShort")}</span>
        </div>
      </section>

      <section class="settings-about-section">
        <h2 class="settings-about-heading">{language.t("settings.about.section.android")}</h2>
        <div class="settings-about-features">
          <For each={features()}>
            {(feature) => (
              <div class="settings-about-feature">
                <span class="settings-about-feature-icon" aria-hidden="true">
                  <Icon name={feature.icon} />
                </span>
                <div class="settings-about-feature-copy">
                  <span class="settings-about-feature-title">{feature.title}</span>
                  <span class="settings-about-feature-body">{feature.body}</span>
                </div>
              </div>
            )}
          </For>
        </div>
      </section>

      <section class="settings-about-section">
        <h2 class="settings-about-heading">{language.t("settings.about.developer")}</h2>
        <div class="settings-about-person">
          <Avatar src={developer.avatar} fallback="R" size="large" kind="user" />
          <div class="settings-about-person-copy">
            <p class="settings-about-person-name">{language.t("settings.about.developer.name")}</p>
            <p class="settings-about-person-role">{language.t("settings.about.developer.role")}</p>
            <p class="settings-about-person-bio">{language.t("settings.about.developer.bio")}</p>
          </div>
        </div>
        <div class="settings-about-links">
          <For each={links()}>
            {(link) => (
              <button
                type="button"
                class="settings-about-link-tile"
                onClick={() => platform.openExternal(link.href)}
              >
                <span class="settings-about-link-icon" aria-hidden="true">
                  <Icon name={link.icon} />
                </span>
                <span class="settings-about-link-copy">
                  <span class="settings-about-link-label">{link.label}</span>
                  <span class="settings-about-link-detail">{link.detail}</span>
                </span>
                <Icon class="settings-about-link-arrow" name="outline-arrow-up-right" size="small" />
              </button>
            )}
          </For>
        </div>
      </section>

      <section class="settings-about-section">
        <h2 class="settings-about-heading">{language.t("settings.about.section.project")}</h2>
        <div class="settings-about-project">
          <div class="settings-about-project-head">
            <span class="settings-about-project-mark" aria-hidden="true">
              <Icon name="opencode" />
            </span>
            <div class="settings-about-project-copy">
              <p class="settings-about-project-title">{language.t("settings.about.project.title")}</p>
              <p class="settings-about-project-body">{language.t("settings.about.project.body")}</p>
            </div>
            <span class="settings-about-chip">{language.t("settings.about.licenseShort")}</span>
          </div>
          <div class="settings-about-project-links">
            <button
              type="button"
              class="settings-about-text-link"
              onClick={() => platform.openExternal(destinations.repository)}
            >
              {language.t("settings.about.project.repository")}
              <Icon name="outline-arrow-up-right" size="small" />
            </button>
            <button
              type="button"
              class="settings-about-text-link"
              onClick={() => platform.openExternal(destinations.official)}
            >
              {language.t("settings.about.project.official")}
              <Icon name="outline-arrow-up-right" size="small" />
            </button>
            <button
              type="button"
              class="settings-about-text-link"
              onClick={() => platform.openExternal(destinations.upstream)}
            >
              {language.t("settings.about.project.upstream")}
              <Icon name="outline-arrow-up-right" size="small" />
            </button>
          </div>
        </div>
      </section>

      <section class="settings-about-section">
        <h2 class="settings-about-heading">{language.t("settings.about.section.details")}</h2>
        <dl class="settings-about-facts">
          <For each={facts()}>
            {(fact) => (
              <div class="settings-about-fact">
                <dt>{fact.label}</dt>
                <dd>{fact.value}</dd>
              </div>
            )}
          </For>
        </dl>
      </section>

      <details class="settings-about-disclosure">
        <summary>
          <span>{language.t("settings.about.credits.title")}</span>
          <Icon name="chevron-down" size="small" />
        </summary>
        <div class="settings-about-disclosure-body">
          <p>{language.rich("settings.about.writtenByNames", { names: language.list(writerCredits()) })}</p>
          <p>
            {language.rich("settings.about.illustratedByNames", {
              names: language.list(illustrators.map(credit)),
            })}
          </p>
          <p>{language.t("settings.about.firstPublished")}</p>
          <p>{language.t("settings.about.firstIllustrated")}</p>
          <p>{language.t("settings.about.typeset")}</p>
          <p>
            <button type="button" class="settings-about-link" onClick={() => void showNotices()}>
              {language.t("settings.about.notices.title")}
            </button>
          </p>
        </div>
      </details>

      <footer class="settings-about-footer">
        <p class="settings-about-tagline">{language.t("settings.about.tagline")}</p>
        <div class="settings-about-footer-links">
          <ExternalLink href={website.latest}>{language.t("settings.about.links.website")}</ExternalLink>
          <ExternalLink href={destinations.official}>{language.t("settings.about.project.official")}</ExternalLink>
        </div>
        <p>{language.t("settings.about.trademark")}</p>
        <p>{language.t("settings.about.independent")}</p>
        <div class="settings-about-copyright">
          <p>{language.t("settings.about.copyright")}</p>
          <img class="settings-about-legal" src={legal} alt="" />
          <img class="settings-about-anomaly-brush" src={anomalyBrush} alt="" />
        </div>
      </footer>
    </div>
  )
}

function profile(name: string) {
  if (name === "r44vcorp") return "https://github.com/R44VC0RP"

  if (name === "ludvigrask_") return "https://x.com/ludvigrask_"

  return `https://github.com/${name}`
}
