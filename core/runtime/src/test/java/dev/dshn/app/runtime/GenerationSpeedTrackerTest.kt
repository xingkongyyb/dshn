package dev.dshn.app.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class GenerationSpeedTrackerTest {

    @Test
    fun measuresTokPerSecAndTtftExcludingToolWaitWindows() {
        var now = 1_000L
        val tracker = GenerationSpeedTracker(clockMs = { now })

        // Turn 1: prompt sent at 1000ms, first chunk at 1400ms (TTFT=400ms),
        // streams 1400..2400ms (1000ms), runs a tool for 8000ms (2400..10400ms),
        // streams again 10400..11400ms (1000ms) -> effective generation duration = 2000ms.
        tracker.onTurnStarted("s1")
        now = 1_400L
        tracker.onModelOutputChunk("s1")
        now = 2_400L
        tracker.onModelOutputChunk("s1")
        tracker.onToolCallStarted("s1")

        // Tool executes for 8 seconds (must not dilute tok/s)
        now = 10_400L
        tracker.onModelOutputChunk("s1")
        now = 11_400L
        tracker.onModelOutputChunk("s1")
        tracker.onTurnCompleted("s1")

        val speed = tracker.reconcileWithInspect(
            sessionId = "s1",
            tokenUsage = ContextTokenUsage(outputTokens = 100L),
            lastTurnUsage = ContextTokenUsage(outputTokens = 100L)
        )
        assertNotNull(speed)
        assertEquals(100L, speed!!.lastTurnOutputTokens)
        assertEquals(2_000L, speed.lastTurnDurationMs)
        assertEquals(400L, speed.lastTurnTtftMs)
        assertEquals(50.0, speed.lastTurnTokensPerSecond!!, 0.01)
        assertEquals(50.0, speed.sessionTokensPerSecond!!, 0.01)

        // Turn 2: 200 additional output tokens over 2000ms -> 100 tok/s, session avg = 300 / 4s = 75 tok/s
        now = 20_000L
        tracker.onTurnStarted("s1")
        now = 20_250L
        tracker.onModelOutputChunk("s1")
        now = 22_250L
        tracker.onModelOutputChunk("s1")
        tracker.onTurnCompleted("s1")

        val speed2 = tracker.reconcileWithInspect(
            sessionId = "s1",
            tokenUsage = ContextTokenUsage(outputTokens = 300L),
            lastTurnUsage = ContextTokenUsage(outputTokens = 200L)
        )
        assertNotNull(speed2)
        assertEquals(200L, speed2!!.lastTurnOutputTokens)
        assertEquals(100.0, speed2.lastTurnTokensPerSecond!!, 0.01)
        assertEquals(75.0, speed2.sessionTokensPerSecond!!, 0.01)
        assertEquals(250L, speed2.lastTurnTtftMs)
    }

    @Test
    fun returnsNullBeforeAnyCompletedOutput() {
        val tracker = GenerationSpeedTracker(clockMs = { 5_000L })
        assertNull(tracker.latestSpeed("s-empty"))
        assertNull(
            tracker.reconcileWithInspect(
                sessionId = "s-empty",
                tokenUsage = ContextTokenUsage(),
                lastTurnUsage = null
            )
        )
    }
}
