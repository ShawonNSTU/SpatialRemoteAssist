package com.spatialremoteassist.app.ar

import com.spatialremoteassist.core.guide.RepairProcedures
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The 3D guidance asset must match the procedures the app shows: one clip per step, in order, the
 * same in-hand steps, and the node names the guidance layer shows and hides. If a procedure changes
 * without regenerating the asset (tools/guidance), this fails.
 */
@RunWith(RobolectricTestRunner::class)
class GuidanceAssetTest {
    private val dir = File("src/main/assets/guidance")

    @Test
    fun `every step of every procedure has its clip, in order`() {
        val index = GuideIndex(File(dir, "guide_index.json").readText())
        for (p in RepairProcedures.all) {
            val clips = index.clips[p.id] ?: error("no clips for ${p.id}")
            assertEquals("${p.id} step count", p.steps.size, clips.size)
            p.steps.forEachIndexed { i, s ->
                val c = clips[i]
                assertTrue("${p.id} #$i has length", c.end > c.start + 1f)
                assertEquals("${p.id} #$i in-hand", s.inHand, c.inHand)
                if (i > 0) assertTrue("${p.id} #$i after the previous", c.start >= clips[i - 1].end - 1e-3f)
            }
        }
    }

    @Test
    fun `a clip plays, holds its end, then loops, never leaving the step`() {
        val index = GuideIndex(File(dir, "guide_index.json").readText())
        val c = index.clip("clean-filter", 1)!!
        for (k in 0 until 400) {
            val t = index.timeIn(c, k * 0.05f)
            assertTrue(t >= c.start && t < c.end)
        }
        assertEquals(c.start, index.timeIn(c, 0f), 1e-4f)
    }

    @Test
    fun `asset has one animation covering every clip and the parts the layer needs`() {
        val bytes = File(dir, "vr7000_guide.glb").readBytes()
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0x46546C67, b.getInt(0)) // "glTF"
        val jsonLength = b.getInt(12)
        val gltf = JSONObject(String(bytes, 20, jsonLength))
        val names = (0 until gltf.getJSONArray("nodes").length()).map { gltf.getJSONArray("nodes").getJSONObject(it).optString("name") }.toSet()
        listOf("hand_mesh", "body_lid", "part_dustbin", "ghost_dustbin", "part_brush", "ghost_brush_cover", "ghost_body", "fx_ripple_0", "fx_chevron_0")
            .forEach { assertTrue("node $it", it in names) }
        val anims = gltf.getJSONArray("animations")
        assertEquals(1, anims.length())
        val accessors = gltf.getJSONArray("accessors")
        val samplers = anims.getJSONObject(0).getJSONArray("samplers")
        val maxT = (0 until samplers.length()).maxOf { accessors.getJSONObject(samplers.getJSONObject(it).getInt("input")).getJSONArray("max").getDouble(0) }
        val index = GuideIndex(File(dir, "guide_index.json").readText())
        val lastEnd = index.clips.values.flatten().maxOf { it.end }
        assertTrue("animation ($maxT s) covers all clips ($lastEnd s)", maxT >= lastEnd - 0.05)
    }
}
