package dev.dshn.app.data

import android.content.Context
import dev.dshn.app.security.KeystoreCrypto
import dev.dshn.app.security.RootPolicyMode
import dev.dshn.app.security.SecretCipher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Locale
import java.util.UUID

@Serializable
enum class PermissionTier(val envValue: String, val displayName: String) {
    WORKSPACE_WRITE("workspace-write", "Workspace Write"),
    READ_ONLY("read-only", "Read Only"),
    DANGER_FULL_ACCESS("danger-full-access", "Full Access (Bash Enabled)")
}

@Serializable
enum class AcpApprovalPolicy {
    /** Ask once, then remember per-tool or per-chat grants without repeated popups (default). */
    REMEMBER_IN_SESSION,
    /** Automatically approve ACP tool permission requests without showing popups. */
    AUTO_APPROVE_ALL,
    /** Ask for confirmation on every ACP tool permission request. */
    ASK_EVERY_TIME
}

@Serializable
enum class AppThemeMode { SYSTEM, LIGHT, DARK }

@Serializable
enum class AppLocaleMode { SYSTEM, EN, ZH }

@Serializable
enum class AdbTransportMode { AUTO, PLAIN_TCP, TLS }

/**
 * Speech-to-text engine preference: AUTO prefers DeepSeek Cloud ASR and falls back to the Android
 * system recognizer when cloud ASR is unusable or fails; CLOUD/SYSTEM pin one engine explicitly.
 */
@Serializable
enum class AsrMode { AUTO, CLOUD, SYSTEM }

@Serializable
enum class VirtualDisplayResolutionPreset(
    val width: Int,
    val height: Int,
    val dpi: Int,
    val previewMaxWidth: Int,
    val labelZh: String,
    val labelEn: String
) {
    COMPACT_540P(540, 960, 210, 540, "540×960 极速", "540×960 Fast"),
    STANDARD_720P(720, 1280, 300, 540, "720×1280 标准", "720×1280 Balanced"),
    HD_900P(900, 1600, 360, 640, "900×1600 清晰", "900×1600 Sharp"),
    FHD_1080P(1080, 1920, 420, 720, "1080×1920 高清", "1080×1920 FHD"),
    LANDSCAPE_720P(1280, 720, 280, 720, "1280×720 横屏", "1280×720 Landscape")
}

fun resolveIsZhLocale(mode: AppLocaleMode): Boolean = when (mode) {
    AppLocaleMode.ZH -> true
    AppLocaleMode.EN -> false
    AppLocaleMode.SYSTEM -> Locale.getDefault().language.startsWith("zh")
}

@Serializable
data class AppSettings(
    val permissionMode: PermissionTier = PermissionTier.WORKSPACE_WRITE,
    val acpApprovalPolicy: AcpApprovalPolicy = AcpApprovalPolicy.REMEMBER_IN_SESSION,
    val selectedModel: String = "deepseek-flash",
    val reasoningEffort: String = "medium",
    val extraWorkspaceBindHostPath: String? = null,
    val bridgeEnabled: Boolean = false,
    val allowAccessibilityRead: Boolean = false,
    val allowAccessibilityControl: Boolean = false,
    val allowAdbBridge: Boolean = false,
    val allowRootBridge: Boolean = false,
    val allowVirtualDisplay: Boolean = false,
    val virtualDisplayPreset: VirtualDisplayResolutionPreset = VirtualDisplayResolutionPreset.STANDARD_720P,
    val rootPolicyMode: RootPolicyMode = RootPolicyMode.ALLOWLIST_ONLY,
    val rootSessionTtlMinutes: Int = 30,
    val customSuBinaryPath: String? = null,
    val requirePerCallConfirmation: Boolean = true,
    val wakeLockDuringTurn: Boolean = true,
    val autoRestartRuntime: Boolean = true,
    val themeMode: AppThemeMode = AppThemeMode.LIGHT,
    val localeMode: AppLocaleMode = AppLocaleMode.SYSTEM,
    val selectedSessionId: String? = null,
    val archivedSessionIds: Set<String> = emptySet(),
    val lastAdbEndpoint: String? = null,
    val adbTransportMode: AdbTransportMode = AdbTransportMode.AUTO,
    val deepseekBaseUrl: String? = null,
    val deepseekSearchBaseUrl: String? = null,
    val webSearchProvider: String = "",
    /** Third-party OpenAI-compatible API providers (separate from DeepSeek official API Key). */
    val thirdPartyProviders: List<ThirdPartyProviderConfig> = emptyList(),
    /** Set once the first-run setup wizard has been finished or skipped. */
    val onboardingCompleted: Boolean = false,
    /** Set once the user advances through the first-run setup wizard so process death mid-wizard does not skip remaining steps. */
    val setupWizardStarted: Boolean = false,
    /** Last visited step index inside the first-run setup wizard. */
    val setupWizardStep: Int = 0,
    /** Container working directory used for new chats. */
    val defaultCwd: String = "/root",
    /** Voice output engine: `"stella"` / `"tide"` (DeepSeek preview voices) or `"system"` (Android TTS). */
    val ttsVoice: String = "stella",
    /** Automatically read assistant replies aloud as they complete. */
    val autoReadAloud: Boolean = false,
    /** Speech-to-text engine preference (AUTO prefers DeepSeek Cloud ASR with system fallback). */
    val asrMode: AsrMode = AsrMode.AUTO
)

/**
 * Persists app preferences in filesDir/security/settings.json and API key encrypted with
 * AndroidKeyStore in filesDir/security/secrets.enc (synced to root/.dsh/api_key for container use).
 */
class SettingsStore(
    filesDir: File,
    private val cipher: SecretCipher = KeystoreCrypto
) {
    constructor(context: Context) : this(context.filesDir)

    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true }
    private val rootFilesDir = File(filesDir.absolutePath.replaceFirst("/data/user/0/", "/data/data/"))
    private val securityDir = File(rootFilesDir, "security")
    private val settingsFile = File(securityDir, "settings.json")
    private val secretsFile = File(securityDir, "secrets.enc")
    private val thirdPartyKeysFile = File(securityDir, "third_party_keys.enc")
    private val deepSeekAccountFile = File(securityDir, "deepseek_account.enc")
    private val deepSeekDeviceIdFile = File(securityDir, "deepseek_device_id")
    private val containerDshDir = File(rootFilesDir, "linux/ubuntu/root/.dsh")
    private val containerApiKeyFile = File(containerDshDir, "api_key")

    private val _settings = MutableStateFlow(loadSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private val _hasApiKey = MutableStateFlow(computeHasApiKey())
    val hasApiKey: StateFlow<Boolean> = _hasApiKey.asStateFlow()

    private val _deepSeekAccountSummary = MutableStateFlow(loadDeepSeekAccountGrant()?.toSummary())
    val deepSeekAccountSummary: StateFlow<DeepSeekAccountSummary?> = _deepSeekAccountSummary.asStateFlow()

    private val _hasDeepSeekAccount = MutableStateFlow(_deepSeekAccountSummary.value != null)
    val hasDeepSeekAccount: StateFlow<Boolean> = _hasDeepSeekAccount.asStateFlow()

    private val _thirdPartyKeyMasks = MutableStateFlow(computeThirdPartyKeyMasks())
    val thirdPartyKeyMasks: StateFlow<Map<String, String>> = _thirdPartyKeyMasks.asStateFlow()

    private val _hasConfiguredThirdPartyProvider = MutableStateFlow(computeHasConfiguredThirdParty())
    val hasConfiguredThirdPartyProvider: StateFlow<Boolean> = _hasConfiguredThirdPartyProvider.asStateFlow()

    private val _hasAnyModelCredential = MutableStateFlow(computeHasAnyModelCredential())
    val hasAnyModelCredential: StateFlow<Boolean> = _hasAnyModelCredential.asStateFlow()

    /** Monotonically bumped on any official API key / DeepSeek account / third-party credential change. */
    private val _credentialRevision = MutableStateFlow(0L)
    val credentialRevision: StateFlow<Long> = _credentialRevision.asStateFlow()

    fun current(): AppSettings = _settings.value

    fun update(transform: (AppSettings) -> AppSettings): AppSettings {
        val prev = _settings.value
        val next = transform(prev)
        _settings.value = next
        saveSettings(next)
        if (prev.thirdPartyProviders != next.thirdPartyProviders) {
            refreshCredentialStates()
            syncContainerProviderFilesQuietly()
        }
        return next
    }

    fun getApiKey(): String? {
        if (secretsFile.exists()) {
            val fromKeystore = runCatching {
                String(cipher.decrypt(secretsFile.readBytes()), Charsets.UTF_8).trim()
            }.getOrNull()
            if (!fromKeystore.isNullOrBlank()) return fromKeystore
        }
        if (containerApiKeyFile.exists()) {
            val fromContainer = runCatching { containerApiKeyFile.readText().trim() }.getOrNull()
            if (!fromContainer.isNullOrBlank()) return fromContainer
        }
        return null
    }

    fun setApiKey(rawKey: String) {
        val trimmed = rawKey.trim()
        ensureSecurityDir()
        if (trimmed.isEmpty()) {
            if (secretsFile.exists()) secretsFile.delete()
            if (containerApiKeyFile.exists()) containerApiKeyFile.delete()
        } else {
            val blob = cipher.encrypt(trimmed.toByteArray(Charsets.UTF_8))
            atomicWriteBytes(secretsFile, blob)
            setOwnerOnlyPermissions(secretsFile)

            containerApiKeyFile.parentFile?.mkdirs()
            atomicWriteText(containerApiKeyFile, trimmed)
            setOwnerOnlyPermissions(containerApiKeyFile)
        }
        _hasApiKey.value = computeHasApiKey()
        refreshCredentialStates()
        syncContainerProviderFilesQuietly()
    }

    fun ensureContainerApiKeySynced() {
        val existing = runCatching {
            if (containerApiKeyFile.exists()) containerApiKeyFile.readText() else ""
        }.getOrDefault("")
        if (existing.isNotBlank()) {
            setOwnerOnlyPermissions(containerApiKeyFile)
            return
        }
        val key = getApiKey() ?: return
        containerApiKeyFile.parentFile?.mkdirs()
        atomicWriteText(containerApiKeyFile, key)
        setOwnerOnlyPermissions(containerApiKeyFile)
    }

    /**
     * Ensures official API key file, `.credentials.yaml`, and `dshn-providers.patch.yml` are all
     * up to date inside `/root/.dsh` before launching or reloading DSH.
     */
    fun ensureContainerConfigSynced() {
        ensureContainerApiKeySynced()
        syncContainerProviderFilesQuietly()
    }

    fun getOrCreateDeepSeekDeviceId(): String {
        if (deepSeekDeviceIdFile.exists()) {
            val existing = runCatching { deepSeekDeviceIdFile.readText(Charsets.UTF_8).trim() }.getOrNull()
            if (!existing.isNullOrBlank()) return existing
        }
        val created = UUID.randomUUID().toString()
        ensureSecurityDir()
        atomicWriteText(deepSeekDeviceIdFile, created)
        setOwnerOnlyPermissions(deepSeekDeviceIdFile)
        return created
    }

    fun getDeepSeekAccountGrant(): DeepSeekAccountGrant? = loadDeepSeekAccountGrant()

    fun setDeepSeekAccountGrant(grant: DeepSeekAccountGrant?) {
        ensureSecurityDir()
        if (grant == null || grant.token.isBlank()) {
            if (deepSeekAccountFile.exists()) deepSeekAccountFile.delete()
            _deepSeekAccountSummary.value = null
            _hasDeepSeekAccount.value = false
        } else {
            val blob = cipher.encrypt(json.encodeToString(grant).toByteArray(Charsets.UTF_8))
            atomicWriteBytes(deepSeekAccountFile, blob)
            setOwnerOnlyPermissions(deepSeekAccountFile)
            _deepSeekAccountSummary.value = grant.toSummary()
            _hasDeepSeekAccount.value = true
        }
        refreshCredentialStates()
        syncContainerProviderFilesQuietly()
    }

    fun getThirdPartyApiKey(providerId: String): String? =
        loadThirdPartyApiKeys()[providerId]?.trim()?.takeIf { it.isNotEmpty() }

    fun getAllThirdPartyApiKeys(): Map<String, String> = loadThirdPartyApiKeys()

    fun setThirdPartyApiKey(providerId: String, rawKey: String) {
        val trimmed = rawKey.trim()
        val current = loadThirdPartyApiKeys().toMutableMap()
        if (trimmed.isEmpty()) {
            current.remove(providerId)
        } else {
            current[providerId] = trimmed
        }
        saveThirdPartyApiKeys(current)
        _thirdPartyKeyMasks.value = current.mapValues { (_, v) -> maskApiKey(v) }
        refreshCredentialStates()
        syncContainerProviderFilesQuietly()
    }

    fun removeThirdPartyApiKey(providerId: String) {
        setThirdPartyApiKey(providerId, "")
    }

    /**
     * Returns the first enabled third-party provider that has a baseUrl, saved API key, and
     * at least one enabled model (for OpenAI-compatible fast-chat fallback when no official key is set).
     */
    fun firstReadyThirdPartyFastChatConfig(): Triple<ThirdPartyProviderConfig, String, ThirdPartyModelEntry>? {
        val keys = loadThirdPartyApiKeys()
        val active = DshContainerConfigSync.activeThirdPartyProviders(_settings.value.thirdPartyProviders, keys)
        val first = active.firstOrNull() ?: return null
        val key = DshContainerConfigSync.effectiveThirdPartyApiKey(first, keys)
        if (key.isEmpty()) return null
        val model = first.enabledModels().firstOrNull() ?: return null
        return Triple(first, key, model)
    }

    fun getActiveThirdPartyEnvVars(): Map<String, String> =
        DshContainerConfigSync.buildThirdPartyEnvVars(
            providers = _settings.value.thirdPartyProviders,
            thirdPartyApiKeys = loadThirdPartyApiKeys()
        )

    private fun refreshCredentialStates() {
        _hasConfiguredThirdPartyProvider.value = computeHasConfiguredThirdParty()
        _hasAnyModelCredential.value = computeHasAnyModelCredential()
        _credentialRevision.value = _credentialRevision.value + 1L
    }

    private fun computeHasConfiguredThirdParty(): Boolean {
        val keys = loadThirdPartyApiKeys()
        return DshContainerConfigSync.activeThirdPartyProviders(_settings.value.thirdPartyProviders, keys).isNotEmpty()
    }

    private fun computeHasAnyModelCredential(): Boolean =
        _hasApiKey.value || _hasDeepSeekAccount.value || _hasConfiguredThirdPartyProvider.value

    private fun computeThirdPartyKeyMasks(): Map<String, String> =
        loadThirdPartyApiKeys().mapValues { (_, v) -> maskApiKey(v) }

    private fun loadThirdPartyApiKeys(): Map<String, String> {
        if (!thirdPartyKeysFile.exists()) return emptyMap()
        return runCatching {
            val raw = String(cipher.decrypt(thirdPartyKeysFile.readBytes()), Charsets.UTF_8)
            json.decodeFromString<Map<String, String>>(raw)
                .filterValues { it.isNotBlank() }
        }.getOrDefault(emptyMap())
    }

    private fun saveThirdPartyApiKeys(map: Map<String, String>) {
        ensureSecurityDir()
        if (map.isEmpty()) {
            if (thirdPartyKeysFile.exists()) thirdPartyKeysFile.delete()
            return
        }
        val blob = cipher.encrypt(json.encodeToString(map).toByteArray(Charsets.UTF_8))
        atomicWriteBytes(thirdPartyKeysFile, blob)
        setOwnerOnlyPermissions(thirdPartyKeysFile)
    }

    private fun loadDeepSeekAccountGrant(): DeepSeekAccountGrant? {
        if (!deepSeekAccountFile.exists()) return null
        return runCatching {
            val raw = String(cipher.decrypt(deepSeekAccountFile.readBytes()), Charsets.UTF_8)
            json.decodeFromString<DeepSeekAccountGrant>(raw).takeIf { it.token.isNotBlank() }
        }.getOrNull()
    }

    private fun syncContainerProviderFilesQuietly() {
        runCatching {
            val grant = loadDeepSeekAccountGrant()
            val deviceId = if (grant != null || deepSeekDeviceIdFile.exists()) {
                getOrCreateDeepSeekDeviceId()
            } else {
                null
            }
            DshContainerConfigSync.syncToContainerDir(
                dshHomeDir = containerDshDir,
                settings = _settings.value,
                hasOfficialApiKey = _hasApiKey.value,
                grant = grant,
                deviceId = deviceId,
                thirdPartyApiKeys = loadThirdPartyApiKeys()
            )
        }
    }

    private fun computeHasApiKey(): Boolean {
        if (secretsFile.exists() && secretsFile.length() > 0) return true
        return containerApiKeyFile.exists() && runCatching {
            containerApiKeyFile.readText().isNotBlank()
        }.getOrDefault(false)
    }

    private fun loadSettings(): AppSettings {
        if (!settingsFile.exists()) return AppSettings()
        return runCatching {
            json.decodeFromString<AppSettings>(settingsFile.readText(Charsets.UTF_8))
        }.getOrDefault(AppSettings())
    }

    private fun saveSettings(value: AppSettings) {
        ensureSecurityDir()
        atomicWriteText(settingsFile, json.encodeToString(value))
        setOwnerOnlyPermissions(settingsFile)
    }

    private fun ensureSecurityDir() {
        if (!securityDir.exists()) securityDir.mkdirs()
        securityDir.setReadable(false, false)
        securityDir.setReadable(true, true)
        securityDir.setWritable(false, false)
        securityDir.setWritable(true, true)
        securityDir.setExecutable(false, false)
        securityDir.setExecutable(true, true)
    }

    private fun setOwnerOnlyPermissions(file: File) {
        file.setReadable(false, false)
        file.setReadable(true, true)
        file.setWritable(false, false)
        file.setWritable(true, true)
        file.setExecutable(false, false)
    }

    private fun atomicWriteBytes(target: File, data: ByteArray) {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeBytes(data)
        if (!tmp.renameTo(target)) {
            target.writeBytes(data)
            tmp.delete()
        }
    }

    private fun atomicWriteText(target: File, text: String) {
        atomicWriteBytes(target, text.toByteArray(Charsets.UTF_8))
    }
}
