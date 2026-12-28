package ai.opencode.android

import android.util.Base64
import android.util.Log
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * In-app pseudo-terminal broker.
 *
 * Android cannot exec helper binaries from app-writable directories and has no
 * bionic pty bindings for the bundled runtime, so the engine's PTY layer talks
 * to this broker (see packages/core/src/pty/pty.android.ts). This side owns the
 * real pty master descriptors through OpenCodePtyNative and streams raw
 * terminal bytes.
 *
 * The transport is loopback HTTP: the engine's bionic build cannot open raw
 * TCP sockets (Bun.connect rejects even live listeners; node:net never
 * completes a connect), while the HTTP client works. Terminal I/O byte shapes
 * and JSON op frames are the same as the original TCP design, with the frames
 * now tagged with a lifecycle `seq` for reconnects:
 *
 *   GET  /events?from=N  broker frames, chunked JSON lines (long-lived stream)
 *   POST /cmd            engine commands, one JSON frame per line
 *   GET  /data/id        terminal output, chunked raw bytes
 *   POST /data/id        terminal input, raw request body
 *
 *   â†’ { op: "spawn", id, file, args, cwd?, env?, cols?, rows? }
 *   â†’ { op: "resize", id, cols, rows }
 *   â†’ { op: "kill", id, signal? }
 *   â† { op: "spawned", id, pid }
 *   â† { op: "exit", id, exitCode, signal? }
 *   â† { op: "error", id?, message }
 */
class PtyBroker {
    private val TAG = "OpenCodePtyBroker"
    private val READ_BUFFER = 16384
    /** Lifecycle frames retained for reconnecting /events consumers. */
    private val FRAME_HISTORY = 256
    /** Output retained between /data consumers so reconnects don't lose bytes. */
    private val DATA_BACKLOG_MAX = 1 shl 20

    private val terminated = AtomicBoolean(false)
    private val controlServer: ServerSocket
    /** Per-broker secret; the engine reads it from its environment, other apps cannot. */
    private val token = newToken()
    private val terminals = ConcurrentHashMap<Long, Terminal>()

    private val frameSeq = AtomicInteger(0)
    private val frameHistory = mutableListOf<Pair<Int, String>>()
    private val frameMonitor = Object()

    private val signalNumbers: Map<String, Int>
    private val signalNames: Map<Int, String>

    init {
        signalNumbers = mapOf(
            "SIGTERM" to 15,
            "SIGKILL" to 9,
            "SIGHUP" to 1,
            "SIGINT" to 2,
            "SIGQUIT" to 3,
            "SIGABRT" to 6,
            "SIGFPE" to 8,
            "SIGSEGV" to 11,
            "SIGPIPE" to 13,
            "SIGALRM" to 14,
            "SIGCONT" to 18,
        )
        signalNames = signalNumbers.entries.associate { (n, v) -> v to n }
        // Bind 127.0.0.1 explicitly by address bytes: on this device
        // getLoopbackAddress() resolves to ::1, which binds an IPv6-only
        // listen socket â€” the engine's env then says 127.0.0.1:<port> and its
        // fetch (IPv4) is refused on-device (device-verified: nc 127.0.0.1
        // refused, nc ::1 answered, /proc/net/tcp vs tcp6 listening entry).
        controlServer = ServerSocket(0, 16, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
        val listener = Thread { controlLoop() }
        listener.name = "pty-broker-control-accept"
        listener.isDaemon = true
        listener.start()
        Log.i(TAG, "pty broker listening on 127.0.0.1:${controlServer.localPort}")
    }

    fun port(): Int = controlServer.localPort

    /** Destination for the engine's OPENCODE_ANDROID_PTY_BROKER environment value. */
    fun address(): String = "127.0.0.1:${controlServer.localPort}"

    /** Secret for the engine's OPENCODE_ANDROID_PTY_BROKER_TOKEN environment value. */
    fun token(): String = token

    /** Live terminal count for the engine notification; fired on every change. */
    @Volatile var onSessionsChanged: (() -> Unit)? = null

    fun sessionCount(): Int = terminals.size

    private fun notifySessionsChanged() {
        runCatching { onSessionsChanged?.invoke() }
    }

    /** Kills every child and frees the server sockets; called when the engine service stops. */
    fun stop() {
        if (!terminated.compareAndSet(false, true)) {
            return
        }
        try {
            controlServer.close()
        } catch (_: Exception) {}
        synchronized(frameMonitor) { frameMonitor.notifyAll() }
        killAll()
    }

    private fun dispatch(message: JSONObject) {
        val seq = frameSeq.incrementAndGet()
        message.put("seq", seq)
        val line = message.toString()
        synchronized(frameMonitor) {
            frameHistory.add(seq to line)
            while (frameHistory.size > FRAME_HISTORY) frameHistory.removeAt(0)
            frameMonitor.notifyAll()
        }
    }

    private fun process(line: String) {
        val message = try {
            JSONObject(line)
        } catch (exception: Exception) {
            dispatch(
                JSONObject().put("op", "error")
                    .put("message", "invalid broker message: ${exception.message ?: "unknown"}"),
            )
            return
        }
        try {
            when (val op = message.optString("op")) {
                "spawn" -> spawn(message)
                "resize" -> resize(message)
                "kill" -> kill(message)
                else -> dispatch(JSONObject().put("op", "error").put("message", "unknown pty broker op: $op"))
            }
        } catch (caught: Exception) {
            // Malformed fields must not tear down the HTTP handler silently;
            // report an error frame and keep the broker serving.
            val error = JSONObject().put("op", "error")
                .put("message", "invalid pty broker request: ${caught.message ?: caught.javaClass.simpleName}")
            if (message.has("id")) runCatching { error.put("id", message.get("id")) }
            dispatch(error)
        }
    }

    private fun spawn(message: JSONObject) {
        val id = message.getLong("id")
        // A reused id would overwrite the live Terminal entry and leak its
        // child/pty handle forever. Reject before spawning anything.
        if (terminals.containsKey(id)) {
            dispatch(JSONObject().put("op", "error").put("id", id).put("message", "pty id already exists"))
            return
        }
        val file = message.getString("file")
        val args = message.optJSONArray("args")?.let { array ->
            Array(array.length()) { index -> array.getString(index) }
        } ?: emptyArray()
        val cwd = if (message.has("cwd") && !message.isNull("cwd")) message.getString("cwd") else null
        val env = message.optJSONObject("env")?.let { json ->
            val names = json.names() ?: return@let emptyArray<String>()
            Array(names.length()) { index ->
                val name = names.getString(index)
                "$name=${json.getString(name)}"
            }
        }
        val cols = message.optInt("cols", 80)
        val rows = message.optInt("rows", 24)

        val handle = OpenCodePtyNative.spawn(file, args, cwd, env ?: emptyArray(), cols, rows)
        if (handle == 0L) {
            dispatch(JSONObject().put("op", "error").put("id", id).put("message", "pty spawn failed"))
            return
        }
        val terminal = Terminal(id, handle)
        // Two concurrent /cmd requests can race past the containsKey check;
        // putIfAbsent keeps the first terminal and releases the loser.
        if (terminals.putIfAbsent(id, terminal) != null) {
            runCatching { OpenCodePtyNative.close(handle) }
            dispatch(JSONObject().put("op", "error").put("id", id).put("message", "pty id already exists"))
            return
        }
        notifySessionsChanged()
        // Announce the terminal before its reader/reaper can emit an exit
        // frame, so event consumers never see exit for an unknown id.
        dispatch(
            JSONObject()
                .put("op", "spawned")
                .put("id", id)
                .put("pid", OpenCodePtyNative.pid(handle)),
        )
        val reader = Thread { readLoop(terminal) }
        reader.name = "pty-broker-read-$id"
        reader.isDaemon = true
        reader.start()
        val reaper = Thread { exitLoop(terminal) }
        reaper.name = "pty-broker-exit-$id"
        reaper.isDaemon = true
        reaper.start()
    }

    private fun resize(message: JSONObject) {
        val id = message.getLong("id")
        OpenCodePtyNative.resize(handle(id), message.optInt("cols", 80), message.optInt("rows", 24))
    }

    private fun kill(message: JSONObject) {
        val id = message.getLong("id")
        val signal = signalNumbers[message.optString("signal", "SIGTERM")] ?: signalNumbers["SIGTERM"]!!
        OpenCodePtyNative.kill(handle(id), signal)
    }

    private fun handle(id: Long): Long {
        val handle = terminals[id]?.handle ?: return 0
        return handle
    }

    private fun exitLoop(terminal: Terminal) {
        val pair = OpenCodePtyNative.wait(terminal.handle) ?: run {
            terminals.remove(terminal.id)
            notifySessionsChanged()
            return
        }
        terminal.finish()
        terminals.remove(terminal.id)
        notifySessionsChanged()
        val message = JSONObject()
            .put("op", "exit")
            .put("id", terminal.id)
            .put("exitCode", pair[0])
        if (pair[1] != 0) message.put("signal", signalNames[pair[1]] ?: pair[1].toString())
        dispatch(message)
    }

    private fun killAll() {
        for (terminal in terminals.values) {
            try {
                OpenCodePtyNative.kill(terminal.handle, signalNumbers["SIGKILL"]!!)
            } catch (_: Throwable) {}
            terminal.finish()
        }
        terminals.clear()
        notifySessionsChanged()
    }

    // HTTP plumbing ---------------------------------------------------------------

    private fun controlLoop() {
        while (!terminated.get()) {
            val client = try {
                controlServer.accept()
            } catch (_: Exception) {
                if (!terminated.get()) Log.w(TAG, "pty broker control accept failed")
                return
            }
            val handler = Thread { httpLoop(client) }
            handler.name = "pty-broker-http"
            handler.isDaemon = true
            handler.start()
        }
    }

    /** One request per connection; every response uses `Connection: close`. */
    private fun httpLoop(client: Socket) {
        try {
            client.tcpNoDelay = true
            // Bound how long an idle or half-written request can pin a handler
            // thread. The long-lived event/data responses never read again, so
            // this only reaps clients that stop mid-request.
            client.soTimeout = REQUEST_TIMEOUT_MS
            val reader = BufferedInputStream(client.getInputStream(), READ_BUFFER * 2)
            while (serve(client, reader)) { /* keep-alive is not requested upstream */ }
        } catch (_: Exception) {
        } finally {
            try { client.close() } catch (_: Exception) {}
        }
    }

    private class Request(val method: String, val target: String, val body: ByteArray, val token: String?)

    private fun serve(client: Socket, reader: BufferedInputStream): Boolean {
        val request = readRequest(reader) ?: return false
        val out = client.getOutputStream()
        if (request.token != token) {
            respondSimple(out, 401, "Unauthorized", "invalid pty broker token\n")
            return false
        }
        Log.d(TAG, "engine request ${request.method} ${request.target} (${request.body.size}b)")
        return when {
            request.method == "GET" && request.target.startsWith("/events") -> { serveEvents(out, request.target); false }
            request.method == "POST" && request.target == "/cmd" -> { serveCmd(out, request.body); false }
            request.method == "GET" && request.target.startsWith("/data/") -> { serveDataStream(out, request.target); false }
            request.method == "POST" && request.target.startsWith("/data/") -> { serveDataPost(out, request.target, request.body); false }
            else -> {
                respondSimple(out, 404, "Not Found", "unknown pty broker route\n")
                false
            }
        }
    }

    /** Reads one request head plus its content-length body, or null at EOF. */
    private fun readRequest(reader: BufferedInputStream): Request? {
        val head = StringBuilder()
        var lineBreaks = 0
        while (true) {
            val byte = try { reader.read() } catch (_: IOException) { return null }
            if (byte == -1) return null
            when (byte) {
                0x0A -> lineBreaks++
                0x0D -> {}
                else -> lineBreaks = 0
            }
            head.append(byte.toChar())
            if (head.length > 32 * 1024) return null
            if (lineBreaks == 2) break
        }
        val text = head.substring(0, head.length - 1).trim()
        val lines = text.split("\n")
        if (lines[0].startsWith("HTTP/")) return null
        val colon = lines[0].indexOf(' ')
        val method = (if (colon == -1) lines[0] else lines[0].substring(0, colon)).trim().uppercase()
        val rawTarget = if (colon == -1) "" else lines[0].substring(colon + 1).substringBefore(" HTTP/")
        if (method.isEmpty() || rawTarget.isEmpty()) return null
        var contentLength = 0
        var requestToken: String? = null
        for (line in lines.drop(1)) {
            val split = line.indexOf(':')
            if (split == -1) continue
            val name = line.substring(0, split).trim().lowercase()
            val value = line.substring(split + 1).trim()
            if (name == "content-length") contentLength = value.toIntOrNull() ?: 0
            if (name == "x-opencode-pty-token") requestToken = value
        }
        if (contentLength > 8 * 1024 * 1024) return null
        val body = if (contentLength > 0) {
            val buffer = ByteArray(contentLength)
            var offset = 0
            while (offset < contentLength) {
                val read = try { reader.read(buffer, offset, contentLength - offset) } catch (_: IOException) { return null }
                if (read <= 0) return null
                offset += read
            }
            buffer
        } else ByteArray(0)
        return Request(method, rawTarget.substringBefore('#'), body, requestToken)
    }

    private fun respondSimple(out: OutputStream, status: Int, reason: String, body: String?) {
        val payload = body?.toByteArray(Charsets.UTF_8)
        // 1xx/204 forbid Content-Length; keep-alive is off everywhere.
        val head = when {
            payload != null ->
                "HTTP/1.1 $status $reason\r\nConnection: close\r\nContent-Type: text/plain\r\nContent-Length: ${payload.size}\r\n\r\n"
            status in 100..199 || status == 204 || status == 304 ->
                "HTTP/1.1 $status $reason\r\nConnection: close\r\n\r\n"
            else ->
                "HTTP/1.1 $status $reason\r\nConnection: close\r\nContent-Length: 0\r\n\r\n"
        }
        out.write(head.toByteArray(Charsets.US_ASCII))
        if (payload != null) out.write(payload)
        out.flush()
    }

    private fun chunk(out: OutputStream, bytes: ByteArray, offset: Int, length: Int) {
        if (length <= 0) return
        out.write("${length.toString(16)}\r\n".toByteArray(Charsets.US_ASCII))
        out.write(bytes, offset, length)
        out.write("\r\n".toByteArray(Charsets.US_ASCII))
        out.flush()
    }

    private fun chunkFrame(out: OutputStream, frame: String) {
        // Line terminator inside the chunk so framing stays whole.
        val bytes = "$frame\n".toByteArray(Charsets.UTF_8)
        chunk(out, bytes, 0, bytes.size)
    }

    private fun endChunked(out: OutputStream) {
        out.write("0\r\n\r\n".toByteArray(Charsets.US_ASCII))
        out.flush()
    }

    /** GET /events?from=N â€” feed retained frames with seq > N, then live. */
    private fun serveEvents(out: OutputStream, target: String) {
        val from = target.substringAfter("from=", "0").substringBefore('&').toIntOrNull() ?: 0
        Log.i(TAG, "engine events stream from=$from (terminals=${terminals.size})")
        out.write(
            "HTTP/1.1 200 OK\r\nConnection: close\r\nContent-Type: application/x-ndjson\r\nTransfer-Encoding: chunked\r\n\r\n"
                .toByteArray(Charsets.US_ASCII),
        )
        out.flush()
        var cursor = from
        try {
            while (!terminated.get()) {
                val frames: List<Pair<Int, String>>
                synchronized(frameMonitor) {
                    frames = frameHistory.filter { it.first > cursor }
                    if (frames.isEmpty() && !terminated.get()) frameMonitor.wait(1000)
                }
                if (terminated.get()) break
                for ((seq, frame) in frames) {
                    chunkFrame(out, frame)
                    cursor = seq
                }
            }
        } catch (_: Exception) {
            // Consumer gone (engine death, reader cancel): events threads are
            // history-based, so a reconnect reattaches mid-stream.
        } finally {
            try { endChunked(out) } catch (_: Exception) {}
        }
        Log.i(TAG, "engine events stream from=$from closed")
    }

    private fun serveCmd(out: OutputStream, body: ByteArray) {
        val text = String(body, Charsets.UTF_8)
        for (line in text.split("\n")) {
            if (line.isBlank()) continue
            process(line)
        }
        respondSimple(out, 200, "OK", "ok\n")
    }

    private fun serveDataPost(out: OutputStream, target: String, body: ByteArray) {
        val terminal = terminals[target.substringAfterLast("/").toLongOrNull() ?: -1] ?: run {
            respondSimple(out, 404, "Not Found", null)
            return
        }
        if (body.isNotEmpty()) {
            OpenCodePtyNative.write(terminal.handle, body)
        }
        respondSimple(out, 204, "No Content", null)
    }

    /** GET /data/id â€” flush retained backlog, then live output until exit. */
    private fun serveDataStream(out: OutputStream, target: String) {
        val terminal = terminals[target.substringAfterLast("/").toLongOrNull() ?: -1] ?: run {
            respondSimple(out, 404, "Not Found", null)
            return
        }
        Log.i(TAG, "engine data stream id=${terminal.id}")
        out.write(
            "HTTP/1.1 200 OK\r\nConnection: close\r\nContent-Type: application/octet-stream\r\nTransfer-Encoding: chunked\r\n\r\n"
                .toByteArray(Charsets.US_ASCII),
        )
        out.flush()
        try {
            terminal.attachStream(out)
            terminal.awaitExit()
        } catch (_: Exception) {
        } finally {
            terminal.detachStream(out)
        }
        try { endChunked(out) } catch (_: Exception) {}
        Log.i(TAG, "engine data stream id=${terminal.id} closed")
    }

    /**
     * One pty: the JNI handle plus its byte flow. Only the reader thread
     * produces output; stream writes and backlog buffering share one lock, so
     * chunk framing never interleaves.
     */
    private inner class Terminal(
        val id: Long,
        val handle: Long,
    ) {
        /** 0 alive, 1 finished: the reader stops touching buffers afterwards. */
        val exited = AtomicLong(0)
        private val lock = Object()
        private var stream: OutputStream? = null
        private var backlog = ByteArray(0)

        fun attachStream(out: OutputStream) {
            val previous: OutputStream?
            synchronized(lock) {
                previous = stream
                stream = out
                if (backlog.isNotEmpty()) {
                    chunk(out, backlog, 0, backlog.size)
                    backlog = ByteArray(0)
                }
            }
            try {
                previous?.close()
            } catch (_: Exception) {}
        }

        fun detachStream(out: OutputStream) {
            synchronized(lock) {
                if (stream === out) stream = null
            }
        }

        /** Reader-thread sink. Output with no consumer is capped, oldest-first. */
        fun publish(buffer: ByteArray, count: Int) {
            synchronized(lock) {
                val target = stream
                if (target != null) {
                    try {
                        chunk(target, buffer, 0, count)
                        return
                    } catch (_: Exception) {
                        stream = null
                    }
                }
                backlog += buffer.copyOf(count)
                if (backlog.size > DATA_BACKLOG_MAX) {
                    backlog = backlog.copyOfRange(backlog.size - DATA_BACKLOG_MAX / 2, backlog.size)
                }
            }
        }

        fun awaitExit() {
            synchronized(lock) {
                while (exited.get() == 0L) lock.wait(1000)
            }
        }

        fun finish() {
            exited.set(1)
            synchronized(lock) {
                backlog = ByteArray(0)
                val target = stream
                stream = null
                try { target?.close() } catch (_: Exception) {}
                lock.notifyAll()
            }
        }
    }

    private fun readLoop(terminal: Terminal) {
        val buffer = ByteArray(READ_BUFFER)
        while (terminal.exited.get() == 0L) {
            val received = try {
                OpenCodePtyNative.read(terminal.handle, buffer)
            } catch (exception: Throwable) {
                Log.e(TAG, "pty read failed for terminal ${terminal.id}", exception)
                break
            }
            if (received <= 0) break
            terminal.publish(buffer, received)
        }
    }

    private fun newToken(): String {
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        return Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }

    companion object {
        /** Slow-request timeout: request headers/body must arrive within this. */
        private const val REQUEST_TIMEOUT_MS = 15_000
    }
}
