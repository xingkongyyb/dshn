package dev.dshn.feature.terminal

/**
 * Result of [reduceRawKeyChange]: what (if anything) should be written to the PTY, and whether
 * the live-mode [androidx.compose.ui.text.input.TextFieldValue] should be snapped back to the
 * one-space sentinel.
 */
internal data class RawKeyStep(val bytesToSend: String?, val resetField: Boolean)

/**
 * Rolling state for the terminal's live-key input field.
 *
 * On real Android devices, Compose pushes `TextFieldValue` resets back to the IME's
 * `InputConnection` asynchronously on the next frame (~16ms). Resetting the field to `" "` on
 * every keystroke therefore races rapid typing or `adb shell input text` bursts: the next key
 * arrives appended to the un-reset buffer (`" e"` -> `" ec"`), causing stateless reducers to
 * re-send `"e"` (`echo` -> `eechho`). Keeping the committed prefix in [committedText] during a
 * burst and diffing against it eliminates the reset race completely; the UI only resets back to
 * [RAW_KEY_SENTINEL] once the user pauses (storing the old buffer briefly in [preResetText] so an
 * in-flight keystroke racing that idle reset still diffs cleanly).
 */
internal data class RawKeyState(
    val committedText: String = RAW_KEY_SENTINEL,
    val hadComposition: Boolean = false,
    val preResetText: String? = null
) {
    /** Resets the buffer to the one-space sentinel while keeping [preResetText] for in-flight IME events. */
    fun resetToSentinel(): RawKeyState = RawKeyState(
        committedText = RAW_KEY_SENTINEL,
        hadComposition = false,
        preResetText = committedText.takeIf { it != RAW_KEY_SENTINEL }
    )
}

internal data class RawKeyTransition(
    val bytesToSend: String?,
    val resetField: Boolean,
    val nextState: RawKeyState
)

/** The live-mode raw-key field always starts/resets to a single space so there is always a
 * leading character the IME can delete/compose around. */
internal const val RAW_KEY_SENTINEL = " "

/**
 * Stateful pure reducer for the terminal's "live" (raw key) input field.
 *
 * - While [hasActiveComposition] is true (e.g. pinyin preview), nothing is sent and [RawKeyState.committedText]
 *   stays untouched so the IME can edit freely.
 * - Deleting the whole field to `""` sends DELs (except when an aborted composition dropped the
 *   sentinel) and resets back to [RAW_KEY_SENTINEL] so further backspaces still have a character.
 * - Normal edits starting with [RAW_KEY_SENTINEL] diff against [RawKeyState.committedText] via
 *   longest common prefix — sending only newly deleted/added characters without resetting the
 *   field mid-burst, so Android's async `InputConnection` never re-emits already-sent characters.
 * - If the sentinel itself was replaced/eaten, diffs the replaced text, sends it once, and snaps
 *   the field back to [RAW_KEY_SENTINEL].
 */
internal fun reduceRawKeyEvent(
    state: RawKeyState,
    newText: String,
    hasActiveComposition: Boolean
): RawKeyTransition {
    if (hasActiveComposition) {
        return RawKeyTransition(
            bytesToSend = null,
            resetField = false,
            nextState = state.copy(hadComposition = true)
        )
    }

    if (newText.isEmpty()) {
        val bytes = if (state.hadComposition) {
            null
        } else {
            "\u007F".repeat(state.committedText.length.coerceAtLeast(1))
        }
        return RawKeyTransition(
            bytesToSend = bytes,
            resetField = true,
            nextState = RawKeyState()
        )
    }

    val baseline = if (
        state.committedText == RAW_KEY_SENTINEL &&
        state.preResetText != null &&
        newText.length >= state.preResetText.length &&
        newText.startsWith(state.preResetText)
    ) {
        state.preResetText
    } else {
        state.committedText
    }

    val minLen = minOf(baseline.length, newText.length)
    var lcp = 0
    while (lcp < minLen && baseline[lcp] == newText[lcp]) {
        lcp++
    }

    // The leading sentinel space in `baseline` was never emitted to the PTY, so losing it does not
    // represent a user backspace over real terminal content.
    val sentinelFloor = if (baseline.startsWith(RAW_KEY_SENTINEL)) 1 else 0
    val deletes = (baseline.length - maxOf(lcp, sentinelFloor)).coerceAtLeast(0)
    val added = newText.substring(lcp).replace("\n", "\r")
    val payload = buildString {
        repeat(deletes) { append('\u007F') }
        append(added)
    }.ifEmpty { null }

    // If the field is just the sentinel, re-pin the selection behind it so cursor cannot drift to 0.
    if (newText == RAW_KEY_SENTINEL) {
        return RawKeyTransition(
            bytesToSend = payload,
            resetField = true,
            nextState = RawKeyState()
        )
    }

    // If the IME ate/replaced the leading sentinel, snap back to sentinel after emitting.
    if (!newText.startsWith(RAW_KEY_SENTINEL)) {
        return RawKeyTransition(
            bytesToSend = payload,
            resetField = true,
            nextState = RawKeyState(
                committedText = RAW_KEY_SENTINEL,
                hadComposition = false,
                preResetText = newText
            )
        )
    }

    return RawKeyTransition(
        bytesToSend = payload,
        resetField = false,
        nextState = RawKeyState(
            committedText = newText,
            hadComposition = false,
            preResetText = null
        )
    )
}

/**
 * Single-step convenience wrapper kept for stateless callers/tests (assumes field starts at
 * [RAW_KEY_SENTINEL] and reports whether a reset would occur if single-stepped).
 */
internal fun reduceRawKeyChange(
    newText: String,
    hasActiveComposition: Boolean,
    previousHadComposition: Boolean = false
): RawKeyStep {
    val t = reduceRawKeyEvent(
        state = RawKeyState(committedText = RAW_KEY_SENTINEL, hadComposition = previousHadComposition),
        newText = newText,
        hasActiveComposition = hasActiveComposition
    )
    return RawKeyStep(bytesToSend = t.bytesToSend, resetField = t.resetField || t.bytesToSend != null)
}
