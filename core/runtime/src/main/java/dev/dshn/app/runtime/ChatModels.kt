package dev.dshn.app.runtime

import dev.dshn.app.acp.PermissionOption
import kotlinx.serialization.Serializable

@Serializable
data class UiImageAttachment(
    val id: String,
    val mimeType: String,
    val base64Data: String,
    val displayName: String = ""
)

data class UiToolCall(
    val toolCallId: String,
    val title: String,
    val status: String,
    val inputSummary: String = "",
    val outputSummary: String = "",
    val isError: Boolean = false,
    val outcomeUnknown: Boolean = false
)

data class UiChatMessage(
    val id: String,
    val role: String, // "user", "assistant", "system"
    val text: String = "",
    val thinking: String = "",
    val images: List<UiImageAttachment> = emptyList(),
    val tools: List<UiToolCall> = emptyList(),
    val isStreaming: Boolean = false,
    val isUnknownOutcomeBanner: Boolean = false,
    val isError: Boolean = false
)

data class PendingAcpPermissionUi(
    val requestId: String,
    val sessionId: String,
    val toolCallId: String?,
    val title: String?,
    val options: List<PermissionOption>,
    val toolName: String? = null,
    val actionSummary: String = "",
    val commandOrTarget: String = "",
    val requestedSandboxMode: String? = null,
    val justification: String? = null,
    val rawInputPreview: String = ""
)
