package dev.dshn.app.bridge

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL

class DeviceBridgeHttpTransportTest {

    private fun startTransport(descriptor: File): Pair<CoroutineScope, DeviceBridgeHttpTransport> {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val transport = DeviceBridgeHttpTransport(
            scope = scope,
            descriptorFile = descriptor
        ) { method, _ ->
            when (method) {
                "initialize" -> buildJsonObject { put("protocolVersion", "2024-11-05") }
                "ping" -> buildJsonObject {}
                else -> throw UnknownMcpMethodException(method)
            }
        }
        transport.start()
        return scope to transport
    }

    private fun httpRequest(
        url: String,
        method: String,
        token: String?,
        body: String? = null
    ): Pair<Int, String> {
        val conn = (URL(url).openConnection(Proxy.NO_PROXY) as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 2_000
            readTimeout = 2_000
            if (token != null) setRequestProperty("Authorization", "Bearer $token")
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json, text/event-stream")
                outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
        }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
        conn.disconnect()
        return code to text
    }

    @Test
    fun streamableHttpHandlesAuthInitializeNotificationUnknownMethodAndTeardown() {
        val tmpDir = File(System.getProperty("java.io.tmpdir"), "dshn-mcp-http-test-${System.nanoTime()}").apply { mkdirs() }
        val descriptor = File(tmpDir, DeviceBridgeHttpTransport.DESCRIPTOR_FILE_NAME)
        val (scope, transport) = startTransport(descriptor)
        try {
            val url = transport.endpointUrl
            assertNotNull(url)
            assertTrue(url!!.startsWith("http://127.0.0.1:"))
            assertTrue(descriptor.isFile)
            assertEquals(64, transport.bearerToken.length)

            // 1. Missing or wrong token rejected with 401
            assertEquals(401, httpRequest(url, "POST", token = null, body = "{}").first)
            assertEquals(401, httpRequest(url, "POST", token = "wrong-token", body = "{}").first)

            // 2. initialize returns 200 JSON-RPC result
            val (initCode, initBody) = httpRequest(
                url,
                "POST",
                transport.bearerToken,
                """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}"""
            )
            assertEquals(200, initCode)
            val initObj = Json.parseToJsonElement(initBody).jsonObject
            assertEquals("2024-11-05", initObj["result"]!!.jsonObject["protocolVersion"]!!.jsonPrimitive.content)

            // 3. Notification returns 202 Accepted
            val (notifCode, _) = httpRequest(
                url,
                "POST",
                transport.bearerToken,
                """{"jsonrpc":"2.0","method":"notifications/initialized"}"""
            )
            assertEquals(202, notifCode)

            // 4. Unknown method (e.g. MCP v2 server/discover) returns JSON-RPC -32601 Method not found
            val (discCode, discBody) = httpRequest(
                url,
                "POST",
                transport.bearerToken,
                """{"jsonrpc":"2.0","id":2,"method":"server/discover","params":{}}"""
            )
            assertEquals(200, discCode)
            val discErr = Json.parseToJsonElement(discBody).jsonObject["error"]!!.jsonObject
            assertEquals(-32601, discErr["code"]!!.jsonPrimitive.int)

            // 5. GET returns 405 (no standalone SSE stream), DELETE returns 204
            assertEquals(405, httpRequest(url, "GET", transport.bearerToken).first)
            assertEquals(204, httpRequest(url, "DELETE", transport.bearerToken).first)
        } finally {
            transport.stop()
            scope.cancel()
            assertFalse(descriptor.exists())
            tmpDir.deleteRecursively()
        }
    }
}
