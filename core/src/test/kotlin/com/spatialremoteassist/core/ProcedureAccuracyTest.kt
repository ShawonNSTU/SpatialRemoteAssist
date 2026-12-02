package com.spatialremoteassist.core

import com.spatialremoteassist.core.guide.MotionKind
import com.spatialremoteassist.core.guide.OwnerAction
import com.spatialremoteassist.core.guide.RepairProcedures
import com.spatialremoteassist.core.guide.RobotOrientation
import com.spatialremoteassist.core.guide.Verification
import com.spatialremoteassist.core.model.RobotPart
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The repair procedures must make physical sense, step by step, on the real VR7000. */
class ProcedureAccuracyTest {
    private val all = RepairProcedures.all

    @Test
    fun `upside-down work happens only after turning the robot over, and it ends upright`() {
        for (p in all) {
            var flipped = false
            for (s in p.steps) {
                val m = s.motions.map { it.kind }
                if (MotionKind.FLIP_OVER in m) { assertTrue(!flipped, "${p.id}: flipped twice"); flipped = true; continue }
                if (MotionKind.FLIP_BACK in m) { assertTrue(flipped, "${p.id}: turned back without being over"); flipped = false; continue }
                val needsFlipped = s.orientation == RobotOrientation.FLIPPED
                assertEquals(needsFlipped, flipped, "${p.id} · \"${s.title}\" expects the robot ${s.orientation}")
            }
            assertTrue(!flipped, "${p.id}: ends with the robot upside down")
        }
    }

    @Test
    fun `the emergency switch is off for every hands-on cleaning step and back on before a test`() {
        for (p in all) {
            var off = false
            var everOff = false
            for (s in p.steps) {
                s.motions.firstOrNull { it.kind == MotionKind.SWITCH }?.let { sw ->
                    off = sw.label.endsWith("OFF"); if (off) everOff = true
                }
                val handsOn = s.motions.any { it.kind in setOf(MotionKind.LIFT_OUT, MotionKind.CLEAN, MotionKind.DETACH) } && !s.inHand
                if (handsOn && p.id != "clear-obstruction" && p.steps.indexOf(s) > 0 && everOff) assertTrue(off, "${p.id} · \"${s.title}\" with the switch on")
                if (s.verification != Verification.USER_CONFIRM) assertTrue(!off, "${p.id} · test while switched off")
            }
            assertTrue(!off, "${p.id}: left switched off")
        }
        // The manual's cleaning procedures all start by switching off.
        listOf("clean-filter", "clean-main-brush", "clean-caster-wheel", "wipe-cliff-sensors").forEach { id ->
            assertTrue(RepairProcedures.byId(id)!!.steps.first().motions.first().kind == MotionKind.SWITCH, "$id must start by switching off")
        }
    }

    @Test
    fun `every movement is on the robot, at the part it is about`() {
        for (p in all) for (s in p.steps) for (m in s.motions) {
            if (m.kind in setOf(MotionKind.INSPECT, MotionKind.PICK_UP)) continue // the robot's path, in front of it
            val a = m.at
            assertTrue(abs(a.x) <= 0.175f && a.z in -0.175f..0.19f && a.y in -0.001f..0.11f, "${p.id} · ${m.label} at $a is off the robot")
            assertTrue(m.dir.let { abs(it.x) + abs(it.y) + abs(it.z) } > 0.5f, "${p.id} · ${m.label} has no direction")
            if (m.kind in setOf(MotionKind.SWITCH, MotionKind.FLIP_OVER, MotionKind.FLIP_BACK, MotionKind.RESTART)) continue
            val d = kotlin.math.hypot(a.x - s.part.local.x, a.z - s.part.local.z)
            assertTrue(d < 0.13f || s.part == RobotPart.LEFT_WHEEL, "${p.id} · ${m.label} is ${d} m from the ${s.part.displayName}")
        }
    }

    @Test
    fun `steps say where they come from and hands-on steps have something to show`() {
        for (p in all) for (s in p.steps) {
            if (s.ownerAction != OwnerAction.NONE) assertTrue(s.motions.isNotEmpty(), "${p.id} · \"${s.title}\" has no motion")
            if (s.motions.any { it.kind !in setOf(MotionKind.FLIP_BACK, MotionKind.RESTART, MotionKind.INSPECT) } && p.id != "clear-obstruction")
                assertTrue(s.source.isNotBlank(), "${p.id} · \"${s.title}\" has no source")
        }
    }

    @Test
    fun `the dustbin goes back in after it was taken out, and every marked part has a procedure`() {
        for (p in all) {
            val out = p.steps.indexOfFirst { it.title == "Take out the dustbin" }
            if (out >= 0) assertTrue(p.steps.drop(out).any { it.title == "Put the dustbin back" }, "${p.id}: dustbin never refitted")
        }
        RobotPart.entries.filter { it != RobotPart.BATTERY }.forEach { assertNotNull(RepairProcedures.forPart(it), "no procedure for $it") }
    }
}
