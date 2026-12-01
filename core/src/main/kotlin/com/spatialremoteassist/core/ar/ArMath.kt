package com.spatialremoteassist.core.ar

import com.spatialremoteassist.core.guide.RobotOrientation
import com.spatialremoteassist.core.model.Vec3

/** A screen position in pixels; [visible] is false when the point is behind the camera or off screen. */
data class ScreenPoint(val x: Float, val y: Float, val visible: Boolean)

/**
 * Small column-major 4x4 matrix helpers, matching the layout ARCore and OpenGL use
 * (`Pose.toMatrix`, `Camera.getViewMatrix`, `Camera.getProjectionMatrix`).
 */
object ArMath {
    /** Top of the dust bin: when the robot is turned over it rests on it. */
    const val ROBOT_HEIGHT_M = 0.165f

    fun multiplyPoint(m: FloatArray, p: Vec3): FloatArray {
        val x = m[0] * p.x + m[4] * p.y + m[8] * p.z + m[12]
        val y = m[1] * p.x + m[5] * p.y + m[9] * p.z + m[13]
        val z = m[2] * p.x + m[6] * p.y + m[10] * p.z + m[14]
        val w = m[3] * p.x + m[7] * p.y + m[11] * p.z + m[15]
        return floatArrayOf(x, y, z, w)
    }

    fun multiply(a: FloatArray, b: FloatArray): FloatArray {
        val r = FloatArray(16)
        for (col in 0 until 4) for (row in 0 until 4) {
            var s = 0f
            for (k in 0 until 4) s += a[k * 4 + row] * b[col * 4 + k]
            r[col * 4 + row] = s
        }
        return r
    }

    fun identity() = FloatArray(16).also { it[0] = 1f; it[5] = 1f; it[10] = 1f; it[15] = 1f }

    fun translation(t: Vec3) = identity().also { it[12] = t.x; it[13] = t.y; it[14] = t.z }

    /** Rotation about the Y axis, radians. */
    fun rotationY(rad: Float): FloatArray {
        val c = kotlin.math.cos(rad); val s = kotlin.math.sin(rad)
        return identity().also { it[0] = c; it[2] = -s; it[8] = s; it[10] = c }
    }

    /** Rotation about the Z axis, radians (used to show the robot turned over). */
    fun rotationZ(rad: Float): FloatArray {
        val c = kotlin.math.cos(rad); val s = kotlin.math.sin(rad)
        return identity().also { it[0] = c; it[1] = s; it[4] = -s; it[5] = c }
    }

    /**
     * Where a point in the robot's frame sits in the world, given the robot's floor anchor.
     * When the robot is turned over (rolled about its front-back axis) the underside faces up:
     * the body is rotated 180° about Z and lifted by its height so it still rests on the floor.
     */
    fun robotToWorld(anchor: FloatArray, local: Vec3, orientation: RobotOrientation): Vec3 {
        val model = robotModelMatrix(anchor, orientation)
        val r = multiplyPoint(model, local)
        return Vec3(r[0], r[1], r[2])
    }

    fun robotModelMatrix(anchor: FloatArray, orientation: RobotOrientation): FloatArray =
        if (orientation == RobotOrientation.UPRIGHT) anchor
        else multiply(anchor, multiply(translation(Vec3(0f, ROBOT_HEIGHT_M, 0f)), rotationZ(Math.PI.toFloat())))

    /** World point to screen pixels. Returns visible=false when behind the camera or off screen. */
    fun project(world: Vec3, view: FloatArray, projection: FloatArray, width: Int, height: Int): ScreenPoint {
        val clip = multiplyPoint(multiply(projection, view), world)
        val w = clip[3]
        if (w <= 1e-5f) return ScreenPoint(0f, 0f, false)
        val ndcX = clip[0] / w
        val ndcY = clip[1] / w
        val x = (ndcX + 1f) * 0.5f * width
        val y = (1f - ndcY) * 0.5f * height
        val inside = ndcX in -1.1f..1.1f && ndcY in -1.1f..1.1f
        return ScreenPoint(x, y, inside)
    }

    /** General 4x4 inverse (column-major). Returns null for a singular matrix. */
    fun invert(m: FloatArray): FloatArray? {
        val inv = FloatArray(16)
        inv[0] = m[5] * m[10] * m[15] - m[5] * m[11] * m[14] - m[9] * m[6] * m[15] + m[9] * m[7] * m[14] + m[13] * m[6] * m[11] - m[13] * m[7] * m[10]
        inv[4] = -m[4] * m[10] * m[15] + m[4] * m[11] * m[14] + m[8] * m[6] * m[15] - m[8] * m[7] * m[14] - m[12] * m[6] * m[11] + m[12] * m[7] * m[10]
        inv[8] = m[4] * m[9] * m[15] - m[4] * m[11] * m[13] - m[8] * m[5] * m[15] + m[8] * m[7] * m[13] + m[12] * m[5] * m[11] - m[12] * m[7] * m[9]
        inv[12] = -m[4] * m[9] * m[14] + m[4] * m[10] * m[13] + m[8] * m[5] * m[14] - m[8] * m[6] * m[13] - m[12] * m[5] * m[10] + m[12] * m[6] * m[9]
        inv[1] = -m[1] * m[10] * m[15] + m[1] * m[11] * m[14] + m[9] * m[2] * m[15] - m[9] * m[3] * m[14] - m[13] * m[2] * m[11] + m[13] * m[3] * m[10]
        inv[5] = m[0] * m[10] * m[15] - m[0] * m[11] * m[14] - m[8] * m[2] * m[15] + m[8] * m[3] * m[14] + m[12] * m[2] * m[11] - m[12] * m[3] * m[10]
        inv[9] = -m[0] * m[9] * m[15] + m[0] * m[11] * m[13] + m[8] * m[1] * m[15] - m[8] * m[3] * m[13] - m[12] * m[1] * m[11] + m[12] * m[3] * m[9]
        inv[13] = m[0] * m[9] * m[14] - m[0] * m[10] * m[13] - m[8] * m[1] * m[14] + m[8] * m[2] * m[13] + m[12] * m[1] * m[10] - m[12] * m[2] * m[9]
        inv[2] = m[1] * m[6] * m[15] - m[1] * m[7] * m[14] - m[5] * m[2] * m[15] + m[5] * m[3] * m[14] + m[13] * m[2] * m[7] - m[13] * m[3] * m[6]
        inv[6] = -m[0] * m[6] * m[15] + m[0] * m[7] * m[14] + m[4] * m[2] * m[15] - m[4] * m[3] * m[14] - m[12] * m[2] * m[7] + m[12] * m[3] * m[6]
        inv[10] = m[0] * m[5] * m[15] - m[0] * m[7] * m[13] - m[4] * m[1] * m[15] + m[4] * m[3] * m[13] + m[12] * m[1] * m[7] - m[12] * m[3] * m[5]
        inv[14] = -m[0] * m[5] * m[14] + m[0] * m[6] * m[13] + m[4] * m[1] * m[14] - m[4] * m[2] * m[13] - m[12] * m[1] * m[6] + m[12] * m[2] * m[5]
        inv[3] = -m[1] * m[6] * m[11] + m[1] * m[7] * m[10] + m[5] * m[2] * m[11] - m[5] * m[3] * m[10] - m[9] * m[2] * m[7] + m[9] * m[3] * m[6]
        inv[7] = m[0] * m[6] * m[11] - m[0] * m[7] * m[10] - m[4] * m[2] * m[11] + m[4] * m[3] * m[10] + m[8] * m[2] * m[7] - m[8] * m[3] * m[6]
        inv[11] = -m[0] * m[5] * m[11] + m[0] * m[7] * m[9] + m[4] * m[1] * m[11] - m[4] * m[3] * m[9] - m[8] * m[1] * m[7] + m[8] * m[3] * m[5]
        inv[15] = m[0] * m[5] * m[10] - m[0] * m[6] * m[9] - m[4] * m[1] * m[10] + m[4] * m[2] * m[9] + m[8] * m[1] * m[6] - m[8] * m[2] * m[5]
        val det = m[0] * inv[0] + m[1] * inv[4] + m[2] * inv[8] + m[3] * inv[12]
        if (kotlin.math.abs(det) < 1e-12f) return null
        return FloatArray(16) { inv[it] / det }
    }

    /** Top face of the robot body and of the dust bin, in the robot's frame. */
    const val BODY_TOP_M = 0.091f
    const val BODY_RADIUS_M = 0.18f
    private val BIN_X = -0.078f..0.078f
    private val BIN_Z = -0.168f..-0.07f

    /**
     * The spot on the robot under a screen point (u, v in 0..1 from the top-left), on whichever
     * face is up. Used when the expert taps the live video. Null when the tap misses the robot.
     */
    fun screenToRobot(u: Float, v: Float, view: FloatArray, projection: FloatArray, anchor: FloatArray, orientation: RobotOrientation): Vec3? {
        val model = robotModelMatrix(anchor, orientation)
        val inv = invert(multiply(multiply(projection, view), model)) ?: return null
        val ndcX = u * 2f - 1f
        val ndcY = 1f - v * 2f
        fun unproject(z: Float): Vec3? {
            val r = multiplyPoint(inv, Vec3(ndcX, ndcY, z))
            if (kotlin.math.abs(r[3]) < 1e-9f) return null
            return Vec3(r[0] / r[3], r[1] / r[3], r[2] / r[3])
        }
        val near = unproject(-1f) ?: return null
        val far = unproject(1f) ?: return null
        val dir = far - near
        fun hitPlane(y: Float): Vec3? {
            if (kotlin.math.abs(dir.y) < 1e-9f) return null
            val t = (y - near.y) / dir.y
            return if (t < 0f) null else near + dir * t
        }
        return if (orientation == RobotOrientation.UPRIGHT) {
            hitPlane(ROBOT_HEIGHT_M)?.takeIf { it.x in BIN_X && it.z in BIN_Z }
                ?: hitPlane(BODY_TOP_M)?.takeIf { kotlin.math.hypot(it.x, it.z) <= BODY_RADIUS_M }
        } else {
            hitPlane(0f)?.takeIf { kotlin.math.hypot(it.x, it.z) <= BODY_RADIUS_M }
        }
    }

    /** Nearest part on the face that is up, within 5 cm of a robot-frame point. */
    fun nearestPart(p: Vec3, orientation: RobotOrientation): com.spatialremoteassist.core.model.RobotPart? {
        val up = if (orientation == RobotOrientation.UPRIGHT) com.spatialremoteassist.core.model.PartSide.TOP else com.spatialremoteassist.core.model.PartSide.BOTTOM
        return com.spatialremoteassist.core.model.RobotPart.entries
            .filter { it.side == up }
            .minByOrNull { kotlin.math.hypot(it.local.x - p.x, it.local.z - p.z) }
            ?.takeIf { kotlin.math.hypot(it.local.x - p.x, it.local.z - p.z) <= 0.05f }
    }
}
