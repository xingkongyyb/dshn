package dev.dshn.feature.chat

import dev.dshn.app.runtime.ImageLoadException
import dev.dshn.app.runtime.UiImageAttachment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PendingImagesTest {

    private fun img(id: String) = UiImageAttachment(id = id, mimeType = "image/jpeg", base64Data = "AAAA", displayName = "$id.jpg")

    @Test
    fun `merge appends in order while there is room`() {
        val r = mergePendingImages(listOf(img("a")), listOf(img("b"), img("c")), cap = 4)
        assertEquals(listOf("a", "b", "c"), r.images.map { it.id })
        assertEquals(0, r.dropped)
    }

    @Test
    fun `merge never exceeds the cap and counts what was skipped`() {
        val r = mergePendingImages(listOf(img("a"), img("b"), img("c")), listOf(img("d"), img("e")), cap = 4)
        assertEquals(listOf("a", "b", "c", "d"), r.images.map { it.id })
        assertEquals(1, r.dropped)

        val full = mergePendingImages(r.images, listOf(img("f")), cap = 4)
        assertEquals(4, full.images.size)
        assertEquals(1, full.dropped)
    }

    @Test
    fun `two batches folded one after another keep both batches`() {
        // The old code let each picker batch overwrite the strip with its own snapshot.
        val afterAlbum = mergePendingImages(emptyList(), listOf(img("album1"), img("album2")), cap = 4).images
        val afterCamera = mergePendingImages(afterAlbum, listOf(img("camera")), cap = 4).images
        assertEquals(listOf("album1", "album2", "camera"), afterCamera.map { it.id })
    }

    @Test
    fun `no banner when everything attached`() {
        assertNull(attachProblemMessage(emptyList(), dropped = 0, cap = 4))
    }

    @Test
    fun `single failure shows its localized reason`() {
        val (zh, en) = attachProblemMessage(
            listOf(ImageLoadException("不支持的图片格式（image/x-adobe-dng）", "Unsupported image format (image/x-adobe-dng)")),
            dropped = 0,
            cap = 4
        )!!
        assertEquals("图片加载失败：不支持的图片格式（image/x-adobe-dng）", zh)
        assertEquals("Failed to load image: Unsupported image format (image/x-adobe-dng)", en)
    }

    @Test
    fun `several failures and overflow are summarised in one banner`() {
        val (zh, en) = attachProblemMessage(
            listOf(ImageLoadException("图片太大，内存不足", "The image is too large (out of memory)"), IllegalStateException("x")),
            dropped = 2,
            cap = 4
        )!!
        assertEquals("2 张图片加载失败：图片太大，内存不足；单条消息最多附加 4 张图片，已忽略多出的 2 张", zh)
        assertEquals("2 images failed to load: The image is too large (out of memory); Up to 4 images per message; skipped 2", en)
    }

    @Test
    fun `non-localized errors fall back to their message`() {
        val (zh, en) = attachProblemMessage(listOf(RuntimeException("boom")), dropped = 0, cap = 4)!!
        assertEquals("图片加载失败：boom", zh)
        assertEquals("Failed to load image: boom", en)
    }
}
