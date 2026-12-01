package com.spatialremoteassist.app

import android.app.Application
import com.spatialremoteassist.app.audio.MicAudioSource
import com.spatialremoteassist.app.audio.RobotAudioSource
import com.spatialremoteassist.app.audio.VirtualAudioSource
import com.spatialremoteassist.app.net.LocalSessionServer
import com.spatialremoteassist.app.net.OkHttpTransport
import com.spatialremoteassist.app.net.RelayApi
import com.spatialremoteassist.app.net.SessionDiscovery
import com.spatialremoteassist.core.guide.PhysicalWorld
import com.spatialremoteassist.core.guide.RealWorld
import com.spatialremoteassist.core.model.RobotPart
import com.spatialremoteassist.core.smartthings.RobotGateway
import com.spatialremoteassist.core.smartthings.SmartThingsRobotGateway
import com.spatialremoteassist.core.virtual.VirtualFault
import com.spatialremoteassist.core.virtual.VirtualRobotVacuum
import com.spatialremoteassist.core.virtual.VirtualSmartThingsBackend
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

enum class DeviceMode { VIRTUAL, SMARTTHINGS }

/** Build-time configuration from gradle.properties (see README). */
object AppConfig {
    val isExpert: Boolean = BuildConfig.IS_EXPERT
    val deviceMode: DeviceMode =
        if (BuildConfig.DEVICE_MODE.equals("smartthings", ignoreCase = true) && BuildConfig.SMARTTHINGS_TOKEN.isNotBlank())
            DeviceMode.SMARTTHINGS else DeviceMode.VIRTUAL
    /** Empty: sessions run inside the owner app on the local Wi-Fi. */
    val cloudRelayUrl: String = BuildConfig.RELAY_URL.trimEnd('/')
}

/** Where a session lives and how to reach it. */
data class SessionEndpoint(val code: String, val baseWsUrl: String, val shareAddress: String?, val port: Int? = null)

class SessionNotFound(message: String) : Exception(message)

/**
 * Everything the app shares. The rest of the app only sees [RobotGateway],
 * [PhysicalWorld] and [RobotAudioSource], so it runs the same code against the
 * virtual robot and the real one.
 */
class AppGraph(private val app: Application) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS)
        .pingInterval(15, TimeUnit.SECONDS)
        .build()

    val mode = AppConfig.deviceMode

    /** Present only in the owner app in virtual mode. The expert app never talks to a robot. */
    val virtualRobot: VirtualRobotVacuum? =
        if (!AppConfig.isExpert && mode == DeviceMode.VIRTUAL) VirtualRobotVacuum(VirtualFault.OBSTACLE, faultActiveAtStart = true) else null

    val gateway: RobotGateway by lazy {
        when (val robot = virtualRobot) {
            null -> SmartThingsRobotGateway(
                OkHttpTransport(http, "https://api.smartthings.com", BuildConfig.SMARTTHINGS_TOKEN),
                BuildConfig.SMARTTHINGS_DEVICE_ID,
            )
            else -> VirtualSmartThingsBackend(robot, label = "POWERbot", roomName = "Hotel lobby · Level 2").let { SmartThingsRobotGateway(it, it.deviceId) }
        }
    }

    val world: PhysicalWorld = when (val robot = virtualRobot) {
        null -> RealWorld
        else -> object : PhysicalWorld {
            override fun ownerServiced(part: RobotPart) = robot.servicePart(part)
            override fun ownerReplaced(part: RobotPart) = robot.replacePart(part)
        }
    }

    val audio: RobotAudioSource by lazy {
        when (val robot = virtualRobot) {
            null -> MicAudioSource(app)
            else -> VirtualAudioSource(robot)
        }
    }

    val discovery = SessionDiscovery(app)
    private var localServer: LocalSessionServer? = null

    /** Starts a new session that others can join. */
    suspend fun hostSession(): SessionEndpoint {
        if (AppConfig.cloudRelayUrl.isNotBlank()) {
            val api = RelayApi(http, AppConfig.cloudRelayUrl)
            return SessionEndpoint(api.createRoom(), AppConfig.cloudRelayUrl, null)
        }
        val server = withContext(Dispatchers.IO) {
            localServer ?: run {
                // Usual port first; if something else holds it, try the next few.
                (0 until 8).firstNotNullOfOrNull { i ->
                    val s = LocalSessionServer(LocalSessionServer.PORT + i)
                    s.start()
                    if (s.awaitStarted()) s else { runCatching { s.stop(100) }; null }
                } ?: error("Couldn't start the session on this device")
            }.also { localServer = it }
        }
        val port = server.port
        val code = server.registry.create().code
        discovery.advertise(code, port)
        val shown = discovery.localAddress()?.let { if (port == LocalSessionServer.PORT) it else "$it:$port" }
        return SessionEndpoint(code, "ws://127.0.0.1:$port", shown, port)
    }

    /**
     * Finds a session by code: on the cloud relay if one is configured, otherwise on this
     * Wi-Fi. [manualAddress] (an IP, optionally with :port) skips discovery.
     */
    suspend fun locateSession(code: String, manualAddress: String?): SessionEndpoint {
        if (AppConfig.cloudRelayUrl.isNotBlank()) return SessionEndpoint(code, AppConfig.cloudRelayUrl, null)
        val address = manualAddress?.trim()?.takeIf { it.isNotEmpty() }
            ?.let { if (it.contains(':')) it else "$it:${LocalSessionServer.PORT}" }
            ?: discovery.find(code)
            ?: throw SessionNotFound("Couldn't find session $code on this Wi-Fi. Check both devices are on the same network, or enter the address shown on the technician's phone.")
        return SessionEndpoint(code, "ws://$address", null)
    }

    fun stopHosting() {
        discovery.stopAdvertising()
    }

    val relay = RelayApi(http)

    init {
        virtualRobot?.let { robot -> scope.launch { robot.run() } }
    }
}

class SpatialRemoteAssistApp : Application() {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this)
    }
}
