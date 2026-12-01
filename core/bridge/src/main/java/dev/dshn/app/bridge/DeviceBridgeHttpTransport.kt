package dev.dshn.app.bridge

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale

internal class UnknownMcpMethodException(method: String) :
    IllegalArgumentException("Unsupported MCP method: $method")

/**
 * Loopback-only Streamable HTTP transport for [DeviceBridgeMcpServer].
 *
 * Binds strictly to `127.0.0.1:0` with a per-start 256-bit cryptographically random Bearer token
 * persisted in an owner-only (`0600`) descriptor file (`filesDir/bridge/device-mcp-http.json`).
 *
 * Allows DSH's `@deepseek-ai/dsh-acp` (`mcpCapabilities.http == true`) to connect directly via
 * MCP Streamable HTTP without spawning a per-session `dshn-mcp-relay` subprocess inside bxroot.
 */
internal class DeviceBridgeHttpTransport(
    private val scope: CoroutineScope,
    private val descriptorFile: File?,
    private val dispatchRpc: suspend (method: String, params: JsonObject) -> JsonObject
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val secureRandom = SecureRandom()

    @Volatile
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null

    @Volatile
    var boundPort: Int = 0
        private set

    @Volatile
    var bearerToken: String = ""
        private set

    val endpointUrl: String?
        get() = boundPort.takeIf { it > 0 }?.let { "http://127.0.0.1:$it$MCP_PATH" }

    fun start() {
        if (acceptJob?.isActive == true && serverSocket?.isClosed == false) return
        val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        val server = ServerSocket(0, 16, loopback)
        val token = generateTokenHex()
        serverSocket = server
        boundPort = server.localPort
        bearerToken = token
        writeDescriptor(server.localPort, token)

        acceptJob = scope.launch(Dispatchers.IO) {
            try {
                while (isActive && !server.isClosed) {
                    val client = server.accept()
                    launch(Dispatchers.IO) { handleConnection(client, token) }
                }
            } catch (_: Exception) {
            } finally {
                runCatching { server.close() }
                if (serverSocket === server) {
                    serverSocket = null
                    boundPort = 0
                }
            }
        }
    }

    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        boundPort = 0
        bearerToken = ""
        descriptorFile?.let { runCatching { if (it.exists()) it.delete() } }
    }

    private fun writeDescriptor(port: Int, token: String) {
        val target = descriptorFile ?: return
        runCatching {
            target.parentFile?.let { dir ->
                if (!dir.exists()) dir.mkdirs()
                dir.setReadable(false, false); dir.setReadable(true, true)
                dir.setWritable(false, false); dir.setWritable(true, true)
                dir.setExecutable(false, false); dir.setExecutable(true, true)
            }
            val payload = buildJsonObject {
                put("url", "http://127.0.0.1:$port$MCP_PATH")
                put("port", port)
                put("token", token)
            }.toString()
            val tmp = File(target.parentFile, "${target.name}.tmp")
            tmp.writeText(payload, Charsets.UTF_8)
            tmp.setReadable(false, false); tmp.setReadable(true, true)
            tmp.setWritable(false, false); tmp.setWritable(true, true)
            if (!tmp.renameTo(target)) {
                target.writeText(payload, Charsets.UTF_8)
                runCatching { tmp.delete() }
            }
            target.setReadable(false, false); target.setReadable(true, true)
            target.setWritable(false, false); target.setWritable(true, true)
        }
    }

    private suspend fun handleConnection(socket: Socket, expectedToken: String) {
        socket.use { sock ->
            runCatching {
                sock.soTimeout = HEADER_READ_TIMEOUT_MS
                val input = BufferedInputStream(sock.getInputStream())
                val out = sock.getOutputStream()

                val requestLine = readAsciiLine(input) ?: return
                val parts = requestLine.split(' ')
                if (parts.size < 2) {
                    writeHttp(out, 400, "Bad Request", "text/plain; charset=utf-8", "Bad Request".toByteArray())
                    return
                }
                val method = parts[0].uppercase(Locale.US)
                val rawTarget = parts[1].substringBefore('?')

                val headers = LinkedHashMap<String, String>()
                var headerCount = 0
                while (true) {
                    val line = readAsciiLine(input) ?: return
                    if (line.isEmpty()) break
                    headerCount++
                    if (headerCount > MAX_HEADER_COUNT) {
                        writeHttp(out, 431, "Request Header Fields Too Large", "text/plain; charset=utf-8", ByteArray(0))
                        return
                    }
                    val colon = line.indexOf(':')
                    if (colon > 0) {
                        val name = line.substring(0, colon).trim().lowercase(Locale.US)
                        val value = line.substring(colon + 1).trim()
                        headers[name] = value
                    }
                }

                if (rawTarget != MCP_PATH) {
                    writeHttp(out, 404, "Not Found", "text/plain; charset=utf-8", "Not Found".toByteArray())
                    return
                }

                if (!isAuthorized(headers["authorization"], expectedToken)) {
                    writeHttp(
                        out,
                        401,
                        "Unauthorized",
                        "text/plain; charset=utf-8",
                        "Unauthorized".toByteArray(),
                        extraHeaders = mapOf("WWW-Authenticate" to "Bearer realm=\"dshn-device-bridge\"")
                    )
                    return
                }

                when (method) {
                    "GET" -> {
                        // Per MCP Streamable HTTP spec, 405 cleanly tells the client no standalone SSE stream is offered.
                        writeHttp(
                            out,
                            405,
                            "Method Not Allowed",
                            "text/plain; charset=utf-8",
                            ByteArray(0),
                            extraHeaders = mapOf("Allow" to "POST, DELETE")
                        )
                        return
                    }
                    "DELETE" -> {
                        writeHttp(out, 204, "No Content", null, ByteArray(0))
                        return
                    }
                    "POST" -> {
                        val bodyBytes = readHttpBody(input, headers)
                        if (bodyBytes == null) {
                            writeHttp(out, 413, "Payload Too Large", "text/plain; charset=utf-8", ByteArray(0))
                            return
                        }
                        // Clear read timeout while dispatching tools/call because interactive user
                        // confirmation dialogs can legitimately wait longer than HEADER_READ_TIMEOUT_MS.
                        sock.soTimeout = 0
                        handlePostPayload(bodyBytes.toString(Charsets.UTF_8), out)
                    }
                    else -> {
                        writeHttp(
                            out,
                            405,
                            "Method Not Allowed",
                            "text/plain; charset=utf-8",
                            ByteArray(0),
                            extraHeaders = mapOf("Allow" to "POST, DELETE")
                        )
                    }
                }
            }
        }
    }

    private suspend fun handlePostPayload(body: String, out: java.io.OutputStream) {
        val element = runCatching { json.parseToJsonElement(body) }.getOrNull()
        if (element == null) {
            val err = buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", kotlinx.serialization.json.JsonNull)
                put("error", buildJsonObject {
                    put("code", -32700)
                    put("message", "Parse error")
                })
            }.toString().toByteArray(Charsets.UTF_8)
            writeHttp(out, 400, "Bad Request", "application/json; charset=utf-8", err)
            return
        }

        when (element) {
            is JsonObject -> {
                val resp = processSingleJsonRpc(element)
                if (resp == null) {
                    writeHttp(out, 202, "Accepted", null, ByteArray(0))
                } else {
                    writeHttp(
                        out,
                        200,
                        "OK",
                        "application/json; charset=utf-8",
                        resp.toString().toByteArray(Charsets.UTF_8)
                    )
                }
            }
            is JsonArray -> {
                val responses = ArrayList<JsonObject>(element.size)
                for (item in element) {
                    val obj = runCatching { item.jsonObject }.getOrNull() ?: continue
                    val resp = processSingleJsonRpc(obj)
                    if (resp != null) responses.add(resp)
                }
                if (responses.isEmpty()) {
                    writeHttp(out, 202, "Accepted", null, ByteArray(0))
                } else {
                    val arr = buildJsonArray { responses.forEach { add(it) } }
                    writeHttp(
                        out,
                        200,
                        "OK",
                        "application/json; charset=utf-8",
                        arr.toString().toByteArray(Charsets.UTF_8)
                    )
                }
            }
            else -> {
                writeHttp(out, 400, "Bad Request", "text/plain; charset=utf-8", "Invalid JSON-RPC payload".toByteArray())
            }
        }
    }

    private suspend fun processSingleJsonRpc(req: JsonObject): JsonObject? {
        val id: JsonElement? = req["id"]
        val method = req["method"]?.jsonPrimitive?.contentOrNull
        if (method.isNullOrBlank()) {
            return if (id == null) {
                null
            } else {
                buildJsonObject {
                    put("jsonrpc", "2.0")
                    put("id", id)
                    put("error", buildJsonObject {
                        put("code", -32600)
                        put("message", "Invalid Request")
                    })
                }
            }
        }
        val params = runCatching { req["params"]?.jsonObject }.getOrNull() ?: buildJsonObject {}
        if (id == null) {
            return null // JSON-RPC notification (e.g. notifications/initialized)
        }
        return try {
            val result = dispatchRpc(method, params)
            buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", id)
                put("result", result)
            }
        } catch (e: UnknownMcpMethodException) {
            buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", id)
                put("error", buildJsonObject {
                    put("code", -32601)
                    put("message", e.message ?: "Method not found")
                })
            }
        } catch (t: Throwable) {
            buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", id)
                put("error", buildJsonObject {
                    put("code", -32603)
                    put("message", t.message ?: "Device bridge error")
                })
            }
        }
    }

    private fun readHttpBody(input: InputStream, headers: Map<String, String>): ByteArray? {
        val transferEncoding = headers["transfer-encoding"].orEmpty().lowercase(Locale.US)
        if (transferEncoding.contains("chunked")) {
            val out = ByteArrayOutputStream()
            while (true) {
                val sizeLine = readAsciiLine(input) ?: break
                val hex = sizeLine.substringBefore(';').trim()
                val chunkSize = hex.toIntOrNull(16) ?: return null
                if (chunkSize == 0) {
                    // Consume trailing CRLF / trailer headers
                    while (true) {
                        val trailer = readAsciiLine(input) ?: break
                        if (trailer.isEmpty()) break
                    }
                    break
                }
                if (out.size() + chunkSize > MAX_BODY_BYTES) return null
                val chunk = readExactBytes(input, chunkSize) ?: return null
                out.write(chunk)
                readAsciiLine(input) // trailing CRLF after chunk
            }
            return out.toByteArray()
        }
        val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
        if (contentLength < 0 || contentLength > MAX_BODY_BYTES) return null
        if (contentLength == 0) return ByteArray(0)
        return readExactBytes(input, contentLength)
    }

    private fun readExactBytes(input: InputStream, length: Int): ByteArray? {
        val buf = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val n = input.read(buf, offset, length - offset)
            if (n <= 0) return null
            offset += n
        }
        return buf
    }

    private fun readAsciiLine(input: InputStream): String? {
        val out = ByteArrayOutputStream(128)
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (out.size() == 0) null else out.toString(Charsets.ISO_8859_1.name()).trimEnd('\r')
            }
            if (b == '\n'.code) {
                return out.toString(Charsets.ISO_8859_1.name()).trimEnd('\r')
            }
            if (out.size() < MAX_LINE_BYTES) {
                out.write(b)
            }
        }
    }

    private fun writeHttp(
        out: java.io.OutputStream,
        statusCode: Int,
        reason: String,
        contentType: String?,
        body: ByteArray,
        extraHeaders: Map<String, String> = emptyMap()
    ) {
        val sb = StringBuilder(256)
        sb.append("HTTP/1.1 ").append(statusCode).append(' ').append(reason).append("\r\n")
        if (contentType != null) {
            sb.append("Content-Type: ").append(contentType).append("\r\n")
        }
        sb.append("Content-Length: ").append(body.size).append("\r\n")
        sb.append("Cache-Control: no-store\r\n")
        sb.append("Connection: close\r\n")
        for ((k, v) in extraHeaders) {
            sb.append(k).append(": ").append(v).append("\r\n")
        }
        sb.append("\r\n")
        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
        if (body.isNotEmpty()) {
            out.write(body)
        }
        out.flush()
    }

    private fun generateTokenHex(): String {
        val bytes = ByteArray(32)
        secureRandom.nextBytes(bytes)
        val hex = StringBuilder(64)
        for (b in bytes) {
            hex.append(String.format(Locale.US, "%02x", b))
        }
        return hex.toString()
    }

    internal companion object {
        const val MCP_PATH = "/mcp"
        const val DESCRIPTOR_FILE_NAME = "device-mcp-http.json"
        private const val HEADER_READ_TIMEOUT_MS = 15_000
        private const val MAX_HEADER_COUNT = 64
        private const val MAX_LINE_BYTES = 16 * 1024
        private const val MAX_BODY_BYTES = 4 * 1024 * 1024

        fun isAuthorized(authHeader: String?, expectedToken: String): Boolean {
            if (authHeader.isNullOrBlank() || expectedToken.isBlank()) return false
            val prefix = "Bearer "
            if (!authHeader.startsWith(prefix, ignoreCase = true)) return false
            val provided = authHeader.substring(prefix.length).trim()
            return MessageDigest.isEqual(
                provided.toByteArray(Charsets.UTF_8),
                expectedToken.toByteArray(Charsets.UTF_8)
            )
        }
    }
}
