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
}
