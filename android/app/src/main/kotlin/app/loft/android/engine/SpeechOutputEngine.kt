package app.loft.android.engine

import android.content.Context
import android.media.AudioAttributes
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import app.loft.android.core.LoftLog
import app.loft.android.core.LoftPrefs
import app.loft.android.core.NetworkGate
import app.loft.android.core.NetworkMode
import app.loft.android.core.SecretStore
import app.loft.android.providers.ElevenLabsTtsClient
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Pure JVM routing outcome for [SpeechOutputEngine].
 */
enum class TtsRouteAction {
    SKIP_OFF,
    SKIP_TRIVIAL_OR_EMPTY,
    USE_ANDROID_TTS,
    USE_ELEVENLABS,
    BLOCKED_NETWORK,
    BLOCKED_MISSING_KEY,
}

/**
 * Spoken feedback engine supporting:
 * - `"off"`: silent no-op
 * - `"android"`: lazy on-device Android [TextToSpeech] (Dutch-first with safe system-locale fallback
 *   and real API 26+ `UtteranceProgressListener.onRangeStart` word-sync callbacks for FocusMode)
 * - `"elevenlabs"`: BYOK [ElevenLabsTtsClient] strictly gated by [NetworkGate] with live 25 fps
 *   amplitude and word-progress forwarding via [AudioBridge.playPcm24k] (never silently falls back)
 */
class SpeechOutputEngine(
    private val context: Context,
    private val secretStore: SecretStore,
    private val elevenLabsClient: ElevenLabsTtsClient = ElevenLabsTtsClient(),
) {
    private val appContext: Context = context.applicationContext ?: context
    private val audioBridge = AudioBridge(appContext)
    private val ttsLock = Any()
    private val released = AtomicBoolean(false)
    private val speaking = AtomicBoolean(false)
    private val mutedFlag = AtomicBoolean(false)

    val isMuted: Boolean
        get() = mutedFlag.get()

    @Volatile
    var echoGate: EchoGate? = null

    @Volatile
    var replyLanguage: ReplyLanguage = ReplyLanguage.DEFAULT

    /**
     * Latches or clears the privacy hard-mute guard across Android TTS and the internal ElevenLabs
     * AudioBridge. Enabling mute immediately stops all playback and releases hardware audio FX.
     */
    fun setMuted(muted: Boolean) {
        if (muted) {
            hardMute()
        } else {
            val wasMuted = mutedFlag.getAndSet(false)
            audioBridge.setMuted(false)
            if (wasMuted) {
                LoftLog.debug(TAG, "SpeechOutputEngine unmuted")
            }
        }
    }

    /**
     * Idempotent hard-mute safe from any thread: latches mute, stops Android TTS, stops and
     * releases ElevenLabs AudioTrack + FX, and zeroes live speaking/audio callbacks.
     */
    fun hardMute() {
        mutedFlag.set(true)
        stopAll()
        audioBridge.hardMute()
        LoftLog.debug(TAG, "SpeechOutputEngine hard-muted")
    }

    /**
     * Stops active Android TTS and ElevenLabs AudioBridge playback without latching mute.
     */
    fun stopAll() {
        stop()
        try {
            audioBridge.stopAll()
        } catch (_: Throwable) {
            // Ignore AudioBridge teardown errors.
        }
    }

    @Volatile
    private var textToSpeech: TextToSpeech? = null

    @Volatile
    private var ttsReady: CompletableDeferred<Boolean>? = null

    @Volatile
    private var activeSpokenText: String = ""

    /** Optional user-configured ElevenLabs Voice ID (blank falls back to default voice). */
    @Volatile
    var elevenLabsVoiceId: String = ""

    /** Active playback audio FX settings forwarded to ElevenLabs AudioBridge & Android TTS. */
    @Volatile
    var fxSettings: AudioFxSettings = AudioFxSettings()

    /** Called with `(isSpeaking, spokenText)` whenever speech starts or stops. */
    @Volatile
    var onSpeakingStateChanged: ((Boolean, String) -> Unit)? = null

    /** Called at ~25 fps with normalized voice amplitude (`0f..1f`) for FocusMode visualizers. */
    @Volatile
    var onAudioLevel: ((Float) -> Unit)? = null

    /** Called with `(startCharIndex, endCharIndex)` for real-time FocusMode karaoke highlighting. */
    @Volatile
    var onWordRange: ((Int, Int) -> Unit)? = null

    fun updateFxSettings(settings: AudioFxSettings) {
        val clamped = settings.clamped()
        fxSettings = clamped
        audioBridge.updateFxSettings(clamped)
    }

    suspend fun speak(
        text: String,
        engine: String,
        networkMode: NetworkMode,
    ) {
        if (released.get()) return
        if (mutedFlag.get()) {
            LoftLog.debug(TAG, "SpeechOutputEngine.speak rejected: muted")
            return
        }
        val normalizedEngine = LoftPrefs.normalizeTtsEngine(engine)
        val cleanText = prepareSpokenText(text)
        val elevenLabsKey = if (normalizedEngine == LoftPrefs.TTS_ELEVENLABS) {
            secretStore.readKey(ELEVENLABS_PROVIDER_KEY)?.trim().orEmpty()
        } else {
            ""
        }

        when (resolveRoute(cleanText, normalizedEngine, networkMode, elevenLabsKey.isNotEmpty(), muted = mutedFlag.get())) {
            TtsRouteAction.SKIP_OFF,
            TtsRouteAction.SKIP_TRIVIAL_OR_EMPTY,
            -> return

            TtsRouteAction.BLOCKED_NETWORK -> {
                LoftLog.warn(
                    TAG,
                    "ElevenLabs TTS blocked by NetworkGate in ${networkMode.name}; speech skipped without silent fallback",
                )
                return
            }

            TtsRouteAction.BLOCKED_MISSING_KEY -> {
                LoftLog.warn(TAG, "ElevenLabs TTS skipped: no '$ELEVENLABS_PROVIDER_KEY' key stored in KeyVault")
                return
            }

            TtsRouteAction.USE_ANDROID_TTS -> {
                stop()
                echoGate?.setSpeaking(true)
                try {
                    speakWithAndroidTts(cleanText)
                } finally {
                    echoGate?.setSpeaking(false)
                }
            }

            TtsRouteAction.USE_ELEVENLABS -> {
                stop()
                echoGate?.setSpeaking(true)
                try {
                    speakWithElevenLabs(
                        text = cleanText,
                        apiKey = elevenLabsKey,
                        networkMode = networkMode,
                    )
                } finally {
                    echoGate?.setSpeaking(false)
                }
            }
        }
    }

    fun stop() {
        val wasSpeaking = speaking.getAndSet(false)
        echoGate?.markSpeechEnded()
        activeSpokenText = ""
        try {
            textToSpeech?.stop()
        } catch (_: Throwable) {
            // Ignore TTS teardown errors.
        }
        try {
            audioBridge.stopPlayback()
        } catch (_: Throwable) {
            // Ignore AudioTrack stop errors.
        }
        emitAudioLevel(0f)
        if (wasSpeaking) {
            emitSpeakingState(false, "")
        }
    }

    fun release() {
        if (!released.compareAndSet(false, true)) return
        stop()
        onSpeakingStateChanged = null
        onAudioLevel = null
        onWordRange = null
        synchronized(ttsLock) {
            ttsReady?.complete(false)
            ttsReady = null
            val tts = textToSpeech
            textToSpeech = null
            try {
                tts?.setOnUtteranceProgressListener(null)
                tts?.shutdown()
            } catch (_: Throwable) {
                // Ignore TTS shutdown errors.
            }
        }
        try {
            audioBridge.release()
        } catch (_: Throwable) {
            // Ignore AudioBridge release errors.
        }
    }

    private suspend fun speakWithAndroidTts(text: String) {
        val ready = ensureAndroidTtsReady()
        if (!ready || released.get() || mutedFlag.get()) return
        val tts = textToSpeech ?: return
        try {
            activeSpokenText = text
            val utteranceId = "loft-tts-${UUID.randomUUID()}"
            val params = Bundle().apply {
                val ttsVolume = (fxSettings.clamped().volumePercent / 100f).coerceIn(0.25f, 1.0f)
                putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, ttsVolume)
            }
            val result = tts.speak(text, TextToSpeech.QUEUE_FLUSH, params, utteranceId)
            if (result == TextToSpeech.ERROR) {
                activeSpokenText = ""
                LoftLog.warn(TAG, "Android TextToSpeech.speak returned ERROR")
            } else {
                LoftLog.debug(TAG, "Android TTS speaking (${text.length} chars)")
            }
        } catch (t: Throwable) {
            activeSpokenText = ""
            LoftLog.warn(TAG, "Android TTS speak failed: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    private suspend fun ensureAndroidTtsReady(): Boolean {
        if (released.get()) return false
        val deferred = synchronized(ttsLock) {
            val existing = ttsReady
            if (existing != null) {
                existing
            } else {
                val createdDeferred = CompletableDeferred<Boolean>()
                ttsReady = createdDeferred
                try {
                    var instance: TextToSpeech? = null
                    instance = TextToSpeech(appContext) { status ->
                        val ok = status == TextToSpeech.SUCCESS && !released.get()
                        if (ok) {
                            instance?.let { configureAndroidTts(it) }
                        } else {
                            LoftLog.warn(TAG, "Android TextToSpeech initialization failed (status=$status)")
                        }
                        createdDeferred.complete(ok)
                    }
                    textToSpeech = instance
                } catch (t: Throwable) {
                    LoftLog.warn(TAG, "Android TextToSpeech unavailable: ${t.javaClass.simpleName}")
                    createdDeferred.complete(false)
                }
                createdDeferred
            }
        }
        return withTimeoutOrNull(TTS_INIT_TIMEOUT_MS) { deferred.await() } ?: false
    }

    private fun configureAndroidTts(tts: TextToSpeech) {
        try {
            val preferredTag = replyLanguage.localeTag
            val preferred = preferredTag?.let { Locale.forLanguageTag(it) }
            val dutch = Locale.forLanguageTag("nl-NL")
            val chosenLocale = when {
                preferred != null && tts.isLanguageAvailable(preferred) >= TextToSpeech.LANG_AVAILABLE -> preferred
                tts.isLanguageAvailable(dutch) >= TextToSpeech.LANG_AVAILABLE -> dutch
                else -> Locale.getDefault()
            }
            tts.language = chosenLocale
            tts.setSpeechRate(ANDROID_SPEECH_RATE)
            tts.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            tts.setOnUtteranceProgressListener(
                object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        speaking.set(true)
                        emitSpeakingState(true, activeSpokenText)
                        emitAudioLevel(0.42f)
                    }

                    override fun onRangeStart(utteranceId: String?, start: Int, end: Int, frame: Int) {
                        if (start >= 0 && end >= start) {
                            emitWordRange(start, end)
                            // Gentle speech-cadence pulse for Android TTS where raw PCM isn't exposed.
                            val wordLen = (end - start).coerceIn(1, 14)
                            val pulse = (0.38f + (wordLen / 28f)).coerceIn(0.35f, 0.86f)
                            emitAudioLevel(pulse)
                        }
                    }

                    override fun onDone(utteranceId: String?) {
                        speaking.set(false)
                        activeSpokenText = ""
                        emitAudioLevel(0f)
                        emitSpeakingState(false, "")
                    }

                    @Deprecated("Deprecated in Android API")
                    override fun onError(utteranceId: String?) {
                        speaking.set(false)
                        activeSpokenText = ""
                        emitAudioLevel(0f)
                        emitSpeakingState(false, "")
                    }

                    override fun onError(utteranceId: String?, errorCode: Int) {
                        speaking.set(false)
                        activeSpokenText = ""
                        emitAudioLevel(0f)
                        emitSpeakingState(false, "")
                    }

                    override fun onStop(utteranceId: String?, interrupted: Boolean) {
                        speaking.set(false)
                        activeSpokenText = ""
                        emitAudioLevel(0f)
                        emitSpeakingState(false, "")
                    }
                },
            )
            LoftLog.debug(TAG, "Android TTS initialized (locale=${chosenLocale.toLanguageTag()})")
        } catch (t: Throwable) {
            LoftLog.warn(TAG, "Android TTS configuration warning: ${t.message}")
        }
    }

    private suspend fun speakWithElevenLabs(
        text: String,
        apiKey: String,
        networkMode: NetworkMode,
    ) {
        if (released.get() || mutedFlag.get()) return
        try {
            val resolvedVoiceId = resolveVoiceId(elevenLabsVoiceId)
            audioBridge.updateFxSettings(fxSettings)
            val audio = elevenLabsClient.synthesize(
                apiKey = apiKey,
                voiceId = resolvedVoiceId,
                text = text,
                networkMode = networkMode,
                model = ElevenLabsTtsClient.DEFAULT_MODEL,
                outputFormat = ElevenLabsTtsClient.DEFAULT_OUTPUT_FORMAT,
                allowElevenLabs = true,
            )
            if (released.get() || mutedFlag.get()) return
            LoftLog.debug(
                TAG,
                "ElevenLabs synthesized ${audio.audioBytes.size} B (${audio.modelUsed}, ${audio.durationMs}ms)",
            )
            val wordSpans = extractWordSpans(text)
            var lastSpanIndex = -1
            activeSpokenText = text
            speaking.set(true)
            emitSpeakingState(true, text)
            try {
                withContext(Dispatchers.IO) {
                    audioBridge.playPcm24k(
                        bytes = audio.audioBytes,
                        onAudioLevel = { level -> emitAudioLevel(level) },
                        onProgress = { progress ->
                            if (wordSpans.isNotEmpty()) {
                                val idx = ((progress * wordSpans.size).toInt()).coerceIn(0, wordSpans.lastIndex)
                                if (idx != lastSpanIndex) {
                                    lastSpanIndex = idx
                                    val span = wordSpans[idx]
                                    emitWordRange(span.first, span.last + 1)
                                }
                            }
                        },
                    )
                }
            } finally {
                speaking.set(false)
                activeSpokenText = ""
                emitAudioLevel(0f)
                emitSpeakingState(false, "")
            }
        } catch (se: SecurityException) {
            LoftLog.warn(TAG, "ElevenLabs TTS blocked: ${LoftLog.sanitize(se.message.orEmpty())}")
        } catch (t: Throwable) {
            LoftLog.warn(
                TAG,
                "ElevenLabs TTS failed (no silent fallback): ${t.javaClass.simpleName}: ${LoftLog.sanitize(t.message.orEmpty())}",
            )
        }
    }

    private fun emitSpeakingState(isSpeaking: Boolean, text: String) {
        try {
            onSpeakingStateChanged?.invoke(isSpeaking, text)
        } catch (_: Throwable) {
            // Listener exceptions must never break speech output.
        }
    }

    private fun emitAudioLevel(level: Float) {
        try {
            onAudioLevel?.invoke(level.coerceIn(0f, 1f))
        } catch (_: Throwable) {
            // Listener exceptions must never break speech output.
        }
    }

    private fun emitWordRange(start: Int, end: Int) {
        try {
            onWordRange?.invoke(start, end)
        } catch (_: Throwable) {
            // Listener exceptions must never break speech output.
        }
    }

    companion object {
        private const val TAG = "tts"
        private const val ELEVENLABS_PROVIDER_KEY = "elevenlabs"
        private const val TTS_INIT_TIMEOUT_MS = 2_500L
        private const val ANDROID_SPEECH_RATE = 1.04f
        const val MAX_SPOKEN_CHARS = 360
        const val DEFAULT_ELEVENLABS_VOICE_ID = "EXAVITQu4vr4xnSDxMaL"

        private val WORD_SPAN_REGEX = Regex("""\S+""")

        fun resolveVoiceId(customVoiceId: String?): String {
            return LoftPrefs.normalizeElevenLabsVoiceId(customVoiceId).ifEmpty {
                DEFAULT_ELEVENLABS_VOICE_ID
            }
        }

        internal fun extractWordSpans(text: String): List<IntRange> {
            return WORD_SPAN_REGEX.findAll(text).map { it.range }.toList()
        }

        /**
         * Sanitizes, strips markdown/URLs, and trims spoken feedback to a concise utterance.
         */
        fun prepareSpokenText(raw: String): String {
            val cleaned = ElevenLabsTtsClient.cleanForSpeech(LoftLog.sanitize(raw))
            if (cleaned.length <= MAX_SPOKEN_CHARS) return cleaned
            return cleaned.substring(0, MAX_SPOKEN_CHARS).trimEnd()
        }

        /**
         * Pure JVM routing policy verifying engine selection, trivial-status suppression,
         * `NetworkGate` compliance (`allowElevenLabs = true`), and key presence before any I/O.
         */
        fun resolveRoute(
            text: String,
            engine: String,
            networkMode: NetworkMode,
            hasElevenLabsKey: Boolean,
            muted: Boolean = false,
        ): TtsRouteAction {
            if (muted) {
                return TtsRouteAction.SKIP_OFF
            }
            val normalized = LoftPrefs.normalizeTtsEngine(engine)
            if (normalized == LoftPrefs.TTS_OFF) {
                return TtsRouteAction.SKIP_OFF
            }
            if (!ElevenLabsTtsClient.shouldSpeak(text)) {
                return TtsRouteAction.SKIP_TRIVIAL_OR_EMPTY
            }
            if (normalized == LoftPrefs.TTS_ANDROID) {
                return TtsRouteAction.USE_ANDROID_TTS
            }

            val probeUrl = ElevenLabsTtsClient.buildSynthesizeUrl(DEFAULT_ELEVENLABS_VOICE_ID)
            val decision = NetworkGate.evaluate(probeUrl, networkMode, allowElevenLabs = true)
            if (!decision.allowed) {
                return TtsRouteAction.BLOCKED_NETWORK
            }
            if (!hasElevenLabsKey) {
                return TtsRouteAction.BLOCKED_MISSING_KEY
            }
            return TtsRouteAction.USE_ELEVENLABS
        }
    }
}
