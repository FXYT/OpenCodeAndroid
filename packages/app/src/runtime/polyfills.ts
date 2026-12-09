// Safari before 17.4 lacks Map.groupBy and Promise.withResolvers, and Promise.try arrived in Safari 18.2. Electron's
// Chromium has all three, so these only matter for the web app.
//
// Android's system WebView lags Chrome the same way: stock API-33 images ship Chromium 109, which predates the ES2023
// Array methods (Chrome 110). Without them the bundled UI throws during render and boots to a blank page, so the port
// carries them here with the same never-overwrite guard.
if (!Map.groupBy) {
  Map.groupBy = function groupBy<K, T>(items: Iterable<T>, callback: (item: T, index: number) => K) {
    const groups = new Map<K, T[]>()
    let index = 0

    for (const item of items) {
      const key = callback(item, index++)
      const group = groups.get(key)

      if (group) group.push(item)
      else groups.set(key, [item])
    }

    return groups
  }
}

if (!Promise.withResolvers) {
  Promise.withResolvers = function withResolvers<T>() {
    let resolve!: (value: T | PromiseLike<T>) => void
    let reject!: (reason?: Error) => void

    const promise = new Promise<T>((res, rej) => {
      resolve = res
      reject = rej
    })

    return { promise, resolve, reject }
  }
}

if (!Promise.try) {
  // SAFETY: the callback's return type is carried through unchanged, which is all Promise.try promises.
  Promise.try = function tryCall<T, U extends unknown[]>(callback: (...args: U) => T | PromiseLike<T>, ...args: U) {
    return new Promise<T>((resolve) => resolve(callback(...args)))
  } as typeof Promise.try
}

if (!Array.prototype.toSorted) {
  Array.prototype.toSorted = function toSorted<T>(this: T[], compare?: (a: T, b: T) => number) {
    return [...this].sort(compare)
  }
}

if (!Array.prototype.toReversed) {
  Array.prototype.toReversed = function toReversed<T>(this: T[]) {
    return [...this].reverse()
  }
}

if (!Array.prototype.toSpliced) {
  Array.prototype.toSpliced = function toSpliced<T>(this: T[], start: number, deleteCount?: number, ...items: T[]) {
    const length = this.length
    const from = start < 0 ? Math.max(length + start, 0) : Math.min(start, length)
    const remove = deleteCount === undefined ? length - from : Math.min(Math.max(deleteCount, 0), length - from)
    const copy = [...this]
    copy.splice(from, remove, ...items)

    return copy
  }
}

if (!Array.prototype.with) {
  Array.prototype.with = function withValue<T>(this: T[], index: number, value: T) {
    const copy = [...this]
    const at = index < 0 ? copy.length + index : index

    if (at < 0 || at >= copy.length) throw new RangeError("Invalid index")
    copy[at] = value

    return copy
  }
}

// URL.canParse arrived in Chrome 120; WebView 109 throws inside every link
// handler that guards with it, so external links silently did nothing.
if (!URL.canParse) {
  URL.canParse = function canParse(url: string | URL, base?: string | URL) {
    try {
      new URL(url, base)
      return true
    } catch {
      return false
    }
  }
}

// AbortSignal.any arrived in Chrome 116; WebView 109 throws when request code
// combines cancellation signals, which broke plugin requests such as goals.
if (!AbortSignal.any) {
  AbortSignal.any = function any(signals: Iterable<AbortSignal>) {
    const controller = new AbortController()
    const listeners: Array<[AbortSignal, () => void]> = []

    for (const signal of signals) {
      if (controller.signal.aborted) break
      if (signal.aborted) {
        controller.abort(signal.reason)
        break
      }
      const listener = () => controller.abort(signal.reason)
      signal.addEventListener("abort", listener, { once: true })
      listeners.push([signal, listener])
    }

    const detach = () => {
      for (const [signal, listener] of listeners) signal.removeEventListener("abort", listener)
    }
    if (controller.signal.aborted) detach()
    else controller.signal.addEventListener("abort", detach, { once: true })

    return controller.signal
  }
}
