package ai.opencode.android

/**
 * Thin JNI surface over the native PTY spawner in `src/main/native/opencodepty.c`.
 *
 * Android blocks `exec` of binaries under application-writable directories, so
 * the shell and the pseudo-terminal machinery live behind this native library.
 * One handle owns one child process and its pty master fd; reads are blocking
 * and each handle is expected to be owned by a dedicated reader thread.
 */
object OpenCodePtyNative {
    init {
        System.loadLibrary("opencodepty")
    }

    /** Returns a handle, 0 when the spawn failed. */
    external fun spawn(file: String, args: Array<String>, cwd: String?, env: Array<String>, cols: Int, rows: Int): Long

    /** Blocking read into `buffer`, capped by its size; 0 at end of stream, negative on error. */
    external fun read(handle: Long, buffer: ByteArray): Int

    /** Bytes written, negative on error. */
    external fun write(handle: Long, bytes: ByteArray): Int

    external fun resize(handle: Long, cols: Int, rows: Int)

    /** POSIX signal number, 0 on invalid input. */
    external fun kill(handle: Long, signal: Int)

    /** Reaps the child and returns `[exitCode, signal]`; null when already reaped elsewhere. */
    external fun wait(handle: Long): IntArray?

    /** Child pid as the broker reports it to the engine, -1 when the handle is stale. */
    external fun pid(handle: Long): Int

    external fun isAlive(handle: Long): Boolean

    /** Releases the handle: closes the master fd, kills the child, frees memory. */
    external fun close(handle: Long)
}
