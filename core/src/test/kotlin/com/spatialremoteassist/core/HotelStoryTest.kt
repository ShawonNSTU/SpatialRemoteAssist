package com.spatialremoteassist.core

import com.spatialremoteassist.core.ar.ArMath
import com.spatialremoteassist.core.ar.CameraPose
import com.spatialremoteassist.core.ar.Sketching
import com.spatialremoteassist.core.diagnosis.DiagnosisEngine
import com.spatialremoteassist.core.diagnosis.FaultCause
import com.spatialremoteassist.core.guide.FixStatus
import com.spatialremoteassist.core.guide.GuidedFixSession
import com.spatialremoteassist.core.guide.PhysicalWorld
import com.spatialremoteassist.core.guide.RepairProcedures
import com.spatialremoteassist.core.guide.RobotOrientation
import com.spatialremoteassist.core.model.OperatingState
import com.spatialremoteassist.core.model.RobotError
import com.spatialremoteassist.core.model.RobotPart
import com.spatialremoteassist.core.model.Vec3
import com.spatialremoteassist.core.session.Envelope
import com.spatialremoteassist.core.session.ReportWriter
import com.spatialremoteassist.core.session.ScreenPt
import com.spatialremoteassist.core.session.SessionCodec
import com.spatialremoteassist.core.session.SessionEvent
import com.spatialremoteassist.core.session.SessionMessage
import com.spatialremoteassist.core.session.SessionState
import com.spatialremoteassist.core.session.Sketch
import com.spatialremoteassist.core.session.SketchKind
import com.spatialremoteassist.core.smartthings.SmartThingsRobotGateway
import com.spatialremoteassist.core.virtual.VirtualFault
import com.spatialremoteassist.core.virtual.VirtualRobotVacuum
import com.spatialremoteassist.core.virtual.VirtualSmartThingsBackend
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The hotel demo: robot stops on an obstacle, expert circles it, technician clears it, robot restarts. */
class HotelStoryTest {

    private fun TestScope.rig(fault: VirtualFault): Pair<VirtualRobotVacuum, SmartThingsRobotGateway> {
        val clock = { testScheduler.currentTime }
        val robot = VirtualRobotVacuum(fault, true, clock = clock)
        val backend = VirtualSmartThingsBackend(robot, latencyMs = 0L..0L, clock = clock)
        backgroundScope.launch { while (true) { delay(500); robot.tick(0.5f) } }
        return robot to SmartThingsRobotGateway(backend, backend.deviceId, clock)
    }

    private fun worldOf(robot: VirtualRobotVacuum) = object : PhysicalWorld {
        override fun ownerServiced(part: RobotPart) = robot.servicePart(part)
        override fun ownerReplaced(part: RobotPart) = robot.replacePart(part)
    }

    @Test
    fun `obstacle stop is diagnosed as something in the path, not wheel hair`() = runTest {
        val (_, gateway) = rig(VirtualFault.OBSTACLE)
        val s = gateway.fetchSnapshot()
        assertEquals(RobotError.ROBOT_STUCK, s.error)
        assertTrue(s.bumperPressed)
        val d = DiagnosisEngine().diagnose(s)
        assertEquals(FaultCause.OBSTACLE_IN_PATH, d.primary?.cause)
        assertTrue(d.causes.none { it.cause == FaultCause.WHEEL_HAIR && it.probability >= 0.5f })
        assertEquals("clear-obstruction", d.primary?.cause?.procedureId)
    }

    @Test
    fun `clearing the obstruction and restarting gets the robot cleaning again`() = runTest {
        val (robot, gateway) = rig(VirtualFault.OBSTACLE)
        val fix = GuidedFixSession(RepairProcedures.byId("clear-obstruction")!!, gateway, worldOf(robot), clock = { testScheduler.currentTime })
        repeat(fix.state.value.stepCount) { fix.completeCurrentStep() }
        assertEquals(FixStatus.DONE, fix.state.value.status)
        val s = gateway.fetchSnapshot()
        assertEquals(OperatingState.CLEANING, s.state)
        assertEquals(RobotError.NONE, s.error)
    }

    @Test
    fun `restart is refused while the object is still there`() = runTest {
        val (_, gateway) = rig(VirtualFault.OBSTACLE)
        val nobody = object : PhysicalWorld {
            override fun ownerServiced(part: RobotPart) = Unit
            override fun ownerReplaced(part: RobotPart) = Unit
        }
        val fix = GuidedFixSession(RepairProcedures.byId("clear-obstruction")!!, gateway, nobody, clock = { testScheduler.currentTime })
        repeat(3) { fix.completeCurrentStep() }
        assertEquals(FixStatus.RETRY, fix.state.value.status)
    }

    @Test
    fun `choosing another simulated issue resets the robot`() {
        val robot = VirtualRobotVacuum(VirtualFault.OBSTACLE)
        robot.reset(VirtualFault.BRUSH_TANGLE)
        val s = robot.snapshot()
        assertEquals(VirtualFault.BRUSH_TANGLE, s.activeFault)
        assertEquals(RobotError.BRUSH_JAMMED, s.error)
        robot.reset(VirtualFault.NONE)
        assertEquals(RobotError.NONE, robot.snapshot().error)
    }

    // Camera 0.9 m behind-and-above the robot looking at a spot 0.5 m in front of it.
    private val eye = Vec3(0f, 0.9f, -0.6f)
    private val pose = CameraPose(lookAt(eye, Vec3(0f, 0f, 0.5f)), perspective(60.0, 0.5f))
    private val anchor = ArMath.identity()

    private fun screenOf(world: Vec3): ScreenPt {
        val sp = ArMath.project(world, pose.view, pose.projection, 1000, 2000)
        return ScreenPt(sp.x / 1000f, sp.y / 2000f)
    }

    @Test
    fun `expert's circle around an object on the floor becomes a round circle pinned to the floor`() {
        val obj = Vec3(0.1f, 0f, 0.55f)
        val pts = listOf(screenOf(obj), screenOf(Vec3(0.3f, 0f, 0.55f)))
        val ring = assertNotNull(Sketching.resolve(SketchKind.CIRCLE, pts, pose, anchor, RobotOrientation.UPRIGHT))
        ring.forEach { p ->
            assertTrue(abs(p.y - 0.004f) < 1e-3f, "on the floor: ${p.y}")
            assertTrue(abs(hypot(p.x - obj.x, p.z - obj.z) - 0.2f) < 0.01f, "radius")
        }
    }

    @Test
    fun `arrow drawn onto the robot lands on its top, freehand keeps its shape`() {
        val tip = ArMath.robotToWorld(anchor, Vec3(0f, ArMath.BODY_TOP_M, 0.05f), RobotOrientation.UPRIGHT)
        val arrow = assertNotNull(
            Sketching.resolve(SketchKind.ARROW, listOf(screenOf(Vec3(0f, 0f, 0.6f)), screenOf(tip)), pose, anchor, RobotOrientation.UPRIGHT),
        )
        assertTrue(abs(arrow[1].y - (ArMath.BODY_TOP_M + 0.004f)) < 2e-3f, "tip on the robot top: ${arrow[1].y}")
        assertTrue(abs(arrow[0].y - 0.004f) < 1e-3f, "tail on the floor")

        val squiggle = (0..200).map { i -> ScreenPt(0.3f + i * 0.002f, 0.6f + 0.02f * kotlin.math.sin(i / 10f)) }
        val drawn = assertNotNull(Sketching.resolve(SketchKind.FREEHAND, squiggle, pose, anchor, RobotOrientation.UPRIGHT))
        assertTrue(drawn.size in 20..61, "simplified to ${drawn.size}")
        // Drawing far beyond the robot (here about 5 m away) lands nowhere.
        assertNull(Sketching.resolve(SketchKind.CIRCLE, listOf(ScreenPt(0.5f, 0.0f)), pose, anchor, RobotOrientation.UPRIGHT))
    }

    @Test
    fun `sketches are shared, undone and cleared through the session`() {
        val sk = Sketch("s1", "expert", SketchKind.CIRCLE, Sketching.circle(Vec3(0f, 0f, 0.5f), 0.2f), 0xFFFF4D4DL)
        val e = SessionCodec.decode(SessionCodec.encode(Envelope("phone", 1, SessionMessage.SketchPlaced(sk))))
        var st = SessionState().apply(e)
        assertEquals(listOf("s1"), st.sketches.map { it.id })
        st = st.apply(Envelope("expert", 2, SessionMessage.RemoveSketch("s1")))
        assertTrue(st.sketches.isEmpty())
        st = st.apply(e).apply(Envelope("expert", 3, SessionMessage.ClearAnnotations))
        assertTrue(st.sketches.isEmpty())
    }

    @Test
    fun `resolution note is written from the session`() {
        val start = 1_800_000_000_000L
        val r = ReportWriter.draft(
            "r1", start, start + 7 * 60_000, "POWERbot", "Hotel lobby, level 2",
            "Robot stopped while cleaning (C61)", "Object blocking the robot's path",
            listOf(SessionEvent(start + 60_000, "Expert circled a cable in front of the robot"), SessionEvent(start, "Expert assistance requested")),
            resolved = true, expert = "Expert",
        )
        assertTrue(r.actions.first().endsWith("Expert assistance requested"))
        val text = ReportWriter.toText(r.copy(note = "Cable tucked behind the sofa."))
        assertTrue("Resolved in 7 min" in text)
        assertTrue("Technician's note: Cable tucked behind the sofa." in text)
        assertTrue("Remote expert: Expert" in text)
    }

    private fun perspective(fovYDeg: Double, aspect: Float, near: Float = 0.05f, far: Float = 30f): FloatArray {
        val f = 1f / kotlin.math.tan(Math.toRadians(fovYDeg / 2)).toFloat()
        return FloatArray(16).also {
            it[0] = f / aspect; it[5] = f; it[10] = (far + near) / (near - far); it[11] = -1f; it[14] = 2 * far * near / (near - far)
        }
    }

    private fun lookAt(eye: Vec3, target: Vec3): FloatArray {
        fun norm(v: Vec3) = v * (1f / v.length())
        fun cross(a: Vec3, b: Vec3) = Vec3(a.y * b.z - a.z * b.y, a.z * b.x - a.x * b.z, a.x * b.y - a.y * b.x)
        val f = norm(target - eye)
        val s = norm(cross(f, Vec3(0f, 1f, 0f)))
        val u = cross(s, f)
        return floatArrayOf(
            s.x, u.x, -f.x, 0f, s.y, u.y, -f.y, 0f, s.z, u.z, -f.z, 0f,
            -(s.x * eye.x + s.y * eye.y + s.z * eye.z), -(u.x * eye.x + u.y * eye.y + u.z * eye.z), f.x * eye.x + f.y * eye.y + f.z * eye.z, 1f,
        )
    }
}
