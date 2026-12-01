package dev.dshn.app.runtime

import android.os.ParcelFileDescriptor
import android.util.Base64
import android.util.Log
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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.io.OutputStream

/**
 * Interactive PTY session inside the bxroot Ubuntu container with isolated `DSH_HOME=/root/.dsh-terminal`.
 *
 * Prefers the Rust native POSIX PTY (`DshnNativeCore.ptyOpen`, spawning `libbxroot.so ... /bin/bash -il`
 * directly on `/dev/ptmx` without a secondary Node 24 wrapper process — saving ~29 MB PSS and 8 threads).
 * Automatically falls back to `/opt/dshn/dshn-pty-runner.mjs` (`node-pty`) if native PTY is unavailable.
 */
class TerminalPtySession(
    private val launcher: ContainerLauncher,
    private val scope: CoroutineScope
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private var proc: Process? = null
    private var nativePfd: ParcelFileDescriptor? = null
    private var nativeChildPid: Int = -1
    private var readJob: Job? = null
    private var waitJob: Job? = null
    private var writer: OrderedPtyWriter? = null

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    private val _output = MutableSharedFlow<String>(extraBufferCapacity = 256)
    val output: SharedFlow<String> = _output

    private val _exitCode = MutableStateFlow<Int?>(null)
    val exitCode: StateFlow<Int?> = _exitCode.asStateFlow()

    fun start(cols: Int = 80, rows: Int = 24, cwd: String = "/root") {
        stop()
        _exitCode.value = null
        // Mirror dshn-pty-runner.mjs: isolate terminal DSH_HOME from ACP sessions.
        runCatching { File(launcher.rootfs, "root/.dsh-terminal").mkdirs() }

        if (DshnNativeCore.isAvailable) {
            val started = runCatching { startNativePty(cols, rows, cwd) }
                .onFailure { err ->
                    Log.w(TAG, "Native POSIX PTY failed, falling back to dshn-pty-runner.mjs: ${err.message}")
                }
                .getOrDefault(false)
            if (started) return
        }
        startNodePtyFallback(cols, rows, cwd)
    }

    private fun startNativePty(cols: Int, rows: Int, cwd: String): Boolean {
        val shellBin = if (File(launcher.rootfs, "bin/bash").exists()) "/bin/bash" else "/bin/sh"
        val shellArg = if (shellBin.endsWith("/bash")) "-il" else "-i"
        val resolvedCwd = resolveContainerCwd(cwd)

        val (argv, envMap) = launcher.prepareDirectExecSpec(
            shellBin,
            shellArg,
            cwd = resolvedCwd,
            extraEnv = mapOf(
                "DSHN_TERMINAL_DSH_HOME" to "/root/.dsh-terminal",
                "DSH_HOME" to "/root/.dsh-terminal",
                "COLORTERM" to "truecolor"
            )
        )
        val envp = envMap.entries.map { (k, v) -> "$k=$v" }.toTypedArray()
        val handle = DshnNativeCore.ptyOpen(argv.toTypedArray(), envp, cols, rows)
        val pfd = ParcelFileDescriptor.adoptFd(handle.masterFd)
        nativePfd = pfd
        nativeChildPid = handle.childPid

        val fos = FileOutputStream(pfd.fileDescriptor)
        val myWriter = OrderedPtyWriter(fos, scope, closeStreamOnExit = false)
        writer = myWriter
        _running.value = true

        // Reap child process in background so exit code is captured and no zombie ever lingers.
        val childPid = handle.childPid
        waitJob = scope.launch(Dispatchers.IO) {
            val code = DshnNativeCore.ptyWaitPid(childPid)
            if (nativeChildPid == childPid) {
                if (code >= 0) _exitCode.value = code
                _running.value = false
            }
        }

        // Stream raw UTF-8 directly from PTY master fd (InputStreamReader preserves split multi-byte UTF-8).
        readJob = scope.launch(Dispatchers.IO) {
            try {
                val reader = InputStreamReader(FileInputStream(pfd.fileDescriptor), Charsets.UTF_8)
                val buf = CharArray(4096)
                while (true) {
                    val n = reader.read(buf)
                    if (n <= 0) break
                    val chunk = String(buf, 0, n)
                    // Filter bxroot startup selftest diagnostics if emitted on tty stderr.
                    if (!chunk.contains("selftest")) {
                        _output.tryEmit(chunk)
                    } else {
                        val cleaned = chunk.lineSequence()
                            .filterNot { it.contains("selftest") }
                            .joinToString("\n")
                        if (cleaned.isNotEmpty()) _output.tryEmit(cleaned)
                    }
                }
            } catch (_: Exception) {
            } finally {
                myWriter.close()
                if (writer === myWriter) writer = null
                if (nativePfd === pfd) {
                    nativePfd = null
                    runCatching { pfd.close() }
                }
                if (nativeChildPid == childPid) {
                    nativeChildPid = -1
                }
                _running.value = false
            }
        }
        return true
    }

    private fun resolveContainerCwd(cwd: String): String {
        val cleaned = cwd.trim()
        if (cleaned.isEmpty() || !cleaned.startsWith("/")) return "/root"
        val hostDir = File(launcher.rootfs, cleaned.removePrefix("/"))
        return if (hostDir.isDirectory) cleaned else "/root"
    }

    private fun startNodePtyFallback(cols: Int, rows: Int, cwd: String) {
        val p = launcher.start(
            "/opt/node24/bin/node",
            "/opt/dshn/dshn-pty-runner.mjs",
            "--cols", cols.toString(),
            "--rows", rows.toString(),
            "--cwd", cwd,
            extraEnv = mapOf(
                "DSHN_TERMINAL_DSH_HOME" to "/root/.dsh-terminal",
                "DSH_HOME" to "/root/.dsh-terminal"
            )
        )
        proc = p
        val myWriter = OrderedPtyWriter(p.outputStream, scope)
        writer = myWriter
        _running.value = true

        // Drain stderr continuously
        scope.launch(Dispatchers.IO) {
            runCatching {
                p.errorStream.bufferedReader(Charsets.UTF_8).forEachLine { line ->
                    if (!line.contains("selftest")) {
                        _output.tryEmit("\u001B[33m[stderr] $line\u001B[0m\r\n")
                    }
                }
            }
        }

        readJob = scope.launch(Dispatchers.IO) {
            try {
                BufferedReader(InputStreamReader(p.inputStream, Charsets.UTF_8)).forEachLine { line ->
                    if (line.isBlank()) return@forEachLine
                    val frame = runCatching { json.parseToJsonElement(line).jsonObject }.getOrNull()
                    if (frame == null) {
                        _output.tryEmit(line + "\r\n")
                        return@forEachLine
                    }
                    when (frame["type"]?.jsonPrimitive?.contentOrNull) {
                        "data" -> {
                            val b64 = frame["b64"]?.jsonPrimitive?.contentOrNull ?: return@forEachLine
                            val bytes = Base64.decode(b64, Base64.DEFAULT)
                            _output.tryEmit(String(bytes, Charsets.UTF_8))
                        }
                        "exit" -> {
                            val code = frame["code"]?.jsonPrimitive?.intOrNull ?: 0
                            _exitCode.value = code
                            _running.value = false
                        }
                        "error" -> {
                            val msg = frame["message"]?.jsonPrimitive?.contentOrNull ?: "PTY error"
                            _output.tryEmit("\r\n\u001B[31m[pty error] $msg\u001B[0m\r\n")
                        }
                    }
                }
            } catch (_: Exception) {
            } finally {
                // Close writer when the shell exits naturally so its consumer coroutine and stdin FD never leak.
                myWriter.close()
                if (writer === myWriter) writer = null
                if (proc === p) proc = null
                _running.value = false
            }
        }
    }

    fun writeInput(text: String) {
        if (!_running.value) return
        if (nativePfd != null) {
            writer?.send(text)
            return
        }
        val b64 = Base64.encodeToString(text.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        sendControl(buildJsonObject {
            put("type", "input")
            put("b64", b64)
        }.toString())
    }

    fun resize(cols: Int, rows: Int) {
        if (!_running.value) return
        val pfd = nativePfd
        if (pfd != null) {
            runCatching { DshnNativeCore.ptyResize(pfd.fd, cols, rows) }
            return
        }
        sendControl(buildJsonObject {
            put("type", "resize")
            put("cols", cols)
            put("rows", rows)
        }.toString())
    }

    private fun sendControl(line: String) {
        writer?.send(line + "\n")
    }

    fun stop() {
        readJob?.cancel()
        readJob = null
        val prevWriter = writer
        writer = null
        val prevPfd = nativePfd
        nativePfd = null
        val prevPid = nativeChildPid
        nativeChildPid = -1
        val prevProc = proc
        proc = null
        _running.value = false

        if (prevPfd != null || prevPid > 0) {
            prevWriter?.close()
            if (prevPid > 0) {
                // SIGHUP notifies interactive shell cleanly; escalate to SIGKILL after brief grace window on IO.
                DshnNativeCore.ptyKill(prevPid, SIGNAL_HUP)
                scope.launch(Dispatchers.IO) {
                    delay(120L)
                    DshnNativeCore.ptyKill(prevPid, SIGNAL_KILL)
                }
            }
            if (prevPfd != null) {
                runCatching { prevPfd.close() }
            }
        }

        if (prevProc != null) {
            // Route the kill frame through the ordered writer and give the runner a brief window on
            // Dispatchers.IO to clean up its PTY child before forcing process exit, never blocking Main.
            prevWriter?.let { w ->
                w.send("{\"type\":\"kill\"}\n")
                w.close()
            }
            scope.launch(Dispatchers.IO) {
                if (prevWriter != null) delay(120L)
                runCatching { prevProc.destroyForcibly() }
            }
        }
        waitJob = null
    }

    companion object {
        private const val TAG = "DSHN-TerminalPty"
        private const val SIGNAL_HUP = 1
        private const val SIGNAL_KILL = 9
    }
}

/**
 * Serializes writes to a child process's stdin [OutputStream] through a single long-lived
 * consumer coroutine (backed by an unlimited [Channel]) so concurrent producers - fast typing,
 * a pasted/batched string, several control frames queued in quick succession - can never have
 * their writes interleaved out of order by the `Dispatchers.IO` thread pool picking up
 * independently-launched coroutines in an unspecified order.
 */
internal class OrderedPtyWriter(
    private val outputStream: OutputStream,
    scope: CoroutineScope,
    private val closeStreamOnExit: Boolean = true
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
                if (closeStreamOnExit) {
                    runCatching { outputStream.close() }
                }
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
