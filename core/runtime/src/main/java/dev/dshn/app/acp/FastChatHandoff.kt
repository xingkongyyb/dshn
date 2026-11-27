package dev.dshn.app.acp

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.security.MessageDigest

@Serializable
data class FastChatHandoffTurn(
    val role: String,
    val text: String
)

data class FastChatSourceMessage(
    val id: String,
    val role: String,
    val text: String
)

data class FastChatHandoffSelection(
    val turns: List<FastChatHandoffTurn>,
    val truncated: Boolean = false,
    val droppedTurns: Int = 0,
    val clippedTurns: Int = 0
)

data class UnpackedFastChatHandoff(
    val priorTurns: List<FastChatHandoffTurn>,
    val latestUserMessage: String
)

/**
 * Packs cold-start Rust Fast Chat turns into a bounded, session-authenticated, LLM-readable
 * handoff envelope for the first DSH ACP prompt and unpacks them back into separate bubbles
 * when reloading history via [SurfaceHistoryFold], preserving DSH's session log as the single
 * source of truth.
 *
 * Bounds: up to [MAX_TURNS] turns, [MAX_TURN_CHARS] chars per turn, [MAX_TOTAL_CHARS] total chars.
 * Any dropped or clipped turns are reported in [FastChatHandoffSelection] so the UI notifies the user.
 */
object FastChatHandoff {
    const val USER_ID_PREFIX = "fast-user-"
    const val ASSISTANT_ID_PREFIX = "fast-asst-"
    const val HEADER_PREFIX = "[DSHN_FAST_CHAT_HANDOFF_V1"
    const val LATEST_MARKER = "[DSHN_LATEST_USER_MESSAGE]"
    const val MAX_TURNS = 16
    const val MAX_TURN_CHARS = 6_000
    const val MAX_TOTAL_CHARS = 24_000

    private const val TAG_DOMAIN = "dshn-fast-chat-handoff-v1"
    private const val INSTRUCTION =
        "The turns below occurred via direct API while the DSH container was starting. Continue seamlessly from this context and respond only to the latest user message."

    private val HEADER_REGEX = Regex("""^\[DSHN_FAST_CHAT_HANDOFF_V1 session=([^\s\]]+) tag=([0-9a-f]{16})]$""")

    private val compactJson = Json {
        ignoreUnknownKeys = true
        prettyPrint = false
        encodeDefaults = true
    }

    fun isFastChatMessageId(id: String): Boolean =
        id.startsWith(USER_ID_PREFIX) || id.startsWith(ASSISTANT_ID_PREFIX)

    fun selectTurnsForHandoff(
        messages: List<FastChatSourceMessage>,
        excludeTrailingUserIfRetry: Boolean = false
    ): List<FastChatHandoffTurn> =
        selectTurnsWithMetadata(messages, excludeTrailingUserIfRetry).turns

    fun selectTurnsWithMetadata(
        messages: List<FastChatSourceMessage>,
        excludeTrailingUserIfRetry: Boolean = false
    ): FastChatHandoffSelection {
        val sliceEnd = if (excludeTrailingUserIfRetry) {
            val lastUser = messages.indexOfLast { it.role == "user" }
            if (lastUser >= 0) lastUser else messages.size
        } else {
            messages.size
        }
        if (sliceEnd <= 0) return FastChatHandoffSelection(emptyList())

        data class CandidateTurn(val turn: FastChatHandoffTurn, val clipped: Boolean)

        val filtered = messages.subList(0, sliceEnd)
            .asSequence()
            .filter { isFastChatMessageId(it.id) }
            .filter { it.role == "user" || it.role == "assistant" }
            .filter { it.text.isNotBlank() }
            .map {
                val trimmed = it.text.trim()
                val clipped = trimmed.length > MAX_TURN_CHARS
                CandidateTurn(
                    turn = FastChatHandoffTurn(role = it.role, text = clipTurnText(trimmed)),
                    clipped = clipped
                )
            }
            .toMutableList()

        while (filtered.isNotEmpty() && filtered.first().turn.role != "user") {
            filtered.removeAt(0)
        }
        while (filtered.isNotEmpty() && filtered.last().turn.role == "user") {
            filtered.removeAt(filtered.lastIndex)
        }
        if (filtered.isEmpty()) return FastChatHandoffSelection(emptyList())

        val initialCount = filtered.size
        val bounded = if (filtered.size > MAX_TURNS) {
            val trimmed = filtered.takeLast(MAX_TURNS).toMutableList()
            while (trimmed.isNotEmpty() && trimmed.first().turn.role != "user") {
                trimmed.removeAt(0)
            }
            trimmed
        } else {
            filtered
        }

        var totalChars = bounded.sumOf { it.turn.text.length }
        while (totalChars > MAX_TOTAL_CHARS && bounded.size > 2) {
            val removed = bounded.removeAt(0)
            totalChars -= removed.turn.text.length
            while (bounded.size > 2 && bounded.first().turn.role != "user") {
                totalChars -= bounded.removeAt(0).turn.text.length
            }
        }

        val droppedTurns = (initialCount - bounded.size).coerceAtLeast(0)
        val clippedTurns = bounded.count { it.clipped }
        return FastChatHandoffSelection(
            turns = bounded.map { it.turn },
            truncated = droppedTurns > 0 || clippedTurns > 0,
            droppedTurns = droppedTurns,
            clippedTurns = clippedTurns
        )
    }

    internal fun computeSessionTag(sessionId: String, encodedTurnsJson: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(TAG_DOMAIN.toByteArray(Charsets.UTF_8))
        md.update(0)
        md.update(sessionId.toByteArray(Charsets.UTF_8))
        md.update(0)
        md.update(encodedTurnsJson.toByteArray(Charsets.UTF_8))
        return md.digest().take(8).joinToString("") { "%02x".format(it) }
    }

    fun pack(
        priorTurns: List<FastChatHandoffTurn>,
        latestUserMessage: String,
        sessionId: String
    ): String {
        if (priorTurns.isEmpty()) return latestUserMessage
        val cleanSid = sessionId.trim()
        require(cleanSid.isNotEmpty() && !cleanSid.any { it.isWhitespace() || it == ']' }) {
            "FastChatHandoff.pack requires a valid non-blank sessionId"
        }
        val encoded = compactJson.encodeToString(
            ListSerializer(FastChatHandoffTurn.serializer()),
            priorTurns
        )
        val tag = computeSessionTag(cleanSid, encoded)
        val header = "$HEADER_PREFIX session=$cleanSid tag=$tag]"
        return buildString(encoded.length + latestUserMessage.length + header.length + 256) {
            append(header).append('\n')
            append(INSTRUCTION).append('\n')
            append("```json\n")
            append(encoded).append('\n')
            append("```\n")
            append(LATEST_MARKER).append('\n')
            append(latestUserMessage)
        }
    }

    fun unpack(rawUserMessage: String, expectedSessionId: String?): UnpackedFastChatHandoff? {
        val expectedSid = expectedSessionId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (!rawUserMessage.startsWith(HEADER_PREFIX)) return null
        val lines = ArrayList<String>(6)
        var pos = 0
        val len = rawUserMessage.length
        while (lines.size < 6) {
            if (pos >= len) return null
            val nl = rawUserMessage.indexOf('\n', pos)
            if (nl < 0) return null
            val lineEnd = if (nl > pos && rawUserMessage[nl - 1] == '\r') nl - 1 else nl
            lines.add(rawUserMessage.substring(pos, lineEnd))
            pos = nl + 1
        }
        val match = HEADER_REGEX.matchEntire(lines[0]) ?: return null
        val headerSid = match.groupValues[1]
        val headerTag = match.groupValues[2]
        if (headerSid != expectedSid) return null
        if (lines[1].isBlank()) return null
        if (lines[2] != "```json") return null
        if (lines[4] != "```") return null
        if (lines[5] != LATEST_MARKER) return null

        val expectedTag = computeSessionTag(expectedSid, lines[3])
        if (!MessageDigest.isEqual(
                headerTag.toByteArray(Charsets.US_ASCII),
                expectedTag.toByteArray(Charsets.US_ASCII)
            )
        ) {
            return null
        }

        val turns = runCatching {
            compactJson.decodeFromString(
                ListSerializer(FastChatHandoffTurn.serializer()),
                lines[3]
            )
        }.getOrNull() ?: return null
        if (turns.isEmpty()) return null
        if (turns.any { (it.role != "user" && it.role != "assistant") || it.text.isBlank() }) {
            return null
        }
        val latest = rawUserMessage.substring(pos)
        return UnpackedFastChatHandoff(priorTurns = turns, latestUserMessage = latest)
    }

    private fun clipTurnText(raw: String): String =
        if (raw.length <= MAX_TURN_CHARS) raw else raw.take(MAX_TURN_CHARS) + "…"
}
