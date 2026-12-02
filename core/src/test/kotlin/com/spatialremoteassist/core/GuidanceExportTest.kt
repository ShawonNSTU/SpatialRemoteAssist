package com.spatialremoteassist.core

import com.spatialremoteassist.core.guide.RepairProcedure
import com.spatialremoteassist.core.guide.RepairProcedures
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Exports the repair procedures (steps and their exact movements) for the 3D animation pipeline
 * (tools/guidance), so the animations are generated from the same steps the app shows.
 */
class GuidanceExportTest {
    @Test
    fun `procedures export for the animation pipeline`() {
        val json = Json { prettyPrint = true; encodeDefaults = true }
        val text = json.encodeToString(ListSerializer(RepairProcedure.serializer()), RepairProcedures.all)
        val out = File("../tools/guidance/procedures.json")
        out.parentFile.mkdirs()
        out.writeText(text)
        assertTrue(text.contains("\"motions\""))
    }
}
