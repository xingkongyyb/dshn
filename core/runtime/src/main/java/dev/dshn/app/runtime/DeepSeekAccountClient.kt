package dev.dshn.app.runtime

import dev.dshn.app.data.DEEPSEEK_PLATFORM_ORIGIN
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.TimeZone

data class PkcePair(
    val codeVerifier: String,
    val codeChallenge: String
)

data class DeepSeekAuthInitResult(
    val authorizeUrl: String,
    val authorizeId: String,
    val expiresInSec: Int
)

data class DeepSeekAuthExchangeResult(
    val token: String,
    val authorizedUrl: String?,
    val profile: DeepSeekAccountProfile?
)

@Serializable
data class DeepSeekAccountProfile(
    val userId: String? = null,
    val displayName: String? = null,
    val email: String? = null,
    val mobile: String? = null,
    val picture: String? = null
) {
    val contact: String?
        get() = email?.takeIf { it.isNotBlank() } ?: mobile?.takeIf { it.isNotBlank() }
}

@Serializable
data class DeepSeekWalletBalance(
    val currency: String,
    val balance: String
)

data class DeepSeekAccountWalletSummary(
    val normalWallets: List<DeepSeekWalletBalance>,
    val bonusWallets: List<DeepSeekWalletBalance>
)

class DeepSeekAccountUnauthorizedException(message: String) : IllegalStateException(message)

class DeepSeekAccountApiException(
    val statusCode: Int,
    message: String
) : IllegalStateException(message)

/**
 * Pure Kotlin HTTP client for DeepSeek Open Platform (`platform.deepseek.com`) DSH OAuth2 + PKCE
 * login, profile, wallet balance, and logout APIs, matching `@deepseek-ai/dsh-deepseek-account`.
 */
class DeepSeekAccountClient(
    private val origin: String = DEEPSEEK_PLATFORM_ORIGIN,
    private val clientVersion: String = DEFAULT_CLIENT_VERSION
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun initAuth(
        codeChallenge: String,
        state: String,
        redirectUri: String,
        locale: String
    ): DeepSeekAuthInitResult = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("code_challenge", codeChallenge)
            put("code_challenge_method", "S256")
            put("state", state)
            put("redirect_uri", redirectUri)
            put("locale", locale)
            put("login_source", "web")
        }
        val data = postJson("/auth-api/v0/dsh/auth_init", body, token = null, locale = locale)
        val rawAuthorizeUrl = data["authorize_url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val authorizeId = data["authorize_id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val expiresIn = runCatching { data["expires_in"]?.jsonPrimitive?.intOrNull }.getOrNull() ?: 300
        val validatedUrl = validatePlatformUrl(rawAuthorizeUrl, expectedPath = "/dsh/authorize", expectedOrigin = origin)
        if (authorizeId.isEmpty()) {
            throw DeepSeekAccountApiException(200, "DeepSeek 登录初始化未返回 authorize_id")
        }
        DeepSeekAuthInitResult(
            authorizeUrl = validatedUrl,
            authorizeId = authorizeId,
            expiresInSec = expiresIn.coerceIn(30, 900)
        )
    }

    suspend fun exchangeAuth(
        code: String,
        codeVerifier: String,
        redirectUri: String,
        deviceId: String,
        osVersion: String,
        locale: String
    ): DeepSeekAuthExchangeResult = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("code", code)
            put("code_verifier", codeVerifier)
            put("redirect_uri", redirectUri)
            put("device_id", deviceId)
            put("device_model", "linux-arm64")
            put("os_version", osVersion)
        }
        val data = postJson("/auth-api/v0/dsh/auth_exchange", body, token = null, locale = locale)
        val token = data["token"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (token.isEmpty()) {
            throw DeepSeekAccountApiException(200, "DeepSeek 授权交换未返回 token")
        }
        val rawAuthorizedUrl = data["authorized_url"]?.jsonPrimitive?.contentOrNull?.trim()
        val validatedAuthorizedUrl = rawAuthorizedUrl?.takeIf { it.isNotEmpty() }?.let {
            runCatching { validatePlatformUrl(it, expectedPath = "/dsh/authorized", expectedOrigin = origin) }.getOrNull()
        }
        val userObj = runCatching { data["user"]?.jsonObject }.getOrNull()
        DeepSeekAuthExchangeResult(
            token = token,
            authorizedUrl = validatedAuthorizedUrl,
            profile = userObj?.let { parseProfile(it) }
        )
    }

    suspend fun cancelAuth(
        authorizeId: String,
        codeVerifier: String,
        locale: String
    ) = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("authorize_id", authorizeId)
            put("code_verifier", codeVerifier)
        }
        runCatching { postJson("/auth-api/v0/dsh/auth_cancel", body, token = null, locale = locale) }
    }

    suspend fun getCurrentProfile(token: String, locale: String): DeepSeekAccountProfile =
        withContext(Dispatchers.IO) {
            val data = getJson("/auth-api/v0/users/current", token = token, locale = locale)
            parseProfile(data)
        }

    suspend fun getWalletSummary(token: String, locale: String): DeepSeekAccountWalletSummary =
        withContext(Dispatchers.IO) {
            val data = getJson("/api/v0/users/get_user_summary", token = token, locale = locale)
            parseWalletSummary(data)
        }

    suspend fun logout(token: String, locale: String) = withContext(Dispatchers.IO) {
        runCatching {
            postJson("/auth-api/v0/users/logout", buildJsonObject {}, token = token, locale = locale)
        }
    }

    private fun getJson(path: String, token: String?, locale: String): JsonObject =
        executeRequest("GET", path, body = null, token = token, locale = locale)

    private fun postJson(path: String, body: JsonObject, token: String?, locale: String): JsonObject =
        executeRequest("POST", path, body = body.toString(), token = token, locale = locale)

    private fun executeRequest(
        method: String,
        path: String,
        body: String?,
        token: String?,
        locale: String
    ): JsonObject {
        val url = URL("${origin.trimEnd('/')}$path")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 15_000
            readTimeout = 20_000
            instanceFollowRedirects = false
            setRequestProperty("Accept", "application/json")
            setRequestProperty("x-client-bundle-id", "")
            setRequestProperty("x-client-platform", "web")
            setRequestProperty("x-client-version", clientVersion)
            setRequestProperty("x-client-locale", locale)
            val tzOffsetSec = TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 1000
            setRequestProperty("x-client-timezone-offset", tzOffsetSec.toString())
            if (!token.isNullOrBlank()) {
                setRequestProperty("x-dsh-auth-token", token.trim())
            }
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
        }
        try {
            if (body != null) {
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val status = conn.responseCode
            val stream = if (status in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
            val text = stream?.use { readBoundedUtf8(it, MAX_RESPONSE_BYTES) }.orEmpty()
            return parseEnvelope(status, text)
        } finally {
            conn.disconnect()
        }
    }

    internal fun parseEnvelope(httpStatus: Int, body: String): JsonObject {
        if (httpStatus == 401) {
            throw DeepSeekAccountUnauthorizedException("DeepSeek 账号登录已过期，请重新登录 (HTTP 401)")
        }
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
            ?: throw DeepSeekAccountApiException(
                httpStatus,
                if (httpStatus in 200..299) "DeepSeek 返回格式异常" else "请求失败 (HTTP $httpStatus)"
            )

        val topCode = runCatching { root["code"]?.jsonPrimitive?.intOrNull }.getOrNull()
        val topMsg = root["msg"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (topCode == CODE_UNAUTHORIZED) {
            throw DeepSeekAccountUnauthorizedException("DeepSeek 账号登录已过期，请重新登录")
        }
        if (httpStatus !in 200..299) {
            val detail = topMsg.ifBlank { "HTTP $httpStatus" }
            throw DeepSeekAccountApiException(httpStatus, detail)
        }
        if (topCode != null && topCode != 0) {
            throw DeepSeekAccountApiException(topCode, topMsg.ifBlank { "DeepSeek 接口返回错误 ($topCode)" })
        }

        val dataObj = runCatching { root["data"]?.jsonObject }.getOrNull() ?: return root
        val bizCode = runCatching { dataObj["biz_code"]?.jsonPrimitive?.intOrNull }.getOrNull()
        val bizMsg = dataObj["biz_msg"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (bizCode == CODE_UNAUTHORIZED) {
            throw DeepSeekAccountUnauthorizedException("DeepSeek 账号登录已过期，请重新登录")
        }
        if (bizCode != null && bizCode != 0) {
            throw DeepSeekAccountApiException(bizCode, bizMsg.ifBlank { "DeepSeek 授权服务返回错误 ($bizCode)" })
        }
        return runCatching { dataObj["biz_data"]?.jsonObject }.getOrNull() ?: dataObj
    }

    companion object {
        const val DEFAULT_CLIENT_VERSION = "0.2.3-alpha.3"
        const val CODE_UNAUTHORIZED = 40003
        const val USAGE_URL = "$DEEPSEEK_PLATFORM_ORIGIN/usage"
        const val TOP_UP_URL = "$DEEPSEEK_PLATFORM_ORIGIN/top_up"

        private const val MAX_RESPONSE_BYTES = 1024 * 1024
        private val secureRandom = SecureRandom()

        fun generatePkcePair(): PkcePair {
            val verifierBytes = ByteArray(32).also { secureRandom.nextBytes(it) }
            val verifier = Base64.getUrlEncoder().withoutPadding().encodeToString(verifierBytes)
            val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
            val challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
            return PkcePair(codeVerifier = verifier, codeChallenge = challenge)
        }

        fun generateState(): String {
            val bytes = ByteArray(24).also { secureRandom.nextBytes(it) }
            return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        }

        fun constantTimeEquals(a: String, b: String): Boolean {
            val ab = a.toByteArray(Charsets.UTF_8)
            val bb = b.toByteArray(Charsets.UTF_8)
            return MessageDigest.isEqual(ab, bb)
        }

        /**
         * Strictly validates that an OAuth URL returned by the server stays on
         * `https://platform.deepseek.com` with the exact expected path and no userinfo/fragment.
         */
        fun validatePlatformUrl(
            rawUrl: String,
            expectedPath: String,
            expectedOrigin: String = DEEPSEEK_PLATFORM_ORIGIN
        ): String {
            val trimmed = rawUrl.trim()
            require(trimmed.isNotEmpty()) { "授权 URL 为空" }
            val uri = URI(trimmed)
            val expectedUri = URI(expectedOrigin)
            require(uri.scheme.equals(expectedUri.scheme, ignoreCase = true)) {
                "非法授权协议：${uri.scheme}"
            }
            require(uri.host.equals(expectedUri.host, ignoreCase = true)) {
                "授权域名不匹配：${uri.host}"
            }
            require(uri.port == expectedUri.port) { "授权端口不匹配：${uri.port}" }
            require(uri.userInfo == null) { "授权 URL 不允许包含 userinfo" }
            require(uri.fragment == null) { "授权 URL 不允许包含 fragment" }
            require(uri.path == expectedPath) { "授权路径不匹配：${uri.path}" }
            return trimmed
        }

        internal fun parseProfile(obj: JsonObject): DeepSeekAccountProfile {
            val id = obj["id"]?.jsonPrimitive?.contentOrNull?.trim()
                ?: obj["user_id"]?.jsonPrimitive?.contentOrNull?.trim()
            val email = obj["email"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            val mobile = obj["mobile"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                ?: obj["mobile_number"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            val idProfile = runCatching { obj["id_profile"]?.jsonObject }.getOrNull()
            val name = idProfile?.get("name")?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                ?: obj["name"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            val picture = idProfile?.get("picture")?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            return DeepSeekAccountProfile(
                userId = id,
                displayName = name,
                email = email,
                mobile = mobile,
                picture = picture
            )
        }

        internal fun parseWalletSummary(obj: JsonObject): DeepSeekAccountWalletSummary {
            fun parseList(arr: JsonArray?): List<DeepSeekWalletBalance> {
                if (arr == null) return emptyList()
                return arr.mapNotNull { el ->
                    val item = runCatching { el.jsonObject }.getOrNull() ?: return@mapNotNull null
                    val currency = item["currency"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    val balance = item["balance"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    if (currency.isNotEmpty() && balance.isNotEmpty()) {
                        DeepSeekWalletBalance(currency = currency, balance = balance)
                    } else {
                        null
                    }
                }
            }
            val normal = parseList(runCatching { obj["normal_wallets"]?.jsonArray }.getOrNull())
            val bonus = parseList(runCatching { obj["bonus_wallets"]?.jsonArray }.getOrNull())
            return DeepSeekAccountWalletSummary(normalWallets = normal, bonusWallets = bonus)
        }

        private fun readBoundedUtf8(inp: InputStream, maxBytes: Int): String {
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var total = 0
            while (true) {
                val n = inp.read(buf)
                if (n <= 0) break
                val allow = minOf(n, maxBytes - total)
                if (allow > 0) {
                    out.write(buf, 0, allow)
                    total += allow
                }
                if (total >= maxBytes) break
            }
            return out.toString(Charsets.UTF_8.name())
        }
    }
}
