package dev.dshn.app.runtime

import dev.dshn.app.acp.AcpConfigOption
import dev.dshn.app.acp.FastChatHandoff
import dev.dshn.app.acp.FastChatHandoffSelection
import dev.dshn.app.acp.FastChatSourceMessage
import dev.dshn.app.acp.PermissionOption
import dev.dshn.app.acp.SurfaceHistoryFold
import dev.dshn.app.data.AcpApprovalPolicy
import dev.dshn.app.data.BannerAction
import dev.dshn.app.data.DshContainerConfigSync
import dev.dshn.app.data.SettingsStore
import dev.dshn.app.data.StatusBannerBus
import dev.dshn.app.data.normalizeOpenAiBaseUrl
import dev.dshn.app.data.resolveIsZhLocale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.util.UUID

/**
 * Shared coordinator managing the ACP runtime connection, sessions, streaming transcript,
 * pending permission/question queues, API key sync, and runtime logs.
 */
class RuntimeSessionCoordinator(
    private val runtimeController: RuntimeController,
    private val settingsStore: SettingsStore,
    private val environmentCoordinator: EnvironmentCoordinator,
    private val statusBannerBus: StatusBannerBus,
    private val scope: CoroutineScope
) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true; isLenient = true }

    val runtimeStatus: StateFlow<RuntimeUiStatus> = runtimeController.status

    private val _messages = MutableStateFlow<List<UiChatMessage>>(emptyList())
    val messages: StateFlow<List<UiChatMessage>> = _messages.asStateFlow()

    private val _activeSessionId = MutableStateFlow<String?>(null)
    val activeSessionId: StateFlow<String?> = _activeSessionId.asStateFlow()

    private val _activeSessionReadOnly = MutableStateFlow(false)
    val activeSessionReadOnly: StateFlow<Boolean> = _activeSessionReadOnly.asStateFlow()

    private val _sessionAttached = MutableStateFlow(false)
    val sessionAttached: StateFlow<Boolean> = _sessionAttached.asStateFlow()

    private val _activeCwd = MutableStateFlow(settingsStore.current().defaultCwd.ifBlank { "/root" })
    val activeCwd: StateFlow<String> = _activeCwd.asStateFlow()

    private val _streaming = MutableStateFlow(false)
    val streaming: StateFlow<Boolean> = _streaming.asStateFlow()

    private val _sessionBusy = MutableStateFlow(false)
    val sessionBusy: StateFlow<Boolean> = _sessionBusy.asStateFlow()

    private val _configOptions = MutableStateFlow<List<AcpConfigOption>>(emptyList())
    val configOptions: StateFlow<List<AcpConfigOption>> = _configOptions.asStateFlow()

    private val _usageUsed = MutableStateFlow(0L)
    val usageUsed: StateFlow<Long> = _usageUsed.asStateFlow()

    private val _usageSize = MutableStateFlow(0L)
    val usageSize: StateFlow<Long> = _usageSize.asStateFlow()

    private val _slashCommands = MutableStateFlow<List<SlashCommandDescriptor>>(emptyList())
    val slashCommands: StateFlow<List<SlashCommandDescriptor>> = _slashCommands.asStateFlow()

    private val _pendingPermission = MutableStateFlow<PendingAcpPermissionUi?>(null)
    val pendingPermission: StateFlow<PendingAcpPermissionUi?> = _pendingPermission.asStateFlow()

    private val _activeSessionApprovals = MutableStateFlow(SessionApprovalSnapshot())
    val activeSessionApprovals: StateFlow<SessionApprovalSnapshot> = _activeSessionApprovals.asStateFlow()

    private val _pendingQuestion = MutableStateFlow<UserQuestionRequest?>(null)
    val pendingQuestion: StateFlow<UserQuestionRequest?> = _pendingQuestion.asStateFlow()

    private val _sessionsAwaitingInput = MutableStateFlow<Set<String>>(emptySet())
    val sessionsAwaitingInput: StateFlow<Set<String>> = _sessionsAwaitingInput.asStateFlow()

    private val _interruptedTurnBanner = MutableStateFlow<String?>(null)
    val interruptedTurnBanner: StateFlow<String?> = _interruptedTurnBanner.asStateFlow()

    private val _sessions = MutableStateFlow<List<SessionSummaryItem>>(emptyList())
    val sessions: StateFlow<List<SessionSummaryItem>> = _sessions.asStateFlow()

    private val _sessionsLoading = MutableStateFlow(false)
    val sessionsLoading: StateFlow<Boolean> = _sessionsLoading.asStateFlow()

    private val _sessionsError = MutableStateFlow<String?>(null)
    val sessionsError: StateFlow<String?> = _sessionsError.asStateFlow()

    private val _runtimeLogs = MutableStateFlow<List<String>>(emptyList())
    val runtimeLogs: StateFlow<List<String>> = _runtimeLogs.asStateFlow()

    private val _apiKeyMasked = MutableStateFlow<String?>(null)
    val apiKeyMasked: StateFlow<String?> = _apiKeyMasked.asStateFlow()

    private val _contextInspect = MutableStateFlow<ContextInspectSnapshot?>(null)
    val contextInspect: StateFlow<ContextInspectSnapshot?> = _contextInspect.asStateFlow()

    private val _contextInspectLoading = MutableStateFlow(false)
    val contextInspectLoading: StateFlow<Boolean> = _contextInspectLoading.asStateFlow()

    private val _contextInspectError = MutableStateFlow<String?>(null)
    val contextInspectError: StateFlow<String?> = _contextInspectError.asStateFlow()

    private val _pluginsSnapshot = MutableStateFlow<PluginsListSnapshot?>(null)
    val pluginsSnapshot: StateFlow<PluginsListSnapshot?> = _pluginsSnapshot.asStateFlow()

    private val _pluginsLoading = MutableStateFlow(false)
    val pluginsLoading: StateFlow<Boolean> = _pluginsLoading.asStateFlow()

    private val _pluginsBusyName = MutableStateFlow<String?>(null)
    val pluginsBusyName: StateFlow<String?> = _pluginsBusyName.asStateFlow()

    private val _pluginsError = MutableStateFlow<String?>(null)
    val pluginsError: StateFlow<String?> = _pluginsError.asStateFlow()

    private val _pluginsRestartRequired = MutableStateFlow(false)
    val pluginsRestartRequired: StateFlow<Boolean> = _pluginsRestartRequired.asStateFlow()

    private var contextInspectGen = 0
    private var pluginsRefreshGen = 0

    private val sessionOpMutex = Mutex()
    private val streamingSessions = LinkedHashSet<String>()
    private val resumedMidStream = HashSet<String>()
    private var sessionsRefreshGen = 0
    private val pendingPermissionsBySession = LinkedHashMap<String, ArrayDeque<PendingAcpPermissionUi>>()
    private val pendingQuestionsBySession = LinkedHashMap<String, ArrayDeque<UserQuestionRequest>>()
    private val permissionApprovalStore = AcpPermissionApprovalStore()
    private val speedTracker = GenerationSpeedTracker()
    private var attachedRestartCount: Int = -1
    private var currentStreamSessionId: String? = null
    private var saveApiKeyJob: Job? = null

    private var lastSubmittedPromptText: String? = null
    private var currentAssistantMsgId: String? = null
    private val streamTextBuf = StringBuilder()
    private val streamThinkBuf = StringBuilder()
    private val streamImages = mutableListOf<UiImageAttachment>()
    private val streamTools = mutableListOf<UiToolCall>()
    private var streamFlushJob: Job? = null
    private var streamFlushDirty: Boolean = false
    private var streamFirstChunkEmitted: Boolean = false
    private var fastChatActive: Boolean = false
    private var fastChatHasLocalTurns: Boolean = false
    private var inFlightFastChatHandoffSessionId: String? = null
    @Volatile private var hasEverAttachedAcpSession: Boolean = false
    @Volatile private var sessionTransitionInProgress: Boolean = false

    private fun invalidateContextInspect() {
        contextInspectGen++
        _contextInspectLoading.value = false
        _contextInspect.value = null
        _contextInspectError.value = null
    }

    private fun clearFastChatState(cancelActive: Boolean) {
        if (cancelActive && fastChatActive) {
            runCatching { DshnNativeCore.cancelFastChat() }
        }
        fastChatActive = false
        fastChatHasLocalTurns = false
        inFlightFastChatHandoffSessionId = null
    }

    val nativeFastChatAvailable: Boolean get() = DshnNativeCore.isAvailable
    val nativeEngineInfo: String get() = DshnNativeCore.engineInfo()

    init {
        collectRuntimeStatus()
        collectRuntimeEvents()
        collectEnvironmentReattachRequests()
    }

    private fun isZh(): Boolean = resolveIsZhLocale(settingsStore.current().localeMode)
    private fun t(zh: String, en: String): String = if (isZh()) zh else en

    private fun banner(text: String, action: BannerAction? = null) {
        statusBannerBus.show(text, action)
    }

    fun isRuntimeUsable(): Boolean {
        val st = runtimeStatus.value.state
        return st == RuntimeLifecycleState.HEALTHY || st == RuntimeLifecycleState.DEGRADED
    }

    fun resolveSessionDisplayLabel(sessionId: String?): String? {
        if (sessionId.isNullOrBlank()) return null
        val match = _sessions.value.firstOrNull { it.id == sessionId }
        val title = match?.title?.takeIf { it.isNotBlank() }
            ?: if (sessionId == _activeSessionId.value) {
                _messages.value.firstOrNull { it.role == "user" }?.text?.lineSequence()?.firstOrNull()?.take(32)
            } else null
        val cwd = match?.cwd?.takeIf { it.isNotBlank() }
            ?: if (sessionId == _activeSessionId.value) _activeCwd.value else null
        return buildString {
            append(title ?: sessionId.take(12))
            if (!cwd.isNullOrBlank()) append(" · ").append(cwd)
        }
    }

    // ------------------------------------------------------------------------------------------
    // API key persistence & mask
    // ------------------------------------------------------------------------------------------

    fun refreshApiKeyMask() {
        scope.launch(Dispatchers.IO) { refreshApiKeyMaskInternal() }
    }

    fun refreshApiKeyMaskSync() {
        refreshApiKeyMaskInternal()
    }

    private fun refreshApiKeyMaskInternal() {
        val key = runCatching { settingsStore.getApiKey() }.getOrNull()
        _apiKeyMasked.value = key?.let { k ->
            val tail = k.takeLast(4)
            val head = if (k.startsWith("sk-")) "sk-" else k.take(2)
            "$head••••••••$tail"
        }
    }

    fun saveApiKey(
        key: String,
        autoStartRuntime: Boolean = true,
        onResult: (Boolean) -> Unit = {}
    ) {
        val job = scope.launch(Dispatchers.IO) {
            val saved = runCatching { settingsStore.setApiKey(key) }
            if (saved.isFailure) {
                val err = saved.exceptionOrNull()
                val msg = err?.message ?: err?.javaClass?.simpleName ?: "Unknown error"
                withContext(Dispatchers.Main) {
                    banner(t("API Key 保存失败：$msg", "Failed to save API key: $msg"))
                    onResult(false)
                }
                return@launch
            }
            runCatching { runtimeController.reloadSettings() }
            refreshApiKeyMaskInternal()
            withContext(Dispatchers.Main) {
                banner(if (key.isBlank()) t("API Key 已清除", "API key cleared") else t("API Key 已加密保存", "API key saved (encrypted)"))
                onResult(true)
                if (autoStartRuntime && key.isNotBlank() &&
                    settingsStore.current().onboardingCompleted &&
                    environmentCoordinator.isRootfsReady() &&
                    runtimeStatus.value.state == RuntimeLifecycleState.STOPPED
                ) {
                    startRuntimeAndAttach()
                }
            }
        }
        saveApiKeyJob = job
    }

    suspend fun awaitPendingApiKeySave() {
        saveApiKeyJob?.join()
    }

    /**
     * Synchronizes DeepSeek Account credentials and Third-Party OpenAI provider configs into the
     * container, attempts live bridge update when runtime is running, and optionally prompts
     * restart or auto-starts runtime when stopped.
     */
    fun syncModelProvidersAfterEdit(
        triggerRestartHintIfRunning: Boolean = true,
        autoStartIfStopped: Boolean = false
    ) {
        scope.launch(Dispatchers.IO) {
            runCatching { settingsStore.ensureContainerConfigSynced() }
            runCatching { runtimeController.reloadSettings() }
            if (isRuntimeUsable()) {
                val providersJson = DshContainerConfigSync.buildPiAiProvidersJson(
                    providers = settingsStore.current().thirdPartyProviders,
                    thirdPartyApiKeys = settingsStore.getAllThirdPartyApiKeys()
                ).toString()
                val res = runCatching { runtimeController.syncProvidersFromBridge(providersJson) }.getOrNull()
                val restartRequired = res?.get("restartRequired")?.jsonPrimitive?.booleanOrNull ?: true
                if (restartRequired && triggerRestartHintIfRunning) {
                    withContext(Dispatchers.Main) {
                        banner(
                            t(
                                "模型配置已更新，重启运行环境后即可在模型选择器中生效",
                                "Model provider settings saved. Restart runtime to refresh the model list."
                            ),
                            BannerAction.RESTART_RUNTIME
                        )
                    }
                }
            } else if (autoStartIfStopped &&
                settingsStore.hasAnyModelCredential.value &&
                settingsStore.current().onboardingCompleted &&
                environmentCoordinator.isRootfsReady() &&
                runtimeStatus.value.state == RuntimeLifecycleState.STOPPED
            ) {
                withContext(Dispatchers.Main) {
                    startRuntimeAndAttach()
                }
            }
        }
    }

    // ------------------------------------------------------------------------------------------
    // Runtime events & status
    // ------------------------------------------------------------------------------------------

    private fun collectEnvironmentReattachRequests() {
        scope.launch {
            environmentCoordinator.runtimeReattachRequests.collect {
                startRuntimeAndAttach()
            }
        }
    }

    private fun syncActiveStreamingFlag() {
        val activeSid = _activeSessionId.value
        _streaming.value = fastChatActive || (activeSid != null && activeSid in streamingSessions)
    }

    private fun syncActiveSessionApprovals() {
        _activeSessionApprovals.value = permissionApprovalStore.snapshotForSession(_activeSessionId.value)
    }

    private fun syncPendingDialogs() {
        val activeSid = _activeSessionId.value
        _pendingPermission.value = activeSid?.let { pendingPermissionsBySession[it]?.firstOrNull() }
        _pendingQuestion.value = activeSid?.let { pendingQuestionsBySession[it]?.firstOrNull() }
            ?: pendingQuestionsBySession[""]?.firstOrNull()
        val awaiting = LinkedHashSet<String>()
        for ((sid, q) in pendingPermissionsBySession) {
            if (sid.isNotEmpty() && q.isNotEmpty()) awaiting.add(sid)
        }
        for ((sid, q) in pendingQuestionsBySession) {
            if (sid.isNotEmpty() && q.isNotEmpty()) awaiting.add(sid)
        }
        _sessionsAwaitingInput.value = awaiting
        syncActiveSessionApprovals()
    }

    private fun detachCurrentStreamBuffers() {
        streamFlushJob?.cancel()
        streamFlushJob = null
        streamFlushDirty = false
        streamFirstChunkEmitted = false
        currentStreamSessionId = null
        currentAssistantMsgId = null
        streamTextBuf.clear()
        streamThinkBuf.clear()
        streamTools.clear()
    }

    private fun clearPendingForSession(sessionId: String, cancelOnRuntime: Boolean) {
        val perms = pendingPermissionsBySession.remove(sessionId)
        val quests = pendingQuestionsBySession.remove(sessionId)
        syncPendingDialogs()
        if (cancelOnRuntime && (perms != null || quests != null)) {
            scope.launch {
                perms?.forEach { p ->
                    runCatching { runtimeController.replyPermission(p.requestId, "", cancelled = true) }
                }
                quests?.forEach { q ->
                    runCatching { runtimeController.replyQuestion(q.requestId, emptyList(), cancelled = true) }
                }
            }
        }
    }

    private fun clearInFlightRuntimeStateOnStop() {
        streamingSessions.clear()
        resumedMidStream.clear()
        if (_sessions.value.any { it.live }) {
            _sessions.value = _sessions.value.map { if (it.live) it.copy(live = false) else it }
        }
        finalizeStreamingMessage()
        pendingPermissionsBySession.clear()
        pendingQuestionsBySession.clear()
        syncActiveStreamingFlag()
        syncPendingDialogs()
    }

    private fun collectRuntimeStatus() {
        scope.launch {
            var lastState: RuntimeLifecycleState? = null
            runtimeController.status.collect { st ->
                val isUnusable = st.state == RuntimeLifecycleState.STOPPED ||
                    st.state == RuntimeLifecycleState.STOPPING ||
                    st.state == RuntimeLifecycleState.STARTING ||
                    st.state == RuntimeLifecycleState.ERROR
                val restartAdvanced = attachedRestartCount >= 0 && st.restartCount > attachedRestartCount

                if (isUnusable || restartAdvanced) {
                    if (_sessionAttached.value) {
                        _sessionAttached.value = false
                    }
                    if (st.state == RuntimeLifecycleState.STOPPED || st.state == RuntimeLifecycleState.ERROR) {
                        clearInFlightRuntimeStateOnStop()
                    }
                }

                val nowUsable = st.state == RuntimeLifecycleState.HEALTHY || st.state == RuntimeLifecycleState.DEGRADED
                val wasUnusable = lastState != null &&
                    lastState != RuntimeLifecycleState.HEALTHY &&
                    lastState != RuntimeLifecycleState.DEGRADED
                if (nowUsable && (wasUnusable || restartAdvanced) &&
                    !_sessionAttached.value &&
                    !_sessionBusy.value &&
                    !_activeSessionReadOnly.value &&
                    _activeSessionId.value != null
                ) {
                    reattachActiveSessionAfterRestart()
                }
                lastState = st.state
            }
        }
    }

    private fun reattachActiveSessionAfterRestart() {
        scope.launch {
            sessionOpMutex.withLock {
                val sid = _activeSessionId.value ?: return@withLock
                if (_sessionAttached.value || _activeSessionReadOnly.value || !isRuntimeUsable()) return@withLock
                sessionTransitionInProgress = true
                _sessionBusy.value = true
                try {
                    val resumed = runCatching { resumeSessionInternal(sid, _activeCwd.value) }.isSuccess
                    if (!resumed) {
                        runCatching { createSessionInternal(_activeCwd.value) }
                            .onSuccess {
                                banner(
                                    t(
                                        "运行环境重启后无法恢复原对话，已为你新建对话",
                                        "Could not resume previous chat after restart; started a new chat"
                                    )
                                )
                            }
                            .onFailure { err ->
                                banner(
                                    t("重连对话失败：${err.message}", "Failed to reattach chat: ${err.message}"),
                                    BannerAction.RESTART_RUNTIME
                                )
                            }
                    }
                    refreshSessions()
                } finally {
                    sessionTransitionInProgress = false
                    _sessionBusy.value = false
                }
            }
        }
    }

    private fun collectRuntimeEvents() {
        scope.launch {
            runtimeController.events.collect { ev ->
                when (ev) {
                    is RuntimeCallbackEvent.SessionUpdateJson -> handleSessionUpdateJson(ev.sessionId, ev.jsonUpdate)
                    is RuntimeCallbackEvent.PermissionRequested -> {
                        val opts = runCatching {
                            json.parseToJsonElement(ev.optionsJson).jsonArray.map {
                                val o = it.jsonObject
                                PermissionOption(
                                    optionId = o["optionId"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                                    name = o["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                                    kind = o["kind"]?.jsonPrimitive?.contentOrNull
                                )
                            }
                        }.getOrDefault(emptyList())
                        val meta = permissionApprovalStore.lookupToolCall(ev.sessionId, ev.toolCallId)
                        val resolvedToolName = meta?.toolName?.takeIf { it.isNotBlank() }
                            ?: ev.title?.trim()?.takeIf { it.isNotBlank() }
                        val autoOptionId = permissionApprovalStore.resolveAutoApproveOptionId(
                            policy = settingsStore.current().acpApprovalPolicy,
                            sessionId = ev.sessionId,
                            toolName = resolvedToolName,
                            options = opts
                        )
                        if (autoOptionId != null) {
                            scope.launch {
                                runCatching {
                                    runtimeController.replyPermission(ev.requestId, autoOptionId, cancelled = false)
                                }
                            }
                        } else {
                            val item = PendingAcpPermissionUi(
                                requestId = ev.requestId,
                                sessionId = ev.sessionId,
                                toolCallId = ev.toolCallId,
                                title = ev.title?.takeIf { it.isNotBlank() } ?: resolvedToolName,
                                options = opts,
                                toolName = resolvedToolName,
                                actionSummary = meta?.summary.orEmpty(),
                                commandOrTarget = meta?.commandOrTarget.orEmpty(),
                                requestedSandboxMode = meta?.requestedSandboxMode,
                                justification = meta?.justification,
                                rawInputPreview = meta?.rawInputPreview.orEmpty()
                            )
                            pendingPermissionsBySession.getOrPut(ev.sessionId) { ArrayDeque() }.addLast(item)
                            syncPendingDialogs()
                            if (ev.sessionId != _activeSessionId.value) {
                                val label = resolveSessionDisplayLabel(ev.sessionId)
                                banner(
                                    if (label != null) t("后台对话「$label」正在等待操作确认", "Background chat \"$label\" is waiting for approval")
                                    else t("另一个对话正在等待操作确认", "Another chat is waiting for approval")
                                )
                            }
                        }
                    }
                    is RuntimeCallbackEvent.QuestionRequested -> {
                        val q = runCatching {
                            json.decodeFromString<UserQuestionRequest>(ev.questionRequestJson)
                        }.getOrNull()
                        if (q != null) {
                            val key = q.sessionId.orEmpty()
                            pendingQuestionsBySession.getOrPut(key) { ArrayDeque() }.addLast(q)
                            syncPendingDialogs()
                            if (key.isNotEmpty() && key != _activeSessionId.value) {
                                val label = resolveSessionDisplayLabel(key)
                                banner(
                                    if (label != null) t("后台对话「$label」有待回答的问题", "Background chat \"$label\" has a question")
                                    else t("另一个对话有待回答的问题", "Another chat has a question waiting")
                                )
                            }
                        }
                    }
                    is RuntimeCallbackEvent.QuestionCancelled -> {
                        val it = pendingQuestionsBySession.entries.iterator()
                        while (it.hasNext()) {
                            val entry = it.next()
                            entry.value.removeAll { q -> q.requestId == ev.requestId }
                            if (entry.value.isEmpty()) it.remove()
                        }
                        syncPendingDialogs()
                    }
                    is RuntimeCallbackEvent.PromptCompleted -> {
                        val hadStreamOutput = ev.sessionId == currentStreamSessionId &&
                            (streamTextBuf.isNotEmpty() || streamThinkBuf.isNotEmpty() || streamTools.isNotEmpty() || streamImages.isNotEmpty())
                        if (ev.errorMessage.isNullOrBlank() && ev.stopReason != "cancelled") {
                            speedTracker.onTurnCompleted(ev.sessionId)
                        } else {
                            speedTracker.onTurnAborted(ev.sessionId)
                        }
                        streamingSessions.remove(ev.sessionId)
                        clearPendingForSession(ev.sessionId, cancelOnRuntime = false)
                        if (ev.sessionId == currentStreamSessionId) {
                            finalizeStreamingMessage()
                        }
                        if (ev.sessionId == inFlightFastChatHandoffSessionId) {
                            inFlightFastChatHandoffSessionId = null
                            if (ev.errorMessage.isNullOrBlank() || ev.stopReason == "cancelled" || hadStreamOutput) {
                                fastChatHasLocalTurns = false
                            }
                        }
                        syncActiveStreamingFlag()
                        val reloadHistory = resumedMidStream.remove(ev.sessionId) && ev.sessionId == _activeSessionId.value
                        if (ev.sessionId == _activeSessionId.value) {
                            var note: String? = null
                            var noteIsError = false
                            if (!ev.errorMessage.isNullOrBlank()) {
                                val msg = if (ev.errorMessage.startsWith("[CONTENT_REFUSED]")) {
                                    t(
                                        "内容安全拒绝：${ev.errorMessage.removePrefix("[CONTENT_REFUSED]").trim()}",
                                        "Content safety refusal: ${ev.errorMessage.removePrefix("[CONTENT_REFUSED]").trim()}"
                                    )
                                } else {
                                    t("本轮出错：${ev.errorMessage}", "Prompt error: ${ev.errorMessage}")
                                }
                                _interruptedTurnBanner.value = msg
                                note = msg
                                noteIsError = true
                            } else if (ev.stopReason == "cancelled") {
                                note = t("已停止生成", "Generation stopped")
                            }
                            if (reloadHistory) {
                                val sid = ev.sessionId
                                scope.launch {
                                    sessionOpMutex.withLock {
                                        if (sid == _activeSessionId.value && sid !in streamingSessions) {
                                            runCatching { loadSurfaceHistoryIntoChat(sid) }
                                            note?.let { appendSystemMessage(it, isError = noteIsError) }
                                        }
                                    }
                                }
                            } else {
                                note?.let { appendSystemMessage(it, isError = noteIsError) }
                            }
                            if (ev.errorMessage.isNullOrBlank() && ev.stopReason != "cancelled") {
                                refreshContextSpeedSilently(ev.sessionId)
                            }
                        }
                        refreshSessions()
                    }
                    is RuntimeCallbackEvent.InterruptedTurnUnknown -> {
                        speedTracker.onTurnAborted(ev.sessionId)
                        streamingSessions.remove(ev.sessionId)
                        _sessionAttached.value = false
                        pendingPermissionsBySession.clear()
                        pendingQuestionsBySession.clear()
                        if (ev.sessionId == currentStreamSessionId) {
                            finalizeStreamingMessage()
                        }
                        syncActiveStreamingFlag()
                        syncPendingDialogs()
                        if (ev.sessionId == _activeSessionId.value) {
                            val text = localizeInterruptedMessage(ev.message)
                            _interruptedTurnBanner.value = text
                            appendSystemMessage(text, isUnknownOutcome = true)
                        }
                    }
                    is RuntimeCallbackEvent.StderrLine -> {
                        val cur = _runtimeLogs.value
                        _runtimeLogs.value = (cur + ev.line).takeLast(200)
                    }
                }
            }
        }
    }

    private fun localizeInterruptedMessage(raw: String): String {
        if (!raw.startsWith("TOOL_OUTCOME_UNKNOWN")) return raw
        val reason = Regex("""\((.*)\)""").find(raw)?.groupValues?.getOrNull(1).orEmpty()
        return t(
            "运行环境在这一轮执行中途退出" + (if (reason.isNotBlank()) "（$reason）" else "") +
                "，正在执行的工具结果未知。请先检查工作目录，再决定是否重试。",
            raw.removePrefix("TOOL_OUTCOME_UNKNOWN:").trim()
        )
    }

    // ------------------------------------------------------------------------------------------
    // Runtime lifecycle
    // ------------------------------------------------------------------------------------------

    private fun ensurePrerequisites(): Boolean {
        if (!settingsStore.hasAnyModelCredential.value) {
            banner(
                t(
                    "请先登录 DeepSeek 官方账号、设置官方 API Key 或配置第三方模型",
                    "Sign in to DeepSeek, set an official API key, or configure a third-party provider first"
                ),
                BannerAction.OPEN_MODEL_SETTINGS
            )
            return false
        }
        if (environmentCoordinator.isInstallBusy()) {
            environmentCoordinator.showInstallingBanner()
            return false
        }
        if (!environmentCoordinator.isRootfsReady()) {
            banner(t("运行环境尚未准备好", "The runtime environment is not ready yet"), BannerAction.OPEN_ENVIRONMENT)
            return false
        }
        return true
    }

    fun startRuntimeAfterSetup() {
        scope.launch {
            awaitPendingApiKeySave()
            if (settingsStore.hasAnyModelCredential.value &&
                environmentCoordinator.isRootfsReady() &&
                !isRuntimeUsable() &&
                runtimeStatus.value.state != RuntimeLifecycleState.STARTING
            ) {
                startRuntimeAndAttach()
            }
        }
    }

    fun startRuntimeAndAttach() {
        if (!ensurePrerequisites()) return
        scope.launch {
            sessionOpMutex.withLock {
                if (isRuntimeUsable() && _sessionAttached.value && _activeSessionId.value != null && !_activeSessionReadOnly.value) {
                    return@withLock
                }
                _sessionBusy.value = true
                try {
                    runCatching {
                        runtimeController.startRuntime()
                        waitForHealthyRuntime()
                        refreshSessions()
                        val savedSid = settingsStore.current().selectedSessionId
                            ?.takeIf { it !in settingsStore.current().archivedSessionIds }
                        val preserveFastChat = fastChatActive || fastChatHasLocalTurns
                        if (!savedSid.isNullOrBlank()) {
                            val resumed = runCatching {
                                resumeSessionInternal(
                                    sessionId = savedSid,
                                    cwd = _activeCwd.value,
                                    preserveVisibleMessages = preserveFastChat
                                )
                            }.isSuccess
                            if (!resumed) {
                                createSessionInternal(defaultCwd(), preserveVisibleMessages = preserveFastChat)
                            }
                        } else {
                            createSessionInternal(defaultCwd(), preserveVisibleMessages = preserveFastChat)
                        }
                    }.onFailure {
                        banner(t("运行环境启动失败：${it.message}", "Runtime startup failed: ${it.message}"), BannerAction.OPEN_LOGS)
                    }
                } finally {
                    _sessionBusy.value = false
                }
            }
        }
    }

    fun restartRuntime() {
        if (environmentCoordinator.isInstallBusy()) {
            environmentCoordinator.showInstallingBanner()
            return
        }
        scope.launch {
            sessionOpMutex.withLock {
                if (environmentCoordinator.isInstallBusy()) {
                    environmentCoordinator.showInstallingBanner()
                    return@withLock
                }
                sessionTransitionInProgress = true
                _sessionBusy.value = true
                _sessionAttached.value = false
                banner(t("正在重启运行环境…", "Restarting runtime…"))
                try {
                    runCatching {
                        runtimeController.restartRuntime()
                        waitForHealthyRuntime()
                        val sid = _activeSessionId.value
                        var fellBackToNew = false
                        if (sid != null && !_activeSessionReadOnly.value) {
                            val resumeRes = runCatching { resumeSessionInternal(sid, _activeCwd.value) }
                            if (resumeRes.isFailure) {
                                createSessionInternal(_activeCwd.value)
                                fellBackToNew = true
                            }
                        } else if (sid == null) {
                            createSessionInternal(defaultCwd())
                        }
                        refreshSessions()
                        _pluginsRestartRequired.value = false
                        banner(
                            if (fellBackToNew) t("运行环境已重启，原对话无法恢复，已为你新建对话", "Runtime restarted; previous chat could not be resumed, started a new chat")
                            else t("运行环境已重启", "Runtime restarted")
                        )
                    }.onFailure {
                        banner(t("重启失败：${it.message}", "Restart failed: ${it.message}"), BannerAction.OPEN_LOGS)
                    }
                } finally {
                    sessionTransitionInProgress = false
                    _sessionBusy.value = false
                }
            }
        }
    }

    fun stopRuntime() {
        scope.launch {
            sessionOpMutex.withLock {
                runCatching { runtimeController.stopRuntime() }
                    .onFailure { banner(t("停止失败：${it.message}", "Stop failed: ${it.message}")) }
            }
        }
    }

    private suspend fun waitForHealthyRuntime() {
        val finalStatus = runCatching {
            withTimeout(35_000L) {
                runtimeStatus.first { st ->
                    st.state == RuntimeLifecycleState.HEALTHY ||
                        st.state == RuntimeLifecycleState.DEGRADED ||
                        st.state == RuntimeLifecycleState.ERROR
                }
            }
        }.getOrElse {
            error(t("等待 DSH 初始化超时", "Timed out waiting for DSH ACP initialization"))
        }
        if (finalStatus.state == RuntimeLifecycleState.ERROR) {
            error(finalStatus.detail)
        }
    }

    private fun defaultCwd(): String = settingsStore.current().defaultCwd.trim().ifEmpty { "/root" }

    // ------------------------------------------------------------------------------------------
    // Sessions
    // ------------------------------------------------------------------------------------------

    fun startNewChat(cwd: String? = null) {
        if (_sessionBusy.value) return
        val target = cwd?.trim()?.ifEmpty { null } ?: defaultCwd()
        val reusable = _activeSessionId.value != null &&
            _sessionAttached.value &&
            !_activeSessionReadOnly.value &&
            _messages.value.none { it.role == "user" } &&
            target == _activeCwd.value &&
            !_streaming.value
        if (reusable) return
        createNewSession(target)
    }

    fun createNewSession(cwd: String = defaultCwd()) {
        if (_sessionBusy.value) return
        if (!ensurePrerequisites()) return
        scope.launch {
            sessionOpMutex.withLock {
                sessionTransitionInProgress = true
                _sessionBusy.value = true
                try {
                    runCatching {
                        if (!isRuntimeUsable()) {
                            runtimeController.startRuntime()
                            waitForHealthyRuntime()
                        }
                        createSessionInternal(cwd)
                        refreshSessions()
                    }.onFailure {
                        banner(t("新建对话失败：${it.message}", "New chat failed: ${it.message}"), BannerAction.OPEN_LOGS)
                    }
                } finally {
                    sessionTransitionInProgress = false
                    _sessionBusy.value = false
                }
            }
        }
    }

    private suspend fun createSessionInternal(cwd: String, preserveVisibleMessages: Boolean = false) {
        val res = runtimeController.newSession(cwd)
        val sid = res["sessionId"]?.jsonPrimitive?.contentOrNull.orEmpty()
        check(sid.isNotBlank()) { "Empty sessionId from session/new" }
        val cfg = runCatching {
            res["configOptions"]?.let { el ->
                json.decodeFromJsonElement(ListSerializer(AcpConfigOption.serializer()), el)
            }
        }.getOrNull().orEmpty()
        invalidateContextInspect()
        if (!preserveVisibleMessages) {
            clearFastChatState(cancelActive = true)
            detachCurrentStreamBuffers()
            _messages.value = emptyList()
            _usageUsed.value = 0L
            _usageSize.value = 0L
            lastSubmittedPromptText = null
        }
        _activeSessionId.value = sid
        _activeCwd.value = cwd
        _activeSessionReadOnly.value = false
        _sessionAttached.value = true
        hasEverAttachedAcpSession = true
        attachedRestartCount = runtimeStatus.value.restartCount
        _interruptedTurnBanner.value = null
        _configOptions.value = cfg
        syncActiveStreamingFlag()
        syncPendingDialogs()
        settingsStore.update { it.copy(selectedSessionId = sid) }
        refreshSlashCommands(sid)
    }

    fun switchToSession(item: SessionSummaryItem) {
        if (item.id == _activeSessionId.value && _sessionAttached.value) return
        if (_sessionBusy.value) return
        scope.launch {
            sessionOpMutex.withLock {
                invalidateContextInspect()
                if (item.corrupt || item.readOnly) {
                    clearFastChatState(cancelActive = true)
                    detachCurrentStreamBuffers()
                    _activeSessionId.value = item.id
                    _activeCwd.value = item.cwd ?: "/root"
                    _activeSessionReadOnly.value = true
                    _sessionAttached.value = false
                    _interruptedTurnBanner.value = null
                    _configOptions.value = emptyList()
                    _usageUsed.value = 0L
                    _usageSize.value = 0L
                    _slashCommands.value = emptyList()
                    _messages.value = listOf(
                        UiChatMessage(
                            id = "corrupt-${item.id}",
                            role = "system",
                            text = t(
                                "这个对话的记录文件无法解析（${item.error ?: item.formatStatus}）。仅提供只读查看，磁盘上的原文件保持不变。",
                                "This session's log could not be parsed (${item.error ?: item.formatStatus}). It is shown read-only; files on disk are left untouched."
                            ),
                            isError = true
                        )
                    )
                    syncActiveStreamingFlag()
                    syncPendingDialogs()
                    return@withLock
                }

                sessionTransitionInProgress = true
                _sessionBusy.value = true
                try {
                    runCatching {
                        if (!isRuntimeUsable()) {
                            runtimeController.startRuntime()
                            waitForHealthyRuntime()
                        }
                        resumeSessionInternal(item.id, item.cwd ?: "/root")
                        if (!item.error.isNullOrBlank()) {
                            banner(t("对话警告：${item.error}", "Session warning: ${item.error}"))
                        }
                    }.onFailure { err ->
                        val msg = err.message?.takeIf { it.isNotBlank() } ?: err::class.java.simpleName
                        banner(t("切换对话失败：$msg", "Failed to open session: $msg"))
                    }
                } finally {
                    sessionTransitionInProgress = false
                    _sessionBusy.value = false
                }
            }
        }
    }

    private suspend fun resumeSessionInternal(
        sessionId: String,
        cwd: String,
        preserveVisibleMessages: Boolean = false
    ) {
        val res = try {
            runtimeController.resumeSession(sessionId, cwd)
        } catch (err: Throwable) {
            val reason = err.message.orEmpty()
            val canFallbackReadOnly = !preserveVisibleMessages && (
                reason.contains("not resumable", ignoreCase = true) ||
                    reason.contains("cwd does not match", ignoreCase = true)
                )
            if (canFallbackReadOnly) {
                clearFastChatState(cancelActive = true)
                detachCurrentStreamBuffers()
                invalidateContextInspect()
                _activeSessionId.value = sessionId
                _activeCwd.value = cwd
                _activeSessionReadOnly.value = true
                _sessionAttached.value = false
                _interruptedTurnBanner.value = null
                _configOptions.value = emptyList()
                _usageUsed.value = 0L
                _usageSize.value = 0L
                _slashCommands.value = emptyList()
                loadSurfaceHistoryIntoChat(sessionId)
                syncActiveStreamingFlag()
                syncPendingDialogs()
                banner(
                    t(
                        "该对话无法续写（$reason），已以只读模式打开历史记录",
                        "Session cannot be resumed ($reason); opened history read-only"
                    )
                )
                return
            }
            throw err
        }
        val sid = res["sessionId"]?.jsonPrimitive?.contentOrNull ?: sessionId
        val alreadyActive = res["alreadyActive"]?.jsonPrimitive?.booleanOrNull == true
        val cfg = runCatching {
            res["configOptions"]?.let { el ->
                json.decodeFromJsonElement(ListSerializer(AcpConfigOption.serializer()), el)
            }
        }.getOrNull().orEmpty()
        val preservedFastMessages = if (preserveVisibleMessages) _messages.value else emptyList()
        invalidateContextInspect()
        if (!preserveVisibleMessages) {
            clearFastChatState(cancelActive = true)
            detachCurrentStreamBuffers()
            _usageUsed.value = 0L
            _usageSize.value = 0L
            lastSubmittedPromptText = null
        }
        loadSurfaceHistoryIntoChat(
            sessionId = sid,
            trailingPreservedMessages = preservedFastMessages,
            failOnCorrupt = preserveVisibleMessages
        )
        _activeSessionId.value = sid
        _activeCwd.value = cwd
        _activeSessionReadOnly.value = false
        _sessionAttached.value = true
        hasEverAttachedAcpSession = true
        attachedRestartCount = runtimeStatus.value.restartCount
        _interruptedTurnBanner.value = null
        if (cfg.isNotEmpty() || !alreadyActive) {
            _configOptions.value = cfg
        }
        if (sid !in settingsStore.current().archivedSessionIds) {
            settingsStore.update { it.copy(selectedSessionId = sid) }
        }
        if (sid in streamingSessions && currentAssistantMsgId == null) {
            resumedMidStream.add(sid)
            val assistantId = "asst-${UUID.randomUUID()}"
            currentStreamSessionId = sid
            currentAssistantMsgId = assistantId
            appendMessage(UiChatMessage(assistantId, "assistant", isStreaming = true))
        }
        syncActiveStreamingFlag()
        syncPendingDialogs()
        refreshSlashCommands(sid)
    }

    private suspend fun loadSurfaceHistoryIntoChat(
        sessionId: String,
        trailingPreservedMessages: List<UiChatMessage> = emptyList(),
        failOnCorrupt: Boolean = false
    ) {
        val surface = runCatching { runtimeController.readSessionSurfaceFromBridge(sessionId) }.getOrNull()
        if (surface == null) {
            val fallback = UiChatMessage(
                "hist-unavail",
                "system",
                t("已恢复对话，但暂时无法加载历史记录。", "Session resumed, but its history preview is unavailable.")
            )
            _messages.value = listOf(fallback) + trailingPreservedMessages
            return
        }
        val ok = surface["ok"]?.jsonPrimitive?.booleanOrNull ?: true
        if (!ok) {
            val errDetail = surface["message"]?.jsonPrimitive?.contentOrNull
            if (failOnCorrupt) {
                error("Unreadable session history ($errDetail)")
            }
            _activeSessionReadOnly.value = true
            _configOptions.value = emptyList()
            _usageUsed.value = 0L
            _usageSize.value = 0L
            _slashCommands.value = emptyList()
            _messages.value = listOf(
                UiChatMessage(
                    id = "hist-corrupt",
                    role = "system",
                    text = t(
                        "历史记录无法读取（$errDetail），已切换为只读，磁盘文件未改动。",
                        "Unreadable session history ($errDetail). Marked read-only without touching disk files."
                    ),
                    isError = true
                )
            )
            return
        }
        val eventsArr = runCatching { surface["events"]?.jsonArray }.getOrNull()
        if (eventsArr != null) {
            val folded = SurfaceHistoryFold.foldEvents(eventsArr, sessionId = sessionId)
            val seenIds = HashSet<String>((folded.size + trailingPreservedMessages.size) * 2)
            val historyMsgs = folded.mapIndexed { idx, turn ->
                val uniqueId = if (seenIds.add(turn.id)) turn.id else "${turn.id}-$idx"
                UiChatMessage(
                    id = uniqueId,
                    role = turn.role,
                    text = turn.text,
                    thinking = turn.thinking,
                    tools = turn.tools.map { tool ->
                        UiToolCall(
                            toolCallId = tool.id,
                            title = tool.name,
                            status = when {
                                tool.outcomeUnknown -> "unknown"
                                tool.isError -> "failed"
                                tool.result != null -> "completed"
                                else -> "pending"
                            },
                            inputSummary = tool.arguments,
                            outputSummary = tool.result.orEmpty(),
                            isError = tool.isError,
                            outcomeUnknown = tool.outcomeUnknown
                        )
                    },
                    isUnknownOutcomeBanner = turn.interruptedUnknown
                )
            }
            val appended = trailingPreservedMessages.filter { seenIds.add(it.id) }
            _messages.value = historyMsgs + appended
            lastSubmittedPromptText = _messages.value.lastOrNull { it.role == "user" }?.text
        } else {
            _messages.value = trailingPreservedMessages
        }
    }

    fun closeSession(sessionId: String) {
        scope.launch {
            sessionOpMutex.withLock { closeSessionLocked(sessionId) }
        }
    }

    private suspend fun closeSessionLocked(sessionId: String) {
        sessionTransitionInProgress = true
        _sessionBusy.value = true
        try {
            runCatching {
                runtimeController.closeSession(sessionId)
                resumedMidStream.remove(sessionId)
                streamingSessions.remove(sessionId)
                permissionApprovalStore.clearSession(sessionId)
                clearPendingForSession(sessionId, cancelOnRuntime = true)
                if (_activeSessionId.value == sessionId) {
                    clearFastChatState(cancelActive = true)
                    detachCurrentStreamBuffers()
                    invalidateContextInspect()
                    _activeSessionId.value = null
                    _activeSessionReadOnly.value = false
                    _sessionAttached.value = false
                    _interruptedTurnBanner.value = null
                    _messages.value = emptyList()
                    _configOptions.value = emptyList()
                    _usageUsed.value = 0L
                    _usageSize.value = 0L
                    _slashCommands.value = emptyList()
                }
                syncActiveStreamingFlag()
                syncPendingDialogs()
                refreshSessions()
                banner(t("对话已关闭", "Session closed"))
            }.onFailure {
                banner(t("无法关闭对话：${it.message}", "Cannot close session: ${it.message}"))
            }
        } finally {
            sessionTransitionInProgress = false
            _sessionBusy.value = false
        }
    }

    fun setSessionArchived(sessionId: String, archived: Boolean) {
        if (archived && sessionId in streamingSessions) {
            banner(t("该对话正在回复中，请先停止后再归档", "This chat is still generating. Stop it before archiving."))
            return
        }
        scope.launch {
            sessionOpMutex.withLock {
                sessionTransitionInProgress = true
                _sessionBusy.value = true
                try {
                    settingsStore.update { cur ->
                        val nextArchived = if (archived) cur.archivedSessionIds + sessionId else cur.archivedSessionIds - sessionId
                        val nextSelected = if (archived && cur.selectedSessionId == sessionId) null else cur.selectedSessionId
                        cur.copy(archivedSessionIds = nextArchived, selectedSessionId = nextSelected)
                    }
                    if (archived) {
                        if (isRuntimeUsable() && sessionId !in streamingSessions) {
                            runCatching { runtimeController.closeSession(sessionId) }
                        }
                        if (_activeSessionId.value == sessionId) {
                            detachAndSwitchAfterRemovalLocked(sessionId)
                        }
                        refreshSessions()
                        banner(t("对话已归档", "Chat archived"))
                    } else {
                        refreshSessions()
                        banner(t("已取消归档", "Chat unarchived"))
                    }
                } catch (err: Throwable) {
                    val msg = err.message?.takeIf { it.isNotBlank() } ?: err::class.java.simpleName
                    banner(t("归档操作失败：$msg", "Archive action failed: $msg"))
                } finally {
                    sessionTransitionInProgress = false
                    _sessionBusy.value = false
                }
            }
        }
    }

    fun deleteSession(sessionId: String) {
        if (sessionId in streamingSessions) {
            banner(t("该对话正在回复中，请先停止后再删除", "This chat is still generating. Stop it before deleting."))
            return
        }
        scope.launch {
            sessionOpMutex.withLock {
                sessionTransitionInProgress = true
                _sessionBusy.value = true
                try {
                    runCatching {
                        if (!isRuntimeUsable()) {
                            if (!ensurePrerequisites()) return@runCatching
                            runtimeController.startRuntime()
                            waitForHealthyRuntime()
                        }
                        runtimeController.deleteSessionFromBridge(sessionId)
                        resumedMidStream.remove(sessionId)
                        streamingSessions.remove(sessionId)
                        permissionApprovalStore.clearSession(sessionId)
                        clearPendingForSession(sessionId, cancelOnRuntime = true)
                        settingsStore.update { cur ->
                            cur.copy(
                                archivedSessionIds = cur.archivedSessionIds - sessionId,
                                selectedSessionId = if (cur.selectedSessionId == sessionId) null else cur.selectedSessionId
                            )
                        }
                        _sessions.value = _sessions.value.filterNot { it.id == sessionId }
                        if (_activeSessionId.value == sessionId) {
                            detachAndSwitchAfterRemovalLocked(sessionId)
                        }
                        syncActiveStreamingFlag()
                        syncPendingDialogs()
                        refreshSessions()
                        banner(t("对话已删除", "Chat deleted"))
                    }.onFailure { err ->
                        val msg = err.message?.takeIf { it.isNotBlank() } ?: err::class.java.simpleName
                        banner(t("删除对话失败：$msg", "Failed to delete chat: $msg"))
                    }
                } finally {
                    sessionTransitionInProgress = false
                    _sessionBusy.value = false
                }
            }
        }
    }

    private suspend fun detachAndSwitchAfterRemovalLocked(removedSessionId: String) {
        clearFastChatState(cancelActive = true)
        detachCurrentStreamBuffers()
        invalidateContextInspect()
        _activeSessionId.value = null
        _activeSessionReadOnly.value = false
        _sessionAttached.value = false
        _interruptedTurnBanner.value = null
        _messages.value = emptyList()
        _configOptions.value = emptyList()
        _usageUsed.value = 0L
        _usageSize.value = 0L
        _slashCommands.value = emptyList()
        lastSubmittedPromptText = null

        if (!isRuntimeUsable()) return
        val archivedIds = settingsStore.current().archivedSessionIds
        val nextCandidate = _sessions.value.firstOrNull {
            it.id != removedSessionId && it.id !in archivedIds && !it.corrupt && !it.readOnly
        }
        if (nextCandidate != null) {
            val resumed = runCatching {
                resumeSessionInternal(nextCandidate.id, nextCandidate.cwd ?: defaultCwd())
            }.isSuccess
            if (resumed) return
        }
        runCatching { createSessionInternal(defaultCwd()) }
    }

    fun refreshSessions() {
        if (!isRuntimeUsable()) {
            _sessionsError.value = null
            return
        }
        val gen = ++sessionsRefreshGen
        scope.launch {
            _sessionsLoading.value = true
            _sessionsError.value = null
            val res = runCatching { runtimeController.listSessionsFromBridge() }
            if (gen != sessionsRefreshGen) return@launch
            res.onSuccess {
                _sessions.value = it.sortedByDescending { s -> s.createdAt }
            }.onFailure {
                _sessionsError.value = it.message ?: "Failed to query sessions"
            }
            _sessionsLoading.value = false
        }
    }

    private fun refreshSlashCommands(sessionId: String?) {
        scope.launch {
            runCatching {
                runtimeController.listCommandsFromBridge(sessionId)
            }.onSuccess {
                if (sessionId == null || sessionId == _activeSessionId.value) {
                    _slashCommands.value = it
                }
            }
        }
    }

    fun inspectActiveContext() {
        val sid = _activeSessionId.value
        if (!isRuntimeUsable()) {
            _contextInspectLoading.value = false
            _contextInspectError.value = t("运行环境未就绪，暂时无法读取上下文详情", "Runtime is not running; context details are unavailable")
            return
        }
        val gen = ++contextInspectGen
        scope.launch {
            _contextInspectLoading.value = true
            _contextInspectError.value = null
            val res = runCatching { runtimeController.inspectContextFromBridge(sid) }
            if (gen != contextInspectGen || sid != _activeSessionId.value) return@launch
            res.onSuccess { snap ->
                val resolvedSid = snap.sessionId ?: sid
                val speed = speedTracker.reconcileWithInspect(
                    sessionId = resolvedSid,
                    tokenUsage = snap.tokenUsage,
                    lastTurnUsage = snap.lastTurnUsage
                )
                _contextInspect.value = snap.copy(generationSpeed = speed)
                if (snap.contextWindow > 0L && _usageSize.value == 0L) {
                    _usageSize.value = snap.contextWindow
                }
                if (snap.usedTokens > 0L && _usageUsed.value == 0L) {
                    _usageUsed.value = snap.usedTokens
                }
            }.onFailure { err ->
                _contextInspectError.value = err.message ?: t("读取上下文详情失败", "Failed to inspect context")
            }
            _contextInspectLoading.value = false
        }
    }

    /**
     * Silently refreshes the context snapshot right after a turn completes so exact server-reported
     * output tokens are immediately reconciled with the measured stream duration (`tok/s`).
     */
    private fun refreshContextSpeedSilently(sessionId: String) {
        if (!isRuntimeUsable() || sessionId.isBlank()) return
        val gen = ++contextInspectGen
        scope.launch {
            val snap = runCatching { runtimeController.inspectContextFromBridge(sessionId) }.getOrNull()
                ?: return@launch
            if (gen != contextInspectGen || sessionId != _activeSessionId.value) return@launch
            val speed = speedTracker.reconcileWithInspect(
                sessionId = snap.sessionId ?: sessionId,
                tokenUsage = snap.tokenUsage,
                lastTurnUsage = snap.lastTurnUsage
            )
            _contextInspect.value = snap.copy(generationSpeed = speed)
            if (snap.contextWindow > 0L && _usageSize.value == 0L) {
                _usageSize.value = snap.contextWindow
            }
            if (snap.usedTokens > 0L) {
                _usageUsed.value = snap.usedTokens
            }
        }
    }

    fun refreshPlugins() {
        if (!isRuntimeUsable()) {
            _pluginsLoading.value = false
            _pluginsError.value = t("运行环境尚未启动，启动后即可管理 DSH 插件", "Start the runtime first to manage DSH plugins")
            return
        }
        val gen = ++pluginsRefreshGen
        val locale = if (isZh()) "zh-CN" else "en-US"
        scope.launch {
            _pluginsLoading.value = true
            _pluginsError.value = null
            val res = runCatching { runtimeController.listPluginsFromBridge(locale) }
            if (gen != pluginsRefreshGen) return@launch
            res.onSuccess { snap ->
                _pluginsSnapshot.value = snap
                if (!snap.available) {
                    _pluginsError.value = snap.error ?: t("当前 DSH 未启用插件管理服务", "DSH plugin manager service is unavailable")
                }
            }.onFailure { err ->
                _pluginsError.value = err.message ?: t("加载插件列表失败", "Failed to load plugins")
            }
            _pluginsLoading.value = false
        }
    }

    fun setPluginEnabled(name: String, enabled: Boolean) {
        if (!_pluginsBusyName.compareAndSet(null, name)) return
        scope.launch {
            _pluginsError.value = null
            val res = try {
                runCatching { runtimeController.setPluginEnabledFromBridge(name, enabled) }
            } finally {
                _pluginsBusyName.value = null
            }
            res.onSuccess { act ->
                if (act.ok) {
                    if (act.restartRequired) {
                        _pluginsRestartRequired.value = true
                    }
                    banner(
                        if (act.restartRequired) {
                            t(
                                if (enabled) "已启用插件，重启运行环境后生效" else "已停用插件，重启运行环境后生效",
                                if (enabled) "Plugin enabled. Restart runtime to apply." else "Plugin disabled. Restart runtime to apply."
                            )
                        } else {
                            t(
                                if (enabled) "插件已启用" else "插件已停用",
                                if (enabled) "Plugin enabled" else "Plugin disabled"
                            )
                        },
                        if (act.restartRequired) BannerAction.RESTART_RUNTIME else null
                    )
                    refreshPlugins()
                } else {
                    val msg = act.diagnostic ?: t("操作失败（${act.application}）", "Action failed (${act.application})")
                    _pluginsError.value = msg
                    banner(msg)
                }
            }.onFailure { err ->
                val msg = err.message ?: t("切换插件状态失败", "Failed to toggle plugin")
                _pluginsError.value = msg
                banner(msg)
            }
        }
    }

    fun installPlugin(spec: String, onCompleted: (Boolean) -> Unit = {}) {
        val trimmed = spec.trim()
        if (trimmed.isEmpty() || !_pluginsBusyName.compareAndSet(null, "__install__")) {
            // Busy-guard early return must still resolve the caller's callback: SettingsViewModel's
            // import flows only clean up staged plugin artifacts inside onCompleted, so swallowing
            // it here would leak staged files under /root/.dsh/local-plugins/ on a double-submit.
            onCompleted(false)
            return
        }
        scope.launch {
            _pluginsError.value = null
            val completedOk = try {
                installPluginWithAutoPnpmChain(trimmed)
            } finally {
                _pluginsBusyName.value = null
            }
            onCompleted(completedOk)
        }
    }

    /**
     * Installs [trimmed] via the bridge; if the bridge reports [PluginActionResult.missingPnpm]
     * (fresh container, no prior manual pnpm install), automatically prepares pnpm once via the
     * shared [installPnpmCore] helper and retries the install exactly once. Caller is responsible
     * for keeping [_pluginsBusyName] set for the whole chain so the UI stays disabled throughout.
     */
    private suspend fun installPluginWithAutoPnpmChain(trimmed: String): Boolean {
        val firstRes = runCatching { runtimeController.installPluginFromBridge(trimmed, enabled = true) }
        val firstErr = firstRes.exceptionOrNull()
        if (firstErr != null) {
            val msg = firstErr.message ?: t("安装插件失败", "Failed to install plugin")
            _pluginsError.value = msg
            banner(msg)
            return false
        }
        val firstAct = firstRes.getOrThrow()
        if (!firstAct.missingPnpm) {
            return applyPluginInstallResult(firstAct, trimmed)
        }

        // Try extracting the APK-bundled offline pnpm first (instant, no network required);
        // fall back to container npm install only for developer builds without bundled env assets.
        val bundledPnpmRes = environmentCoordinator.ensureBundledPnpmInstalled()
        val preparedOffline = bundledPnpmRes.getOrDefault(false)
        if (!preparedOffline) {
            banner(
                t(
                    "正在联网准备插件安装工具 pnpm（约需 1 分钟）…",
                    "Preparing pnpm over the network (about 1 minute)…"
                )
            )
            val pnpmRes = runCatching { installPnpmCore() }
            val pnpmAct = pnpmRes.getOrNull()
            if (pnpmRes.isFailure || pnpmAct?.ok != true) {
                val diagnostic = pnpmAct?.diagnostic ?: pnpmRes.exceptionOrNull()?.message
                val msg = t(
                    "准备 pnpm 失败，插件未安装" + (diagnostic?.let { "：$it" } ?: ""),
                    "Failed to prepare pnpm, plugin was not installed" + (diagnostic?.let { ": $it" } ?: "")
                )
                _pluginsError.value = msg
                banner(msg)
                return false
            }
        } else {
            banner(t("已从安装包离线释放内置 pnpm，继续安装插件…", "Restored bundled pnpm offline; continuing install…"))
        }
        // Refresh plugin snapshot right away so pnpmAvailable flips true even if the retry fails.
        refreshPlugins()

        val retryRes = runCatching { runtimeController.installPluginFromBridge(trimmed, enabled = true) }
        val retryErr = retryRes.exceptionOrNull()
        if (retryErr != null) {
            val msg = retryErr.message ?: t("安装插件失败", "Failed to install plugin")
            _pluginsError.value = msg
            banner(msg)
            return false
        }
        return applyPluginInstallResult(retryRes.getOrThrow(), trimmed)
    }

    private fun applyPluginInstallResult(act: PluginActionResult, trimmed: String): Boolean {
        if (act.missingPnpm) {
            val msg = t(
                "容器内未安装 pnpm，请先点击上方「安装 pnpm」后再安装第三方/按需插件",
                "pnpm is not installed in the container. Tap 'Install pnpm' above first."
            )
            _pluginsError.value = msg
            banner(msg)
            return false
        }
        if (!act.ok) {
            val msg = act.diagnostic ?: t("安装失败（${act.application}）", "Install failed (${act.application})")
            _pluginsError.value = msg
            banner(msg)
            return false
        }
        if (act.restartRequired) {
            _pluginsRestartRequired.value = true
        }
        banner(
            if (act.restartRequired) {
                t("插件 ${act.name ?: trimmed} 已安装，重启运行环境后生效", "Installed ${act.name ?: trimmed}. Restart runtime to apply.")
            } else {
                t("插件 ${act.name ?: trimmed} 已安装", "Installed ${act.name ?: trimmed}")
            },
            if (act.restartRequired) BannerAction.RESTART_RUNTIME else null
        )
        refreshPlugins()
        return true
    }

    fun removePlugin(name: String) {
        if (!_pluginsBusyName.compareAndSet(null, name)) return
        scope.launch {
            _pluginsError.value = null
            val res = try {
                runCatching { runtimeController.removePluginFromBridge(name) }
            } finally {
                _pluginsBusyName.value = null
            }
            res.onSuccess { act ->
                if (act.ok) {
                    if (act.restartRequired) {
                        _pluginsRestartRequired.value = true
                    }
                    banner(
                        if (act.restartRequired) {
                            t("插件已卸载，重启运行环境后生效", "Plugin removed. Restart runtime to apply.")
                        } else {
                            t("插件已卸载", "Plugin removed")
                        },
                        if (act.restartRequired) BannerAction.RESTART_RUNTIME else null
                    )
                    refreshPlugins()
                } else {
                    val msg = act.diagnostic ?: t("卸载失败（${act.application}）", "Remove failed (${act.application})")
                    _pluginsError.value = msg
                    banner(msg)
                }
            }.onFailure { err ->
                val msg = err.message ?: t("卸载插件失败", "Failed to remove plugin")
                _pluginsError.value = msg
                banner(msg)
            }
        }
    }

    /** Shared, UI-side-effect-free suspend helper: runs the bridge's pnpm install. */
    private suspend fun installPnpmCore(): PluginActionResult = runtimeController.installPnpmFromBridge()

    fun installPnpm() {
        if (!_pluginsBusyName.compareAndSet(null, "__pnpm__")) return
        scope.launch {
            _pluginsError.value = null
            banner(t("正在准备内置 pnpm，请稍候…", "Preparing bundled pnpm…"))
            val res = try {
                val offline = environmentCoordinator.ensureBundledPnpmInstalled(force = true)
                if (offline.getOrDefault(false)) {
                    Result.success(PluginActionResult(ok = true, application = "ready", diagnostic = "bundled pnpm restored offline"))
                } else {
                    runCatching { installPnpmCore() }
                }
            } finally {
                _pluginsBusyName.value = null
            }
            res.onSuccess { act ->
                if (act.ok) {
                    banner(t("内置 pnpm 已就绪，现在可以安装按需与本地插件", "pnpm is ready. You can now install plugins."))
                    refreshPlugins()
                } else {
                    val msg = act.diagnostic ?: t("pnpm 安装失败", "Failed to install pnpm")
                    _pluginsError.value = msg
                    banner(msg)
                }
            }.onFailure { err ->
                val msg = err.message ?: t("pnpm 安装失败", "Failed to install pnpm")
                _pluginsError.value = msg
                banner(msg)
            }
        }
    }

    /**
     * Sets one ACP config option on the active chat. [onResult] runs on the main thread with the
     * complete option list after the change, or `null` when nothing was applied (failure, chat
     * switched meanwhile, or no attached writable chat).
     */
    fun setConfigOption(
        configId: String,
        value: String,
        onResult: (List<AcpConfigOption>?) -> Unit = {}
    ) {
        if (_activeSessionReadOnly.value || !_sessionAttached.value) {
            onResult(null)
            return
        }
        val sid = _activeSessionId.value ?: run {
            onResult(null)
            return
        }
        scope.launch {
            val result = runCatching {
                val raw = runtimeController.setConfigOption(sid, configId, value)
                if (sid != _activeSessionId.value) return@runCatching null
                val updated = runCatching {
                    json.decodeFromString<List<AcpConfigOption>>(raw)
                }.getOrNull()
                if (updated != null && updated.isNotEmpty()) {
                    _configOptions.value = updated
                } else {
                    _configOptions.value = _configOptions.value.map {
                        if (it.id == configId) it.copy(currentValue = value) else it
                    }
                }
                _configOptions.value
            }.onFailure {
                banner(t("切换失败：${it.message}", "Config update failed: ${it.message}"))
            }
            onResult(result.getOrNull())
        }
    }

    // ------------------------------------------------------------------------------------------
    // Prompting
    // ------------------------------------------------------------------------------------------

    fun sendPromptOrCommand(
        input: String,
        images: List<UiImageAttachment> = emptyList(),
        appendUserBubble: Boolean = true,
        hasContainerFiles: Boolean = false
    ): Boolean {
        val trimmed = input.trim()
        if ((trimmed.isEmpty() && images.isEmpty()) || _streaming.value || _activeSessionReadOnly.value) return false

        val hasFastChatApiKey = settingsStore.hasApiKey.value ||
            settingsStore.firstReadyThirdPartyFastChatConfig() != null
        if (images.isEmpty() && !hasContainerFiles && shouldUseFastChatFallback(
                runtimeState = runtimeStatus.value.state,
                hasEverAttachedAcpSession = hasEverAttachedAcpSession,
                sessionAttached = _sessionAttached.value,
                activeSessionId = _activeSessionId.value,
                sessionTransitionInProgress = sessionTransitionInProgress,
                isEnvInstallBusy = environmentCoordinator.isInstallBusy(),
                isRootfsReady = environmentCoordinator.isRootfsReady(),
                hasApiKey = hasFastChatApiKey,
                nativeCoreAvailable = DshnNativeCore.isAvailable,
                trimmedInput = trimmed
            )
        ) {
            return sendFastChatPrompt(trimmed, appendUserBubble)
        }

        if (_sessionBusy.value) {
            banner(t("正在加载对话，请稍候再发送…", "The chat is still loading, please send again in a moment…"))
            return false
        }
        val sid = _activeSessionId.value
        if (sid.isNullOrBlank()) {
            if (ensurePrerequisites()) {
                banner(
                    if (runtimeStatus.value.state == RuntimeLifecycleState.STARTING || _sessionBusy.value) {
                        t("运行环境正在启动，请稍候…", "The runtime is still starting, please wait…")
                    } else {
                        t("还没有可用的对话，请先启动运行环境", "No active chat yet. Start the runtime first.")
                    }
                )
            }
            return false
        }
        if (!isRuntimeUsable()) {
            if (environmentCoordinator.isInstallBusy()) {
                environmentCoordinator.showInstallingBanner()
                return false
            }
            when (runtimeStatus.value.state) {
                RuntimeLifecycleState.STARTING ->
                    banner(t("运行环境正在启动，请稍候…", "The runtime is still starting, please wait…"))
                RuntimeLifecycleState.STOPPING ->
                    banner(t("运行环境正在停止，请稍后再启动", "The runtime is stopping; start it again in a moment"))
                else -> banner(
                    t("运行环境未运行，请先启动或重启运行环境", "Runtime is not running. Start or restart it first."),
                    BannerAction.RESTART_RUNTIME
                )
            }
            return false
        }
        if (!_sessionAttached.value) {
            reattachActiveSessionAfterRestart()
            banner(t("正在重新连接对话，请稍候再试…", "Reconnecting chat session, please try again shortly…"))
            return false
        }

        if (images.isEmpty() && trimmed.startsWith("/")) {
            val cmdName = trimmed.removePrefix("/").substringBefore(' ').trim()
            if (_slashCommands.value.any { it.name == cmdName }) {
                scope.launch {
                    if (appendUserBubble) {
                        appendMessage(UiChatMessage("user-${UUID.randomUUID()}", "user", trimmed))
                    }
                    runCatching {
                        runtimeController.executeCommandFromBridge(sid, trimmed)
                    }.onSuccess { res ->
                        if (sid == _activeSessionId.value) {
                            val resultObj = runCatching { res["result"]?.jsonObject }.getOrNull()
                            val text = resultObj?.get("text")?.jsonPrimitive?.contentOrNull
                                ?: res.toString()
                            appendSystemMessage("/$cmdName · $text")
                        }
                    }.onFailure {
                        if (sid == _activeSessionId.value) {
                            appendSystemMessage(t("/$cmdName 执行失败：${it.message}", "/$cmdName failed: ${it.message}"), isError = true)
                        }
                    }
                }
                return true
            }
        }

        if (sid in settingsStore.current().archivedSessionIds) {
            settingsStore.update { cur ->
                cur.copy(archivedSessionIds = cur.archivedSessionIds - sid, selectedSessionId = sid)
            }
        }

        val handoffSelection = if (fastChatHasLocalTurns) {
            FastChatHandoff.selectTurnsWithMetadata(
                messages = _messages.value.map { FastChatSourceMessage(it.id, it.role, it.text) },
                excludeTrailingUserIfRetry = !appendUserBubble
            )
        } else {
            FastChatHandoffSelection(emptyList())
        }
        val priorFastTurns = handoffSelection.turns
        val wirePrompt = if (priorFastTurns.isNotEmpty()) {
            FastChatHandoff.pack(priorFastTurns, trimmed, sessionId = sid)
        } else {
            trimmed
        }
        val trackFastHandoff = fastChatHasLocalTurns

        _interruptedTurnBanner.value = null
        val displayPrompt = trimmed.ifBlank { if (images.isNotEmpty()) t("请分析这张图片", "Analyze this image") else "" }
        lastSubmittedPromptText = displayPrompt
        if (appendUserBubble) {
            appendMessage(UiChatMessage("user-${UUID.randomUUID()}", "user", displayPrompt, images = images))
        }
        if (priorFastTurns.isNotEmpty()) {
            if (handoffSelection.truncated) {
                val zhParts = buildList {
                    if (handoffSelection.droppedTurns > 0) add("已省略较早的 ${handoffSelection.droppedTurns} 条消息")
                    if (handoffSelection.clippedTurns > 0) add("已截断 ${handoffSelection.clippedTurns} 条超长消息")
                }.joinToString("，")
                val enParts = buildList {
                    if (handoffSelection.droppedTurns > 0) add("omitted ${handoffSelection.droppedTurns} earlier turn(s)")
                    if (handoffSelection.clippedTurns > 0) add("clipped ${handoffSelection.clippedTurns} long turn(s)")
                }.joinToString(", ")
                val notice = t(
                    "DSH 已就绪，已衔接最近的极速直连上下文（受长度上限限制：$zhParts）",
                    "DSH ready — handed off recent Fast Chat context (length cap reached: $enParts)"
                )
                banner(notice)
                appendSystemMessage(notice)
            } else {
                banner(t("DSH 已就绪，已自动衔接极速直连上下文", "DSH ready — Fast Chat context handed off"))
            }
        }

        val assistantId = "asst-${UUID.randomUUID()}"
        streamingSessions.add(sid)
        speedTracker.onTurnStarted(sid)
        if (trackFastHandoff) {
            inFlightFastChatHandoffSessionId = sid
        }
        currentStreamSessionId = sid
        currentAssistantMsgId = assistantId
        streamTextBuf.clear()
        streamThinkBuf.clear()
        streamImages.clear()
        streamTools.clear()
        streamFlushJob?.cancel()
        streamFlushJob = null
        streamFlushDirty = false
        streamFirstChunkEmitted = false
        syncActiveStreamingFlag()
        appendMessage(UiChatMessage(assistantId, "assistant", isStreaming = true))

        scope.launch {
            runCatching {
                check(sid == _activeSessionId.value && _sessionAttached.value) {
                    t("对话已关闭或切换，消息未发送", "The chat was closed or switched; message not sent")
                }
                if (images.isEmpty()) {
                    runtimeController.sendPrompt(UUID.randomUUID().toString(), sid, wirePrompt)
                } else {
                    val effectiveWireText = wirePrompt.ifBlank { displayPrompt }
                    val blocksJson = kotlinx.serialization.json.buildJsonArray {
                        for (img in images) {
                            addJsonObject {
                                put("type", "image")
                                put("mimeType", img.mimeType)
                                put("data", img.base64Data)
                            }
                        }
                        if (effectiveWireText.isNotBlank()) {
                            addJsonObject {
                                put("type", "text")
                                put("text", effectiveWireText)
                            }
                        }
                    }.toString()
                    runtimeController.sendPromptBlocks(UUID.randomUUID().toString(), sid, blocksJson)
                }
            }.onFailure { err ->
                if (inFlightFastChatHandoffSessionId == sid) {
                    inFlightFastChatHandoffSessionId = null
                }
                streamingSessions.remove(sid)
                if (currentStreamSessionId == sid) {
                    finalizeStreamingMessage()
                }
                syncActiveStreamingFlag()
                if (sid == _activeSessionId.value) {
                    val imageHint = if (images.isNotEmpty()) ImageAttachmentProcessor.imageRejectionHint(err.message) else null
                    val errText = if (imageHint != null) {
                        t("发送失败：${imageHint.first}", "Failed to send: ${imageHint.second}")
                    } else {
                        t("发送失败：${err.message}", "Failed to send: ${err.message}")
                    }
                    _interruptedTurnBanner.value = errText
                    appendSystemMessage(errText, isError = true)
                }
            }
        }
        return true
    }

    fun retryLastPrompt() {
        val last = lastSubmittedPromptText
            ?: _messages.value.lastOrNull { it.role == "user" }?.text
            ?: return
        if (_streaming.value || _sessionBusy.value) return
        val before = _messages.value
        val lastUserIdx = before.indexOfLast { it.role == "user" }
        // Resend the pictures still shown on the retried bubble. Without them a retry/regenerate of an
        // image prompt sent only "请分析这张图片" and the model answered without ever seeing the image.
        val images = before.getOrNull(lastUserIdx)?.images.orEmpty().filter { it.base64Data.isNotBlank() }
        _interruptedTurnBanner.value = null
        if (lastUserIdx >= 0) {
            val head = before.subList(0, lastUserIdx + 1)
            val tail = before.subList(lastUserIdx + 1, before.size)
                .filter { it.role == "system" && it.isUnknownOutcomeBanner }
            _messages.value = head + tail
        }
        if (!sendPromptOrCommand(last, images = images, appendUserBubble = false)) {
            _messages.value = before
        }
    }

    private fun resolveDirectApiModel(settings: dev.dshn.app.data.AppSettings): String {
        val customBase = settings.deepseekBaseUrl?.trim().orEmpty()
        val rawModel = settings.selectedModel.trim()
        val isCustomHost = customBase.isNotEmpty() && !customBase.contains("api.deepseek.com", ignoreCase = true)
        if (isCustomHost && rawModel.isNotEmpty() && !rawModel.equals("deepseek-flash", ignoreCase = true)) {
            return rawModel
        }
        val wantReasoner = rawModel.contains("reasoner", ignoreCase = true) ||
            settings.reasoningEffort.equals("high", ignoreCase = true) ||
            settings.reasoningEffort.equals("max", ignoreCase = true)
        return if (wantReasoner) "deepseek-reasoner" else "deepseek-chat"
    }

    /**
     * Streams a turn directly via Rust `libdshn_core.so` (rustls + zero-copy SSE) so the user can
     * chat in ~0.4 s without waiting for Ubuntu/Node/DSH container cold start.
     */
    private fun sendFastChatPrompt(trimmed: String, appendUserBubble: Boolean): Boolean {
        val isFirstFastTurn = !fastChatHasLocalTurns
        _interruptedTurnBanner.value = null
        lastSubmittedPromptText = trimmed
        if (appendUserBubble) {
            appendMessage(UiChatMessage("${FastChatHandoff.USER_ID_PREFIX}${UUID.randomUUID()}", "user", trimmed))
        }
        if (isFirstFastTurn) {
            banner(
                t(
                    "运行环境启动中，已通过极速直连先行回复，就绪后自动衔接 DSH 上下文",
                    "Runtime starting — replying via Rust Fast Chat; context will hand off to DSH once ready"
                )
            )
        }

        val historySnapshot = _messages.value
            .filter { (it.role == "user" || it.role == "assistant") && it.text.isNotBlank() }
            .takeLast(16)

        val assistantId = "${FastChatHandoff.ASSISTANT_ID_PREFIX}${UUID.randomUUID()}"
        fastChatActive = true
        fastChatHasLocalTurns = true
        currentStreamSessionId = null
        currentAssistantMsgId = assistantId
        streamTextBuf.clear()
        streamThinkBuf.clear()
        streamTools.clear()
        streamFlushJob?.cancel()
        streamFlushJob = null
        streamFlushDirty = false
        streamFirstChunkEmitted = false
        syncActiveStreamingFlag()
        appendMessage(UiChatMessage(assistantId, "assistant", isStreaming = true))

        val settings = settingsStore.current()
        val thirdPartyFallback = if (!settingsStore.hasApiKey.value) {
            settingsStore.firstReadyThirdPartyFastChatConfig()
        } else {
            null
        }
        val baseUrl = if (thirdPartyFallback != null) {
            normalizeOpenAiBaseUrl(thirdPartyFallback.first.baseUrl)
        } else {
            settings.deepseekBaseUrl?.trim()?.trimEnd('/')?.ifEmpty { null }
                ?: "https://api.deepseek.com"
        }
        val endpointUrl = if (baseUrl.endsWith("/chat/completions")) baseUrl else "$baseUrl/chat/completions"
        val model = thirdPartyFallback?.third?.id ?: resolveDirectApiModel(settings)

        val payloadJson = buildJsonObject {
            put("model", model)
            put("stream", true)
            putJsonObject("stream_options") { put("include_usage", true) }
            putJsonArray("messages") {
                for (msg in historySnapshot) {
                    addJsonObject {
                        put("role", msg.role)
                        put("content", msg.text)
                    }
                }
            }
        }.toString()

        scope.launch(Dispatchers.IO) {
            val apiKey = thirdPartyFallback?.second
                ?: runCatching { settingsStore.getApiKey() }.getOrNull().orEmpty()
            if (apiKey.isBlank()) {
                withContext(Dispatchers.Main.immediate) {
                    fastChatActive = false
                    finalizeStreamingMessage()
                    appendSystemMessage(t("未读取到 API Key", "API key unavailable"), isError = true)
                }
                return@launch
            }
            DshnNativeCore.runFastChatStream(
                endpointUrl = endpointUrl,
                apiKey = apiKey,
                requestBodyJson = payloadJson,
                callback = object : DshnNativeCore.FastChatCallback {
                    override fun onTextDelta(chunk: String) {
                        scope.launch(Dispatchers.Main.immediate) {
                            if (currentAssistantMsgId == assistantId) {
                                streamTextBuf.append(chunk)
                                scheduleStreamingAssistantSync()
                            }
                        }
                    }

                    override fun onReasoningDelta(chunk: String) {
                        scope.launch(Dispatchers.Main.immediate) {
                            if (currentAssistantMsgId == assistantId) {
                                streamThinkBuf.append(chunk)
                                scheduleStreamingAssistantSync()
                            }
                        }
                    }

                    override fun onUsage(promptTokens: Long, completionTokens: Long, totalTokens: Long) {
                        scope.launch(Dispatchers.Main.immediate) {
                            _usageUsed.value = totalTokens
                        }
                    }

                    override fun onDone(finishReason: String) {
                        scope.launch(Dispatchers.Main.immediate) {
                            fastChatActive = false
                            if (currentAssistantMsgId == assistantId) {
                                finalizeStreamingMessage()
                            } else {
                                syncActiveStreamingFlag()
                            }
                            if (finishReason == "cancelled") {
                                appendSystemMessage(t("已停止生成", "Generation stopped"))
                            }
                        }
                    }

                    override fun onError(message: String) {
                        scope.launch(Dispatchers.Main.immediate) {
                            fastChatActive = false
                            if (currentAssistantMsgId == assistantId) {
                                finalizeStreamingMessage()
                            } else {
                                syncActiveStreamingFlag()
                            }
                            val errText = t("极速直连出错：$message", "Rust fast-chat error: $message")
                            _interruptedTurnBanner.value = errText
                            appendSystemMessage(errText, isError = true)
                        }
                    }
                }
            )
        }
        return true
    }

    fun cancelActivePrompt() {
        if (fastChatActive) {
            DshnNativeCore.cancelFastChat()
            return
        }
        val sid = _activeSessionId.value ?: return
        if (!isRuntimeUsable()) {
            streamingSessions.remove(sid)
            if (currentStreamSessionId == sid) finalizeStreamingMessage()
            syncActiveStreamingFlag()
            return
        }
        scope.launch {
            runCatching { runtimeController.cancelPrompt(sid) }
        }
    }

    fun replyAcpPermission(
        optionId: String?,
        cancelled: Boolean,
        grantScope: AcpApprovalGrantScope = AcpApprovalGrantScope.ONCE
    ) {
        val req = _pendingPermission.value ?: return
        val queue = pendingPermissionsBySession[req.sessionId]
        queue?.removeAll { it.requestId == req.requestId }
        if (queue != null && queue.isEmpty()) pendingPermissionsBySession.remove(req.sessionId)

        if (!cancelled && !optionId.isNullOrBlank()) {
            when (grantScope) {
                AcpApprovalGrantScope.ONCE -> Unit
                AcpApprovalGrantScope.TOOL_IN_SESSION -> {
                    permissionApprovalStore.grantToolInSession(req.sessionId, req.toolName)
                    if (settingsStore.current().acpApprovalPolicy == AcpApprovalPolicy.ASK_EVERY_TIME) {
                        settingsStore.update { it.copy(acpApprovalPolicy = AcpApprovalPolicy.REMEMBER_IN_SESSION) }
                    }
                    val toolLabel = req.toolName?.takeIf { it.isNotBlank() } ?: t("该工具", "this tool")
                    banner(t("本对话已免确认「$toolLabel」", "Auto-allowing \"$toolLabel\" in this chat"))
                }
                AcpApprovalGrantScope.ALL_IN_SESSION -> {
                    permissionApprovalStore.grantSessionAll(req.sessionId)
                    if (settingsStore.current().acpApprovalPolicy == AcpApprovalPolicy.ASK_EVERY_TIME) {
                        settingsStore.update { it.copy(acpApprovalPolicy = AcpApprovalPolicy.REMEMBER_IN_SESSION) }
                    }
                    banner(t("本对话已开启免确认授权", "Auto-allowing actions in this chat"))
                }
                AcpApprovalGrantScope.ALWAYS_ALL_CHATS -> {
                    settingsStore.update { it.copy(acpApprovalPolicy = AcpApprovalPolicy.AUTO_APPROVE_ALL) }
                    banner(t("已开启全局自动授权，后续操作不再弹窗", "Auto-approval enabled for all chats"))
                }
            }
        }

        scope.launch {
            runCatching { runtimeController.replyPermission(req.requestId, optionId.orEmpty(), cancelled) }
        }
        drainAutoApprovablePendingPermissions()
        syncPendingDialogs()
    }

    fun setAcpApprovalPolicy(policy: AcpApprovalPolicy, notify: Boolean = true) {
        val changed = settingsStore.current().acpApprovalPolicy != policy
        if (changed) {
            settingsStore.update { it.copy(acpApprovalPolicy = policy) }
        }
        if (policy == AcpApprovalPolicy.ASK_EVERY_TIME) {
            permissionApprovalStore.clearAllGrants()
        }
        drainAutoApprovablePendingPermissions()
        syncPendingDialogs()
        if (notify && changed) {
            val msg = when (policy) {
                AcpApprovalPolicy.REMEMBER_IN_SESSION -> t("已设为：授权后本对话免重复确认", "Approval policy: remember per chat")
                AcpApprovalPolicy.AUTO_APPROVE_ALL -> t("已设为：全局自动允许（不再弹窗）", "Approval policy: auto-allow all")
                AcpApprovalPolicy.ASK_EVERY_TIME -> t("已设为：每次操作都弹窗确认", "Approval policy: ask every time")
            }
            banner(msg)
        }
    }

    fun setActiveSessionTrustAll(enabled: Boolean) {
        val sid = _activeSessionId.value ?: return
        if (enabled) {
            permissionApprovalStore.grantSessionAll(sid)
            if (settingsStore.current().acpApprovalPolicy == AcpApprovalPolicy.ASK_EVERY_TIME) {
                settingsStore.update { it.copy(acpApprovalPolicy = AcpApprovalPolicy.REMEMBER_IN_SESSION) }
            }
            banner(t("本对话已开启免确认授权", "Auto-allowing actions in this chat"))
        } else {
            permissionApprovalStore.revokeSessionAll(sid)
            if (settingsStore.current().acpApprovalPolicy == AcpApprovalPolicy.AUTO_APPROVE_ALL) {
                settingsStore.update { it.copy(acpApprovalPolicy = AcpApprovalPolicy.REMEMBER_IN_SESSION) }
            }
            banner(t("本对话已恢复按需确认", "Restored approval prompts for this chat"))
        }
        drainAutoApprovablePendingPermissions()
        syncPendingDialogs()
    }

    fun revokeActiveSessionToolApproval(toolName: String) {
        val sid = _activeSessionId.value ?: return
        permissionApprovalStore.revokeToolInSession(sid, toolName)
        syncActiveSessionApprovals()
    }

    fun clearActiveSessionApprovals() {
        val sid = _activeSessionId.value ?: return
        permissionApprovalStore.clearSessionGrants(sid)
        syncActiveSessionApprovals()
        banner(t("已清除本对话的免确认授权", "Cleared remembered approvals for this chat"))
    }

    private fun drainAutoApprovablePendingPermissions() {
        val policy = settingsStore.current().acpApprovalPolicy
        val autoApproved = mutableListOf<Pair<String, String>>()
        val mapIter = pendingPermissionsBySession.entries.iterator()
        while (mapIter.hasNext()) {
            val (sid, queue) = mapIter.next()
            val qIter = queue.iterator()
            while (qIter.hasNext()) {
                val pending = qIter.next()
                val optId = permissionApprovalStore.resolveAutoApproveOptionId(
                    policy = policy,
                    sessionId = sid,
                    toolName = pending.toolName,
                    options = pending.options
                )
                if (optId != null) {
                    qIter.remove()
                    autoApproved += pending.requestId to optId
                }
            }
            if (queue.isEmpty()) mapIter.remove()
        }
        if (autoApproved.isNotEmpty()) {
            scope.launch {
                for ((reqId, optId) in autoApproved) {
                    runCatching { runtimeController.replyPermission(reqId, optId, cancelled = false) }
                }
            }
        }
    }

    fun replyUserQuestion(answers: List<UserQuestionAnswer>, cancelled: Boolean) {
        val req = _pendingQuestion.value ?: return
        val key = req.sessionId.orEmpty()
        val queue = pendingQuestionsBySession[key]
        queue?.removeAll { it.requestId == req.requestId }
        if (queue != null && queue.isEmpty()) pendingQuestionsBySession.remove(key)
        syncPendingDialogs()
        scope.launch {
            runtimeController.replyQuestion(req.requestId, answers, cancelled)
        }
    }

    fun refreshLogsAndStatus() {
        scope.launch {
            _runtimeLogs.value = runtimeController.getRecentLogs(200)
        }
    }

    fun clearRuntimeLogs() {
        scope.launch {
            runtimeController.clearLogs()
            _runtimeLogs.value = emptyList()
        }
    }

    suspend fun getStatusSnapshot(): RuntimeStatusSnapshot? = runtimeController.getStatusSnapshot()

    suspend fun getRecentLogs(maxLines: Int = 100): List<String> = runtimeController.getRecentLogs(maxLines)

    private fun handleSessionUpdateJson(sessionId: String, jsonText: String) {
        val activeSid = _activeSessionId.value
        val u = runCatching { json.parseToJsonElement(jsonText).jsonObject }.getOrNull() ?: return
        val type = u["type"]?.jsonPrimitive?.contentOrNull
        val effectiveSid = sessionId.ifBlank { activeSid.orEmpty() }
        // Record tool_call metadata & generation speed timing for EVERY session (including background chats)
        when (type) {
            "agent_message_chunk", "agent_thought_chunk" -> {
                if (effectiveSid.isNotEmpty()) speedTracker.onModelOutputChunk(effectiveSid)
            }
            "tool_call" -> {
                if (effectiveSid.isNotEmpty()) speedTracker.onToolCallStarted(effectiveSid)
                val id = u["toolCallId"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val title = u["title"]?.jsonPrimitive?.contentOrNull
                permissionApprovalStore.recordToolCall(
                    sessionId = effectiveSid,
                    toolCallId = id,
                    title = title,
                    rawInput = u["rawInput"]
                )
            }
        }
        if (sessionId.isNotEmpty() && activeSid != null && sessionId != activeSid) {
            return
        }
        if (type in setOf("agent_message_chunk", "agent_thought_chunk", "tool_call", "tool_call_update") &&
            currentAssistantMsgId == null && activeSid != null && activeSid in streamingSessions
        ) {
            val assistantId = "asst-${UUID.randomUUID()}"
            currentStreamSessionId = activeSid
            currentAssistantMsgId = assistantId
            streamTextBuf.clear()
            streamThinkBuf.clear()
            streamImages.clear()
            streamTools.clear()
            streamFlushJob?.cancel()
            streamFlushJob = null
            streamFlushDirty = false
            streamFirstChunkEmitted = false
            appendMessage(UiChatMessage(assistantId, "assistant", isStreaming = true))
        }
        when (type) {
            "agent_message_chunk" -> {
                val imgB64 = u["imageBase64"]?.jsonPrimitive?.contentOrNull
                val imgMime = u["imageMimeType"]?.jsonPrimitive?.contentOrNull
                if (!imgB64.isNullOrBlank() && !imgMime.isNullOrBlank()) {
                    streamImages.add(
                        UiImageAttachment(
                            id = "asst-img-${UUID.randomUUID()}",
                            mimeType = imgMime,
                            base64Data = imgB64
                        )
                    )
                    flushStreamingAssistantMessageNow()
                } else {
                    streamTextBuf.append(u["text"]?.jsonPrimitive?.contentOrNull.orEmpty())
                    scheduleStreamingAssistantSync()
                }
            }
            "agent_thought_chunk" -> {
                streamThinkBuf.append(u["text"]?.jsonPrimitive?.contentOrNull.orEmpty())
                scheduleStreamingAssistantSync()
            }
            "tool_call" -> {
                val id = u["toolCallId"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val title = u["title"]?.jsonPrimitive?.contentOrNull ?: "tool"
                val status = u["status"]?.jsonPrimitive?.contentOrNull ?: "running"
                val rawIn = u["rawInput"]?.let { summarizeJson(it) }.orEmpty()
                val idx = streamTools.indexOfFirst { it.toolCallId == id }
                val tc = UiToolCall(id, title, status, inputSummary = rawIn)
                if (idx >= 0) streamTools[idx] = tc else streamTools.add(tc)
                flushStreamingAssistantMessageNow()
            }
            "tool_call_update" -> {
                val id = u["toolCallId"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val status = u["status"]?.jsonPrimitive?.contentOrNull ?: ""
                val extractedText = u["contentText"]?.jsonPrimitive?.contentOrNull
                val contentStr = extractedText?.let { clipToolSummary(it) }
                    ?: u["content"]?.let { summarizeJson(it) }.orEmpty()
                val unknown = contentStr.contains("TOOL_OUTCOME_UNKNOWN")
                val idx = streamTools.indexOfFirst { it.toolCallId == id }
                if (idx >= 0) {
                    val prev = streamTools[idx]
                    streamTools[idx] = prev.copy(
                        status = status.ifEmpty { prev.status },
                        outputSummary = if (contentStr.isNotEmpty()) contentStr else prev.outputSummary,
                        isError = status == "failed" || status == "error" || prev.isError,
                        outcomeUnknown = prev.outcomeUnknown || unknown
                    )
                } else {
                    streamTools.add(
                        UiToolCall(
                            toolCallId = id,
                            title = "tool",
                            status = status,
                            outputSummary = contentStr,
                            isError = status == "failed",
                            outcomeUnknown = unknown
                        )
                    )
                }
                flushStreamingAssistantMessageNow()
            }
            "usage_update" -> {
                _usageUsed.value = u["used"]?.jsonPrimitive?.longOrNull ?: _usageUsed.value
                _usageSize.value = u["size"]?.jsonPrimitive?.longOrNull ?: _usageSize.value
            }
            "config_option_update" -> {
                val cfg = runCatching {
                    u["configOptions"]?.let { el ->
                        json.decodeFromJsonElement(ListSerializer(AcpConfigOption.serializer()), el)
                    }
                }.getOrNull()
                if (cfg != null) _configOptions.value = cfg
            }
        }
    }

    private fun clipToolSummary(raw: String, maxChars: Int = 16_000): String {
        if (raw.length <= maxChars) return raw
        return raw.take(maxChars) + "\n… " + t("（共 ${raw.length} 字符，已显示前 $maxChars 字符）", "(${raw.length} chars total; showing first $maxChars)")
    }

    private fun summarizeJson(elem: JsonElement): String = clipToolSummary(elem.toString())

    /**
     * Emits the very first streaming chunk immediately (0 ms TTFT penalty) and coalesces
     * rapid subsequent token bursts on a 40 ms window to avoid O(N) String + List allocations per token.
     */
    private fun scheduleStreamingAssistantSync() {
        if (!streamFirstChunkEmitted) {
            streamFirstChunkEmitted = true
            flushStreamingAssistantMessageNow()
            return
        }
        streamFlushDirty = true
        if (streamFlushJob?.isActive == true) return
        streamFlushJob = scope.launch {
            delay(40)
            if (streamFlushDirty) {
                streamFlushDirty = false
                syncStreamingAssistantMessage()
            }
        }
    }

    private fun flushStreamingAssistantMessageNow() {
        streamFlushJob?.cancel()
        streamFlushJob = null
        streamFlushDirty = false
        syncStreamingAssistantMessage()
    }

    private fun syncStreamingAssistantMessage() {
        val msgId = currentAssistantMsgId ?: return
        val updated = UiChatMessage(
            id = msgId,
            role = "assistant",
            text = streamTextBuf.toString(),
            thinking = streamThinkBuf.toString(),
            images = streamImages.toList(),
            tools = streamTools.toList(),
            isStreaming = true
        )
        _messages.value = _messages.value.map { if (it.id == msgId) updated else it }
    }

    private fun finalizeStreamingMessage() {
        streamFlushJob?.cancel()
        streamFlushJob = null
        if (streamFlushDirty && currentAssistantMsgId != null) {
            streamFlushDirty = false
            syncStreamingAssistantMessage()
        }
        streamFirstChunkEmitted = false
        val msgId = currentAssistantMsgId
        currentStreamSessionId = null
        currentAssistantMsgId = null
        streamTextBuf.clear()
        streamThinkBuf.clear()
        streamImages.clear()
        streamTools.clear()
        if (msgId != null) {
            _messages.value = _messages.value.mapNotNull {
                when {
                    it.id != msgId -> it
                    it.text.isEmpty() && it.thinking.isEmpty() && it.tools.isEmpty() && it.images.isEmpty() -> null
                    else -> it.copy(isStreaming = false)
                }
            }
        }
        syncActiveStreamingFlag()
    }

    private fun appendMessage(msg: UiChatMessage) {
        _messages.value = _messages.value + msg
    }

    private fun appendSystemMessage(text: String, isUnknownOutcome: Boolean = false, isError: Boolean = false) {
        appendMessage(
            UiChatMessage(
                id = "sys-${UUID.randomUUID()}",
                role = "system",
                text = text,
                isUnknownOutcomeBanner = isUnknownOutcome,
                isError = isError || isUnknownOutcome
            )
        )
    }

    companion object {
        /**
         * Rust Fast Chat direct-API fallback is ONLY permitted during the initial cold-start
         * `STARTING` window before any ACP session has ever attached. Switching/creating/closing
         * sessions, restarting/stopping the runtime, installing the bundled environment, or
         * running slash commands must always go through the normal ACP guards.
         */
        internal fun shouldUseFastChatFallback(
            runtimeState: RuntimeLifecycleState,
            hasEverAttachedAcpSession: Boolean,
            sessionAttached: Boolean,
            activeSessionId: String?,
            sessionTransitionInProgress: Boolean,
            isEnvInstallBusy: Boolean,
            isRootfsReady: Boolean,
            hasApiKey: Boolean,
            nativeCoreAvailable: Boolean,
            trimmedInput: String
        ): Boolean {
            if (hasEverAttachedAcpSession) return false
            if (sessionAttached || !activeSessionId.isNullOrBlank()) return false
            if (sessionTransitionInProgress) return false
            if (isEnvInstallBusy || !isRootfsReady) return false
            if (runtimeState != RuntimeLifecycleState.STARTING) return false
            if (trimmedInput.startsWith("/")) return false
            if (!hasApiKey || !nativeCoreAvailable) return false
            return true
        }
    }
}
