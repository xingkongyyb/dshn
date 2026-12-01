package dev.dshn.app.runtime

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.UUID

/**
 * Loads user-picked images safely off the main thread, downscales huge photos to <= 1920px,
 * compresses to JPEG/PNG within ACP attachment limits, and encodes canonical RFC 4648 base64
 * (`Base64.NO_WRAP`, matching `dsh-acp`'s `CANONICAL_BASE64` validator).
 */
object ImageAttachmentProcessor {
    const val MAX_IMAGES_PER_PROMPT = 4
    private const val MAX_EDGE_PX = 1920
    private const val MAX_ENCODED_BYTES = 3_500_000

    suspend fun loadFromUri(context: Context, uri: Uri): Result<UiImageAttachment> = withContext(Dispatchers.IO) {
        runCatching {
            val resolver = context.contentResolver
            val displayName = resolveName(context, uri) ?: "image.jpg"

            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                ?: error("无法打开图片")
            require(bounds.outWidth > 0 && bounds.outHeight > 0) { "不支持的图片格式" }

            var sample = 1
            val longest = maxOf(bounds.outWidth, bounds.outHeight)
            while (longest / (sample * 2) >= MAX_EDGE_PX) {
                sample *= 2
            }

            val decoded = resolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, BitmapFactory.Options().apply {
                    inSampleSize = sample
                })
            } ?: error("图片解码失败")

            val scaled = scaleDownIfNeeded(decoded, MAX_EDGE_PX)
            if (scaled !== decoded) decoded.recycle()

            try {
                val hasAlpha = scaled.hasAlpha() && displayName.endsWith(".png", ignoreCase = true)
                val (mimeType, bytes) = compressWithinLimit(scaled, preferPng = hasAlpha)
                val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
                UiImageAttachment(
                    id = "img-${UUID.randomUUID()}",
                    mimeType = mimeType,
                    base64Data = b64,
                    displayName = displayName
                )
            } finally {
                scaled.recycle()
            }
        }
    }

    private fun scaleDownIfNeeded(bitmap: Bitmap, maxEdge: Int): Bitmap {
        val w = bitmap.width
        val h = bitmap.height
        val longest = maxOf(w, h)
        if (longest <= maxEdge) return bitmap
        val ratio = maxEdge.toFloat() / longest.toFloat()
        val nw = (w * ratio).toInt().coerceAtLeast(1)
        val nh = (h * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, nw, nh, true)
    }

    private fun compressWithinLimit(bitmap: Bitmap, preferPng: Boolean): Pair<String, ByteArray> {
        if (preferPng) {
            val pngOut = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, pngOut)
            val pngBytes = pngOut.toByteArray()
            if (pngBytes.size <= MAX_ENCODED_BYTES) {
                return "image/png" to pngBytes
            }
        }
        var quality = 88
        var lastBytes = ByteArray(0)
        while (quality >= 48) {
            val out = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
            lastBytes = out.toByteArray()
            if (lastBytes.size <= MAX_ENCODED_BYTES) {
                return "image/jpeg" to lastBytes
            }
            quality -= 12
        }
        return "image/jpeg" to lastBytes
    }

    private fun resolveName(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment
}
