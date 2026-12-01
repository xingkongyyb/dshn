package dev.dshn.feature.settings

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.dshn.app.bridge.RootAuthManager
import dev.dshn.app.bridge.RootAuthState
import dev.dshn.app.data.AcpApprovalPolicy
import dev.dshn.app.data.AppLocaleMode
import dev.dshn.app.data.AppSettings
import dev.dshn.app.data.AppThemeMode
import dev.dshn.app.data.BannerAction
import dev.dshn.app.data.ClipboardHelper
import dev.dshn.app.data.DEEPSEEK_DEFAULT_VISION_MODEL_ID
import dev.dshn.app.data.ModelCapabilityCatalog
import dev.dshn.app.data.ModelConfigTestReport
import dev.dshn.app.data.ModelConfigTester
import dev.dshn.app.data.PermissionTier
import dev.dshn.app.data.SettingsStore
import dev.dshn.app.data.StatusBannerBus
import dev.dshn.app.data.ThirdPartyModelEntry
import dev.dshn.app.data.ThirdPartyModelFetcher
import dev.dshn.app.data.ThirdPartyProviderConfig
import dev.dshn.app.data.normalizeOpenAiBaseUrl
import dev.dshn.app.data.sanitizeThirdPartyProviderId
import dev.dshn.app.runtime.DeepSeekAccountManager
import dev.dshn.app.runtime.DeepSeekAccountUiState
import dev.dshn.app.runtime.EnvInstallProgress
import dev.dshn.app.runtime.EnvManifest
import dev.dshn.app.runtime.EnvironmentCoordinator
import dev.dshn.app.runtime.GitPluginImporter
import dev.dshn.app.runtime.LocalPluginImporter
import dev.dshn.app.runtime.PluginsListSnapshot
import dev.dshn.app.runtime.RuntimeSessionCoordinator
import dev.dshn.app.runtime.RuntimeUiStatus
import dev.dshn.app.security.AuditLogger
import dev.dshn.app.security.RootCommandPolicy
import dev.dshn.app.security.RootPolicyMode
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class ThirdPartyFetchUiState(
    val loading: Boolean = false,
    val error: String? = null,
    val lastFetchedCount: Int? = null
)

data class ModelTestUiState(
    val open: Boolean = false,
    val running: Boolean = false,
    val targetProviderId: String? = null, // null = official DeepSeek API Key
    val targetLabel: String = "",
    val modelId: String = "",
    val testTools: Boolean = true,
    val testVision: Boolean = false,
    val testAudio: Boolean = false,
    val report: ModelConfigTestReport? = null
)

class SettingsViewModel(
    private val settingsStore: SettingsStore,
    private val runtimeSessionCoordinator: RuntimeSessionCoordinator,
    private val environmentCoordinator: EnvironmentCoordinator,
    private val deepSeekAccountManager: DeepSeekAccountManager,
    private val rootAuthManager: RootAuthManager,
    private val auditLogger: AuditLogger,
    private val clipboardHelper: ClipboardHelper,
    private val statusBannerBus: StatusBannerBus
) : ViewModel() {

    val settings: StateFlow<AppSettings> = settingsStore.settings
    val hasApiKey: StateFlow<Boolean> = settingsStore.hasApiKey
    val hasDeepSeekAccount: StateFlow<Boolean> = settingsStore.hasDeepSeekAccount
    val hasConfiguredThirdPartyProvider: StateFlow<Boolean> = settingsStore.hasConfiguredThirdPartyProvider
    val hasAnyModelCredential: StateFlow<Boolean> = settingsStore.hasAnyModelCredential
    val deepSeekAccountState: StateFlow<DeepSeekAccountUiState> = deepSeekAccountManager.state
    val thirdPartyKeyMasks: StateFlow<Map<String, String>> = settingsStore.thirdPartyKeyMasks
    val apiKeyMasked: StateFlow<String?> = runtimeSessionCoordinator.apiKeyMasked
    val envManifest: StateFlow<EnvManifest> = environmentCoordinator.envManifest
    val envInstallProgress: StateFlow<EnvInstallProgress> = environmentCoordinator.envInstallProgress
    val runtimeStatus: StateFlow<RuntimeUiStatus> = runtimeSessionCoordinator.runtimeStatus
    val rootAuthState: StateFlow<RootAuthState> = rootAuthManager.state
    val pluginsSnapshot: StateFlow<PluginsListSnapshot?> = runtimeSessionCoordinator.pluginsSnapshot
    val pluginsLoading: StateFlow<Boolean> = runtimeSessionCoordinator.pluginsLoading
    val pluginsBusyName: StateFlow<String?> = runtimeSessionCoordinator.pluginsBusyName
    val pluginsError: StateFlow<String?> = runtimeSessionCoordinator.pluginsError
    val pluginsRestartRequired: StateFlow<Boolean> = runtimeSessionCoordinator.pluginsRestartRequired

    private val _localPluginStagingBytes = MutableStateFlow(0L)
    val localPluginStagingBytes: StateFlow<Long> = _localPluginStagingBytes.asStateFlow()

    // Guards importGitPlugin/importLocalPlugin against a fast double-tap on the install confirm
    // dialog: runtimeSessionCoordinator's own busy guard only covers the final bridge registration
    // call, leaving the earlier download/stage phase (which can take seconds) unguarded.
    private val pluginImportInFlight = AtomicBoolean(false)

    private val _thirdPartyFetchStates = MutableStateFlow<Map<String, ThirdPartyFetchUiState>>(emptyMap())
    val thirdPartyFetchStates: StateFlow<Map<String, ThirdPartyFetchUiState>> = _thirdPartyFetchStates.asStateFlow()

    private val _modelTestState = MutableStateFlow(ModelTestUiState())
    val modelTestState: StateFlow<ModelTestUiState> = _modelTestState.asStateFlow()

    fun onSettingsHomeEntered() {
        environmentCoordinator.refreshManifestOnly()
    }

    fun onModelSettingsEntered(isZh: Boolean = true) {
        runtimeSessionCoordinator.refreshApiKeyMask()
        if (settingsStore.hasDeepSeekAccount.value) {
            deepSeekAccountManager.refreshAccountDetails(isZh = isZh)
        }
    }

    // --- DeepSeek Official Account Login ---

    fun startDeepSeekAccountSignIn(isZh: Boolean, openBrowserUrl: (String) -> Unit) {
        deepSeekAccountManager.startSignIn(
            isZh = isZh,
            openBrowserUrl = openBrowserUrl,
            onSignedIn = {
                runtimeSessionCoordinator.syncModelProvidersAfterEdit(
                    triggerRestartHintIfRunning = false,
                    autoStartIfStopped = true
                )
            }
        )
    }

    fun cancelDeepSeekAccountSignIn() {
        deepSeekAccountManager.cancelSignIn()
    }

    fun refreshDeepSeekAccountDetails(isZh: Boolean) {
        deepSeekAccountManager.refreshAccountDetails(isZh = isZh)
    }

    fun signOutDeepSeekAccount(isZh: Boolean) {
        deepSeekAccountManager.signOut(
            isZh = isZh,
            onSignedOut = {
                runtimeSessionCoordinator.syncModelProvidersAfterEdit(triggerRestartHintIfRunning = false)
            }
        )
    }

    // --- Third-Party OpenAI-Compatible Providers (Manual Model Fetching Only) ---

    fun addThirdPartyProvider(displayName: String, baseUrl: String, apiKey: String): String? {
        val cleanName = displayName.trim()
        val cleanUrl = normalizeOpenAiBaseUrl(baseUrl)
        if (cleanName.isEmpty()) {
            statusBannerBus.showLocalized("请填写服务商名称", "Please enter a provider name")
            return null
        }
        if (cleanUrl.isEmpty() || (!cleanUrl.startsWith("http://") && !cleanUrl.startsWith("https://"))) {
            statusBannerBus.showLocalized(
                "Base URL 必须以 http:// 或 https:// 开头",
                "Base URL must start with http:// or https://"
            )
            return null
        }
        val existingIds = settingsStore.current().thirdPartyProviders.map { it.id }.toSet()
        val id = sanitizeThirdPartyProviderId(cleanName, existingIds)
        val entry = ThirdPartyProviderConfig(
            id = id,
            displayName = cleanName,
            baseUrl = cleanUrl,
            enabled = true,
            models = emptyList()
        )
        settingsStore.update { cur ->
            cur.copy(thirdPartyProviders = cur.thirdPartyProviders + entry)
        }
        if (apiKey.isNotBlank()) {
            settingsStore.setThirdPartyApiKey(id, apiKey)
        }
        statusBannerBus.showLocalized(
            "已添加「$cleanName」，请点击「拉取模型列表」或手动添加模型 ID",
            "Added \"$cleanName\". Tap \"Fetch models\" or add a model ID manually."
        )
        return id
    }

    fun updateThirdPartyProvider(
        providerId: String,
        displayName: String,
        baseUrl: String,
        newApiKey: String?,
        enabled: Boolean
    ) {
        val cleanName = displayName.trim()
        val cleanUrl = normalizeOpenAiBaseUrl(baseUrl)
        if (cleanName.isEmpty() || cleanUrl.isEmpty()) {
            statusBannerBus.showLocalized("名称与 Base URL 不能为空", "Name and Base URL are required")
            return
        }
        settingsStore.update { cur ->
            cur.copy(
                thirdPartyProviders = cur.thirdPartyProviders.map { p ->
                    if (p.id == providerId) {
                        p.copy(displayName = cleanName, baseUrl = cleanUrl, enabled = enabled)
                    } else {
                        p
                    }
                }
            )
        }
        if (!newApiKey.isNullOrBlank()) {
            settingsStore.setThirdPartyApiKey(providerId, newApiKey)
        }
        statusBannerBus.showLocalized("已保存第三方接口设置", "Third-party provider saved")
        runtimeSessionCoordinator.syncModelProvidersAfterEdit(
            triggerRestartHintIfRunning = true,
            autoStartIfStopped = true
        )
    }

    fun setThirdPartyProviderEnabled(providerId: String, enabled: Boolean) {
        settingsStore.update { cur ->
            cur.copy(
                thirdPartyProviders = cur.thirdPartyProviders.map { p ->
                    if (p.id == providerId) p.copy(enabled = enabled) else p
                }
            )
        }
        runtimeSessionCoordinator.syncModelProvidersAfterEdit(
            triggerRestartHintIfRunning = true,
            autoStartIfStopped = enabled
        )
    }

    fun saveThirdPartyApiKey(providerId: String, rawKey: String) {
        settingsStore.setThirdPartyApiKey(providerId, rawKey)
        statusBannerBus.showLocalized(
            if (rawKey.isBlank()) "已清除该第三方 API Key" else "第三方 API Key 已独立加密保存",
            if (rawKey.isBlank()) "Third-party API key cleared" else "Third-party API key saved (encrypted)"
        )
        runtimeSessionCoordinator.syncModelProvidersAfterEdit(
            triggerRestartHintIfRunning = true,
            autoStartIfStopped = rawKey.isNotBlank()
        )
    }

    fun deleteThirdPartyProvider(providerId: String) {
        settingsStore.update { cur ->
            cur.copy(thirdPartyProviders = cur.thirdPartyProviders.filterNot { it.id == providerId })
        }
        settingsStore.removeThirdPartyApiKey(providerId)
        _thirdPartyFetchStates.value = _thirdPartyFetchStates.value - providerId
        statusBannerBus.showLocalized("已删除该第三方服务商", "Removed third-party provider")
        runtimeSessionCoordinator.syncModelProvidersAfterEdit(triggerRestartHintIfRunning = true)
    }

    /**
     * Explicitly triggered by the user clicking "拉取模型列表". Never called automatically.
     */
    fun fetchThirdPartyModelsManually(
        providerId: String,
        overrideBaseUrl: String? = null,
        overrideApiKey: String? = null
    ) {
        val provider = settingsStore.current().thirdPartyProviders.firstOrNull { it.id == providerId } ?: return
        val effectiveUrl = normalizeOpenAiBaseUrl(overrideBaseUrl?.takeIf { it.isNotBlank() } ?: provider.baseUrl)
        if (!overrideBaseUrl.isNullOrBlank() && effectiveUrl != provider.baseUrl) {
            settingsStore.update { cur ->
                cur.copy(
                    thirdPartyProviders = cur.thirdPartyProviders.map { p ->
                        if (p.id == providerId) p.copy(baseUrl = effectiveUrl) else p
                    }
                )
            }
        }
        if (!overrideApiKey.isNullOrBlank()) {
            settingsStore.setThirdPartyApiKey(providerId, overrideApiKey)
        }
        val effectiveKey = overrideApiKey?.trim()?.takeIf { it.isNotEmpty() }
            ?: settingsStore.getThirdPartyApiKey(providerId)

        _thirdPartyFetchStates.value = _thirdPartyFetchStates.value + (
            providerId to ThirdPartyFetchUiState(loading = true, error = null)
        )

        viewModelScope.launch(Dispatchers.IO) {
            val res = ThirdPartyModelFetcher.fetchModelsWithResolvedBaseUrl(effectiveUrl, effectiveKey)
            res.fold(
                onSuccess = { (fetched, resolvedBaseUrl) ->
                    val currentProvider = settingsStore.current().thirdPartyProviders
                        .firstOrNull { it.id == providerId } ?: return@fold
                    val merged = ThirdPartyModelFetcher.mergeFetchedModels(currentProvider.models, fetched)
                    val enabledCount = merged.count { it.enabled }
                    val baseUrlAdjusted = resolvedBaseUrl.isNotBlank() && resolvedBaseUrl != currentProvider.baseUrl
                    settingsStore.update { cur ->
                        cur.copy(
                            thirdPartyProviders = cur.thirdPartyProviders.map { p ->
                                if (p.id == providerId) {
                                    p.copy(
                                        baseUrl = if (baseUrlAdjusted) resolvedBaseUrl else p.baseUrl,
                                        models = merged,
                                        lastFetchedAtMs = System.currentTimeMillis()
                                    )
                                } else {
                                    p
                                }
                            }
                        )
                    }
                    _thirdPartyFetchStates.value = _thirdPartyFetchStates.value + (
                        providerId to ThirdPartyFetchUiState(
                            loading = false,
                            error = null,
                            lastFetchedCount = fetched.size
                        )
                    )
                    statusBannerBus.showLocalized(
                        if (enabledCount > 0) {
                            "已拉取 ${fetched.size} 个模型（当前已启用 $enabledCount 个）"
                        } else {
                            "已拉取 ${fetched.size} 个模型，请勾选需要启用的模型"
                        },
                        if (enabledCount > 0) {
                            "Fetched ${fetched.size} model(s) ($enabledCount enabled)"
                        } else {
                            "Fetched ${fetched.size} model(s). Select the ones you want to enable."
                        }
                    )
                    if (enabledCount > 0) {
                        runtimeSessionCoordinator.syncModelProvidersAfterEdit(
                            triggerRestartHintIfRunning = true,
                            autoStartIfStopped = true
                        )
                    }
                },
                onFailure = { err ->
                    val msg = err.message ?: err.javaClass.simpleName
                    _thirdPartyFetchStates.value = _thirdPartyFetchStates.value + (
                        providerId to ThirdPartyFetchUiState(loading = false, error = msg)
                    )
                    statusBannerBus.showLocalized("拉取模型失败：$msg", "Failed to fetch models: $msg")
                }
            )
        }
    }

    fun toggleThirdPartyModelEnabled(providerId: String, modelId: String, enabled: Boolean) {
        settingsStore.update { cur ->
            cur.copy(
                thirdPartyProviders = cur.thirdPartyProviders.map { p ->
                    if (p.id != providerId) p
                    else p.copy(
                        models = p.models.map { m ->
                            if (m.id == modelId) m.copy(enabled = enabled) else m
                        }
                    )
                }
            )
        }
        runtimeSessionCoordinator.syncModelProvidersAfterEdit(
            triggerRestartHintIfRunning = false,
            autoStartIfStopped = enabled
        )
    }

    fun setFilteredThirdPartyModelsEnabled(providerId: String, enabled: Boolean, query: String) {
        val q = query.trim().lowercase()
        settingsStore.update { cur ->
            cur.copy(
                thirdPartyProviders = cur.thirdPartyProviders.map { p ->
                    if (p.id != providerId) p
                    else p.copy(
                        models = p.models.map { m ->
                            val matches = q.isEmpty() ||
                                m.id.lowercase().contains(q) ||
                                m.name.lowercase().contains(q)
                            if (matches) m.copy(enabled = enabled) else m
                        }
                    )
                }
            )
        }
        runtimeSessionCoordinator.syncModelProvidersAfterEdit(
            triggerRestartHintIfRunning = true,
            autoStartIfStopped = enabled
        )
    }

    fun addManualThirdPartyModel(providerId: String, modelId: String, supportsImage: Boolean = false) {
        val cleanId = modelId.trim()
        if (cleanId.isEmpty()) return
        settingsStore.update { cur ->
            cur.copy(
                thirdPartyProviders = cur.thirdPartyProviders.map { p ->
                    if (p.id != providerId) p
                    else {
                        val existing = p.models.firstOrNull { it.id == cleanId }
                        val nextModels = if (existing != null) {
                            p.models.map { m ->
                                if (m.id == cleanId) {
                                    ModelCapabilityCatalog.enrichFetchedModel(
                                        m.copy(enabled = true, supportsImage = m.supportsImage || supportsImage)
                                    )
                                } else {
                                    m
                                }
                            }
                        } else {
                            val enriched = ModelCapabilityCatalog.enrichFetchedModel(
                                ThirdPartyModelEntry(
                                    id = cleanId,
                                    name = cleanId,
                                    enabled = true,
                                    supportsImage = supportsImage
                                )
                            )
                            listOf(enriched) + p.models
                        }
                        p.copy(models = nextModels)
                    }
                }
            )
        }
        statusBannerBus.showLocalized("已添加并启用模型：$cleanId", "Added & enabled model: $cleanId")
        runtimeSessionCoordinator.syncModelProvidersAfterEdit(
            triggerRestartHintIfRunning = true,
            autoStartIfStopped = true
        )
    }

    fun updateThirdPartyModel(providerId: String, updated: ThirdPartyModelEntry) {
        val cleanId = updated.id.trim()
        if (cleanId.isEmpty()) return
        settingsStore.update { cur ->
            cur.copy(
                thirdPartyProviders = cur.thirdPartyProviders.map { p ->
                    if (p.id != providerId) p
                    else p.copy(
                        models = p.models.map { m ->
                            if (m.id == cleanId) updated.copy(id = cleanId, name = updated.name.trim().ifEmpty { cleanId })
                            else m
                        }
                    )
                }
            )
        }
        statusBannerBus.showLocalized(
            "已更新模型 $cleanId 的上下文与工具/多模态配置",
            "Updated context, tools & modality settings for $cleanId"
        )
        runtimeSessionCoordinator.syncModelProvidersAfterEdit(
            triggerRestartHintIfRunning = true,
            autoStartIfStopped = updated.enabled
        )
    }

    fun removeThirdPartyModel(providerId: String, modelId: String) {
        settingsStore.update { cur ->
            cur.copy(
                thirdPartyProviders = cur.thirdPartyProviders.map { p ->
                    if (p.id != providerId) p
                    else p.copy(models = p.models.filterNot { it.id == modelId })
                }
            )
        }
        runtimeSessionCoordinator.syncModelProvidersAfterEdit(triggerRestartHintIfRunning = true)
    }

    fun applyThirdPartyProvidersToRuntime() {
        runtimeSessionCoordinator.syncModelProvidersAfterEdit(
            triggerRestartHintIfRunning = true,
            autoStartIfStopped = true
        )
    }

    // --- Model Configuration Tester Tool ---

    fun openModelTesterForOfficial(modelId: String = DEEPSEEK_DEFAULT_VISION_MODEL_ID) {
        val cleanModel = modelId.trim().ifEmpty { DEEPSEEK_DEFAULT_VISION_MODEL_ID }
        _modelTestState.value = ModelTestUiState(
            open = true,
            running = false,
            targetProviderId = null,
            targetLabel = "DeepSeek Official API",
            modelId = cleanModel,
            testTools = true,
            testVision = cleanModel.contains("flash", ignoreCase = true),
            testAudio = true,
            report = null
        )
        runCurrentModelTest()
    }

    fun openModelTesterForThirdParty(providerId: String, modelId: String? = null) {
        val provider = settingsStore.current().thirdPartyProviders.firstOrNull { it.id == providerId } ?: return
        val chosen = provider.models.firstOrNull { it.id == modelId }
            ?: provider.enabledModels().firstOrNull()
            ?: provider.models.firstOrNull()
        val targetModelId = chosen?.id ?: modelId.orEmpty()
        _modelTestState.value = ModelTestUiState(
            open = true,
            running = false,
            targetProviderId = provider.id,
            targetLabel = provider.displayName,
            modelId = targetModelId,
            testTools = chosen?.supportsTools ?: true,
            testVision = chosen?.supportsImage ?: false,
            testAudio = chosen?.supportsAudio ?: false,
            report = null
        )
        if (targetModelId.isNotBlank()) {
            runCurrentModelTest()
        }
    }

    fun updateModelTestOptions(
        modelId: String? = null,
        testTools: Boolean? = null,
        testVision: Boolean? = null,
        testAudio: Boolean? = null
    ) {
        val cur = _modelTestState.value
        _modelTestState.value = cur.copy(
            modelId = modelId ?: cur.modelId,
            testTools = testTools ?: cur.testTools,
            testVision = testVision ?: cur.testVision,
            testAudio = testAudio ?: cur.testAudio
        )
    }

    fun runCurrentModelTest() {
        val cur = _modelTestState.value
        if (cur.running) return
        _modelTestState.value = cur.copy(running = true, report = null)
        viewModelScope.launch(Dispatchers.IO) {
            val report = if (cur.targetProviderId == null) {
                val baseUrl = settingsStore.current().deepseekBaseUrl?.takeIf { it.isNotBlank() }
                    ?: "https://api.deepseek.com"
                val key = settingsStore.getApiKey().orEmpty()
                val m = ModelCapabilityCatalog.enrichFetchedModel(
                    ThirdPartyModelEntry(
                        id = cur.modelId.trim().ifEmpty { DEEPSEEK_DEFAULT_VISION_MODEL_ID },
                        supportsImage = cur.testVision,
                        supportsAudio = cur.testAudio,
                        supportsTools = cur.testTools
                    )
                )
                ModelConfigTester.testOpenAiCompatibleModel(
                    targetLabel = cur.targetLabel,
                    baseUrl = baseUrl,
                    apiKey = key,
                    model = m,
                    testTools = cur.testTools,
                    testVision = cur.testVision,
                    testAudio = cur.testAudio,
                    isDeepSeekOfficial = true
                )
            } else {
                val provider = settingsStore.current().thirdPartyProviders
                    .firstOrNull { it.id == cur.targetProviderId }
                val key = settingsStore.getThirdPartyApiKey(cur.targetProviderId).orEmpty()
                val entry = provider?.models?.firstOrNull { it.id == cur.modelId.trim() }
                    ?: ModelCapabilityCatalog.enrichFetchedModel(
                        ThirdPartyModelEntry(
                            id = cur.modelId.trim(),
                            supportsTools = cur.testTools,
                            supportsImage = cur.testVision,
                            supportsAudio = cur.testAudio
                        )
                    )
                val testReport = ModelConfigTester.testOpenAiCompatibleModel(
                    targetLabel = provider?.displayName ?: cur.targetLabel,
                    baseUrl = provider?.baseUrl.orEmpty(),
                    apiKey = key,
                    model = entry,
                    testTools = cur.testTools,
                    testVision = cur.testVision,
                    testAudio = cur.testAudio,
                    isDeepSeekOfficial = false
                )
                // If a loopback https:// provider handshook over http:// during test, persist the
                // resolved http:// URL so DSH inside the container uses it too.
                if (provider != null &&
                    testReport.baseUrl.isNotBlank() &&
                    testReport.baseUrl != provider.baseUrl &&
                    testReport.baseUrl.startsWith("http://")
                ) {
                    settingsStore.update { s ->
                        s.copy(
                            thirdPartyProviders = s.thirdPartyProviders.map { p ->
                                if (p.id == provider.id) p.copy(baseUrl = testReport.baseUrl) else p
                            }
                        )
                    }
                    runtimeSessionCoordinator.syncModelProvidersAfterEdit(
                        triggerRestartHintIfRunning = true,
                        autoStartIfStopped = false
                    )
                }
                testReport
            }
            _modelTestState.value = _modelTestState.value.copy(running = false, report = report)
        }
    }

    fun applyModelTestSuggestedPatch() {
        val cur = _modelTestState.value
        val providerId = cur.targetProviderId ?: return
        val patch = cur.report?.suggestedPatch ?: return
        val modelId = cur.report.modelId
        val provider = settingsStore.current().thirdPartyProviders.firstOrNull { it.id == providerId } ?: return
        val existing = provider.models.firstOrNull { it.id == modelId } ?: return
        val updated = existing.copy(
            supportsTools = patch.supportsTools ?: existing.supportsTools,
            supportsImage = patch.supportsImage ?: existing.supportsImage,
            supportsAudio = patch.supportsAudio ?: existing.supportsAudio,
            compatMaxTokensField = patch.compatMaxTokensField ?: existing.compatMaxTokensField,
            compatSupportsStrictMode = patch.compatSupportsStrictMode ?: existing.compatSupportsStrictMode,
            compatSupportsDeveloperRole = patch.compatSupportsDeveloperRole ?: existing.compatSupportsDeveloperRole
        )
        updateThirdPartyModel(providerId, updated)
    }

    fun dismissModelTester() {
        _modelTestState.value = ModelTestUiState(open = false)
    }

    fun setThemeMode(mode: AppThemeMode) {
        updateSettings { it.copy(themeMode = mode) }
    }

    fun setLocaleMode(mode: AppLocaleMode) {
        updateSettings { it.copy(localeMode = mode) }
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        settingsStore.update(transform)
    }

    fun saveApiKey(
        key: String,
        autoStartRuntime: Boolean = true,
        onResult: (Boolean) -> Unit = {}
    ) {
        runtimeSessionCoordinator.saveApiKey(
            key = key,
            autoStartRuntime = autoStartRuntime,
            onResult = onResult
        )
    }

    fun saveEndpointAndSearchConfig(
        deepseekBaseUrl: String,
        deepseekSearchBaseUrl: String,
        webSearchProvider: String
    ) {
        updateSettings {
            it.copy(
                deepseekBaseUrl = deepseekBaseUrl.trim().ifEmpty { null },
                deepseekSearchBaseUrl = deepseekSearchBaseUrl.trim().ifEmpty { null },
                webSearchProvider = webSearchProvider.trim()
            )
        }
        statusBannerBus.showLocalized(
            "接口设置已保存，重启运行环境后生效",
            "Endpoint settings saved. Restart the runtime to apply.",
            BannerAction.RESTART_RUNTIME
        )
    }

    fun setPermissionTier(tier: PermissionTier, notify: Boolean = true) {
        if (settingsStore.current().permissionMode == tier) return
        updateSettings { it.copy(permissionMode = tier) }
        if (notify && runtimeSessionCoordinator.isRuntimeUsable()) {
            statusBannerBus.showLocalized(
                "执行权限已更改，重启运行环境后生效",
                "Permission tier changed. Restart the runtime to apply.",
                BannerAction.RESTART_RUNTIME
            )
        }
    }

    fun setAcpApprovalPolicy(policy: AcpApprovalPolicy) {
        runtimeSessionCoordinator.setAcpApprovalPolicy(policy)
    }

    fun saveWorkspaceSettings(defaultCwd: String, bindHostPath: String) {
        val before = settingsStore.current().extraWorkspaceBindHostPath
        val newBind = bindHostPath.trim().ifEmpty { null }
        updateSettings {
            it.copy(
                defaultCwd = defaultCwd.trim().ifEmpty { "/root" },
                extraWorkspaceBindHostPath = newBind
            )
        }
        if (before != newBind) {
            statusBannerBus.showLocalized(
                "工作区已保存，重启运行环境后生效",
                "Workspace saved. Restart the runtime to apply.",
                BannerAction.RESTART_RUNTIME
            )
        } else {
            statusBannerBus.showLocalized("已保存", "Saved")
        }
    }

    fun restartRuntime() {
        runtimeSessionCoordinator.restartRuntime()
    }

    fun startRuntimeAndAttach() {
        runtimeSessionCoordinator.startRuntimeAndAttach()
    }

    fun refreshPlugins() {
        runtimeSessionCoordinator.refreshPlugins()
        refreshLocalPluginStagingBytes()
    }

    fun refreshLocalPluginStagingBytes() {
        viewModelScope.launch(Dispatchers.IO) {
            _localPluginStagingBytes.value = LocalPluginImporter.stagingUsageBytes(environmentCoordinator.rootfsDir)
        }
    }

    fun clearLocalPluginStaging() {
        viewModelScope.launch(Dispatchers.IO) {
            val (count, freed) = LocalPluginImporter.clearStagingDir(environmentCoordinator.rootfsDir)
            _localPluginStagingBytes.value = LocalPluginImporter.stagingUsageBytes(environmentCoordinator.rootfsDir)
            val mb = String.format(java.util.Locale.US, "%.1f", freed / (1024.0 * 1024.0))
            statusBannerBus.showLocalized(
                if (count > 0) "已清理 $count 项本地插件暂存（释放 $mb MB）" else "本地插件暂存目录为空",
                if (count > 0) "Cleared $count staged local plugin item(s) ($mb MB freed)" else "Local plugin staging folder is empty"
            )
        }
    }

    fun setPluginEnabled(name: String, enabled: Boolean) {
        runtimeSessionCoordinator.setPluginEnabled(name, enabled)
    }

    fun installPlugin(spec: String, onCompleted: (Boolean) -> Unit = {}) {
        val trimmed = spec.trim()
        if (GitPluginImporter.looksLikeGitUrl(trimmed)) {
            importGitPlugin(url = trimmed, onCompleted = onCompleted)
            return
        }
        runtimeSessionCoordinator.installPlugin(trimmed, onCompleted)
    }

    fun importGitPlugin(
        url: String,
        ref: String = "",
        subdir: String = "",
        accessToken: String = "",
        onCompleted: (Boolean) -> Unit = {}
    ) {
        if (!environmentCoordinator.isRootfsReady()) {
            statusBannerBus.showLocalized(
                "运行环境尚未准备好，请先完成环境初始化",
                "Runtime environment is not ready yet"
            )
            onCompleted(false)
            return
        }
        // Ignore a second request (e.g. a fast double-tap on the install confirm dialog) while the
        // download/stage phase is in flight - runtimeSessionCoordinator's own busy guard only
        // covers the later bridge registration call, not this earlier phase.
        if (!pluginImportInFlight.compareAndSet(false, true)) {
            onCompleted(false)
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            var handedOffToInstall = false
            try {
                statusBannerBus.showLocalized(
                    "正在从 Git 仓库拉取插件包（无需容器内 git）…",
                    "Downloading plugin from Git repository…"
                )
                val staged = GitPluginImporter.stageFromGitSpec(
                    rootfs = environmentCoordinator.rootfsDir,
                    rawUrl = url,
                    ref = ref,
                    subdir = subdir,
                    accessToken = accessToken
                )
                _localPluginStagingBytes.value = LocalPluginImporter.stagingUsageBytes(environmentCoordinator.rootfsDir)
                staged.fold(
                    onSuccess = { item ->
                        handedOffToInstall = true
                        runtimeSessionCoordinator.installPlugin(item.containerPath) { ok ->
                            pluginImportInFlight.set(false)
                            viewModelScope.launch(Dispatchers.IO) {
                                if (!ok) {
                                    LocalPluginImporter.deleteStagedArtifact(item)
                                }
                                _localPluginStagingBytes.value =
                                    LocalPluginImporter.stagingUsageBytes(environmentCoordinator.rootfsDir)
                            }
                            onCompleted(ok)
                        }
                    },
                    onFailure = { err ->
                        statusBannerBus.showLocalized(
                            "Git 插件导入失败：${err.message}",
                            "Git plugin import failed: ${err.message}"
                        )
                        onCompleted(false)
                    }
                )
            } finally {
                if (!handedOffToInstall) {
                    pluginImportInFlight.set(false)
                }
            }
        }
    }

    fun importLocalPlugin(context: Context, uri: Uri) {
        if (!environmentCoordinator.isRootfsReady()) {
            statusBannerBus.showLocalized(
                "运行环境尚未准备好，请先完成环境初始化",
                "Runtime environment is not ready yet"
            )
            return
        }
        // Same double-tap guard as importGitPlugin (see comment there).
        if (!pluginImportInFlight.compareAndSet(false, true)) {
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            var handedOffToInstall = false
            try {
                statusBannerBus.showLocalized(
                    "正在导入本地插件包…",
                    "Importing local plugin package…"
                )
                val staged = LocalPluginImporter.stageLocalPluginUri(
                    context = context.applicationContext,
                    rootfs = environmentCoordinator.rootfsDir,
                    uri = uri
                )
                _localPluginStagingBytes.value = LocalPluginImporter.stagingUsageBytes(environmentCoordinator.rootfsDir)
                staged.fold(
                    onSuccess = { item ->
                        handedOffToInstall = true
                        runtimeSessionCoordinator.installPlugin(item.containerPath) { ok ->
                            pluginImportInFlight.set(false)
                            viewModelScope.launch(Dispatchers.IO) {
                                if (!ok) {
                                    // Failed installs leave no pnpm reference; remove staged files immediately.
                                    LocalPluginImporter.deleteStagedArtifact(item)
                                }
                                _localPluginStagingBytes.value =
                                    LocalPluginImporter.stagingUsageBytes(environmentCoordinator.rootfsDir)
                            }
                        }
                    },
                    onFailure = { err ->
                        statusBannerBus.showLocalized(
                            "本地插件导入失败：${err.message}",
                            "Local plugin import failed: ${err.message}"
                        )
                    }
                )
            } finally {
                if (!handedOffToInstall) {
                    pluginImportInFlight.set(false)
                }
            }
        }
    }

    fun removePlugin(name: String) {
        runtimeSessionCoordinator.removePlugin(name)
    }

    fun installPnpm() {
        runtimeSessionCoordinator.installPnpm()
    }

    fun applyPhantomProcessFixViaRoot() {
        viewModelScope.launch(Dispatchers.IO) {
            val ttl = settingsStore.current().rootSessionTtlMinutes
            if (!rootAuthManager.isAuthorized(ttl)) {
                statusBannerBus.showLocalized(
                    "请先授权 Root",
                    "Authorize Root first before applying Phantom Process fix."
                )
                return@launch
            }
            val argv = listOf(
                "/system/bin/device_config",
                "put",
                "activity_manager",
                "max_phantom_processes",
                "2147483647"
            )
            val decision = RootCommandPolicy.evaluate(argv, RootPolicyMode.ALLOWLIST_ONLY)
            if (decision !is RootCommandPolicy.PolicyDecision.Allowed) {
                statusBannerBus.showLocalized("策略拒绝了该命令", "Policy rejected phantom process fix.")
                return@launch
            }
            val res = runCatching {
                rootAuthManager.executeAllowed(decision, timeoutSec = 15L, ttlMinutes = ttl)
            }
            res.fold(
                onSuccess = { exec ->
                    auditLogger.log(
                        "root",
                        "phantom_process_fix",
                        if (exec.exitCode == 0) "allowed_once" else "error",
                        "Set max_phantom_processes=2147483647",
                        "exit=${exec.exitCode} ${exec.stderr.take(120)}"
                    )
                    statusBannerBus.showLocalized(
                        if (exec.exitCode == 0) {
                            "已解除幽灵进程数量限制"
                        } else {
                            "执行失败（exit=${exec.exitCode}）：${exec.stderr.take(120)}"
                        },
                        if (exec.exitCode == 0) {
                            "Phantom process limit disabled via Root."
                        } else {
                            "Phantom process fix exit=${exec.exitCode}: ${exec.stderr.take(120)}"
                        }
                    )
                },
                onFailure = { err ->
                    statusBannerBus.showLocalized(
                        "执行失败：${err.message}",
                        "Phantom process fix failed: ${err.message}"
                    )
                }
            )
        }
    }

    fun copyToClipboard(label: String, text: String) {
        clipboardHelper.copy(label, text)
    }

    class Factory(
        private val settingsStore: SettingsStore,
        private val runtimeSessionCoordinator: RuntimeSessionCoordinator,
        private val environmentCoordinator: EnvironmentCoordinator,
        private val deepSeekAccountManager: DeepSeekAccountManager,
        private val rootAuthManager: RootAuthManager,
        private val auditLogger: AuditLogger,
        private val clipboardHelper: ClipboardHelper,
        private val statusBannerBus: StatusBannerBus
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass.isAssignableFrom(SettingsViewModel::class.java))
            return SettingsViewModel(
                settingsStore = settingsStore,
                runtimeSessionCoordinator = runtimeSessionCoordinator,
                environmentCoordinator = environmentCoordinator,
                deepSeekAccountManager = deepSeekAccountManager,
                rootAuthManager = rootAuthManager,
                auditLogger = auditLogger,
                clipboardHelper = clipboardHelper,
                statusBannerBus = statusBannerBus
            ) as T
        }
    }
}
