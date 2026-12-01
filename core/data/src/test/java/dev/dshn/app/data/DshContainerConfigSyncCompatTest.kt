package dev.dshn.app.data

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression for the preview "Internal error" on chats routed to a third-party model: DSH 0.2.3
 * rejects model-level compat switches its openai-completions protocol does not take, which made
 * every DSHN third-party model invalid while `supportsStrictTools` was emitted.
 */
class DshContainerConfigSyncCompatTest {

    private val providers = listOf(
        ThirdPartyProviderConfig(
            id = "dshn-tp-relay",
            displayName = "Relay",
            baseUrl = "https://relay.example.com/v1",
            enabled = true,
            models = listOf(
                ThirdPartyModelEntry(id = "gpt-4o", enabled = true, supportsImage = true),
                ThirdPartyModelEntry(id = "o3-mini", enabled = true, supportsReasoning = true)
            )
        )
    )
    private val keys = mapOf("dshn-tp-relay" to "sk-relay-123")

    @Test
    fun providersPatchOnlyEmitsCompatSwitchesOpenAiCompletionsTakes() {
        val yaml = DshContainerConfigSync.renderProvidersPatchYaml(providers, keys, hasOfficialApiKey = false, hasDeepSeekAccount = false)
        assertFalse(yaml.contains("supportsStrictTools"))
        val lines = yaml.lines()
        var inCompat = false
        var checked = 0
        for (line in lines) {
            if (line.trim() == "compat:") { inCompat = true; continue }
            if (inCompat) {
                if (!line.startsWith("              ") || line.isBlank()) { inCompat = false; continue }
                val key = line.trim().substringBefore(":")
                assertTrue("compat key $key is not offered by openai-completions", key in DshContainerConfigSync.OPENAI_COMPLETIONS_COMPAT_FIELDS)
                checked++
            }
        }
        assertTrue("expected compat keys for both models", checked >= 2 * 7)
    }

    @Test
    fun liveSyncJsonOnlyEmitsCompatSwitchesOpenAiCompletionsTakes() {
        val json = DshContainerConfigSync.buildPiAiProvidersJson(providers, keys)
        val models = json.getValue("dshn-tp-relay").jsonObject.getValue("models").jsonArray
        assertTrue(models.size == 2)
        for (m in models) {
            val compat = m.jsonObject.getValue("compat") as JsonObject
            assertFalse(compat.containsKey("supportsStrictTools"))
            for (key in compat.keys) {
                assertTrue("compat key $key is not offered by openai-completions", key in DshContainerConfigSync.OPENAI_COMPLETIONS_COMPAT_FIELDS)
            }
        }
    }
}
