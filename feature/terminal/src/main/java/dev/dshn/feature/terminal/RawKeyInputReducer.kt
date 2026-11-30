package dev.dshn.feature.terminal

/**
 * Result of [reduceRawKeyChange]: what (if anything) should be written to the PTY, and whether
 * the live-mode [androidx.compose.ui.text.input.TextFieldValue] should be snapped back to the
 * one-space sentinel.
 */
internal data class RawKeyStep(val bytesToSend: String?, val resetField: Boolean)

/** The live-mode raw-key field always starts/resets to a single space so there is always a
 * leading character the IME can delete/compose around. */
internal const val RAW_KEY_SENTINEL = " "

/**
 * Pure reducer for the terminal's "live" (raw key) input field.
 *
 * The underlying `OutlinedTextField` is kept pinned to a one-space sentinel value so every
 * keystroke shows up as an edit the reducer can diff. This function decides, from the field's
 * *new* text and whether the IME is still mid-composition, what bytes (if any) should be sent to
 * the PTY and whether the field should be snapped back to the sentinel.
 *
 * - While [hasActiveComposition] is true (e.g. a pinyin romanization preview or an in-progress
 *   autocorrect candidate) nothing is sent and the field is left alone, so the composing preview
 *   renders normally instead of being flushed/reset mid-composition.
 * - An empty [newText] means the sentinel itself got deleted (backspace with nothing typed yet)
 *   -> send a single DEL (0x7F). Exception: if the previous event was still composing
 *   ([previousHadComposition]), the IME dropped an aborted composition together with the sentinel;
 *   nothing of it was ever sent, so only the field is reset (no DEL that would eat a real character).
 * - Just the sentinel with no composition (nothing typed, or the cursor was moved) sends nothing but
 *   re-pins the field, so the cursor can never sit in front of the sentinel and push it behind the
 *   next typed character.
 * - [newText] starting with the sentinel is the normal case: everything after the leading space
 *   is newly committed text (possibly more than one character for a paste, an ADB-injected
 *   batch, or an IME auto-correct replacement) and is sent as ONE write, not one write per
 *   character, so a single ordered PTY write call sees the whole committed chunk and the
 *   PTY-side display cannot interleave it with another in-flight write. `\n` is translated to
 *   `\r` as the PTY expects.
 * - If the sentinel itself was replaced/eaten (e.g. select-all-then-type, or some keyboards'
 *   autocorrect rewriting the whole field instead of appending after it) the whole new text is
 *   sent as a fallback - this is a rare edge case and could in principle still include a stray
 *   leading non-space character from some keyboards, but is otherwise the best available signal.
 */
internal fun reduceRawKeyChange(
    newText: String,
    hasActiveComposition: Boolean,
    previousHadComposition: Boolean = false
): RawKeyStep {
    if (hasActiveComposition) return RawKeyStep(bytesToSend = null, resetField = false)
    if (newText.isEmpty()) {
        return RawKeyStep(bytesToSend = if (previousHadComposition) null else "\u007F", resetField = true)
    }
    if (newText.startsWith(RAW_KEY_SENTINEL)) {
        val added = newText.substring(1)
        return if (added.isEmpty()) {
            RawKeyStep(bytesToSend = null, resetField = true)
        } else {
            RawKeyStep(bytesToSend = added.replace("\n", "\r"), resetField = true)
        }
    }
    return RawKeyStep(bytesToSend = newText.replace("\n", "\r"), resetField = true)
}
