package dev.dshn.app.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream

class ImageAttachmentProcessorTest {

    private class TrackingStream : ByteArrayInputStream(ByteArray(16)) {
        var closed = false
        override fun close() {
            closed = true
            super.close()
        }
    }

    private fun expectLoadError(block: () -> Unit): ImageLoadException {
        try {
            block()
        } catch (e: ImageLoadException) {
            return e
        }
        fail("expected ImageLoadException")
        throw AssertionError()
    }

    @Test
    fun `header read succeeds when the bounds decoder yields dimensions but no bitmap`() {
        // Regression for 0.4.0-rc.1: BitmapFactory's inJustDecodeBounds mode always returns a null
        // bitmap, and the old code turned that null into "无法打开图片" for every single photo.
        val stream = TrackingStream()
        val header = ImageAttachmentProcessor.readHeader(open = { stream }) {
            ImageAttachmentProcessor.ImageHeader(4032, 3024, "image/jpeg")
        }
        assertEquals(4032, header.width)
        assertEquals(3024, header.height)
        assertEquals("image/jpeg", header.mimeType)
        assertTrue("header stream must be closed", stream.closed)
    }

    @Test
    fun `header read reports cannot-open only when the provider returns no stream`() {
        val err = expectLoadError {
            ImageAttachmentProcessor.readHeader(open = { null }) { ImageAttachmentProcessor.ImageHeader(1, 1, null) }
        }
        assertEquals("无法打开图片", err.zh)
        assertEquals("Cannot open the image", err.en)
    }

    @Test
    fun `header read rejects unparseable images as unsupported and names the mime type`() {
        val stream = TrackingStream()
        val err = expectLoadError {
            ImageAttachmentProcessor.readHeader(open = { stream }) {
                ImageAttachmentProcessor.ImageHeader(-1, -1, "image/x-adobe-dng")
            }
        }
        assertEquals("不支持的图片格式（image/x-adobe-dng）", err.zh)
        assertEquals("Unsupported image format (image/x-adobe-dng)", err.en)
        assertTrue(stream.closed)

        val noMime = expectLoadError {
            ImageAttachmentProcessor.readHeader(open = { TrackingStream() }) { ImageAttachmentProcessor.ImageHeader(0, 0, null) }
        }
        assertEquals("不支持的图片格式", noMime.zh)
    }

    @Test
    fun `bounds are valid only when both edges are positive`() {
        assertTrue(ImageAttachmentProcessor.hasDecodableBounds(1, 1))
        assertFalse(ImageAttachmentProcessor.hasDecodableBounds(-1, -1))
        assertFalse(ImageAttachmentProcessor.hasDecodableBounds(0, 1080))
        assertFalse(ImageAttachmentProcessor.hasDecodableBounds(1920, 0))
    }

    @Test
    fun `sample size keeps the decoded longest edge at or above the target`() {
        val max = ImageAttachmentProcessor.MAX_EDGE_PX
        assertEquals(1, ImageAttachmentProcessor.sampleSizeFor(1920, 1080, max))
        assertEquals(1, ImageAttachmentProcessor.sampleSizeFor(100, 100, max))
        assertEquals(2, ImageAttachmentProcessor.sampleSizeFor(4032, 3024, max)) // 12 MP phone photo
        assertEquals(4, ImageAttachmentProcessor.sampleSizeFor(8160, 6120, max)) // 50 MP
        assertEquals(8, ImageAttachmentProcessor.sampleSizeFor(16384, 1000, max)) // long panorama
        assertEquals(4, ImageAttachmentProcessor.sampleSizeFor(6120, 8160, max)) // portrait, same result
        for (w in listOf(1921, 3839, 3840, 7680, 12000, 24000)) {
            val s = ImageAttachmentProcessor.sampleSizeFor(w, 10, max)
            assertTrue("decoded edge for $w must stay >= $max", w / s >= max)
            assertTrue("sample for $w must be the largest such power of two", w / (s * 2) < max)
        }
    }

    @Test
    fun `fit scale only ever shrinks`() {
        val max = ImageAttachmentProcessor.MAX_EDGE_PX
        assertEquals(1f, ImageAttachmentProcessor.fitScale(1000, 500, max), 0f)
        assertEquals(1f, ImageAttachmentProcessor.fitScale(1920, 1920, max), 0f)
        assertEquals(1920f / 2016f, ImageAttachmentProcessor.fitScale(2016, 1512, max), 1e-6f)
        assertEquals(1920f / 4080f, ImageAttachmentProcessor.fitScale(3060, 4080, max), 1e-6f)
    }

    @Test
    fun `exif orientation maps to rotate-then-mirror like AndroidX`() {
        fun t(o: Int) = ImageAttachmentProcessor.exifTransform(o)
        val keep = ImageAttachmentProcessor.ExifTransform(0, false)
        assertEquals(keep, t(0)) // ORIENTATION_UNDEFINED
        assertEquals(keep, t(1)) // ORIENTATION_NORMAL
        assertEquals(ImageAttachmentProcessor.ExifTransform(0, true), t(2))
        assertEquals(ImageAttachmentProcessor.ExifTransform(180, false), t(3))
        assertEquals(ImageAttachmentProcessor.ExifTransform(180, true), t(4))
        assertEquals(ImageAttachmentProcessor.ExifTransform(90, true), t(5))
        assertEquals(ImageAttachmentProcessor.ExifTransform(90, false), t(6)) // typical portrait camera shot
        assertEquals(ImageAttachmentProcessor.ExifTransform(270, true), t(7))
        assertEquals(ImageAttachmentProcessor.ExifTransform(270, false), t(8))
        assertEquals(keep, t(9))
        assertEquals(keep, t(-1))
    }

    @Test
    fun `dsh image admission errors become actionable hints`() {
        val notAdvertised = ImageAttachmentProcessor.imageRejectionHint(
            "Invalid params: inline image prompts were not advertised by this connection"
        )!!
        assertTrue(notAdvertised.first.contains("不支持识图"))
        assertTrue(notAdvertised.first.contains("重启运行环境"))
        assertTrue(notAdvertised.second.contains("restart the runtime"))

        val textOnly = ImageAttachmentProcessor.imageRejectionHint("model \"gpt-6-astra\" does not declare image input")!!
        assertEquals("模型 gpt-6-astra 不支持识图，DSH 拒收了图片。请换成支持识图的模型后再发", textOnly.first)
        assertTrue(textOnly.second.startsWith("Model gpt-6-astra has no image input"))

        assertTrue(
            ImageAttachmentProcessor.imageRejectionHint("the current model route could not be verified for image input")!!
                .first.contains("暂时无法确认")
        )
        assertTrue(
            ImageAttachmentProcessor.imageRejectionHint("the current model route could not be resolved for image input") != null
        )
    }

    @Test
    fun `unrelated send errors keep their raw message`() {
        assertEquals(null, ImageAttachmentProcessor.imageRejectionHint(null))
        assertEquals(null, ImageAttachmentProcessor.imageRejectionHint("Internal error: socket closed"))
        assertEquals(null, ImageAttachmentProcessor.imageRejectionHint("a prompt is already in flight for this session"))
    }

    @Test
    fun `only transparency-capable sources are kept as png`() {
        assertTrue(ImageAttachmentProcessor.sourceMayCarryAlpha("image/png", "photo.jpg"))
        assertTrue(ImageAttachmentProcessor.sourceMayCarryAlpha("image/webp", "sticker"))
        assertTrue(ImageAttachmentProcessor.sourceMayCarryAlpha("IMAGE/GIF", "x"))
        assertFalse(ImageAttachmentProcessor.sourceMayCarryAlpha("image/jpeg", "renamed.png")) // mime wins
        assertFalse(ImageAttachmentProcessor.sourceMayCarryAlpha("image/heif", "IMG_0001.HEIC"))
        assertTrue(ImageAttachmentProcessor.sourceMayCarryAlpha(null, "Screenshot.PNG"))
        assertFalse(ImageAttachmentProcessor.sourceMayCarryAlpha(null, "IMG_0001.HEIC"))
    }
}
