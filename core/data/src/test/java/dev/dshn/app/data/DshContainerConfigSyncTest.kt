package dev.dshn.app.data

import dev.dshn.app.security.SecretCipher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DshContainerConfigSyncTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val xorCipher = object : SecretCipher {
        override fun encrypt(plaintext: ByteArray): ByteArray = plaintext.map { (it.toInt() xor 0x5A).toByte() }.toByteArray()
        override fun decrypt(blob: ByteArray): ByteArray = blob.map { (it.toInt() xor 0x5A).toByte() }.toByteArray()
    }

    @Test
    fun officialKey_accountGrant_andThirdPartyKeys_areCompletelyIsolated() {
        val store = SettingsStore(tmp.root, xorCipher)
        assertFalse(store.hasAnyModelCredential.value)

        // 1. Official DeepSeek API key
        store.setApiKey("sk-official-deepseek-9999")
        assertTrue(store.hasApiKey.value)
        assertTrue(store.hasAnyModelCredential.value)
        assertEquals("sk-official-deepseek-9999", store.getApiKey())

        // 2. DeepSeek Official Account OAuth grant
        val deviceId = store.getOrCreateDeepSeekDeviceId()
        store.setDeepSeekAccountGrant(
            DeepSeekAccountGrant(
                token = "dsh-oauth-token-abc",
                deviceId = deviceId,
                userId = "u-1",
                displayName = "Alice",
                contact = "alice@example.com"
            )
        )
        assertTrue(store.hasDeepSeekAccount.value)
        assertEquals("dsh-oauth-token-abc", store.getDeepSeekAccountGrant()?.token)

        // 3. Third-party OpenAI provider (not counted ready until it has an enabled model + key)
        val pid = sanitizeThirdPartyProviderId("Google Gemini", emptySet())
        assertTrue(pid.startsWith("dshn-tp-"))
        store.update {
            it.copy(
                thirdPartyProviders = listOf(
                    ThirdPartyProviderConfig(
                        id = pid,
                        displayName = "Google Gemini",
                        baseUrl = "https://generativelanguage.googleapis.com/v1beta/openai",
                        enabled = true,
                        models = listOf(ThirdPartyModelEntry(id = "gemini-2.5-flash", enabled = true, supportsImage = true))
                    )
                )
            )
        }
        assertFalse(store.hasConfiguredThirdPartyProvider.value)
        store.setThirdPartyApiKey(pid, "AIzaSy-third-party-key")
        assertTrue(store.hasConfiguredThirdPartyProvider.value)
        assertEquals("AIzaSy-third-party-key", store.getThirdPartyApiKey(pid))

        // Clearing official API key must NOT touch account or third-party key
        store.setApiKey("")
        assertFalse(store.hasApiKey.value)
        assertNull(store.getApiKey())
        assertTrue(store.hasDeepSeekAccount.value)
        assertTrue(store.hasConfiguredThirdPartyProvider.value)
        assertTrue(store.hasAnyModelCredential.value)

        // Clearing DeepSeek account must NOT touch third-party key
        store.setDeepSeekAccountGrant(null)
        assertFalse(store.hasDeepSeekAccount.value)
        assertTrue(store.hasConfiguredThirdPartyProvider.value)
        assertTrue(store.hasAnyModelCredential.value)

        // Verify container sync files exist and match expected schema
        val dshDir = File(tmp.root, "linux/ubuntu/root/.dsh")
        val credsText = File(dshDir, DshContainerConfigSync.CREDENTIALS_YAML_NAME).readText()
        val patchText = File(dshDir, DshContainerConfigSync.PROVIDERS_PATCH_NAME).readText()

        assertTrue(credsText.startsWith("version: 1\n"))
        assertTrue(credsText.contains(thirdPartyApiKeyEnvRef(pid)))
        assertFalse(credsText.contains(DshContainerConfigSync.RECORD_ACCOUNT_DEFAULT))
        assertTrue(patchText.contains("- id: llm-pi-ai"))
        assertTrue(patchText.contains("gemini-2.5-flash"))
        assertTrue(patchText.contains("- id: acp"))
        assertTrue(patchText.contains("provider: \"$pid\""))
    }

    @Test
    fun providersPatch_neverOverridesAcpWhenOfficialApiKeyIsPresent() {
        val providers = listOf(
            ThirdPartyProviderConfig(
                id = "dshn-tp-openai",
                displayName = "OpenAI",
                baseUrl = "https://api.openai.com/v1",
                enabled = true,
                models = listOf(ThirdPartyModelEntry(id = "gpt-4o", enabled = true))
            )
        )
        val keys = mapOf("dshn-tp-openai" to "sk-openai-123456")

        val withOfficialKey = DshContainerConfigSync.renderProvidersPatchYaml(
            providers = providers,
            thirdPartyApiKeys = keys,
            hasOfficialApiKey = true,
            hasDeepSeekAccount = true
        )
        assertTrue(withOfficialKey.contains("- id: llm-pi-ai"))
        assertFalse(withOfficialKey.contains("- id: acp"))

        val accountOnly = DshContainerConfigSync.renderProvidersPatchYaml(
            providers = emptyList(),
            thirdPartyApiKeys = emptyMap(),
            hasOfficialApiKey = false,
            hasDeepSeekAccount = true
        )
        assertFalse(accountOnly.contains("- id: llm-pi-ai"))
        assertTrue(accountOnly.contains("- id: acp"))
        assertTrue(accountOnly.contains("provider: \"deepseek-account\""))

        val officialOnly = DshContainerConfigSync.renderProvidersPatchYaml(
            providers = emptyList(),
            thirdPartyApiKeys = emptyMap(),
            hasOfficialApiKey = true,
            hasDeepSeekAccount = false
        )
        assertEquals("[]\n", officialOnly)
    }

    @Test
    fun thirdPartyFetcher_normalizesUrlsAndParsesAndMergesModels() {
        assertEquals(
            "https://api.openai.com/v1",
            normalizeOpenAiBaseUrl("  https://api.openai.com/v1/chat/completions/ ")
        )
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/openai/models",
            ThirdPartyModelFetcher.buildModelsEndpointUrl("https://generativelanguage.googleapis.com/v1beta/openai/models")
        )
        try {
            ThirdPartyModelFetcher.buildModelsEndpointUrl("ftp://bad.example.com/v1")
            fail("Expected non-http scheme rejection")
        } catch (_: IllegalArgumentException) {
            // expected
        }

        val openAiPayload = """
            {
              "object": "list",
              "data": [
                {"id": "gpt-4o", "display_name": "GPT-4o", "context_window": 128000, "max_tokens": 16384, "input_modalities": ["text", "image"]},
                {"id": "gpt-4o-mini", "context_length": 128000}
              ]
            }
        """.trimIndent()
        val parsed = ThirdPartyModelFetcher.parseModelsResponse(openAiPayload)
        assertEquals(2, parsed.size)
        val gpt4o = parsed.first { it.id == "gpt-4o" }
        assertEquals("GPT-4o", gpt4o.name)
        assertEquals(128000, gpt4o.contextWindow)
        assertEquals(16384, gpt4o.maxTokens)
        assertTrue(gpt4o.supportsImage)

        // Merge with existing selection preserves enabled state and custom manual models
        val existing = listOf(
            ThirdPartyModelEntry(id = "gpt-4o", enabled = true),
            ThirdPartyModelEntry(id = "custom-hidden-model", enabled = true)
        )
        val merged = ThirdPartyModelFetcher.mergeFetchedModels(existing, parsed)
        assertTrue(merged.first { it.id == "gpt-4o" }.enabled)
        assertFalse(merged.first { it.id == "gpt-4o-mini" }.enabled)
        assertTrue(merged.any { it.id == "custom-hidden-model" && it.enabled })

        // Large fresh catalog (> 8 models) leaves newly fetched models unchecked for explicit user picking
        val largeFetched = (1..15).map { ThirdPartyModelEntry(id = "model-$it", enabled = false) }
        val mergedLarge = ThirdPartyModelFetcher.mergeFetchedModels(emptyList(), largeFetched)
        assertEquals(15, mergedLarge.size)
        assertTrue(mergedLarge.none { it.enabled })

        // Small fresh catalog (<= 8 models) enables them for immediate convenience
        val smallFetched = (1..3).map { ThirdPartyModelEntry(id = "small-$it", enabled = false) }
        val mergedSmall = ThirdPartyModelFetcher.mergeFetchedModels(emptyList(), smallFetched)
        assertTrue(mergedSmall.all { it.enabled })
    }
}
