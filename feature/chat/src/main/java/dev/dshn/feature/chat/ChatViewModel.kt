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
import dev.dshn.app.runtime.ContextInspectSnapshot
import dev.dshn.app.runtime.EnvInstallProgress
import dev.dshn.app.runtime.EnvManifest
import dev.dshn.app.runtime.EnvironmentCoordinator
import dev.dshn.app.runtime.ImageAttachmentProcessor
import dev.dshn.app.runtime.RuntimeSessionCoordinator
import dev.dshn.app.runtime.RuntimeUiStatus
import dev.dshn.app.runtime.SessionApprovalSnapshot
import dev.dshn.app.runtime.SessionSummaryItem
import dev.dshn.app.runtime.SlashCommandDescriptor
import dev.dshn.app.runtime.UiChatMessage
import dev.dshn.app.runtime.UiImageAttachment
import dev.dshn.app.runtime.VoiceManager
import dev.dshn.app.runtime.VoiceUiState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class ChatViewModel(
    settingsStore: SettingsStore,
    private val runtimeSessionCoordinator: RuntimeSessionCoordinator,
    environmentCoordinator: EnvironmentCoordinator,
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

    fun attachImagesFromUris(context: Context, uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            _attachingImage.value = true
            try {
                val cur = _pendingImages.value.toMutableList()
                var added = 0
                for (uri in uris) {
                    if (cur.size >= ImageAttachmentProcessor.MAX_IMAGES_PER_PROMPT) {
                        statusBannerBus.showLocalized(
                            "单条消息最多附加 ${ImageAttachmentProcessor.MAX_IMAGES_PER_PROMPT} 张图片",
                            "Up to ${ImageAttachmentProcessor.MAX_IMAGES_PER_PROMPT} images per message"
                        )
                        break
                    }
                    ImageAttachmentProcessor.loadFromUri(context, uri).fold(
                        onSuccess = { img ->
                            cur.add(img)
                            added++
                        },
                        onFailure = { err ->
                            statusBannerBus.showLocalized(
                                "图片加载失败：${err.message}",
                                "Failed to load image: ${err.message}"
                            )
                        }
                    )
                }
                if (added > 0) {
                    _pendingImages.value = cur
                }
            } finally {
                _attachingImage.value = false
            }
        }
    }

    fun removePendingImage(imageId: String) {
        _pendingImages.value = _pendingImages.value.filterNot { it.id == imageId }
    }

    fun clearPendingImages() {
        _pendingImages.value = emptyList()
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

    fun sendPromptOrCommand(input: String, images: List<UiImageAttachment> = _pendingImages.value): Boolean {
        val ok = runtimeSessionCoordinator.sendPromptOrCommand(input, images = images)
        if (ok && images.isNotEmpty()) {
            _pendingImages.value = emptyList()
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
