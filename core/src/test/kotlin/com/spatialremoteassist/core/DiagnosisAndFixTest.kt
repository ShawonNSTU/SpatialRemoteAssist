package com.spatialremoteassist.core

import com.spatialremoteassist.core.diagnosis.Confidence
import com.spatialremoteassist.core.diagnosis.DiagnosisEngine
import com.spatialremoteassist.core.diagnosis.FaultCause
import com.spatialremoteassist.core.diagnosis.PartStatus
import com.spatialremoteassist.core.guide.FixStatus
import com.spatialremoteassist.core.guide.GuidedFixSession
import com.spatialremoteassist.core.guide.PhysicalWorld
import com.spatialremoteassist.core.guide.RepairProcedures
import com.spatialremoteassist.core.guide.Verification
import com.spatialremoteassist.core.model.RobotError
import com.spatialremoteassist.core.model.RobotPart
import com.spatialremoteassist.core.smartthings.SmartThingsRobotGateway
import com.spatialremoteassist.core.sound.SoundAnalyzer
import com.spatialremoteassist.core.sound.SoundVerdict
import com.spatialremoteassist.core.virtual.VirtualFault
import com.spatialremoteassist.core.virtual.VirtualRobotAudio
import com.spatialremoteassist.core.virtual.VirtualRobotVacuum
import com.spatialremoteassist.core.virtual.VirtualSmartThingsBackend
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DiagnosisAndFixTest {
    private val engine = DiagnosisEngine()

    private suspend fun snapshotFor(fault: VirtualFault, active: Boolean = true) =
        VirtualSmartThingsBackend(VirtualRobotVacuum(fault, active), latencyMs = 0L..0L).let { b ->
            SmartThingsRobotGateway(b, b.deviceId).fetchSnapshot()
        }

    @Test
    fun `brush tangle ranks first with caster as a secondary suspect`() = runTest {
        val d = engine.diagnose(snapshotFor(VirtualFault.BRUSH_TANGLE))
        val primary = assertNotNull(d.primary)
        assertEquals(FaultCause.BRUSH_TANGLE, primary.cause)
        assertTrue(primary.percent >= 85, "got ${primary.percent}")
        assertEquals(Confidence.HIGH, d.confidence)
        assertEquals("Main brush is jammed", d.headline)
        assertTrue(d.detail.startsWith("Brush motor current"))
        val caster = d.causes.first { it.cause == FaultCause.CASTER_BLOCKED }
        assertTrue(caster.percent in 30..50, "caster ${caster.percent}")
        assertTrue(d.needsFlip)
        assertEquals(PartStatus.Level.FAULT, d.parts.first { it.part == RobotPart.MAIN_BRUSH }.level)
        assertEquals(PartStatus.Level.WARN, d.parts.first { it.part == RobotPart.FILTER }.level)
    }

    @Test
    fun `each virtual fault maps to the right cause`() = runTest {
        val expected = mapOf(
            VirtualFault.WHEEL_HAIR to FaultCause.WHEEL_HAIR,
            VirtualFault.CAMERA_BLOCKED to FaultCause.CAMERA_OBSTRUCTED,
            VirtualFault.FILTER_CLOGGED to FaultCause.FILTER_CLOGGED,
            VirtualFault.CLIFF_SENSOR_DIRTY to FaultCause.CLIFF_SENSOR_DIRTY,
        )
        expected.forEach { (fault, cause) ->
            assertEquals(cause, engine.diagnose(snapshotFor(fault)).primary?.cause, "for $fault")
        }
    }

    @Test
    fun `healthy robot has no primary cause`() = runTest {
        val d = engine.diagnose(snapshotFor(VirtualFault.NONE, active = false))
        assertNull(d.primary)
        assertEquals("No problems found", d.headline)
    }

    @Test
    fun `sound check separates grinding from a healthy motor`() {
        val tangled = SoundAnalyzer.analyze(VirtualRobotAudio.render(VirtualFault.BRUSH_TANGLE, true), 16_000)
        val healthy = SoundAnalyzer.analyze(VirtualRobotAudio.render(VirtualFault.BRUSH_TANGLE, false), 16_000)
        assertEquals(SoundVerdict.GRINDING, tangled.verdict)
        assertEquals(SoundVerdict.NORMAL, healthy.verdict)
        assertEquals(10, tangled.envelope.size)
        assertEquals(SoundVerdict.TOO_QUIET, SoundAnalyzer.analyze(ShortArray(32_000), 16_000).verdict)
    }

    @Test
    fun `grinding sound raises brush tangle and lowers motor wear`() = runTest {
        val s = snapshotFor(VirtualFault.BRUSH_TANGLE)
        val sound = SoundAnalyzer.analyze(VirtualRobotAudio.render(VirtualFault.BRUSH_TANGLE, true), 16_000)
        val without = engine.diagnose(s).causes.first { it.cause == FaultCause.BRUSH_TANGLE }.probability
        val with = engine.diagnose(s, sound).causes.first { it.cause == FaultCause.BRUSH_TANGLE }
        assertTrue(with.probability > without)
        assertTrue(with.evidence.any { "grinding" in it })
    }

    @Test
    fun `every fixable cause has a procedure`() {
        FaultCause.entries.mapNotNull { it.procedureId }.forEach { assertNotNull(RepairProcedures.byId(it), it) }
    }

    private fun TestScope.virtualRig(): Pair<VirtualRobotVacuum, SmartThingsRobotGateway> {
        val clock = { testScheduler.currentTime }
        val robot = VirtualRobotVacuum(VirtualFault.BRUSH_TANGLE, true, clock = clock)
        val backend = VirtualSmartThingsBackend(robot, latencyMs = 0L..0L, clock = clock)
        backgroundScope.launch { while (true) { delay(500); robot.tick(0.5f) } }
        return robot to SmartThingsRobotGateway(backend, backend.deviceId, clock)
    }

    @Test
    fun `guided fix on the virtual robot ends with a passing self test`() = runTest {
        val (robot, gateway) = virtualRig()
        val world = object : PhysicalWorld {
            override fun ownerServiced(part: RobotPart) = robot.servicePart(part)
            override fun ownerReplaced(part: RobotPart) = robot.replacePart(part)
        }
        val session = GuidedFixSession(RepairProcedures.byId("clean-main-brush")!!, gateway, world, clock = { testScheduler.currentTime })
        val steps = session.state.value.stepCount
        repeat(steps) { session.completeCurrentStep() }
        assertEquals(FixStatus.DONE, session.state.value.status)
        assertEquals(RobotError.NONE, gateway.fetchSnapshot().error)
    }

    @Test
    fun `skipping the hands-on step fails the check twice then asks for an expert`() = runTest {
        val (_, gateway) = virtualRig()
        val world = object : PhysicalWorld {
            override fun ownerServiced(part: RobotPart) = Unit
            override fun ownerReplaced(part: RobotPart) = Unit
        }
        val session = GuidedFixSession(RepairProcedures.byId("clean-main-brush")!!, gateway, world, clock = { testScheduler.currentTime })
        while (session.state.value.step.verification != Verification.DEVICE_SELF_TEST) session.completeCurrentStep()
        session.completeCurrentStep()
        assertEquals(FixStatus.RETRY, session.state.value.status)
        assertTrue(session.state.value.message!!.contains("2.4x"))
        session.completeCurrentStep()
        assertEquals(FixStatus.NEEDS_HELP, session.state.value.status)
    }
}
