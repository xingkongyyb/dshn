package dev.dshn.app.runtime

import android.os.Build
import dev.dshn.app.data.DEEPSEEK_PLATFORM_ORIGIN
import dev.dshn.app.data.DeepSeekAccountGrant
import dev.dshn.app.data.SettingsStore
import dev.dshn.app.data.StatusBannerBus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.URLDecoder

enum class DeepSeekAccountSignInPhase {
    IDLE,
    STARTING,
    WAITING_BROWSER,
    EXCHANGING,
    SIGNED_IN,
    ERROR
}

data class DeepSeekAccountUiState(
    val signedIn: Boolean = false,
    val signingIn: Boolean = false,
    val phase: DeepSeekAccountSignInPhase = DeepSeekAccountSignInPhase.IDLE,
    val authorizeUrl: String? = null,
    val profile: DeepSeekAccountProfile? = null,
    val normalWallets: List<DeepSeekWalletBalance> = emptyList(),
    val bonusWallets: List<DeepSeekWalletBalance> = emptyList(),
    val loadingDetails: Boolean = false,
    val error: String? = null,
    val usageUrl: String = DeepSeekAccountClient.USAGE_URL,
    val topUpUrl: String = DeepSeekAccountClient.TOP_UP_URL
)

/**
 * Coordinates official DeepSeek Open Platform (`platform.deepseek.com`) OAuth2 + PKCE sign-in,
 * loopback callback listener (`127.0.0.1`), encrypted grant persistence, container `.credentials.yaml`
 * synchronization, wallet/profile refresh, and sign-out.
 */
class DeepSeekAccountManager(
    private val settingsStore: SettingsStore,
    private val statusBannerBus: StatusBannerBus,
    private val client: DeepSeekAccountClient = DeepSeekAccountClient(),
    private val callbackScheme: String = "dshn"
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow(buildInitialState())
    val state: StateFlow<DeepSeekAccountUiState> = _state.asStateFlow()

    @Volatile
    private var activeServerSocket: ServerSocket? = null
    @Volatile
    private var pendingAuthorizeId: String? = null
    @Volatile
    private var pendingCodeVerifier: String? = null
    private var signInJob: Job? = null

    private fun buildInitialState(): DeepSeekAccountUiState {
        val summary = settingsStore.deepSeekAccountSummary.value
        return if (summary != null) {
            DeepSeekAccountUiState(
                signedIn = true,
                phase = DeepSeekAccountSignInPhase.SIGNED_IN,
                profile = DeepSeekAccountProfile(
                    userId = summary.userId,
                    displayName = summary.displayName,
                    email = summary.contact?.takeIf { '@' in it },
                    mobile = summary.contact?.takeIf { '@' !in it }
                )
            )
        } else {
            DeepSeekAccountUiState()
        }
    }

    fun startSignIn(
        isZh: Boolean,
        openBrowserUrl: (String) -> Unit,
        onSignedIn: (() -> Unit)? = null
    ) {
        cancelSignInInternal(notifyServer = true, resetToIdle = false)

        val locale = if (isZh) "zh_CN" else "en_US"
        signInJob = scope.launch {
            _state.value = _state.value.copy(
                signingIn = true,
                phase = DeepSeekAccountSignInPhase.STARTING,
                authorizeUrl = null,
                error = null
            )

            var server: ServerSocket? = null
            try {
                server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")).apply {
                    soTimeout = 1_500
                }
                activeServerSocket = server
                val redirectUri = "http://127.0.0.1:${server.localPort}/oauth/callback"

                val pkce = DeepSeekAccountClient.generatePkcePair()
                val expectedState = DeepSeekAccountClient.generateState()
                pendingCodeVerifier = pkce.codeVerifier

                val initRes = client.initAuth(
                    codeChallenge = pkce.codeChallenge,
                    state = expectedState,
                    redirectUri = redirectUri,
                    locale = locale
                )
                pendingAuthorizeId = initRes.authorizeId

                _state.value = _state.value.copy(
                    signingIn = true,
                    phase = DeepSeekAccountSignInPhase.WAITING_BROWSER,
                    authorizeUrl = initRes.authorizeUrl,
                    error = null
                )
                withContext(Dispatchers.Main) {
                    openBrowserUrl(initRes.authorizeUrl)
                }

                val deadlineMs = System.currentTimeMillis() + initRes.expiresInSec * 1000L
                while (isActive && System.currentTimeMillis() < deadlineMs) {
                    val sock = try {
                        server.accept()
                    } catch (_: SocketTimeoutException) {
                        continue
                    } catch (_: Exception) {
                        break
                    }

                    val handled = sock.use { clientSock ->
                        clientSock.soTimeout = 5_000
                        val reader = BufferedReader(InputStreamReader(clientSock.inputStream, Charsets.UTF_8))
                        val requestLine = reader.readLine() ?: return@use false
                        // Drain remaining HTTP headers quickly
                        while (true) {
                            val headerLine = reader.readLine() ?: break
                            if (headerLine.isEmpty()) break
                        }
                        val parts = requestLine.split(' ')
                        val method = parts.getOrNull(0).orEmpty()
                        val target = parts.getOrNull(1).orEmpty()
                        if (!method.equals("GET", ignoreCase = true) || !target.startsWith("/oauth/callback")) {
                            writeHttpResponse(clientSock.outputStream, 404, "Not Found", "text/plain; charset=utf-8", "Not found")
                            return@use false
                        }

                        val params = parseQueryParams(target.substringAfter('?', ""))
                        val errorParam = params["error"]?.trim().orEmpty()
                        val errorDesc = params["error_description"]?.trim().orEmpty()
                        val returnedState = params["state"]?.trim().orEmpty()
                        val code = params["code"]?.trim().orEmpty()

                        if (errorParam.isNotEmpty()) {
                            val msg = errorDesc.ifBlank { errorParam }
                            writeHttpResponse(
                                clientSock.outputStream,
                                200,
                                "OK",
                                "text/html; charset=utf-8",
                                buildCallbackHtml(
                                    success = false,
                                    isZh = isZh,
                                    detail = msg,
                                    authorizedUrl = null
                                )
                            )
                            _state.value = _state.value.copy(
                                signingIn = false,
                                phase = DeepSeekAccountSignInPhase.ERROR,
                                authorizeUrl = null,
                                error = if (isZh) "授权已取消或失败：$msg" else "Authorization failed: $msg"
                            )
                            return@use true
                        }

                        if (returnedState.isEmpty() || !DeepSeekAccountClient.constantTimeEquals(returnedState, expectedState)) {
                            writeHttpResponse(
                                clientSock.outputStream,
                                400,
                                "Bad Request",
                                "text/html; charset=utf-8",
                                buildCallbackHtml(
                                    success = false,
                                    isZh = isZh,
                                    detail = if (isZh) "状态校验失败，请重新发起登录" else "Invalid OAuth state; please try again.",
                                    authorizedUrl = null
                                )
                            )
                            return@use false
                        }

                        if (code.isEmpty()) {
                            writeHttpResponse(
                                clientSock.outputStream,
                                400,
                                "Bad Request",
                                "text/html; charset=utf-8",
                                buildCallbackHtml(
                                    success = false,
                                    isZh = isZh,
                                    detail = if (isZh) "回调缺少授权码" else "Missing authorization code.",
                                    authorizedUrl = null
                                )
                            )
                            return@use false
                        }

                        _state.value = _state.value.copy(
                            signingIn = true,
                            phase = DeepSeekAccountSignInPhase.EXCHANGING,
                            error = null
                        )

                        try {
                            val deviceId = settingsStore.getOrCreateDeepSeekDeviceId()
                            val osVer = "Android ${Build.VERSION.RELEASE ?: Build.VERSION.SDK_INT}"
                            val exchange = client.exchangeAuth(
                                code = code,
                                codeVerifier = pkce.codeVerifier,
                                redirectUri = redirectUri,
                                deviceId = deviceId,
                                osVersion = osVer,
                                locale = locale
                            )
                            val profile = runCatching {
                                client.getCurrentProfile(exchange.token, locale)
                            }.getOrNull() ?: exchange.profile

                            val grant = DeepSeekAccountGrant(
                                token = exchange.token,
                                issuer = DEEPSEEK_PLATFORM_ORIGIN,
                                deviceId = deviceId,
                                userId = profile?.userId,
                                displayName = profile?.displayName,
                                contact = profile?.contact
                            )
                            settingsStore.setDeepSeekAccountGrant(grant)
                            pendingAuthorizeId = null
                            pendingCodeVerifier = null

                            writeHttpResponse(
                                clientSock.outputStream,
                                200,
                                "OK",
                                "text/html; charset=utf-8",
                                buildCallbackHtml(
                                    success = true,
                                    isZh = isZh,
                                    detail = profile?.displayName ?: profile?.contact ?: "",
                                    authorizedUrl = exchange.authorizedUrl
                                )
                            )

                            _state.value = _state.value.copy(
                                signedIn = true,
                                signingIn = false,
                                phase = DeepSeekAccountSignInPhase.SIGNED_IN,
                                authorizeUrl = null,
                                profile = profile,
                                error = null
                            )
                            statusBannerBus.showLocalized(
                                "DeepSeek 官方账号已登录，可直接调用官方模型",
                                "Signed in to DeepSeek Open Platform account"
                            )
                            refreshAccountDetails(isZh = isZh)
                            onSignedIn?.invoke()
                            true
                        } catch (ex: Throwable) {
                            val errMsg = ex.message ?: ex.javaClass.simpleName
                            writeHttpResponse(
                                clientSock.outputStream,
                                500,
                                "Internal Server Error",
                                "text/html; charset=utf-8",
                                buildCallbackHtml(
                                    success = false,
                                    isZh = isZh,
                                    detail = errMsg,
                                    authorizedUrl = null
                                )
                            )
                            _state.value = _state.value.copy(
                                signingIn = false,
                                phase = DeepSeekAccountSignInPhase.ERROR,
                                authorizeUrl = null,
                                error = if (isZh) "换取登录凭证失败：$errMsg" else "Token exchange failed: $errMsg"
                            )
                            true
                        }
                    }

                    if (handled) {
                        return@launch
                    }
                }

                if (isActive && _state.value.signingIn) {
                    _state.value = _state.value.copy(
                        signingIn = false,
                        phase = DeepSeekAccountSignInPhase.ERROR,
                        authorizeUrl = null,
                        error = if (isZh) "登录授权已超时，请重新点击登录" else "Sign-in timed out. Please try again."
                    )
                }
            } catch (t: Throwable) {
                if (isActive) {
                    val msg = t.message ?: t.javaClass.simpleName
                    _state.value = _state.value.copy(
                        signingIn = false,
                        phase = DeepSeekAccountSignInPhase.ERROR,
                        authorizeUrl = null,
                        error = if (isZh) "无法启动 DeepSeek 登录：$msg" else "Could not start DeepSeek sign-in: $msg"
                    )
                }
            } finally {
                runCatching { server?.close() }
                if (activeServerSocket === server) {
                    activeServerSocket = null
                }
            }
        }
    }

    fun cancelSignIn() {
        cancelSignInInternal(notifyServer = true, resetToIdle = true)
    }

    private fun cancelSignInInternal(notifyServer: Boolean, resetToIdle: Boolean) {
        val authId = pendingAuthorizeId
        val verifier = pendingCodeVerifier
        pendingAuthorizeId = null
        pendingCodeVerifier = null

        runCatching { activeServerSocket?.close() }
        activeServerSocket = null
        signInJob?.cancel()
        signInJob = null

        if (notifyServer && !authId.isNullOrBlank() && !verifier.isNullOrBlank()) {
            scope.launch {
                client.cancelAuth(authId, verifier, locale = "zh_CN")
            }
        }
        if (resetToIdle) {
            val signedIn = settingsStore.hasDeepSeekAccount.value
            _state.value = _state.value.copy(
                signedIn = signedIn,
                signingIn = false,
                phase = if (signedIn) DeepSeekAccountSignInPhase.SIGNED_IN else DeepSeekAccountSignInPhase.IDLE,
                authorizeUrl = null,
                error = null
            )
        }
    }

    fun refreshAccountDetails(isZh: Boolean = true) {
        val grant = settingsStore.getDeepSeekAccountGrant() ?: run {
            _state.value = _state.value.copy(
                signedIn = false,
                loadingDetails = false,
                profile = null,
                normalWallets = emptyList(),
                bonusWallets = emptyList()
            )
            return
        }
        val locale = if (isZh) "zh_CN" else "en_US"
        scope.launch {
            _state.value = _state.value.copy(loadingDetails = true, error = null)
            try {
                coroutineScope {
                    val profileDeferred = async { client.getCurrentProfile(grant.token, locale) }
                    val walletDeferred = async {
                        runCatching { client.getWalletSummary(grant.token, locale) }.getOrNull()
                    }
                    val profile = profileDeferred.await()
                    val wallet = walletDeferred.await()
                    val updatedGrant = grant.copy(
                        userId = profile.userId ?: grant.userId,
                        displayName = profile.displayName ?: grant.displayName,
                        contact = profile.contact ?: grant.contact
                    )
                    if (updatedGrant != grant) {
                        settingsStore.setDeepSeekAccountGrant(updatedGrant)
                    }
                    _state.value = _state.value.copy(
                        signedIn = true,
                        phase = DeepSeekAccountSignInPhase.SIGNED_IN,
                        profile = profile,
                        normalWallets = wallet?.normalWallets.orEmpty(),
                        bonusWallets = wallet?.bonusWallets.orEmpty(),
                        loadingDetails = false,
                        error = null
                    )
                }
            } catch (unauth: DeepSeekAccountUnauthorizedException) {
                settingsStore.setDeepSeekAccountGrant(null)
                _state.value = DeepSeekAccountUiState(
                    signedIn = false,
                    phase = DeepSeekAccountSignInPhase.ERROR,
                    error = unauth.message
                )
                statusBannerBus.showLocalized(
                    "DeepSeek 官方账号登录已过期，请重新登录",
                    "DeepSeek account session expired; please sign in again."
                )
            } catch (t: Throwable) {
                _state.value = _state.value.copy(
                    loadingDetails = false,
                    error = t.message ?: t.javaClass.simpleName
                )
            }
        }
    }

    fun signOut(isZh: Boolean = true, onSignedOut: (() -> Unit)? = null) {
        cancelSignInInternal(notifyServer = false, resetToIdle = false)
        val grant = settingsStore.getDeepSeekAccountGrant()
        val locale = if (isZh) "zh_CN" else "en_US"
        scope.launch {
            if (grant != null && grant.token.isNotBlank()) {
                client.logout(grant.token, locale)
            }
            settingsStore.setDeepSeekAccountGrant(null)
            _state.value = DeepSeekAccountUiState(signedIn = false)
            statusBannerBus.showLocalized(
                "已退出 DeepSeek 官方账号",
                "Signed out of DeepSeek account"
            )
            onSignedOut?.invoke()
        }
    }

    private fun parseQueryParams(query: String): Map<String, String> {
        if (query.isBlank()) return emptyMap()
        val out = linkedMapOf<String, String>()
        for (pair in query.split('&')) {
            if (pair.isEmpty()) continue
            val idx = pair.indexOf('=')
            val rawK = if (idx >= 0) pair.substring(0, idx) else pair
            val rawV = if (idx >= 0) pair.substring(idx + 1) else ""
            val k = runCatching { URLDecoder.decode(rawK, "UTF-8") }.getOrDefault(rawK)
            val v = runCatching { URLDecoder.decode(rawV, "UTF-8") }.getOrDefault(rawV)
            if (k.isNotEmpty()) out[k] = v
        }
        return out
    }

    private fun writeHttpResponse(
        out: java.io.OutputStream,
        status: Int,
        reason: String,
        contentType: String,
        body: String
    ) {
        val bodyBytes = body.toByteArray(Charsets.UTF_8)
        val header = buildString {
            append("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n")
            append("Content-Type: ").append(contentType).append("\r\n")
            append("Content-Length: ").append(bodyBytes.size).append("\r\n")
            append("Cache-Control: no-store\r\n")
            append("Connection: close\r\n\r\n")
        }
        out.write(header.toByteArray(Charsets.US_ASCII))
        out.write(bodyBytes)
        out.flush()
    }

    private fun buildCallbackHtml(
        success: Boolean,
        isZh: Boolean,
        detail: String,
        authorizedUrl: String?
    ): String {
        val title = when {
            success && isZh -> "DeepSeek 账号已授权"
            success -> "DeepSeek account signed in"
            isZh -> "登录未完成"
            else -> "Sign-in incomplete"
        }
        val subtitle = when {
            success && isZh -> "已安全保存授权凭证，正在返回 DSHN…"
            success -> "Credentials saved securely. Returning to DSHN…"
            else -> detail.ifBlank { if (isZh) "请返回 DSHN 重试" else "Please return to DSHN and retry." }
        }
        val returnBtn = if (isZh) "返回 DSHN" else "Return to DSHN"
        val escapedDetail = htmlEscape(subtitle)
        val callbackUri = "$callbackScheme://deepseek-account/done"
        val autoRedirect = if (success) {
            "<script>setTimeout(function(){ window.location.href = '$callbackUri'; }, 350);</script>"
        } else {
            ""
        }
        val secondaryLink = if (success && !authorizedUrl.isNullOrBlank()) {
            val label = if (isZh) "查看官方确认页" else "View confirmation page"
            "<p style='margin-top:16px'><a style='color:#64748b;font-size:13px' href='${htmlEscape(authorizedUrl)}'>$label</a></p>"
        } else {
            ""
        }
        return """
            <!doctype html>
            <html>
            <head>
              <meta charset="utf-8">
              <meta name="viewport" content="width=device-width,initial-scale=1">
              <title>$title</title>
              <style>
                body{font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,sans-serif;background:#f8fafc;color:#0f172a;display:flex;align-items:center;justify-content:center;min-height:100vh;margin:0;padding:24px;box-sizing:border-box}
                .card{background:#fff;border-radius:18px;padding:28px 24px;max-width:380px;width:100%;box-shadow:0 8px 30px rgba(15,23,42,.08);text-align:center}
                h1{font-size:20px;margin:0 0 10px}
                p{font-size:14px;color:#475569;line-height:1.5;margin:0 0 20px;word-break:break-word}
                .btn{display:inline-block;background:#2563eb;color:#fff;text-decoration:none;padding:12px 22px;border-radius:12px;font-weight:600;font-size:15px}
              </style>
              $autoRedirect
            </head>
            <body>
              <div class="card">
                <h1>$title</h1>
                <p>$escapedDetail</p>
                <a class="btn" href="$callbackUri">$returnBtn</a>
                $secondaryLink
              </div>
            </body>
            </html>
        """.trimIndent()
    }

    private fun htmlEscape(s: String): String = buildString(s.length) {
        for (c in s) {
            when (c) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&#39;")
                else -> append(c)
            }
        }
    }
}
