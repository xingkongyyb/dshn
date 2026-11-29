package dev.dshn.app.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class VoiceAudioCodecTest {

    @Test
    fun encodesCanonical16kHzMonoPcm16WavHeader() {
        val pcm = ByteArray(3200) { i -> (i and 0x7F).toByte() } // 100ms at 16kHz 16-bit mono
        val wav = VoiceAudioCodec.encodeMonoPcm16Wav(pcm, 16_000)
        assertEquals(44 + 3200, wav.size)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
        assertEquals("fmt ", String(wav, 12, 4, Charsets.US_ASCII))
        assertEquals("data", String(wav, 36, 4, Charsets.US_ASCII))

        val bb = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(36 + 3200, bb.getInt(4))
        assertEquals(16, bb.getInt(16))
        assertEquals(1.toShort(), bb.getShort(20)) // PCM
        assertEquals(1.toShort(), bb.getShort(22)) // Mono
        assertEquals(16_000, bb.getInt(24)) // SampleRate
        assertEquals(32_000, bb.getInt(28)) // ByteRate
        assertEquals(2.toShort(), bb.getShort(32)) // BlockAlign
        assertEquals(16.toShort(), bb.getShort(34)) // BitsPerSample
        assertEquals(3200, bb.getInt(40)) // DataLen
    }

    @Test
    fun sanitizesMarkdownForTtsReadAloud() {
        val md = """
            # 标题
            这是 **加粗** 和 [链接文本](https://example.com) 的说明。
            ```kotlin
            fun main() { println("hi") }
            ```
            还有 `inlineCode` 结尾。
        """.trimIndent()
        val spoken = VoiceAudioCodec.markdownToSpokenText(md, isZh = true)
        assertTrue(spoken.contains("标题"))
        assertTrue(spoken.contains("加粗"))
        assertTrue(spoken.contains("链接文本"))
        assertTrue(spoken.contains("inlineCode"))
        assertFalse(spoken.contains("https://example.com"))
        assertFalse(spoken.contains("println"))
    }
}
