package dev.dshn.feature.terminal

import org.junit.Assert.assertEquals
import org.junit.Test

class RawKeyInputReducerTest {

    @Test
    fun singleTypedCharacterIsSentAndFieldResets() {
        assertEquals(RawKeyStep("u", resetField = true), reduceRawKeyChange(" u", hasActiveComposition = false))
    }

    @Test
    fun deletingBackToEmptySendsDelAndResets() {
        assertEquals(RawKeyStep("\u007F", resetField = true), reduceRawKeyChange("", hasActiveComposition = false))
    }

    @Test
    fun pasteOrAdbBatchDeliveredAsOneCommitIsSentAsOneWrite() {
        assertEquals(RawKeyStep("base64", resetField = true), reduceRawKeyChange(" base64", hasActiveComposition = false))
    }

    @Test
    fun pinyinComposingPreviewIsIgnored() {
        assertEquals(RawKeyStep(null, resetField = false), reduceRawKeyChange("ni", hasActiveComposition = true))
    }

    @Test
    fun pinyinCommitAfterComposingSendsOnlyTheFinalCharacterOnce() {
        // Simulate the composing preview first (ignored, field left untouched by the caller)…
        val composing = reduceRawKeyChange("ni", hasActiveComposition = true)
        assertEquals(null, composing.bytesToSend)
        // …then the IME commits the chosen character behind the still-present sentinel.
        val committed = reduceRawKeyChange(" 你", hasActiveComposition = false)
        assertEquals(RawKeyStep("你", resetField = true), committed)
    }

    @Test
    fun autocorrectReplacementAfterComposingSendsTheCorrectedWordOnce() {
        val composing = reduceRawKeyChange("teh", hasActiveComposition = true)
        assertEquals(null, composing.bytesToSend)
        val corrected = reduceRawKeyChange(" the ", hasActiveComposition = false)
        assertEquals(RawKeyStep("the ", resetField = true), corrected)
    }

    @Test
    fun sentinelEatenFallbackSendsWholeTextOnce() {
        assertEquals(RawKeyStep("ls -la", resetField = true), reduceRawKeyChange("ls -la", hasActiveComposition = false))
    }

    @Test
    fun newlineIsTranslatedToCarriageReturn() {
        assertEquals(RawKeyStep("line1\rline2", resetField = true), reduceRawKeyChange(" line1\nline2", hasActiveComposition = false))
    }

    @Test
    fun sentinelAloneSendsNothingButRepinsTheField() {
        // e.g. the user tapped the field and moved the cursor in front of the sentinel
        assertEquals(RawKeyStep(null, resetField = true), reduceRawKeyChange(" ", hasActiveComposition = false))
    }

    @Test
    fun compositionAbortedTogetherWithSentinelSendsNoDel() {
        assertEquals(RawKeyStep(null, resetField = false), reduceRawKeyChange(" n", hasActiveComposition = true))
        assertEquals(
            RawKeyStep(null, resetField = true),
            reduceRawKeyChange("", hasActiveComposition = false, previousHadComposition = true)
        )
    }

    @Test
    fun backspaceAfterAnAbortedCompositionStillSendsDel() {
        assertEquals(RawKeyStep(null, resetField = false), reduceRawKeyChange(" n", hasActiveComposition = true))
        assertEquals(
            RawKeyStep(null, resetField = true),
            reduceRawKeyChange(" ", hasActiveComposition = false, previousHadComposition = true)
        )
        assertEquals(
            RawKeyStep("\u007F", resetField = true),
            reduceRawKeyChange("", hasActiveComposition = false, previousHadComposition = false)
        )
    }

    @Test
    fun rapidBurstWithoutFrameResetDoesNotDuplicateCharacters() {
        // Reproduces Android 16 live-device bug ("echo_ok_123" -> "eechho_ok_123") where rapid
        // keys arrive before Compose pushes a sentinel reset back to Android's InputConnection.
        var state = RawKeyState()
        val emitted = StringBuilder()
        val target = "echo_ok_123"
        val buf = StringBuilder(RAW_KEY_SENTINEL)
        for (ch in target) {
            buf.append(ch)
            val t = reduceRawKeyEvent(state, buf.toString(), hasActiveComposition = false)
            state = t.nextState
            t.bytesToSend?.let { emitted.append(it) }
            assertEquals(false, t.resetField)
        }
        assertEquals(target, emitted.toString())
    }

    @Test
    fun backspaceDuringRollingBurstEmitsSingleDel() {
        var state = RawKeyState()
        state = reduceRawKeyEvent(state, " echo", hasActiveComposition = false).nextState
        val bs = reduceRawKeyEvent(state, " ech", hasActiveComposition = false)
        assertEquals("\u007F", bs.bytesToSend)
        assertEquals(false, bs.resetField)
        assertEquals(" ech", bs.nextState.committedText)
    }

    @Test
    fun idleResetHandlesBothStaleInFlightAndFreshNextKeyCleanly() {
        val afterEcho = reduceRawKeyEvent(RawKeyState(), " echo", hasActiveComposition = false).nextState
        val resetState = afterEcho.resetToSentinel()

        // Branch 1: stale IME event arrives BEFORE the reset reached InputConnection (" echo!").
        val raced = reduceRawKeyEvent(resetState, " echo!", hasActiveComposition = false)
        assertEquals("!", raced.bytesToSend)

        // Branch 2: reset reached InputConnection cleanly and user starts typing "echo" again (" e").
        val fresh = reduceRawKeyEvent(resetState, " e", hasActiveComposition = false)
        assertEquals("e", fresh.bytesToSend)
    }

    @Test
    fun autocorrectMidBurstReplacesOnlyChangedSuffix() {
        val s1 = reduceRawKeyEvent(RawKeyState(), " teh", hasActiveComposition = false).nextState
        val s2 = reduceRawKeyEvent(s1, " the", hasActiveComposition = false)
        assertEquals("\u007F\u007Fhe", s2.bytesToSend)
    }
}
