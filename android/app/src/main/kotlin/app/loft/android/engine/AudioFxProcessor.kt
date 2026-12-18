package app.loft.android.engine

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.tanh

/**
 * Live playback audio FX configuration shared across `AudioBridge`, `SpeechOutputEngine`,
 * and `ProviderSettingsSheet`.
 */
data class AudioFxSettings(
    val volumePercent: Int = 160,
    val bassPercent: Int = 25,
    val trebleDb: Int = 2,
    val reverbPreset: Int = REVERB_OFF,
) {
    fun clamped(): AudioFxSettings = AudioFxSettings(
        volumePercent = volumePercent.coerceIn(50, 250),
        bassPercent = bassPercent.coerceIn(0, 100),
        trebleDb = trebleDb.coerceIn(-6, 6),
        reverbPreset = reverbPreset.coerceIn(REVERB_OFF, REVERB_STUDIO),
    )

    fun isNeutral(): Boolean {
        val c = clamped()
        return c.volumePercent == 100 && c.bassPercent == 0 && c.trebleDb == 0 && c.reverbPreset == REVERB_OFF
    }

    companion object {
        const val REVERB_OFF = 0
        const val REVERB_SMALL = 1
        const val REVERB_HALL = 2
        const val REVERB_STUDIO = 3
    }
}

/**
 * Pure-JVM deterministic 16-bit PCM DSP chain providing guaranteed audible:
 * - Warm 1-pole low-shelf **Bass** boost (~220 Hz)
 * - Crisp 1-pole high-shelf **Treble** vocal presence filter (~3.2 kHz, -6..+6 dB)
 * - Lightweight damped Schroeder multi-comb **Galm (Reverb)** (`Klein`, `Hal`, `Studio`)
 * - Smooth C1-continuous `tanh` **soft-clipping Gain** (`50%..250%`) with zero harsh digital crackle
 */
object AudioFxProcessor {
    private const val SOFT_CLIP_KNEE = 0.72
    private const val SOFT_CLIP_HEADROOM = 0.265
    private const val BASS_CUTOFF_HZ = 220.0
    private const val TREBLE_CUTOFF_HZ = 3_200.0
    private const val MAX_INT16 = 32_767.0

    fun processPcm16(
        pcm16Le: ByteArray,
        sampleRateHz: Int,
        settings: AudioFxSettings,
    ): ByteArray {
        val sampleCount = pcm16Le.size / 2
        if (sampleCount == 0) return pcm16Le

        val cfg = settings.clamped()
        if (cfg.isNeutral()) {
            return pcm16Le.copyOf()
        }

        val sr = sampleRateHz.coerceAtLeast(8_000).toDouble()
        val samples = DoubleArray(sampleCount)
        for (i in 0 until sampleCount) {
            val low = pcm16Le[i * 2].toInt() and 0xFF
            val high = pcm16Le[i * 2 + 1].toInt() shl 8
            samples[i] = (low or high).toShort().toDouble() / 32_768.0
        }

        // 1. Low-shelf Bass + High-shelf Treble tone shaping.
        val alphaBass = 1.0 - exp(-2.0 * PI * BASS_CUTOFF_HZ / sr)
        val alphaTreble = 1.0 - exp(-2.0 * PI * TREBLE_CUTOFF_HZ / sr)
        val bassGain = (cfg.bassPercent / 100.0) * 1.15
        val trebleFactor = if (cfg.trebleDb != 0) 10.0.pow(cfg.trebleDb / 20.0) - 1.0 else 0.0

        var lowState = 0.0
        var midState = 0.0
        for (i in 0 until sampleCount) {
            var x = samples[i]
            if (bassGain > 0.0) {
                lowState += alphaBass * (x - lowState)
                x += lowState * bassGain
            }
            if (trebleFactor != 0.0) {
                midState += alphaTreble * (x - midState)
                val highBand = x - midState
                x += highBand * trebleFactor
            }
            samples[i] = x
        }

        // 2. Optional lightweight damped Schroeder multi-comb Reverb ("Galm").
        if (cfg.reverbPreset != AudioFxSettings.REVERB_OFF) {
            applyReverbInPlace(samples, sr, cfg.reverbPreset)
        }

        // 3. Gain + C1-smooth tanh soft-clipping limiter (loud & punchy with zero harsh overflow).
        val gain = cfg.volumePercent / 100.0
        val out = ByteArray(sampleCount * 2)
        for (i in 0 until sampleCount) {
            val limited = softClip(samples[i] * gain)
            val intSample = (limited * MAX_INT16).roundToInt().coerceIn(-32_767, 32_767)
            out[i * 2] = (intSample and 0xFF).toByte()
            out[i * 2 + 1] = ((intSample ushr 8) and 0xFF).toByte()
        }
        return out
    }

    internal fun softClip(value: Double): Double {
        if (!value.isFinite()) return 0.0
        val mag = abs(value)
        if (mag <= SOFT_CLIP_KNEE) return value
        val compressed = SOFT_CLIP_KNEE + SOFT_CLIP_HEADROOM * tanh((mag - SOFT_CLIP_KNEE) / SOFT_CLIP_HEADROOM)
        return sign(value) * compressed
    }

    private fun applyReverbInPlace(samples: DoubleArray, sampleRateHz: Double, preset: Int) {
        val spec = when (preset) {
            AudioFxSettings.REVERB_SMALL -> ReverbSpec(
                delaysMs = doubleArrayOf(23.0, 37.0),
                feedback = 0.30,
                wetMix = 0.16,
                dampAlpha = 0.65,
            )

            AudioFxSettings.REVERB_HALL -> ReverbSpec(
                delaysMs = doubleArrayOf(37.0, 59.0, 83.0),
                feedback = 0.48,
                wetMix = 0.28,
                dampAlpha = 0.55,
            )

            AudioFxSettings.REVERB_STUDIO -> ReverbSpec(
                delaysMs = doubleArrayOf(15.0, 29.0),
                feedback = 0.22,
                wetMix = 0.12,
                dampAlpha = 0.78,
            )

            else -> return
        }

        val combBuffers = Array(spec.delaysMs.size) { idx ->
            val len = (spec.delaysMs[idx] * sampleRateHz / 1000.0).roundToInt().coerceAtLeast(16)
            DoubleArray(len)
        }
        val combIndices = IntArray(combBuffers.size)
        val combDampState = DoubleArray(combBuffers.size)
        val combNorm = 1.0 / combBuffers.size.toDouble()
        val dryMix = 1.0 - (spec.wetMix * 0.35)

        for (i in samples.indices) {
            val dry = samples[i]
            var wetSum = 0.0
            for (c in combBuffers.indices) {
                val buf = combBuffers[c]
                val idx = combIndices[c]
                val delayed = buf[idx]
                combDampState[c] += spec.dampAlpha * (delayed - combDampState[c])
                buf[idx] = dry + combDampState[c] * spec.feedback
                combIndices[c] = if (idx + 1 >= buf.size) 0 else idx + 1
                wetSum += delayed
            }
            samples[i] = dry * dryMix + (wetSum * combNorm) * spec.wetMix
        }
    }

    private class ReverbSpec(
        val delaysMs: DoubleArray,
        val feedback: Double,
        val wetMix: Double,
        val dampAlpha: Double,
    )
}
