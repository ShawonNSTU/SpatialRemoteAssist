package com.spatialremoteassist.core.ar

import com.spatialremoteassist.core.guide.RobotOrientation
import com.spatialremoteassist.core.model.Vec3
import com.spatialremoteassist.core.session.ScreenPt
import com.spatialremoteassist.core.session.SketchKind
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** The camera at the moment a video frame was captured, kept so late-arriving drawings land correctly. */
class CameraPose(val view: FloatArray, val projection: FloatArray)

/**
 * Turns an expert's 2D drawing on the video into a drawing pinned in the room.
 *
 * Each screen point becomes a ray from the camera; it lands on the robot's top (bin or body)
 * if it hits the robot, otherwise on the floor the robot stands on. Results are in the robot's
 * floor-anchor frame, so they stay put as the phone moves and when the robot drives away.
 */
object Sketching {
    private const val LIFT = 0.004f
    private const val MAX_RANGE_M = 3f

    /** Where one screen point lands, in the anchor frame, or null if it hits nothing useful. */
    fun land(p: ScreenPt, pose: CameraPose, anchor: FloatArray, orientation: RobotOrientation): Vec3? {
        // On the robot? Convert its robot-frame point into the anchor frame.
        ArMath.screenToRobot(p.u, p.v, pose.view, pose.projection, anchor, orientation)?.let { local ->
            val flip = if (orientation == RobotOrientation.UPRIGHT) ArMath.identity()
            else ArMath.multiply(ArMath.translation(Vec3(0f, ArMath.ROBOT_HEIGHT_M, 0f)), ArMath.rotationZ(PI.toFloat()))
            val r = ArMath.multiplyPoint(flip, local)
            return Vec3(r[0], r[1] + LIFT, r[2])
        }
        // Otherwise the floor (y = 0 in the anchor frame).
        val inv = ArMath.invert(ArMath.multiply(ArMath.multiply(pose.projection, pose.view), anchor)) ?: return null
        val ndcX = p.u * 2f - 1f
        val ndcY = 1f - p.v * 2f
        fun at(z: Float): Vec3? {
            val r = ArMath.multiplyPoint(inv, Vec3(ndcX, ndcY, z))
            return if (kotlin.math.abs(r[3]) < 1e-9f) null else Vec3(r[0] / r[3], r[1] / r[3], r[2] / r[3])
        }
        val near = at(-1f) ?: return null
        val far = at(1f) ?: return null
        val dir = far - near
        if (dir.y >= -1e-6f) return null // looking up or level: never reaches the floor
        val t = -near.y / dir.y
        val hit = near + dir * t
        return if (hypot(hit.x, hit.z) > MAX_RANGE_M) null else Vec3(hit.x, LIFT, hit.z)
    }

    /**
     * Pins a whole drawing. Circles are rebuilt as a true circle on the surface their centre
     * lands on (so they look round in 3D, not like the expert's wobbly 2D loop).
     */
    fun resolve(kind: SketchKind, points: List<ScreenPt>, pose: CameraPose, anchor: FloatArray, orientation: RobotOrientation): List<Vec3>? {
        if (points.isEmpty()) return null
        return when (kind) {
            SketchKind.CIRCLE -> {
                val centre = land(points.first(), pose, anchor, orientation) ?: return null
                val edge = land(points.last(), pose, anchor, orientation)
                val radius = (edge?.let { hypot(it.x - centre.x, it.z - centre.z) } ?: 0.12f).coerceIn(0.05f, 1.2f)
                circle(centre, radius)
            }
            SketchKind.ARROW -> {
                val tail = land(points.first(), pose, anchor, orientation) ?: return null
                val tip = land(points.last(), pose, anchor, orientation) ?: return null
                if (hypot(tip.x - tail.x, tip.z - tail.z) < 0.02f) null else listOf(tail, tip)
            }
            SketchKind.FREEHAND -> {
                val landed = simplify(points).mapNotNull { land(it, pose, anchor, orientation) }
                if (landed.size < 2) null else landed
            }
        }
    }

    fun circle(centre: Vec3, radius: Float, segments: Int = 48): List<Vec3> = (0..segments).map { i ->
        val a = 2 * PI * i / segments
        Vec3(centre.x + radius * cos(a).toFloat(), centre.y, centre.z + radius * sin(a).toFloat())
    }

    /** Keeps at most ~60 points, dropping ones closer than 1% of the screen to the previous one. */
    fun simplify(points: List<ScreenPt>): List<ScreenPt> {
        val out = ArrayList<ScreenPt>()
        for (p in points) {
            val last = out.lastOrNull()
            if (last == null || hypot(p.u - last.u, p.v - last.v) > 0.01f) out += p
        }
        if (out.size <= 60) return out
        val step = out.size / 60.0
        return (0 until 60).map { out[(it * step).toInt()] } + out.last()
    }
}
