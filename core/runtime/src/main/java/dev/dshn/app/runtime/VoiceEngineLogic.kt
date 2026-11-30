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
internal fun friendlyAsrErrorMessage(rawDiagnostic: String, isZh: Boolean): String {
    val lower = rawDiagnostic.lowercase()
    return when {
        lower.contains("econnreset") ||
            lower.contains("fetch failed") ||
            lower.contains("service-unavailable") ||
            lower.contains("service unavailable") ||
            lower.contains("550") ->
            if (isZh) {
                "云端语音识别连接被中断。常见原因是 API Key 无效或已过期（Key 无效时服务器会直接断开较长的录音上传），" +
                    "也可能是网络不稳定。可以在「设置 → 模型」里测试 Key，或改用系统语音识别。"
            } else {
                "Cloud speech recognition's connection was interrupted. This is usually because the API Key is " +
                    "invalid or expired (an invalid key makes the server drop longer recording uploads), or the " +
                    "network is unstable. Test the key under Settings -> Model, or switch to system voice input."
            }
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
        else -> rawDiagnostic.trim().take(200)
    }
}

/** Seeds voice preferences from persisted [AppSettings]; exercised directly from [VoiceManager]'s init. */
internal fun VoiceUiState.seededFrom(settings: AppSettings): VoiceUiState = copy(
    ttsVoice = settings.ttsVoice,
    autoReadAloud = settings.autoReadAloud,
    asrMode = settings.asrMode
)
