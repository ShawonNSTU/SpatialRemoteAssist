package com.spatialremoteassist.app

import android.app.Application
import com.spatialremoteassist.app.audio.MicAudioSource
import com.spatialremoteassist.app.audio.RobotAudioSource
import com.spatialremoteassist.app.audio.VirtualAudioSource
import com.spatialremoteassist.app.net.OkHttpTransport
import com.spatialremoteassist.app.net.RelayApi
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
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

enum class DeviceMode { VIRTUAL, SMARTTHINGS }

/** Build-time configuration from gradle.properties (see README). */
object AppConfig {
    val deviceMode: DeviceMode =
        if (BuildConfig.DEVICE_MODE.equals("smartthings", ignoreCase = true) && BuildConfig.SMARTTHINGS_TOKEN.isNotBlank())
            DeviceMode.SMARTTHINGS else DeviceMode.VIRTUAL
    val relayUrl: String = BuildConfig.RELAY_URL.trimEnd('/')
}

/**
 * Everything the app shares. The rest of the app only sees [RobotGateway],
 * [PhysicalWorld] and [RobotAudioSource], so it runs the same code against the
 * virtual robot and the real one.
 */
class AppGraph(app: Application) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .pingInterval(15, TimeUnit.SECONDS)
        .build()

    val mode = AppConfig.deviceMode

    /** Present only in virtual mode. */
    val virtualRobot: VirtualRobotVacuum? =
        if (mode == DeviceMode.VIRTUAL) VirtualRobotVacuum(VirtualFault.BRUSH_TANGLE, faultActiveAtStart = true) else null

    val gateway: RobotGateway = when (val robot = virtualRobot) {
        null -> SmartThingsRobotGateway(
            OkHttpTransport(http, "https://api.smartthings.com", BuildConfig.SMARTTHINGS_TOKEN),
            BuildConfig.SMARTTHINGS_DEVICE_ID,
        )
        else -> VirtualSmartThingsBackend(robot).let { SmartThingsRobotGateway(it, it.deviceId) }
    }

    val world: PhysicalWorld = when (val robot = virtualRobot) {
        null -> RealWorld
        else -> object : PhysicalWorld {
            override fun ownerServiced(part: RobotPart) = robot.servicePart(part)
            override fun ownerReplaced(part: RobotPart) = robot.replacePart(part)
        }
    }

    val audio: RobotAudioSource = when (val robot = virtualRobot) {
        null -> MicAudioSource(app)
        else -> VirtualAudioSource(robot)
    }

    val relay = RelayApi(http, AppConfig.relayUrl)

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
