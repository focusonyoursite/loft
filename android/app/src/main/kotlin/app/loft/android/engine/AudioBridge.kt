package app.loft.android.engine

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import androidx.core.content.ContextCompat
import app.loft.android.core.LoftLog
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.log10
import kotlin.math.sqrt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Full-duplex Android audio I/O bridge for Gemini Live, ElevenLabs voice playback,
 * silent continuous AudioRecord VAD wakeword detection (zero system SpeechRecognizer chimes),
 * and direct AudioRecord utterance fallback:
 * - Capture: 16 kHz mono 16-bit PCM in 20 ms frames (320 samples / 640 bytes) with RMS VAD helpers
 * - Playback: 24 kHz mono 16-bit PCM streamed over USAGE_VOICE_COMMUNICATION AudioTrack
 * - Live ~25 fps normalized audio amplitude (`0f..1f`) for FocusMode visualizers
 *
 * Gracefully declines capture when RECORD_AUDIO permission is missing instead of crashing.
 */
class AudioBridge(
    private val context: Context? = null,
) {
    private val captureLock = Any()
    private val silentVadLock = Any()
    private val playbackLock = Any()

    private val capturing = AtomicBoolean(false)
    private val silentWakewordActive = AtomicBoolean(false)
    private val recordingUtterance = AtomicBoolean(false)
    private val stopUtteranceEarlyFlag = AtomicBoolean(false)
    private val playbackCancelled = AtomicBoolean(false)
    private val mutedFlag = AtomicBoolean(false)

    @Volatile
    private var audioRecord: AudioRecord? = null

    @Volatile
    private var utteranceRecord: AudioRecord? = null

    @Volatile
    private var captureJob: Job? = null

    @Volatile
    private var silentWakewordRecord: AudioRecord? = null

    @Volatile
    private var silentWakewordJob: Job? = null

    @Volatile
    private var audioTrack: AudioTrack? = null

    private var loudnessEnhancer: LoudnessEnhancer? = null
    private var bassBoostEffect: BassBoost? = null
    private var equalizerEffect: Equalizer? = null

    @Volatile
    var fxSettings: AudioFxSettings = AudioFxSettings()

    @Volatile
    var onCaptureAudioLevel: ((Float) -> Unit)? = null

    @Volatile
    var onPlaybackAudioLevel: ((Float) -> Unit)? = null

    @Volatile
    var echoGate: EchoGate? = null

    val isPlayingAudio: Boolean
        get() = audioTrack?.playState == AudioTrack.PLAYSTATE_PLAYING

    fun updateFxSettings(settings: AudioFxSettings) {
        val clamped = settings.clamped()
        fxSettings = clamped
        synchronized(playbackLock) {
            val track = audioTrack
            if (track != null && track.state == AudioTrack.STATE_INITIALIZED) {
                applyHardwareAudioFx(track.audioSessionId, clamped)
            }
        }
    }

    val isCapturing: Boolean
        get() = capturing.get()

    val isSilentWakewordActive: Boolean
        get() = silentWakewordActive.get()

    val isRecordingUtterance: Boolean
        get() = recordingUtterance.get()

    val isMuted: Boolean
        get() = mutedFlag.get()

    /**
     * Latches or clears the privacy hard-mute guard. Enabling mute immediately tears down
     * all active audio capture, silent VAD, utterance recording, playback, and audio FX.
     * Disabling mute unlocks future calls without auto-starting anything.
     */
    fun setMuted(muted: Boolean) {
        if (muted) {
            hardMute()
        } else {
            val wasMuted = mutedFlag.getAndSet(false)
            if (wasMuted) {
                LoftLog.debug(TAG, "AudioBridge unmuted")
            }
        }
    }

    /**
     * Idempotent hard-mute safe from any thread: latches the mute guard, cancels all capture/VAD
     * coroutines, stops and releases every AudioRecord, AudioTrack, and hardware AudioEffect,
     * and resets live audio level callbacks to 0.
     */
    fun hardMute() {
        mutedFlag.set(true)
        stopAll()
        LoftLog.debug(TAG, "AudioBridge hard-muted (all capture, playback and FX stopped)")
    }

    /**
     * Stops and releases all active capture, silent VAD, utterance recording, playback, and
     * hardware audio FX without modifying the mute latch.
     */
    fun stopAll() {
        stopCapture()
        stopPlayback()
        synchronized(playbackLock) {
            releaseHardwareAudioFx()
        }
        safeEmitLevel(onCaptureAudioLevel, 0f)
        safeEmitLevel(onPlaybackAudioLevel, 0f)
    }

    internal val isStopUtteranceEarlyRequested: Boolean
        get() = stopUtteranceEarlyFlag.get()

    /**
     * Signals an active [recordUtteranceWav] loop to finish immediately and return
     * whatever audio has been captured so far (as long as >= 100 ms of PCM was recorded).
     */
    fun stopUtteranceEarly() {
        stopUtteranceEarlyFlag.set(true)
        if (recordingUtterance.get()) {
            LoftLog.debug(TAG, "Early utterance stop requested by user")
        }
    }

    fun hasRecordPermission(): Boolean {
        val ctx = context ?: return false
        return try {
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Starts streaming 20 ms (640-byte) 16 kHz mono PCM16 chunks on [Dispatchers.IO].
     * Returns `false` safely if RECORD_AUDIO permission is missing or AudioRecord cannot initialize.
     */
    fun startCapture(
        scope: CoroutineScope,
        onChunk: (ByteArray) -> Unit,
    ): Boolean = startCapture(scope, onRms = null, onAudioLevel = null, onChunk = onChunk)

    /**
     * Starts streaming 20 ms (640-byte) 16 kHz mono PCM16 chunks on [Dispatchers.IO],
     * optionally reporting per-frame RMS energy to [onRms] for voice activity detection.
     */
    fun startCapture(
        scope: CoroutineScope,
        onRms: ((Double) -> Unit)?,
        onChunk: (ByteArray) -> Unit,
    ): Boolean = startCapture(scope, onRms = onRms, onAudioLevel = null, onChunk = onChunk)

    /**
     * Starts streaming 20 ms (640-byte) 16 kHz mono PCM16 chunks on [Dispatchers.IO],
     * optionally reporting raw RMS to [onRms] and throttled ~25 fps normalized audio level (`0f..1f`)
     * to [onAudioLevel].
     */
    @SuppressLint("MissingPermission")
    fun startCapture(
        scope: CoroutineScope,
        onRms: ((Double) -> Unit)?,
        onAudioLevel: ((Float) -> Unit)?,
        onChunk: (ByteArray) -> Unit,
    ): Boolean {
        if (mutedFlag.get()) {
            LoftLog.debug(TAG, "AudioBridge.startCapture rejected: muted")
            return false
        }
        if (context != null && !hasRecordPermission()) {
            LoftLog.warn(TAG, "Cannot start audio capture: RECORD_AUDIO permission not granted")
            return false
        }

        stopSilentWakewordLoop()

        synchronized(captureLock) {
            if (capturing.get()) {
                return true
            }

            val minBuffer = queryCaptureMinBuffer() ?: return false
            val bufferSizeBytes = maxOf(minBuffer, CAPTURE_CHUNK_BYTES * 4)
            val recorder = createAudioRecord(bufferSizeBytes) ?: return false

            try {
                recorder.startRecording()
            } catch (e: SecurityException) {
                LoftLog.warn(TAG, "Audio capture blocked by permission check: ${e.message}")
                safeReleaseRecorder(recorder)
                return false
            } catch (e: Throwable) {
                LoftLog.warn(TAG, "Failed to start AudioRecord: ${e.message}")
                safeReleaseRecorder(recorder)
                return false
            }

            audioRecord = recorder
            capturing.set(true)
            LoftLog.info(TAG, "Audio capture started (16 kHz mono PCM16, 20 ms / 640 B chunks)")

            captureJob = scope.launch(Dispatchers.IO) {
                val sampleBuffer = ShortArray(CAPTURE_CHUNK_SAMPLES)
                var lastLevelEmitMs = 0L
                try {
                    while (isActive && capturing.get() && !mutedFlag.get()) {
                        val readSamples = try {
                            recorder.read(
                                sampleBuffer,
                                0,
                                CAPTURE_CHUNK_SAMPLES,
                                AudioRecord.READ_BLOCKING,
                            )
                        } catch (e: Throwable) {
                            LoftLog.warn(TAG, "AudioRecord read interrupted: ${e.message}")
                            break
                        }

                        if (readSamples > 0) {
                            if (echoGate?.shouldDropMic() == true) continue
                            val levelListener = onAudioLevel ?: onCaptureAudioLevel
                            if (onRms != null || levelListener != null) {
                                val rms = computeRms(sampleBuffer, readSamples)
                                onRms?.invoke(rms)
                                if (levelListener != null) {
                                    val nowMs = System.currentTimeMillis()
                                    if (nowMs - lastLevelEmitMs >= AUDIO_LEVEL_INTERVAL_MS) {
                                        lastLevelEmitMs = nowMs
                                        safeEmitLevel(levelListener, normalizeRmsToLevel(rms))
                                    }
                                }
                            }
                            val chunkBytes = shortsToLittleEndianBytes(sampleBuffer, readSamples)
                            try {
                                onChunk(chunkBytes)
                            } catch (e: Throwable) {
                                LoftLog.warn(TAG, "Audio chunk consumer error: ${e.message}")
                            }
                        } else if (readSamples < 0) {
                            LoftLog.warn(TAG, "AudioRecord read returned error code: $readSamples")
                            break
                        }
                    }
                } finally {
                    capturing.set(false)
                    safeEmitLevel(onAudioLevel ?: onCaptureAudioLevel, 0f)
                    synchronized(captureLock) {
                        if (audioRecord === recorder) {
                            audioRecord = null
                        }
                        safeReleaseRecorder(recorder)
                    }
                    LoftLog.info(TAG, "Audio capture stopped")
                }
            }
            return true
        }
    }

    /**
     * Starts a continuous silent `AudioRecord` RMS VAD listener (16 kHz mono PCM16) that produces
     * **zero Android SpeechRecognizer chimes and zero blinking mic-dot restarts**.
     * Uses an adaptive noise floor + sustained speech duration check (`>= minSpeechMs`) so brief
     * clicks or taps are ignored, returning a complete RIFF/WAVE payload to [onSpeechDetected] once
     * trailing silence (`>= silenceStopMs`) closes the utterance.
     */
    @SuppressLint("MissingPermission")
    fun startSilentWakewordLoop(
        scope: CoroutineScope,
        vadThreshold: Float = DEFAULT_VAD_RMS_THRESHOLD.toFloat(),
        minSpeechMs: Long = DEFAULT_SILENT_MIN_SPEECH_MS,
        silenceStopMs: Long = DEFAULT_SILENT_STOP_MS,
        cooldownMs: Long = DEFAULT_SILENT_COOLDOWN_MS,
        onSpeechDetected: (ByteArray) -> Unit,
        onAudioLevel: ((Float) -> Unit)? = null,
    ): Boolean {
        if (mutedFlag.get()) {
            LoftLog.debug(TAG, "AudioBridge.startSilentWakewordLoop rejected: muted")
            return false
        }
        if (context != null && !hasRecordPermission()) {
            LoftLog.warn(TAG, "Cannot start silent VAD wakeword: RECORD_AUDIO permission missing")
            return false
        }

        synchronized(silentVadLock) {
            if (silentWakewordActive.get()) {
                return true
            }

            val minBuffer = queryCaptureMinBuffer() ?: return false
            val recorder = createAudioRecord(maxOf(minBuffer, CAPTURE_CHUNK_BYTES * 4)) ?: return false

            try {
                recorder.startRecording()
            } catch (e: SecurityException) {
                LoftLog.warn(TAG, "Silent VAD wakeword blocked by permission: ${e.message}")
                safeReleaseRecorder(recorder)
                return false
            } catch (e: Throwable) {
                LoftLog.warn(TAG, "Failed to start silent VAD AudioRecord: ${e.message}")
                safeReleaseRecorder(recorder)
                return false
            }

            silentWakewordRecord = recorder
            silentWakewordActive.set(true)
            LoftLog.info(
                TAG,
                "Silent VAD wakeword loop started (16 kHz mono, zero system chimes, minSpeech=${minSpeechMs}ms)",
            )

            val baseThreshold = vadThreshold.toDouble().coerceAtLeast(120.0)
            silentWakewordJob = scope.launch(Dispatchers.IO) {
                val sampleBuffer = ShortArray(CAPTURE_CHUNK_SAMPLES)
                val preRollFrames = ArrayDeque<ByteArray>(SILENT_VAD_PREROLL_FRAMES)
                val utterancePcm = ByteArrayOutputStream(CAPTURE_CHUNK_BYTES * 80)

                var noiseFloorRms = 120.0
                var inSpeech = false
                var speechMs = 0L
                var utteranceMs = 0L
                var trailingSilenceMs = 0L
                var cooldownUntilMs = 0L
                var lastLevelEmitMs = 0L

                try {
                    while (isActive && silentWakewordActive.get() && !mutedFlag.get()) {
                        val readSamples = try {
                            recorder.read(
                                sampleBuffer,
                                0,
                                CAPTURE_CHUNK_SAMPLES,
                                AudioRecord.READ_BLOCKING,
                            )
                        } catch (e: Throwable) {
                            LoftLog.warn(TAG, "Silent VAD AudioRecord read interrupted: ${e.message}")
                            break
                        }

                        if (readSamples < 0) {
                            LoftLog.warn(TAG, "Silent VAD AudioRecord read error code: $readSamples")
                            break
                        }
                        if (readSamples == 0) continue

                        val frameMs = (readSamples * 1000L) / CAPTURE_SAMPLE_RATE_HZ
                        val rms = computeRms(sampleBuffer, readSamples)
                        val nowMs = System.currentTimeMillis()

                        val levelListener = onAudioLevel ?: onCaptureAudioLevel
                        if (levelListener != null && nowMs - lastLevelEmitMs >= AUDIO_LEVEL_INTERVAL_MS) {
                            lastLevelEmitMs = nowMs
                            safeEmitLevel(levelListener, normalizeRmsToLevel(rms))
                        }

                        // Drain silently during post-utterance cooldown or echo-gate so Loft never hears itself.
                        if (nowMs < cooldownUntilMs || echoGate?.shouldDropMic(nowMs) == true) {
                            inSpeech = false
                            speechMs = 0L
                            utteranceMs = 0L
                            trailingSilenceMs = 0L
                            utterancePcm.reset()
                            preRollFrames.clear()
                            continue
                        }

                        val chunkBytes = shortsToLittleEndianBytes(sampleBuffer, readSamples)
                        val adaptiveThreshold = computeAdaptiveThreshold(
                            noiseFloorRms = noiseFloorRms,
                            baseThreshold = baseThreshold,
                        )

                        if (!inSpeech) {
                            if (preRollFrames.size >= SILENT_VAD_PREROLL_FRAMES) {
                                preRollFrames.removeFirst()
                            }
                            preRollFrames.addLast(chunkBytes)

                            if (rms >= adaptiveThreshold) {
                                inSpeech = true
                                speechMs = frameMs
                                utteranceMs = frameMs
                                trailingSilenceMs = 0L
                                utterancePcm.reset()
                                for (preFrame in preRollFrames) {
                                    utterancePcm.write(preFrame)
                                }
                                preRollFrames.clear()
                            } else {
                                noiseFloorRms = (noiseFloorRms * 0.96) + (rms * 0.04)
                            }
                        } else {
                            utterancePcm.write(chunkBytes)
                            utteranceMs += frameMs

                            if (rms >= adaptiveThreshold * 0.85) {
                                speechMs += frameMs
                                trailingSilenceMs = 0L
                            } else {
                                trailingSilenceMs += frameMs
                            }

                            val hitSilenceEnd = trailingSilenceMs >= silenceStopMs
                            val hitMaxDuration = utteranceMs >= SILENT_VAD_MAX_UTTERANCE_MS

                            if (hitSilenceEnd || hitMaxDuration) {
                                if (speechMs >= minSpeechMs) {
                                    val wavBytes = encodePcm16ToWav(
                                        pcm16LittleEndian = utterancePcm.toByteArray(),
                                        sampleRateHz = CAPTURE_SAMPLE_RATE_HZ,
                                        channels = 1,
                                    )
                                    LoftLog.info(
                                        TAG,
                                        "Silent VAD captured speech (${wavBytes.size} B WAV, speech=${speechMs}ms, floor=${noiseFloorRms.toInt()})",
                                    )
                                    cooldownUntilMs = System.currentTimeMillis() + cooldownMs.coerceAtLeast(400L)
                                    try {
                                        onSpeechDetected(wavBytes)
                                    } catch (e: Throwable) {
                                        LoftLog.warn(TAG, "Silent VAD speech consumer error: ${e.message}")
                                    }
                                } else {
                                    LoftLog.trace(
                                        TAG,
                                        "Silent VAD ignored brief transient (speech=${speechMs}ms < ${minSpeechMs}ms)",
                                    )
                                }
                                inSpeech = false
                                speechMs = 0L
                                utteranceMs = 0L
                                trailingSilenceMs = 0L
                                utterancePcm.reset()
                            }
                        }
                    }
                } finally {
                    silentWakewordActive.set(false)
                    safeEmitLevel(onAudioLevel ?: onCaptureAudioLevel, 0f)
                    synchronized(silentVadLock) {
                        if (silentWakewordRecord === recorder) {
                            silentWakewordRecord = null
                        }
                        safeReleaseRecorder(recorder)
                    }
                    LoftLog.info(TAG, "Silent VAD wakeword loop stopped")
                }
            }
            return true
        }
    }

    fun stopSilentWakewordLoop() {
        silentWakewordActive.set(false)
        synchronized(silentVadLock) {
            silentWakewordJob?.cancel()
            silentWakewordJob = null
            val recorder = silentWakewordRecord
            silentWakewordRecord = null
            if (recorder != null) {
                safeReleaseRecorder(recorder)
            }
        }
    }

    /**
     * Records a single spoken utterance directly via [AudioRecord] (16 kHz mono PCM16) using
     * RMS VAD auto-stop on trailing silence, returning a complete WAV byte array (or `null` if
     * no speech was detected or permission/hardware is unavailable).
     */
    @SuppressLint("MissingPermission")
    suspend fun recordUtteranceWav(
        maxDurationMs: Long = 7_000L,
        silenceStopMs: Long = DEFAULT_UTTERANCE_SILENCE_STOP_MS,
        minSpeechMs: Long = DEFAULT_UTTERANCE_MIN_SPEECH_MS,
        vadThreshold: Double = DEFAULT_VAD_RMS_THRESHOLD,
        onAudioLevel: ((Float) -> Unit)? = null,
    ): ByteArray? = withContext(Dispatchers.IO) {
        if (mutedFlag.get()) {
            LoftLog.debug(TAG, "AudioBridge.recordUtteranceWav rejected: muted")
            return@withContext null
        }
        stopUtteranceEarlyFlag.set(false)
        stopSilentWakewordLoop()
        if (context != null && !hasRecordPermission()) {
            LoftLog.warn(TAG, "Cannot record fallback utterance: RECORD_AUDIO permission missing")
            return@withContext null
        }

        val minBuffer = queryCaptureMinBuffer() ?: return@withContext null
        val recorder = createAudioRecord(maxOf(minBuffer, CAPTURE_CHUNK_BYTES * 4))
            ?: return@withContext null
        synchronized(captureLock) {
            if (mutedFlag.get()) {
                safeReleaseRecorder(recorder)
                return@withContext null
            }
            utteranceRecord = recorder
        }

        val pcmOut = ByteArrayOutputStream(CAPTURE_CHUNK_BYTES * 100)
        val sampleBuffer = ShortArray(CAPTURE_CHUNK_SAMPLES)
        var speechDetectedMs = 0L
        var trailingSilenceMs = 0L
        var elapsedMs = 0L
        var stoppedEarly = false
        var lastLevelEmitMs = 0L

        try {
            recorder.startRecording()
            capturing.set(true)
            recordingUtterance.set(true)
            LoftLog.info(TAG, "Direct AudioRecord utterance capture started (max=${maxDurationMs}ms)")

            val ctx = currentCoroutineContext()
            while (ctx.isActive && capturing.get() && !mutedFlag.get() && !stopUtteranceEarlyFlag.get() && elapsedMs < maxDurationMs) {
                val readSamples = try {
                    recorder.read(
                        sampleBuffer,
                        0,
                        CAPTURE_CHUNK_SAMPLES,
                        AudioRecord.READ_BLOCKING,
                    )
                } catch (e: Throwable) {
                    LoftLog.warn(TAG, "Utterance AudioRecord read interrupted: ${e.message}")
                    break
                }
                if (readSamples < 0) {
                    LoftLog.warn(TAG, "Utterance AudioRecord read error code: $readSamples")
                    break
                }
                if (readSamples == 0) continue

                val frameMs = (readSamples * 1000L) / CAPTURE_SAMPLE_RATE_HZ
                elapsedMs += frameMs

                val rms = computeRms(sampleBuffer, readSamples)
                val levelListener = onAudioLevel ?: onCaptureAudioLevel
                if (levelListener != null) {
                    val nowMs = System.currentTimeMillis()
                    if (nowMs - lastLevelEmitMs >= AUDIO_LEVEL_INTERVAL_MS) {
                        lastLevelEmitMs = nowMs
                        safeEmitLevel(levelListener, normalizeRmsToLevel(rms))
                    }
                }

                val chunkBytes = shortsToLittleEndianBytes(sampleBuffer, readSamples)
                pcmOut.write(chunkBytes)

                if (rms >= vadThreshold) {
                    speechDetectedMs += frameMs
                    trailingSilenceMs = 0L
                } else if (speechDetectedMs >= minSpeechMs) {
                    trailingSilenceMs += frameMs
                    if (trailingSilenceMs >= silenceStopMs) {
                        LoftLog.debug(
                            TAG,
                            "Utterance VAD auto-stop (speech=${speechDetectedMs}ms, total=${elapsedMs}ms)",
                        )
                        break
                    }
                }
            }
            stoppedEarly = stopUtteranceEarlyFlag.get()
        } catch (e: SecurityException) {
            LoftLog.warn(TAG, "Utterance capture blocked by permission: ${e.message}")
            return@withContext null
        } catch (e: Throwable) {
            LoftLog.warn(TAG, "Utterance capture failed: ${e.message}")
            return@withContext null
        } finally {
            stopUtteranceEarlyFlag.set(false)
            recordingUtterance.set(false)
            capturing.set(false)
            safeEmitLevel(onAudioLevel ?: onCaptureAudioLevel, 0f)
            synchronized(captureLock) {
                if (utteranceRecord === recorder) {
                    utteranceRecord = null
                }
                safeReleaseRecorder(recorder)
            }
        }

        if (mutedFlag.get()) {
            return@withContext null
        }

        if (!shouldAcceptUtterance(speechDetectedMs, minSpeechMs, elapsedMs, stoppedEarly)) {
            LoftLog.debug(
                TAG,
                "Utterance capture ended without usable audio (speech=${speechDetectedMs}ms, total=${elapsedMs}ms, early=$stoppedEarly)",
            )
            return@withContext null
        }

        val pcmBytes = pcmOut.toByteArray()
        val wavBytes = encodePcm16ToWav(pcmBytes, CAPTURE_SAMPLE_RATE_HZ, channels = 1)
        LoftLog.info(TAG, "Direct AudioRecord captured ${wavBytes.size} B WAV (${elapsedMs}ms, early=$stoppedEarly)")
        wavBytes
    }

    fun stopCapture() {
        stopUtteranceEarlyFlag.set(false)
        recordingUtterance.set(false)
        capturing.set(false)
        stopSilentWakewordLoop()
        synchronized(captureLock) {
            captureJob?.cancel()
            captureJob = null
            val recorder = audioRecord
            audioRecord = null
            if (recorder != null) {
                safeReleaseRecorder(recorder)
            }
            val activeUtterance = utteranceRecord
            utteranceRecord = null
            if (activeUtterance != null) {
                safeReleaseRecorder(activeUtterance)
            }
        }
    }

    /**
     * Streams little-endian 24 kHz mono PCM16 audio bytes (Gemini Live / ElevenLabs PCM output).
     * Returns `true` when written successfully, or `false` if playback could not be initialized.
     */
    fun playPcm24k(bytes: ByteArray): Boolean =
        playPcm24k(bytes, onAudioLevel = null, onProgress = null)

    /**
     * Streams little-endian 24 kHz mono PCM16 audio bytes in 40 ms slices while emitting live
     * ~25 fps normalized audio amplitude (`0f..1f`) and playback progress (`0f..1f`) with zero
     * extra byte-array allocations.
     */
    fun playPcm24k(
        bytes: ByteArray,
        onAudioLevel: ((Float) -> Unit)?,
        onProgress: ((Float) -> Unit)? = null,
    ): Boolean {
        if (mutedFlag.get()) {
            LoftLog.debug(TAG, "AudioBridge.playPcm24k rejected: muted")
            return false
        }
        if (bytes.isEmpty()) return true
        val activeFx = fxSettings.clamped()
        val processedBytes = AudioFxProcessor.processPcm16(
            pcm16Le = bytes,
            sampleRateHz = PLAYBACK_SAMPLE_RATE_HZ,
            settings = activeFx,
        )
        val levelListener = onAudioLevel ?: onPlaybackAudioLevel
        playbackCancelled.set(false)
        synchronized(playbackLock) {
            val track = ensureAudioTrack() ?: return false
            return try {
                if (track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                    track.play()
                }
                var offset = 0
                var lastLevelEmitMs = 0L
                val totalBytes = processedBytes.size.toFloat()
                while (offset < processedBytes.size && !playbackCancelled.get() && !mutedFlag.get()) {
                    val sliceLen = minOf(PLAYBACK_LEVEL_SLICE_BYTES, processedBytes.size - offset)
                    if (levelListener != null) {
                        val nowMs = System.currentTimeMillis()
                        if (nowMs - lastLevelEmitMs >= AUDIO_LEVEL_INTERVAL_MS) {
                            lastLevelEmitMs = nowMs
                            val rms = computeRmsFromBytesRange(processedBytes, offset, sliceLen)
                            safeEmitLevel(levelListener, normalizeRmsToLevel(rms))
                        }
                    }
                    onProgress?.invoke((offset / totalBytes).coerceIn(0f, 1f))
                    val written = track.write(
                        processedBytes,
                        offset,
                        sliceLen,
                        AudioTrack.WRITE_BLOCKING,
                    )
                    if (written <= 0) {
                        LoftLog.warn(TAG, "AudioTrack write returned $written")
                        return false
                    }
                    offset += written
                }
                if (!playbackCancelled.get()) {
                    onProgress?.invoke(1f)
                }
                true
            } catch (e: Throwable) {
                LoftLog.warn(TAG, "AudioTrack playback failed: ${e.message}")
                false
            } finally {
                if (playbackCancelled.get() || processedBytes.size > PLAYBACK_LEVEL_SLICE_BYTES * 2) {
                    safeEmitLevel(levelListener, 0f)
                }
            }
        }
    }

    fun stopPlayback() {
        playbackCancelled.set(true)
        synchronized(playbackLock) {
            val track = audioTrack
            audioTrack = null
            if (track != null) {
                safeReleaseTrack(track)
            } else {
                releaseHardwareAudioFx()
            }
        }
        safeEmitLevel(onPlaybackAudioLevel, 0f)
    }

    fun release() {
        stopCapture()
        stopPlayback()
    }

    private fun queryCaptureMinBuffer(): Int? {
        val minBuffer = try {
            AudioRecord.getMinBufferSize(
                CAPTURE_SAMPLE_RATE_HZ,
                CAPTURE_CHANNEL_CONFIG,
                CAPTURE_ENCODING,
            )
        } catch (e: Throwable) {
            LoftLog.warn(TAG, "AudioRecord.getMinBufferSize failed: ${e.message}")
            return null
        }
        if (minBuffer <= 0) {
            LoftLog.warn(TAG, "Invalid AudioRecord min buffer size: $minBuffer")
            return null
        }
        return minBuffer
    }

    @SuppressLint("MissingPermission")
    private fun createAudioRecord(bufferSizeBytes: Int): AudioRecord? {
        val format = AudioFormat.Builder()
            .setEncoding(CAPTURE_ENCODING)
            .setSampleRate(CAPTURE_SAMPLE_RATE_HZ)
            .setChannelMask(CAPTURE_CHANNEL_CONFIG)
            .build()

        val sources = intArrayOf(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            MediaRecorder.AudioSource.MIC,
        )
        for (source in sources) {
            try {
                val candidate = AudioRecord.Builder()
                    .setAudioSource(source)
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(bufferSizeBytes)
                    .build()
                if (candidate.state == AudioRecord.STATE_INITIALIZED) {
                    return candidate
                }
                safeReleaseRecorder(candidate)
            } catch (e: SecurityException) {
                LoftLog.warn(TAG, "AudioRecord creation denied (missing RECORD_AUDIO): ${e.message}")
                return null
            } catch (e: Throwable) {
                LoftLog.warn(TAG, "AudioRecord init failed for source $source: ${e.message}")
            }
        }
        return null
    }

    private fun ensureAudioTrack(): AudioTrack? {
        val existing = audioTrack
        if (existing != null && existing.state == AudioTrack.STATE_INITIALIZED) {
            return existing
        }
        if (existing != null) {
            safeReleaseTrack(existing)
            audioTrack = null
        }

        val minBuffer = try {
            AudioTrack.getMinBufferSize(
                PLAYBACK_SAMPLE_RATE_HZ,
                PLAYBACK_CHANNEL_CONFIG,
                PLAYBACK_ENCODING,
            )
        } catch (e: Throwable) {
            LoftLog.warn(TAG, "AudioTrack.getMinBufferSize failed: ${e.message}")
            return null
        }

        if (minBuffer <= 0) {
            LoftLog.warn(TAG, "Invalid AudioTrack min buffer size: $minBuffer")
            return null
        }

        val bufferSizeBytes = maxOf(minBuffer, PLAYBACK_MIN_BUFFER_BYTES)
        return try {
            val attributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val format = AudioFormat.Builder()
                .setSampleRate(PLAYBACK_SAMPLE_RATE_HZ)
                .setEncoding(PLAYBACK_ENCODING)
                .setChannelMask(PLAYBACK_CHANNEL_CONFIG)
                .build()
            val track = AudioTrack.Builder()
                .setAudioAttributes(attributes)
                .setAudioFormat(format)
                .setBufferSizeInBytes(bufferSizeBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()

            if (track.state != AudioTrack.STATE_INITIALIZED) {
                safeReleaseTrack(track)
                return null
            }
            applyHardwareAudioFx(track.audioSessionId, fxSettings.clamped())
            track.play()
            audioTrack = track
            track
        } catch (e: Throwable) {
            LoftLog.warn(TAG, "AudioTrack init failed: ${e.message}")
            null
        }
    }

    private fun applyHardwareAudioFx(sessionId: Int, settings: AudioFxSettings) {
        if (sessionId <= 0) return
        try {
            val gainMb = ((settings.volumePercent - 100) * 8).coerceIn(0, MAX_HARDWARE_LOUDNESS_MB)
            val enhancer = loudnessEnhancer ?: LoudnessEnhancer(sessionId).also { loudnessEnhancer = it }
            enhancer.setTargetGain(gainMb)
            enhancer.enabled = gainMb > 0
        } catch (t: Throwable) {
            LoftLog.trace(TAG, "Hardware LoudnessEnhancer unavailable: ${t.javaClass.simpleName}")
        }

        try {
            val strength = (settings.bassPercent * 10).coerceIn(0, 1000).toShort()
            val bass = bassBoostEffect ?: BassBoost(0, sessionId).also { bassBoostEffect = it }
            if (bass.strengthSupported) {
                bass.setStrength(strength)
            }
            bass.enabled = strength > 0
        } catch (t: Throwable) {
            LoftLog.trace(TAG, "Hardware BassBoost unavailable: ${t.javaClass.simpleName}")
        }

        try {
            val eq = equalizerEffect ?: Equalizer(0, sessionId).also { equalizerEffect = it }
            val numBands = eq.numberOfBands.toInt()
            if (numBands > 0) {
                val range = eq.bandLevelRange
                val minLevel = range[0].toInt()
                val maxLevel = range[1].toInt()
                val topBand = (numBands - 1).toShort()
                val targetMb = (settings.trebleDb * 100).coerceIn(minLevel, maxLevel).toShort()
                eq.setBandLevel(topBand, targetMb)
                eq.enabled = settings.trebleDb != 0
            }
        } catch (t: Throwable) {
            LoftLog.trace(TAG, "Hardware Equalizer unavailable: ${t.javaClass.simpleName}")
        }
    }

    private fun releaseHardwareAudioFx() {
        try {
            loudnessEnhancer?.release()
        } catch (_: Throwable) {
            // Ignore audiofx teardown errors.
        }
        loudnessEnhancer = null
        try {
            bassBoostEffect?.release()
        } catch (_: Throwable) {
            // Ignore audiofx teardown errors.
        }
        bassBoostEffect = null
        try {
            equalizerEffect?.release()
        } catch (_: Throwable) {
            // Ignore audiofx teardown errors.
        }
        equalizerEffect = null
    }

    private fun safeEmitLevel(listener: ((Float) -> Unit)?, level: Float) {
        if (listener == null) return
        try {
            listener(level.coerceIn(0f, 1f))
        } catch (_: Throwable) {
            // Visualizer callback errors must never interrupt audio threads.
        }
    }

    private fun safeReleaseRecorder(recorder: AudioRecord) {
        try {
            if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                recorder.stop()
            }
        } catch (_: Throwable) {
            // Ignore stop errors during teardown.
        }
        try {
            recorder.release()
        } catch (_: Throwable) {
            // Ignore release errors during teardown.
        }
    }

    private fun safeReleaseTrack(track: AudioTrack) {
        releaseHardwareAudioFx()
        try {
            if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                track.pause()
                track.flush()
                track.stop()
            }
        } catch (_: Throwable) {
            // Ignore stop errors during teardown.
        }
        try {
            track.release()
        } catch (_: Throwable) {
            // Ignore release errors during teardown.
        }
    }

    companion object {
        private const val TAG = "audio"

        const val CAPTURE_SAMPLE_RATE_HZ = 16_000
        const val CAPTURE_CHANNEL_CONFIG = AudioFormat.CHANNEL_IN_MONO
        const val CAPTURE_ENCODING = AudioFormat.ENCODING_PCM_16BIT
        const val CAPTURE_CHUNK_MS = 20
        const val CAPTURE_CHUNK_SAMPLES = 320
        const val CAPTURE_CHUNK_BYTES = 640

        const val PLAYBACK_SAMPLE_RATE_HZ = 24_000
        const val PLAYBACK_CHANNEL_CONFIG = AudioFormat.CHANNEL_OUT_MONO
        const val PLAYBACK_ENCODING = AudioFormat.ENCODING_PCM_16BIT
        private const val PLAYBACK_MIN_BUFFER_BYTES = 4_800
        private const val MAX_HARDWARE_LOUDNESS_MB = 1_200
        // 40 ms of 24 kHz mono 16-bit PCM = 960 samples = 1920 bytes (~25 fps level updates).
        private const val PLAYBACK_LEVEL_SLICE_BYTES = 1_920

        const val AUDIO_LEVEL_INTERVAL_MS = 40L
        const val DEFAULT_VAD_RMS_THRESHOLD = 450.0
        const val DEFAULT_SILENT_MIN_SPEECH_MS = 240L
        const val DEFAULT_SILENT_STOP_MS = 650L
        const val DEFAULT_SILENT_COOLDOWN_MS = 1_200L
        const val DEFAULT_UTTERANCE_SILENCE_STOP_MS = 650L
        const val DEFAULT_UTTERANCE_MIN_SPEECH_MS = 180L
        const val WAV_HEADER_BYTES = 44
        const val MIN_EARLY_STOP_PCM_MS = 100L

        private const val SILENT_VAD_PREROLL_FRAMES = 15 // 300 ms pre-roll
        private const val SILENT_VAD_MAX_UTTERANCE_MS = 9_000L

        /**
         * Pure JVM decision helper: normal VAD auto-stop requires `speechDetectedMs >= minSpeechMs`,
         * whereas an explicit early stop (2nd Mic tap) accepts any capture >= 100 ms so the user
         * never has to wait 7 seconds to send a short utterance.
         */
        fun shouldAcceptUtterance(
            speechDetectedMs: Long,
            minSpeechMs: Long,
            totalElapsedMs: Long,
            stoppedEarly: Boolean,
        ): Boolean {
            return if (stoppedEarly) {
                totalElapsedMs >= MIN_EARLY_STOP_PCM_MS
            } else {
                speechDetectedMs >= minSpeechMs
            }
        }

        /**
         * Maps 16-bit PCM RMS (`0..32768`) onto a smooth perceptual `0f..1f` amplitude curve
         * so quiet ambient noise stays near `0f..0.12f` and normal speech spans `0.25f..0.95f`.
         */
        fun normalizeRmsToLevel(rms: Double): Float {
            if (!rms.isFinite() || rms <= 0.0) return 0f
            val clamped = rms.coerceIn(1.0, 32_768.0)
            val db = 20.0 * log10(clamped / 32_768.0)
            val normalized = (db - (-52.0)) / (-8.0 - (-52.0))
            return normalized.coerceIn(0.0, 1.0).toFloat()
        }

        /**
         * Computes an adaptive VAD RMS threshold above the ambient noise floor so brief clicks
         * or room hum do not false-trigger silent continuous VAD capture.
         */
        fun computeAdaptiveThreshold(
            noiseFloorRms: Double,
            baseThreshold: Double = DEFAULT_VAD_RMS_THRESHOLD,
            marginMultiplier: Double = 2.6,
            minMarginAboveFloor: Double = 220.0,
        ): Double {
            val safeFloor = if (noiseFloorRms.isFinite() && noiseFloorRms > 0.0) noiseFloorRms else 0.0
            val safeBase = if (baseThreshold.isFinite() && baseThreshold > 0.0) {
                baseThreshold
            } else {
                DEFAULT_VAD_RMS_THRESHOLD
            }
            val adaptive = maxOf(safeFloor * marginMultiplier, safeFloor + minMarginAboveFloor)
            return maxOf(safeBase, adaptive).coerceAtMost(6_000.0)
        }

        /**
         * Pure JVM RMS energy helper for 16-bit PCM voice activity detection (VAD).
         * Returns `0.0` for empty buffers or silence, and handles `Short.MIN_VALUE` without overflow.
         */
        fun computeRms(pcm16: ShortArray): Double = computeRms(pcm16, pcm16.size)

        fun computeRms(pcm16: ShortArray, count: Int): Double {
            val safeCount = count.coerceIn(0, pcm16.size)
            if (safeCount == 0) return 0.0
            var sumSquares = 0.0
            for (i in 0 until safeCount) {
                val value = pcm16[i].toDouble()
                sumSquares += value * value
            }
            return sqrt(sumSquares / safeCount)
        }

        /**
         * Pure JVM RMS energy helper operating directly on little-endian 16-bit PCM byte frames.
         */
        fun computeRmsFromBytes(
            pcm16LittleEndian: ByteArray,
            length: Int = pcm16LittleEndian.size,
        ): Double = computeRmsFromBytesRange(pcm16LittleEndian, 0, length)

        fun computeRmsFromBytesRange(
            pcm16LittleEndian: ByteArray,
            offset: Int,
            length: Int,
        ): Double {
            val start = offset.coerceIn(0, pcm16LittleEndian.size)
            val usableBytes = length.coerceIn(0, pcm16LittleEndian.size - start)
            val sampleCount = usableBytes / 2
            if (sampleCount == 0) return 0.0
            var sumSquares = 0.0
            var i = start
            val end = start + sampleCount * 2
            while (i + 1 < end) {
                val low = pcm16LittleEndian[i].toInt() and 0xFF
                val high = pcm16LittleEndian[i + 1].toInt() shl 8
                val sample = (low or high).toShort().toDouble()
                sumSquares += sample * sample
                i += 2
            }
            return sqrt(sumSquares / sampleCount)
        }

        fun isSpeech(
            pcm16: ShortArray,
            threshold: Double = DEFAULT_VAD_RMS_THRESHOLD,
        ): Boolean = computeRms(pcm16) >= threshold

        /**
         * Wraps raw little-endian 16-bit PCM bytes in a standard 44-byte RIFF/WAVE header.
         */
        fun encodePcm16ToWav(
            pcm16LittleEndian: ByteArray,
            sampleRateHz: Int = CAPTURE_SAMPLE_RATE_HZ,
            channels: Int = 1,
        ): ByteArray {
            val safeChannels = channels.coerceIn(1, 2)
            val safeRate = sampleRateHz.coerceAtLeast(8_000)
            val bitsPerSample = 16
            val byteRate = safeRate * safeChannels * (bitsPerSample / 8)
            val blockAlign = safeChannels * (bitsPerSample / 8)
            val dataSize = pcm16LittleEndian.size
            val chunkSize = 36 + dataSize

            val out = ByteArray(WAV_HEADER_BYTES + dataSize)
            out[0] = 'R'.code.toByte()
            out[1] = 'I'.code.toByte()
            out[2] = 'F'.code.toByte()
            out[3] = 'F'.code.toByte()
            writeIntLe(out, 4, chunkSize)
            out[8] = 'W'.code.toByte()
            out[9] = 'A'.code.toByte()
            out[10] = 'V'.code.toByte()
            out[11] = 'E'.code.toByte()
            out[12] = 'f'.code.toByte()
            out[13] = 'm'.code.toByte()
            out[14] = 't'.code.toByte()
            out[15] = ' '.code.toByte()
            writeIntLe(out, 16, 16)
            writeShortLe(out, 20, 1)
            writeShortLe(out, 22, safeChannels)
            writeIntLe(out, 24, safeRate)
            writeIntLe(out, 28, byteRate)
            writeShortLe(out, 32, blockAlign)
            writeShortLe(out, 34, bitsPerSample)
            out[36] = 'd'.code.toByte()
            out[37] = 'a'.code.toByte()
            out[38] = 't'.code.toByte()
            out[39] = 'a'.code.toByte()
            writeIntLe(out, 40, dataSize)
            pcm16LittleEndian.copyInto(out, destinationOffset = WAV_HEADER_BYTES)
            return out
        }

        fun shortsToLittleEndianBytes(
            samples: ShortArray,
            count: Int = samples.size,
        ): ByteArray {
            val safeCount = count.coerceIn(0, samples.size)
            val out = ByteArray(safeCount * 2)
            for (i in 0 until safeCount) {
                val value = samples[i].toInt()
                out[i * 2] = (value and 0xFF).toByte()
                out[i * 2 + 1] = ((value ushr 8) and 0xFF).toByte()
            }
            return out
        }

        fun littleEndianBytesToShorts(
            bytes: ByteArray,
            length: Int = bytes.size,
        ): ShortArray {
            val usableBytes = length.coerceIn(0, bytes.size)
            val sampleCount = usableBytes / 2
            val out = ShortArray(sampleCount)
            for (i in 0 until sampleCount) {
                val low = bytes[i * 2].toInt() and 0xFF
                val high = bytes[i * 2 + 1].toInt() shl 8
                out[i] = (low or high).toShort()
            }
            return out
        }

        private fun writeIntLe(buf: ByteArray, offset: Int, value: Int) {
            buf[offset] = (value and 0xFF).toByte()
            buf[offset + 1] = ((value ushr 8) and 0xFF).toByte()
            buf[offset + 2] = ((value ushr 16) and 0xFF).toByte()
            buf[offset + 3] = ((value ushr 24) and 0xFF).toByte()
        }

        private fun writeShortLe(buf: ByteArray, offset: Int, value: Int) {
            buf[offset] = (value and 0xFF).toByte()
            buf[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        }
    }
}
