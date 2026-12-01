package dev.dshn.app.runtime

import dev.dshn.app.data.AppSettings
import dev.dshn.app.data.AsrMode

/** Which speech-to-text engine actually handled (or will handle) a recording. */
enum class AsrEngine { CLOUD, SYSTEM }

/**
 * Pure decision for which ASR engine the *next* mic tap should use. Kept outside [VoiceManager] so
 * it can be unit-tested without any Android/Robolectric dependency.
 *
 * - [AsrMode.SYSTEM] always uses the system recognizer; [AsrMode.CLOUD] always uses the cloud one
 *   (explicit choices never auto-switch).
 * - [AsrMode.AUTO] uses the cloud engine only while it looks usable (runtime healthy/degraded and a
 *   DeepSeek credential exists) and the session has not already degraded from a prior cloud failure;
 *   otherwise it falls back to the system recognizer.
 */
internal fun resolveAsrEngine(
    mode: AsrMode,
    degradedToSystem: Boolean,
    runtimeUsable: Boolean,
    hasCredential: Boolean
): AsrEngine = when (mode) {
    AsrMode.SYSTEM -> AsrEngine.SYSTEM
    AsrMode.CLOUD -> AsrEngine.CLOUD
    AsrMode.AUTO -> if (degradedToSystem || !runtimeUsable || !hasCredential) AsrEngine.SYSTEM else AsrEngine.CLOUD
}

/**
 * Maps a raw diagnostic string (bridge RPC `diagnostic`/`code`, or a thrown exception's message) from
 * the cloud ASR attempt into a short, user-actionable bilingual message. Kept pure/testable: no
 * Android/network calls here.
 *
 * Probe evidence (2026-11-29): on mainland networks, an invalid/expired key plus a normal-length
 * recording upload most often surfaces as a dropped connection (`fetch failed (read ECONNRESET)`) or a
 * bare HTTP 550 instead of a clean 401, because the server resets the longer multipart upload before it
 * can reply - so that whole family of transport-level symptoms is mapped to the same "key invalid or
 * network unstable" copy rather than a generic network error.
 */
private val HTTP_550_REGEX = Regex("""\b550\b""")

internal fun friendlyAsrErrorMessage(rawDiagnostic: String, isZh: Boolean): String {
    val lower = rawDiagnostic.lowercase()
    return when {
        // Check explicit auth & timeout errors BEFORE the 550 transport-reset check so a request_id
        // or duration (e.g. "15500ms") containing "550" is never misclassified.
        lower.contains("401") ||
            lower.contains("credentials-rejected") ||
            lower.contains("unauthorized") ||
            lower.contains("authentication") ->
            if (isZh) {
                "API Key 无效或已过期，云端语音识别被拒绝。请在「设置 → 模型」中检查或更新 Key，或改用系统语音识别。"
            } else {
                "The API Key is invalid or expired, so cloud speech recognition was rejected. Check or update the " +
                    "key under Settings -> Model, or switch to system voice input."
            }
        lower.contains("timeout") || lower.contains("timed out") ->
            if (isZh) {
                "云端语音识别响应超时，可能是网络较差。请检查网络后重试，或改用系统语音识别。"
            } else {
                "Cloud speech recognition timed out, possibly due to a slow network. Check your connection and " +
                    "retry, or switch to system voice input."
            }
        lower.contains("econnreset") ||
            lower.contains("fetch failed") ||
            lower.contains("service-unavailable") ||
            lower.contains("service unavailable") ||
            HTTP_550_REGEX.containsMatchIn(lower) ->
            if (isZh) {
                "云端语音识别连接被中断。常见原因是 API Key 无效或已过期（Key 无效时服务器会直接断开较长的录音上传），" +
                    "也可能是网络不稳定。可以在「设置 → 模型」里测试 Key，或改用系统语音识别。"
            } else {
                "Cloud speech recognition's connection was interrupted. This is usually because the API Key is " +
                    "invalid or expired (an invalid key makes the server drop longer recording uploads), or the " +
                    "network is unstable. Test the key under Settings -> Model, or switch to system voice input."
            }
        else -> rawDiagnostic.trim().take(200)
    }
}

/**
 * Maps an Android `SpeechRecognizer.ERROR_*` integer code to a short bilingual message, or `null`
 * for benign client-initiated cancellations (`ERROR_CLIENT = 5`). Kept pure without Android imports
 * so plain JVM unit tests can cover it directly.
 */
internal fun friendlySystemSpeechErrorMessage(errorCode: Int, isZh: Boolean): String? = when (errorCode) {
    5 -> null // ERROR_CLIENT (normal when user cancels)
    6, 7 -> if (isZh) "未识别到语音内容，请靠近麦克风重试" else "No speech detected; please try speaking again" // ERROR_SPEECH_TIMEOUT, ERROR_NO_MATCH
    1, 2 -> if (isZh) "系统语音识别网络不可用，请检查网络或改用云端/输入法语音" else "System speech recognizer network error" // ERROR_NETWORK_TIMEOUT, ERROR_NETWORK
    3 -> if (isZh) "系统语音识别无法采集麦克风音频" else "System speech recognizer audio recording error" // ERROR_AUDIO
    4, 11 -> if (isZh) "系统语音识别服务返回异常，可改用云端语音或输入法自带语音" else "System speech recognition service error" // ERROR_SERVER, ERROR_SERVER_DISCONNECTED
    8 -> if (isZh) "系统语音识别服务正忙，请稍后重试" else "System speech recognizer is busy; please retry" // ERROR_RECOGNIZER_BUSY
    9 -> if (isZh) "缺少麦克风权限，无法使用系统语音识别" else "Microphone permission required for system voice input" // ERROR_INSUFFICIENT_PERMISSIONS
    12, 13 -> if (isZh) "系统语音识别不支持当前语言，请改用云端或输入法语音" else "System speech recognizer does not support this language" // ERROR_LANGUAGE_NOT_SUPPORTED, ERROR_LANGUAGE_UNAVAILABLE
    else -> if (isZh) "系统语音识别失败（错误码 $errorCode），可改用云端语音或输入法自带语音" else "System speech recognition failed (code $errorCode)"
}

/** Seeds voice preferences from persisted [AppSettings]; exercised directly from [VoiceManager]'s init. */
internal fun VoiceUiState.seededFrom(settings: AppSettings): VoiceUiState = copy(
    ttsVoice = settings.ttsVoice,
    autoReadAloud = settings.autoReadAloud,
    asrMode = settings.asrMode
)
