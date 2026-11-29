package dev.dshn.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

/**
 * Normalizes an OpenAI-compatible base URL:
 * - trims whitespace and trailing `/`
 * - strips accidental `/chat/completions`, `/completions`, or `/models` suffixes
 */
fun normalizeOpenAiBaseUrl(raw: String): String {
    var trimmed = raw.trim().trimEnd('/')
    if (trimmed.isEmpty()) return ""
    val suffixes = listOf("/chat/completions", "/completions", "/models")
    for (suffix in suffixes) {
        if (trimmed.endsWith(suffix, ignoreCase = true)) {
            trimmed = trimmed.dropLast(suffix.length).trimEnd('/')
        }
    }
    return trimmed
}

/**
 * Manual-only OpenAI-compatible `/models` fetcher.
 * Never invoked automatically in background; only called when the user explicitly requests a fetch.
 */
object ThirdPartyModelFetcher {
    private const val MAX_RESPONSE_BYTES = 4 * 1024 * 1024
    private const val AUTO_ENABLE_THRESHOLD = 8

    private val json = Json { ignoreUnknownKeys = true }

    fun buildModelsEndpointUrl(baseUrl: String): String {
        val base = normalizeOpenAiBaseUrl(baseUrl)
        require(base.isNotEmpty()) { "Base URL 不能为空" }
        val uri = runCatching { URI(base) }.getOrNull()
            ?: throw IllegalArgumentException("Base URL 格式无效：$base")
        val scheme = uri.scheme?.lowercase()
        require(scheme == "http" || scheme == "https") {
            "Base URL 必须以 http:// 或 https:// 开头"
        }
        require(!uri.host.isNullOrBlank()) { "Base URL 缺少主机名" }
        return "$base/models"
    }

    suspend fun fetchModels(
        baseUrl: String,
        apiKey: String?
    ): Result<List<ThirdPartyModelEntry>> = withContext(Dispatchers.IO) {
        runCatching {
            val endpoint = buildModelsEndpointUrl(baseUrl)
            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 15_000
                readTimeout = 20_000
                instanceFollowRedirects = true
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "DSHN/1.0")
                val key = apiKey?.trim().orEmpty()
                if (key.isNotEmpty()) {
                    setRequestProperty("Authorization", "Bearer $key")
                }
            }
            try {
                val status = conn.responseCode
                val stream = if (status in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
                val body = stream?.use { readBoundedUtf8(it, MAX_RESPONSE_BYTES) }.orEmpty()
                if (status !in 200..299) {
                    val snippet = extractErrorMessage(body).ifBlank { body.take(200).trim() }
                    val hint = when (status) {
                        401, 403 -> "认证失败（HTTP $status），请检查第三方 API Key 是否正确"
                        404 -> "未找到 /models 接口（HTTP 404），请确认 Base URL（通常以 /v1 结尾），或手动添加模型 ID"
                        429 -> "请求频率受限（HTTP 429），请稍后重试"
                        else -> "拉取模型失败（HTTP $status）"
                    }
                    throw IllegalStateException(if (snippet.isNotBlank()) "$hint：$snippet" else hint)
                }
                val parsed = parseModelsResponse(body)
                if (parsed.isEmpty()) {
                    throw IllegalStateException("接口返回成功但未解析到任何模型，请检查接口格式或手动添加模型 ID")
                }
                parsed
            } finally {
                conn.disconnect()
            }
        }
    }

    fun parseModelsResponse(body: String): List<ThirdPartyModelEntry> {
        val root = runCatching { json.parseToJsonElement(body) }.getOrElse { err ->
            throw IllegalStateException("返回内容不是有效的 JSON：${err.message}")
        }
        val items: List<JsonElement> = when (root) {
            is JsonArray -> root.toList()
            is JsonObject -> {
                val dataEl = root["data"]
                val modelsEl = root["models"]
                when {
                    dataEl is JsonArray -> dataEl.toList()
                    modelsEl is JsonArray -> modelsEl.toList()
                    modelsEl is JsonObject -> modelsEl.entries.map { (k, v) ->
                        if (v is JsonObject && v["id"] == null) {
                            JsonObject(v + ("id" to JsonPrimitive(k)))
                        } else {
                            v
                        }
                    }
                    else -> emptyList()
                }
            }
            else -> emptyList()
        }

        val seen = LinkedHashMap<String, ThirdPartyModelEntry>()
        for (item in items) {
            val entry = parseSingleModelElement(item) ?: continue
            if (entry.id !in seen) {
                seen[entry.id] = entry
            }
        }
        return seen.values.sortedBy { it.id.lowercase() }
    }

    private fun parseSingleModelElement(el: JsonElement): ThirdPartyModelEntry? {
        if (el is JsonPrimitive && el.isString) {
            val id = el.content.trim()
            return if (id.isNotEmpty()) ThirdPartyModelEntry(id = id, name = id, enabled = false) else null
        }
        val obj = el as? JsonObject ?: return null
        val rawId = obj["id"]?.jsonPrimitive?.contentOrNull?.trim()
            ?: obj["name"]?.jsonPrimitive?.contentOrNull?.trim()?.removePrefix("models/")
            ?: return null
        if (rawId.isEmpty()) return null

        val displayName = obj["display_name"]?.jsonPrimitive?.contentOrNull?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: obj["displayName"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            ?: obj["name"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() && !it.startsWith("models/") }
            ?: rawId

        val contextWindow = firstPositiveInt(
            obj,
            "context_window",
            "context_length",
            "contextWindow",
            "input_token_limit",
            "inputTokenLimit",
            "max_model_len"
        )
        val maxTokens = firstPositiveInt(
            obj,
            "max_tokens",
            "max_output_tokens",
            "maxTokens",
            "output_token_limit",
            "outputTokenLimit"
        )
        val supportsImage = detectModality(obj, "image", flagKeys = listOf("vision", "supports_vision"))
        val supportsAudio = detectModality(obj, "audio", flagKeys = listOf("audio", "supports_audio"))
        val supportsReasoning = detectBooleanFlag(obj, "reasoning", "supports_reasoning", "thinking")

        return ModelCapabilityCatalog.enrichFetchedModel(
            ThirdPartyModelEntry(
                id = rawId,
                name = displayName,
                enabled = false,
                contextWindow = contextWindow,
                maxTokens = maxTokens,
                supportsTools = true,
                supportsImage = supportsImage,
                supportsAudio = supportsAudio,
                supportsReasoning = supportsReasoning
            )
        )
    }

    private fun firstPositiveInt(obj: JsonObject, vararg keys: String): Int? {
        for (k in keys) {
            val v = runCatching { obj[k]?.jsonPrimitive?.intOrNull }.getOrNull()
            if (v != null && v > 0) return v
        }
        return null
    }

    private fun detectBooleanFlag(obj: JsonObject, vararg keys: String): Boolean {
        for (k in keys) {
            val v = runCatching { obj[k]?.jsonPrimitive?.booleanOrNull }.getOrNull()
            if (v == true) return true
        }
        return false
    }

    private fun detectModality(obj: JsonObject, modality: String, flagKeys: List<String>): Boolean {
        for (k in flagKeys) {
            val flag = runCatching { obj[k]?.jsonPrimitive?.booleanOrNull }.getOrNull()
            if (flag == true) return true
        }
        val modalities = runCatching {
            obj["input_modalities"]?.jsonArray
                ?: obj["input"]?.jsonArray
                ?: obj["architecture"]?.jsonObject?.get("input_modalities")?.jsonArray
        }.getOrNull()
        if (modalities != null) {
            return modalities.any {
                runCatching { it.jsonPrimitive.contentOrNull?.equals(modality, ignoreCase = true) == true }
                    .getOrDefault(false)
            }
        }
        return false
    }

    /**
     * Merges a newly fetched model catalog with the user's previous configuration:
     * - Preserves enabled/disabled selection for models the user already configured.
     * - Keeps any previously enabled custom/manual models even if omitted from `/models`.
     * - When no models were enabled yet and the catalog is small (<= 8 models), enables them by default;
     *   otherwise leaves newly discovered models unchecked so the user explicitly chooses which to expose.
     */
    fun mergeFetchedModels(
        existing: List<ThirdPartyModelEntry>,
        fetched: List<ThirdPartyModelEntry>
    ): List<ThirdPartyModelEntry> {
        val existingById = existing.associateBy { it.id }
        val hadAnyEnabled = existing.any { it.enabled }
        val autoEnableNew = !hadAnyEnabled && fetched.size <= AUTO_ENABLE_THRESHOLD

        val merged = LinkedHashMap<String, ThirdPartyModelEntry>()
        for (f in fetched) {
            val prev = existingById[f.id]
            merged[f.id] = if (prev != null) {
                f.copy(
                    name = if (prev.name != prev.id && prev.name.isNotBlank()) prev.name else f.name,
                    enabled = prev.enabled,
                    contextWindow = prev.contextWindow ?: f.contextWindow,
                    maxTokens = prev.maxTokens ?: f.maxTokens,
                    supportsTools = prev.supportsTools,
                    supportsImage = prev.supportsImage || f.supportsImage,
                    supportsAudio = prev.supportsAudio || f.supportsAudio,
                    supportsReasoning = prev.supportsReasoning || f.supportsReasoning,
                    compatMaxTokensField = prev.compatMaxTokensField,
                    compatSupportsStrictMode = prev.compatSupportsStrictMode,
                    compatSupportsDeveloperRole = prev.compatSupportsDeveloperRole,
                    compatSupportsStore = prev.compatSupportsStore
                )
            } else {
                f.copy(enabled = autoEnableNew)
            }
        }
        // Retain previously enabled manual models that were not returned by `/models`
        for (prev in existing) {
            if (prev.enabled && prev.id !in merged) {
                merged[prev.id] = prev
            }
        }
        return merged.values.sortedWith(
            compareByDescending<ThirdPartyModelEntry> { it.enabled }
                .thenBy { it.id.lowercase() }
        )
    }

    private fun extractErrorMessage(body: String): String {
        val root = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return ""
        val errObj = root["error"] as? JsonObject
        val fromErr = errObj?.get("message")?.jsonPrimitive?.contentOrNull?.trim()
        if (!fromErr.isNullOrBlank()) return fromErr.take(240)
        val directMsg = root["message"]?.jsonPrimitive?.contentOrNull?.trim()
        if (!directMsg.isNullOrBlank()) return directMsg.take(240)
        val errStr = (root["error"] as? JsonPrimitive)?.contentOrNull?.trim()
        return errStr?.take(240).orEmpty()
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
