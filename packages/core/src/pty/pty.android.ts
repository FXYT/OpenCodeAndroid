import type { Exit, Opts, Proc } from "./pty.js"

export type { Disp, Exit, Opts, Proc } from "./pty.js"

// Android cannot execute helper binaries from an app's writable directories, and
// the bun-pty native bindings have no bionic build. The Android app therefore
// hosts a pty broker inside its own process: a small native piece that owns the
// pseudo-terminal master file descriptors. This module is the engine side of
// that wire protocol.
//
// The app's bionic engine build cannot open raw TCP sockets: Bun.connect fails
// instantly even against a live loopback listener, and the node:net fallback
// never fires any callback (both verified against the running broker on a Redmi
// Note 10S; §4 #9). The HTTP client does work, so the same newline-delimited
// JSON wire protocol rides on loopback HTTP instead:
//
//   → POST /cmd              engine control requests, NDJSON body:
//       { op: "spawn", id, file, args, cwd?, env?, cols?, rows? }
//       { op: "resize", id, cols, rows }
//       { op: "kill", id, signal? }
//   → GET  /events?from=seq  broker frames, one JSON line per chunk:
//       { seq, op: "spawned", id, pid }
//       { seq, op: "exit", id, exitCode, signal? }
//       { seq, op: "error", id?, message }
//   → GET  /data/id          raw bytes child → engine (stream)
//   → POST /data/id          raw bytes engine → child
//
// `seq` stamps every broker frame so the events stream can reconnect without
// gaps. Nothing else changed: the app-side broker (PtyBroker.kt) and this
// module keep the original op semantics.

type Response =
  | ((
      | { op: "spawned"; id: number; pid: number }
      | { op: "exit"; id: number; exitCode: number; signal?: string }
      | { op: "error"; id?: number; message: string }
    ) & { seq?: number })

type Terminal = {
  readonly ondatas: ((chunk: string) => void)[]
  readonly onexits: ((event: Exit) => void)[]
  readonly decoder: TextDecoder
  exit?: Exit
}

const tag = "[android-pty]"

const terminals = new Map<string, Terminal>()
const pending = new Map<number, (response: Response) => void>()
let sequence = 0

function brokerBase(): { base: string; host: string; port: number; token: string } {
  const value = process.env.OPENCODE_ANDROID_PTY_BROKER
  if (!value) throw new Error("Pseudo-terminals are unavailable on this Android runtime (pty broker is not running)")
  const token = process.env.OPENCODE_ANDROID_PTY_BROKER_TOKEN
  if (!token) throw new Error("Pseudo-terminals are unavailable on this Android runtime (pty broker token is missing)")
  const index = value.lastIndexOf(":")
  if (index === -1) throw new Error(`invalid pty broker address: ${value}`)
  const host = value.slice(0, index)
  const port = Number(value.slice(index + 1))
  return { base: `http://${host}:${port}`, host, port, token }
}

function brokerHeaders(token: string) {
  return { "x-opencode-pty-token": token }
}

function errorText(error: unknown) {
  return error instanceof Error ? `${error.name}: ${error.message}` : String(error)
}

function handle(frame: Response) {
  if (frame.op === "exit") {
    const terminal = terminals.get(String(frame.id))
    if (!terminal || terminal.exit) return
    const exit: Exit = {
      exitCode: frame.exitCode,
      ...(frame.signal ? { signal: frame.signal } : {}),
    }
    terminal.exit = exit
    terminals.delete(String(frame.id))
    for (const listener of terminal.onexits) listener(exit)
    return
  }
  if (frame.op !== "spawned" && frame.op !== "error" ) return
  if (frame.id === undefined) return
  const waiter = pending.get(frame.id)
  if (!waiter) return
  pending.delete(frame.id)
  waiter(frame)
}

// Durable broker frame feed: one reconnecting consumer of GET /events. Frames
// carry `seq`, so a reconnect resumes after the last frame this process saw.
let feed: Promise<void> | undefined
function eventsFeed(base: string, token: string) {
  feed ??= (async () => {
    let lastSeq = -1
    let backoff = 250
    for (;;) {
      try {
        const response = await fetch(`${base}/events?from=${lastSeq + 1}`, { headers: brokerHeaders(token) })
        if (!response.ok || !response.body) throw new Error(`pty broker events HTTP ${response.status}`)
        backoff = 250
        const reader = response.body.getReader()
        const decoder = new TextDecoder()
        let remainder = ""
        for (;;) {
          const { done, value } = await reader.read()
          if (done) throw new Error("pty broker events stream ended")
          remainder += decoder.decode(value, { stream: true })
          const lines = remainder.split("\n")
          remainder = lines.pop() ?? ""
          for (const line of lines) {
            if (!line.trim()) continue
            handle(JSON.parse(line) as Response)
          }
        }
      } catch (error) {
        if (lastSeq === -1) {
          // Only a killed broker ends a stream with frames unseen; spawned
          // waits resolve against those frames. A clean ending means the
          // broker died before answering anyone.
          const waiters = [...pending.values()]
          pending.clear()
          for (const waiter of waiters)
            waiter({ op: "error", message: `pty broker connection ended: ${errorText(error)}` })
        } else {
          console.error(`${tag} events stream reconnecting from seq+1: ${errorText(error)}`)
        }
      }
      await new Promise((resolve) => setTimeout(resolve, backoff))
      backoff = Math.min(backoff * 2, 2000)
    }
  })()
}

async function postCmd(base: string, token: string, requestLine: string) {
  const response = await fetch(`${base}/cmd`, {
    method: "POST",
    headers: { "content-type": "application/x-ndjson", ...brokerHeaders(token) },
    body: `${requestLine}\n`,
    signal: AbortSignal.timeout(5000),
  })
  if (response.status >= 400) throw new Error(`pty broker rejected command: HTTP ${response.status}`)
}

function create(id: number, pid: number, base: string, token: string): Proc {
  const terminal: Terminal = { ondatas: [], onexits: [], decoder: new TextDecoder() }
  terminals.set(String(id), terminal)
  let queue: Uint8Array[] = []
  let sending: Promise<void> | undefined
  const sendInput = () => {
    sending ??= (async () => {
      while (queue.length > 0) {
        const parts = queue
        queue = []
        try {
          const body = parts.length === 1 ? parts[0] : Buffer.concat(parts)
          await fetch(`${base}/data/${id}`, { method: "POST", headers: brokerHeaders(token), body })
        } catch {
          // Only relevant if the broker died with the terminal alive; that
          // surfaces as a missing terminal rather than lost keystrokes.
          break
        }
      }
      sending = undefined
    })()
  }
  return {
    pid,
    onData(listener) {
      terminal.ondatas.push(listener)
      return {
        dispose: () => {
          const index = terminal.ondatas.indexOf(listener)
          if (index !== -1) terminal.ondatas.splice(index, 1)
        },
      }
    },
    onExit(listener) {
      if (terminal.exit) {
        listener(terminal.exit)
        return { dispose: () => undefined }
      }
      terminal.onexits.push(listener)
      return {
        dispose: () => {
          const index = terminal.onexits.indexOf(listener)
          if (index !== -1) terminal.onexits.splice(index, 1)
        },
      }
    },
    write(data) {
      if (terminal.exit) return
      queue.push(Buffer.from(data))
      sendInput()
    },
    resize(cols, rows) {
      if (terminal.exit) return
      void postCmd(base, token, JSON.stringify({ op: "resize", id, cols, rows })).catch(() => undefined)
    },
    kill(signal) {
      if (terminal.exit) return
      void postCmd(base, token, JSON.stringify({ op: "kill", id, ...(signal ? { signal } : {}) })).catch(() => undefined)
    },
  }
}

async function openData(base: string, token: string, id: number, terminal: Terminal) {
  const consume = async () => {
    for (;;) {
      if (terminal.exit) return
      const response = await fetch(`${base}/data/${id}`, { headers: brokerHeaders(token) })
      if (!response.ok || !response.body) throw new Error(`pty data stream HTTP ${response.status}`)
      const reader = response.body.getReader()
      for (;;) {
        const { done, value } = await reader.read()
        if (done) break
        const text = terminal.decoder.decode(value, { stream: true })
        for (const listener of terminal.ondatas) listener(text)
      }
    }
  }
  // A data-stream hiccup is not fatal: the broker keeps output flowing only
  // while a consumer exists, so the loop reconnects until the exit frame
  // orphans the terminal state.
  void consume().catch(() => undefined)
}

// One-shot capability survey for the first pty spawn in a process.
let probed = false
function probeOnce() {
  if (probed) return
  probed = true
  void (async () => {
    const k = `${tag} probe`
    try {
      fetch("http://127.0.0.1:4096/api/info").then(
        (r) => console.error(`${k} http-client -> ${r.status}`),
        (e) => console.error(`${k} http-client FAILED: ${errorText(e)}`),
      ).catch(() => undefined)
    } catch (e) {
      console.error(`${k} http-client THREW: ${errorText(e)}`)
    }
    try {
      const proc = Bun.spawn(["/system/bin/echo", "probe-ok"])
      const exit = await proc.exited
      const text = await new Response(proc.stdout).text()
      console.error(`${k} Bun.spawn echo: exit=${exit} stdout=${text.trim()}`)
    } catch (e) {
      console.error(`${k} Bun.spawn FAILED: ${errorText(e)}`)
    }
    try {
      const file = `${process.env.HOME ?? "/tmp"}/pty-probe-file.txt`
      await Bun.write(file, "ok")
      console.error(`${k} Bun.file write/read: ${await Bun.file(file).text()}`)
    } catch (e) {
      console.error(`${k} Bun.file FAILED: ${errorText(e)}`)
    }
  })()
}

async function spawnPty(file: string, args: string[], opts: Opts): Promise<Proc> {
  console.error(`${tag} spawn requested: ${file}${args.length ? ` ${args.join(" ")}` : ""}`)
  try {
    const { base, token } = brokerBase()
    eventsFeed(base, token)
    probeOnce()
    const id = ++sequence
    const started = new Promise<Response>((resolve, reject) => {
      pending.set(id, (response) => (response.op === "error" ? reject(new Error(response.message)) : resolve(response)))
      // The broker answers quickly; a deadline keeps a stalled broker from
      // hanging the HTTP request that created the pty forever (§4 #12).
      setTimeout(() => {
        if (pending.delete(id)) reject(new Error("pty broker did not respond within 15s"))
      }, 15_000)
    })
    await postCmd(
      base,
      token,
      JSON.stringify({
        op: "spawn",
        id,
        file,
        args,
        cwd: opts.cwd,
        env: opts.env,
        cols: opts.cols,
        rows: opts.rows,
      }),
    )
    const response = await started
    console.error(`${tag} broker response: ${response.op}${response.op === "spawned" ? ` pid=${response.pid}` : ""}`)
    if (response.op !== "spawned") throw new Error(`unexpected pty broker response: ${response.op}`)
    const proc = create(id, response.pid, base, token)
    const terminal = terminals.get(String(id))
    if (!terminal) throw new Error(`pty terminal ${id} vanished before the data stream opened`)
    await openData(base, token, id, terminal)
    return proc
  } catch (error) {
    // Failures here are otherwise silent defects with empty responses; the drain logs this line.
    console.error(
      `${tag} spawn failed: ${error instanceof Error ? `${error.name}: ${error.message}\n${error.stack}` : String(error)}`,
    )
    throw error
  }
}

export { spawnPty as spawn }
