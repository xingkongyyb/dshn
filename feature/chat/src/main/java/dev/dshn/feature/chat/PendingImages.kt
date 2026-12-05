package dev.dshn.feature.chat

import dev.dshn.app.runtime.ImageLoadException
import dev.dshn.app.runtime.UiImageAttachment

/** Result of folding freshly loaded images into the pending strip under the per-prompt cap. */
internal data class PendingImageMerge(val images: List<UiImageAttachment>, val dropped: Int)

/** Appends [incoming] to [current] without ever exceeding [cap]; reports how many did not fit. */
internal fun mergePendingImages(
    current: List<UiImageAttachment>,
    incoming: List<UiImageAttachment>,
    cap: Int
): PendingImageMerge {
    val room = (cap - current.size).coerceAtLeast(0)
    val accepted = incoming.take(room)
    return PendingImageMerge(current + accepted, incoming.size - accepted.size)
}

/**
 * One banner (zh to en) summarising a picker batch: load failures (the first reason is shown) and
 * images skipped because the strip was full. Null when everything attached.
 */
internal fun attachProblemMessage(failures: List<Throwable>, dropped: Int, cap: Int): Pair<String, String>? {
    val zh = mutableListOf<String>()
    val en = mutableListOf<String>()
    failures.firstOrNull()?.let { first ->
        val reasonZh = (first as? ImageLoadException)?.zh ?: first.message ?: first.javaClass.simpleName
        val reasonEn = (first as? ImageLoadException)?.en ?: first.message ?: first.javaClass.simpleName
        if (failures.size == 1) {
            zh += "图片加载失败：$reasonZh"
            en += "Failed to load image: $reasonEn"
        } else {
            zh += "${failures.size} 张图片加载失败：$reasonZh"
            en += "${failures.size} images failed to load: $reasonEn"
        }
    }
    if (dropped > 0) {
        zh += "单条消息最多附加 $cap 张图片，已忽略多出的 $dropped 张"
        en += "Up to $cap images per message; skipped $dropped"
    }
    if (zh.isEmpty()) return null
    return zh.joinToString("；") to en.joinToString("; ")
}
