package com.spatialremoteassist.app.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import com.spatialremoteassist.core.session.Peer
import com.spatialremoteassist.core.session.RelayConnection
import com.spatialremoteassist.core.session.RoomRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import org.java_websocket.WebSocket
import org.java_websocket.handshake.ClientHandshake
import org.java_websocket.server.WebSocketServer
import java.net.Inet4Address
import java.net.InetSocketAddress

/**
 * Runs the session relay inside the owner app, so a phone, a tablet and the expert can
 * work together on the same Wi-Fi with nothing else installed.
 */
class LocalSessionServer(port: Int) : WebSocketServer(InetSocketAddress(port)) {
    val registry = RoomRegistry()
    private val started = CompletableDeferred<Unit>()

    init {
        isReuseAddr = true
        connectionLostTimeout = 20
    }

    private class JwsPeer(private val socket: WebSocket) : Peer {
        override fun send(text: String) { if (socket.isOpen) socket.send(text) }
        override fun close(reason: String) = socket.close(4000, reason)
    }

    override fun onOpen(conn: WebSocket, handshake: ClientHandshake) {
        val code = Regex("^/rooms/([0-9]{6})/ws$").find(handshake.resourceDescriptor)?.groupValues?.get(1)
        if (code == null) { conn.close(4000, "Room codes are 6 digits"); return }
        conn.setAttachment(RelayConnection(registry, code, JwsPeer(conn), createRoomsOnJoin = false))
    }

    override fun onMessage(conn: WebSocket, message: String) {
        conn.getAttachment<RelayConnection>()?.onText(message)
    }

    override fun onClose(conn: WebSocket, code: Int, reason: String?, remote: Boolean) {
        conn.getAttachment<RelayConnection>()?.onClose()
    }

    override fun onError(conn: WebSocket?, ex: Exception) {
        if (conn == null && !started.isCompleted) started.completeExceptionally(ex)
    }

    override fun onStart() { started.complete(Unit) }

    suspend fun awaitStarted(): Boolean = withTimeoutOrNull(5_000) { runCatching { started.await() }.isSuccess } ?: false

    companion object {
        const val PORT = 8737
    }
}

/** Advertises and finds sessions on the local network (DNS-SD / mDNS). */
class SessionDiscovery(private val context: Context) {
    private val nsd = context.getSystemService(NsdManager::class.java)
    private var registration: NsdManager.RegistrationListener? = null

    fun advertise(code: String, port: Int) {
        stopAdvertising()
        val info = NsdServiceInfo().apply {
            serviceName = "$NAME_PREFIX$code"
            serviceType = SERVICE_TYPE
            setPort(port)
            setAttribute("code", code)
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) = Unit
            override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) = Unit
            override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
            override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) = Unit
        }
        registration = listener
        nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
    }

    fun stopAdvertising() {
        registration?.let { runCatching { nsd.unregisterService(it) } }
        registration = null
    }

    /** Looks for the session with [code] on this network. Returns "host:port" or null. */
    @Suppress("DEPRECATION")
    suspend fun find(code: String, timeoutMs: Long = 10_000): String? {
        val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
        val lock = wifi?.createMulticastLock("arcare-discovery")?.apply { setReferenceCounted(false); acquire() }
        val result = CompletableDeferred<String?>()
        val discovery = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) { result.complete(null) }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onServiceLost(info: NsdServiceInfo) = Unit
            override fun onServiceFound(info: NsdServiceInfo) {
                if (!info.serviceName.contains(code)) return
                nsd.resolveService(info, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) = Unit
                    override fun onServiceResolved(info: NsdServiceInfo) {
                        val host = info.host?.hostAddress ?: return
                        result.complete(if (host.contains(':')) "[$host]:${info.port}" else "$host:${info.port}")
                    }
                })
            }
        }
        return try {
            nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discovery)
            withTimeoutOrNull(timeoutMs) { result.await() }
        } finally {
            runCatching { nsd.stopServiceDiscovery(discovery) }
            lock?.release()
        }
    }

    /** This device's Wi-Fi IPv4 address, shown so others can type it in if discovery is blocked. */
    fun localAddress(): String? {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return null
        val props = cm.getLinkProperties(cm.activeNetwork) ?: return null
        return props.linkAddresses.map { it.address }.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }?.hostAddress
    }

    companion object {
        const val SERVICE_TYPE = "_arcare._tcp"
        const val NAME_PREFIX = "ARCare-"
    }
}
