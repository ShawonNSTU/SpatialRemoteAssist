package com.spatialremoteassist.core

import com.spatialremoteassist.core.ar.AnchorStabilizer
import com.spatialremoteassist.core.ar.ArMath
import com.spatialremoteassist.core.ar.LabelLayout
import com.spatialremoteassist.core.ar.RobotPlacement
import com.spatialremoteassist.core.ar.RobotShape
import com.spatialremoteassist.core.model.Vec3
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.tan
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Does the AR stay put? A technician's hands shake and they walk around; the robot estimates
 * (marker, learned lid, depth) jitter every frame. The overlay must stay glued to the robot.
 */
class StabilityTest {
    private val truth = RobotPlacement(0.2f, -1.0f, -1.1f, 0.6f)
    private fun gauss(r: Random) = (r.nextFloat() + r.nextFloat() + r.nextFloat() - 1.5f) * 2f // ~N(0,1)

    private fun noisy(t: RobotPlacement, r: Random, posSd: Float = 0.01f, yawSd: Float = 0.035f) =
        RobotPlacement(t.x + gauss(r) * posSd, t.y + gauss(r) * 0.004f, t.z + gauss(r) * posSd, t.yaw + gauss(r) * yawSd)

    @Test
    fun `jittery estimates place it once and then it never moves`() {
        val s = AnchorStabilizer()
        val r = Random(1)
        var changes = 0
        repeat(30 * 20) { if (s.offer(noisy(truth, r)) != null) changes++ } // 20 s at 30 fps
        val p = assertNotNull(s.placement)
        assertEquals(1, changes, "placement changed $changes times")
        assertTrue(hypot(p.x - truth.x, p.z - truth.z) < 0.015f, "placed ${hypot(p.x - truth.x, p.z - truth.z)} m off")
        assertTrue(AnchorStabilizer.angleBetween(p.yaw, truth.yaw) < 0.06f)
    }

    @Test
    fun `stray detections and a small steady bias do not move it`() {
        val s = AnchorStabilizer()
        val r = Random(2)
        repeat(10) { s.offer(noisy(truth, r)) }
        val placed = assertNotNull(s.placement)
        var changes = 0
        repeat(600) { i ->
            val e = when {
                i % 9 == 0 -> RobotPlacement(truth.x + 0.4f, truth.y, truth.z - 0.3f, 2f) // a chair, a bad frame
                else -> noisy(truth.copy(x = truth.x + 0.018f), r, posSd = 0.004f) // 1.8 cm steady bias
            }
            if (s.offer(e) != null) changes++
        }
        assertEquals(0, changes)
        assertEquals(placed, s.placement)
    }

    @Test
    fun `a real move of the robot is followed quickly and exactly once`() {
        val s = AnchorStabilizer()
        val r = Random(3)
        repeat(30) { s.offer(noisy(truth, r)) }
        val moved = truth.copy(x = truth.x + 0.1f, yaw = truth.yaw + 0.3f) // pushed 10 cm and turned
        var framesToFollow = -1
        var changes = 0
        for (i in 0 until 90) {
            if (s.offer(noisy(moved, r)) != null) { changes++; if (framesToFollow < 0) framesToFollow = i + 1 }
        }
        assertEquals(1, changes)
        assertTrue(framesToFollow in 1..15, "followed after $framesToFollow frames") // under half a second
        val p = s.placement!!
        assertTrue(hypot(p.x - moved.x, p.z - moved.z) < 0.015f)
    }

    /** Camera walking round the robot with hand shake: where is the outline drawn vs the real robot? */
    @Test
    fun `outline and labels stay glued to the robot while the camera shakes and walks`() {
        val w = 1600; val h = 2560
        val proj = perspective(60.0, w.toFloat() / h)
        val s = AnchorStabilizer()
        val r = Random(4)
        var worstPx = 0f
        var slotChanges = 0
        var prevSlots: Map<String, Int> = emptyMap()
        val outline = RobotShape.outline().filterIndexed { i, _ -> i % 4 == 0 }
        for (frame in 0 until 30 * 15) {
            s.offer(noisy(truth, r))
            val placed = s.placement ?: continue
            // Walk a quarter circle around the robot at 1.1 m, held ~1 m up, with hand shake.
            val t = frame / 30f
            val a = 0.4f + t * 0.1f
            val eye = Vec3(truth.x + 1.1f * sin(a) + gauss(r) * 0.01f, truth.y + 1.0f + gauss(r) * 0.01f, truth.z + 1.1f * cos(a) + gauss(r) * 0.01f)
            val target = Vec3(truth.x + gauss(r) * 0.03f, truth.y + 0.05f, truth.z + gauss(r) * 0.03f)
            val view = lookAtView(eye, target)
            fun world(pl: RobotPlacement, lx: Float, ly: Float, lz: Float) =
                ArMath.multiply(ArMath.multiply(ArMath.translation(Vec3(pl.x, pl.y, pl.z)), ArMath.rotationY(pl.yaw)), ArMath.translation(Vec3(lx, ly, lz)))
                    .let { Vec3(it[12], it[13], it[14]) }
            // The camera image and the overlay use the same camera pose each frame (ARCore does
            // this), so the only possible error is the placement's own error.
            for (o in outline) {
                val drawn = ArMath.project(world(placed, o[0], 0.097f, o[1]), view, proj, w, h)
                val real = ArMath.project(world(truth, o[0], 0.097f, o[1]), view, proj, w, h)
                if (drawn.visible && real.visible) worstPx = maxOf(worstPx, hypot(drawn.x - real.x, drawn.y - real.y))
            }
            // Labels for three parts: they must not hop between sides as the camera shakes.
            val items = listOf("bin" to Vec3(0f, 0.1f, -0.02f), "filter" to Vec3(0f, 0.1f, -0.085f), "bumper" to Vec3(0f, 0.05f, 0.182f)).map { (k, l) ->
                val sp = ArMath.project(world(placed, l.x, l.y, l.z), view, proj, w, h)
                LabelLayout.Item(k, sp.x, sp.y, 300f, 70f, 1)
            }
            val placedLabels = LabelLayout.place(items, w.toFloat(), h.toFloat(), preferred = prevSlots)
            val slots = placedLabels.associate { it.key to it.slot }
            if (prevSlots.isNotEmpty()) slotChanges += slots.count { (k, v) -> prevSlots[k] != null && prevSlots[k] != v }
            prevSlots = slots
        }
        // 1.5 cm of placement error at about 1.4 m is about 20 px on a 2560 px tall tablet screen.
        assertTrue(worstPx < 30f, "outline drawn up to $worstPx px off the robot")
        assertTrue(slotChanges <= 3, "labels jumped sides $slotChanges times")
    }

    private fun perspective(fovYDeg: Double, aspect: Float, near: Float = 0.05f, far: Float = 30f): FloatArray {
        val f = 1f / tan(Math.toRadians(fovYDeg / 2)).toFloat()
        return FloatArray(16).also {
            it[0] = f / aspect; it[5] = f; it[10] = (far + near) / (near - far); it[11] = -1f; it[14] = 2 * far * near / (near - far)
        }
    }

    private fun lookAtView(eye: Vec3, target: Vec3): FloatArray {
        var f = target - eye
        f = f * (1f / kotlin.math.sqrt(f.x * f.x + f.y * f.y + f.z * f.z))
        fun cross(a: Vec3, b: Vec3) = Vec3(a.y * b.z - a.z * b.y, a.z * b.x - a.x * b.z, a.x * b.y - a.y * b.x)
        var right = cross(f, Vec3(0f, 1f, 0f))
        right = right * (1f / kotlin.math.sqrt(right.x * right.x + right.y * right.y + right.z * right.z))
        val up = cross(right, f)
        val pose = floatArrayOf(right.x, right.y, right.z, 0f, up.x, up.y, up.z, 0f, -f.x, -f.y, -f.z, 0f, eye.x, eye.y, eye.z, 1f)
        return ArMath.invert(pose)!!
    }

    @Suppress("unused") private val unusedPi = PI
}
