package dev.dshn.app.bridge

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.OutputStream

/**
 * Interactive Android host root shell (`su`) controller for the Terminal feature.
 * Requires active user-granted root authorization in [RootAuthManager] and automatically stops
 * whenever root authorization transitions away from [RootAuthStatus.AUTHORIZED].
 */
class HostRootShellSession(
    private val rootAuthManager: RootAuthManager,
    private val scope: CoroutineScope
) {
    private var proc: Process? = null
    private var writer: OrderedHostShellWriter? = null
    private var stdoutJob: Job? = null
    private var stderrJob: Job? = null

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    private val _output = MutableSharedFlow<String>(extraBufferCapacity = 256)
    val output: SharedFlow<String> = _output

    init {
        scope.launch {
            rootAuthManager.state.collect { state ->
                if (state.status != RootAuthStatus.AUTHORIZED && _running.value) {
                    stop()
                }
            }
        }
    }

    fun start(ttlMinutes: Int = 0): Result<Unit> = runCatching {
        stop()
        val p = rootAuthManager.startInteractiveRootShell(ttlMinutes)
        proc = p
        val myWriter = OrderedHostShellWriter(p.outputStream, scope)
        writer = myWriter
        _running.value = true
        _output.tryEmit("\u001B[31m[DSHN HOST ROOT SHELL (uid=0)]\u001B[0m Connected via su.\r\n")

        stdoutJob = scope.launch(Dispatchers.IO) {
            try {
                val buf = ByteArray(2048)
                var prevCr = false
                while (true) {
                    val n = p.inputStream.read(buf)
                    if (n < 0) break
                    if (n > 0) {
                        val (normalized, endedCr) = normalizeLfToCrLf(String(buf, 0, n, Charsets.UTF_8), prevCr)
                        prevCr = endedCr
                        _output.tryEmit(normalized)
                    }
                }
            } catch (_: Exception) {
            } finally {
                // Close writer when the root shell exits naturally so its consumer coroutine and stdin FD never leak.
                myWriter.close()
                if (writer === myWriter) writer = null
                if (proc === p) proc = null
                _running.value = false
                _output.tryEmit("\r\n\u001B[33m[host root shell exited]\u001B[0m\r\n")
            }
        }

        stderrJob = scope.launch(Dispatchers.IO) {
            runCatching {
                val buf = ByteArray(2048)
                var prevCr = false
                while (true) {
                    val n = p.errorStream.read(buf)
                    if (n < 0) break
                    if (n > 0) {
                        val (normalized, endedCr) = normalizeLfToCrLf(String(buf, 0, n, Charsets.UTF_8), prevCr)
                        prevCr = endedCr
                        _output.tryEmit("\u001B[33m$normalized\u001B[0m")
                    }
                }
            }
        }

        // Probe identity immediately so the user sees uid=0 confirmation
        writeInput("id\n", echo = false)
    }

    fun writeInput(text: String, echo: Boolean = true) {
        if (!_running.value) return
        val w = writer ?: return
        // Echo is emitted synchronously (call order == emit order); the actual byte write is
        // queued on the ordered writer below so concurrent/fast calls can never have their
        // writes to the shell's stdin interleaved out of order.
        if (echo) {
            val echoed = formatLocalEcho(text)
            if (echoed.isNotEmpty()) _output.tryEmit(echoed)
        }
        w.send(text)
    }

    fun stop() {
        stdoutJob?.cancel()
        stdoutJob = null
        stderrJob?.cancel()
        stderrJob = null
        val prevWriter = writer
        writer = null
        val prevProc = proc
        proc = null
        _running.value = false
        // Route exit through the ordered writer and give su a brief window on Dispatchers.IO to
        // exit cleanly before destroyForcibly(), never blocking the caller (main) thread.
        prevWriter?.let { w ->
            w.send("exit\n")
            w.close()
        }
        if (prevProc != null) {
            scope.launch(Dispatchers.IO) {
                if (prevWriter != null) delay(120L)
                runCatching { prevProc.destroyForcibly() }
            }
        }
    }

    companion object {
        /**
         * Non-PTY pipes emit bare LF (`\n`) without CR (`\r`), which causes VT100 buffers to
         * step down without returning to column 0 (staircase drift). Normalize bare LF to CRLF
         * while preserving existing CRLF pairs across chunk boundaries.
         */
        fun normalizeLfToCrLf(text: String, prevEndedWithCr: Boolean = false): Pair<String, Boolean> {
            if (text.isEmpty()) return "" to prevEndedWithCr
            val sb = StringBuilder(text.length + 16)
            var lastWasCr = prevEndedWithCr
            for (ch in text) {
                if (ch == '\n' && !lastWasCr) {
                    sb.append("\r\n")
                } else {
                    sb.append(ch)
                }
                lastWasCr = (ch == '\r')
            }
            return sb.toString() to lastWasCr
        }

        fun formatLocalEcho(text: String): String = when {
            text == "\u0003" -> "^C\r\n"
            text == "\u0004" -> "^D\r\n"
            text == "\u007F" -> "\b \b"
            text.endsWith("\n") || text.endsWith("\r") -> {
                val body = text.trimEnd('\r', '\n')
                val (norm, _) = normalizeLfToCrLf(body)
                "# $norm\r\n"
            }
            else -> normalizeLfToCrLf(text).first
        }
    }
}

/**
 * Serializes writes to the root shell process's stdin [OutputStream] through a single
 * long-lived consumer coroutine (backed by an unlimited [Channel]) so concurrent producers -
 * fast typing, a pasted/batched command string, several [HostRootShellSession.writeInput]
 * calls queued in quick succession - can never have their writes interleaved out of order by
 * the `Dispatchers.IO` thread pool picking up independently-launched coroutines in an
 * unspecified order.
 */
internal class OrderedHostShellWriter(
    private val outputStream: OutputStream,
    scope: CoroutineScope
) {
    private val channel = Channel<ByteArray>(Channel.UNLIMITED)

    init {
        scope.launch(Dispatchers.IO) {
            try {
                for (bytes in channel) {
                    runCatching {
                        synchronized(outputStream) {
                            outputStream.write(bytes)
                            outputStream.flush()
                        }
                    }
                }
            } finally {
                runCatching { outputStream.close() }
            }
        }
    }

    fun send(bytes: ByteArray) {
        channel.trySend(bytes)
    }

    fun send(text: String) = send(text.toByteArray(Charsets.UTF_8))

    /** Stops accepting new writes; already-queued writes still drain (in order) and the
     * underlying stream is closed once draining finishes - never blocks the caller. */
    fun close() {
        channel.close()
    }
}
