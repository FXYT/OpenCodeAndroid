import { onCleanup, Show } from "solid-js"
import { createStore } from "solid-js/store"
import { Portal } from "solid-js/web"
import { makeEventListener } from "@solid-primitives/event-listener"
import { createResizeObserver } from "@solid-primitives/resize-observer"
import { Button } from "@opencode/ui/button"
import { showToast } from "@opencode/ui/toast"
import type { Terminal as Term } from "ghostty-web"
import { usePlugin } from "@opencode/plugin/gui"
import { androidHost } from "./android-host"

const LONG_PRESS_MS = 500

const MOVE_SLOP = 8

const GAP = 8

/**
 * ANDROID PORT: a long press inside the WebView starts Chromium's text
 * selection, and the shell skin's selection menu (MIUI's floating toolbar)
 * inflates on the main thread for seconds while the engine streams output —
 * that link produced the 2026-11-02 21:14 input-dispatch ANR. This component
 * takes the long press in the terminal surface over: it suppresses the
 * WebView selection and the context menu in the terminal's container and
 * replaces the system pill with this small toolbar, reusing the quote
 * toolbar's styling, the ghostty selection, and the shell clipboard bridge.
 * The shell's keyboard copy/paste paths (Ctrl+Shift+C/V) have no equivalent
 * on touch, so without this the terminal had no working copy/paste at all.
 */
export const isAndroid = () => typeof navigator !== "undefined" && /Android/.test(navigator.userAgent)

export interface TerminalClipboardBarProps {
  term: Term
  container: HTMLDivElement
}

type State = {
  open: boolean
  x: number
  y: number
  width: number
  height: number
}

export function TerminalClipboardBar(props: TerminalClipboardBarProps) {
  const plugin = usePlugin()

  const [state, setState] = createStore<State>({ open: false, x: 0, y: 0, width: 0, height: 0 })

  let element: HTMLElement | undefined
  let timer: ReturnType<typeof setTimeout> | undefined
  let pointerId: number | undefined
  let originX = 0
  let originY = 0

  const close = () => {
    clearTimeout(timer)
    timer = undefined
    pointerId = undefined
    setState({ open: false, width: 0, height: 0 })
  }

  const cancel = () => {
    clearTimeout(timer)
    timer = undefined
    pointerId = undefined
  }

  const inside = (target: EventTarget | null) => target instanceof Node && !!element?.contains(target)

  /**
   * Selects the word under a long-press point. Cell geometry mirrors
   * ghostty's own pixelToCell (canvas size / cols/rows); selectLines and
   * select take viewport rows and convert internally. Deferred past
   * ghostty's mouseup clear (see the pointerup handler), and deliberately
   * not a synthetic double-click: ghostty's click handler auto-copies its
   * word selection, which clobbered the clipboard when long-pressing at
   * the prompt to paste.
   */
  const selectWordAt = (clientX: number, clientY: number) => {
    const canvas = props.container.querySelector("canvas")
    const term = props.term

    if (!canvas || !term.cols || !term.rows) return
    const rect = canvas.getBoundingClientRect()
    if (rect.width === 0 || rect.height === 0) return
    const col = Math.max(0, Math.min(Math.floor(((clientX - rect.left) / rect.width) * term.cols), term.cols - 1))
    const row = Math.max(0, Math.min(Math.floor(((clientY - rect.top) / rect.height) * term.rows), term.rows - 1))

    term.selectLines(row, row)
    const line = term.getSelection().replace(/\r?\n/g, "")
    if (!line.trim()) {
      term.clearSelection()

      return
    }

    let nearest: { start: number; length: number; distance: number } | undefined

    for (const match of line.matchAll(/\S+/g)) {
      const start = match.index
      const end = start + match[0].length
      if (col >= start && col < end) {
        term.select(start, row, match[0].length)

        return
      }
      const distance = col < start ? start - col : col - end + 1
      if (!nearest || distance < nearest.distance) nearest = { start, length: match[0].length, distance }
    }

    if (nearest) term.select(nearest.start, row, nearest.length)
  }

  const copied = () => showToast({ variant: "success", title: plugin.t("clipboard.copied") })

  const copy = async () => {
    const selection = props.term.getSelection()

    if (!selection) {
      showToast({ variant: "error", title: plugin.t("clipboard.noSelection") })

      return
    }

    // Android WebView's navigator.clipboard.writeText can resolve without
    // storing anything (no clipboard permission grant), which silently lost
    // copies. The shell bridge writes the system clipboard directly and is
    // authoritative whenever it is present; the web API is the fallback.
    if (androidHost()?.writeClipboard?.(selection)) {
      copied()
      close()

      return
    }

    try {
      await navigator.clipboard.writeText(selection)
      copied()
    } catch {
      showToast({ variant: "error", title: plugin.t("clipboard.unavailable") })
    }

    close()
  }

  const paste = async () => {
    // Bridge first on Android: WebView's readText can resolve with an empty
    // string instead of rejecting, which used to skip the bridge entirely
    // and report "Clipboard is empty" over a full clipboard.
    let text: string | null | undefined = androidHost()?.readClipboard?.()

    if (!text) {
      try {
        text = await navigator.clipboard.readText()
      } catch {
        text = undefined
      }
    }

    if (!text) {
      showToast({ variant: "error", title: plugin.t("clipboard.empty") })

      return
    }

    props.term.paste(text)
    close()
  }

  const selectAll = () => {
    props.term.selectAll()
    close()
  }

  // The selection pill must not fight with the terminal's own touch
  // scrolling: any move past the slop, a second finger, or a cancelled
  // pointer (the WebView claims the gesture for scrolling) cancels the hold.
  makeEventListener(
    props.container,
    "pointerdown",
    (event) => {
      if (!event.isPrimary) {
        cancel()

        return
      }

      const down = event
      pointerId = down.pointerId
      originX = down.clientX
      originY = down.clientY
      clearTimeout(timer)
      timer = setTimeout(() => {
        timer = undefined

        if (pointerId !== down.pointerId) return
        navigator.vibrate?.(15)
        setState({ open: true, x: down.clientX, y: down.clientY })
      }, LONG_PRESS_MS)
    },
    { capture: true },
  )
  makeEventListener(
    props.container,
    "pointermove",
    (event) => {
      if (timer === undefined || event.pointerId !== pointerId) return
      const distance = Math.hypot(event.clientX - originX, event.clientY - originY)

      if (distance > MOVE_SLOP) cancel()
    },
    { capture: true },
  )
  makeEventListener(
    props.container,
    "pointerup",
    () => {
      // A plain long press leaves ghostty with no selection: its mouseup
      // handler clears click-without-drag selections, so Copy always found
      // nothing. Once the pill is open and the finger lifts, select the word
      // at the press point (deferred past ghostty's own mouseup clearing).
      // Drag selections are untouched:
      // the pill never opened for those (the hold was cancelled by motion).
      const wasOpen = state.open
      const x = originX
      const y = originY
      cancel()
      if (!wasOpen) return
      setTimeout(() => selectWordAt(x, y), 50)
    },
    { capture: true },
  )
  makeEventListener(props.container, "pointercancel", cancel, { capture: true })
  makeEventListener(
    document,
    "pointerdown",
    (event) => {
      // Only an OPEN pill is dismissed by an outside press. When the pill is
      // closed this same event has just armed the hold on the container (it
      // bubbles to document), and closing here would clear that timer — the
      // pill could then never open from a real, bubbling touch.
      if (!state.open) return

      if (inside(event.target)) return
      close()
    },
    // Capture: dismissal must run BEFORE the container arms the next hold.
    // In the bubble phase a re-press on the terminal armed first and close()
    // then cleared that same event's timer, so every other long press was
    // dead and the pill alternated open/closed.
    { capture: true },
  )
  makeEventListener(document, "keydown", (event) => {
    if (event.key === "Escape") close()
  })
  // Output scrolling repositions the surface under the finger; close first.
  const subscriptions = [props.term.onScroll(close), props.term.onResize(close)]
  onCleanup(() => subscriptions.forEach((subscription) => subscription.dispose()))

  // The WebView selection and its skin menu start on any text the long press
  // can grab; inside the terminal the canvas renders the selection, so the
  // DOM text surfaces gain nothing by being selectable.
  props.container.style.setProperty("-webkit-user-select", "none", "important")
  props.container.style.setProperty("user-select", "none", "important")
  makeEventListener(props.container, "contextmenu", (event) => event.preventDefault())

  const top = () =>
    Math.min(
      Math.max(state.y - state.height - GAP, GAP),
      Math.max(window.innerHeight - state.height - GAP, GAP),
    )

  const left = () =>
    Math.min(Math.max(state.x - state.width / 2, GAP), Math.max(window.innerWidth - state.width - GAP, GAP))

  return (
    <Show when={state.open}>
      <Portal>
        <div
          ref={(value) => {
            element = value
            createResizeObserver(value, () => setState({ width: value.offsetWidth, height: value.offsetHeight }))
            onCleanup(() => {
              element = undefined
            })
          }}
          data-component="terminal-clipboard-bar"
          data-prevent-autofocus
          role="toolbar"
          aria-label={plugin.t("clipboard.bar")}
          class="fixed z-50 flex items-center gap-0.5 rounded-[8px] p-0.5 shadow-[var(--v2-elevation-raised)]"
          style={{
            top: `${top()}px`,
            left: `${left()}px`,
            "touch-action": "none",
            visibility: state.width === 0 ? "hidden" : undefined,
          }}
          onMouseDown={(event) => event.preventDefault()}
        >
          <Button size="small" variant="ghost" onClick={() => void copy()}>
            {plugin.t("clipboard.copy")}
          </Button>
          <Button size="small" variant="ghost" onClick={() => void paste()}>
            {plugin.t("clipboard.paste")}
          </Button>
          <Button size="small" variant="ghost" onClick={selectAll}>
            {plugin.t("clipboard.selectAll")}
          </Button>
        </div>
      </Portal>
    </Show>
  )
}
