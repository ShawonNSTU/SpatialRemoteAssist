package com.spatialremoteassist.core

import com.spatialremoteassist.core.ar.DepthCloud
import com.spatialremoteassist.core.ar.RobotFinder
import com.spatialremoteassist.core.ar.RobotSpec
import com.spatialremoteassist.core.model.Vec3
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * End to end on rendered depth images, the way the tablet sees the scene in the field photos: the
 * robot (flat front) pushed against its dock, a power adapter and cables nearby, filmed from
 * different heights and angles. Depth is blurred, noisy and has holes like ARCore's.
 * Exercises the pixel-to-world conversion (DepthCloud) and the finder together.
 */
class DepthSceneTest {
    private val spec = RobotSpec.POWERBOT
    private val floorY = -1.05f

    private data class Scene(val robot: Vec3?, val yaw: Float, val dock: Boolean = true)

    /** Height of whatever is on the floor at (x, z). */
    private fun height(s: Scene, x: Float, z: Float): Float {
        var h = 0f
        val c = s.robot ?: Vec3(0.1f, floorY, -0.9f)
        val dx = x - c.x; val dz = z - c.z
        val front = dx * sin(s.yaw) + dz * cos(s.yaw)
        val side = dx * cos(s.yaw) - dz * sin(s.yaw)
        val r = spec.radiusM
        // POWERbot VR7000: round back, straight front 18 cm ahead of the back's centre.
        val onRobot = (front <= 0f && hypot(dx, dz) < r) || (front in 0f..0.178f && abs(side) < r)
        if (s.robot != null && onRobot) h = if (abs(side) < 0.055f && front in -0.11f..0.07f) 0.1f else 0.097f
        // Charging dock against the robot's straight front.
        if (s.dock && front in 0.178f..0.30f && abs(side) < 0.17f) h = maxOf(h, 0.12f)
        // Power adapter on the floor.
        if (x in c.x + 0.4f..c.x + 0.46f && z in c.z - 0.45f..c.z - 0.33f) h = maxOf(h, 0.035f)
        // Cables.
        if (abs(x - (c.x + 0.25f + 0.1f * sin(z * 6f))) < 0.006f) h = maxOf(h, 0.008f)
        return h
    }

    private fun lookAt(eye: Vec3, target: Vec3): FloatArray {
        var f = target - eye
        f = f * (1f / sqrt(f.x * f.x + f.y * f.y + f.z * f.z))
        val hint = if (abs(f.y) > 0.98f) Vec3(0f, 0f, -1f) else Vec3(0f, 1f, 0f)
        fun cross(a: Vec3, b: Vec3) = Vec3(a.y * b.z - a.z * b.y, a.z * b.x - a.x * b.z, a.x * b.y - a.y * b.x)
        var right = cross(f, hint)
        right = right * (1f / sqrt(right.x * right.x + right.y * right.y + right.z * right.z))
        val up = cross(right, f)
        return floatArrayOf(right.x, right.y, right.z, 0f, up.x, up.y, up.z, 0f, -f.x, -f.y, -f.z, 0f, eye.x, eye.y, eye.z, 1f)
    }

    /** ARCore-like depth image (mm along the camera axis) of the scene from [pose]. */
    private fun render(s: Scene, pose: FloatArray, w: Int, h: Int, lens: DepthCloud.Lens, rnd: Random): IntArray {
        val out = IntArray(w * h)
        for (v in 0 until h) for (u in 0 until w) {
            val a = (u + 0.5f - lens.cx) / lens.fx
            val b = -(v + 0.5f - lens.cy) / lens.fy
            // World direction for camera (a, b, -1); depth along the axis is t.
            val dx = pose[0] * a + pose[4] * b - pose[8]
            val dy = pose[1] * a + pose[5] * b - pose[9]
            val dz = pose[2] * a + pose[6] * b - pose[10]
            var t = 0.15f
            var hit = 0f
            while (t < 4f) {
                val x = pose[12] + dx * t; val y = pose[13] + dy * t; val z = pose[14] + dz * t
                if (y <= floorY + height(s, x, z)) { hit = t; break }
                t += 0.003f
            }
            out[v * w + u] = if (hit == 0f) 0 else (hit * 1000f).toInt()
        }
        // ARCore's depth is smoothed (edges blur), noisy, and has holes (glossy, dark surfaces).
        val blurred = IntArray(w * h)
        for (v in 0 until h) for (u in 0 until w) {
            var sum = 0; var n = 0
            for (j in -1..1) for (i in -1..1) {
                val uu = u + i; val vv = v + j
                if (uu in 0 until w && vv in 0 until h && out[vv * w + uu] > 0) { sum += out[vv * w + uu]; n++ }
            }
            val d = if (n == 0) 0 else sum / n
            blurred[v * w + u] = when {
                d == 0 -> 0
                rnd.nextFloat() < 0.12f -> 0
                else -> (d * (1f + (rnd.nextFloat() - 0.5f) * 0.016f)).toInt()
            }
        }
        return blurred
    }

    private fun find(s: Scene, eye: Vec3, target: Vec3, seed: Int = 3): RobotFinder.Result {
        val w = 160; val h = 120
        val fx = w / (2 * tan(Math.toRadians(32.0)).toFloat())
        val lens = DepthCloud.Lens(fx, fx, w / 2f, h / 2f)
        val pose = lookAt(eye, target)
        val depth = render(s, pose, w, h, lens, Random(seed))
        val points = DepthCloud.unproject(w, h, lens, pose, step = 1) { u, v -> depth[v * w + u] }
        return RobotFinder.search(points, eye.y, spec, camera = eye)
    }

    @Test
    fun `finds the robot against its dock from the angles a technician holds the tablet`() {
        val robot = Vec3(0.1f, floorY, -0.9f)
        val views = listOf(
            Vec3(0.1f, 0f, -0.75f) to robot, // almost straight down, like the field photo
            Vec3(0.1f, 0f, 0f) to robot, // standing back, about 45 degrees
            Vec3(-0.5f, -0.2f, -0.2f) to robot, // from the side, lower
            Vec3(0.3f, 0.1f, 0.1f) to Vec3(0.25f, floorY, -0.9f), // robot off-centre in the view
        )
        val errors = ArrayList<Float>()
        for (yaw in listOf(1.57f, 0.4f, -2.2f, 3.0f, -0.9f)) {
            val scene = Scene(robot, yaw)
            views.forEachIndexed { i, (eye, target) ->
                val r = find(scene, eye, target)
                val d = assertNotNull(r.detection, "view $i yaw $yaw: ${r.miss}")
                errors += hypot(d.centre.x - robot.x, d.centre.z - robot.z)
                assertTrue(abs(d.floorY - floorY) < 0.02f, "view $i: floor ${d.floorY}")
            }
        }
        // Found in every view; within 4 cm in nearly all. The worst case is the dock between
        // the camera and the robot (up to about 15 cm off with the D-shaped VR7000); placement
        // waits for several agreeing detections, and the learned lid or the marker, when
        // available, give the exact pose instead.
        val good = errors.count { it < 0.04f }
        assertTrue(good >= errors.size * 0.85f, "only $good/${errors.size} within 4 cm: $errors")
        assertTrue(errors.max() < 0.16f, "worst ${errors.max()}")
    }

    @Test
    fun `the dock, adapter and cables alone are not taken for the robot`() {
        val r = find(Scene(null, 1.57f), Vec3(0.1f, 0f, -0.3f), Vec3(0.1f, floorY, -0.9f))
        assertNull(r.detection, "found ${r.detection}")
    }
}
