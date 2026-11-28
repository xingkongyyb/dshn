package dev.dshn.app.runtime

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.security.MessageDigest
import java.util.Base64

class DeepSeekAccountClientTest {

    private val client = DeepSeekAccountClient()

    @Test
    fun pkceGenerationMatchesRfc7636S256() {
        val pkce = DeepSeekAccountClient.generatePkcePair()
        assertTrue(pkce.codeVerifier.length >= 43)
        val expectedDigest = MessageDigest.getInstance("SHA-256")
            .digest(pkce.codeVerifier.toByteArray(Charsets.US_ASCII))
        val expectedChallenge = Base64.getUrlEncoder().withoutPadding().encodeToString(expectedDigest)
        assertEquals(expectedChallenge, pkce.codeChallenge)
        assertTrue(DeepSeekAccountClient.constantTimeEquals("abc", "abc"))
        assertFalse(DeepSeekAccountClient.constantTimeEquals("abc", "abd"))
    }

    @Test
    fun validatePlatformUrl_enforcesExactOriginAndPath() {
        val valid = "https://platform.deepseek.com/dsh/authorize?id=123&state=xyz"
        assertEquals(valid, DeepSeekAccountClient.validatePlatformUrl(valid, "/dsh/authorize"))

        val invalidUrls = listOf(
            "http://platform.deepseek.com/dsh/authorize",
            "https://evil.example.com/dsh/authorize",
            "https://platform.deepseek.com:8443/dsh/authorize",
            "https://user:pass@platform.deepseek.com/dsh/authorize",
            "https://platform.deepseek.com/dsh/authorize#frag",
            "https://platform.deepseek.com/other/path"
        )
        for (bad in invalidUrls) {
            try {
                DeepSeekAccountClient.validatePlatformUrl(bad, "/dsh/authorize")
                fail("Should have rejected URL: $bad")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
    }

    @Test
    fun parseEnvelope_handlesSuccessAndUnauthorizedAndErrors() {
        val okJson = """{"code":0,"msg":"","data":{"biz_code":0,"biz_msg":"","biz_data":{"token":"tok-1"}}}"""
        val okObj = client.parseEnvelope(200, okJson)
        assertEquals("tok-1", okObj["token"]?.toString()?.trim('"'))

        try {
            client.parseEnvelope(401, """{"code":40003,"msg":"expired"}""")
            fail("Expected DeepSeekAccountUnauthorizedException on HTTP 401")
        } catch (_: DeepSeekAccountUnauthorizedException) {
            // expected
        }

        try {
            client.parseEnvelope(200, """{"code":40003,"msg":"token expired"}""")
            fail("Expected DeepSeekAccountUnauthorizedException on code 40003")
        } catch (_: DeepSeekAccountUnauthorizedException) {
            // expected
        }

        try {
            client.parseEnvelope(200, """{"code":0,"data":{"biz_code":5001,"biz_msg":"invalid_code"}}""")
            fail("Expected DeepSeekAccountApiException on non-zero biz_code")
        } catch (e: DeepSeekAccountApiException) {
            assertEquals(5001, e.statusCode)
            assertEquals("invalid_code", e.message)
        }
    }

    @Test
    fun parseProfileAndWallets_extractsFields() {
        val profileObj = Json.parseToJsonElement(
            """{"id":"u42","email":"dev@deepseek.com","id_profile":{"name":"DeepSeek Dev","picture":"https://example.com/a.png"}}"""
        ).jsonObject
        val profile = DeepSeekAccountClient.parseProfile(profileObj)
        assertEquals("u42", profile.userId)
        assertEquals("DeepSeek Dev", profile.displayName)
        assertEquals("dev@deepseek.com", profile.contact)

        val walletObj = Json.parseToJsonElement(
            """{"normal_wallets":[{"currency":"CNY","balance":"25.50"}],"bonus_wallets":[{"currency":"USD","balance":"5.00"}]}"""
        ).jsonObject
        val wallets = DeepSeekAccountClient.parseWalletSummary(walletObj)
        assertEquals(1, wallets.normalWallets.size)
        assertEquals("CNY", wallets.normalWallets[0].currency)
        assertEquals("25.50", wallets.normalWallets[0].balance)
        assertEquals("USD", wallets.bonusWallets[0].currency)
        assertEquals("5.00", wallets.bonusWallets[0].balance)
    }
}
