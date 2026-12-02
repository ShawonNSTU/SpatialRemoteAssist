package com.spatialremoteassist.core.ar

import com.spatialremoteassist.core.model.Vec3
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** Where the robot is along its path: position on the floor and heading (yaw about +Y, 0 = +Z). */
data class PathPose(val x: Float, val z: Float, val yaw: Float)

/**
 * The robot's planned cleaning route in front of it, in the anchor frame: straight ahead,
 * then a sweeping left turn. Drawn on the floor in AR (red where it was blocked) and driven
 * by the 3D robot once it restarts.
 */
object RobotPath {
    val points: List<Vec3> = buildList {
        val straight = 0.75f
        for (i in 0..15) add(Vec3(0f, 0f, straight * i / 15f))
        val r = 0.35f
        // Quarter turn to the robot's left (-X).
        for (i in 1..16) {
            val a = (PI / 2) * i / 16
            add(Vec3((-r + r * cos(a)).toFloat(), 0f, (straight + r * sin(a)).toFloat()))
        }
        val end = last()
        for (i in 1..12) add(Vec3(end.x - 0.8f * i / 12f, 0f, end.z))
    }

    val length: Float = points.zipWithNext { a, b -> hypot(b.x - a.x, b.z - a.z) }.sum()

    fun poseAt(distance: Float): PathPose {
        var left = distance.coerceIn(0f, length)
        for ((a, b) in points.zipWithNext()) {
            val seg = hypot(b.x - a.x, b.z - a.z)
            if (left <= seg || b == points.last()) {
                val t = if (seg == 0f) 0f else (left / seg).coerceIn(0f, 1f)
                return PathPose(a.x + (b.x - a.x) * t, a.z + (b.z - a.z) * t, atan2(b.x - a.x, b.z - a.z))
            }
            left -= seg
        }
        val l = points.last()
        return PathPose(l.x, l.z, 0f)
    }
}
