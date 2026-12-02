package com.spatialremoteassist.core

import com.spatialremoteassist.core.session.Envelope
import com.spatialremoteassist.core.session.GuideCommand
import com.spatialremoteassist.core.session.GuideStatus
import com.spatialremoteassist.core.session.GuidanceState
import com.spatialremoteassist.core.session.Participant
import com.spatialremoteassist.core.session.Peer
import com.spatialremoteassist.core.session.Role
import com.spatialremoteassist.core.session.Room
import com.spatialremoteassist.core.session.SessionCodec
import com.spatialremoteassist.core.session.SessionMessage
import com.spatialremoteassist.core.session.SessionState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Expert-led guidance: who may do what, in which order, and that every device ends up agreeing. */
class GuidanceTest {
    private var n = 0
    private fun id() = "c${n++}"
    private val E = Role.EXPERT
    private val T = Role.OWNER_PHONE

    private fun GuidanceState.run(vararg steps: Pair<GuideCommand, Role>) = steps.fold(this) { s, (c, r) -> s.apply(c, r, 1000L) }

    @Test
    fun `a step goes pushed, accepted, done, confirmed, then the next is pushed`() {
        var g = GuidanceState()
        val push = GuideCommand.Push(id(), "clean-filter", 1)
        g = g.apply(push, E, 1)
        assertEquals(GuideStatus.PUSHED, g.status)
        g = g.apply(GuideCommand.Accept(id(), push.id), T, 2)
        assertEquals(GuideStatus.IN_PROGRESS, g.status)
        g = g.apply(GuideCommand.Done(id(), push.id), T, 3)
        assertEquals(GuideStatus.DONE, g.status)
        g = g.apply(GuideCommand.Confirm(id(), push.id), E, 4)
        assertEquals(GuideStatus.CONFIRMED, g.status)
        assertEquals(listOf(1), g.confirmedSteps)
        g = g.apply(GuideCommand.Push(id(), "clean-filter", 2), E, 5)
        assertEquals(2, g.stepIndex)
        assertEquals(GuideStatus.PUSHED, g.status)
        assertEquals(5, g.version)
        assertTrue(g.log.map { it.text }.containsAll(listOf("Technician accepted step 2", "Expert confirmed step 2")))
    }

    @Test
    fun `only the expert pushes and confirms, only the technician accepts and finishes`() {
        val push = GuideCommand.Push(id(), "clean-filter", 1)
        assertEquals(null, GuidanceState().apply(push, T, 1).status) // technician can't push
        var g = GuidanceState().apply(push, E, 1)
        assertEquals(GuideStatus.PUSHED, g.apply(GuideCommand.Accept(id(), push.id), E, 2).status) // expert can't accept
        g = g.apply(GuideCommand.Accept(id(), push.id), T, 2)
        g = g.apply(GuideCommand.Done(id(), push.id), T, 3)
        assertEquals(GuideStatus.DONE, g.apply(GuideCommand.Confirm(id(), push.id), T, 4).status) // technician can't confirm
        assertEquals(GuideStatus.DONE, g.apply(GuideCommand.Stop(id()), T, 4).status) // nor stop
    }

    @Test
    fun `retries are harmless and answers to an older push are ignored`() {
        val p1 = GuideCommand.Push(id(), "clean-filter", 1)
        var g = GuidanceState().apply(p1, E, 1)
        val accept = GuideCommand.Accept(id(), p1.id)
        g = g.apply(accept, T, 2)
        val v = g.version
        g = g.apply(accept, T, 3) // the same command again (retry)
        assertEquals(v, g.version)
        // The expert pushes another step; a late "done" for the old push must not finish the new one.
        val p2 = GuideCommand.Push(id(), "clean-filter", 2)
        g = g.apply(p2, E, 4)
        g = g.apply(GuideCommand.Done(id(), p1.id), T, 5)
        assertEquals(GuideStatus.PUSHED, g.status)
        assertEquals(2, g.stepIndex)
    }

    @Test
    fun `steps the robot can check are confirmed by the robot, and a failed check can be retried`() {
        val test = 8 // clean-filter: "Run a quick test"
        val p = GuideCommand.Push(id(), "clean-filter", test)
        var g = GuidanceState().run(p to E, GuideCommand.Accept(id(), p.id) to T, GuideCommand.Done(id(), p.id) to T)
        assertEquals(GuideStatus.CHECKING, g.status)
        g = g.apply(GuideCommand.RobotCheck(id(), p.id, passed = false, detail = "suction still low"), T, 5)
        assertEquals(GuideStatus.CHECK_FAILED, g.status)
        assertEquals("suction still low", g.detail)
        g = g.run(GuideCommand.Done(id(), p.id) to T, GuideCommand.RobotCheck(id(), p.id, passed = true) to T)
        assertEquals(GuideStatus.CONFIRMED, g.status)
        assertEquals(listOf(test), g.confirmedSteps)
    }

    @Test
    fun `the technician can decline or ask for help, the expert can stop`() {
        val p = GuideCommand.Push(id(), "clean-main-brush", 3)
        assertEquals(GuideStatus.DECLINED, GuidanceState().run(p to E, GuideCommand.Decline(id(), p.id) to T).status)
        var g = GuidanceState().run(p to E, GuideCommand.Accept(id(), p.id) to T, GuideCommand.NeedHelp(id(), p.id) to T)
        assertEquals(GuideStatus.NEEDS_HELP, g.status)
        g = g.apply(GuideCommand.Stop(id()), E, 9)
        assertEquals(GuideStatus.STOPPED, g.status)
        assertTrue(!g.active)
    }

    /** Through the session host: everyone, including the sender, applies commands in one order. */
    @Test
    fun `devices converge through the host, even with a race and a reconnect`() {
        class Inbox : Peer {
            var state = SessionState()
            override fun send(text: String) { state = state.apply(SessionCodec.decode(text)) }
            override fun close(reason: String) = Unit
        }
        val room = Room("123456", clock = { 42L })
        val tech = Participant("tech", Role.OWNER_PHONE, "Technician")
        val expert = Participant("exp", Role.EXPERT, "Expert")
        val techInbox = Inbox(); val expInbox = Inbox()
        room.join(Envelope("tech", 0, SessionMessage.Join(tech)), techInbox)
        room.join(Envelope("exp", 0, SessionMessage.Join(expert)), expInbox)
        fun send(from: String, c: GuideCommand) = room.relay(Envelope(from, 0, SessionMessage.Guide(c)))
        val p1 = GuideCommand.Push(id(), "clean-filter", 0)
        send("exp", p1)
        send("tech", GuideCommand.Accept(id(), p1.id))
        // Race: the expert pushes step 2 while the technician's "done" for step 1 is in flight.
        val p2 = GuideCommand.Push(id(), "clean-filter", 1)
        send("exp", p2)
        send("tech", GuideCommand.Done(id(), p1.id))
        assertEquals(techInbox.state.guidance, expInbox.state.guidance)
        assertEquals(room.state.guidance, expInbox.state.guidance)
        assertEquals(GuideStatus.PUSHED, expInbox.state.guidance.status)
        assertEquals(1, expInbox.state.guidance.stepIndex)
        // The expert's tablet drops and comes back with the same identity: it gets the full state.
        val back = Inbox()
        room.join(Envelope("exp", 0, SessionMessage.Join(expert)), back)
        assertEquals(room.state.guidance, back.state.guidance)
        assertEquals(42L, back.state.guidance.statusAtMs) // the host's clock
    }

    private fun SessionState.guide(cmd: GuideCommand, from: String) = apply(Envelope(from, 7L, SessionMessage.Guide(cmd)))

    @Test
    fun `the expert's marks disappear everywhere once the last step is re-tested and passes`() {
        val mark = com.spatialremoteassist.core.session.Annotation("a1", "e", com.spatialremoteassist.core.model.Vec3(0f, 0f, 0f), null, "Cable here")
        var s = SessionState()
            .apply(Envelope("e", 1, SessionMessage.Join(Participant("e", E, "Expert"))))
            .apply(Envelope("t", 1, SessionMessage.Join(Participant("t", T, "Tech"))))
            .apply(Envelope("e", 2, SessionMessage.Annotate(mark)))
        val last = com.spatialremoteassist.core.guide.RepairProcedures.byId("clear-obstruction")!!.steps.lastIndex
        // An earlier step confirmed: the marks stay.
        val p0 = GuideCommand.Push(id(), "clear-obstruction", 0)
        s = s.guide(p0, "e").guide(GuideCommand.Accept(id(), p0.id), "t").guide(GuideCommand.Done(id(), p0.id), "t").guide(GuideCommand.Confirm(id(), p0.id), "e")
        assertEquals(1, s.annotations.size)
        // The last step's robot re-test fails: still there, even if the expert confirms anyway.
        val p = GuideCommand.Push(id(), "clear-obstruction", last)
        var failed = s.guide(p, "e").guide(GuideCommand.Accept(id(), p.id), "t").guide(GuideCommand.Done(id(), p.id), "t")
        assertEquals(GuideStatus.CHECKING, failed.guidance.status)
        failed = failed.guide(GuideCommand.RobotCheck(id(), p.id, false, "Still blocked"), "t").guide(GuideCommand.Confirm(id(), p.id), "e")
        assertEquals(GuideStatus.CONFIRMED, failed.guidance.status)
        assertEquals(1, failed.annotations.size)
        // The re-test passes: the marks are gone for every device applying the same messages.
        s = s.guide(p, "e").guide(GuideCommand.Accept(id(), p.id), "t").guide(GuideCommand.Done(id(), p.id), "t")
            .guide(GuideCommand.RobotCheck(id(), p.id, true, ""), "t")
        assertEquals(GuideStatus.CONFIRMED, s.guidance.status)
        assertTrue(s.annotations.isEmpty() && s.sketches.isEmpty())
        assertTrue(s.guidance.log.any { it.text.contains("marks cleared") })
    }
}
