package dev.dshn.app.bridge

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * Same ordering regression guard as `OrderedPtyWriterTest` in `core:runtime`, for
 * [HostRootShellSession]'s stdin transport: before this fix every `writeInput()` call spawned
 * its own `scope.launch(Dispatchers.IO)`, so fast/batched writes could reach the shell's stdin
 * out of call order.
 */
class OrderedHostShellWriterTest {

    @Test
    fun manyFastSequentialWritesAreFlushedInExactCallOrder() {
        val out = ByteArrayOutputStream()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val writer = OrderedHostShellWriter(out, scope)
        try {
            val expected = StringBuilder()
            for (i in 0 until 50) {
                val ch = ('a' + (i % 26)).toString()
                writer.send(ch)
                expected.append(ch)
            }
            writer.close()
            val deadline = System.currentTimeMillis() + 2000
            while (out.size() < expected.length && System.currentTimeMillis() < deadline) {
                Thread.sleep(5)
            }
            assertEquals(expected.toString(), out.toString(Charsets.UTF_8.name()))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun exitCommandSentOnStopDrainsAfterPriorWrites() {
        val out = ByteArrayOutputStream()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val writer = OrderedHostShellWriter(out, scope)
        try {
            writer.send("uname -a\n")
            writer.send("exit\n")
            writer.close()
            val expected = "uname -a\nexit\n"
            val deadline = System.currentTimeMillis() + 2000
            while (out.size() < expected.length && System.currentTimeMillis() < deadline) {
                Thread.sleep(5)
            }
            assertEquals(expected, out.toString(Charsets.UTF_8.name()))
        } finally {
            scope.cancel()
        }
    }
}
