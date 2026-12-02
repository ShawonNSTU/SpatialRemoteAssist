package com.spatialremoteassist.core.virtual

import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/**
 * Synthesises what the phone microphone would hear next to the virtual robot,
 * so the sound check works without a physical robot.
 *
 * Healthy robot: motor hum at 180 Hz with harmonics plus broadband airflow noise.
 * Tangled brush: adds a grinding band around 900–1400 Hz that pulses with the
 * brush rotation (about 22 Hz).
 */
object VirtualRobotAudio {
    fun render(fault: VirtualFault, faultPresent: Boolean, sampleRate: Int = 16_000, seconds: Float = 2f, seed: Long = 11L): ShortArray {
        val n = (sampleRate * seconds).toInt()
        val rnd = Random(seed)
        val out = ShortArray(n)
        val grinding = faultPresent && (fault == VirtualFault.BRUSH_TANGLE || fault == VirtualFault.WHEEL_HAIR)
        for (i in 0 until n) {
            val t = i.toDouble() / sampleRate
            var s = 0.30 * sin(2 * PI * 180 * t) + 0.12 * sin(2 * PI * 360 * t) + 0.05 * sin(2 * PI * 540 * t)
            s += 0.06 * (rnd.nextDouble() * 2 - 1)
            if (grinding) {
                val pulse = 0.5 + 0.5 * sin(2 * PI * 22 * t)
                s += pulse * (0.22 * sin(2 * PI * 950 * t) + 0.18 * sin(2 * PI * 1180 * t) + 0.14 * sin(2 * PI * 1370 * t))
            }
            out[i] = (s.coerceIn(-1.0, 1.0) * 26_000).toInt().toShort()
        }
        return out
    }
}
