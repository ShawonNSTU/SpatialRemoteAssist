package com.spatialremoteassist.core.ar

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** Where the robot is: centre of its footprint on the floor and which way its front faces. */
data class RobotPlacement(val x: Float, val y: Float, val z: Float, val yaw: Float)

/**
 * Keeps the AR placement of the robot still. Every source of "where is the robot" (the marker,
 * the learned lid, the depth map) jitters by a centimetre or two from frame to frame. Following
 * those estimates makes the overlay shake. So the placement is set once from a few agreeing
 * estimates and then **only moves for a real, consistent difference**: the robot was pushed, or
 * tracking drifted. Small disagreements are ignored, however many there are.
 *
 * @param moveM a difference smaller than this is noise (metres)
 * @param turnRad a turn smaller than this is noise (radians)
 * @param needed how many agreeing estimates it takes to place, or to move
 */
class AnchorStabilizer(
    private val moveM: Float = 0.03f,
    private val turnRad: Float = 0.08f,
    private val needed: Int = 8,
    private val firstNeeded: Int = 3,
) {
    var placement: RobotPlacement? = null
        private set
    private val pending = ArrayList<RobotPlacement>()

    fun reset() { placement = null; pending.clear() }

    /** Set by hand (the technician fitted it): taken as is. */
    fun set(p: RobotPlacement) { placement = p; pending.clear() }

    /** One estimate; returns the new placement when it changes, otherwise null (stay still). */
    fun offer(e: RobotPlacement): RobotPlacement? {
        val p = placement
        if (p == null) {
            pending += e
            trim(firstNeeded)
            if (pending.size >= firstNeeded && agree(pending)) return settle()
            return null
        }
        val off = hypot(e.x - p.x, e.z - p.z)
        val turn = angleBetween(e.yaw, p.yaw)
        if (off < moveM && turn < turnRad) {
            // Within noise of where it is: nothing to do, and forget half-built corrections.
            pending.clear()
            return null
        }
        pending += e
        trim(needed)
        return if (pending.size >= needed && agree(pending)) settle() else null
    }

    private fun trim(n: Int) { while (pending.size > n) pending.removeAt(0) }

    private fun agree(list: List<RobotPlacement>): Boolean {
        val m = median(list)
        return list.all { hypot(it.x - m.x, it.z - m.z) < moveM && angleBetween(it.yaw, m.yaw) < turnRad * 1.5f }
    }

    private fun settle(): RobotPlacement {
        val m = median(pending)
        placement = m
        pending.clear()
        return m
    }

    companion object {
        fun median(list: List<RobotPlacement>): RobotPlacement {
            fun med(f: (RobotPlacement) -> Float) = list.map(f).sorted()[list.size / 2]
            val s = list.sumOf { sin(it.yaw.toDouble()) }; val c = list.sumOf { cos(it.yaw.toDouble()) }
            return RobotPlacement(med { it.x }, med { it.y }, med { it.z }, atan2(s, c).toFloat())
        }

        fun angleBetween(a: Float, b: Float): Float {
            var d = (a - b) % (2 * PI.toFloat())
            if (d > PI) d -= 2 * PI.toFloat()
            if (d < -PI) d += 2 * PI.toFloat()
            return kotlin.math.abs(d)
        }
    }
}

/** Outline of the POWERbot VR7000's D-shaped footprint (robot frame, metres), for drawing and replay. */
object RobotShape {
    const val BACK_RADIUS = 0.1705f
    const val FRONT = 0.1785f
    const val CORNER = 0.045f

    /** Counter-clockwise from above: round back, straight front with rounded corners. */
    fun outline(inset: Float = 0f, steps: Int = 40): List<FloatArray> {
        val rr = BACK_RADIUS - inset; val ff = FRONT - inset; val c = (CORNER - inset).coerceAtLeast(0.005f)
        val pts = ArrayList<FloatArray>()
        for (i in 0..steps) {
            val a = PI + PI * i / steps
            pts += floatArrayOf((rr * cos(a)).toFloat(), (rr * sin(a)).toFloat())
        }
        for (i in 0..8) {
            val a = (PI / 2) * i / 8
            pts += floatArrayOf((rr - c + c * cos(a)).toFloat(), (ff - c + c * sin(a)).toFloat())
        }
        for (i in 0..8) {
            val a = PI / 2 + (PI / 2) * i / 8
            pts += floatArrayOf((-rr + c + c * cos(a)).toFloat(), (ff - c + c * sin(a)).toFloat())
        }
        return pts
    }
}
