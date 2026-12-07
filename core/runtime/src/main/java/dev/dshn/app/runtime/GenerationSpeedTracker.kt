package dev.dshn.app.runtime

import java.util.concurrent.ConcurrentHashMap

/**
 * Tracks per-session model generation speed (`tok/s`) and time-to-first-token (`TTFT`).
 *
 * Tool-execution windows are paused out of `activeStreamMs` so long-running `bash` or MCP calls
 * do not distort the LLM's actual token output rate. Exact output token counts are reconciled
 * against DSH's `sessionProjections` / `lastTurnUsage` once the turn completes.
 */
class GenerationSpeedTracker(
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L }
) {
    private data class TurnState(
        val turnId: Long,
        val startedAtMs: Long,
        var firstChunkAtMs: Long? = null,
        var segmentStartMs: Long? = null,
        var lastChunkAtMs: Long? = null,
        var accumulatedActiveMs: Long = 0L,
        var completedAtMs: Long? = null,
        var reconciledOutputTokens: Long? = null
    ) {
        fun effectiveDurationMs(): Long {
            val active = accumulatedActiveMs + if (segmentStartMs != null && lastChunkAtMs != null) {
                (lastChunkAtMs!! - segmentStartMs!!).coerceAtLeast(0L)
            } else {
                0L
            }
            if (active >= MIN_STREAM_WINDOW_MS) return active
            val end = completedAtMs ?: lastChunkAtMs ?: return 0L
            val first = firstChunkAtMs
            if (first != null && end - first >= MIN_STREAM_WINDOW_MS) {
                return end - first
            }
            return (end - startedAtMs).coerceAtLeast(0L)
        }

        fun ttftMs(): Long? {
            val first = firstChunkAtMs ?: return null
            return (first - startedAtMs).coerceAtLeast(0L)
        }
    }

    private data class SessionAccumulator(
        var nextTurnId: Long = 0L,
        var activeTurn: TurnState? = null,
        var lastCompletedTurn: TurnState? = null,
        var baselineTotalOutputTokens: Long = 0L,
        var lastObservedTotalOutputTokens: Long = 0L,
        var cumulativeOutputTokens: Long = 0L,
        var cumulativeDurationMs: Long = 0L,
        var lastSnapshot: ContextGenerationSpeed? = null
    )

    private val sessions = ConcurrentHashMap<String, SessionAccumulator>()

    @Synchronized
    fun onTurnStarted(sessionId: String, nowMs: Long = clockMs()) {
        if (sessionId.isBlank()) return
        val acc = sessions.getOrPut(sessionId) { SessionAccumulator() }
        val turnId = ++acc.nextTurnId
        acc.activeTurn = TurnState(turnId = turnId, startedAtMs = nowMs)
        acc.baselineTotalOutputTokens = acc.lastObservedTotalOutputTokens
    }

    @Synchronized
    fun onModelOutputChunk(sessionId: String, nowMs: Long = clockMs()) {
        if (sessionId.isBlank()) return
        val acc = sessions[sessionId] ?: return
        val turn = acc.activeTurn ?: return
        if (turn.firstChunkAtMs == null) {
            turn.firstChunkAtMs = nowMs
        }
        if (turn.segmentStartMs == null) {
            turn.segmentStartMs = nowMs
        }
        turn.lastChunkAtMs = nowMs
    }

    @Synchronized
    fun onToolCallStarted(sessionId: String, nowMs: Long = clockMs()) {
        if (sessionId.isBlank()) return
        val acc = sessions[sessionId] ?: return
        val turn = acc.activeTurn ?: return
        closeCurrentSegment(turn, nowMs)
    }

    @Synchronized
    fun onTurnCompleted(
        sessionId: String,
        knownOutputTokens: Long? = null,
        nowMs: Long = clockMs()
    ): ContextGenerationSpeed? {
        if (sessionId.isBlank()) return null
        val acc = sessions[sessionId] ?: return null
        val turn = acc.activeTurn ?: return acc.lastSnapshot
        closeCurrentSegment(turn, nowMs)
        turn.completedAtMs = nowMs
        acc.activeTurn = null
        acc.lastCompletedTurn = turn

        if (knownOutputTokens != null && knownOutputTokens > 0L) {
            applyReconciledTokens(acc, turn, knownOutputTokens)
        }
        return acc.lastSnapshot
    }

    @Synchronized
    fun onTurnAborted(sessionId: String) {
        if (sessionId.isBlank()) return
        sessions[sessionId]?.activeTurn = null
    }

    @Synchronized
    fun clearSession(sessionId: String) {
        if (sessionId.isBlank()) return
        sessions.remove(sessionId)
    }

    @Synchronized
    fun reconcileWithInspect(
        sessionId: String?,
        tokenUsage: ContextTokenUsage,
        lastTurnUsage: ContextTokenUsage?
    ): ContextGenerationSpeed? {
        if (sessionId.isNullOrBlank()) return null
        val acc = sessions.getOrPut(sessionId) { SessionAccumulator() }
        val totalOut = tokenUsage.outputTokens.coerceAtLeast(0L)
        val deltaOut = (totalOut - acc.baselineTotalOutputTokens).coerceAtLeast(0L)
        if (totalOut > acc.lastObservedTotalOutputTokens) {
            acc.lastObservedTotalOutputTokens = totalOut
        }

        val completed = acc.lastCompletedTurn
        if (completed != null && completed.reconciledOutputTokens == null) {
            val candidateTokens = when {
                deltaOut > 0L -> deltaOut
                (lastTurnUsage?.outputTokens ?: 0L) > 0L -> lastTurnUsage!!.outputTokens
                else -> 0L
            }
            if (candidateTokens > 0L) {
                applyReconciledTokens(acc, completed, candidateTokens)
            }
        }
        return acc.lastSnapshot
    }

    @Synchronized
    fun latestSpeed(sessionId: String?): ContextGenerationSpeed? {
        if (sessionId.isNullOrBlank()) return null
        return sessions[sessionId]?.lastSnapshot
    }

    private fun closeCurrentSegment(turn: TurnState, nowMs: Long) {
        val segStart = turn.segmentStartMs ?: return
        val segEnd = (turn.lastChunkAtMs ?: nowMs).coerceAtLeast(segStart)
        turn.accumulatedActiveMs += (segEnd - segStart)
        turn.segmentStartMs = null
    }

    private fun applyReconciledTokens(acc: SessionAccumulator, turn: TurnState, outputTokens: Long) {
        val durationMs = turn.effectiveDurationMs()
        if (durationMs <= 0L || outputTokens <= 0L) return
        turn.reconciledOutputTokens = outputTokens
        acc.cumulativeOutputTokens += outputTokens
        acc.cumulativeDurationMs += durationMs

        val lastTps = computeTokensPerSecond(outputTokens, durationMs)
        val sessionTps = computeTokensPerSecond(acc.cumulativeOutputTokens, acc.cumulativeDurationMs)
        acc.lastSnapshot = ContextGenerationSpeed(
            lastTurnTokensPerSecond = lastTps,
            sessionTokensPerSecond = sessionTps,
            lastTurnOutputTokens = outputTokens,
            lastTurnDurationMs = durationMs,
            lastTurnTtftMs = turn.ttftMs()
        )
    }

    companion object {
        private const val MIN_STREAM_WINDOW_MS = 50L

        fun computeTokensPerSecond(outputTokens: Long, durationMs: Long): Double? {
            if (outputTokens <= 0L || durationMs <= 0L) return null
            val tps = outputTokens.toDouble() / (durationMs.toDouble() / 1000.0)
            return if (tps.isFinite() && tps > 0.0) tps else null
        }
    }
}
