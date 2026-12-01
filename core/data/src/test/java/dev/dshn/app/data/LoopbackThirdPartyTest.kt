package dev.dshn.app.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicBoolean

class LoopbackThirdPartyTest {

    @Test
    fun isLoopbackHostMatchesLocalLoopbackAndRejectsRemoteHosts() {
        assertTrue(isLoopbackHost("127.0.0.1"))
        assertTrue(isLoopbackHost("127.0.1.1"))
        assertTrue(isLoopbackHost("localhost"))
        assertTrue(isLoopbackHost("api.localhost"))
        assertTrue(isLoopbackHost("::1"))
        assertTrue(isLoopbackHost("[::1]"))
        assertTrue(isLoopbackHost("0:0:0:0:0:0:0:1"))

        assertFalse(isLoopbackHost(null))
        assertFalse(isLoopbackHost(""))
        assertFalse(isLoopbackHost("api.openai.com"))
        assertFalse(isLoopbackHost("192.168.1.10"))
        assertFalse(isLoopbackHost("127.0.0.1.evil.com"))
        assertFalse(isLoopbackHost("127.999.0.1"))
    }

    @Test
    fun normalizeOpenAiBaseUrlAutoPrefixesHttpOnlyForBareLoopback() {
        assertEquals("http://127.0.0.1:3425/v1", normalizeOpenAiBaseUrl("127.0.0.1:3425/v1"))
        assertEquals("http://localhost:11434/v1", normalizeOpenAiBaseUrl("localhost:11434/v1/chat/completions"))
        assertEquals("http://[::1]:8080/v1", normalizeOpenAiBaseUrl("[::1]:8080/v1/models"))
        assertEquals("http://127.0.0.1:3425/v1", normalizeOpenAiBaseUrl("http://127.0.0.1:3425/v1/"))
        assertEquals("https://127.0.0.1:3425/v1", normalizeOpenAiBaseUrl("https://127.0.0.1:3425/v1"))
        // Non-loopback bare hosts are NOT auto-downgraded to http://
        assertEquals("api.openai.com/v1", normalizeOpenAiBaseUrl("api.openai.com/v1"))
    }

    @Test
    fun loopbackHttpFallbackUrlOnlyDowngradesHttpsLoopback() {
        assertEquals("http://127.0.0.1:3425/v1", loopbackHttpFallbackUrl("https://127.0.0.1:3425/v1"))
        assertEquals("http://localhost:8080/v1", loopbackHttpFallbackUrl("https://localhost:8080/v1"))
        assertNull(loopbackHttpFallbackUrl("http://127.0.0.1:3425/v1"))
        assertNull(loopbackHttpFallbackUrl("https://api.openai.com/v1"))
    }

    @Test
    fun keylessLoopbackProviderIsActiveAndReceivesPlaceholderCredentialInContainerSync() {
        val localProvider = ThirdPartyProviderConfig(
            id = "dshn-tp-magpie",
            displayName = "magpie",
            baseUrl = "http://127.0.0.1:3425/v1",
            enabled = true,
            models = listOf(ThirdPartyModelEntry(id = "local-model", enabled = true))
        )
        val remoteNoKey = ThirdPartyProviderConfig(
            id = "dshn-tp-remote",
            displayName = "remote",
            baseUrl = "https://api.example.com/v1",
            enabled = true,
            models = listOf(ThirdPartyModelEntry(id = "gpt-4o", enabled = true))
        )

        val active = DshContainerConfigSync.activeThirdPartyProviders(
            listOf(localProvider, remoteNoKey),
            emptyMap()
        )
        assertEquals(listOf("dshn-tp-magpie"), active.map { it.id })

        val credsYaml = DshContainerConfigSync.renderCredentialsYaml(
            grant = null,
            deviceId = null,
            providers = listOf(localProvider, remoteNoKey),
            thirdPartyApiKeys = emptyMap()
        )
        assertTrue(credsYaml.contains("DSHN_TP_MAGPIE_API_KEY: \"dshn-local\""))
        assertFalse(credsYaml.contains("DSHN_TP_REMOTE_API_KEY"))

        val envVars = DshContainerConfigSync.buildThirdPartyEnvVars(
            listOf(localProvider, remoteNoKey),
            emptyMap()
        )
        assertEquals("dshn-local", envVars["DSHN_TP_MAGPIE_API_KEY"])
        assertNull(envVars["DSHN_TP_REMOTE_API_KEY"])

        // Explicit user key takes precedence over placeholder even on loopback
        val explicitEnv = DshContainerConfigSync.buildThirdPartyEnvVars(
            listOf(localProvider),
            mapOf("dshn-tp-magpie" to "sk-my-local-key")
        )
        assertEquals("sk-my-local-key", explicitEnv["DSHN_TP_MAGPIE_API_KEY"])
    }

    @Test
    fun fetchModelsAndTesterHandshakePlainHttpLoopbackIncludingAccidentalHttpsFallback() = runBlocking {
        val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val running = AtomicBoolean(true)
        val serverThread = Thread {
            while (running.get()) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                Thread {
                    sock.use { s ->
                        s.soTimeout = 3000
                        val inp = s.getInputStream()
                        val buf = ByteArray(4096)
                        val n = runCatching { inp.read(buf) }.getOrDefault(-1)
                        if (n <= 0) return@use
                        val out = s.getOutputStream()
                        // If a TLS ClientHello (0x16 0x03) hits this plain-HTTP loopback server,
                        // reply with plain HTTP 400 (mirroring real servers that trigger SSLException).
                        if (buf[0].toInt() == 0x16) {
                            out.write("HTTP/1.1 400 Bad Request\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
                            out.flush()
                            return@use
                        }
                        val reqHead = String(buf, 0, n, Charsets.UTF_8)
                        val body = when {
                            reqHead.startsWith("GET /v1/models") ->
                                """{"object":"list","data":[{"id":"magpie-chat","object":"model"}]}"""
                            reqHead.startsWith("POST /v1/chat/completions") ->
                                """{"id":"chatcmpl-local","choices":[{"index":0,"message":{"role":"assistant","content":"OK"},"finish_reason":"stop"}]}"""
                            else -> """{"error":"not found"}"""
                        }
                        val statusLine = if (body.contains("\"error\"")) "HTTP/1.1 404 Not Found" else "HTTP/1.1 200 OK"
                        val bodyBytes = body.toByteArray(Charsets.UTF_8)
                        val resp = "$statusLine\r\nContent-Type: application/json\r\nContent-Length: ${bodyBytes.size}\r\nConnection: close\r\n\r\n"
                        out.write(resp.toByteArray(Charsets.US_ASCII))
                        out.write(bodyBytes)
                        out.flush()
                    }
                }.start()
            }
        }
        serverThread.isDaemon = true
        serverThread.start()
        try {
            val port = server.localPort

            // 1. Direct plain HTTP loopback (without API key)
            val direct = ThirdPartyModelFetcher.fetchModelsWithResolvedBaseUrl("http://127.0.0.1:$port/v1", null)
            assertTrue("expected direct loopback fetch success: $direct", direct.isSuccess)
            assertEquals(listOf("magpie-chat"), direct.getOrThrow().first.map { it.id })
            assertEquals("http://127.0.0.1:$port/v1", direct.getOrThrow().second)

            // 2. Accidental https://127.0.0.1:<port>/v1 against plain HTTP server -> auto-falls back to http://
            val fallback = ThirdPartyModelFetcher.fetchModelsWithResolvedBaseUrl("https://127.0.0.1:$port/v1", "test-key")
            assertTrue("expected https->http loopback fallback success: $fallback", fallback.isSuccess)
            assertEquals(listOf("magpie-chat"), fallback.getOrThrow().first.map { it.id })
            assertEquals("http://127.0.0.1:$port/v1", fallback.getOrThrow().second)

            // 3. ModelConfigTester against https://127.0.0.1:<port>/v1 with blank key -> resolves to http:// and passes
            val report = ModelConfigTester.testOpenAiCompatibleModel(
                targetLabel = "magpie",
                baseUrl = "https://127.0.0.1:$port/v1",
                apiKey = "",
                model = ThirdPartyModelEntry(id = "magpie-chat", enabled = true),
                testTools = false,
                testVision = false,
                testAudio = false
            )
            assertEquals("http://127.0.0.1:$port/v1", report.baseUrl)
            assertTrue("expected connectivity PASS: ${report.checks}", report.checks.any { it.id == "connectivity" && it.status == ModelCheckStatus.PASS })
            assertTrue("expected chat PASS: ${report.checks}", report.checks.any { it.id == "chat" && it.status == ModelCheckStatus.PASS })
        } finally {
            running.set(false)
            runCatching { server.close() }
        }
    }
}
