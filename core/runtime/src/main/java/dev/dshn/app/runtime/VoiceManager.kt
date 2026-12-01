package dev.dshn.app.runtime

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import dev.dshn.app.data.AsrMode
import dev.dshn.app.data.SettingsStore
import dev.dshn.app.data.StatusBannerBus
import dev.dshn.app.data.isLoopbackBaseUrl
import dev.dshn.app.data.normalizeOpenAiBaseUrl
import dev.dshn.app.data.openConnectionRespectingLoopback
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

data class VoiceUiState(
    val recording: Boolean = false,
    val transcribing: Boolean = false,
    val amplitude: Float = 0f,
    val durationMs: Long = 0L,
    val speakingMessageId: String? = null,
    val speakingLoading: Boolean = false,
    /** `"stella"` (DeepSeek female), `"tide"` (DeepSeek male), or `"system"` (Android TTS). */
    val ttsVoice: String = VOICE_STELLA,
    val autoReadAloud: Boolean = false,
    /** User's speech-recognition engine preference; persisted in [SettingsStore]. */
    val asrMode: AsrMode = AsrMode.AUTO,
    /** Which engine the current/last recording or dictation session actually used. */
    val activeEngine: AsrEngine? = null,
    /** True once a cloud ASR attempt has failed for the still-active recording; drives the inline
     *  "use system voice input" suggestion and (in AUTO mode) the one-time auto-degrade banner. */
    val cloudAsrFailed: Boolean = false,
    val lastEngine: String = "",
    val error: String? = null
) {
    companion object {
        const val VOICE_STELLA = "stella"
        const val VOICE_TIDE = "tide"
        const val VOICE_SYSTEM = "system"
    }
}

/**
 * Coordinates DSH `0.2.3-alpha.3` preview Voice Input (DeepSeek Cloud ASR `/v1/tools/asr`,
 * third-party Whisper `/audio/transcriptions`, or Android `SpeechRecognizer`) and Voice Output
 * (DeepSeek Cloud TTS `/v1/tools/tts` 24 kHz PCM via `AudioTrack`, with Android `TextToSpeech` fallback).
 */
class VoiceManager(
    private val context: Context,
    private val runtimeController: RuntimeController,
    private val containerLauncher: ContainerLauncher,
    private val settingsStore: SettingsStore,
    private val statusBannerBus: StatusBannerBus,
    private val scope: CoroutineScope
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val _state = MutableStateFlow(VoiceUiState().seededFrom(settingsStore.current()))
    val state: StateFlow<VoiceUiState> = _state.asStateFlow()

    /**
     * Credential revision at which an AUTO-mode cloud ASR failure degraded this session to the
     * system recognizer (`-1` when not degraded). Updating any credential in [SettingsStore] bumps
     * [SettingsStore.credentialRevision], automatically re-enabling cloud ASR without app restart.
     */
    private val autoDegradedAtCredentialRevision = AtomicLong(-1L)

    private val recordingActive = AtomicBoolean(false)
    private var recordJob: Job? = null
    private var recordPcmBuffer = ByteArrayOutputStream()
    private var recordStartedAtMs = 0L

    private var systemRecognizer: SpeechRecognizer? = null
    private var systemRecognizerCallback: ((String) -> Unit)? = null
    private var systemDictationTimerJob: Job? = null
    private var systemDictationWatchdogJob: Job? = null
    private val systemRecognizerSawCallback = AtomicBoolean(false)
    private var systemDictationSessionId = 0L

    private fun isAutoDegradedForCurrentCredentials(): Boolean =
        autoDegradedAtCredentialRevision.get() == settingsStore.credentialRevision.value

    private var speakJob: Job? = null
    @Volatile private var activeAudioTrack: AudioTrack? = null
    @Volatile private var androidTts: TextToSpeech? = null
    @Volatile private var androidTtsReady: Boolean = false

    fun setTtsVoice(voice: String) {
        val clean = when (voice) {
            VoiceUiState.VOICE_TIDE -> VoiceUiState.VOICE_TIDE
            VoiceUiState.VOICE_SYSTEM -> VoiceUiState.VOICE_SYSTEM
            else -> VoiceUiState.VOICE_STELLA
        }
        _state.value = _state.value.copy(ttsVoice = clean)
        settingsStore.update { it.copy(ttsVoice = clean) }
    }

    fun setAutoReadAloud(enabled: Boolean) {
        _state.value = _state.value.copy(autoReadAloud = enabled)
        settingsStore.update { it.copy(autoReadAloud = enabled) }
    }

    /**
     * Updates the speech-recognition engine preference and persists it. Changing the mode always
     * clears the AUTO-mode session degrade flag, so the user gets a fresh cloud attempt next time.
     */
    fun setAsrMode(mode: AsrMode) {
        autoDegradedAtCredentialRevision.set(-1L)
        _state.value = _state.value.copy(asrMode = mode, cloudAsrFailed = false)
        settingsStore.update { it.copy(asrMode = mode) }
    }

    /**
     * Which engine the *next* mic tap should use, per [resolveAsrEngine]. Call this right before
     * starting a recording/dictation session (the caller, e.g. ChatScreen, branches on the result).
     */
    fun resolveAsrEngineForNextTap(): AsrEngine {
        val runtimeState = runtimeController.status.value.state
        val runtimeUsable = runtimeState == RuntimeLifecycleState.HEALTHY || runtimeState == RuntimeLifecycleState.DEGRADED
        val hasCredential = settingsStore.hasApiKey.value || settingsStore.hasDeepSeekAccount.value
        return resolveAsrEngine(
            mode = _state.value.asrMode,
            degradedToSystem = isAutoDegradedForCurrentCredentials(),
            runtimeUsable = runtimeUsable,
            hasCredential = hasCredential
        )
    }

    /**
     * Ends an active system-recognizer dictation session early by asking Android's [SpeechRecognizer]
     * to stop listening (it then finishes and delivers `onResults` normally), instead of the dead
     * no-op that calling [stopRecordingAndTranscribe] produces for a system session (that function only
     * acts on the raw-AudioRecord [recordingActive] flag, which a system dictation session never sets).
     * Schedules a short completion watchdog because some OEM RecognitionService stubs silently drop
     * `stopListening()` without ever firing `onResults` or `onError`.
     */
    fun finishSystemDictation(): Boolean {
        val recognizer = systemRecognizer ?: return false
        val expectedSessionId = systemDictationSessionId
        systemDictationTimerJob?.cancel()
        systemDictationTimerJob = null
        _state.value = _state.value.copy(recording = false, transcribing = true, amplitude = 0f)
        val stopped = runCatching { recognizer.stopListening() }.isSuccess
        if (!stopped) {
            stopSystemRecognizer()
            _state.value = _state.value.copy(recording = false, transcribing = false)
            return false
        }
        systemDictationWatchdogJob?.cancel()
        systemDictationWatchdogJob = scope.launch(Dispatchers.Main) {
            delay(SYSTEM_ASR_FINISH_TIMEOUT_MS)
            if (expectedSessionId == systemDictationSessionId &&
                _state.value.transcribing &&
                _state.value.activeEngine == AsrEngine.SYSTEM
            ) {
                val hadSignal = systemRecognizerSawCallback.get()
                stopSystemRecognizer()
                val msgZh = if (hadSignal) {
                    "系统语音识别未返回结果，请重试或改用云端/键盘语音输入"
                } else {
                    "本机系统语音识别服务未响应（部分 ROM 未内置兼容的 Android 语音识别服务），请改用云端语音或键盘自带语音输入"
                }
                val msgEn = if (hadSignal) {
                    "System speech recognizer did not return a result; retry or use cloud/keyboard voice input"
                } else {
                    "System speech recognition service did not respond on this device; use cloud voice or keyboard dictation"
                }
                _state.value = _state.value.copy(
                    recording = false,
                    transcribing = false,
                    error = if (statusBannerBus.isZh()) msgZh else msgEn
                )
                statusBannerBus.showLocalized(msgZh, msgEn)
            }
        }
        return true
    }

    fun clearError() {
        _state.value = _state.value.copy(error = null, cloudAsrFailed = false)
    }

    /**
     * Starts 16 kHz mono PCM16 microphone capture for DSH preview cloud ASR / Whisper.
     * Caller must ensure `Manifest.permission.RECORD_AUDIO` has been granted.
     */
    @SuppressLint("MissingPermission")
    fun startRecording(onError: (String) -> Unit = {}) {
        if (recordingActive.get() || _state.value.transcribing) return
        stopSpeaking()
        val minBuf = AudioRecord.getMinBufferSize(
            VoiceAudioCodec.RECORD_SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) {
            val msg = "设备麦克风不支持 16kHz PCM 录音"
            _state.value = _state.value.copy(error = msg)
            onError(msg)
            return
        }
        val bufSize = maxOf(minBuf * 2, 8192)
        val recorder = runCatching {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                VoiceAudioCodec.RECORD_SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufSize
            )
        }.getOrNull()

        if (recorder == null || recorder.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { recorder?.release() }
            val msg = "无法初始化麦克风，请检查录音权限"
            _state.value = _state.value.copy(error = msg)
            onError(msg)
            return
        }

        recordPcmBuffer = ByteArrayOutputStream(64 * 1024)
        recordStartedAtMs = System.currentTimeMillis()
        recordingActive.set(true)
        _state.value = _state.value.copy(
            recording = true,
            transcribing = false,
            amplitude = 0f,
            durationMs = 0L,
            error = null,
            activeEngine = AsrEngine.CLOUD,
            cloudAsrFailed = false
        )

        recordJob = scope.launch(Dispatchers.IO) {
            val chunk = ByteArray(3200) // ~100ms at 16kHz 16-bit mono
            try {
                recorder.startRecording()
                while (recordingActive.get() && isActive) {
                    val read = recorder.read(chunk, 0, chunk.size)
                    if (read > 0) {
                        synchronized(recordPcmBuffer) {
                            recordPcmBuffer.write(chunk, 0, read)
                        }
                        val amp = VoiceAudioCodec.computePcm16RmsNormalized(chunk, read)
                        val elapsed = System.currentTimeMillis() - recordStartedAtMs
                        _state.value = _state.value.copy(amplitude = amp, durationMs = elapsed)
                        if (elapsed >= MAX_RECORDING_MS) {
                            recordingActive.set(false)
                            break
                        }
                    } else if (read < 0) {
                        break
                    }
                }
            } finally {
                runCatching { recorder.stop() }
                runCatching { recorder.release() }
            }
        }
    }

    fun cancelRecording() {
        recordingActive.set(false)
        recordJob?.cancel()
        recordJob = null
        stopSystemRecognizer()
        synchronized(recordPcmBuffer) { recordPcmBuffer.reset() }
        _state.value = _state.value.copy(
            recording = false,
            transcribing = false,
            amplitude = 0f,
            durationMs = 0L,
            cloudAsrFailed = false
        )
    }

    /**
     * Stops microphone capture, encodes canonical 16 kHz mono WAV, and transcribes via:
     * 1. DSH `0.2.3-alpha.3` preview DeepSeek Cloud ASR (`speech.transcribe` bridge RPC)
     * 2. Active third-party OpenAI `/audio/transcriptions` (Whisper) fallback
     */
    fun stopRecordingAndTranscribe(onTranscript: (String) -> Unit) {
        if (!recordingActive.compareAndSet(true, false)) return
        val jobToJoin = recordJob
        recordJob = null
        _state.value = _state.value.copy(recording = false, transcribing = true, amplitude = 0f)

        scope.launch(Dispatchers.IO) {
            runCatching { jobToJoin?.join() }
            val pcm = synchronized(recordPcmBuffer) {
                val data = recordPcmBuffer.toByteArray()
                recordPcmBuffer.reset()
                data
            }
            if (pcm.size < 3200) { // < 100ms
                _state.value = _state.value.copy(transcribing = false, error = "录音时间过短，请重试")
                statusBannerBus.showLocalized("录音时间过短，请长按或说话后再结束", "Recording too short; please try again")
                return@launch
            }

            val wavBytes = VoiceAudioCodec.encodeMonoPcm16Wav(pcm, VoiceAudioCodec.RECORD_SAMPLE_RATE)
            val result = transcribeWavBytes(wavBytes)
            result.fold(
                onSuccess = { (text, engine) ->
                    val trimmed = text.trim()
                    _state.value = _state.value.copy(
                        transcribing = false,
                        lastEngine = engine,
                        error = null
                    )
                    if (trimmed.isNotEmpty()) {
                        withContext(Dispatchers.Main) { onTranscript(trimmed) }
                    } else {
                        statusBannerBus.showLocalized("未识别到语音内容", "No speech detected")
                    }
                },
                onFailure = { err ->
                    val rawMsg = err.message ?: "语音识别失败"
                    val friendly = friendlyAsrErrorMessage(rawMsg, statusBannerBus.isZh())
                    val wasCloudAttempt = _state.value.activeEngine == AsrEngine.CLOUD
                    val currentRev = settingsStore.credentialRevision.value
                    val autoDegradeNow = wasCloudAttempt &&
                        _state.value.asrMode == AsrMode.AUTO &&
                        autoDegradedAtCredentialRevision.getAndSet(currentRev) != currentRev
                    _state.value = _state.value.copy(
                        transcribing = false,
                        error = friendly,
                        cloudAsrFailed = wasCloudAttempt
                    )
                    if (autoDegradeNow) {
                        statusBannerBus.showLocalized(
                            "云端语音识别暂时不可用，已自动切换到系统语音识别；请重新说一次",
                            "Cloud speech recognition is temporarily unavailable; switched to system voice " +
                                "input automatically -- please speak again"
                        )
                    } else {
                        statusBannerBus.showLocalized("语音识别失败：$friendly", "Speech recognition failed: $friendly")
                    }
                }
            )
        }
    }

    /**
     * Optional Android native `SpeechRecognizer` dictation (works even offline or without cloud ASR keys).
     */
    fun startSystemSpeechDictation(isZh: Boolean, onTranscript: (String) -> Unit) {
        scope.launch(Dispatchers.Main) {
            if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                statusBannerBus.showLocalized(
                    "本机未安装系统语音识别服务，请使用 DeepSeek 云端语音输入",
                    "Android SpeechRecognizer unavailable; use DeepSeek Cloud voice input"
                )
                return@launch
            }
            stopSpeaking()
            stopSystemRecognizer()
            val mySessionId = ++systemDictationSessionId
            systemRecognizerSawCallback.set(false)
            val recognizer = SpeechRecognizer.createSpeechRecognizer(context)
            systemRecognizer = recognizer
            systemRecognizerCallback = onTranscript
            val startedAtMs = System.currentTimeMillis()
            _state.value = _state.value.copy(
                recording = true,
                transcribing = false,
                amplitude = 0f,
                durationMs = 0L,
                error = null,
                activeEngine = AsrEngine.SYSTEM,
                cloudAsrFailed = false
            )
            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    systemRecognizerSawCallback.set(true)
                }
                override fun onBeginningOfSpeech() {
                    systemRecognizerSawCallback.set(true)
                }
                override fun onRmsChanged(rmsdB: Float) {
                    systemRecognizerSawCallback.set(true)
                    val norm = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
                    _state.value = _state.value.copy(amplitude = norm)
                }
                override fun onBufferReceived(buffer: ByteArray?) {
                    systemRecognizerSawCallback.set(true)
                }
                override fun onEndOfSpeech() {
                    systemRecognizerSawCallback.set(true)
                    systemDictationTimerJob?.cancel()
                    systemDictationTimerJob = null
                    _state.value = _state.value.copy(recording = false, transcribing = true, amplitude = 0f)
                }
                override fun onError(error: Int) {
                    systemRecognizerSawCallback.set(true)
                    stopSystemRecognizer()
                    val msg = friendlySystemSpeechErrorMessage(error, statusBannerBus.isZh())
                    _state.value = _state.value.copy(
                        recording = false,
                        transcribing = false,
                        amplitude = 0f,
                        error = msg
                    )
                    if (msg != null) {
                        statusBannerBus.showLocalized(
                            friendlySystemSpeechErrorMessage(error, isZh = true) ?: msg,
                            friendlySystemSpeechErrorMessage(error, isZh = false) ?: msg
                        )
                    }
                }
                override fun onResults(results: Bundle?) {
                    systemRecognizerSawCallback.set(true)
                    val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val text = list?.firstOrNull()?.trim().orEmpty()
                    val cb = systemRecognizerCallback
                    stopSystemRecognizer()
                    _state.value = _state.value.copy(
                        recording = false,
                        transcribing = false,
                        amplitude = 0f,
                        lastEngine = "Android STT"
                    )
                    if (text.isNotEmpty()) {
                        cb?.invoke(text)
                    } else {
                        statusBannerBus.showLocalized("未识别到语音内容", "No speech detected")
                    }
                }
                override fun onPartialResults(partialResults: Bundle?) {
                    systemRecognizerSawCallback.set(true)
                }
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, if (isZh) "zh-CN" else "en-US")
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            }
            recognizer.startListening(intent)

            // Live elapsed timer so the recording bar ticks instead of staying frozen at 00:00.
            systemDictationTimerJob = scope.launch(Dispatchers.Main) {
                while (isActive && mySessionId == systemDictationSessionId && _state.value.recording) {
                    delay(200L)
                    if (mySessionId == systemDictationSessionId && _state.value.recording) {
                        _state.value = _state.value.copy(durationMs = System.currentTimeMillis() - startedAtMs)
                    }
                }
            }

            // Readiness watchdog: some OEM RecognitionService stubs (e.g. wakeup-only services on
            // Chinese ROMs without GMS) bind silently and never open the mic or invoke any callback.
            systemDictationWatchdogJob = scope.launch(Dispatchers.Main) {
                delay(SYSTEM_ASR_READY_TIMEOUT_MS)
                if (mySessionId == systemDictationSessionId &&
                    !systemRecognizerSawCallback.get() &&
                    _state.value.recording &&
                    _state.value.activeEngine == AsrEngine.SYSTEM
                ) {
                    stopSystemRecognizer()
                    val msgZh = "本机系统语音识别服务未响应（部分 ROM 未内置兼容的 Android 语音识别服务），请改用云端语音或键盘自带语音输入"
                    val msgEn = "System speech recognition service did not respond on this device; use cloud voice or keyboard dictation"
                    _state.value = _state.value.copy(
                        recording = false,
                        transcribing = false,
                        amplitude = 0f,
                        error = if (statusBannerBus.isZh()) msgZh else msgEn
                    )
                    statusBannerBus.showLocalized(msgZh, msgEn)
                }
            }
        }
    }

    private fun stopSystemRecognizer() {
        systemDictationSessionId++
        systemDictationTimerJob?.cancel()
        systemDictationTimerJob = null
        systemDictationWatchdogJob?.cancel()
        systemDictationWatchdogJob = null
        runCatching {
            systemRecognizer?.stopListening()
            systemRecognizer?.destroy()
        }
        systemRecognizer = null
        systemRecognizerCallback = null
    }

    private suspend fun transcribeWavBytes(wavBytes: ByteArray): Result<Pair<String, String>> {
        val runtimeState = runtimeController.status.value.state
        val runtimeUsable = runtimeState == RuntimeLifecycleState.HEALTHY || runtimeState == RuntimeLifecycleState.DEGRADED
        var dshError: String? = null

        // 1. Try DSH 0.2.3-alpha.3 preview DeepSeek Cloud ASR via session bridge
        if (runtimeUsable && (settingsStore.hasApiKey.value || settingsStore.hasDeepSeekAccount.value)) {
            val fileName = "voice-in-${System.currentTimeMillis()}.wav"
            val hostFile = File(containerLauncher.bridgeDir, fileName)
            val containerPath = "/run/dshn-bridge/$fileName"
            try {
                hostFile.parentFile?.mkdirs()
                hostFile.writeBytes(wavBytes)
                hostFile.setReadable(true, false)
                val res = runtimeController.transcribeSpeechFromBridge(containerPath, "auto")
                val ok = res["ok"]?.jsonPrimitive?.booleanOrNull == true
                if (ok) {
                    val text = res["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val provider = res["provider"]?.jsonPrimitive?.contentOrNull ?: "deepseek-asr"
                    return Result.success(text to "DSH $provider")
                }
                dshError = res["diagnostic"]?.jsonPrimitive?.contentOrNull
                    ?: res["code"]?.jsonPrimitive?.contentOrNull
            } catch (t: Throwable) {
                dshError = t.message
            } finally {
                runCatching { hostFile.delete() }
            }
        }

        // 2. Fallback to active third-party OpenAI-compatible `/audio/transcriptions` (Whisper)
        val activeTp = settingsStore.current().thirdPartyProviders.firstOrNull { p ->
            p.enabled && (!settingsStore.getThirdPartyApiKey(p.id).isNullOrBlank() || isLoopbackBaseUrl(p.baseUrl))
        }
        if (activeTp != null) {
            val key = settingsStore.getThirdPartyApiKey(activeTp.id).orEmpty()
            val whisperRes = callOpenAiWhisper(activeTp.baseUrl, key, wavBytes)
            if (whisperRes.isSuccess) {
                return Result.success(whisperRes.getOrThrow() to "${activeTp.displayName} ASR")
            }
            if (dshError == null) {
                dshError = whisperRes.exceptionOrNull()?.message
            }
        }

        return Result.failure(
            IllegalStateException(
                dshError ?: "需要登录 DeepSeek 账号 / 配置官方 API Key，或点击系统语音识别"
            )
        )
    }

    private fun callOpenAiWhisper(baseUrl: String, apiKey: String, wavBytes: ByteArray): Result<String> = runCatching {
        val endpoint = "${normalizeOpenAiBaseUrl(baseUrl)}/audio/transcriptions"
        val boundary = "dshn-asr-${UUID.randomUUID()}"
        val body = ByteArrayOutputStream().apply {
            write("--$boundary\r\nContent-Disposition: form-data; name=\"model\"\r\n\r\nwhisper-1\r\n".toByteArray(Charsets.UTF_8))
            write("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"recording.wav\"\r\nContent-Type: audio/wav\r\n\r\n".toByteArray(Charsets.UTF_8))
            write(wavBytes)
            write("\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8))
        }.toByteArray()
        val conn = openConnectionRespectingLoopback(URL(endpoint)).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 15_000
            readTimeout = 30_000
            if (apiKey.trim().isNotEmpty()) {
                setRequestProperty("Authorization", "Bearer ${apiKey.trim()}")
            }
            setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
        }
        try {
            conn.outputStream.use { it.write(body) }
            val code = conn.responseCode
            val resp = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                error("Whisper HTTP $code: ${resp.take(160)}")
            }
            val obj = runCatching { json.parseToJsonElement(resp).jsonObject }.getOrNull()
            obj?.get("text")?.jsonPrimitive?.contentOrNull ?: resp.trim()
        } finally {
            conn.disconnect()
        }
    }

    // --- Voice Output (TTS / Read Aloud) ---

    fun toggleReadAloud(messageId: String, markdownText: String, isZh: Boolean) {
        if (_state.value.speakingMessageId == messageId) {
            stopSpeaking()
            return
        }
        speakMessage(messageId, markdownText, isZh)
    }

    fun speakMessage(messageId: String, markdownText: String, isZh: Boolean) {
        stopSpeaking()
        val spoken = VoiceAudioCodec.markdownToSpokenText(markdownText, isZh = isZh)
        if (spoken.isBlank()) return

        val voiceChoice = _state.value.ttsVoice
        _state.value = _state.value.copy(
            speakingMessageId = messageId,
            speakingLoading = true,
            error = null
        )

        speakJob = scope.launch(Dispatchers.IO) {
            val runtimeState = runtimeController.status.value.state
            val runtimeUsable = runtimeState == RuntimeLifecycleState.HEALTHY || runtimeState == RuntimeLifecycleState.DEGRADED
            val canTryDeepSeekTts = voiceChoice != VoiceUiState.VOICE_SYSTEM &&
                runtimeUsable &&
                (settingsStore.hasApiKey.value || settingsStore.hasDeepSeekAccount.value)

            if (canTryDeepSeekTts) {
                val fileName = "voice-out-${System.currentTimeMillis()}.pcm"
                val hostFile = File(containerLauncher.bridgeDir, fileName)
                val containerPath = "/run/dshn-bridge/$fileName"
                try {
                    val res = runtimeController.synthesizeSpeechFromBridge(spoken, voiceChoice, containerPath)
                    val ok = res["ok"]?.jsonPrimitive?.booleanOrNull == true
                    if (ok && hostFile.isFile && hostFile.length() > 0L) {
                        val sampleRate = res["sampleRate"]?.jsonPrimitive?.intOrNull
                            ?: VoiceAudioCodec.TTS_DEFAULT_SAMPLE_RATE
                        val pcmBytes = hostFile.readBytes()
                        runCatching { hostFile.delete() }
                        _state.value = _state.value.copy(
                            speakingLoading = false,
                            lastEngine = "DSH TTS ($voiceChoice)"
                        )
                        playPcmS16Le(pcmBytes, sampleRate)
                        if (_state.value.speakingMessageId == messageId) {
                            _state.value = _state.value.copy(speakingMessageId = null, speakingLoading = false)
                        }
                        return@launch
                    }
                } catch (_: Throwable) {
                } finally {
                    runCatching { hostFile.delete() }
                }
            }

            // Fallback to Android system TextToSpeech
            speakViaAndroidTts(messageId, spoken, isZh)
        }
    }

    fun stopSpeaking() {
        speakJob?.cancel()
        speakJob = null
        runCatching {
            activeAudioTrack?.pause()
            activeAudioTrack?.flush()
            activeAudioTrack?.stop()
            activeAudioTrack?.release()
        }
        activeAudioTrack = null
        runCatching { androidTts?.stop() }
        _state.value = _state.value.copy(speakingMessageId = null, speakingLoading = false)
    }

    private suspend fun playPcmS16Le(pcm: ByteArray, sampleRate: Int) {
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(4096)
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(minBuf * 2)
            .build()
        activeAudioTrack = track
        try {
            track.play()
            var offset = 0
            val chunkSize = minBuf
            while (offset < pcm.size && activeAudioTrack === track) {
                val len = minOf(chunkSize, pcm.size - offset)
                val written = track.write(pcm, offset, len)
                if (written <= 0) break
                offset += written
            }
            // Wait briefly for trailing audio buffer to drain
            val drainMs = ((minBuf.toLong() * 1000L) / (sampleRate * 2L)).coerceIn(80L, 450L)
            delay(drainMs)
        } finally {
            if (activeAudioTrack === track) activeAudioTrack = null
            runCatching { track.stop() }
            runCatching { track.release() }
        }
    }

    private suspend fun speakViaAndroidTts(messageId: String, text: String, isZh: Boolean) {
        withContext(Dispatchers.Main) {
            val existing = androidTts
            if (existing != null && androidTtsReady) {
                dispatchAndroidTts(existing, messageId, text, isZh)
                return@withContext
            }
            var created: TextToSpeech? = null
            created = TextToSpeech(context) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    androidTtsReady = true
                    val engine = created ?: return@TextToSpeech
                    androidTts = engine
                    dispatchAndroidTts(engine, messageId, text, isZh)
                } else {
                    _state.value = _state.value.copy(
                        speakingMessageId = null,
                        speakingLoading = false,
                        error = "语音引擎初始化失败"
                    )
                }
            }
        }
    }

    private fun dispatchAndroidTts(tts: TextToSpeech, messageId: String, text: String, isZh: Boolean) {
        tts.language = if (isZh) Locale.SIMPLIFIED_CHINESE else Locale.US
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                _state.value = _state.value.copy(speakingLoading = false, lastEngine = "Android TTS")
            }
            override fun onDone(utteranceId: String?) {
                if (_state.value.speakingMessageId == messageId) {
                    _state.value = _state.value.copy(speakingMessageId = null, speakingLoading = false)
                }
            }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                if (_state.value.speakingMessageId == messageId) {
                    _state.value = _state.value.copy(speakingMessageId = null, speakingLoading = false)
                }
            }
        })
        _state.value = _state.value.copy(speakingLoading = false, lastEngine = "Android TTS")
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, messageId)
    }

    companion object {
        private const val MAX_RECORDING_MS = 60_000L
        private const val SYSTEM_ASR_READY_TIMEOUT_MS = 4_000L
        private const val SYSTEM_ASR_FINISH_TIMEOUT_MS = 4_000L
    }
}
