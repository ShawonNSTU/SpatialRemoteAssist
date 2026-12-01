package com.spatialremoteassist.relay

import com.spatialremoteassist.core.session.Peer
import com.spatialremoteassist.core.session.RelayConnection
import com.spatialremoteassist.core.session.RoomRegistry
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
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import kotlin.time.Duration.Companion.seconds

private val log = LoggerFactory.getLogger("relay")

/** Adapts a Ktor WebSocket session to the shared relay logic in core. */
private class KtorPeer(private val session: DefaultWebSocketSession) : Peer {
    @Volatile var closeReason: String? = null
        private set

    override fun send(text: String) { session.outgoing.trySend(Frame.Text(text)) }
    override fun close(reason: String) {
        closeReason = reason
        session.launch { session.close(CloseReason(CloseReason.Codes.CANNOT_ACCEPT, reason)) }
    }
}

/**
 * Session relay for use as a standalone server (e.g. a cloud host for a truly remote expert).
 * The owner app runs the same room logic itself for same-Wi-Fi demos.
 */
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
            if (!RoomRegistry.CODE.matches(code)) {
                close(CloseReason(CloseReason.Codes.CANNOT_ACCEPT, "Room codes are 6 digits"))
                return@webSocket
            }
            val peer = KtorPeer(this)
            val connection = RelayConnection(registry, code, peer)
            try {
                for (frame in incoming) {
                    val text = (frame as? Frame.Text)?.readText() ?: continue
                    connection.onText(text)
                    peer.closeReason?.let { reason ->
                        close(CloseReason(CloseReason.Codes.CANNOT_ACCEPT, reason))
                        return@webSocket
                    }
                }
            } finally {
                connection.onClose()
                log.info("room {}: {} left", code, connection.participantId)
            }
        }
    }
}

fun main() {
    val port = System.getenv("PORT")?.toIntOrNull() ?: 8080
    embeddedServer(Netty, port = port, host = "0.0.0.0") { relayModule() }.start(wait = true)
}
