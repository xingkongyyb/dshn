package dev.dshn.app.runtime

import dev.dshn.app.acp.PermissionOption
import dev.dshn.app.data.AcpApprovalPolicy
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/** Scope selected by the user when approving an ACP permission request. */
enum class AcpApprovalGrantScope {
    ONCE,
    TOOL_IN_SESSION,
    ALL_IN_SESSION,
    ALWAYS_ALL_CHATS
}

/** Snapshot of remembered per-session ACP grants for UI display and revocation. */
data class SessionApprovalSnapshot(
    val trustAll: Boolean = false,
    val trustedTools: Set<String> = emptySet()
) {
    val hasAnyGrant: Boolean get() = trustAll || trustedTools.isNotEmpty()
}

/** Parsed human-readable metadata extracted from a preceding ACP `tool_call` update. */
data class AcpToolCallMetadata(
    val toolCallId: String,
    val toolName: String,
    val summary: String = "",
    val commandOrTarget: String = "",
    val requestedSandboxMode: String? = null,
    val justification: String? = null,
    val rawInputPreview: String = ""
)

/**
 * Pure in-memory store for:
 * 1. Correlating ACP `tool_call` updates with subsequent `session/request_permission` requests
 *    (DSH `dsh-acp` sends only `toolCallId` in `session/request_permission` right after draining `tool_call`).
 * 2. Remembering user-granted per-tool / per-session auto-approvals so authorized operations do not
 *    trigger repetitive confirmation dialogs.
 */
class AcpPermissionApprovalStore {
    private val trustedSessions = LinkedHashSet<String>()
    private val trustedToolsBySession = LinkedHashMap<String, LinkedHashSet<String>>()
    private val recentToolCalls = LinkedHashMap<String, LinkedHashMap<String, AcpToolCallMetadata>>()

    @Synchronized
    fun recordToolCall(sessionId: String, toolCallId: String, title: String?, rawInput: JsonElement?) {
        if (toolCallId.isBlank()) return
        val sid = sessionId.trim()
        val perSession = recentToolCalls.getOrPut(sid) { LinkedHashMap() }
        val meta = extractToolCallMetadata(toolCallId = toolCallId, title = title, rawInput = rawInput)
        perSession[toolCallId] = meta
        while (perSession.size > MAX_CACHED_TOOLS_PER_SESSION) {
            val eldest = perSession.entries.iterator().next().key
            perSession.remove(eldest)
        }
    }

    @Synchronized
    fun lookupToolCall(sessionId: String, toolCallId: String?): AcpToolCallMetadata? {
        if (toolCallId.isNullOrBlank()) return null
        val sid = sessionId.trim()
        return recentToolCalls[sid]?.get(toolCallId)
            ?: recentToolCalls.values.firstNotNullOfOrNull { it[toolCallId] }
    }

    @Synchronized
    fun grantSessionAll(sessionId: String) {
        if (sessionId.isBlank()) return
        trustedSessions.add(sessionId)
    }

    @Synchronized
    fun revokeSessionAll(sessionId: String) {
        trustedSessions.remove(sessionId)
    }

    @Synchronized
    fun grantToolInSession(sessionId: String, toolName: String?) {
        val norm = normalizeToolName(toolName) ?: return
        if (sessionId.isBlank()) return
        trustedToolsBySession.getOrPut(sessionId) { LinkedHashSet() }.add(norm)
    }

    @Synchronized
    fun revokeToolInSession(sessionId: String, toolName: String) {
        val norm = normalizeToolName(toolName) ?: return
        val set = trustedToolsBySession[sessionId] ?: return
        set.remove(norm)
        if (set.isEmpty()) trustedToolsBySession.remove(sessionId)
    }

    @Synchronized
    fun clearSession(sessionId: String) {
        trustedSessions.remove(sessionId)
        trustedToolsBySession.remove(sessionId)
        recentToolCalls.remove(sessionId)
    }

    @Synchronized
    fun clearSessionGrants(sessionId: String) {
        trustedSessions.remove(sessionId)
        trustedToolsBySession.remove(sessionId)
    }

    @Synchronized
    fun clearAllGrants() {
        trustedSessions.clear()
        trustedToolsBySession.clear()
    }

    @Synchronized
    fun snapshotForSession(sessionId: String?): SessionApprovalSnapshot {
        if (sessionId.isNullOrBlank()) return SessionApprovalSnapshot()
        return SessionApprovalSnapshot(
            trustAll = sessionId in trustedSessions,
            trustedTools = trustedToolsBySession[sessionId]?.toSet().orEmpty()
        )
    }

    /**
     * Returns the allow optionId to auto-reply with, or `null` if user confirmation is still required.
     */
    @Synchronized
    fun resolveAutoApproveOptionId(
        policy: AcpApprovalPolicy,
        sessionId: String,
        toolName: String?,
        options: List<PermissionOption>
    ): String? {
        val allowOptionId = pickAllowOptionId(options) ?: return null
        return when (policy) {
            AcpApprovalPolicy.AUTO_APPROVE_ALL -> allowOptionId
            AcpApprovalPolicy.ASK_EVERY_TIME -> null
            AcpApprovalPolicy.REMEMBER_IN_SESSION -> {
                if (sessionId in trustedSessions) return allowOptionId
                val norm = normalizeToolName(toolName)
                if (norm != null && trustedToolsBySession[sessionId]?.contains(norm) == true) {
                    allowOptionId
                } else {
                    null
                }
            }
        }
    }

    companion object {
        private const val MAX_CACHED_TOOLS_PER_SESSION = 128

        fun normalizeToolName(raw: String?): String? =
            raw?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }

        fun pickAllowOptionId(options: List<PermissionOption>): String? {
            if (options.isEmpty()) return null
            return options.firstOrNull { it.kind == "allow_always" }?.optionId?.takeIf { it.isNotBlank() }
                ?: options.firstOrNull { it.kind == "allow_once" }?.optionId?.takeIf { it.isNotBlank() }
                ?: options.firstOrNull { it.kind?.startsWith("allow") == true }?.optionId?.takeIf { it.isNotBlank() }
                ?: options.firstOrNull { it.optionId == "allow-once" || it.optionId == "allow" }?.optionId
        }

        fun pickRejectOptionId(options: List<PermissionOption>): String? {
            if (options.isEmpty()) return null
            return options.firstOrNull { it.kind == "reject_once" }?.optionId?.takeIf { it.isNotBlank() }
                ?: options.firstOrNull { it.kind?.startsWith("reject") == true }?.optionId?.takeIf { it.isNotBlank() }
                ?: options.firstOrNull { it.optionId == "reject-once" || it.optionId == "reject" }?.optionId
        }

        fun extractToolCallMetadata(
            toolCallId: String,
            title: String?,
            rawInput: JsonElement?
        ): AcpToolCallMetadata {
            val toolName = title?.trim().orEmpty()
            val obj = rawInput as? JsonObject
            if (obj == null) {
                val preview = when (rawInput) {
                    is JsonPrimitive -> rawInput.contentOrNull.orEmpty()
                    null -> ""
                    else -> rawInput.toString()
                }.trim().take(500)
                return AcpToolCallMetadata(
                    toolCallId = toolCallId,
                    toolName = toolName,
                    rawInputPreview = preview
                )
            }

            fun str(vararg keys: String): String? = keys.firstNotNullOfOrNull { k ->
                obj[k]?.let { el -> runCatching { el.jsonPrimitive.contentOrNull }.getOrNull() }
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
            }

            val description = str("description", "summary", "title").orEmpty()
            val command = str("command", "cmd", "script")
            val workdir = str("workdir", "cwd")
            val filePath = str("file_path", "path", "target", "destination")
            val url = str("url", "uri")
            val requestedMode = str("sandbox_permissions", "permission_mode")
            val justification = str("justification", "reason")

            val commandOrTarget = when {
                command != null -> buildString {
                    if (workdir != null) append("[$workdir] ")
                    append(command)
                }
                filePath != null -> filePath
                url != null -> url
                else -> ""
            }.take(600)

            val rawPreview = if (commandOrTarget.isBlank() && description.isBlank()) {
                obj.entries
                    .filter { (k, _) -> k != "sandbox_permissions" && k != "justification" }
                    .joinToString("\n") { (k, v) ->
                        val vText = (v as? JsonPrimitive)?.contentOrNull ?: v.toString()
                        "$k: ${vText.take(180)}"
                    }
                    .take(500)
            } else {
                ""
            }

            return AcpToolCallMetadata(
                toolCallId = toolCallId,
                toolName = toolName,
                summary = description.take(240),
                commandOrTarget = commandOrTarget,
                requestedSandboxMode = requestedMode,
                justification = justification?.take(360),
                rawInputPreview = rawPreview
            )
        }
    }
}
