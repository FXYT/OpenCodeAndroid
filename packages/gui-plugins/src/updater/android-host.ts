type AndroidHost = {
  /** Matches Bridge.updateNotificationsEnabled in packages/android. */
  updateNotificationsEnabled?: () => boolean
  /** Matches Bridge.setUpdateNotificationsEnabled in packages/android. */
  setUpdateNotificationsEnabled?: (enabled: boolean) => boolean
}

/**
 * `window.OpenCodeAndroid`, the shell's JS bridge; absent outside the Android
 * shell, where the update-notification row is simply not shown.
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
