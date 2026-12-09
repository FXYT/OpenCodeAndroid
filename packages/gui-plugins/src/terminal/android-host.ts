type AndroidHost = {
  /** Matches Bridge.readClipboard in packages/android. */
  readClipboard?: () => string | null
  /** Matches Bridge.writeClipboard in packages/android. */
  writeClipboard?: (text: string) => boolean
}

/**
 * `window.OpenCodeAndroid`, the shell's JS bridge; absent outside the Android
 * shell, where every consumer falls back to the web behaviour.
 */
export const androidHost = (): AndroidHost | undefined => {
  if (typeof window === "undefined") return

  if (!("OpenCodeAndroid" in window)) return
  const bridge = window.OpenCodeAndroid

  if (bridge === null || bridge === undefined) return

  // SAFETY: `window.OpenCodeAndroid` is bound only by the Android shell via
  // WebView.addJavascriptInterface (Bridge.kt in packages/android), and
  // AndroidHost declares only optional members, so any value that is not the
  // bridge still fails every call site's feature detection instead of crashing.
  return bridge as AndroidHost
}
