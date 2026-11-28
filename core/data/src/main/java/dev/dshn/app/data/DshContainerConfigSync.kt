package dev.dshn.app.data

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File

/**
 * Generates and atomically writes DSH container configuration files for:
 * 1. `/root/.dsh/.credentials.yaml` (`dsh-credentials-local` hot-reloaded credential store)
 *    holding DeepSeek Official Account OAuth grant & device ID, plus third-party API key refs.
 * 2. `/root/.dsh/dshn-providers.patch.yml` (Cordis `--patch` overlay)
 *    configuring `llm-pi-ai` with user-enabled third-party OpenAI-compatible providers/models
 *    and fallback `acp` default provider routing when DeepSeek Official API Key is not set.
 *
 * Official DeepSeek API Key (`/root/.dsh/api_key`) is intentionally untouched by this class.
 */
object DshContainerConfigSync {
    const val CREDENTIALS_YAML_NAME = ".credentials.yaml"
    const val PROVIDERS_PATCH_NAME = "dshn-providers.patch.yml"

    const val RECORD_ACCOUNT_DEFAULT = "deepseek-account-platform/default"
    const val RECORD_ACCOUNT_DEVICE = "deepseek-account-platform/device"

    fun activeThirdPartyProviders(
        providers: List<ThirdPartyProviderConfig>,
        apiKeys: Map<String, String>
    ): List<ThirdPartyProviderConfig> = providers.filter { p ->
        p.enabled &&
            normalizeOpenAiBaseUrl(p.baseUrl).isNotBlank() &&
            !apiKeys[p.id].isNullOrBlank() &&
            p.enabledModels().isNotEmpty()
    }

    /**
     * Renders `/root/.dsh/.credentials.yaml` matching `@deepseek-ai/dsh-credentials-local` schema.
     */
    fun renderCredentialsYaml(
        grant: DeepSeekAccountGrant?,
        deviceId: String?,
        providers: List<ThirdPartyProviderConfig>,
        thirdPartyApiKeys: Map<String, String>
    ): String {
        val refs = linkedMapOf<String, String>()
        // Include all saved third-party keys (sorted stably) so refs stay available for llm-pi-ai.
        val knownProviderIds = providers.map { it.id }.toSet()
        for ((providerId, key) in thirdPartyApiKeys.entries.sortedBy { it.key }) {
            val trimmed = key.trim()
            if (trimmed.isNotEmpty() && (knownProviderIds.isEmpty() || providerId in knownProviderIds)) {
                refs[thirdPartyApiKeyEnvRef(providerId)] = trimmed
            }
        }

        val cleanGrant = grant?.takeIf { it.token.isNotBlank() }
        val effectiveDeviceId = cleanGrant?.deviceId?.takeIf { it.isNotBlank() }
            ?: deviceId?.takeIf { it.isNotBlank() }

        return buildString {
            append("version: 1\n")
            if (refs.isEmpty()) {
                append("refs: {}\n")
            } else {
                append("refs:\n")
                for ((refKey, refVal) in refs) {
                    append("  ").append(refKey).append(": ").append(yamlQuote(refVal)).append('\n')
                }
            }
            if (cleanGrant == null && effectiveDeviceId == null) {
                append("records: {}\n")
            } else {
                append("records:\n")
                if (cleanGrant != null) {
                    val issuer = cleanGrant.issuer.trim().ifEmpty { DEEPSEEK_PLATFORM_ORIGIN }
                    append("  ").append(yamlQuote(RECORD_ACCOUNT_DEFAULT)).append(":\n")
                    append("    kind: \"grant\"\n")
                    append("    payload:\n")
                    append("      version: 1\n")
                    append("      token: ").append(yamlQuote(cleanGrant.token.trim())).append('\n')
                    append("      issuer: ").append(yamlQuote(issuer)).append('\n')
                }
                if (effectiveDeviceId != null) {
                    append("  ").append(yamlQuote(RECORD_ACCOUNT_DEVICE)).append(":\n")
                    append("    kind: \"grant\"\n")
                    append("    payload:\n")
                    append("      id: ").append(yamlQuote(effectiveDeviceId)).append('\n')
                }
            }
        }
    }

    /**
     * Renders `/root/.dsh/dshn-providers.patch.yml` consumed by `dsh --patch`.
     *
     * Rules:
     * - Official DeepSeek API Key (`hasOfficialApiKey == true`): never override `acp` default row.
     * - Official API Key absent + DeepSeek Account signed in: set `acp` default to `deepseek-account` / `deepseek-flash`.
     * - Official API Key absent + DeepSeek Account absent + enabled third-party provider ready:
     *   set `acp` default to the first ready third-party provider & its first enabled model.
     * - Whenever any third-party provider is ready, register `llm-pi-ai` with `providers` map.
     */
    fun renderProvidersPatchYaml(
        providers: List<ThirdPartyProviderConfig>,
        thirdPartyApiKeys: Map<String, String>,
        hasOfficialApiKey: Boolean,
        hasDeepSeekAccount: Boolean
    ): String {
        val active = activeThirdPartyProviders(providers, thirdPartyApiKeys)
        val needAcpOverride = !hasOfficialApiKey && (hasDeepSeekAccount || active.isNotEmpty())

        if (active.isEmpty() && !needAcpOverride) {
            return "[]\n"
        }

        return buildString {
            if (active.isNotEmpty()) {
                append("- id: llm-pi-ai\n")
                append("  config:\n")
                append("    providers:\n")
                for (p in active) {
                    val normalizedUrl = normalizeOpenAiBaseUrl(p.baseUrl)
                    val envRef = thirdPartyApiKeyEnvRef(p.id)
                    val displayName = p.displayName.trim().ifEmpty { p.id }
                    append("      ").append(yamlQuote(p.id)).append(":\n")
                    append("        displayName: ").append(yamlQuote(displayName)).append('\n')
                    append("        api: \"openai-completions\"\n")
                    append("        baseURL: ").append(yamlQuote(normalizedUrl)).append('\n')
                    append("        apiKeyEnv: ").append(yamlQuote(envRef)).append('\n')
                    append("        defaultInput:\n")
                    append("          - \"text\"\n")
                    append("        models:\n")
                    for (m in p.enabledModels()) {
                        append("          - id: ").append(yamlQuote(m.id.trim())).append('\n')
                        val mName = m.name.trim().ifEmpty { m.id.trim() }
                        append("            name: ").append(yamlQuote(mName)).append('\n')
                        if (m.supportsImage) {
                            append("            input:\n")
                            append("              - \"text\"\n")
                            append("              - \"image\"\n")
                        }
                        if (m.contextWindow != null && m.contextWindow > 0) {
                            append("            contextWindow: ").append(m.contextWindow).append('\n')
                        }
                        if (m.maxTokens != null && m.maxTokens > 0) {
                            append("            maxTokens: ").append(m.maxTokens).append('\n')
                        }
                    }
                }
            }
            if (needAcpOverride) {
                val (defaultProvider, defaultModel) = if (hasDeepSeekAccount) {
                    DEEPSEEK_ACCOUNT_PROVIDER_ID to "deepseek-flash"
                } else {
                    val firstProvider = active.first()
                    firstProvider.id to firstProvider.enabledModels().first().id.trim()
                }
                append("- id: acp\n")
                append("  config:\n")
                append("    provider: ").append(yamlQuote(defaultProvider)).append('\n')
                append("    model: ").append(yamlQuote(defaultModel)).append('\n')
            }
        }
    }

    /**
     * Builds the JSON object payload matching `llm-pi-ai`'s `config.providers` schema,
     * used for live sync via `dshn-session-bridge.mjs` when runtime is already running.
     */
    fun buildPiAiProvidersJson(
        providers: List<ThirdPartyProviderConfig>,
        thirdPartyApiKeys: Map<String, String>
    ): JsonObject {
        val active = activeThirdPartyProviders(providers, thirdPartyApiKeys)
        return buildJsonObject {
            for (p in active) {
                val normalizedUrl = normalizeOpenAiBaseUrl(p.baseUrl)
                val envRef = thirdPartyApiKeyEnvRef(p.id)
                val displayName = p.displayName.trim().ifEmpty { p.id }
                put(p.id, buildJsonObject {
                    put("displayName", displayName)
                    put("api", "openai-completions")
                    put("baseURL", normalizedUrl)
                    put("apiKeyEnv", envRef)
                    put("defaultInput", JsonArray(listOf(JsonPrimitive("text"))))
                    put("models", buildJsonArray {
                        for (m in p.enabledModels()) {
                            add(buildJsonObject {
                                put("id", m.id.trim())
                                put("name", m.name.trim().ifEmpty { m.id.trim() })
                                if (m.supportsImage) {
                                    put("input", JsonArray(listOf(JsonPrimitive("text"), JsonPrimitive("image"))))
                                }
                                if (m.contextWindow != null && m.contextWindow > 0) {
                                    put("contextWindow", m.contextWindow)
                                }
                                if (m.maxTokens != null && m.maxTokens > 0) {
                                    put("maxTokens", m.maxTokens)
                                }
                            })
                        }
                    })
                })
            }
        }
    }

    /**
     * Atomically writes both `.credentials.yaml` (`0600`) and `dshn-providers.patch.yml` (`0600`)
     * into [dshHomeDir] (typically `files/linux/ubuntu/root/.dsh`).
     */
    fun syncToContainerDir(
        dshHomeDir: File,
        settings: AppSettings,
        hasOfficialApiKey: Boolean,
        grant: DeepSeekAccountGrant?,
        deviceId: String?,
        thirdPartyApiKeys: Map<String, String>
    ) {
        dshHomeDir.mkdirs()
        val credsYaml = renderCredentialsYaml(
            grant = grant,
            deviceId = deviceId,
            providers = settings.thirdPartyProviders,
            thirdPartyApiKeys = thirdPartyApiKeys
        )
        val credsFile = File(dshHomeDir, CREDENTIALS_YAML_NAME)
        atomicWriteOwnerOnly(credsFile, credsYaml)

        val patchYaml = renderProvidersPatchYaml(
            providers = settings.thirdPartyProviders,
            thirdPartyApiKeys = thirdPartyApiKeys,
            hasOfficialApiKey = hasOfficialApiKey,
            hasDeepSeekAccount = grant != null && grant.token.isNotBlank()
        )
        val patchFile = File(dshHomeDir, PROVIDERS_PATCH_NAME)
        atomicWriteOwnerOnly(patchFile, patchYaml)
    }

    /**
     * Returns environment variable pairs for active third-party providers so both
     * `.credentials.yaml` refs AND container `process.env` contain the keys.
     */
    fun buildThirdPartyEnvVars(
        providers: List<ThirdPartyProviderConfig>,
        thirdPartyApiKeys: Map<String, String>
    ): Map<String, String> {
        val out = linkedMapOf<String, String>()
        for (p in activeThirdPartyProviders(providers, thirdPartyApiKeys)) {
            val key = thirdPartyApiKeys[p.id]?.trim().orEmpty()
            if (key.isNotEmpty()) {
                out[thirdPartyApiKeyEnvRef(p.id)] = key
            }
        }
        return out
    }

    internal fun yamlQuote(value: String): String {
        val sb = StringBuilder(value.length + 2)
        sb.append('"')
        for (ch in value) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (ch.code < 0x20) {
                    sb.append(String.format("\\u%04x", ch.code))
                } else {
                    sb.append(ch)
                }
            }
        }
        sb.append('"')
        return sb.toString()
    }

    private fun atomicWriteOwnerOnly(target: File, content: String) {
        val bytes = content.toByteArray(Charsets.UTF_8)
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeBytes(bytes)
        setOwnerOnly(tmp)
        if (!tmp.renameTo(target)) {
            target.writeBytes(bytes)
            tmp.delete()
        }
        setOwnerOnly(target)
    }

    private fun setOwnerOnly(file: File) {
        file.setReadable(false, false)
        file.setReadable(true, true)
        file.setWritable(false, false)
        file.setWritable(true, true)
        file.setExecutable(false, false)
    }
}
