package dev.dshn.app.runtime

import dev.dshn.app.data.AppSettings
import dev.dshn.app.data.AsrMode
import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceEngineLogicTest {

    @Test
    fun systemModeAlwaysReturnsSystemRegardlessOfOtherFlags() {
        assertEquals(
            AsrEngine.SYSTEM,
            resolveAsrEngine(AsrMode.SYSTEM, degradedToSystem = false, runtimeUsable = true, hasCredential = true)
        )
        assertEquals(
            AsrEngine.SYSTEM,
            resolveAsrEngine(AsrMode.SYSTEM, degradedToSystem = true, runtimeUsable = false, hasCredential = false)
        )
    }

    @Test
    fun cloudModeAlwaysReturnsCloudAndNeverAutoSwitches() {
        assertEquals(
            AsrEngine.CLOUD,
            resolveAsrEngine(AsrMode.CLOUD, degradedToSystem = false, runtimeUsable = true, hasCredential = true)
        )
        // Even once "degraded" or with no runtime/credential, explicit CLOUD never auto-switches.
        assertEquals(
            AsrEngine.CLOUD,
            resolveAsrEngine(AsrMode.CLOUD, degradedToSystem = true, runtimeUsable = false, hasCredential = false)
        )
    }

    @Test
    fun autoModeUsesCloudWhenUsableAndNotDegraded() {
        assertEquals(
            AsrEngine.CLOUD,
            resolveAsrEngine(AsrMode.AUTO, degradedToSystem = false, runtimeUsable = true, hasCredential = true)
        )
    }

    @Test
    fun autoModeFallsBackToSystemOnceDegradedEvenIfCloudLooksFine() {
        assertEquals(
            AsrEngine.SYSTEM,
            resolveAsrEngine(AsrMode.AUTO, degradedToSystem = true, runtimeUsable = true, hasCredential = true)
        )
    }

    @Test
    fun autoModeFallsBackToSystemWithoutRuntimeOrCredential() {
        assertEquals(
            AsrEngine.SYSTEM,
            resolveAsrEngine(AsrMode.AUTO, degradedToSystem = false, runtimeUsable = false, hasCredential = true)
        )
        assertEquals(
            AsrEngine.SYSTEM,
            resolveAsrEngine(AsrMode.AUTO, degradedToSystem = false, runtimeUsable = true, hasCredential = false)
        )
    }

    @Test
    fun friendlyAsrErrorMessageMapsTransportResetsToKeyInvalidCopy() {
        val zh = friendlyAsrErrorMessage("Cloud recognition failed: request failed: fetch failed (read ECONNRESET)", isZh = true)
        assertEquals(true, zh.contains("Key 无效"))
        val en = friendlyAsrErrorMessage("service-unavailable: fetch failed", isZh = false)
        assertEquals(true, en.contains("invalid or expired"))
        // Bare HTTP 550 (observed on the mainland EdgeOne path) maps to the same transport-reset copy.
        val fiveFifty = friendlyAsrErrorMessage("HTTP 550", isZh = true)
        assertEquals(true, fiveFifty.contains("连接被中断"))
    }

    @Test
    fun friendlyAsrErrorMessageMapsCredentialsRejectedToKeyInvalidCopy() {
        val zh = friendlyAsrErrorMessage("credentials-rejected: HTTP 401 Unauthorized", isZh = true)
        assertEquals(true, zh.contains("被拒绝"))
        val en = friendlyAsrErrorMessage("HTTP 401", isZh = false)
        assertEquals(true, en.contains("rejected"))
    }

    @Test
    fun friendlyAsrErrorMessageMapsTimeoutToSlowNetworkCopy() {
        val zh = friendlyAsrErrorMessage("request timed out after 45000ms", isZh = true)
        assertEquals(true, zh.contains("超时"))
        val en = friendlyAsrErrorMessage("Timeout waiting for response", isZh = false)
        assertEquals(true, en.contains("timed out"))
    }

    @Test
    fun friendlyAsrErrorMessagePassesThroughOtherDiagnosticsTrimmed() {
        assertEquals("some other diagnostic", friendlyAsrErrorMessage("  some other diagnostic  ", isZh = true))
    }

    @Test
    fun voiceUiStateSeedsFromPersistedSettings() {
        val settings = AppSettings(ttsVoice = "tide", autoReadAloud = true, asrMode = AsrMode.SYSTEM)
        val seeded = VoiceUiState().seededFrom(settings)
        assertEquals("tide", seeded.ttsVoice)
        assertEquals(true, seeded.autoReadAloud)
        assertEquals(AsrMode.SYSTEM, seeded.asrMode)
    }

    @Test
    fun friendlyAsrErrorMessageDoesNotMisclassifySubstringsContaining550() {
        val timeout = friendlyAsrErrorMessage("request timed out after 15500ms", isZh = true)
        assertEquals(true, timeout.contains("超时"))
        val auth = friendlyAsrErrorMessage("HTTP 401 unauthorized (request_id=req_55099)", isZh = true)
        assertEquals(true, auth.contains("被拒绝"))
        val bare550 = friendlyAsrErrorMessage("HTTP 550", isZh = true)
        assertEquals(true, bare550.contains("连接被中断"))
    }

    @Test
    fun friendlySystemSpeechErrorMessageHandlesKnownCodesAndIgnoresClientCancel() {
        assertEquals(null, friendlySystemSpeechErrorMessage(5, isZh = true))
        assertEquals(true, friendlySystemSpeechErrorMessage(7, isZh = true)!!.contains("未识别"))
        assertEquals(true, friendlySystemSpeechErrorMessage(2, isZh = false)!!.contains("network"))
        assertEquals(true, friendlySystemSpeechErrorMessage(9, isZh = true)!!.contains("权限"))
    }
}
