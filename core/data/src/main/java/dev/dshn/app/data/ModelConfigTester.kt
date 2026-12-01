package dev.dshn.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64
import java.util.zip.CRC32
import java.util.zip.Deflater
import javax.net.ssl.SSLException

enum class ModelCheckStatus {
    PASS,
    WARN,
    FAIL,
    SKIPPED
}

data class ModelTestCheckItem(
    val id: String,
    val titleZh: String,
    val titleEn: String,
    val status: ModelCheckStatus,
    val detailZh: String,
    val detailEn: String,
    val latencyMs: Long = 0L,
    val rawSnippet: String? = null
)

data class ModelTestSuggestedPatch(
    val supportsTools: Boolean? = null,
    val supportsImage: Boolean? = null,
    val supportsAudio: Boolean? = null,
    val compatMaxTokensField: String? = null,
    val compatSupportsStrictMode: Boolean? = null,
    val compatSupportsDeveloperRole: Boolean? = null
) {
    val hasChanges: Boolean
        get() = supportsTools != null ||
            supportsImage != null ||
            supportsAudio != null ||
            compatMaxTokensField != null ||
            compatSupportsStrictMode != null ||
            compatSupportsDeveloperRole != null
}

data class ModelConfigTestReport(
    val targetLabel: String,
    val baseUrl: String,
    val modelId: String,
    val checks: List<ModelTestCheckItem>,
    val totalLatencyMs: Long,
    val suggestedPatch: ModelTestSuggestedPatch? = null
) {
    val passedCount: Int get() = checks.count { it.status == ModelCheckStatus.PASS }
    val failedCount: Int get() = checks.count { it.status == ModelCheckStatus.FAIL }
    val allCorePassed: Boolean get() = checks.none { it.status == ModelCheckStatus.FAIL }
}

/**
 * End-to-end diagnostic tester for official DeepSeek API and third-party OpenAI-compatible models.
 * Verifies connectivity/auth, text completion, function/tool calling, vision image input,
 * and audio/speech support, while inferring recommended `compat` overrides on gateway errors.
 */
object ModelConfigTester {
    private const val MAX_RESPONSE_BYTES = 512 * 1024
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private data class HttpOutcome(
        val status: Int,
        val body: String,
        val latencyMs: Long,
        val transportError: String? = null,
        val sslFailure: Boolean = false
    )

    suspend fun testOpenAiCompatibleModel(
        targetLabel: String,
        baseUrl: String,
        apiKey: String,
        model: ThirdPartyModelEntry,
        testTools: Boolean = true,
        testVision: Boolean = model.supportsImage,
        testAudio: Boolean = model.supportsAudio,
        isDeepSeekOfficial: Boolean = false
    ): ModelConfigTestReport = withContext(Dispatchers.IO) {
        val startAll = System.currentTimeMillis()
        val normalizedBase = normalizeOpenAiBaseUrl(baseUrl).ifBlank {
            if (isDeepSeekOfficial) "https://api.deepseek.com" else ""
        }
        val trimmedKey = apiKey.trim()
        val modelId = model.id.trim()
        val checks = mutableListOf<ModelTestCheckItem>()

        if (normalizedBase.isBlank()) {
            checks += ModelTestCheckItem(
                id = "config",
                titleZh = "配置校验",
                titleEn = "Configuration",
                status = ModelCheckStatus.FAIL,
                detailZh = "Base URL 为空",
                detailEn = "Base URL is empty"
            )
            return@withContext ModelConfigTestReport(targetLabel, normalizedBase, modelId, checks, System.currentTimeMillis() - startAll)
        }
        val isLoopback = isLoopbackBaseUrl(normalizedBase)
        if (trimmedKey.isBlank() && !isLoopback) {
            checks += ModelTestCheckItem(
                id = "config",
                titleZh = "凭据校验",
                titleEn = "Credentials",
                status = ModelCheckStatus.FAIL,
                detailZh = "API Key 未填写",
                detailEn = "API key is missing"
            )
            return@withContext ModelConfigTestReport(targetLabel, normalizedBase, modelId, checks, System.currentTimeMillis() - startAll)
        }
        if (modelId.isBlank()) {
            checks += ModelTestCheckItem(
                id = "config",
                titleZh = "模型校验",
                titleEn = "Model ID",
                status = ModelCheckStatus.FAIL,
                detailZh = "模型 ID 为空",
                detailEn = "Model ID is empty"
            )
            return@withContext ModelConfigTestReport(targetLabel, normalizedBase, modelId, checks, System.currentTimeMillis() - startAll)
        }

        // 1. Connectivity & /models catalog probe (auto-fallback https -> http on loopback TLS failure)
        var effectiveBase = normalizedBase
        var modelsRes = httpGet("$effectiveBase/models", trimmedKey)
        if (modelsRes.sslFailure) {
            val fallbackBase = loopbackHttpFallbackUrl(effectiveBase)
            if (fallbackBase != null) {
                val retryRes = httpGet("$fallbackBase/models", trimmedKey)
                if (retryRes.transportError == null) {
                    effectiveBase = fallbackBase
                    modelsRes = retryRes
                }
            }
        }
        when {
            modelsRes.transportError != null -> {
                checks += ModelTestCheckItem(
                    id = "connectivity",
                    titleZh = "接口连通性 (/models)",
                    titleEn = "Connectivity (/models)",
                    status = ModelCheckStatus.FAIL,
                    detailZh = "网络请求失败：${modelsRes.transportError}",
                    detailEn = "Network error: ${modelsRes.transportError}",
                    latencyMs = modelsRes.latencyMs
                )
            }
            modelsRes.status in 200..299 -> {
                val parsed = runCatching { ThirdPartyModelFetcher.parseModelsResponse(modelsRes.body) }.getOrDefault(emptyList())
                val found = parsed.any { it.id.equals(modelId, ignoreCase = true) }
                checks += if (parsed.isEmpty() || found) {
                    ModelTestCheckItem(
                        id = "connectivity",
                        titleZh = "接口连通性与鉴权",
                        titleEn = "Connectivity & Auth",
                        status = ModelCheckStatus.PASS,
                        detailZh = if (parsed.isNotEmpty()) "HTTP ${modelsRes.status} · 已在列表找到 $modelId（共 ${parsed.size} 个模型）"
                        else "HTTP ${modelsRes.status} · 鉴权通过",
                        detailEn = if (parsed.isNotEmpty()) "HTTP ${modelsRes.status} · Found $modelId (${parsed.size} models listed)"
                        else "HTTP ${modelsRes.status} · Auth OK",
                        latencyMs = modelsRes.latencyMs
                    )
                } else {
                    ModelTestCheckItem(
                        id = "connectivity",
                        titleZh = "接口连通性与鉴权",
                        titleEn = "Connectivity & Auth",
                        status = ModelCheckStatus.WARN,
                        detailZh = "HTTP ${modelsRes.status} · 鉴权通过，但 /models 未列出 $modelId（仍将继续实测对话）",
                        detailEn = "HTTP ${modelsRes.status} · Auth OK, but $modelId was not in /models (continuing chat probe)",
                        latencyMs = modelsRes.latencyMs
                    )
                }
            }
            modelsRes.status == 401 || modelsRes.status == 403 -> {
                val err = extractErrorSnippet(modelsRes.body)
                checks += ModelTestCheckItem(
                    id = "connectivity",
                    titleZh = "接口连通性与鉴权",
                    titleEn = "Connectivity & Auth",
                    status = ModelCheckStatus.FAIL,
                    detailZh = "鉴权被拒（HTTP ${modelsRes.status}）：${err.ifBlank { "请检查 API Key" }}",
                    detailEn = "Authentication rejected (HTTP ${modelsRes.status}): ${err.ifBlank { "Check API key" }}",
                    latencyMs = modelsRes.latencyMs,
                    rawSnippet = err.takeIf { it.isNotBlank() }
                )
            }
            else -> {
                val err = extractErrorSnippet(modelsRes.body)
                checks += ModelTestCheckItem(
                    id = "connectivity",
                    titleZh = "接口连通性 (/models)",
                    titleEn = "Connectivity (/models)",
                    status = ModelCheckStatus.WARN,
                    detailZh = "HTTP ${modelsRes.status}（部分网关未开放 /models，将继续实测对话）",
                    detailEn = "HTTP ${modelsRes.status} (some gateways omit /models; continuing chat probe)",
                    latencyMs = modelsRes.latencyMs,
                    rawSnippet = err.takeIf { it.isNotBlank() }
                )
            }
        }

        // 2. Basic Chat Completion + maxTokensField detection
        val chatUrl = "$effectiveBase/chat/completions"
        var maxTokField = ModelCapabilityCatalog.effectiveMaxTokensField(model, effectiveBase)
        var suggestedMaxTokensField: String? = null
        var suggestedStrictMode: Boolean? = null
        var suggestedTools: Boolean? = null
        var suggestedImage: Boolean? = null
        var suggestedAudio: Boolean? = null

        val chatPayload = buildChatPayload(
            modelId = modelId,
            maxTokensField = maxTokField,
            maxTokens = 32,
            messages = buildJsonArray {
                add(buildJsonObject {
                    put("role", "user")
                    put("content", "Reply with OK only.")
                })
            }
        )
        var chatRes = httpPostJson(chatUrl, trimmedKey, chatPayload)
        if (chatRes.transportError == null && chatRes.status == 400 && maxTokField == "max_completion_tokens") {
            val errLower = chatRes.body.lowercase()
            if (errLower.contains("max_completion_tokens") || errLower.contains("unknown") || errLower.contains("unsupported")) {
                val fallbackPayload = buildChatPayload(
                    modelId = modelId,
                    maxTokensField = "max_tokens",
                    maxTokens = 32,
                    messages = buildJsonArray {
                        add(buildJsonObject {
                            put("role", "user")
                            put("content", "Reply with OK only.")
                        })
                    }
                )
                val retry = httpPostJson(chatUrl, trimmedKey, fallbackPayload)
                if (retry.transportError == null && retry.status in 200..299) {
                    chatRes = retry
                    maxTokField = "max_tokens"
                    suggestedMaxTokensField = "max_tokens"
                }
            }
        }

        val chatPassed = when {
            chatRes.transportError != null -> {
                checks += ModelTestCheckItem(
                    id = "chat",
                    titleZh = "基础对话与输出",
                    titleEn = "Text Completion",
                    status = ModelCheckStatus.FAIL,
                    detailZh = "请求失败：${chatRes.transportError}",
                    detailEn = "Request failed: ${chatRes.transportError}",
                    latencyMs = chatRes.latencyMs
                )
                false
            }
            chatRes.status in 200..299 -> {
                val parsed = parseChatSummary(chatRes.body)
                val patchNoteZh = if (suggestedMaxTokensField != null) " · 已检测需使用 max_tokens" else ""
                val patchNoteEn = if (suggestedMaxTokensField != null) " · Detected max_tokens field required" else ""
                checks += ModelTestCheckItem(
                    id = "chat",
                    titleZh = "基础对话与输出",
                    titleEn = "Text Completion",
                    status = ModelCheckStatus.PASS,
                    detailZh = "回复「${parsed.textPreview.ifBlank { "OK" }}」· 实际模型 ${parsed.returnedModel.ifBlank { modelId }}$patchNoteZh",
                    detailEn = "Replied \"${parsed.textPreview.ifBlank { "OK" }}\" · model ${parsed.returnedModel.ifBlank { modelId }}$patchNoteEn",
                    latencyMs = chatRes.latencyMs
                )
                true
            }
            else -> {
                val err = extractErrorSnippet(chatRes.body)
                checks += ModelTestCheckItem(
                    id = "chat",
                    titleZh = "基础对话与输出",
                    titleEn = "Text Completion",
                    status = ModelCheckStatus.FAIL,
                    detailZh = "HTTP ${chatRes.status}：${err.ifBlank { chatRes.body.take(160) }}",
                    detailEn = "HTTP ${chatRes.status}: ${err.ifBlank { chatRes.body.take(160) }}",
                    latencyMs = chatRes.latencyMs,
                    rawSnippet = err.takeIf { it.isNotBlank() }
                )
                false
            }
        }

        // 3. Tool Calling Probe (critical for DSH agent tools)
        if (!testTools) {
            checks += ModelTestCheckItem(
                id = "tools",
                titleZh = "工具调用 (Function Calling)",
                titleEn = "Tool Calling",
                status = ModelCheckStatus.SKIPPED,
                detailZh = "已跳过工具测试",
                detailEn = "Tool test skipped"
            )
        } else if (!chatPassed) {
            checks += ModelTestCheckItem(
                id = "tools",
                titleZh = "工具调用 (Function Calling)",
                titleEn = "Tool Calling",
                status = ModelCheckStatus.SKIPPED,
                detailZh = "因基础对话未通过，跳过工具测试",
                detailEn = "Skipped because text completion failed"
            )
        } else {
            var strictUsed = model.compatSupportsStrictMode
            var toolRes = httpPostJson(chatUrl, trimmedKey, buildToolProbePayload(modelId, maxTokField, strictUsed))
            if (toolRes.transportError == null && toolRes.status == 400 && strictUsed) {
                val retryLoose = httpPostJson(chatUrl, trimmedKey, buildToolProbePayload(modelId, maxTokField, strict = false))
                if (retryLoose.transportError == null && retryLoose.status in 200..299) {
                    toolRes = retryLoose
                    strictUsed = false
                    suggestedStrictMode = false
                }
            }
            when {
                toolRes.transportError != null -> {
                    checks += ModelTestCheckItem(
                        id = "tools",
                        titleZh = "工具调用 (Function Calling)",
                        titleEn = "Tool Calling",
                        status = ModelCheckStatus.FAIL,
                        detailZh = "请求失败：${toolRes.transportError}",
                        detailEn = "Request failed: ${toolRes.transportError}",
                        latencyMs = toolRes.latencyMs
                    )
                }
                toolRes.status in 200..299 -> {
                    val summary = parseChatSummary(toolRes.body)
                    if (summary.toolCallNames.isNotEmpty()) {
                        if (!model.supportsTools) suggestedTools = true
                        val strictHintZh = if (suggestedStrictMode == false) "（需关闭 strict 模式）" else ""
                        val strictHintEn = if (suggestedStrictMode == false) " (disable strict mode)" else ""
                        checks += ModelTestCheckItem(
                            id = "tools",
                            titleZh = "工具调用 (Function Calling)",
                            titleEn = "Tool Calling",
                            status = ModelCheckStatus.PASS,
                            detailZh = "成功触发工具调用：${summary.toolCallNames.joinToString(", ")}$strictHintZh",
                            detailEn = "Triggered tool call: ${summary.toolCallNames.joinToString(", ")}$strictHintEn",
                            latencyMs = toolRes.latencyMs
                        )
                    } else {
                        checks += ModelTestCheckItem(
                            id = "tools",
                            titleZh = "工具调用 (Function Calling)",
                            titleEn = "Tool Calling",
                            status = ModelCheckStatus.WARN,
                            detailZh = "接口接受 tools 参数，但本轮返回纯文本未触发 tool_calls（模型可能较弱或未强制调用）",
                            detailEn = "Endpoint accepted tools schema, but replied with text instead of tool_calls",
                            latencyMs = toolRes.latencyMs,
                            rawSnippet = summary.textPreview.takeIf { it.isNotBlank() }
                        )
                    }
                }
                else -> {
                    val err = extractErrorSnippet(toolRes.body)
                    suggestedTools = false
                    checks += ModelTestCheckItem(
                        id = "tools",
                        titleZh = "工具调用 (Function Calling)",
                        titleEn = "Tool Calling",
                        status = ModelCheckStatus.FAIL,
                        detailZh = "网关拒绝工具参数（HTTP ${toolRes.status}）：${err.ifBlank { toolRes.body.take(160) }}",
                        detailEn = "Endpoint rejected tools payload (HTTP ${toolRes.status}): ${err.ifBlank { toolRes.body.take(160) }}",
                        latencyMs = toolRes.latencyMs,
                        rawSnippet = err.takeIf { it.isNotBlank() }
                    )
                }
            }
        }

        // 4. Vision / Image Input Probe
        if (!testVision) {
            checks += ModelTestCheckItem(
                id = "vision",
                titleZh = "识图 / 视觉输入",
                titleEn = "Vision (Image Input)",
                status = ModelCheckStatus.SKIPPED,
                detailZh = "未开启识图能力（勾选识图后可测试）",
                detailEn = "Vision disabled (enable Vision to test)"
            )
        } else if (!chatPassed) {
            checks += ModelTestCheckItem(
                id = "vision",
                titleZh = "识图 / 视觉输入",
                titleEn = "Vision (Image Input)",
                status = ModelCheckStatus.SKIPPED,
                detailZh = "因基础对话未通过，跳过识图测试",
                detailEn = "Skipped because text completion failed"
            )
        } else {
            val pngBase64 = TINY_RED_PNG_BASE64
            val visionPayload = buildChatPayload(
                modelId = modelId,
                maxTokensField = maxTokField,
                maxTokens = 32,
                messages = buildJsonArray {
                    add(buildJsonObject {
                        put("role", "user")
                        putJsonArray("content") {
                            add(buildJsonObject {
                                put("type", "text")
                                put("text", "What single solid color is this image? Reply in 1-3 words.")
                            })
                            add(buildJsonObject {
                                put("type", "image_url")
                                putJsonObject("image_url") {
                                    put("url", "data:image/png;base64,$pngBase64")
                                }
                            })
                        }
                    })
                }
            )
            val visRes = httpPostJson(chatUrl, trimmedKey, visionPayload)
            when {
                visRes.transportError != null -> {
                    checks += ModelTestCheckItem(
                        id = "vision",
                        titleZh = "识图 / 视觉输入",
                        titleEn = "Vision (Image Input)",
                        status = ModelCheckStatus.FAIL,
                        detailZh = "请求失败：${visRes.transportError}",
                        detailEn = "Request failed: ${visRes.transportError}",
                        latencyMs = visRes.latencyMs
                    )
                }
                visRes.status in 200..299 -> {
                    val summary = parseChatSummary(visRes.body)
                    if (!model.supportsImage) suggestedImage = true
                    checks += ModelTestCheckItem(
                        id = "vision",
                        titleZh = "识图 / 视觉输入",
                        titleEn = "Vision (Image Input)",
                        status = ModelCheckStatus.PASS,
                        detailZh = "成功识别测试图片，回复「${summary.textPreview.ifBlank { "OK" }}」",
                        detailEn = "Image accepted; replied \"${summary.textPreview.ifBlank { "OK" }}\"",
                        latencyMs = visRes.latencyMs
                    )
                }
                else -> {
                    val err = extractErrorSnippet(visRes.body)
                    if (model.supportsImage) suggestedImage = false
                    checks += ModelTestCheckItem(
                        id = "vision",
                        titleZh = "识图 / 视觉输入",
                        titleEn = "Vision (Image Input)",
                        status = ModelCheckStatus.FAIL,
                        detailZh = "模型或网关不支持 image_url（HTTP ${visRes.status}）：${err.ifBlank { visRes.body.take(160) }}",
                        detailEn = "Model/gateway rejected image_url (HTTP ${visRes.status}): ${err.ifBlank { visRes.body.take(160) }}",
                        latencyMs = visRes.latencyMs,
                        rawSnippet = err.takeIf { it.isNotBlank() }
                    )
                }
            }
        }

        // 5. Audio / Speech Capability Probe
        if (!testAudio) {
            checks += ModelTestCheckItem(
                id = "audio",
                titleZh = "语音 / 音频能力",
                titleEn = "Voice / Audio",
                status = ModelCheckStatus.SKIPPED,
                detailZh = if (isDeepSeekOfficial) "DeepSeek 预览版语音由内置 /v1/tools/asr 与 /v1/tools/tts 提供"
                else "未开启语音能力（勾选语音后可测试）",
                detailEn = if (isDeepSeekOfficial) "DeepSeek preview voice uses /v1/tools/asr and /v1/tools/tts"
                else "Audio disabled (enable Audio to test)"
            )
        } else if (isDeepSeekOfficial) {
            val ttsUrl = "${effectiveBase.removeSuffix("/v1")}/v1/tools/tts"
            val ttsBody = buildJsonObject {
                put("text", "你好")
                put("voice_id", "stella")
                put("format", "pcm")
                put("filter_markdown", false)
            }.toString()
            val ttsRes = httpPostJson(ttsUrl, trimmedKey, ttsBody, binaryExpected = true)
            checks += when {
                ttsRes.transportError != null -> ModelTestCheckItem(
                    id = "audio",
                    titleZh = "DeepSeek 预览版语音 (TTS)",
                    titleEn = "DeepSeek Preview Voice (TTS)",
                    status = ModelCheckStatus.FAIL,
                    detailZh = "语音接口不可达：${ttsRes.transportError}",
                    detailEn = "Speech endpoint unreachable: ${ttsRes.transportError}",
                    latencyMs = ttsRes.latencyMs
                )
                ttsRes.status == 200 -> ModelTestCheckItem(
                    id = "audio",
                    titleZh = "DeepSeek 预览版语音 (TTS)",
                    titleEn = "DeepSeek Preview Voice (TTS)",
                    status = ModelCheckStatus.PASS,
                    detailZh = "DeepSeek 云端语音合成 (/v1/tools/tts) 可用",
                    detailEn = "DeepSeek Cloud TTS (/v1/tools/tts) available",
                    latencyMs = ttsRes.latencyMs
                )
                else -> {
                    val err = extractErrorSnippet(ttsRes.body)
                    ModelTestCheckItem(
                        id = "audio",
                        titleZh = "DeepSeek 预览版语音 (TTS)",
                        titleEn = "DeepSeek Preview Voice (TTS)",
                        status = ModelCheckStatus.WARN,
                        detailZh = "HTTP ${ttsRes.status}（将自动回退 Android 系统语音）：${err.ifBlank { "端点未开放或未授权" }}",
                        detailEn = "HTTP ${ttsRes.status} (will fall back to Android TTS): ${err.ifBlank { "Unavailable" }}",
                        latencyMs = ttsRes.latencyMs,
                        rawSnippet = err.takeIf { it.isNotBlank() }
                    )
                }
            }
        } else if (chatPassed) {
            val wavBase64 = TINY_SILENT_WAV_BASE64
            val audioPayload = buildChatPayload(
                modelId = modelId,
                maxTokensField = maxTokField,
                maxTokens = 32,
                messages = buildJsonArray {
                    add(buildJsonObject {
                        put("role", "user")
                        putJsonArray("content") {
                            add(buildJsonObject {
                                put("type", "text")
                                put("text", "Confirm you received this audio clip by replying OK.")
                            })
                            add(buildJsonObject {
                                put("type", "input_audio")
                                putJsonObject("input_audio") {
                                    put("data", wavBase64)
                                    put("format", "wav")
                                }
                            })
                        }
                    })
                }
            )
            val audioRes = httpPostJson(chatUrl, trimmedKey, audioPayload)
            checks += when {
                audioRes.transportError != null -> ModelTestCheckItem(
                    id = "audio",
                    titleZh = "音频输入 (input_audio)",
                    titleEn = "Audio Input (input_audio)",
                    status = ModelCheckStatus.FAIL,
                    detailZh = "请求失败：${audioRes.transportError}",
                    detailEn = "Request failed: ${audioRes.transportError}",
                    latencyMs = audioRes.latencyMs
                )
                audioRes.status in 200..299 -> {
                    if (!model.supportsAudio) suggestedAudio = true
                    ModelTestCheckItem(
                        id = "audio",
                        titleZh = "音频输入 (input_audio)",
                        titleEn = "Audio Input (input_audio)",
                        status = ModelCheckStatus.PASS,
                        detailZh = "模型接受 OpenAI input_audio 音频块",
                        detailEn = "Model accepted OpenAI input_audio payload",
                        latencyMs = audioRes.latencyMs
                    )
                }
                else -> {
                    val err = extractErrorSnippet(audioRes.body)
                    if (model.supportsAudio) suggestedAudio = false
                    ModelTestCheckItem(
                        id = "audio",
                        titleZh = "音频输入 (input_audio)",
                        titleEn = "Audio Input (input_audio)",
                        status = ModelCheckStatus.WARN,
                        detailZh = "网关不支持 chat input_audio（HTTP ${audioRes.status}），语音输入仍会通过转写文本发送：${err.ifBlank { audioRes.body.take(120) }}",
                        detailEn = "Gateway rejected input_audio (HTTP ${audioRes.status}); voice input still works via STT text",
                        latencyMs = audioRes.latencyMs,
                        rawSnippet = err.takeIf { it.isNotBlank() }
                    )
                }
            }
        }

        val patch = ModelTestSuggestedPatch(
            supportsTools = suggestedTools,
            supportsImage = suggestedImage,
            supportsAudio = suggestedAudio,
            compatMaxTokensField = suggestedMaxTokensField,
            compatSupportsStrictMode = suggestedStrictMode
        ).takeIf { it.hasChanges }

        ModelConfigTestReport(
            targetLabel = targetLabel,
            baseUrl = effectiveBase,
            modelId = modelId,
            checks = checks,
            totalLatencyMs = System.currentTimeMillis() - startAll,
            suggestedPatch = patch
        )
    }

    internal data class ParsedChatSummary(
        val returnedModel: String,
        val textPreview: String,
        val toolCallNames: List<String>
    )

    internal fun parseChatSummary(body: String): ParsedChatSummary {
        val root = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull()
            ?: return ParsedChatSummary("", body.take(80).trim(), emptyList())
        val returnedModel = root["model"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val firstChoice = runCatching { root["choices"]?.jsonArray?.firstOrNull()?.jsonObject }.getOrNull()
        val msg = runCatching { firstChoice?.get("message")?.jsonObject }.getOrNull()
        val contentEl = msg?.get("content")
        val text = when (contentEl) {
            is JsonPrimitive -> contentEl.contentOrNull.orEmpty()
            is JsonArray -> contentEl.mapNotNull { el ->
                runCatching { el.jsonObject["text"]?.jsonPrimitive?.contentOrNull }.getOrNull()
            }.joinToString(" ")
            else -> ""
        }.trim().replace(Regex("\\s+"), " ").take(100)
        val toolNames = runCatching {
            msg?.get("tool_calls")?.jsonArray?.mapNotNull { tc ->
                tc.jsonObject["function"]?.jsonObject?.get("name")?.jsonPrimitive?.contentOrNull
            }
        }.getOrNull().orEmpty()
        return ParsedChatSummary(returnedModel, text, toolNames)
    }

    internal fun extractErrorSnippet(body: String): String {
        val root = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull()
            ?: return body.trim().take(180)
        val errObj = root["error"] as? JsonObject
        val msg = errObj?.get("message")?.jsonPrimitive?.contentOrNull
            ?: root["message"]?.jsonPrimitive?.contentOrNull
            ?: (root["error"] as? JsonPrimitive)?.contentOrNull
        return msg?.trim()?.take(200).orEmpty()
    }

    private fun buildChatPayload(
        modelId: String,
        maxTokensField: String,
        maxTokens: Int,
        messages: JsonArray
    ): String = buildJsonObject {
        put("model", modelId)
        put("messages", messages)
        put(if (maxTokensField == "max_completion_tokens") "max_completion_tokens" else "max_tokens", maxTokens)
        put("stream", false)
    }.toString()

    private fun buildToolProbePayload(
        modelId: String,
        maxTokensField: String,
        strict: Boolean
    ): String = buildJsonObject {
        put("model", modelId)
        putJsonArray("messages") {
            add(buildJsonObject {
                put("role", "user")
                put("content", "Call the get_server_time tool with tz set to UTC right now.")
            })
        }
        putJsonArray("tools") {
            add(buildJsonObject {
                put("type", "function")
                putJsonObject("function") {
                    put("name", "get_server_time")
                    put("description", "Returns the current time in a timezone")
                    if (strict) put("strict", true)
                    putJsonObject("parameters") {
                        put("type", "object")
                        putJsonObject("properties") {
                            putJsonObject("tz") {
                                put("type", "string")
                                put("description", "IANA timezone name")
                            }
                        }
                        putJsonArray("required") { add("tz") }
                        if (strict) put("additionalProperties", false)
                    }
                }
            })
        }
        put("tool_choice", "auto")
        put(if (maxTokensField == "max_completion_tokens") "max_completion_tokens" else "max_tokens", 64)
        put("stream", false)
    }.toString()

    private fun httpGet(urlStr: String, apiKey: String): HttpOutcome {
        val t0 = System.currentTimeMillis()
        return try {
            val conn = openConnectionRespectingLoopback(URL(urlStr)).apply {
                requestMethod = "GET"
                connectTimeout = 12_000
                readTimeout = 15_000
                instanceFollowRedirects = true
                setRequestProperty("Accept", "application/json")
                if (apiKey.isNotBlank()) {
                    setRequestProperty("Authorization", "Bearer $apiKey")
                }
                setRequestProperty("User-Agent", "DSHN/1.0")
            }
            try {
                val status = conn.responseCode
                val stream = if (status in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
                val body = stream?.use { readBoundedUtf8(it, MAX_RESPONSE_BYTES) }.orEmpty()
                HttpOutcome(status, body, System.currentTimeMillis() - t0)
            } finally {
                conn.disconnect()
            }
        } catch (t: Throwable) {
            HttpOutcome(
                0,
                "",
                System.currentTimeMillis() - t0,
                t.message ?: t::class.java.simpleName,
                sslFailure = t.isSslFailure()
            )
        }
    }

    private fun httpPostJson(
        urlStr: String,
        apiKey: String,
        jsonBody: String,
        binaryExpected: Boolean = false
    ): HttpOutcome {
        val t0 = System.currentTimeMillis()
        return try {
            val conn = openConnectionRespectingLoopback(URL(urlStr)).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 15_000
                readTimeout = 30_000
                instanceFollowRedirects = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", if (binaryExpected) "*/*" else "application/json")
                if (apiKey.isNotBlank()) {
                    setRequestProperty("Authorization", "Bearer $apiKey")
                }
                setRequestProperty("User-Agent", "DSHN/1.0")
            }
            try {
                conn.outputStream.use { it.write(jsonBody.toByteArray(Charsets.UTF_8)) }
                val status = conn.responseCode
                val stream = if (status in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
                val body = if (binaryExpected && status == 200) {
                    val sample = ByteArray(64)
                    val n = stream?.use { it.read(sample) } ?: 0
                    "binary:${n}B"
                } else {
                    stream?.use { readBoundedUtf8(it, MAX_RESPONSE_BYTES) }.orEmpty()
                }
                HttpOutcome(status, body, System.currentTimeMillis() - t0)
            } finally {
                conn.disconnect()
            }
        } catch (t: Throwable) {
            HttpOutcome(
                0,
                "",
                System.currentTimeMillis() - t0,
                t.message ?: t::class.java.simpleName,
                sslFailure = t.isSslFailure()
            )
        }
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

    /** Generates a valid 16x16 solid-red PNG encoded as canonical RFC 4648 base64 (no newlines). */
    internal val TINY_RED_PNG_BASE64: String by lazy {
        val w = 16
        val h = 16
        val raw = ByteArrayOutputStream()
        for (y in 0 until h) {
            raw.write(0) // filter type 0
            for (x in 0 until w) {
                raw.write(220) // R
                raw.write(38)  // G
                raw.write(38)  // B
            }
        }
        val deflater = Deflater()
        deflater.setInput(raw.toByteArray())
        deflater.finish()
        val compressed = ByteArrayOutputStream()
        val buf = ByteArray(1024)
        while (!deflater.finished()) {
            val n = deflater.deflate(buf)
            if (n > 0) compressed.write(buf, 0, n)
        }
        deflater.end()

        val png = ByteArrayOutputStream()
        png.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        fun writeChunk(type: String, data: ByteArray) {
            val typeBytes = type.toByteArray(Charsets.US_ASCII)
            png.write(intToBe4(data.size))
            png.write(typeBytes)
            png.write(data)
            val crc = CRC32().apply { update(typeBytes); update(data) }.value.toInt()
            png.write(intToBe4(crc))
        }
        val ihdr = ByteArrayOutputStream().apply {
            write(intToBe4(w))
            write(intToBe4(h))
            write(8) // bit depth
            write(2) // RGB
            write(0) // compression
            write(0) // filter
            write(0) // interlace
        }.toByteArray()
        writeChunk("IHDR", ihdr)
        writeChunk("IDAT", compressed.toByteArray())
        writeChunk("IEND", ByteArray(0))
        Base64.getEncoder().encodeToString(png.toByteArray())
    }

    /** Generates a canonical 0.2s 16 kHz mono PCM16 silent WAV as canonical base64. */
    internal val TINY_SILENT_WAV_BASE64: String by lazy {
        val sampleRate = 16_000
        val numSamples = 3_200 // 200ms
        val dataBytes = numSamples * 2
        val out = ByteArrayOutputStream(44 + dataBytes)
        out.write("RIFF".toByteArray(Charsets.US_ASCII))
        out.write(intToLe4(36 + dataBytes))
        out.write("WAVE".toByteArray(Charsets.US_ASCII))
        out.write("fmt ".toByteArray(Charsets.US_ASCII))
        out.write(intToLe4(16))
        out.write(shortToLe2(1)) // PCM
        out.write(shortToLe2(1)) // mono
        out.write(intToLe4(sampleRate))
        out.write(intToLe4(sampleRate * 2))
        out.write(shortToLe2(2))
        out.write(shortToLe2(16))
        out.write("data".toByteArray(Charsets.US_ASCII))
        out.write(intToLe4(dataBytes))
        out.write(ByteArray(dataBytes))
        Base64.getEncoder().encodeToString(out.toByteArray())
    }

    private fun intToBe4(v: Int): ByteArray = byteArrayOf(
        ((v ushr 24) and 0xFF).toByte(),
        ((v ushr 16) and 0xFF).toByte(),
        ((v ushr 8) and 0xFF).toByte(),
        (v and 0xFF).toByte()
    )

    private fun intToLe4(v: Int): ByteArray = byteArrayOf(
        (v and 0xFF).toByte(),
        ((v ushr 8) and 0xFF).toByte(),
        ((v ushr 16) and 0xFF).toByte(),
        ((v ushr 24) and 0xFF).toByte()
    )

    private fun shortToLe2(v: Int): ByteArray = byteArrayOf(
        (v and 0xFF).toByte(),
        ((v ushr 8) and 0xFF).toByte()
    )
}
