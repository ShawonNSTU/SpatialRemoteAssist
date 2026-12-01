package com.spatialremoteassist.core.sound

import kotlinx.serialization.Serializable
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

enum class SoundVerdict(val description: String) {
    NORMAL("Motor sound is normal"),
    GRINDING("Grinding pattern matches a tangled brush or wheel, not motor wear"),
    HIGH_PITCH_WHINE("High-pitched whine suggests worn motor bearings"),
    TOO_QUIET("Too quiet: hold the phone closer to the running robot"),
}

@Serializable
data class SoundCheckResult(
    val verdict: SoundVerdict,
    /** 0..1 confidence in the verdict. */
    val confidence: Float,
    /** Relative energy per band: hum (100–600 Hz), grind (800–1500 Hz), whine (3–5 kHz). */
    val humEnergy: Float,
    val grindEnergy: Float,
    val whineEnergy: Float,
    /** Ten-bar loudness profile over the recording, 0..1, for the UI. */
    val envelope: List<Float>,
)

/**
 * Classifies a short recording of the running robot from its spectrum.
 * Thresholds are tuned on synthetic recordings; tune them on real recordings
 * once the physical robot is available.
 */
object SoundAnalyzer {
    private const val FRAME = 2048

    fun analyze(pcm: ShortArray, sampleRate: Int): SoundCheckResult {
        val envelope = envelope(pcm, 10)
        val rms = sqrt(pcm.fold(0.0) { acc, s -> acc + s.toDouble() * s } / maxOf(1, pcm.size))
        if (pcm.size < FRAME || rms < 300) {
            return SoundCheckResult(SoundVerdict.TOO_QUIET, 0.9f, 0f, 0f, 0f, envelope)
        }

        val spectrum = DoubleArray(FRAME / 2)
        var frames = 0
        var start = 0
        val window = DoubleArray(FRAME) { 0.5 - 0.5 * cos(2 * PI * it / (FRAME - 1)) }
        while (start + FRAME <= pcm.size) {
            val re = DoubleArray(FRAME) { pcm[start + it] / 32768.0 * window[it] }
            val im = DoubleArray(FRAME)
            fft(re, im)
            for (k in spectrum.indices) spectrum[k] += re[k] * re[k] + im[k] * im[k]
            frames++
            start += FRAME / 2
        }
        val binHz = sampleRate.toDouble() / FRAME
        fun band(lo: Double, hi: Double): Double {
            var e = 0.0
            for (k in (lo / binHz).toInt()..minOf(spectrum.size - 1, (hi / binHz).toInt())) e += spectrum[k]
            return e / frames
        }
        val hum = band(100.0, 600.0)
        val grind = band(800.0, 1500.0)
        val whine = band(3000.0, 5000.0)
        val total = hum + grind + whine + 1e-9
        val g = (grind / total).toFloat()
        val w = (whine / total).toFloat()
        val h = (hum / total).toFloat()

        val (verdict, confidence) = when {
            g > 0.15f -> SoundVerdict.GRINDING to (0.6f + g).coerceAtMost(0.97f)
            w > 0.15f -> SoundVerdict.HIGH_PITCH_WHINE to (0.6f + w).coerceAtMost(0.95f)
            else -> SoundVerdict.NORMAL to (0.7f + (0.15f - g)).coerceAtMost(0.95f)
        }
        return SoundCheckResult(verdict, confidence, h, g, w, envelope)
    }

    private fun envelope(pcm: ShortArray, bars: Int): List<Float> {
        if (pcm.isEmpty()) return List(bars) { 0f }
        val size = maxOf(1, pcm.size / bars)
        val values = (0 until bars).map { b ->
            val from = b * size
            val to = minOf(pcm.size, from + size)
            if (from >= to) 0.0 else sqrt((from until to).sumOf { pcm[it].toDouble() * pcm[it] } / (to - from))
        }
        val max = values.maxOrNull()?.takeIf { it > 0 } ?: 1.0
        return values.map { (it / max).toFloat() }
    }

    /** In-place iterative radix-2 FFT. */
    internal fun fft(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) {
                re[i] = re[j].also { re[j] = re[i] }
                im[i] = im[j].also { im[j] = im[i] }
            }
        }
        var len = 2
        while (len <= n) {
            val ang = -2 * PI / len
            val wr = cos(ang); val wi = sin(ang)
            var i = 0
            while (i < n) {
                var cr = 1.0; var ci = 0.0
                for (k in 0 until len / 2) {
                    val ur = re[i + k]; val ui = im[i + k]
                    val vr = re[i + k + len / 2] * cr - im[i + k + len / 2] * ci
                    val vi = re[i + k + len / 2] * ci + im[i + k + len / 2] * cr
                    re[i + k] = ur + vr; im[i + k] = ui + vi
                    re[i + k + len / 2] = ur - vr; im[i + k + len / 2] = ui - vi
                    val nr = cr * wr - ci * wi
                    ci = cr * wi + ci * wr
                    cr = nr
                }
                i += len
            }
            len = len shl 1
        }
    }
}
