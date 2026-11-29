package dev.dshn.app.runtime

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Pure-Kotlin audio helpers shared between DSHN's voice pipeline and unit tests:
 * - Wraps 16-bit mono PCM samples into canonical RIFF/WAVE bytes matching
 *   `@deepseek-ai/dsh-speech-to-text-deepseek`'s `validateWave` requirements (16 kHz mono PCM16).
 * - Converts Markdown assistant messages into clean plain text suitable for TTS playback.
 */
object VoiceAudioCodec {
    const val RECORD_SAMPLE_RATE = 16_000
    const val TTS_DEFAULT_SAMPLE_RATE = 24_000

    fun encodeMonoPcm16Wav(pcmBytes: ByteArray, sampleRate: Int = RECORD_SAMPLE_RATE): ByteArray {
        val alignedLen = pcmBytes.size - (pcmBytes.size and 1)
        val totalBytes = 44 + alignedLen
        val buf = ByteBuffer.allocate(totalBytes).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("RIFF".toByteArray(Charsets.US_ASCII))
        buf.putInt(36 + alignedLen)
        buf.put("WAVE".toByteArray(Charsets.US_ASCII))
        buf.put("fmt ".toByteArray(Charsets.US_ASCII))
        buf.putInt(16) // PCM fmt chunk length
        buf.putShort(1) // AudioFormat = PCM
        buf.putShort(1) // NumChannels = Mono
        buf.putInt(sampleRate)
        buf.putInt(sampleRate * 2) // ByteRate
        buf.putShort(2) // BlockAlign
        buf.putShort(16) // BitsPerSample
        buf.put("data".toByteArray(Charsets.US_ASCII))
        buf.putInt(alignedLen)
        buf.put(pcmBytes, 0, alignedLen)
        return buf.array()
    }

    fun computePcm16RmsNormalized(pcmChunk: ByteArray, length: Int): Float {
        if (length < 2) return 0f
        var sumSq = 0.0
        var samples = 0
        var i = 0
        while (i + 1 < length) {
            val lo = pcmChunk[i].toInt() and 0xFF
            val hi = pcmChunk[i + 1].toInt()
            val sample = (hi shl 8) or lo
            val norm = sample / 32768.0
            sumSq += norm * norm
            samples++
            i += 2
        }
        if (samples == 0) return 0f
        return (kotlin.math.sqrt(sumSq / samples) * 3.5).toFloat().coerceIn(0f, 1f)
    }

    fun markdownToSpokenText(markdown: String, isZh: Boolean = true): String {
        if (markdown.isBlank()) return ""
        val codeCue = if (isZh) "（代码示例略）" else " (code block omitted) "
        var text = markdown
            // Replace fenced code blocks with brief spoken cue
            .replace(Regex("```[\\s\\S]*?```"), codeCue)
            // Keep link labels, strip raw URLs
            .replace(Regex("!\\[([^\\]]*)\\]\\([^)]*\\)"), "$1")
            .replace(Regex("\\[([^\\]]+)\\]\\([^)]*\\)"), "$1")
            // Strip inline code backticks & emphasis markers
            .replace(Regex("`([^`]+)`"), "$1")
            .replace(Regex("^#{1,6}\\s+", RegexOption.MULTILINE), "")
            .replace(Regex("^>\\s?", RegexOption.MULTILINE), "")
            .replace(Regex("[*_~]{1,3}"), "")
            // Strip Markdown table separator lines
            .replace(Regex("^\\|?\\s*:?-{3,}:?\\s*(\\|\\s*:?-{3,}:?\\s*)+\\|?$", RegexOption.MULTILINE), " ")
            .replace("|", " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (text.length > 4500) {
            text = text.take(4500)
        }
        return text
    }
}
