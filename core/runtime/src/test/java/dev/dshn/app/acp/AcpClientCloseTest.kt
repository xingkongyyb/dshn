package dev.dshn.app.acp

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream

class AcpClientCloseTest {

    @Test
    fun closeDoesNotDeadlockWhileReaderBlockedOnPipe() {
        val pipeOut = PipedOutputStream()
        val pipeIn = PipedInputStream(pipeOut)
        val clientOut = ByteArrayOutputStream()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        val client = AcpClient(
            input = pipeIn,
            output = clientOut,
            scope = scope,
            onPermissionRequest = { PermissionOutcome("", cancelled = true) }
        )

        // Let reader enter blocking reader.readLine()
        Thread.sleep(80)

        val t0 = System.currentTimeMillis()
        client.close()
        val elapsed = System.currentTimeMillis() - t0

        runCatching { pipeOut.close() }
        scope.cancel()

        assertTrue("AcpClient.close() must return immediately without BufferedReader.lock deadlock (took ${elapsed}ms)", elapsed < 1_000L)
        assertTrue(client.isClosed)
    }
}
