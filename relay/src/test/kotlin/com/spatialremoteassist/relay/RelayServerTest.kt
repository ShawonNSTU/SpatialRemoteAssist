package com.spatialremoteassist.relay

import com.spatialremoteassist.core.guide.FixStatus
import com.spatialremoteassist.core.model.RobotPart
import com.spatialremoteassist.core.session.Annotation
import com.spatialremoteassist.core.session.Envelope
import com.spatialremoteassist.core.session.ExpertAction
import com.spatialremoteassist.core.session.Participant
import com.spatialremoteassist.core.session.Role
import com.spatialremoteassist.core.session.SessionCodec
import com.spatialremoteassist.core.session.SessionMessage
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class RelayServerTest {

    private suspend fun DefaultClientWebSocketSession.sendMsg(from: String, m: SessionMessage) =
        send(Frame.Text(SessionCodec.encode(Envelope(from, System.currentTimeMillis(), m))))

    private suspend fun DefaultClientWebSocketSession.next(): Envelope = withTimeout(5_000) {
        SessionCodec.decode((incoming.receive() as Frame.Text).readText())
    }

    private suspend fun ApplicationTestBuilder.connect(code: String, p: Participant): Pair<DefaultClientWebSocketSession, Envelope> {
        val client = createClient { install(WebSockets) }
        val ws = client.webSocketSession("/rooms/$code/ws")
        ws.sendMsg(p.id, SessionMessage.Join(p))
        return ws to ws.next()
    }

    @Test
    fun `health and room creation`() = testApplication {
        application { relayModule() }
        assertEquals("ok", client.get("/health").bodyAsText())
        val created = client.post("/rooms")
        assertEquals(HttpStatusCode.Created, created.status)
        val code = Regex("\\d{6}").find(created.bodyAsText())!!.value
        assertEquals(HttpStatusCode.OK, client.get("/rooms/$code").status)
        assertEquals(HttpStatusCode.NotFound, client.get("/rooms/000000").status)
    }

    @Test
    fun `expert annotation reaches the owner's phone and tablet, late joiner gets synced`() = testApplication {
        application { relayModule() }
        val phone = Participant("phone", Role.OWNER_PHONE, "Owner")
        val expert = Participant("expert", Role.EXPERT, "Expert")
        val tablet = Participant("tablet", Role.OWNER_TABLET, "Owner")

        val (phoneWs, phoneSync) = connect("482913", phone)
        assertIs<SessionMessage.Sync>(phoneSync.message)

        val (expertWs, _) = connect("482913", expert)
        assertEquals(SessionMessage.Join(expert), phoneWs.next().message)

        val mark = Annotation("a1", "expert", RobotPart.CASTER_WHEEL.local, RobotPart.CASTER_WHEEL, "Hair is wrapped here too")
        // The expert claims to be someone else; the relay must correct the sender.
        expertWs.sendMsg("phone", SessionMessage.Annotate(mark))
        val received = phoneWs.next()
        assertEquals("expert", received.from)
        assertEquals(SessionMessage.Annotate(mark), received.message)

        phoneWs.sendMsg("phone", SessionMessage.StepSync("clean-main-brush", 1, FixStatus.IN_PROGRESS))
        assertIs<SessionMessage.StepSync>(expertWs.next().message)

        val (_, tabletSync) = connect("482913", tablet)
        val state = (tabletSync.message as SessionMessage.Sync).state
        assertEquals(listOf("a1"), state.annotations.map { it.id })
        assertEquals(1, state.step!!.stepIndex)
        assertEquals(3, state.participants.size)

        expertWs.sendMsg("expert", SessionMessage.ExpertRequest(ExpertAction.RUN_SELF_TEST, RobotPart.MAIN_BRUSH))
        // phone sees tablet join first, then the request
        assertIs<SessionMessage.Join>(phoneWs.next().message)
        assertEquals(ExpertAction.RUN_SELF_TEST, (phoneWs.next().message as SessionMessage.ExpertRequest).action)

        expertWs.close()
        val leave = phoneWs.next().message
        assertTrue(leave is SessionMessage.Leave && leave.participantId == "expert")
    }

    @Test
    fun `connection that does not join first is rejected`() = testApplication {
        application { relayModule() }
        val client = createClient { install(WebSockets) }
        val ws = client.webSocketSession("/rooms/123456/ws")
        ws.sendMsg("x", SessionMessage.Chat("hello"))
        val reason = withTimeout(5_000) { ws.closeReason.await() }
        assertEquals("First message must be a join", reason?.message)
    }
}
