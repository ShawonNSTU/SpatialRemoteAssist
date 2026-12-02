package com.spatialremoteassist.app

import com.spatialremoteassist.app.net.Connection
import com.spatialremoteassist.app.net.LocalSessionServer
import com.spatialremoteassist.app.net.OkHttpTransport
import com.spatialremoteassist.app.net.RelayApi
import com.spatialremoteassist.app.ui.AssistViewModel
import com.spatialremoteassist.core.guide.FixStatus
import com.spatialremoteassist.core.guide.GuidedFixState
import com.spatialremoteassist.core.guide.RepairProcedures
import com.spatialremoteassist.core.guide.RobotOrientation
import com.spatialremoteassist.core.model.RobotError
import com.spatialremoteassist.core.model.RobotPart
import com.spatialremoteassist.core.session.Annotation
import com.spatialremoteassist.core.session.ExpertAction
import com.spatialremoteassist.core.session.Participant
import com.spatialremoteassist.core.session.Role
import com.spatialremoteassist.core.session.RtcKind
import com.spatialremoteassist.core.session.SessionMessage
import com.spatialremoteassist.core.smartthings.RobotCommand
import com.spatialremoteassist.core.smartthings.SmartThingsRobotGateway
import com.spatialremoteassist.relay.relayModule
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.net.ServerSocket
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AppIntegrationTest {
    private val http = OkHttpClient()
    private lateinit var relay: EmbeddedServer<*, *>
    private var port = 0

    @Before
    fun startRelay() {
        port = ServerSocket(0).use { it.localPort }
        relay = embeddedServer(Netty, port = port, host = "127.0.0.1") { relayModule() }.start(wait = false)
    }

    @After
    fun stopRelay() = relay.stop(100, 500)

    @Test
    fun `real SmartThings mode sends bearer token and parses the cloud reply`() = runBlocking {
        MockWebServer().use { server ->
            val id = "dev-1"
            server.enqueue(MockResponse().setBody("""{"deviceId":"$id","label":"Jet Bot","roomName":"Hall"}"""))
            server.enqueue(MockResponse().setBody(
                """{"components":{"main":{"battery":{"battery":{"value":77}},"robotCleanerMovement":{"robotCleanerMovement":{"value":"cleaning"}}}}}""",
            ))
            server.enqueue(MockResponse().setBody("""{"state":"ONLINE"}"""))
            server.enqueue(MockResponse().setBody("""{"results":[{"id":"x","status":"ACCEPTED"}]}"""))

            val gateway = SmartThingsRobotGateway(OkHttpTransport(http, server.url("/").toString(), "secret-token"), id)
            val s = gateway.fetchSnapshot()
            assertEquals(77, s.batteryPercent)
            assertEquals("Hall", s.room)
            assertEquals(RobotError.NONE, s.error)

            val first = server.takeRequest()
            assertEquals("/v1/devices/$id", first.path)
            assertEquals("Bearer secret-token", first.getHeader("Authorization"))
            server.takeRequest(); server.takeRequest()

            assertTrue(gateway.send(RobotCommand.ReturnToDock).accepted)
            val post = server.takeRequest()
            assertEquals("POST", post.method)
            assertTrue(post.body.readUtf8().contains("\"homing\""))
        }
    }

    @Test
    fun `cloud relay creates rooms that clients can join`() = runBlocking {
        val api = RelayApi(http, "ws://127.0.0.1:$port")
        val code = api.createRoom()
        val a = api.connect(code, Participant("a", Role.OWNER_PHONE, "Owner")).apply { open() }
        val b = api.connect(code, Participant("b", Role.EXPERT, "Expert")).apply { open() }
        withTimeout(5_000) { a.state.first { it.participants.size == 2 } }
        a.close(); b.close()
    }

    @Test
    fun `session hosted inside the owner app links phone, tablet and expert`() = runBlocking<Unit> {
        val localPort = ServerSocket(0).use { it.localPort }
        val host = LocalSessionServer(localPort).apply { start() }
        try {
            assertTrue(host.awaitStarted())
            runSessionScenario(RelayApi(http), "ws://127.0.0.1:$localPort", host.registry.create().code)

            // Unknown codes are refused instead of silently creating an empty room.
            val stray = RelayApi(http).connect("ws://127.0.0.1:$localPort", "999999", Participant("x", Role.EXPERT, "X")).apply { open() }
            withTimeout(5_000) { stray.connection.first { it == Connection.DISCONNECTED } }
        } finally {
            host.stop(500)
        }
    }

    @Test
    fun `video call signals reach only the addressed device`() = runBlocking<Unit> {
        val localPort = ServerSocket(0).use { it.localPort }
        val host = LocalSessionServer(localPort).apply { start() }
        try {
            assertTrue(host.awaitStarted())
            val base = "ws://127.0.0.1:$localPort"
            val code = host.registry.create().code
            val api = RelayApi(http)
            val phone = api.connect(base, code, Participant("phone", Role.OWNER_PHONE, "Owner")).apply { open() }
            val tablet = api.connect(base, code, Participant("tablet", Role.OWNER_TABLET, "Owner")).apply { open() }
            val expert = api.connect(base, code, Participant("expert", Role.EXPERT, "Expert")).apply { open() }
            withTimeout(5_000) { phone.state.first { it.participants.size == 3 } }
            val tabletGotIt = async(start = CoroutineStart.UNDISPATCHED) {
                withTimeoutOrNull(1_500) { tablet.incoming.first { it.message is SessionMessage.RtcSignal } }
            }
            val expertGotIt = async(start = CoroutineStart.UNDISPATCHED) {
                withTimeout(5_000) { expert.incoming.first { it.message is SessionMessage.RtcSignal } }
            }
            phone.send(SessionMessage.RtcSignal("expert", RtcKind.OFFER, "v=0"))
            assertEquals(RtcKind.OFFER, (expertGotIt.await().message as SessionMessage.RtcSignal).kind)
            assertNull(tabletGotIt.await())
            listOf(phone, tablet, expert).forEach { it.close() }
        } finally {
            host.stop(500)
        }
    }

    private suspend fun runSessionScenario(api: RelayApi, base: String, code: String) = coroutineScope {
        val phone = api.connect(base, code, Participant("phone", Role.OWNER_PHONE, "Owner")).apply {
            open()
            // Sent while still connecting: must be queued behind the join, not rejected.
            send(SessionMessage.Chat("Hi, my robot stopped"))
        }
        val expert = api.connect(base, code, Participant("expert", Role.EXPERT, "Expert")).apply { open() }

        withTimeout(5_000) {
            phone.connection.first { it == Connection.CONNECTED }
            phone.state.first { s -> s.participants.any { it.role == Role.EXPERT } }
        }

        phone.send(SessionMessage.RobotPlaced(RobotOrientation.FLIPPED))
        phone.send(SessionMessage.StepSync("clean-main-brush", 2, FixStatus.IN_PROGRESS))
        expert.send(SessionMessage.Annotate(Annotation("m1", "expert", RobotPart.CASTER_WHEEL.local, RobotPart.CASTER_WHEEL, "Hair here")))
        val request = async(start = CoroutineStart.UNDISPATCHED) {
            phone.incoming.first { it.message is SessionMessage.ExpertRequest }
        }
        expert.send(SessionMessage.ExpertRequest(ExpertAction.RUN_SELF_TEST, RobotPart.MAIN_BRUSH))

        withTimeout(5_000) {
            phone.state.first { it.annotations.any { a -> a.id == "m1" } }
            expert.state.first { it.robotOrientation == RobotOrientation.FLIPPED && it.step?.stepIndex == 2 }
            expert.state.first { s -> s.chat.any { it.text == "Hi, my robot stopped" } }
            assertEquals("expert", request.await().from)
        }

        // A tablet joining later catches up from the relay's copy of the session.
        val tablet = api.connect(base, code, Participant("tablet", Role.OWNER_TABLET, "Owner")).apply { open() }
        withTimeout(5_000) {
            tablet.state.first { it.annotations.size == 1 && it.step?.stepIndex == 2 && it.participants.size == 3 }
        }
        listOf(phone, expert, tablet).forEach { it.close() }
    }

    @Test
    fun `AR view shows the robot the way it lies before and after a flip step`() {
        val p = RepairProcedures.byId("clean-main-brush")!!
        fun at(i: Int, status: FixStatus = FixStatus.IN_PROGRESS) = AssistViewModel.displayedOrientation(GuidedFixState(p, i, status))
        // 0 switch off · 1 turn upside down · 2-6 brush work · 7 turn back over · 8 switch on · 9 test
        assertEquals(RobotOrientation.UPRIGHT, at(0))
        assertEquals(RobotOrientation.UPRIGHT, at(1)) // "turn it over" step: still upright
        assertEquals(RobotOrientation.FLIPPED, at(2))
        assertEquals(RobotOrientation.FLIPPED, at(7)) // "turn it back" step: still upside down
        assertEquals(RobotOrientation.UPRIGHT, at(8))
        assertEquals(RobotOrientation.UPRIGHT, at(9, FixStatus.DONE))
    }
}
