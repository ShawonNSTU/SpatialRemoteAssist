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

    /** World-space ray through screen point (u, v) of a camera pose: origin on the near plane and unit direction. */
    fun worldRay(p: ScreenPt, pose: CameraPose): Pair<Vec3, Vec3>? {
        val inv = ArMath.invert(ArMath.multiply(pose.projection, pose.view)) ?: return null
        val ndcX = p.u * 2f - 1f
        val ndcY = 1f - p.v * 2f
        fun at(z: Float): Vec3? {
            val r = ArMath.multiplyPoint(inv, Vec3(ndcX, ndcY, z))
            return if (kotlin.math.abs(r[3]) < 1e-9f) null else Vec3(r[0] / r[3], r[1] / r[3], r[2] / r[3])
        }
        val near = at(-1f) ?: return null
        val far = at(1f) ?: return null
        val d = far - near
        val len = d.length().takeIf { it > 1e-9f } ?: return null
        return near to d * (1f / len)
    }

    /** Transforms a world ray into the local frame of a surface anchor (column-major [anchor] pose matrix). */
    fun rayToLocal(origin: Vec3, dir: Vec3, anchor: FloatArray): Pair<Vec3, Vec3>? {
        val inv = ArMath.invert(anchor) ?: return null
        val o = ArMath.multiplyPoint(inv, origin)
        val tip = ArMath.multiplyPoint(inv, origin + dir)
        val lo = Vec3(o[0], o[1], o[2])
        return lo to (Vec3(tip[0], tip[1], tip[2]) - lo)
    }

    /** Where a local-frame ray meets the anchor's surface plane (local y = 0), or null if it never does. */
    fun hitLocalSurface(origin: Vec3, dir: Vec3, maxDistance: Float = MAX_RANGE_M): Vec3? {
        if (kotlin.math.abs(dir.y) < 1e-6f) return null
        val t = -origin.y / dir.y
        if (t < 0f) return null
        val hit = origin + dir * t
        return if (hypot(hit.x, hit.z) > maxDistance) null else hit
    }

    /** World point into an anchor's local frame. */
    fun toLocal(world: Vec3, anchor: FloatArray): Vec3? {
        val inv = ArMath.invert(anchor) ?: return null
        val r = ArMath.multiplyPoint(inv, world)
        return Vec3(r[0], r[1], r[2])
    }

    /**
     * Builds a drawing in the local frame of the surface anchor at its first point (circle centre
     * or arrow tail): +Y of that frame is the surface normal, so the drawing lies flat on the floor,
     * a table, a wall or the object. [hitAt] gives the world point where each later ray meets real
     * geometry, if anything; otherwise the ray is met with the anchor's surface plane.
     */
    fun onSurface(
        kind: SketchKind,
        rays: List<Pair<Vec3, Vec3>>,
        anchor: FloatArray,
        hitAt: (Int) -> Vec3?,
    ): List<Vec3>? {
        if (rays.isEmpty()) return null
        fun pointFor(i: Int): Vec3? {
            val local = hitAt(i)?.let { toLocal(it, anchor) }
                ?: rayToLocal(rays[i].first, rays[i].second, anchor)?.let { (o, d) -> hitLocalSurface(o, d) }
            return local?.let { Vec3(it.x, it.y + LIFT, it.z) }
        }
        val start = Vec3(0f, LIFT, 0f)
        return when (kind) {
            SketchKind.CIRCLE -> {
                val edge = if (rays.size > 1) rayToLocal(rays.last().first, rays.last().second, anchor)?.let { (o, d) -> hitLocalSurface(o, d) } else null
                val radius = (edge?.let { hypot(it.x, it.z) } ?: 0.12f).coerceIn(0.04f, 1.2f)
                circle(start, radius)
            }
            SketchKind.ARROW -> {
                val tip = pointFor(rays.lastIndex) ?: return null
                if (hypot(tip.x, tip.z) < 0.02f && kotlin.math.abs(tip.y - start.y) < 0.02f) null else listOf(start, tip)
            }
            SketchKind.FREEHAND -> {
                val pts = listOf(start) + (1 until rays.size).mapNotNull { pointFor(it) }
                if (pts.size < 2) null else pts
            }
        }
    }

    /** Quaternion (x, y, z, w) turning +Y onto the unit vector [n]: a surface frame whose normal is [n]. */
    fun quatFromUp(n: Vec3): FloatArray {
        val len = n.length().takeIf { it > 1e-6f } ?: return floatArrayOf(0f, 0f, 0f, 1f)
        val u = n * (1f / len)
        val dot = u.y // dot((0,1,0), u)
        if (dot > 0.99999f) return floatArrayOf(0f, 0f, 0f, 1f)
        if (dot < -0.99999f) return floatArrayOf(1f, 0f, 0f, 0f) // 180° about X
        // axis = (0,1,0) x u = (u.z, 0, -u.x); q = (axis, 1 + dot) normalised
        val q = floatArrayOf(u.z, 0f, -u.x, 1f + dot)
        val m = kotlin.math.sqrt(q[0] * q[0] + q[2] * q[2] + q[3] * q[3])
        return floatArrayOf(q[0] / m, 0f, q[2] / m, q[3] / m)
    }

    /**
     * Last-resort spot for a drawing when the phone recognises no surface there (e.g. a glossy black
     * robot top): a point along the ray at an estimated distance, facing the camera.
     */
    fun estimatedSpot(origin: Vec3, dir: Vec3, distance: Float): Pair<Vec3, FloatArray> =
        (origin + dir * distance) to quatFromUp(dir * -1f)

    /** Where a world ray meets the horizontal plane y = [planeY] (an infinite floor), within [maxDistance]. */
    fun hitHorizontal(origin: Vec3, dir: Vec3, planeY: Float, maxDistance: Float = 4f): Vec3? {
        if (dir.y >= -1e-6f) return null
        val t = (planeY - origin.y) / dir.y
        if (t < 0f || t > maxDistance) return null
        return origin + dir * t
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
