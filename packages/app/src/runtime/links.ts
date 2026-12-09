// Canonical destinations for the Android build. The website is resolved through
// a small remote config so a domain change does not require a new APK: the
// config lives on GitHub, not on the domain it points at.
export const links = {
  repository: "https://github.com/FXYT/OpenCodeAndroid",
  upstream: "https://github.com/sst/opencode",
  official: "https://opencode.ai",
  discord: "https://opencode.ai/discord",
  telegram: "https://t.me/OpenCodeAndroid",
  instagram: "https://www.instagram.com/_raushan_yt_/",
  website: "https://opencodeandroid.space-z.ai/",
} as const

const CACHE_KEY = "opencode.android.website.v1"
const CONFIG_URL = "https://raw.githubusercontent.com/FXYT/OpenCodeAndroid/main/website.json"
const MAX_LENGTH = 300

type CacheEntry = {
  url: string
  saved: number
}

/**
 * Accepts only ordinary HTTPS destinations. The remote config is trusted to
 * choose the site (it lives in the project's own repository), but a malformed
 * or hostile value cannot redirect the app to credentials, a non-default port,
 * a raw IP address or a local host.
 */
export function validateWebsite(value: unknown) {
  if (typeof value !== "string" || value.length === 0 || value.length > MAX_LENGTH) return
  try {
    const url = new URL(value)
    if (url.protocol !== "https:") return
    if (url.username || url.password) return
    if (url.port && url.port !== "443") return
    if (url.hostname === "localhost" || url.hostname.endsWith(".localhost")) return
    if (!url.hostname.includes(".") || url.hostname.includes(":") || /^[\d.]+$/.test(url.hostname)) return
    return url.href
  } catch {
    return
  }
}

/** The last validated destination this device saw, or the compiled-in default. */
export function cachedWebsite() {
  try {
    const raw = localStorage.getItem(CACHE_KEY)
    if (!raw) return links.website
    const entry = JSON.parse(raw) as Partial<CacheEntry>
    return validateWebsite(entry.url) ?? links.website
  } catch {
    return links.website
  }
}

/** Fetches the current destination, caching it; failures keep the cached value. */
export async function fetchWebsite() {
  const controller = new AbortController()
  const timer = setTimeout(() => controller.abort(), 4000)
  try {
    const response = await fetch(CONFIG_URL, {
      cache: "no-store",
      signal: controller.signal,
      headers: { accept: "application/json" },
    })
    if (!response.ok) return cachedWebsite()
    const body = (await response.json()) as { url?: unknown }
    const url = validateWebsite(body.url)
    if (!url) return cachedWebsite()
    try {
      localStorage.setItem(CACHE_KEY, JSON.stringify({ url, saved: Date.now() } satisfies CacheEntry))
    } catch {
      // Storage can be unavailable; the fetched value still applies this run.
    }
    return url
  } catch {
    return cachedWebsite()
  } finally {
    clearTimeout(timer)
  }
}

/** The host shown under a link label, without the scheme or a trailing slash. */
export function websiteLabel(value: string) {
  try {
    const url = new URL(value)
    return url.host + (url.pathname === "/" ? "" : url.pathname.replace(/\/$/, ""))
  } catch {
    return value
  }
}
