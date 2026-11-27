package dev.dshn.app.bridge

import dev.dshn.app.bridge.virtualdisplay.VirtualDisplayAgent
import dev.dshn.app.security.AuditLogger
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DeviceBridgeVirtualDisplayHardeningTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun auditedVirtualDisplayActionsWriteAllowedOnceEntries() = runTest {
        val auditLogger = AuditLogger(tmp.newFolder("sec"))
        val actions = listOf("launch", "tap", "swipe", "input", "key")

        for (action in actions) {
            val res = DeviceBridgeMcpServer.executeAuditedVirtualAction(
                auditLogger = auditLogger,
                tool = "device_virtual_display_action",
                action = action,
                summary = "Test $action on virtual display #2"
            ) {
                Result.success(buildJsonObject { put("ok", true); put("action", action) })
            }
            assertEquals(false, res["isError"]?.jsonPrimitive?.booleanOrNull)
        }

        val failed = DeviceBridgeMcpServer.executeAuditedVirtualAction(
            auditLogger = auditLogger,
            tool = "device_virtual_display_action",
            action = "tap",
            summary = "Tap failed"
        ) {
            Result.failure(IllegalStateException("display closed"))
        }
        assertEquals(true, failed["isError"]?.jsonPrimitive?.booleanOrNull)

        val entries = auditLogger.readRecent(20)
        assertEquals(6, entries.size)
        for (action in actions) {
            val match = entries.firstOrNull {
                it.category == "virtual_display" &&
                    it.tool == "device_virtual_display_action:$action" &&
                    it.decision == "allowed_once" &&
                    it.detail == "ok=true"
            }
            assertTrue("Missing allowed_once audit entry for $action", match != null)
        }
        assertTrue(entries.any { it.tool == "device_virtual_display_action:tap" && it.detail.startsWith("ok=false") })
    }

    @Test
    fun observeRateLimiterThrottlesRapidCallsPerDisplay() {
        var clockMs = 1_000L
        val limiter = VirtualObserveRateLimiter(minIntervalMs = 250L) { clockMs }

        assertEquals(0L, limiter.acquireOrRemainingMs(2))
        clockMs += 100L
        assertEquals(150L, limiter.acquireOrRemainingMs(2))
        // Different display ID is tracked independently
        assertEquals(0L, limiter.acquireOrRemainingMs(3))

        clockMs += 150L // 250ms total elapsed for display 2
        assertEquals(0L, limiter.acquireOrRemainingMs(2))
    }

    @Test
    fun agentPathValidationBlocksShellInjectionCharactersForBothRootAndAdb() {
        val cmd = VirtualDisplayController.buildAgentShellCommand(
            apkPath = "/data/app/~~abc/dev.dshn.app-xyz/base.apk",
            nativeLibDir = "/data/app/~~abc/dev.dshn.app-xyz/lib/arm64"
        )
        assertTrue(cmd.contains("CLASSPATH='/data/app/~~abc/dev.dshn.app-xyz/base.apk'"))
        assertTrue(cmd.contains("--native-lib-dir '/data/app/~~abc/dev.dshn.app-xyz/lib/arm64'"))

        val unsafeInputs = listOf(
            "/data/app/bad'quote/base.apk" to "/data/lib",
            "/data/app/base.apk" to "/data/lib/';id;'",
            "relative/path.apk" to "/data/lib",
            "/data/app/base.apk" to "/data/lib\$(id)",
            "/data/app/base.apk\nwhoami" to "/data/lib"
        )
        for ((apk, lib) in unsafeInputs) {
            try {
                VirtualDisplayController.validateAgentPaths(apk, lib)
                fail("Expected unsafe path rejection for apk=$apk lib=$lib")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
    }

    @Test
    fun fallbackFrameDedupWorksAbove64KilobytesWithoutBitCollision() {
        val uptime = 987_654_321L
        val largeJpegBytes = 180_000 // > 65,536 bytes (previously broke (uptime << 16) ^ len)

        val h1 = VirtualDisplayAgent.computeFallbackFrameHash(uptime, largeJpegBytes)
        assertNotEquals(0L, h1)
        assertTrue(VirtualDisplayAgent.isFallbackFrameUnchanged(h1, h1, uptime, uptime))
        // New frame timestamp must NOT match
        assertFalse(VirtualDisplayAgent.isFallbackFrameUnchanged(h1, h1, uptime + 16L, uptime))
        // Different JPEG size produces different hash
        val h2 = VirtualDisplayAgent.computeFallbackFrameHash(uptime, largeJpegBytes + 1)
        assertNotEquals(h1, h2)
        // Zero previousHash (skipUnchanged=false) must never skip
        assertFalse(VirtualDisplayAgent.isFallbackFrameUnchanged(0L, h1, uptime, uptime))
    }
}
