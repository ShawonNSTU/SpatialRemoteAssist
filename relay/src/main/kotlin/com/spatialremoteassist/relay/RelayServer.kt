package com.spatialremoteassist.relay

import com.spatialremoteassist.core.session.Envelope
import com.spatialremoteassist.core.session.SessionCodec
import com.spatialremoteassist.core.session.SessionMessage
import com.spatialremoteassist.core.session.SessionState
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.pingPeriod
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.DefaultWebSocketSession
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random
import kotlin.time.Duration.Companion.seconds

/**
 * One remote-assist session: the owner's phone, the owner's tablet and an expert.
 * The relay keeps the shared [SessionState] so a device that joins late (or reconnects)
 * gets annotations, the current repair step and the latest diagnosis straight away.
 */
class Room(val code: String) {
    private val mutex = Mutex()
    private val connections = LinkedHashMap<String, DefaultWebSocketSession>()
    var state = SessionState()
        private set

    suspend fun join(e: Envelope, socket: DefaultWebSocketSession) {
        val join = e.message as SessionMessage.Join
        mutex.withLock {
            connections[join.participant.id]?.let { old -> runCatching { old.close(CloseReason(CloseReason.Codes.NORMAL, "Replaced by a new connection")) } }
            state = state.apply(e)
            connections[join.participant.id] = socket
            socket.send(Frame.Text(SessionCodec.encode(Envelope("relay", e.sentAtMs, SessionMessage.Sync(state)))))
            broadcastLocked(e, except = join.participant.id)
        }
    }

    suspend fun relay(e: Envelope) = mutex.withLock {
        if (e.message is SessionMessage.Join || e.message is SessionMessage.Sync) return@withLock
        state = state.apply(e)
        broadcastLocked(e, except = e.from)
    }

    /** Returns true when the room is now empty. */
    suspend fun leave(participantId: String, socket: DefaultWebSocketSession): Boolean = mutex.withLock {
        if (connections[participantId] !== socket) return@withLock connections.isEmpty()
        connections.remove(participantId)
        val e = Envelope(participantId, System.currentTimeMillis(), SessionMessage.Leave(participantId))
        state = state.apply(e)
        broadcastLocked(e, except = participantId)
        connections.isEmpty()
    }

    val size: Int get() = connections.size

    private suspend fun broadcastLocked(e: Envelope, except: String) {
        val text = SessionCodec.encode(e)
        connections.filterKeys { it != except }.values.forEach { s -> runCatching { s.send(Frame.Text(text)) } }
    }
}

class RoomRegistry(private val random: Random = Random.Default) {
    private val rooms = ConcurrentHashMap<String, Room>()

    fun create(): Room {
        while (true) {
            val code = random.nextInt(100_000, 1_000_000).toString()
            val room = Room(code)
            if (rooms.putIfAbsent(code, room) == null) return room
        }
    }

    fun get(code: String): Room? = rooms[code]
    fun getOrCreate(code: String): Room = rooms.computeIfAbsent(code) { Room(it) }
    fun remove(code: String) { rooms.remove(code) }
}

private val log = LoggerFactory.getLogger("relay")
private val CODE = Regex("^[0-9]{6}$")

fun Application.relayModule(registry: RoomRegistry = RoomRegistry()) {
    install(WebSockets) {
        pingPeriod = 15.seconds
        maxFrameSize = 1L shl 20
    }
    routing {
        get("/health") { call.respondText("ok") }

        post("/rooms") {
            val room = registry.create()
            call.respondText("""{"code":"${room.code}"}""", ContentType.Application.Json, HttpStatusCode.Created)
        }

        get("/rooms/{code}") {
            val room = registry.get(call.parameters["code"].orEmpty())
            if (room == null) call.respondText("""{"error":"not found"}""", ContentType.Application.Json, HttpStatusCode.NotFound)
            else call.respondText("""{"code":"${room.code}","participants":${room.size}}""", ContentType.Application.Json)
        }

        webSocket("/rooms/{code}/ws") {
            val code = call.parameters["code"].orEmpty()
            if (!CODE.matches(code)) {
                close(CloseReason(CloseReason.Codes.CANNOT_ACCEPT, "Room codes are 6 digits"))
                return@webSocket
            }
            val room = registry.getOrCreate(code)
            val first = (incoming.receiveCatching().getOrNull() as? Frame.Text)?.readText()
                ?.let { runCatching { SessionCodec.decode(it) }.getOrNull() }
            val join = first?.message as? SessionMessage.Join
            if (first == null || join == null) {
                close(CloseReason(CloseReason.Codes.CANNOT_ACCEPT, "First message must be a join"))
                return@webSocket
            }
            val me = join.participant.id
            room.join(first, this)
            log.info("room {}: {} joined as {}", code, me, join.participant.role)
            try {
                for (frame in incoming) {
                    val text = (frame as? Frame.Text)?.readText() ?: continue
                    val e = runCatching { SessionCodec.decode(text) }.getOrNull() ?: continue
                    // The relay, not the client, decides who a message is from.
                    room.relay(e.copy(from = me))
                }
            } finally {
                if (room.leave(me, this)) registry.remove(code)
                log.info("room {}: {} left", code, me)
            }
        }
    }
}

fun main() {
    val port = System.getenv("PORT")?.toIntOrNull() ?: 8080
    embeddedServer(Netty, port = port, host = "0.0.0.0") { relayModule() }.start(wait = true)
}
