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

/** RECONNECTING: the link dropped (screen off, Wi-Fi hiccup) and is being restored automatically. */
enum class Connection { CONNECTING, CONNECTED, RECONNECTING, DISCONNECTED }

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

    @Volatile private var socket: WebSocket? = null
    private val lock = Any()
    private val pending = ArrayList<String>()
    private var joined = false
    @Volatile private var closedByUs = false
    private var attempt = 0
    private val reconnector = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "session-reconnect").apply { isDaemon = true } }
    private var retry: java.util.concurrent.ScheduledFuture<*>? = null
    /** While true a dropped link waits for [reconnectNow] (like a phone with its screen off). */
    @Volatile private var holdReconnect = false

    /** Test hook: the network drops as when the screen goes off; nothing reconnects until [reconnectNow]. */
    @androidx.annotation.VisibleForTesting
    fun simulateNetworkLoss() {
        holdReconnect = true
        socket?.cancel()
    }

    fun open() {
        closedByUs = false
        attempt = 0
        connect()
    }

    /** Reconnects at once if the link is down (e.g. the app came back from screen-off). */
    fun reconnectNow() {
        holdReconnect = false
        if (closedByUs || _connection.value == Connection.CONNECTED || _connection.value == Connection.CONNECTING) return
        retry?.cancel(false)
        connect()
    }

    private fun connect() {
        _connection.value = if (attempt == 0) Connection.CONNECTING else Connection.RECONNECTING
        synchronized(lock) { joined = false }
        socket = client.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (webSocket !== socket) return
                synchronized(lock) {
                    // The host needs the join first (same identity as before, so a reconnect
                    // replaces the old link and gets the full current state); queued sends follow.
                    webSocket.send(SessionCodec.encode(Envelope(me.id, clock(), SessionMessage.Join(me))))
                    pending.forEach { webSocket.send(it) }
                    pending.clear()
                    joined = true
                }
                attempt = 0
                _closeReason.value = null
                _connection.value = Connection.CONNECTED
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (webSocket !== socket) return
                val e = runCatching { SessionCodec.decode(text) }.getOrNull() ?: return
                _state.update { it.apply(e) }
                _incoming.tryEmit(e)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                if (webSocket !== socket) return
                if (reason.isNotBlank()) _closeReason.value = reason
                dropped(final = isFinal(reason))
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (webSocket !== socket) return
                dropped(final = isFinal(reason))
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (webSocket !== socket) return
                _closeReason.value = t.message ?: "Connection failed"
                dropped(final = false)
            }
        })
    }

    /** A deliberate end (wrong code, session over) isn't retried; a dropped link is. */
    private fun isFinal(reason: String) = reason.contains("No session") || reason.contains("6 digits") ||
        reason.contains("ended", ignoreCase = true) || reason.contains("join first", ignoreCase = true)

    private fun dropped(final: Boolean) {
        synchronized(lock) { joined = false }
        if (closedByUs || final) { _connection.value = Connection.DISCONNECTED; return }
        _connection.value = Connection.RECONNECTING
        if (holdReconnect) return
        val delayMs = (1000L shl attempt.coerceAtMost(3)).coerceAtMost(10_000L)
        attempt++
        retry?.cancel(false)
        retry = runCatching { reconnector.schedule({ if (!closedByUs) connect() }, delayMs, java.util.concurrent.TimeUnit.MILLISECONDS) }.getOrNull()
    }

    fun send(message: SessionMessage) {
        val e = Envelope(me.id, clock(), message)
        // Guidance commands are applied when the host echoes them back, in the host's order.
        if (message !is SessionMessage.Guide) _state.update { it.apply(e) }
        val text = SessionCodec.encode(e)
        synchronized(lock) {
            if (joined) socket?.send(text) else pending += text
        }
    }

    fun close() {
        closedByUs = true
        retry?.cancel(false)
        synchronized(lock) { joined = false; pending.clear() }
        socket?.close(1000, "bye")
        socket = null
        _connection.value = Connection.DISCONNECTED
        reconnector.shutdownNow()
    }
}
