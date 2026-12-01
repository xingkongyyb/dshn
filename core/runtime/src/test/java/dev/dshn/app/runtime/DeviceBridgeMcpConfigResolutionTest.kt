package dev.dshn.app.runtime

import dev.dshn.app.acp.McpServerConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DeviceBridgeMcpConfigResolutionTest {

    @Test
    fun prefersStreamableHttpWhenSupportedAndLive() {
        val dir = File(System.getProperty("java.io.tmpdir"), "dshn-mcp-cfg-${System.nanoTime()}").apply { mkdirs() }
        try {
            val desc = File(dir, RuntimeSupervisor.DEVICE_BRIDGE_HTTP_DESCRIPTOR)
            val token = "a".repeat(64)
            desc.writeText("""{"url":"http://127.0.0.1:45123/mcp","port":45123,"token":"$token"}""")
            val fakeRelay = File(dir, "dshn-mcp-relay").apply { writeText("bin"); setExecutable(true) }

            val servers = RuntimeSupervisor.resolveDeviceBridgeMcpConfig(
                httpMcpSupported = true,
                httpDescriptorFile = desc,
                nativeRelayFile = fakeRelay,
                hostSockPath = "/tmp/device-mcp.sock",
                tcpProbe = { host, port -> host == "127.0.0.1" && port == 45123 }
            )

            assertEquals(1, servers.size)
            val http = servers[0] as McpServerConfig.Http
            assertEquals("dshn-device-bridge", http.name)
            assertEquals("http://127.0.0.1:45123/mcp", http.url)
            assertEquals("Bearer $token", http.headers["Authorization"])
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun fallsBackToStdioWhenHttpUnsupportedOrPortDead() {
        val dir = File(System.getProperty("java.io.tmpdir"), "dshn-mcp-cfg-fb-${System.nanoTime()}").apply { mkdirs() }
        try {
            val desc = File(dir, RuntimeSupervisor.DEVICE_BRIDGE_HTTP_DESCRIPTOR)
            val token = "b".repeat(64)
            desc.writeText("""{"url":"http://127.0.0.1:45124/mcp","port":45124,"token":"$token"}""")
            val missingRelay = File(dir, "missing-relay")

            // Case 1: TCP probe returns false (stale descriptor)
            val deadFallback = RuntimeSupervisor.resolveDeviceBridgeMcpConfig(
                httpMcpSupported = true,
                httpDescriptorFile = desc,
                nativeRelayFile = missingRelay,
                hostSockPath = "/tmp/device-mcp.sock",
                tcpProbe = { _, _ -> false }
            )
            assertTrue(deadFallback[0] is McpServerConfig.Stdio)

            // Case 2: Non-loopback host rejected even if probe returns true
            desc.writeText("""{"url":"http://192.168.1.2:45124/mcp","port":45124,"token":"$token"}""")
            val nonLoopbackFallback = RuntimeSupervisor.resolveDeviceBridgeMcpConfig(
                httpMcpSupported = true,
                httpDescriptorFile = desc,
                nativeRelayFile = missingRelay,
                hostSockPath = "/tmp/device-mcp.sock",
                tcpProbe = { _, _ -> true }
            )
            assertTrue(nonLoopbackFallback[0] is McpServerConfig.Stdio)
        } finally {
            dir.deleteRecursively()
        }
    }
}
