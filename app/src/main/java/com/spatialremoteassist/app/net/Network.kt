package com.spatialremoteassist.app.net

import com.spatialremoteassist.core.session.Envelope
import com.spatialremoteassist.core.session.Participant
import com.spatialremoteassist.core.session.SessionCodec
import com.spatialremoteassist.core.session.SessionMessage
import com.spatialremoteassist.core.session.SessionState
import com.spatialremoteassist.core.smartthings.HttpRequest
import com.spatialremoteassist.core.smartthings.HttpResponse
import com.spatialremoteassist.core.smartthings.HttpTransport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

/** SmartThings REST over OkHttp with a personal access token. */
class OkHttpTransport(
    private val client: OkHttpClient,
    private val baseUrl: String,
    private val token: String,
) : HttpTransport {
    override suspend fun execute(request: HttpRequest): HttpResponse = withContext(Dispatchers.IO) {
        val builder = Request.Builder()
            .url(baseUrl.trimEnd('/') + request.path)
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")
        when (request.method) {
            "GET" -> builder.get()
            else -> builder.method(request.method, (request.body ?: "").toRequestBody(JSON))
        }
        client.newCall(builder.build()).execute().use { HttpResponse(it.code, it.body?.string().orEmpty()) }
    }

    companion object {
        val JSON = "application/json".toMediaType()
    }
}

class RelayApi(private val client: OkHttpClient, private val baseWsUrl: String = "") {
    private val httpBase = baseWsUrl.replaceFirst("ws://", "http://").replaceFirst("wss://", "https://")

    /** Creates a room on a hosted relay and returns its 6-digit code. */
    suspend fun createRoom(): String = withContext(Dispatchers.IO) {
        val request = Request.Builder().url("$httpBase/rooms").post("".toRequestBody(OkHttpTransport.JSON)).build()
        client.newCall(request).execute().use { r ->
            if (!r.isSuccessful) error("Relay returned HTTP ${r.code}")
            Regex("\\d{6}").find(r.body?.string().orEmpty())?.value ?: error("No room code in reply")
        }
    }

    fun connect(baseWsUrl: String, code: String, me: Participant): SessionClient =
        SessionClient(client, "${baseWsUrl.trimEnd('/')}/rooms/$code/ws", me)

    fun connect(code: String, me: Participant): SessionClient = connect(baseWsUrl, code, me)
}

enum class Connection { CONNECTING, CONNECTED, DISCONNECTED }

/**
 * One device's link to a session room. Local messages are applied to [state] at once
 * and sent to the relay; remote ones arrive through [incoming] and are applied too,
 * so every device converges on the same [SessionState].
 */
class SessionClient(
    private val client: OkHttpClient,
    private val url: String,
    val me: Participant,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val _state = MutableStateFlow(SessionState())
    val state: StateFlow<SessionState> = _state.asStateFlow()
    private val _connection = MutableStateFlow(Connection.CONNECTING)
    val connection: StateFlow<Connection> = _connection.asStateFlow()
    private val _closeReason = MutableStateFlow<String?>(null)
    /** Why the connection ended, when the other side said so. */
    val closeReason: StateFlow<String?> = _closeReason.asStateFlow()
    private val _incoming = MutableSharedFlow<Envelope>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val incoming: SharedFlow<Envelope> = _incoming.asSharedFlow()

    private var socket: WebSocket? = null
    private val lock = Any()
    private val pending = ArrayList<String>()
    private var joined = false

    fun open() {
        _connection.value = Connection.CONNECTING
        synchronized(lock) { joined = false }
        socket = client.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                synchronized(lock) {
                    // The relay needs the join first; anything sent while connecting follows it.
                    webSocket.send(SessionCodec.encode(Envelope(me.id, clock(), SessionMessage.Join(me))))
                    pending.forEach { webSocket.send(it) }
                    pending.clear()
                    joined = true
                }
                _connection.value = Connection.CONNECTED
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val e = runCatching { SessionCodec.decode(text) }.getOrNull() ?: return
                _state.update { it.apply(e) }
                _incoming.tryEmit(e)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                // The other side is closing (e.g. "No session with that code"): finish the handshake.
                if (reason.isNotBlank()) _closeReason.value = reason
                webSocket.close(1000, null)
                _connection.value = Connection.DISCONNECTED
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                _connection.value = Connection.DISCONNECTED
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                _closeReason.value = t.message ?: "Connection failed"
                _connection.value = Connection.DISCONNECTED
            }
        })
    }

    fun send(message: SessionMessage) {
        val e = Envelope(me.id, clock(), message)
        _state.update { it.apply(e) }
        val text = SessionCodec.encode(e)
        synchronized(lock) {
            if (joined) socket?.send(text) else if (socket != null) pending += text
        }
    }

    fun close() {
        synchronized(lock) { joined = false; pending.clear() }
        socket?.close(1000, "bye")
        socket = null
        _connection.value = Connection.DISCONNECTED
    }
}
