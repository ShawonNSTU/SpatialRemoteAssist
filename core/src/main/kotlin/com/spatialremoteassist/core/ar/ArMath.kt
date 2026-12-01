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
    const val ROBOT_HEIGHT_M = 0.10f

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
}
