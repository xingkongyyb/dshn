package dev.dshn.app.data

import kotlinx.serialization.Serializable
import java.util.Locale

const val DEEPSEEK_PLATFORM_ORIGIN = "https://platform.deepseek.com"
const val DEEPSEEK_ACCOUNT_PROVIDER_ID = "deepseek-account"
const val DEEPSEEK_OFFICIAL_API_PROVIDER_ID = "deepseek-official"
const val DEEPSEEK_DEFAULT_VISION_MODEL_ID = "deepseek-flash"

@Serializable
data class ThirdPartyModelEntry(
    val id: String,
    val name: String = id,
    val enabled: Boolean = true,
    val contextWindow: Int? = null,
    val maxTokens: Int? = null,
    val supportsTools: Boolean = true,
    val supportsImage: Boolean = false,
    val supportsAudio: Boolean = false,
    val supportsReasoning: Boolean = false,
    /** Optional override for `compat.maxTokensField`: "", "max_tokens", or "max_completion_tokens". */
    val compatMaxTokensField: String = "",
    /** Strict JSON schema mode on tool definitions. Default false for broad OpenAI gateway compatibility. */
    val compatSupportsStrictMode: Boolean = false,
    /** Optional override for `compat.supportsDeveloperRole`; null auto-detects from Base URL. */
    val compatSupportsDeveloperRole: Boolean? = null,
    /** Whether gateway accepts OpenAI `store` field. Default false for third-party compatibility. */
    val compatSupportsStore: Boolean = false
)

@Serializable
data class ThirdPartyProviderConfig(
    val id: String,
    val displayName: String,
    val baseUrl: String,
    val enabled: Boolean = true,
    val models: List<ThirdPartyModelEntry> = emptyList(),
    val lastFetchedAtMs: Long = 0L
) {
    fun enabledModels(): List<ThirdPartyModelEntry> =
        models.filter { it.enabled && it.id.isNotBlank() }
}

@Serializable
data class DeepSeekAccountGrant(
    val token: String,
    val issuer: String = DEEPSEEK_PLATFORM_ORIGIN,
    val deviceId: String,
    val userId: String? = null,
    val displayName: String? = null,
    val contact: String? = null
) {
    fun toSummary(): DeepSeekAccountSummary = DeepSeekAccountSummary(
        userId = userId,
        displayName = displayName,
        contact = contact,
        issuer = issuer
    )
}

@Serializable
data class DeepSeekAccountSummary(
    val userId: String? = null,
    val displayName: String? = null,
    val contact: String? = null,
    val issuer: String = DEEPSEEK_PLATFORM_ORIGIN
)

/**
 * Produces a valid POSIX env var / DSH credential ref name for a third-party OpenAI provider.
 * Always prefixed with `DSHN_TP_` and suffixed with `_API_KEY` so it never collides with
 * `DEEPSEEK_API_KEY` or system variables.
 */
fun thirdPartyApiKeyEnvRef(providerId: String): String {
    val body = providerId
        .removePrefix("dshn-tp-")
        .uppercase(Locale.US)
        .replace(Regex("[^A-Z0-9]+"), "_")
        .trim('_')
        .ifEmpty { "CUSTOM" }
        .take(40)
    return "DSHN_TP_${body}_API_KEY"
}

/**
 * Generates a unique provider ID prefixed with `dshn-tp-` so it never collides with built-in
 * `deepseek`, `deepseek-official`, `deepseek-account`, or pi-ai catalog provider IDs (`openai`, `google`, etc.).
 */
fun sanitizeThirdPartyProviderId(rawName: String, existingIds: Set<String>): String {
    val slug = rawName
        .lowercase(Locale.US)
        .replace(Regex("[^a-z0-9]+"), "-")
        .trim('-')
        .take(28)
        .ifEmpty { "provider" }
    val base = if (slug.startsWith("dshn-tp-")) slug else "dshn-tp-$slug"
    if (base !in existingIds) return base
    var idx = 2
    while ("$base-$idx" in existingIds) idx++
    return "$base-$idx"
}

fun maskApiKey(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return ""
    if (trimmed.length <= 8) return "••••"
    val prefix = trimmed.take(4)
    val suffix = trimmed.takeLast(4)
    return "$prefix••••$suffix"
}
