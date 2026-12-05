package dev.dshn.feature.chat

import android.graphics.BitmapFactory
import android.util.Base64
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import dev.dshn.app.runtime.UiImageAttachment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Attachment thumbnails decoded off the main thread at display size instead of the full (<= 1920px,
 * up to ~4.7 MB base64) upload, and cached so scrolling a chat does not re-decode every image each
 * time its bubble re-enters composition.
 */
internal object AttachmentThumbnails {
    private val cache = object : LruCache<String, ImageBitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap): Int = value.width * value.height * 4
    }

    fun key(img: UiImageAttachment, targetPx: Int): String = "${img.id}#${img.base64Data.length}@$targetPx"

    fun cached(img: UiImageAttachment, targetPx: Int): ImageBitmap? = cache.get(key(img, targetPx))

    fun decode(img: UiImageAttachment, targetPx: Int): ImageBitmap? {
        val key = key(img, targetPx)
        cache.get(key)?.let { return it }
        return runCatching {
            val raw = Base64.decode(img.base64Data, Base64.DEFAULT)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds) // returns null by design; read out* fields
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
            val opts = BitmapFactory.Options().apply {
                inSampleSize = thumbnailSampleSize(bounds.outWidth, bounds.outHeight, targetPx)
            }
            BitmapFactory.decodeByteArray(raw, 0, raw.size, opts)?.asImageBitmap()
        }.getOrNull()?.also { cache.put(key, it) }
    }
}

/**
 * Largest power-of-two sample whose result still covers [targetPx] on the shorter edge, because the
 * thumbnails are center-cropped squares.
 */
internal fun thumbnailSampleSize(width: Int, height: Int, targetPx: Int): Int {
    val shortest = minOf(width, height)
    if (targetPx <= 0) return 1
    var sample = 1
    while (shortest / (sample * 2) >= targetPx) sample *= 2
    return sample
}

@Composable
internal fun rememberAttachmentThumbnail(img: UiImageAttachment, targetPx: Int): ImageBitmap? {
    val state = produceState(AttachmentThumbnails.cached(img, targetPx), img.id, img.base64Data.length, targetPx) {
        if (value == null) {
            value = withContext(Dispatchers.Default) { AttachmentThumbnails.decode(img, targetPx) }
        }
    }
    return state.value
}
