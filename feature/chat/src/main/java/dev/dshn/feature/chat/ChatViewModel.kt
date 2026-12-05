package dev.dshn.feature.chat

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.dshn.app.acp.AcpConfigOption
import dev.dshn.app.data.AcpApprovalPolicy
import dev.dshn.app.data.AppSettings
import dev.dshn.app.data.AsrMode
import dev.dshn.app.data.ClipboardHelper
import dev.dshn.app.data.SettingsStore
import dev.dshn.app.data.StatusBannerBus
import dev.dshn.app.runtime.AsrEngine
import dev.dshn.app.runtime.ContainerUploads
import dev.dshn.app.runtime.ContextInspectSnapshot
import dev.dshn.app.runtime.EnvInstallProgress
import dev.dshn.app.runtime.EnvManifest
import dev.dshn.app.runtime.EnvironmentCoordinator
import dev.dshn.app.runtime.ImageAttachmentProcessor
import dev.dshn.app.runtime.RuntimeLifecycleState
import dev.dshn.app.runtime.RuntimeSessionCoordinator
import dev.dshn.app.runtime.RuntimeUiStatus
import dev.dshn.app.runtime.SessionApprovalSnapshot
import dev.dshn.app.runtime.SessionSummaryItem
import dev.dshn.app.runtime.SlashCommandDescriptor
import dev.dshn.app.runtime.UiChatMessage
import dev.dshn.app.runtime.UiImageAttachment
import dev.dshn.app.runtime.UiPendingUpload
import dev.dshn.app.runtime.VoiceManager
import dev.dshn.app.runtime.VoiceUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

class ChatViewModel(
    settingsStore: SettingsStore,
    private val runtimeSessionCoordinator: RuntimeSessionCoordinator,
    private val environmentCoordinator: EnvironmentCoordinator,
    private val voiceManager: VoiceManager,
    private val clipboardHelper: ClipboardHelper,
    private val statusBannerBus: StatusBannerBus
) : ViewModel() {

    val settings: StateFlow<AppSettings> = settingsStore.settings
    val hasApiKey: StateFlow<Boolean> = settingsStore.hasApiKey
    val hasConfiguredThirdPartyProvider: StateFlow<Boolean> = settingsStore.hasConfiguredThirdPartyProvider
    val hasAnyModelCredential: StateFlow<Boolean> = settingsStore.hasAnyModelCredential
    val runtimeStatus: StateFlow<RuntimeUiStatus> = runtimeSessionCoordinator.runtimeStatus
    val messages: StateFlow<List<UiChatMessage>> = runtimeSessionCoordinator.messages
    val activeSessionId: StateFlow<String?> = runtimeSessionCoordinator.activeSessionId
    val activeSessionReadOnly: StateFlow<Boolean> = runtimeSessionCoordinator.activeSessionReadOnly
    val sessionAttached: StateFlow<Boolean> = runtimeSessionCoordinator.sessionAttached
    val activeCwd: StateFlow<String> = runtimeSessionCoordinator.activeCwd
    val streaming: StateFlow<Boolean> = runtimeSessionCoordinator.streaming
    val sessionBusy: StateFlow<Boolean> = runtimeSessionCoordinator.sessionBusy
    val configOptions: StateFlow<List<AcpConfigOption>> = runtimeSessionCoordinator.configOptions
    val usageUsed: StateFlow<Long> = runtimeSessionCoordinator.usageUsed
    val usageSize: StateFlow<Long> = runtimeSessionCoordinator.usageSize
    val contextInspect: StateFlow<ContextInspectSnapshot?> = runtimeSessionCoordinator.contextInspect
    val contextInspectLoading: StateFlow<Boolean> = runtimeSessionCoordinator.contextInspectLoading
    val contextInspectError: StateFlow<String?> = runtimeSessionCoordinator.contextInspectError
    val slashCommands: StateFlow<List<SlashCommandDescriptor>> = runtimeSessionCoordinator.slashCommands
    val interruptedTurnBanner: StateFlow<String?> = runtimeSessionCoordinator.interruptedTurnBanner
    val sessions: StateFlow<List<SessionSummaryItem>> = runtimeSessionCoordinator.sessions
    val sessionsLoading: StateFlow<Boolean> = runtimeSessionCoordinator.sessionsLoading
    val sessionsError: StateFlow<String?> = runtimeSessionCoordinator.sessionsError
    val sessionsAwaitingInput: StateFlow<Set<String>> = runtimeSessionCoordinator.sessionsAwaitingInput
    val activeSessionApprovals: StateFlow<SessionApprovalSnapshot> = runtimeSessionCoordinator.activeSessionApprovals
    val envManifest: StateFlow<EnvManifest> = environmentCoordinator.envManifest
    val envInstallProgress: StateFlow<EnvInstallProgress> = environmentCoordinator.envInstallProgress
    val voiceState: StateFlow<VoiceUiState> = voiceManager.state
    val lastCompletedAssistantMessage: StateFlow<Pair<String, String>?> =
        runtimeSessionCoordinator.lastCompletedAssistantMessage
    val nativeFastChatAvailable: Boolean get() = runtimeSessionCoordinator.nativeFastChatAvailable
    val nativeEngineInfo: String get() = runtimeSessionCoordinator.nativeEngineInfo

    private val _pendingImages = MutableStateFlow<List<UiImageAttachment>>(emptyList())
    val pendingImages: StateFlow<List<UiImageAttachment>> = _pendingImages.asStateFlow()

    private val _attachingImage = MutableStateFlow(false)
    val attachingImage: StateFlow<Boolean> = _attachingImage.asStateFlow()

    private val attachMutex = Mutex()
    private var attachJobsInFlight = 0 // main thread only

    /** Bumped whenever pending images are discarded, so a load still in flight cannot resurrect them. */
    private var pendingImagesGeneration = 0

    fun attachImagesFromUris(context: Context, uris: List<Uri>) {
        if (uris.isEmpty()) return
        val appContext = context.applicationContext
        val generation = pendingImagesGeneration
        val cap = ImageAttachmentProcessor.MAX_IMAGES_PER_PROMPT
        attachJobsInFlight++
        _attachingImage.value = true
        viewModelScope.launch {
            try {
                // Serialize picker batches and fold every decoded image into the *latest* list: two
                // results landing close together (album + camera) used to overwrite each other and
                // could push the strip past the per-prompt cap.
                attachMutex.withLock {
                    val failures = mutableListOf<Throwable>()
                    var dropped = 0
                    for ((index, uri) in uris.withIndex()) {
                        if (generation != pendingImagesGeneration) return@withLock
                        if (_pendingImages.value.size >= cap) {
                            dropped += uris.size - index
                            break
                        }
                        ImageAttachmentProcessor.loadFromUri(appContext, uri).fold(
                            onSuccess = { img ->
                                if (generation == pendingImagesGeneration) {
                                    var merge = PendingImageMerge(emptyList(), 0)
                                    _pendingImages.update { cur -> mergePendingImages(cur, listOf(img), cap).also { merge = it }.images }
                                    dropped += merge.dropped
                                }
                            },
                            onFailure = { failures += it }
                        )
                    }
                    attachProblemMessage(failures, dropped, cap)?.let { (zh, en) -> statusBannerBus.showLocalized(zh, en) }
                }
            } finally {
                attachJobsInFlight--
                _attachingImage.value = attachJobsInFlight > 0
            }
        }
    }

    /** Short localized notice in the app-wide status banner (e.g. no camera app installed). */
    fun showNotice(zh: String, en: String) = statusBannerBus.showLocalized(zh, en)

    /**
     * Album/camera pre-check. DSH rejects every image prompt when the model the runtime started with
     * has no image input (ACP initialize did not advertise promptCapabilities.image), so say so before
     * the user picks photos instead of after the send fails. Unknown state lets the pick proceed.
     */
    fun whenImageInputAllowed(onAllowed: () -> Unit) {
        fun usable(state: RuntimeLifecycleState) =
            state == RuntimeLifecycleState.HEALTHY || state == RuntimeLifecycleState.DEGRADED
        if (!usable(runtimeStatus.value.state)) {
            onAllowed()
            return
        }
        viewModelScope.launch {
            val snapshot = runCatching { runtimeSessionCoordinator.getStatusSnapshot() }.getOrNull()
            val snapshotUsable = snapshot != null &&
                (snapshot.state == RuntimeLifecycleState.HEALTHY.name || snapshot.state == RuntimeLifecycleState.DEGRADED.name)
            if (snapshotUsable && snapshot?.imagePromptSupported == false) {
                statusBannerBus.showLocalized(
                    "运行环境启动时使用的模型不支持识图，图片发不出去。请换成支持识图的模型并重启运行环境",
                    "The model the runtime started with has no image input, so images cannot be sent. Switch to a vision-capable model and restart the runtime"
                )
            } else {
                // The picker launcher belongs to the chat screen; if it left composition during this
                // short IPC the launch throws, which must not crash the app.
                try {
                    onAllowed()
                } catch (_: IllegalStateException) {
                }
            }
        }
    }

    fun removePendingImage(imageId: String) {
        _pendingImages.value = _pendingImages.value.filterNot { it.id == imageId }
    }

    fun clearPendingImages() {
        pendingImagesGeneration++
        _pendingImages.value = emptyList()
    }

    private val _pendingFiles = MutableStateFlow<List<UiPendingUpload>>(emptyList())
    val pendingFiles: StateFlow<List<UiPendingUpload>> = _pendingFiles.asStateFlow()

    private val _attachingFile = MutableStateFlow(false)
    val attachingFile: StateFlow<Boolean> = _attachingFile.asStateFlow()

    private fun workspaceBindHostDir(): File? =
        settings.value.extraWorkspaceBindHostPath?.takeIf { it.isNotBlank() }?.let { File(it) }

    /** Copies [uris] into the active session's `uploads` dir inside the container; see [ContainerUploads]. */
    fun attachFilesFromUris(context: Context, uris: List<Uri>) {
        if (uris.isEmpty()) return
        if (!environmentCoordinator.isRootfsReady()) {
            statusBannerBus.showLocalized(
                "运行环境尚未就绪，暂时无法上传文件",
                "The runtime isn't ready yet; files can't be uploaded"
            )
            return
        }
        viewModelScope.launch {
            _attachingFile.value = true
            try {
                val cwd = activeCwd.value.ifBlank { "/root" }
                val containerDir = "${cwd.trimEnd('/')}/uploads"
                val rootfsDir = environmentCoordinator.rootfsDir
                val workspaceBind = workspaceBindHostDir()
                val cur = _pendingFiles.value.toMutableList()
                for (uri in uris) {
                    val existingNames = cur.map { it.displayName }.toSet()
                    ContainerUploads.copyToContainer(
                        context = context,
                        uri = uri,
                        containerDir = containerDir,
                        rootfsDir = rootfsDir,
                        workspaceBindHostDir = workspaceBind,
                        existingNames = existingNames
                    ).fold(
                        onSuccess = { cur.add(it) },
                        onFailure = { err ->
                            statusBannerBus.showLocalized(
                                "文件上传失败：${err.message}",
                                "Upload failed: ${err.message}"
                            )
                        }
                    )
                }
                _pendingFiles.value = cur
            } finally {
                _attachingFile.value = false
            }
        }
    }

    fun removePendingFile(fileId: String) {
        val removed = _pendingFiles.value.firstOrNull { it.id == fileId }
        _pendingFiles.value = _pendingFiles.value.filterNot { it.id == fileId }
        if (removed != null) {
            val rootfsDir = environmentCoordinator.rootfsDir
            val workspaceBind = workspaceBindHostDir()
            viewModelScope.launch(Dispatchers.IO) {
                runCatching {
                    ContainerUploads.containerPathToHost(removed.containerPath, rootfsDir, workspaceBind).delete()
                }
            }
        }
    }

    fun clearPendingFiles(deleteStaged: Boolean = false) {
        val toDelete = if (deleteStaged) _pendingFiles.value else emptyList()
        _pendingFiles.value = emptyList()
        if (toDelete.isNotEmpty()) {
            val rootfsDir = environmentCoordinator.rootfsDir
            val workspaceBind = workspaceBindHostDir()
            viewModelScope.launch(Dispatchers.IO) {
                for (item in toDelete) {
                    runCatching {
                        ContainerUploads.containerPathToHost(item.containerPath, rootfsDir, workspaceBind).delete()
                    }
                }
            }
        }
    }

    /**
     * Clears pending image/file attachments when switching between two distinct chats so files
     * copied into one session's `cwd/uploads` (or images drafted for another chat) never leak into
     * a different session. Ignores initial `null -> sessionId` attach transitions.
     */
    fun onActiveSessionChanged(prevSessionId: String?, newSessionId: String?) {
        if (prevSessionId == null || prevSessionId == newSessionId) return
        pendingImagesGeneration++
        if (_pendingImages.value.isNotEmpty()) _pendingImages.value = emptyList()
        if (_pendingFiles.value.isNotEmpty()) clearPendingFiles(deleteStaged = true)
    }

    fun startVoiceRecording() {
        voiceManager.startRecording { msg ->
            statusBannerBus.showLocalized(msg, msg)
        }
    }

    fun cancelVoiceRecording() = voiceManager.cancelRecording()

    fun stopVoiceRecordingAndTranscribe(onTranscript: (String) -> Unit) =
        voiceManager.stopRecordingAndTranscribe(onTranscript)

    fun startSystemSpeechDictation(isZh: Boolean, onTranscript: (String) -> Unit) =
        voiceManager.startSystemSpeechDictation(isZh, onTranscript)

    /** Ends an active system-recognizer dictation session early (see [VoiceManager.finishSystemDictation]). */
    fun finishSystemDictation() = voiceManager.finishSystemDictation()

    /** Which engine the next mic tap should use; see [VoiceManager.resolveAsrEngineForNextTap]. */
    fun resolveAsrEngineForNextTap(): AsrEngine = voiceManager.resolveAsrEngineForNextTap()

    fun setAsrMode(mode: AsrMode) = voiceManager.setAsrMode(mode)

    fun toggleReadAloud(messageId: String, markdownText: String, isZh: Boolean) =
        voiceManager.toggleReadAloud(messageId, markdownText, isZh)

    fun speakMessage(messageId: String, markdownText: String, isZh: Boolean) =
        voiceManager.speakMessage(messageId, markdownText, isZh)

    fun stopSpeaking() = voiceManager.stopSpeaking()

    fun setTtsVoice(voice: String) = voiceManager.setTtsVoice(voice)

    fun setAutoReadAloud(enabled: Boolean) = voiceManager.setAutoReadAloud(enabled)

    fun refreshSessions() = runtimeSessionCoordinator.refreshSessions()

    fun startNewChat(cwd: String? = null) = runtimeSessionCoordinator.startNewChat(cwd)

    fun switchToSession(item: SessionSummaryItem) = runtimeSessionCoordinator.switchToSession(item)

    fun closeSession(sessionId: String) = runtimeSessionCoordinator.closeSession(sessionId)

    fun setSessionArchived(sessionId: String, archived: Boolean) =
        runtimeSessionCoordinator.setSessionArchived(sessionId, archived)

    fun deleteSession(sessionId: String) = runtimeSessionCoordinator.deleteSession(sessionId)

    fun sendPromptOrCommand(
        input: String,
        images: List<UiImageAttachment> = _pendingImages.value,
        files: List<UiPendingUpload> = _pendingFiles.value,
        isZh: Boolean = true
    ): Boolean {
        val block = ContainerUploads.promptBlock(files, isZh = isZh)
        val finalInput = when {
            block.isBlank() -> input
            input.isBlank() -> block
            else -> "$input\n\n$block"
        }
        val ok = runtimeSessionCoordinator.sendPromptOrCommand(
            finalInput,
            images = images,
            hasContainerFiles = files.isNotEmpty()
        )
        if (ok) {
            if (images.isNotEmpty()) {
                // Drop only what was actually sent; anything still pending stays for the next message.
                val sentIds = images.mapTo(HashSet()) { it.id }
                _pendingImages.update { cur -> cur.filterNot { it.id in sentIds } }
            }
            if (files.isNotEmpty()) _pendingFiles.value = emptyList()
        }
        return ok
    }

    fun retryLastPrompt() = runtimeSessionCoordinator.retryLastPrompt()

    fun cancelActivePrompt() = runtimeSessionCoordinator.cancelActivePrompt()

    fun setConfigOption(
        configId: String,
        value: String,
        onResult: (List<AcpConfigOption>?) -> Unit = {}
    ) = runtimeSessionCoordinator.setConfigOption(configId, value, onResult)

    fun inspectActiveContext() = runtimeSessionCoordinator.inspectActiveContext()

    fun setAcpApprovalPolicy(policy: AcpApprovalPolicy) = runtimeSessionCoordinator.setAcpApprovalPolicy(policy)

    fun setActiveSessionTrustAll(enabled: Boolean) = runtimeSessionCoordinator.setActiveSessionTrustAll(enabled)

    fun revokeActiveSessionToolApproval(toolName: String) =
        runtimeSessionCoordinator.revokeActiveSessionToolApproval(toolName)

    fun clearActiveSessionApprovals() = runtimeSessionCoordinator.clearActiveSessionApprovals()

    fun startRuntimeAndAttach() = runtimeSessionCoordinator.startRuntimeAndAttach()

    fun restartRuntime() = runtimeSessionCoordinator.restartRuntime()

    fun copyToClipboard(label: String, text: String) = clipboardHelper.copy(label, text)

    class Factory(
        private val settingsStore: SettingsStore,
        private val runtimeSessionCoordinator: RuntimeSessionCoordinator,
        private val environmentCoordinator: EnvironmentCoordinator,
        private val voiceManager: VoiceManager,
        private val clipboardHelper: ClipboardHelper,
        private val statusBannerBus: StatusBannerBus
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass.isAssignableFrom(ChatViewModel::class.java))
            return ChatViewModel(
                settingsStore = settingsStore,
                runtimeSessionCoordinator = runtimeSessionCoordinator,
                environmentCoordinator = environmentCoordinator,
                voiceManager = voiceManager,
                clipboardHelper = clipboardHelper,
                statusBannerBus = statusBannerBus
            ) as T
        }
    }
}
