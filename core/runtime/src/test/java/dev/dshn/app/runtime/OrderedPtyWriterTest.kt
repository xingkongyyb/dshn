package dev.dshn.app.runtime

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * Regression coverage for the P1-8 ordering bug: previously every [TerminalPtySession]
 * `sendControl()`/`writeInput()` call spawned its OWN `scope.launch(Dispatchers.IO)`, so the
 * `Dispatchers.IO` thread pool was free to run those independently-launched coroutines in a
 * different order than they were called, which an echoing shell would display exactly as
 * received (e.g. "base64" -> "baase6e4"). [OrderedPtyWriter] fixes this with a single
 * long-lived consumer coroutine draining an ordered channel.
 */
class OrderedPtyWriterTest {

    @Test
    fun manyFastSequentialWritesAreFlushedInExactCallOrder() {
        val out = ByteArrayOutputStream()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val writer = OrderedPtyWriter(out, scope)
        try {
            // Simulate 50 single-character "fast typing" writes, each one its own call - exactly
            // the shape that used to reorder when each call got its own launched coroutine.
            val expected = StringBuilder()
            for (i in 0 until 50) {
                val ch = ('a' + (i % 26)).toString()
                writer.send(ch)
                expected.append(ch)
            }
            writer.close()
            awaitDrained(out, expected.length)
            assertEquals(expected.toString(), out.toString(Charsets.UTF_8.name()))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun batchedWriteAndControlFramesDrainInOrder() {
        val out = ByteArrayOutputStream()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val writer = OrderedPtyWriter(out, scope)
        try {
            val lines = listOf(
                "{\"type\":\"input\",\"b64\":\"AAA=\"}\n",
                "{\"type\":\"resize\",\"cols\":80,\"rows\":24}\n",
                "{\"type\":\"input\",\"b64\":\"BBB=\"}\n",
                "{\"type\":\"kill\"}\n"
            )
            for (line in lines) writer.send(line)
            writer.close()
            val expected = lines.joinToString("")
            awaitDrained(out, expected.length)
            assertEquals(expected, out.toString(Charsets.UTF_8.name()))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun closeDrainsAlreadyQueuedWritesAndClosesTheStream() {
        val out = object : ByteArrayOutputStream() {
            @Volatile var closed = false
            override fun close() {
                closed = true
                super.close()
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val writer = OrderedPtyWriter(out, scope)
        try {
            writer.send("hello")
            writer.close()
            val deadline = System.currentTimeMillis() + 2000
            while (!out.closed && System.currentTimeMillis() < deadline) Thread.sleep(5)
            assertTrue("underlying stream should be closed once the writer drains", out.closed)
            assertEquals("hello", out.toString(Charsets.UTF_8.name()))
        } finally {
            scope.cancel()
        }
    }

    private fun awaitDrained(out: ByteArrayOutputStream, expectedSize: Int) {
        val deadline = System.currentTimeMillis() + 2000
        while (out.size() < expectedSize && System.currentTimeMillis() < deadline) {
            Thread.sleep(5)
        }
    }
}
