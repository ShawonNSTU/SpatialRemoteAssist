package com.spatialremoteassist.app.ar

import com.spatialremoteassist.core.model.RobotPart
import org.junit.Test
import java.io.File
import kotlin.test.assertTrue

class RobotGeometryTest {
    @Test
    fun `POWERbot model has the real robot's size and every highlighted part`() {
        val meshes = RobotGeometry.powerbot()
        var minY = Float.MAX_VALUE; var maxY = -Float.MAX_VALUE; var maxR = 0f
        val obj = StringBuilder()
        var base = 1
        meshes.forEachIndexed { i, m ->
            obj.append("o mesh$i\n")
            val c = m.color
            obj.append("# color ${c[0]} ${c[1]} ${c[2]}\n")
            val p = m.positions
            for (v in 0 until m.vertexCount) {
                val x = p.get(v * 3); val y = p.get(v * 3 + 1); val z = p.get(v * 3 + 2)
                minY = minOf(minY, y); maxY = maxOf(maxY, y); maxR = maxOf(maxR, kotlin.math.hypot(x, z))
                obj.append("v $x $y $z\n")
            }
            for (t in 0 until m.vertexCount / 3) obj.append("f ${base + t * 3} ${base + t * 3 + 1} ${base + t * 3 + 2}\n")
            base += m.vertexCount
        }
        File("build/powerbot.obj").writeText(obj.toString())
        assertTrue(minY >= 0f, "nothing below the floor")
        assertTrue(maxY in 0.16f..0.17f, "dust bin top at $maxY")
        assertTrue(maxR in 0.18f..0.2f, "body radius $maxR")
        val parts = meshes.mapNotNull { it.part }.toSet()
        listOf(RobotPart.MAIN_BRUSH, RobotPart.DUSTBIN, RobotPart.NAV_CAMERA, RobotPart.LEFT_WHEEL, RobotPart.CASTER_WHEEL)
            .forEach { assertTrue(it in parts, "$it has a mesh") }
    }
}
