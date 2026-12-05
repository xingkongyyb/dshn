package dev.dshn.app.runtime

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.media.ExifInterface
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

/** A user-facing image-attachment failure carrying both UI languages; the banner picks one. */
class ImageLoadException(val zh: String, val en: String, cause: Throwable? = null) : Exception(zh, cause)

/**
 * Loads user-picked images safely off the main thread, applies the EXIF orientation (BitmapFactory
 * ignores it, so camera/album photos would otherwise reach the model sideways), downscales huge
 * photos to <= 1920px, compresses to JPEG/PNG within ACP attachment limits, and encodes canonical
 * RFC 4648 base64 (`Base64.NO_WRAP`, matching `dsh-acp`'s `CANONICAL_BASE64` validator).
 */
object ImageAttachmentProcessor {
    const val MAX_IMAGES_PER_PROMPT = 4
    internal const val MAX_EDGE_PX = 1920
    internal const val MAX_ENCODED_BYTES = 3_500_000
    private val JPEG_QUALITIES = intArrayOf(88, 76, 64, 52)

    /** Sources larger than this are refused instead of being copied into the cache. */
    private const val MAX_SOURCE_BYTES = 256L * 1024 * 1024
    private const val STALE_TEMP_MS = 60L * 60 * 1000

    suspend fun loadFromUri(context: Context, uri: Uri): Result<UiImageAttachment> = withContext(Dispatchers.IO) {
        var source: File? = null
        try {
            val resolver = context.contentResolver
            val displayName = resolveName(resolver, uri) ?: "image.jpg"
            // Read the provider exactly once: cloud-backed providers re-download on every open, some
            // allow only one open per grant, and ExifInterface needs a seekable file for HEIF.
            source = copyToTemp(resolver, uri, File(context.cacheDir, "attach-tmp"))
            Result.success(decodeAndEncode(source, displayName))
        } catch (e: CancellationException) {
            throw e
        } catch (e: ImageLoadException) {
            Result.failure(e)
        } catch (e: OutOfMemoryError) {
            Result.failure(ImageLoadException("图片太大，内存不足", "The image is too large (out of memory)", e))
        } catch (e: FileNotFoundException) {
            Result.failure(ImageLoadException("图片文件不存在或已被删除", "The image file is missing or was deleted", e))
        } catch (e: SecurityException) {
            Result.failure(ImageLoadException("没有读取这张图片的权限，请重新选择", "No permission to read this image; pick it again", e))
        } catch (e: Exception) {
            val detail = e.message ?: e.javaClass.simpleName
            Result.failure(ImageLoadException("无法读取图片：$detail", "Cannot read the image: $detail", e))
        } finally {
            source?.delete()
        }
    }

    private fun copyToTemp(resolver: ContentResolver, uri: Uri, dir: File): File {
        dir.mkdirs()
        // Leftovers only exist if the process died mid-load; anything this old is not in use.
        val cutoff = System.currentTimeMillis() - STALE_TEMP_MS
        dir.listFiles()?.filter { it.isFile && it.lastModified() < cutoff }?.forEach { it.delete() }
        val file = File.createTempFile("src-", ".img", dir)
        try {
            val input = resolver.openInputStream(uri) ?: throw ImageLoadException("无法打开图片", "Cannot open the image")
            input.use { inp ->
                file.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val n = inp.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_SOURCE_BYTES) {
                            throw ImageLoadException("图片文件过大（超过 256 MB）", "The image file is too large (over 256 MB)")
                        }
                        out.write(buf, 0, n)
                    }
                }
            }
            if (file.length() == 0L) throw ImageLoadException("图片文件是空的", "The image file is empty")
            return file
        } catch (t: Throwable) {
            file.delete()
            throw t
        }
    }

    private fun decodeAndEncode(source: File, displayName: String): UiImageAttachment {
        // 1) Header only. With inJustDecodeBounds = true, decodeStream ALWAYS returns null (no bitmap);
        //    success is reported solely through outWidth/outHeight. Never treat that null as a failure.
        val header = readHeader(open = { source.inputStream() }) { stream ->
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeStream(stream, null, bounds) // always null in this mode, by design
            ImageHeader(bounds.outWidth, bounds.outHeight, bounds.outMimeType)
        }
        val sourceMime = header.mimeType

        // 2) Subsampled decode: the power-of-two sample keeps the decoded edge >= MAX_EDGE_PX.
        val sample = sampleSizeFor(header.width, header.height, MAX_EDGE_PX)
        val decoded = BitmapFactory.decodeFile(source.path, BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }) ?: throw ImageLoadException("图片解码失败", "Failed to decode the image")

        // 3) Rotate/flip per EXIF and do the exact downscale in a single pass.
        val transform = exifTransform(readExifOrientation(source))
        val oriented = try {
            orientAndScale(decoded, transform, MAX_EDGE_PX)
        } catch (t: Throwable) {
            decoded.recycle()
            throw t
        }
        if (oriented !== decoded) decoded.recycle()

        try {
            val keepAlpha = oriented.hasAlpha() && sourceMayCarryAlpha(sourceMime, displayName)
            val (mimeType, bytes) = compressWithinLimit(oriented, preferPng = keepAlpha, maxBytes = MAX_ENCODED_BYTES)
            return UiImageAttachment(
                id = "img-${UUID.randomUUID()}",
                mimeType = mimeType,
                base64Data = Base64.encodeToString(bytes, Base64.NO_WRAP),
                displayName = displayName
            )
        } finally {
            oriented.recycle()
        }
    }

    /** EXIF orientation (JPEG/HEIF/WebP/PNG/DNG); a local file keeps HEIF parsing seekable. */
    private fun readExifOrientation(source: File): Int {
        val normal = ExifInterface.ORIENTATION_NORMAL
        return runCatching {
            ExifInterface(source.absolutePath).getAttributeInt(ExifInterface.TAG_ORIENTATION, normal)
        }.getOrDefault(normal)
    }

    private fun orientAndScale(src: Bitmap, transform: ExifTransform, maxEdge: Int): Bitmap {
        val scale = fitScale(src.width, src.height, maxEdge)
        if (transform.rotationDegrees == 0 && !transform.flipHorizontal && scale >= 1f) return src
        val matrix = Matrix().apply {
            setRotate(transform.rotationDegrees.toFloat())
            if (transform.flipHorizontal) postScale(-1f, 1f)
            if (scale < 1f) postScale(scale, scale)
        }
        return Bitmap.createBitmap(src, 0, 0, src.width, src.height, matrix, true)
    }

    private fun compressWithinLimit(bitmap: Bitmap, preferPng: Boolean, maxBytes: Int): Pair<String, ByteArray> {
        if (preferPng) {
            val png = bitmap.encode(Bitmap.CompressFormat.PNG, 100)
            if (png.size <= maxBytes) return "image/png" to png
        }
        val temporaries = ArrayList<Bitmap>(4)
        try {
            // JPEG has no alpha channel: transparent pixels would turn black, so flatten onto white first.
            var current = if (bitmap.hasAlpha()) flattenOnWhite(bitmap).also { temporaries += it } else bitmap
            repeat(3) {
                for (quality in JPEG_QUALITIES) {
                    val jpeg = current.encode(Bitmap.CompressFormat.JPEG, quality)
                    if (jpeg.size <= maxBytes) return "image/jpeg" to jpeg
                }
                // Still too large even at the lowest quality: shrink by a quarter and try again.
                val next = Bitmap.createScaledBitmap(
                    current,
                    (current.width * 3 / 4).coerceAtLeast(1),
                    (current.height * 3 / 4).coerceAtLeast(1),
                    true
                )
                if (next !== current) temporaries += next
                current = next
            }
            throw ImageLoadException("图片压缩后仍超过大小上限", "The image is still too large after compression")
        } finally {
            temporaries.forEach { it.recycle() }
        }
    }

    private fun flattenOnWhite(src: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        Canvas(out).apply {
            drawColor(Color.WHITE)
            drawBitmap(src, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG))
        }
        return out
    }

    private fun Bitmap.encode(format: Bitmap.CompressFormat, quality: Int): ByteArray =
        ByteArrayOutputStream().also { compress(format, quality, it) }.toByteArray()

    private fun resolveName(resolver: ContentResolver, uri: Uri): String? = runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment

    // ---------------------------------------------------------------------------------------------
    // Pure helpers (unit-tested on the JVM; no Android framework calls below this line).
    // ---------------------------------------------------------------------------------------------

    internal data class ImageHeader(val width: Int, val height: Int, val mimeType: String?)

    /**
     * Opens the image once and parses only its header. [decodeBounds] mirrors BitmapFactory's
     * `inJustDecodeBounds` mode, which never yields a bitmap, so success is judged purely on the
     * parsed dimensions (the 0.4.0-rc.1 bug treated the always-null bitmap as "cannot open").
     */
    internal fun readHeader(open: () -> InputStream?, decodeBounds: (InputStream) -> ImageHeader): ImageHeader {
        val stream = open() ?: throw ImageLoadException("无法打开图片", "Cannot open the image")
        val header = stream.use(decodeBounds)
        if (!hasDecodableBounds(header.width, header.height)) {
            val suffixZh = header.mimeType?.let { "（$it）" }.orEmpty()
            val suffixEn = header.mimeType?.let { " ($it)" }.orEmpty()
            throw ImageLoadException("不支持的图片格式$suffixZh", "Unsupported image format$suffixEn")
        }
        return header
    }

    /** `inJustDecodeBounds` decoding succeeded only if both dimensions were parsed. */
    internal fun hasDecodableBounds(outWidth: Int, outHeight: Int): Boolean = outWidth > 0 && outHeight > 0

    /** Largest power-of-two sample size that still leaves the longest decoded edge >= [maxEdge]. */
    internal fun sampleSizeFor(width: Int, height: Int, maxEdge: Int): Int {
        val longest = maxOf(width, height)
        var sample = 1
        while (longest / (sample * 2) >= maxEdge) sample *= 2
        return sample
    }

    /** Uniform scale (<= 1) that fits the longest edge within [maxEdge]. */
    internal fun fitScale(width: Int, height: Int, maxEdge: Int): Float {
        val longest = maxOf(width, height)
        return if (longest <= maxEdge) 1f else maxEdge.toFloat() / longest.toFloat()
    }

    internal data class ExifTransform(val rotationDegrees: Int, val flipHorizontal: Boolean)

    /**
     * Maps an EXIF orientation tag (1..8) to "rotate clockwise, then mirror horizontally", the same
     * decomposition Glide/AndroidX use. Unknown or undefined values mean "leave as is".
     */
    internal fun exifTransform(orientation: Int): ExifTransform = when (orientation) {
        2 -> ExifTransform(0, true) // FLIP_HORIZONTAL
        3 -> ExifTransform(180, false) // ROTATE_180
        4 -> ExifTransform(180, true) // FLIP_VERTICAL
        5 -> ExifTransform(90, true) // TRANSPOSE
        6 -> ExifTransform(90, false) // ROTATE_90
        7 -> ExifTransform(270, true) // TRANSVERSE
        8 -> ExifTransform(270, false) // ROTATE_270
        else -> ExifTransform(0, false)
    }

    /**
     * Turns DSH's English image-admission errors (dsh-acp `admitAcpPrompt` / `assertImageRoute`,
     * identical in 0.2.2-rc.5 and 0.2.3-alpha.3) into an actionable zh/en reason. Null = not an
     * image-capability error, show the raw message.
     */
    fun imageRejectionHint(message: String?): Pair<String, String>? {
        val m = message ?: return null
        if (m.contains("inline image prompts were not advertised")) {
            return "运行环境启动时使用的模型不支持识图，DSH 拒收了图片。请换成支持识图的模型并重启运行环境后再发" to
                "The model the runtime started with has no image input, so DSH rejected the image. Switch to a vision-capable model and restart the runtime"
        }
        Regex("model \"([^\"]+)\" does not declare image input").find(m)?.let { match ->
            val model = match.groupValues[1]
            return "模型 $model 不支持识图，DSH 拒收了图片。请换成支持识图的模型后再发" to
                "Model $model has no image input, so DSH rejected the image. Switch to a vision-capable model"
        }
        if (m.contains("could not be resolved for image input") || m.contains("could not be verified for image input")) {
            return "暂时无法确认当前模型是否支持识图，图片没有发出。请稍后重试或换一个模型" to
                "Could not verify that the current model accepts images; the image was not sent. Retry later or switch models"
        }
        return null
    }

    /** Only formats that can actually carry transparency are worth keeping as PNG. */
    internal fun sourceMayCarryAlpha(mime: String?, displayName: String): Boolean {
        val m = mime?.lowercase()
        if (m != null) return m == "image/png" || m == "image/webp" || m == "image/gif"
        val n = displayName.lowercase()
        return n.endsWith(".png") || n.endsWith(".webp") || n.endsWith(".gif")
    }
}
