package com.spatialremoteassist.core

import com.spatialremoteassist.core.ar.LabelLayout
import com.spatialremoteassist.core.ar.RobotAlignment
import com.spatialremoteassist.core.ar.ScreenSmoother
import com.spatialremoteassist.core.model.Vec3
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class AlignmentTest {

    @Test
    fun `tapping the robot's top puts the centre on the robot, not on the floor behind it`() {
        // Phone 1.2 m up, robot centre 1 m in front on the floor; tap aims at the middle of its top.
        val eye = Vec3(0f, 1.2f, 0f)
        val robotTop = Vec3(0f, RobotAlignment.TOP_HEIGHT_M, 1f)
        val d = robotTop - eye
        val dir = d * (1f / sqrt(d.x * d.x + d.y * d.y + d.z * d.z))
        val centre = assertNotNull(RobotAlignment.centreFromTap(eye, dir, floorY = 0f))
        assertTrue(abs(centre.z - 1f) < 1e-3f, "centre at ${centre.z}")
        assertEquals(0f, centre.y)
        // A floor hit with the same ray would land ~8 cm too far: the error this avoids.
        val floorHit = eye + dir * (-eye.y / dir.y)
        assertTrue(floorHit.z - 1f > 0.07f)
    }

    @Test
    fun `labels never overlap and the most important ones win`() {
        val items = listOf(
            LabelLayout.Item("hud", 500f, 400f, 300f, 40f, priority = 3),
            LabelLayout.Item("fault", 505f, 410f, 320f, 40f, priority = 1),
            LabelLayout.Item("cam", 510f, 405f, 260f, 40f, priority = 5),
            LabelLayout.Item("brush", 495f, 420f, 280f, 40f, priority = 4),
            LabelLayout.Item("extra", 500f, 415f, 200f, 40f, priority = 6),
        )
        val topBar = LabelLayout.Rect(0f, 0f, 1000f, 120f)
        val placed = LabelLayout.place(items, 1000f, 2000f, avoid = listOf(topBar), maxCount = 4)
        assertEquals("fault", placed.first().key)
        assertTrue(placed.size <= 4)
        val rects = placed.map { p ->
            val it = items.first { i -> i.key == p.key }
            LabelLayout.Rect(p.x, p.y, p.x + it.width, p.y + it.height)
        }
        for (i in rects.indices) for (j in rects.indices) if (i != j) assertTrue(!rects[i].overlaps(rects[j], 0f), "overlap ${placed[i].key}/${placed[j].key}")
        rects.forEach { assertTrue(!it.overlaps(topBar, 0f)) }
    }

    @Test
    fun `label positions are smoothed but follow real movement`() {
        val s = ScreenSmoother(alpha = 0.3f, snapPx = 100f)
        s.smooth("a", 100f, 100f)
        val jitter = s.smooth("a", 110f, 100f)
        assertTrue(abs(jitter.first - 103f) < 0.01f, "small jitter damped: ${jitter.first}")
        val jump = s.smooth("a", 400f, 100f)
        assertEquals(400f, jump.first)
    }

    @Test
    fun `a label keeps its side between frames while that side is free`() {
        val item = LabelLayout.Item("a", 500f, 500f, 120f, 30f, 1)
        val first = LabelLayout.place(listOf(item), 1000f, 1000f).single()
        assertEquals(0, first.slot) // below by default
        val above = LabelLayout.place(listOf(item), 1000f, 1000f, preferred = mapOf("a" to 1)).single()
        assertEquals(1, above.slot)
        assertTrue(above.y < 500f)
    }
}
