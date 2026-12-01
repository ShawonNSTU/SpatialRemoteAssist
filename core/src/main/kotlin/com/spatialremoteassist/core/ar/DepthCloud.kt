package com.spatialremoteassist.core.ar

import com.spatialremoteassist.core.model.Vec3

/**
 * Turns an ARCore depth image (millimetres along the camera axis, in the camera image's
 * orientation) into world points. Camera axes follow ARCore's Camera.getPose(): +X right and +Y up
 * in the image, -Z forward; image u goes right and v goes down.
 */
object DepthCloud {
    data class Lens(val fx: Float, val fy: Float, val cx: Float, val cy: Float) {
        /** The camera image's lens values, rescaled to a depth image of another size. */
        fun scaledTo(fromW: Int, fromH: Int, toW: Int, toH: Int): Lens {
            val sx = toW.toFloat() / fromW; val sy = toH.toFloat() / fromH
            return Lens(fx * sx, fy * sy, cx * sx, cy * sy)
        }
    }

    /**
     * [depthMm] reads one pixel (0 = no depth). [pose] is the camera's column-major 4x4 world
     * matrix (Pose.toMatrix). Every [step]th pixel is used; depths outside [minMm]..[maxMm] are dropped.
     */
    /** True when depth changes sharply around (u, v): an edge, where depth can't be trusted. */
    inline fun jump(mm: Int, u: Int, v: Int, width: Int, height: Int, depthMm: (Int, Int) -> Int): Boolean {
        val limit = mm * 0.025f + 8
        if (u > 0 && u < width - 1) {
            val l = depthMm(u - 1, v); val r = depthMm(u + 1, v)
            if (l > 0 && r > 0 && kotlin.math.abs(r - l) > 2 * limit) return true
        }
        if (v > 0 && v < height - 1) {
            val t = depthMm(u, v - 1); val b = depthMm(u, v + 1)
            if (t > 0 && b > 0 && kotlin.math.abs(b - t) > 2 * limit) return true
        }
        return false
    }

    inline fun unproject(
        width: Int, height: Int, lens: Lens, pose: FloatArray,
        step: Int = maxOf(1, width / 128), minMm: Int = 150, maxMm: Int = 3500,
        depthMm: (u: Int, v: Int) -> Int,
    ): List<Vec3> {
        val out = ArrayList<Vec3>((width / step + 1) * (height / step + 1))
        var v = 0
        while (v < height) {
            var u = 0
            while (u < width) {
                val mm = depthMm(u, v)
                // Skip "flying pixels": smoothed depth across an object's edge invents points
                // hanging in mid-air between the object and what's behind it.
                if (mm in minMm..maxMm && !jump(mm, u, v, width, height, depthMm)) {
                    val z = mm / 1000f
                    val x = (u + 0.5f - lens.cx) / lens.fx * z
                    val y = -(v + 0.5f - lens.cy) / lens.fy * z
                    val lz = -z
                    out += Vec3(
                        pose[0] * x + pose[4] * y + pose[8] * lz + pose[12],
                        pose[1] * x + pose[5] * y + pose[9] * lz + pose[13],
                        pose[2] * x + pose[6] * y + pose[10] * lz + pose[14],
                    )
                }
                u += step
            }
            v += step
        }
        return out
    }
}
