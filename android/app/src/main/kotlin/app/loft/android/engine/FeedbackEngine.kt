package app.loft.android.engine

import android.content.Context
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import app.loft.android.core.LoftLog
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Tactile and optional sonic feedback events for Loft's S5 (Sonic Earcons) & S6 (Haptic Rhythm) grammar.
 */
enum class FeedbackKind {
    WAKE,
    DONE,
    APPROVAL,
    ERROR,
    UNDO,
}

/**
 * Delivers Braun / Teenage-Engineering-inspired tactile haptics (default ON) and optional
 * ultra-subtle synthesized sonic earcons (opt-in, default OFF) without ever crashing when
 * vibration hardware or audio output is unavailable.
 */
class FeedbackEngine(
    private val context: Context,
    private val audioBridge: AudioBridge? = null,
) {
    private val appContext: Context = context.applicationContext ?: context
    private val released = AtomicBoolean(false)
    private val earconExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "loft-earcon").apply { isDaemon = true }
    }

    @Volatile
    private var ownedEarconBridge: AudioBridge? = null

    fun trigger(
        kind: FeedbackKind,
        earconsEnabled: Boolean,
        hapticsEnabled: Boolean,
    ) {
        if (released.get()) return
        if (hapticsEnabled) {
            playHaptic(kind)
        }
        if (earconsEnabled) {
            playEarcon(kind)
        }
    }

    fun playHaptic(kind: FeedbackKind) {
        if (released.get()) return
        try {
            val vibrator = resolveVibrator() ?: return
            if (!vibrator.hasVibrator()) return
            val pattern = hapticPatternFor(kind)
            val effect = if (vibrator.hasAmplitudeControl()) {
                VibrationEffect.createWaveform(pattern.timings, pattern.amplitudes, -1)
            } else {
                VibrationEffect.createWaveform(pattern.timings, -1)
            }
            vibrator.vibrate(effect)
        } catch (t: Throwable) {
            LoftLog.trace(TAG, "Haptic skipped (${kind.name}): ${t.javaClass.simpleName}")
        }
    }

    private fun playEarcon(kind: FeedbackKind) {
        if (released.get()) return
        val pcm = generateEarconPcm16(kind, AudioBridge.PLAYBACK_SAMPLE_RATE_HZ)
        if (pcm.isEmpty()) return
        try {
            earconExecutor.execute {
                if (released.get()) return@execute
                try {
                    val targetBridge = audioBridge ?: getOrCreateOwnedEarconBridge()
                    targetBridge.playPcm24k(pcm)
                } catch (t: Throwable) {
                    LoftLog.trace(TAG, "Earcon playback skipped (${kind.name}): ${t.javaClass.simpleName}")
                }
            }
        } catch (_: Throwable) {
            // Ignore rejected execution during shutdown.
        }
    }

    fun release() {
        if (!released.compareAndSet(false, true)) return
        try {
            earconExecutor.shutdownNow()
        } catch (_: Throwable) {
            // Ignore executor teardown errors.
        }
        val owned = ownedEarconBridge
        ownedEarconBridge = null
        try {
            owned?.release()
        } catch (_: Throwable) {
            // Ignore bridge teardown errors.
        }
    }

    private fun getOrCreateOwnedEarconBridge(): AudioBridge {
        ownedEarconBridge?.let { return it }
        return synchronized(this) {
            ownedEarconBridge ?: AudioBridge(appContext).apply {
                updateFxSettings(
                    AudioFxSettings(
                        volumePercent = 100,
                        bassPercent = 0,
                        trebleDb = 0,
                        reverbPreset = AudioFxSettings.REVERB_OFF,
                    ),
                )
            }.also { ownedEarconBridge = it }
        }
    }

    private fun resolveVibrator(): Vibrator? {
        return try {
            val manager = appContext.getSystemService(VibratorManager::class.java)
            manager?.defaultVibrator
        } catch (_: Throwable) {
            null
        }
    }

    private data class HapticPattern(
        val timings: LongArray,
        val amplitudes: IntArray,
    )

    private fun hapticPatternFor(kind: FeedbackKind): HapticPattern = when (kind) {
        FeedbackKind.WAKE -> HapticPattern(
            timings = longArrayOf(0L, 14L, 34L, 18L),
            amplitudes = intArrayOf(0, 72, 0, 118),
        )

        FeedbackKind.DONE -> HapticPattern(
            timings = longArrayOf(0L, 16L),
            amplitudes = intArrayOf(0, 128),
        )

        FeedbackKind.APPROVAL -> HapticPattern(
            timings = longArrayOf(0L, 28L, 48L, 36L),
            amplitudes = intArrayOf(0, 170, 0, 210),
        )

        FeedbackKind.ERROR -> HapticPattern(
            timings = longArrayOf(0L, 22L, 32L, 22L, 32L, 28L),
            amplitudes = intArrayOf(0, 150, 0, 150, 0, 185),
        )

        FeedbackKind.UNDO -> HapticPattern(
            timings = longArrayOf(0L, 14L, 24L, 12L),
            amplitudes = intArrayOf(0, 115, 0, 68),
        )
    }

    companion object {
        private const val TAG = "feedback"
        private const val MAX_INT16 = 32_767.0

        /**
         * Pure-JVM synthesizer for ultra-subtle Braun / Teenage-Engineering-style tactile earcons
         * (18–50 ms duration, smooth raised-cosine envelope fading cleanly to zero at both ends,
         * gentle bounded amplitude so earcons are never jarring).
         */
        fun generateEarconPcm16(
            kind: FeedbackKind,
            sampleRateHz: Int = 24_000,
        ): ByteArray {
            val sr = sampleRateHz.coerceAtLeast(8_000)
            return when (kind) {
                FeedbackKind.WAKE -> synthesizeGlide(
                    sampleRateHz = sr,
                    durationMs = 38,
                    startFreqHz = 587.0,
                    endFreqHz = 880.0,
                    amplitude = 0.17,
                    harmonicMix = 0.18,
                )

                FeedbackKind.DONE -> synthesizeGlide(
                    sampleRateHz = sr,
                    durationMs = 24,
                    startFreqHz = 784.0,
                    endFreqHz = 820.0,
                    amplitude = 0.16,
                    harmonicMix = 0.22,
                )

                FeedbackKind.APPROVAL -> synthesizeTwoPulse(
                    sampleRateHz = sr,
                    pulseMs = 20,
                    gapMs = 8,
                    firstFreqHz = 523.25,
                    secondFreqHz = 659.25,
                    amplitude = 0.19,
                )

                FeedbackKind.ERROR -> synthesizeGlide(
                    sampleRateHz = sr,
                    durationMs = 44,
                    startFreqHz = 440.0,
                    endFreqHz = 311.13,
                    amplitude = 0.18,
                    harmonicMix = 0.12,
                )

                FeedbackKind.UNDO -> synthesizeGlide(
                    sampleRateHz = sr,
                    durationMs = 30,
                    startFreqHz = 740.0,
                    endFreqHz = 523.25,
                    amplitude = 0.15,
                    harmonicMix = 0.14,
                )
            }
        }

        private fun synthesizeGlide(
            sampleRateHz: Int,
            durationMs: Int,
            startFreqHz: Double,
            endFreqHz: Double,
            amplitude: Double,
            harmonicMix: Double,
        ): ByteArray {
            val count = ((sampleRateHz.toLong() * durationMs) / 1000L).toInt().coerceAtLeast(32)
            val out = ByteArray(count * 2)
            var phase = 0.0
            val denom = (count - 1).coerceAtLeast(1).toDouble()

            for (i in 0 until count) {
                val t = i / denom
                val freq = startFreqHz + (endFreqHz - startFreqHz) * t
                phase += (2.0 * PI * freq) / sampleRateHz
                // Smooth raised-cosine (Hanning) window guarantees 0.0 at start & end (zero DC click).
                val env = 0.5 * (1.0 - cos(2.0 * PI * t))
                val wave = sin(phase) + harmonicMix * sin(phase * 2.0)
                val normalized = (wave / (1.0 + harmonicMix)) * amplitude * env
                val sample = (normalized * MAX_INT16).roundToInt().coerceIn(-32_767, 32_767)
                out[i * 2] = (sample and 0xFF).toByte()
                out[i * 2 + 1] = ((sample ushr 8) and 0xFF).toByte()
            }
            return out
        }

        private fun synthesizeTwoPulse(
            sampleRateHz: Int,
            pulseMs: Int,
            gapMs: Int,
            firstFreqHz: Double,
            secondFreqHz: Double,
            amplitude: Double,
        ): ByteArray {
            val first = synthesizeGlide(
                sampleRateHz = sampleRateHz,
                durationMs = pulseMs,
                startFreqHz = firstFreqHz,
                endFreqHz = firstFreqHz,
                amplitude = amplitude,
                harmonicMix = 0.15,
            )
            val gapSamples = ((sampleRateHz.toLong() * gapMs) / 1000L).toInt().coerceAtLeast(0)
            val second = synthesizeGlide(
                sampleRateHz = sampleRateHz,
                durationMs = pulseMs,
                startFreqHz = secondFreqHz,
                endFreqHz = secondFreqHz,
                amplitude = amplitude,
                harmonicMix = 0.15,
            )
            val totalBytes = first.size + (gapSamples * 2) + second.size
            val out = ByteArray(totalBytes)
            first.copyInto(out, destinationOffset = 0)
            second.copyInto(out, destinationOffset = first.size + gapSamples * 2)
            return out
        }
    }
}
