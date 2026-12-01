package com.spatialremoteassist.core

import com.spatialremoteassist.core.ar.ArMath
import com.spatialremoteassist.core.guide.FixStatus
import com.spatialremoteassist.core.guide.RobotOrientation
import com.spatialremoteassist.core.model.RobotPart
import com.spatialremoteassist.core.model.StuckCause
import com.spatialremoteassist.core.model.StuckEvent
import com.spatialremoteassist.core.model.Vec3
import com.spatialremoteassist.core.replay.SpotAdvice
import com.spatialremoteassist.core.replay.StuckSpotAnalyzer
import com.spatialremoteassist.core.session.Annotation
import com.spatialremoteassist.core.session.Envelope
import com.spatialremoteassist.core.session.Participant
import com.spatialremoteassist.core.session.Role
import com.spatialremoteassist.core.session.SessionCodec
import com.spatialremoteassist.core.session.SessionMessage
import com.spatialremoteassist.core.session.SessionState
import com.spatialremoteassist.core.virtual.VirtualRobotVacuum
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ArSessionReplayTest {

    private fun near(a: Float, b: Float, eps: Float = 1e-4f) = assertTrue(abs(a - b) < eps, "$a != $b")

    @Test
    fun `upright robot puts parts at anchor plus local offset`() {
        val anchor = ArMath.translation(Vec3(1f, 0f, -2f))
        val p = ArMath.robotToWorld(anchor, RobotPart.NAV_CAMERA.local, RobotOrientation.UPRIGHT)
        near(p.x, 1.098f); near(p.y, 0.099f); near(p.z, -1.945f)
    }

    @Test
    fun `flipped robot shows its underside on top, mirrored left to right`() {
        val anchor = ArMath.identity()
        val brush = ArMath.robotToWorld(anchor, RobotPart.MAIN_BRUSH.local, RobotOrientation.FLIPPED)
        near(brush.y, ArMath.ROBOT_HEIGHT_M)
        val left = ArMath.robotToWorld(anchor, RobotPart.LEFT_WHEEL.local, RobotOrientation.FLIPPED)
        assertTrue(left.x > 0f, "left wheel should appear on the right when flipped")
    }

    @Test
    fun `projection puts a point straight ahead at the screen centre`() {
        // Camera at origin looking down -Z (identity view); simple perspective projection.
        val f = 1f / kotlin.math.tan(Math.toRadians(30.0)).toFloat()
        val near = 0.1f; val far = 10f
        val proj = FloatArray(16).also {
            it[0] = f; it[5] = f; it[10] = (far + near) / (near - far); it[11] = -1f; it[14] = 2 * far * near / (near - far)
        }
        val centre = ArMath.project(Vec3(0f, 0f, -2f), ArMath.identity(), proj, 1000, 2000)
        assertTrue(centre.visible)
        near(centre.x, 500f, 0.5f); near(centre.y, 1000f, 0.5f)
        val above = ArMath.project(Vec3(0f, 0.5f, -2f), ArMath.identity(), proj, 1000, 2000)
        assertTrue(above.y < 1000f)
        assertFalse(ArMath.project(Vec3(0f, 0f, 2f), ArMath.identity(), proj, 1000, 2000).visible)
    }

    @Test
    fun `tapping the expert's video lands on the right part of the robot`() {
        // Camera 0.6 m above the floor, 0.6 m in front of the robot, looking down at it.
        val eye = Vec3(0f, 0.6f, 0.6f)
        val view = lookAt(eye, Vec3(0f, 0f, 0f))
        val proj = perspective(60.0, 1000f / 2000f)
        val anchor = ArMath.identity()
        fun tapOn(part: RobotPart, o: RobotOrientation): Vec3? {
            val world = ArMath.robotToWorld(anchor, part.local, o)
            val sp = ArMath.project(world, view, proj, 1000, 2000)
            return ArMath.screenToRobot(sp.x / 1000f, sp.y / 2000f, view, proj, anchor, o)
        }
        val bin = tapOn(RobotPart.DUSTBIN, RobotOrientation.UPRIGHT)!!
        assertEquals(RobotPart.DUSTBIN, ArMath.nearestPart(bin, RobotOrientation.UPRIGHT))
        near(bin.y, ArMath.ROBOT_HEIGHT_M, 5e-3f) // on the flat lid

        val brush = tapOn(RobotPart.MAIN_BRUSH, RobotOrientation.FLIPPED)!!
        near(brush.x, 0f, 2e-3f); near(brush.z, RobotPart.MAIN_BRUSH.local.z, 2e-3f)
        assertEquals(RobotPart.MAIN_BRUSH, ArMath.nearestPart(brush, RobotOrientation.FLIPPED))

        // Tapping the floor far from the robot is not a mark on the robot.
        assertEquals(null, ArMath.screenToRobot(0.02f, 0.98f, view, proj, anchor, RobotOrientation.UPRIGHT))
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
            s.x, u.x, -f.x, 0f,
            s.y, u.y, -f.y, 0f,
            s.z, u.z, -f.z, 0f,
            -(s.x * eye.x + s.y * eye.y + s.z * eye.z), -(u.x * eye.x + u.y * eye.y + u.z * eye.z), f.x * eye.x + f.y * eye.y + f.z * eye.z, 1f,
        )
    }

    @Test
    fun `stuck events cluster into ranked spots with advice`() {
        val robot = VirtualRobotVacuum()
        val spots = StuckSpotAnalyzer.analyze(robot.snapshot().stuckEvents)
        assertEquals(3, spots.size)
        assertEquals(4, spots[0].count)
        assertEquals(StuckCause.CABLE, spots[0].cause)
        assertTrue(spots[0].severe)
        assertEquals(SpotAdvice.RUG_MODE, spots[1].advice)
        assertEquals(SpotAdvice.NO_GO_ZONE, spots[2].advice)
    }

    @Test
    fun `far apart events stay separate`() {
        val spots = StuckSpotAnalyzer.analyze(
            listOf(StuckEvent(0f, 0f, StuckCause.UNKNOWN, 1), StuckEvent(3f, 3f, StuckCause.THRESHOLD, 2)),
        )
        assertEquals(2, spots.size)
    }

    @Test
    fun `session messages round trip and converge to the same state`() {
        val expert = Participant("e1", Role.EXPERT, "Expert")
        val phone = Participant("p1", Role.OWNER_PHONE, "Owner")
        val events = listOf(
            Envelope("p1", 1, SessionMessage.Join(phone)),
            Envelope("e1", 2, SessionMessage.Join(expert)),
            Envelope("p1", 3, SessionMessage.RobotPlaced(RobotOrientation.FLIPPED)),
            Envelope("e1", 4, SessionMessage.Annotate(Annotation("a1", "e1", RobotPart.CASTER_WHEEL.local, RobotPart.CASTER_WHEEL, "Hair here too"))),
            Envelope("p1", 5, SessionMessage.StepSync("clean-main-brush", 2, FixStatus.IN_PROGRESS)),
            Envelope("e1", 6, SessionMessage.Chat("Cut along the groove")),
            Envelope("e1", 7, SessionMessage.ClearAnnotations),
            Envelope("e1", 8, SessionMessage.Annotate(Annotation("a2", "e1", Vec3(0f, 0f, 0f), null, "Here"))),
        )
        val wire = events.map { SessionCodec.decode(SessionCodec.encode(it)) }
        assertEquals(events, wire)
        val state = wire.fold(SessionState()) { s, e -> s.apply(e) }
        assertEquals(2, state.participants.size)
        assertEquals(listOf("a2"), state.annotations.map { it.id })
        assertEquals(RobotOrientation.FLIPPED, state.robotOrientation)
        assertEquals(2, state.step!!.stepIndex)
        assertEquals("Cut along the groove", state.chat.single().text)

        val synced = SessionState().apply(SessionCodec.decode(SessionCodec.encode(Envelope("relay", 9, SessionMessage.Sync(state)))))
        assertEquals(state, synced)
        assertTrue(SessionCodec.encode(events[6]).contains("\"type\":\"clearAnnotations\""))
    }
}
