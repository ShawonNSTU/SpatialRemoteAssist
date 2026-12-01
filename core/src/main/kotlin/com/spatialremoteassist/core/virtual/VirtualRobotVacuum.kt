package com.spatialremoteassist.core.virtual

import com.spatialremoteassist.core.model.MapPoint
import com.spatialremoteassist.core.model.OperatingState
import com.spatialremoteassist.core.model.RobotError
import com.spatialremoteassist.core.model.RobotPart
import com.spatialremoteassist.core.model.SelfTestResult
import com.spatialremoteassist.core.model.StuckCause
import com.spatialremoteassist.core.model.StuckEvent
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.coroutines.coroutineContext
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

/** Fault the virtual robot develops. */
enum class VirtualFault(val error: RobotError, val part: RobotPart?) {
    NONE(RobotError.NONE, null),
    BRUSH_TANGLE(RobotError.BRUSH_JAMMED, RobotPart.MAIN_BRUSH),
    WHEEL_HAIR(RobotError.WHEEL_STUCK, RobotPart.LEFT_WHEEL),
    CAMERA_BLOCKED(RobotError.CAMERA_BLOCKED, RobotPart.NAV_CAMERA),
    FILTER_CLOGGED(RobotError.SUCTION_LOW, RobotPart.FILTER),
    CLIFF_SENSOR_DIRTY(RobotError.CLIFF_SENSOR_DIRTY, RobotPart.CLIFF_SENSORS),
    /** Something on the floor (a cable, a sock) stopped the robot; its bumper is pressed. */
    OBSTACLE(RobotError.ROBOT_STUCK, RobotPart.BUMPER),
}

/** Immutable view of the simulator, used by the virtual SmartThings backend. */
data class VirtualRobotState(
    val state: OperatingState,
    val error: RobotError,
    val battery: Float,
    val batteryHealth: Int,
    val suction: Int,
    val brushCurrent: Float,
    val leftWheelCurrent: Float,
    val rightWheelCurrent: Float,
    val navCameraClear: Boolean,
    val bumperPressed: Boolean,
    val cliffSignal: Int,
    val wear: Map<RobotPart, Float>,
    val firmwareVersion: String,
    val firmwareUpdateAvailable: Boolean,
    val selfTest: SelfTestResult?,
    val path: List<MapPoint>,
    val stuckEvents: List<StuckEvent>,
    val activeFault: VirtualFault,
    val faultPresent: Boolean,
    val noGoZones: List<Triple<Float, Float, Float>>,
)

/**
 * A simulated Samsung POWERbot robot vacuum.
 *
 * It behaves like the physical robot as far as the app can tell: telemetry drifts
 * with noise, the battery drains while cleaning and recharges on the dock, parts wear,
 * a configured fault develops during cleaning and raises the matching error code, and
 * commands (start, dock, self-test, firmware update) take time to complete.
 *
 * Physical actions the owner performs (cleaning a brush, wiping a sensor) are
 * reported through [servicePart] / [replacePart]; with a real robot those happen
 * in the real world and need no call.
 */
class VirtualRobotVacuum(
    fault: VirtualFault = VirtualFault.BRUSH_TANGLE,
    faultActiveAtStart: Boolean = true,
    seed: Long = 7L,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val random = Random(seed)
    private val lock = Any()

    var fault: VirtualFault = fault
        private set
    private var state = OperatingState.CHARGING
    private var faultPresent = false
    private var faultProgress = 0f
    private var faultResolved = false
    private var error = RobotError.NONE
    private var battery = 64f
    private var batteryHealth = 94
    private val wear = mutableMapOf(
        RobotPart.MAIN_BRUSH to 9f,
        RobotPart.FILTER to 18f,
        RobotPart.CLIFF_SENSORS to 80f,
    )
    private var firmwareVersion = "2026.10.2"
    private var firmwareUpdateAvailable = true
    private var selfTest: SelfTestResult? = null
    private var pendingSelfTest: RobotPart? = null
    private var busySecondsLeft = 0f
    private var routeIndex = 0
    private var routeT = 0f
    private val path = ArrayList<MapPoint>(SEED_PATH)
    private val stuckEvents = ArrayList<StuckEvent>()
    private val noGoZones = ArrayList<Triple<Float, Float, Float>>()

    init {
        reset(fault, faultActiveAtStart)
    }

    /** Starts a fresh scenario: the demo's "select the robot's simulated issue". */
    fun reset(fault: VirtualFault, faultActive: Boolean = true) = synchronized(lock) {
        this.fault = fault
        faultPresent = faultActive && fault != VirtualFault.NONE
        faultProgress = if (faultPresent) 1f else 0f
        faultResolved = false
        error = if (faultPresent) fault.error else RobotError.NONE
        state = if (faultPresent) OperatingState.ERROR else OperatingState.CHARGING
        battery = 64f
        wear.clear()
        wear += mapOf(RobotPart.MAIN_BRUSH to 9f, RobotPart.FILTER to 18f, RobotPart.CLIFF_SENSORS to 80f)
        firmwareVersion = "2026.10.2"
        firmwareUpdateAvailable = true
        selfTest = null
        pendingSelfTest = null
        busySecondsLeft = 0f
        routeIndex = 0
        routeT = 0f
        path.clear(); path += SEED_PATH
        noGoZones.clear()
        stuckEvents.clear()
        val now = clock()
        SEED_STUCK.forEachIndexed { i, (x, y, cause) ->
            stuckEvents += StuckEvent(x, y, cause, now - (i + 1) * 9 * 3_600_000L)
        }
        if (faultPresent && fault == VirtualFault.OBSTACLE) stuckEvents += StuckEvent(2.1f, 1.95f, StuckCause.CABLE, now - 4 * 60_000L)
    }

    fun snapshot(): VirtualRobotState = synchronized(lock) {
        val noise = { random.nextDouble(-0.04, 0.04).toFloat() }
        val brush = when {
            fault == VirtualFault.BRUSH_TANGLE && faultPresent -> 1f + 1.4f * faultProgress
            else -> 1f
        } + noise()
        val leftWheel = when {
            fault == VirtualFault.WHEEL_HAIR && faultPresent -> 1f + 1.8f * faultProgress
            fault == VirtualFault.OBSTACLE && faultPresent -> 1.6f
            else -> 1f
        }
        val suction = if (fault == VirtualFault.FILTER_CLOGGED && faultPresent) (100 - 45 * faultProgress).toInt() else
            (70 + (wear[RobotPart.FILTER] ?: 100f) / 100f * 30).toInt()
        val cliff = if (fault == VirtualFault.CLIFF_SENSOR_DIRTY && faultPresent) (100 - 65 * faultProgress).toInt() else 96
        VirtualRobotState(
            state = state,
            error = error,
            battery = battery,
            batteryHealth = batteryHealth,
            suction = suction.coerceIn(0, 100),
            brushCurrent = brush,
            leftWheelCurrent = leftWheel + noise(),
            rightWheelCurrent = (if (fault == VirtualFault.OBSTACLE && faultPresent) 1.6f else 1f) + noise(),
            navCameraClear = !(fault == VirtualFault.CAMERA_BLOCKED && faultPresent && faultProgress > 0.5f),
            bumperPressed = fault == VirtualFault.OBSTACLE && faultPresent,
            cliffSignal = cliff,
            wear = wear.toMap(),
            firmwareVersion = firmwareVersion,
            firmwareUpdateAvailable = firmwareUpdateAvailable,
            selfTest = selfTest,
            path = path.toList(),
            stuckEvents = stuckEvents.toList(),
            activeFault = fault,
            faultPresent = faultPresent,
            noGoZones = noGoZones.toList(),
        )
    }

    /** Advances the simulation. Call regularly; [run] does it for you. */
    fun tick(dtSeconds: Float) = synchronized(lock) {
        when (state) {
            OperatingState.CLEANING -> {
                battery = max(0f, battery - 0.03f * dtSeconds)
                wear.keys.forEach { wear[it] = max(0f, wear.getValue(it) - 0.0004f * dtSeconds) }
                advanceRoute(dtSeconds)
                if (fault != VirtualFault.NONE && !faultResolved) {
                    faultPresent = true
                    faultProgress = min(1f, faultProgress + dtSeconds / 20f)
                    if (faultProgress >= 1f) raise(fault.error)
                }
                if (battery < 15f) state = OperatingState.RETURNING
            }
            OperatingState.RETURNING -> {
                busySecondsLeft -= dtSeconds
                if (busySecondsLeft <= 0f) state = OperatingState.CHARGING
            }
            OperatingState.CHARGING -> battery = min(100f, battery + 0.08f * dtSeconds)
            OperatingState.SELF_TEST -> {
                busySecondsLeft -= dtSeconds
                if (busySecondsLeft <= 0f) finishSelfTest()
            }
            OperatingState.UPDATING -> {
                busySecondsLeft -= dtSeconds
                if (busySecondsLeft <= 0f) {
                    firmwareVersion = "2026.11.1"
                    firmwareUpdateAvailable = false
                    state = if (error != RobotError.NONE) OperatingState.ERROR else OperatingState.IDLE
                }
            }
            else -> Unit
        }
    }

    /** Ticks in real time until the coroutine is cancelled. */
    suspend fun run(tickMs: Long = 500) {
        var last = clock()
        while (coroutineContext.isActive) {
            delay(tickMs)
            val now = clock()
            tick((now - last) / 1000f)
            last = now
        }
    }

    // ---- commands (called by the virtual SmartThings backend) ----

    fun startCleaning(): Boolean = synchronized(lock) {
        if (state == OperatingState.UPDATING || state == OperatingState.SELF_TEST) return false
        if (state == OperatingState.ERROR) {
            // Pressing start after the cause is gone clears the error, as on the real robot.
            if (faultPresent) return false
            error = RobotError.NONE
        }
        state = OperatingState.CLEANING
        true
    }

    fun pause(): Boolean = synchronized(lock) {
        if (state != OperatingState.CLEANING) return false
        state = OperatingState.PAUSED
        true
    }

    fun returnToDock(): Boolean = synchronized(lock) {
        if (state == OperatingState.UPDATING || state == OperatingState.SELF_TEST) return false
        state = OperatingState.RETURNING
        busySecondsLeft = 4f
        true
    }

    fun runSelfTest(part: RobotPart): Boolean = synchronized(lock) {
        if (state == OperatingState.UPDATING || state == OperatingState.CLEANING) return false
        pendingSelfTest = part
        state = OperatingState.SELF_TEST
        busySecondsLeft = 3f
        true
    }

    fun clearError(): Boolean = synchronized(lock) {
        // The robot refuses to clear an error while the cause is still physically there.
        if (faultPresent && faultProgress >= 1f) return false
        error = RobotError.NONE
        if (state == OperatingState.ERROR) state = OperatingState.IDLE
        true
    }

    fun installFirmware(): Boolean = synchronized(lock) {
        if (!firmwareUpdateAvailable || state == OperatingState.CLEANING) return false
        state = OperatingState.UPDATING
        busySecondsLeft = 6f
        true
    }

    fun addNoGoZone(x: Float, y: Float, radius: Float): Boolean = synchronized(lock) {
        noGoZones += Triple(x, y, radius)
        true
    }

    // ---- physical world ----

    /** The owner cleaned or unblocked [part] by hand. */
    fun servicePart(part: RobotPart) = synchronized(lock) {
        val faultPart = fault.part
        val matches = faultPart == part ||
            (fault == VirtualFault.WHEEL_HAIR && (part == RobotPart.LEFT_WHEEL || part == RobotPart.RIGHT_WHEEL))
        if (matches) {
            faultResolved = true
            faultPresent = false
            faultProgress = 0f
        }
    }

    /** The owner fitted a new [part]. */
    fun replacePart(part: RobotPart) = synchronized(lock) {
        servicePart(part)
        if (wear.containsKey(part)) wear[part] = 100f
    }

    private fun raise(e: RobotError) {
        error = e
        state = OperatingState.ERROR
    }

    private fun finishSelfTest() {
        val part = pendingSelfTest ?: RobotPart.MAIN_BRUSH
        val affected = faultPresent && (fault.part == part ||
            (fault == VirtualFault.WHEEL_HAIR && part == RobotPart.RIGHT_WHEEL))
        val detail = if (affected) {
            when (fault) {
                VirtualFault.BRUSH_TANGLE -> "Brush motor current 2.4x normal at 600 rpm"
                VirtualFault.WHEEL_HAIR -> "Left wheel drags: current 2.8x normal"
                VirtualFault.OBSTACLE -> "Bumper held in: something is pressing on the front"
                VirtualFault.CAMERA_BLOCKED -> "Camera image blocked or blurred"
                VirtualFault.FILTER_CLOGGED -> "Airflow 55% of rated"
                VirtualFault.CLIFF_SENSOR_DIRTY -> "Cliff sensor signal 35%"
                VirtualFault.NONE -> ""
            }
        } else "${part.displayName} within normal range"
        selfTest = SelfTestResult(part, !affected, detail, clock())
        pendingSelfTest = null
        if (affected) error = fault.error else if (!faultPresent) error = RobotError.NONE
        state = if (error != RobotError.NONE) OperatingState.ERROR else OperatingState.IDLE
    }

    private fun advanceRoute(dt: Float) {
        val a = ROUTE[routeIndex]
        val b = ROUTE[(routeIndex + 1) % ROUTE.size]
        val segment = max(0.01f, hypot(b.x - a.x, b.y - a.y))
        routeT += 0.25f * dt / segment
        while (routeT >= 1f) {
            routeT -= 1f
            routeIndex = (routeIndex + 1) % ROUTE.size
        }
        val p = ROUTE[routeIndex]
        val q = ROUTE[(routeIndex + 1) % ROUTE.size]
        path += MapPoint(p.x + (q.x - p.x) * routeT, p.y + (q.y - p.y) * routeT)
        if (path.size > 400) path.subList(0, path.size - 400).clear()
    }

    companion object {
        /** Living room loop, metres. */
        val ROUTE = listOf(
            MapPoint(0.4f, 0.4f), MapPoint(4.6f, 0.4f), MapPoint(4.6f, 1.2f), MapPoint(0.4f, 1.2f),
            MapPoint(0.4f, 2.0f), MapPoint(4.6f, 2.0f), MapPoint(4.6f, 2.8f), MapPoint(0.4f, 2.8f),
            MapPoint(0.4f, 3.5f), MapPoint(4.6f, 3.5f),
        )
        private val SEED_PATH = ROUTE
        private val SEED_STUCK = listOf(
            Triple(1.22f, 0.83f, StuckCause.CABLE), Triple(1.18f, 0.79f, StuckCause.CABLE),
            Triple(1.27f, 0.88f, StuckCause.CABLE), Triple(1.20f, 0.90f, StuckCause.CABLE),
            Triple(2.61f, 3.12f, StuckCause.LOW_FURNITURE), Triple(2.55f, 3.05f, StuckCause.LOW_FURNITURE),
            Triple(4.02f, 1.91f, StuckCause.RUG_FRINGE), Triple(3.95f, 1.86f, StuckCause.RUG_FRINGE),
            Triple(4.08f, 1.97f, StuckCause.RUG_FRINGE),
        )
    }
}
