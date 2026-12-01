package com.spatialremoteassist.core

import com.spatialremoteassist.core.ar.RobotFinder
import com.spatialremoteassist.core.ar.RobotLock
import com.spatialremoteassist.core.ar.RobotSpec
import com.spatialremoteassist.core.model.Vec3
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Synthetic depth clouds of a room: floor, the robot, and things that are not the robot. */
class RobotFinderTest {
    private val spec = RobotSpec.ROUND_WITH_TURRET
    private val floorY = -1.32f
    private val cameraY = 0f

    private fun room(
        robot: Vec3?, yaw: Float = 0f, rnd: Random = Random(7), noise: Float = 0.008f,
        visible: (Float, Float) -> Boolean = { _, _ -> true }, extras: List<Vec3> = emptyList(),
    ): List<Vec3> {
        val pts = ArrayList<Vec3>()
        fun n() = (rnd.nextFloat() - 0.5f) * 2 * noise
        var x = -1.2f
        while (x < 1.2f) {
            var z = -2.4f
            while (z < -0.3f) {
                val onRobot = robot != null && hypot(x - robot.x, z - robot.z) < spec.radiusM
                if (!onRobot) pts += Vec3(x, floorY + n(), z)
                else if (visible(x, z)) {
                    // Robot frame: rotate into the robot's local axes to find the turret.
                    val lx = x - robot.x; val lz = z - robot.z
                    val fx = lx * cos(-yaw) + lz * sin(-yaw)
                    val fz = -lx * sin(-yaw) + lz * cos(-yaw)
                    val turret = fx in -0.078f..0.078f && fz in -0.168f..-0.07f
                    val h = if (turret) spec.turretHeightM else spec.topHeightM
                    pts += Vec3(x, floorY + h + n(), z)
                }
                z += 0.012f
            }
            x += 0.012f
        }
        return pts + extras
    }

    @Test
    fun `finds the robot's centre within 3 cm and its front from the turret`() {
        val robot = Vec3(0.25f, floorY, -1.1f)
        for (yaw in listOf(0f, 1.2f, -2.3f, 3f)) {
            val d = assertNotNull(RobotFinder.find(room(robot, yaw), cameraY, spec), "yaw $yaw")
            assertTrue(hypot(d.centre.x - robot.x, d.centre.z - robot.z) < 0.03f, "centre off at yaw $yaw: ${d.centre}")
            assertEquals(floorY, d.floorY, 0.015f)
            val found = assertNotNull(d.yaw, "front not found at yaw $yaw")
            assertTrue(RobotLock.angleBetween(found, yaw) < 0.3f, "front $found vs $yaw")
        }
    }

    @Test
    fun `finds the centre when only half the robot is in view`() {
        val robot = Vec3(0f, floorY, -1f)
        val d = assertNotNull(RobotFinder.find(room(robot, visible = { x, _ -> x > robot.x - 0.03f }), cameraY, spec))
        assertTrue(hypot(d.centre.x - robot.x, d.centre.z - robot.z) < 0.05f, "centre ${d.centre}")
    }

    @Test
    fun `ignores an empty floor and objects of the wrong size`() {
        assertNull(RobotFinder.find(room(null), cameraY, spec))
        // A 60 cm low box at the robot's height: too big to be the robot.
        val box = ArrayList<Vec3>()
        var x = -0.6f
        while (x < 0f) { var z = -1.8f; while (z < -1.2f) { box += Vec3(x, floorY + 0.1f, z); z += 0.012f }; x += 0.012f }
        assertNull(RobotFinder.find(room(null, extras = box), cameraY, spec))
        // A shoe-sized lump: too small.
        val shoe = (0 until 40).map { Vec3(0.5f + (it % 8) * 0.012f, floorY + 0.09f, -1f + (it / 8) * 0.012f) }
        assertNull(RobotFinder.find(room(null, extras = shoe), cameraY, spec))
    }

    @Test
    fun `floor is found even when the robot fills much of the view`() {
        val robot = Vec3(0f, floorY, -0.9f)
        val pts = room(robot).filter { hypot(it.x - robot.x, it.z - robot.z) < 0.45f }
        assertEquals(floorY, assertNotNull(RobotFinder.estimateFloor(pts, cameraY)), 0.015f)
    }

    @Test
    fun `placement needs agreeing detections and ignores a stray one`() {
        val lock = RobotLock(needed = 3)
        val a = RobotFinder.Detection(Vec3(0f, floorY, -1f), floorY, 0.5f, 0.8f)
        val stray = RobotFinder.Detection(Vec3(0.6f, floorY, -1.4f), floorY, null, 0.6f)
        assertNull(lock.offer(a))
        assertNull(lock.offer(stray))
        assertNull(lock.offer(a.copy(centre = Vec3(0.01f, floorY, -1.01f))))
        assertNull(lock.offer(a.copy(centre = Vec3(-0.01f, floorY, -0.99f))))
        val settled = assertNotNull(lock.offer(a))
        assertTrue(hypot(settled.centre.x, settled.centre.z + 1f) < 0.015f)
        assertEquals(0.5f, assertNotNull(settled.yaw), 0.05f)
    }
}
