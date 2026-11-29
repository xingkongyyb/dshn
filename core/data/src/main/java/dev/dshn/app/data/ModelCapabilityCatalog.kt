package dev.dshn.app.data

import java.net.URI

data class InferredModelDefaults(
    val contextWindow: Int,
    val maxTokens: Int,
    val supportsTools: Boolean = true,
    val supportsImage: Boolean = false,
    val supportsAudio: Boolean = false,
    val supportsReasoning: Boolean = false
)

/**
 * Infers sensible context window, output token ceiling, multimodal (vision/audio), reasoning,
 * and tool-calling defaults for third-party OpenAI-compatible models when `/models` omits them.
 * Prevents `llm-pi-ai` from falling back to `1,000,000` context / `128,000` maxTokens which
 * many third-party OpenAI gateways reject.
 */
object ModelCapabilityCatalog {
    const val FALLBACK_CONTEXT_WINDOW = 128_000
    const val FALLBACK_MAX_TOKENS = 8_192

    fun isOfficialOpenAiHost(baseUrl: String): Boolean {
        val host = runCatching { URI(normalizeOpenAiBaseUrl(baseUrl)).host?.lowercase() }.getOrNull().orEmpty()
        return host == "api.openai.com" || host.endsWith(".openai.azure.com")
    }

    fun inferDefaults(modelId: String): InferredModelDefaults {
        val id = modelId.trim().lowercase()
        val bare = id.substringAfterLast('/')
        return when {
            // Google Gemini 2.x / 3.x (1M context, vision + audio + tools + reasoning)
            bare.startsWith("gemini-3") || bare.startsWith("gemini-2.5") -> InferredModelDefaults(
                contextWindow = 1_048_576,
                maxTokens = 65_536,
                supportsTools = true,
                supportsImage = true,
                supportsAudio = true,
                supportsReasoning = !bare.contains("flash-lite")
            )
            bare.startsWith("gemini-2.0") || bare.startsWith("gemini-1.5") -> InferredModelDefaults(
                contextWindow = 1_048_576,
                maxTokens = 8_192,
                supportsTools = true,
                supportsImage = true,
                supportsAudio = true,
                supportsReasoning = bare.contains("thinking")
            )
            // OpenAI GPT-5 / GPT-4.1 / GPT-4o / o-series
            bare.startsWith("gpt-5") -> InferredModelDefaults(
                contextWindow = 400_000,
                maxTokens = 128_000,
                supportsTools = true,
                supportsImage = true,
                supportsAudio = bare.contains("audio") || bare.contains("realtime"),
                supportsReasoning = true
            )
            bare.startsWith("gpt-4.1") -> InferredModelDefaults(
                contextWindow = 1_047_576,
                maxTokens = 32_768,
                supportsTools = true,
                supportsImage = true,
                supportsAudio = false,
                supportsReasoning = false
            )
            bare.startsWith("gpt-4o") || bare.startsWith("chatgpt-4o") -> InferredModelDefaults(
                contextWindow = 128_000,
                maxTokens = 16_384,
                supportsTools = true,
                supportsImage = true,
                supportsAudio = bare.contains("audio") || bare.contains("realtime"),
                supportsReasoning = false
            )
            bare.startsWith("o3") || bare.startsWith("o4") || bare.startsWith("o1") -> InferredModelDefaults(
                contextWindow = 200_000,
                maxTokens = 100_000,
                supportsTools = true,
                supportsImage = !bare.startsWith("o1-mini") && !bare.startsWith("o3-mini"),
                supportsAudio = false,
                supportsReasoning = true
            )
            // Anthropic Claude 3.5 / 3.7 / 4 / Sonnet / Opus / Haiku
            bare.startsWith("claude-") -> InferredModelDefaults(
                contextWindow = 200_000,
                maxTokens = if (bare.contains("3-7") || bare.contains("3.7") || bare.contains("4") || bare.contains("sonnet-4") || bare.contains("opus-4")) 64_000 else 8_192,
                supportsTools = true,
                supportsImage = true,
                supportsAudio = false,
                supportsReasoning = bare.contains("3-7") || bare.contains("3.7") || bare.contains("4")
            )
            // DeepSeek models via third-party proxies
            bare.contains("deepseek-r1") || bare.contains("deepseek-reasoner") -> InferredModelDefaults(
                contextWindow = 128_000,
                maxTokens = 32_768,
                supportsTools = true,
                supportsImage = false,
                supportsAudio = false,
                supportsReasoning = true
            )
            bare.contains("deepseek-flash") || bare.contains("deepseek-v4") -> InferredModelDefaults(
                contextWindow = 128_000,
                maxTokens = 32_768,
                supportsTools = true,
                supportsImage = bare.contains("flash"),
                supportsAudio = false,
                supportsReasoning = true
            )
            bare.contains("deepseek") -> InferredModelDefaults(
                contextWindow = 128_000,
                maxTokens = 8_192,
                supportsTools = true,
                supportsImage = false,
                supportsAudio = false,
                supportsReasoning = bare.contains("reason") || bare.contains("think")
            )
            // Qwen family (VL / Omni / QwQ / Qwen3 / Qwen2.5)
            bare.contains("qwen") -> {
                val isOmni = bare.contains("omni")
                val isVl = isOmni || bare.contains("-vl") || bare.contains("vl-") || bare.endsWith("vl") || bare.contains("vision")
                val isReason = bare.contains("qwq") || bare.contains("qwen3") || bare.contains("thinking")
                InferredModelDefaults(
                    contextWindow = 128_000,
                    maxTokens = 8_192,
                    supportsTools = true,
                    supportsImage = isVl,
                    supportsAudio = isOmni || bare.contains("audio"),
                    supportsReasoning = isReason
                )
            }
            // Zhipu GLM-4 / 4V / 4.5
            bare.startsWith("glm-4") || bare.startsWith("glm-5") -> InferredModelDefaults(
                contextWindow = 128_000,
                maxTokens = 8_192,
                supportsTools = true,
                supportsImage = bare.contains("4v") || bare.contains("vision") || bare.contains("4.5v") || bare.contains("4.1v"),
                supportsAudio = bare.contains("voice") || bare.contains("audio"),
                supportsReasoning = bare.contains("z1") || bare.contains("4.5") || bare.contains("thinking")
            )
            // Moonshot Kimi / Doubao / Grok
            bare.startsWith("kimi-") || bare.startsWith("moonshot-") -> InferredModelDefaults(
                contextWindow = if (bare.contains("k2")) 256_000 else 128_000,
                maxTokens = 16_384,
                supportsTools = true,
                supportsImage = bare.contains("vision") || bare.contains("vl") || bare.contains("k2.5"),
                supportsAudio = false,
                supportsReasoning = bare.contains("thinking") || bare.contains("k2")
            )
            bare.startsWith("grok-") -> InferredModelDefaults(
                contextWindow = 131_072,
                maxTokens = 16_384,
                supportsTools = true,
                supportsImage = bare.contains("vision") || bare.contains("grok-2") || bare.contains("grok-3") || bare.contains("grok-4"),
                supportsAudio = false,
                supportsReasoning = bare.contains("mini") || bare.contains("think") || bare.contains("grok-3") || bare.contains("grok-4")
            )
            bare.startsWith("doubao-") || bare.startsWith("ep-") -> InferredModelDefaults(
                contextWindow = 128_000,
                maxTokens = 8_192,
                supportsTools = true,
                supportsImage = bare.contains("vision") || bare.contains("1-5-thinking") || bare.contains("1.5-thinking") || bare.contains("1.6"),
                supportsAudio = bare.contains("audio") || bare.contains("omni"),
                supportsReasoning = bare.contains("thinking") || bare.contains("seed") || bare.contains("1.6")
            )
            // Generic heuristic from model name tokens
            else -> {
                val hasVisionToken = bare.contains("vision") || bare.contains("-vl") || bare.contains("vl-") ||
                    bare.contains("omni") || bare.contains("multimodal") || bare.contains("pixtral")
                val hasAudioToken = bare.contains("audio") || bare.contains("omni") || bare.contains("voice") || bare.contains("realtime")
                val hasReasonToken = bare.contains("reason") || bare.contains("think") || bare.contains("-r1") || bare.contains("qwq")
                InferredModelDefaults(
                    contextWindow = FALLBACK_CONTEXT_WINDOW,
                    maxTokens = FALLBACK_MAX_TOKENS,
                    supportsTools = true,
                    supportsImage = hasVisionToken,
                    supportsAudio = hasAudioToken,
                    supportsReasoning = hasReasonToken
                )
            }
        }
    }

    fun enrichFetchedModel(entry: ThirdPartyModelEntry): ThirdPartyModelEntry {
        val inferred = inferDefaults(entry.id)
        return entry.copy(
            contextWindow = entry.contextWindow?.takeIf { it > 0 } ?: inferred.contextWindow,
            maxTokens = entry.maxTokens?.takeIf { it > 0 } ?: inferred.maxTokens,
            supportsTools = entry.supportsTools,
            supportsImage = entry.supportsImage || inferred.supportsImage,
            supportsAudio = entry.supportsAudio || inferred.supportsAudio,
            supportsReasoning = entry.supportsReasoning || inferred.supportsReasoning
        )
    }

    fun effectiveContextWindow(entry: ThirdPartyModelEntry): Int =
        entry.contextWindow?.takeIf { it > 0 } ?: inferDefaults(entry.id).contextWindow

    fun effectiveMaxTokens(entry: ThirdPartyModelEntry): Int =
        entry.maxTokens?.takeIf { it > 0 } ?: inferDefaults(entry.id).maxTokens

    fun effectiveMaxTokensField(entry: ThirdPartyModelEntry, baseUrl: String): String {
        val explicit = entry.compatMaxTokensField.trim()
        if (explicit == "max_tokens" || explicit == "max_completion_tokens") return explicit
        return if (isOfficialOpenAiHost(baseUrl)) "max_completion_tokens" else "max_tokens"
    }

    fun effectiveSupportsDeveloperRole(entry: ThirdPartyModelEntry, baseUrl: String): Boolean =
        entry.compatSupportsDeveloperRole ?: isOfficialOpenAiHost(baseUrl)
}
