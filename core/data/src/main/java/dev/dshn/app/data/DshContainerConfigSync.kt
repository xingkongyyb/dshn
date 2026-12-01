package dev.dshn.app.data

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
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
 *    (explicit `contextWindow`, `maxTokens`, `input`, `reasoningEfforts`, and OpenAI `compat` flags
 *    for reliable tool calling) and setting `acp`'s startup default route to a real vision-capable
 *    model (`deepseek-flash` or vision-enabled third-party model) so `dsh-acp` advertises
 *    `promptCapabilities.image = true`.
 *
 * Official DeepSeek API Key (`/root/.dsh/api_key`) is intentionally untouched by this class.
 */
object DshContainerConfigSync {
    const val CREDENTIALS_YAML_NAME = ".credentials.yaml"
    const val PROVIDERS_PATCH_NAME = "dshn-providers.patch.yml"

    const val RECORD_ACCOUNT_DEFAULT = "deepseek-account-platform/default"
    const val RECORD_ACCOUNT_DEVICE = "deepseek-account-platform/device"
    const val LOOPBACK_PLACEHOLDER_API_KEY = "dshn-local"

    /**
     * Resolves the credential passed to DSH `llm-pi-ai` / Fast-Chat for a third-party provider.
     * Local loopback providers (e.g. `127.0.0.1` / `localhost` / `[::1]`) are allowed to operate
     * without a user-supplied API key by falling back to [LOOPBACK_PLACEHOLDER_API_KEY].
     */
    fun effectiveThirdPartyApiKey(
        provider: ThirdPartyProviderConfig,
        apiKeys: Map<String, String>
    ): String {
        val explicit = apiKeys[provider.id]?.trim().orEmpty()
        if (explicit.isNotEmpty()) return explicit
        return if (isLoopbackBaseUrl(provider.baseUrl)) LOOPBACK_PLACEHOLDER_API_KEY else ""
    }

    fun activeThirdPartyProviders(
        providers: List<ThirdPartyProviderConfig>,
        apiKeys: Map<String, String>
    ): List<ThirdPartyProviderConfig> = providers.filter { p ->
        p.enabled &&
            normalizeOpenAiBaseUrl(p.baseUrl).isNotBlank() &&
            effectiveThirdPartyApiKey(p, apiKeys).isNotEmpty() &&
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
        val knownProviderIds = providers.map { it.id }.toSet()
        for ((providerId, key) in thirdPartyApiKeys.entries.sortedBy { it.key }) {
            val trimmed = key.trim()
            if (trimmed.isNotEmpty() && (knownProviderIds.isEmpty() || providerId in knownProviderIds)) {
                refs[thirdPartyApiKeyEnvRef(providerId)] = trimmed
            }
        }
        // Keyless local loopback providers still need an env ref so DSH llm-pi-ai passes credential checks.
        for (p in providers.sortedBy { it.id }) {
            val refKey = thirdPartyApiKeyEnvRef(p.id)
            if (refKey !in refs && p.enabled && isLoopbackBaseUrl(p.baseUrl)) {
                refs[refKey] = LOOPBACK_PLACEHOLDER_API_KEY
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
     * Model-level `compat` switches that DSH's llm-pi-ai accepts for `api: "openai-completions"`
     * (the "offer" entries of its COMPLETIONS_COMPAT_GATE). A model-level switch outside this set makes
     * DSH mark that model invalid (INVALID_CONFIG): ACP then advertises imagePrompt=false and session/new
     * on that route fails with "Internal error". `supportsStrictTools`, for example, is Anthropic-only.
     */
    internal val OPENAI_COMPLETIONS_COMPAT_FIELDS: Set<String> = setOf(
        "supportsStore", "supportsDeveloperRole", "supportsReasoningEffort", "supportsUsageInStreaming",
        "supportsFinishReason", "maxTokensField", "requiresToolResultName", "requiresAssistantAfterToolResult",
        "requiresThinkingAsText", "requiresReasoningContentOnAssistantMessages", "thinkingFormat",
        "chatTemplateKwargs", "chatTemplateArgs", "supportsThinkingTokenBudget", "thinkingTokenBudgetField",
        "vllmPriority", "supportsStrictMode", "cacheControlFormat", "supportsLongCacheRetention"
    )

    /**
     * Resolves the default `acp` route written into `dshn-providers.patch.yml`:
     * - Official API key -> `deepseek-official` / `deepseek-flash` (vision-capable in DSH 0.2.2-rc.5,
     *   whereas upstream `dsh-acp-app` defaults to a route that may not advertise `supportsAcpImagePrompts`).
     * - DeepSeek Account signed in -> `deepseek-account` / `deepseek-flash`.
     * - Third-party providers only -> prefer the first enabled model with `supportsImage == true`
     *   so `dsh-acp` advertises `promptCapabilities.image = true`, else first enabled model.
     */
    internal fun resolveAcpDefaultRoute(
        activeThirdParty: List<ThirdPartyProviderConfig>,
        hasOfficialApiKey: Boolean,
        hasDeepSeekAccount: Boolean
    ): Pair<String, String>? = when {
        hasOfficialApiKey -> DEEPSEEK_OFFICIAL_API_PROVIDER_ID to DEEPSEEK_DEFAULT_VISION_MODEL_ID
        hasDeepSeekAccount -> DEEPSEEK_ACCOUNT_PROVIDER_ID to DEEPSEEK_DEFAULT_VISION_MODEL_ID
        activeThirdParty.isNotEmpty() -> {
            val visionPair = activeThirdParty.firstNotNullOfOrNull { p ->
                p.enabledModels().firstOrNull { it.supportsImage }?.let { m -> p.id to m.id.trim() }
            }
            visionPair ?: run {
                val first = activeThirdParty.first()
                first.id to first.enabledModels().first().id.trim()
            }
        }
        else -> null
    }

    /**
     * Renders `/root/.dsh/dshn-providers.patch.yml` consumed by `dsh --patch`.
     */
    fun renderProvidersPatchYaml(
        providers: List<ThirdPartyProviderConfig>,
        thirdPartyApiKeys: Map<String, String>,
        hasOfficialApiKey: Boolean,
        hasDeepSeekAccount: Boolean
    ): String {
        val active = activeThirdPartyProviders(providers, thirdPartyApiKeys)
        val acpRoute = resolveAcpDefaultRoute(active, hasOfficialApiKey, hasDeepSeekAccount)

        if (active.isEmpty() && acpRoute == null) {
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
                    append("        defaultContextWindow: ").append(ModelCapabilityCatalog.FALLBACK_CONTEXT_WINDOW).append('\n')
                    append("        defaultMaxTokens: ").append(ModelCapabilityCatalog.FALLBACK_MAX_TOKENS).append('\n')
                    append("        defaultInput:\n")
                    append("          - \"text\"\n")
                    append("        models:\n")
                    for (m in p.enabledModels()) {
                        val ctxWin = ModelCapabilityCatalog.effectiveContextWindow(m)
                        val maxTok = ModelCapabilityCatalog.effectiveMaxTokens(m)
                        val maxTokField = ModelCapabilityCatalog.effectiveMaxTokensField(m, normalizedUrl)
                        val devRole = ModelCapabilityCatalog.effectiveSupportsDeveloperRole(m, normalizedUrl)
                        append("          - id: ").append(yamlQuote(m.id.trim())).append('\n')
                        val mName = m.name.trim().ifEmpty { m.id.trim() }
                        append("            name: ").append(yamlQuote(mName)).append('\n')
                        append("            contextWindow: ").append(ctxWin).append('\n')
                        append("            maxTokens: ").append(maxTok).append('\n')
                        append("            input:\n")
                        append("              - \"text\"\n")
                        if (m.supportsImage) {
                            append("              - \"image\"\n")
                        }
                        if (m.supportsReasoning) {
                            append("            reasoningEfforts:\n")
                            append("              off: null\n")
                            append("              low: \"low\"\n")
                            append("              medium: \"medium\"\n")
                            append("              high: \"high\"\n")
                        } else {
                            append("            reasoningEfforts: false\n")
                        }
                        append("            compat:\n")
                        append("              supportsStore: ").append(m.compatSupportsStore).append('\n')
                        append("              supportsDeveloperRole: ").append(devRole).append('\n')
                        append("              supportsReasoningEffort: ").append(m.supportsReasoning).append('\n')
                        append("              supportsUsageInStreaming: true\n")
                        append("              supportsFinishReason: true\n")
                        append("              maxTokensField: ").append(yamlQuote(maxTokField)).append('\n')
                        append("              supportsStrictMode: ").append(m.compatSupportsStrictMode).append('\n')
                    }
                }
            }
            if (acpRoute != null) {
                append("- id: acp\n")
                append("  config:\n")
                append("    provider: ").append(yamlQuote(acpRoute.first)).append('\n')
                append("    model: ").append(yamlQuote(acpRoute.second)).append('\n')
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
                    put("defaultContextWindow", ModelCapabilityCatalog.FALLBACK_CONTEXT_WINDOW)
                    put("defaultMaxTokens", ModelCapabilityCatalog.FALLBACK_MAX_TOKENS)
                    put("defaultInput", JsonArray(listOf(JsonPrimitive("text"))))
                    put("models", buildJsonArray {
                        for (m in p.enabledModels()) {
                            val ctxWin = ModelCapabilityCatalog.effectiveContextWindow(m)
                            val maxTok = ModelCapabilityCatalog.effectiveMaxTokens(m)
                            val maxTokField = ModelCapabilityCatalog.effectiveMaxTokensField(m, normalizedUrl)
                            val devRole = ModelCapabilityCatalog.effectiveSupportsDeveloperRole(m, normalizedUrl)
                            add(buildJsonObject {
                                put("id", m.id.trim())
                                put("name", m.name.trim().ifEmpty { m.id.trim() })
                                put("contextWindow", ctxWin)
                                put("maxTokens", maxTok)
                                put(
                                    "input",
                                    JsonArray(
                                        if (m.supportsImage) listOf(JsonPrimitive("text"), JsonPrimitive("image"))
                                        else listOf(JsonPrimitive("text"))
                                    )
                                )
                                if (m.supportsReasoning) {
                                    put("reasoningEfforts", buildJsonObject {
                                        put("off", JsonNull)
                                        put("low", "low")
                                        put("medium", "medium")
                                        put("high", "high")
                                    })
                                } else {
                                    put("reasoningEfforts", false)
                                }
                                put("compat", buildJsonObject {
                                    put("supportsStore", m.compatSupportsStore)
                                    put("supportsDeveloperRole", devRole)
                                    put("supportsReasoningEffort", m.supportsReasoning)
                                    put("supportsUsageInStreaming", true)
                                    put("supportsFinishReason", true)
                                    put("maxTokensField", maxTokField)
                                    put("supportsStrictMode", m.compatSupportsStrictMode)
                                })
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

    fun buildThirdPartyEnvVars(
        providers: List<ThirdPartyProviderConfig>,
        thirdPartyApiKeys: Map<String, String>
    ): Map<String, String> {
        val out = linkedMapOf<String, String>()
        for (p in activeThirdPartyProviders(providers, thirdPartyApiKeys)) {
            val key = effectiveThirdPartyApiKey(p, thirdPartyApiKeys)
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
