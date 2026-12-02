package com.spatialremoteassist.core.smartthings

import com.spatialremoteassist.core.model.MapPoint
import com.spatialremoteassist.core.model.OperatingState
import com.spatialremoteassist.core.model.PartWear
import com.spatialremoteassist.core.model.RobotError
import com.spatialremoteassist.core.model.RobotPart
import com.spatialremoteassist.core.model.RobotSnapshot
import com.spatialremoteassist.core.model.SelfTestResult
import com.spatialremoteassist.core.model.StuckCause
import com.spatialremoteassist.core.model.StuckEvent
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** Minimal HTTP abstraction so the same gateway runs against the real cloud or the virtual robot. */
data class HttpRequest(val method: String, val path: String, val body: String? = null)

data class HttpResponse(val code: Int, val body: String) {
    val isSuccessful: Boolean get() = code in 200..299
}

fun interface HttpTransport {
    suspend fun execute(request: HttpRequest): HttpResponse
}

class SmartThingsException(message: String, val httpCode: Int? = null) : Exception(message)

/**
 * SmartThings capability and attribute names the app reads and writes.
 *
 * `battery` and `robotCleanerMovement` are standard SmartThings capabilities.
 * The `sra.*` capabilities carry diagnostic telemetry (motor currents, wear, map
 * history). When the physical robot is onboarded, map its manufacturer-specific
 * capabilities onto these names here; nothing else in the app needs to change.
 */
object Capabilities {
    const val MAIN = "main"
    const val BATTERY = "battery"
    const val MOVEMENT = "robotCleanerMovement"
    const val SOFTWARE_UPDATE = "samsungce.softwareUpdate"
    const val DIAGNOSTICS = "sra.robotDiagnostics"
    const val CONSUMABLES = "sra.robotConsumables"
    const val HISTORY = "sra.cleaningHistory"
    const val SELF_TEST = "sra.selfTest"
}

sealed interface RobotCommand {
    data object StartCleaning : RobotCommand
    data object Pause : RobotCommand
    data object ReturnToDock : RobotCommand
    data class RunSelfTest(val part: RobotPart) : RobotCommand
    data object ClearError : RobotCommand
    data object InstallFirmware : RobotCommand
    data class AddNoGoZone(val x: Float, val y: Float, val radiusM: Float) : RobotCommand
}

data class CommandResult(val accepted: Boolean, val message: String)

interface RobotGateway {
    val deviceId: String
    suspend fun fetchSnapshot(): RobotSnapshot
    suspend fun send(command: RobotCommand): CommandResult

    /** Polls the device. SmartThings also offers subscriptions; polling keeps the POC simple. */
    fun observe(intervalMs: Long = 2_000): Flow<RobotSnapshot> = flow {
        while (true) {
            emit(fetchSnapshot())
            delay(intervalMs)
        }
    }
}

/** Talks to a robot vacuum through the SmartThings REST API (`/v1/devices/...`). */
class SmartThingsRobotGateway(
    private val transport: HttpTransport,
    override val deviceId: String,
    private val clock: () -> Long = System::currentTimeMillis,
) : RobotGateway {

    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun fetchSnapshot(): RobotSnapshot {
        val device = getJson("/v1/devices/$deviceId")
        val status = getJson("/v1/devices/$deviceId/status")
        val health = runCatching { getJson("/v1/devices/$deviceId/health") }.getOrNull()
        return parseSnapshot(device, status, health, clock())
    }

    override suspend fun send(command: RobotCommand): CommandResult {
        val body = buildJsonObject {
            put("commands", buildJsonArray { add(commandJson(command)) })
        }.toString()
        val response = transport.execute(HttpRequest("POST", "/v1/devices/$deviceId/commands", body))
        if (!response.isSuccessful) {
            return CommandResult(false, "SmartThings returned HTTP ${response.code}")
        }
        val status = runCatching {
            json.parseToJsonElement(response.body).jsonObject["results"]!!.jsonArray
                .first().jsonObject["status"]!!.jsonPrimitive.content
        }.getOrDefault("UNKNOWN")
        return CommandResult(status == "ACCEPTED" || status == "COMPLETED", status)
    }

    private suspend fun getJson(path: String): JsonObject {
        val response = transport.execute(HttpRequest("GET", path))
        if (!response.isSuccessful) throw SmartThingsException("GET $path failed: HTTP ${response.code}", response.code)
        return json.parseToJsonElement(response.body).jsonObject
    }

    companion object {
        fun commandJson(command: RobotCommand): JsonObject {
            fun cmd(capability: String, name: String, vararg args: JsonElement) = buildJsonObject {
                put("component", Capabilities.MAIN)
                put("capability", capability)
                put("command", name)
                put("arguments", JsonArray(args.toList()))
            }
            return when (command) {
                RobotCommand.StartCleaning -> cmd(Capabilities.MOVEMENT, "setRobotCleanerMovement", JsonPrimitive("cleaning"))
                RobotCommand.Pause -> cmd(Capabilities.MOVEMENT, "setRobotCleanerMovement", JsonPrimitive("pause"))
                RobotCommand.ReturnToDock -> cmd(Capabilities.MOVEMENT, "setRobotCleanerMovement", JsonPrimitive("homing"))
                is RobotCommand.RunSelfTest -> cmd(Capabilities.SELF_TEST, "runSelfTest", JsonPrimitive(command.part.name))
                RobotCommand.ClearError -> cmd(Capabilities.DIAGNOSTICS, "clearError")
                RobotCommand.InstallFirmware -> cmd(Capabilities.SOFTWARE_UPDATE, "update")
                is RobotCommand.AddNoGoZone -> cmd(
                    Capabilities.HISTORY, "addNoGoZone",
                    JsonPrimitive(command.x), JsonPrimitive(command.y), JsonPrimitive(command.radiusM),
                )
            }
        }

        private fun JsonObject.attr(capability: String, attribute: String): JsonElement? =
            (this["components"] as? JsonObject)
                ?.get(Capabilities.MAIN)?.let { it as? JsonObject }
                ?.get(capability)?.let { it as? JsonObject }
                ?.get(attribute)?.let { it as? JsonObject }
                ?.get("value")
                ?.takeUnless { it is JsonNull }

        private fun JsonObject.int(cap: String, attr: String, default: Int) =
            attr(cap, attr)?.jsonPrimitive?.intOrNull ?: default

        private fun JsonObject.float(cap: String, attr: String, default: Float) =
            attr(cap, attr)?.jsonPrimitive?.floatOrNull ?: default

        private fun JsonObject.string(cap: String, attr: String) =
            attr(cap, attr)?.jsonPrimitive?.contentOrNull

        private fun JsonObject.bool(cap: String, attr: String, default: Boolean) =
            attr(cap, attr)?.jsonPrimitive?.booleanOrNull ?: default

        fun movementToState(movement: String?, error: RobotError): OperatingState = when {
            error != RobotError.NONE -> OperatingState.ERROR
            movement == "cleaning" || movement == "point" || movement == "after" -> OperatingState.CLEANING
            movement == "homing" -> OperatingState.RETURNING
            movement == "charging" -> OperatingState.CHARGING
            movement == "pause" -> OperatingState.PAUSED
            movement == "alarm" -> OperatingState.ERROR
            else -> OperatingState.IDLE
        }

        /** Converts SmartThings JSON into a [RobotSnapshot]. Missing attributes fall back to neutral values. */
        fun parseSnapshot(device: JsonObject, status: JsonObject, health: JsonObject?, now: Long): RobotSnapshot {
            val error = RobotError.fromCode(status.string(Capabilities.DIAGNOSTICS, "errorCode"))
            val movement = status.string(Capabilities.MOVEMENT, "robotCleanerMovement")
            val operating = status.string(Capabilities.DIAGNOSTICS, "operatingState")
                ?.let { s -> OperatingState.entries.firstOrNull { it.name == s } }
            val wear = (status.attr(Capabilities.CONSUMABLES, "remaining") as? JsonObject)
                ?.mapNotNull { (key, value) ->
                    val part = RobotPart.entries.firstOrNull { it.name == key } ?: return@mapNotNull null
                    val pct = value.jsonPrimitive.intOrNull ?: return@mapNotNull null
                    PartWear(part, pct.coerceIn(0, 100))
                }.orEmpty()
            val path = (status.attr(Capabilities.HISTORY, "path") as? JsonArray)?.mapNotNull { p ->
                val arr = p as? JsonArray ?: return@mapNotNull null
                MapPoint(arr[0].jsonPrimitive.floatOrNull ?: 0f, arr[1].jsonPrimitive.floatOrNull ?: 0f)
            }.orEmpty()
            val stuck = (status.attr(Capabilities.HISTORY, "stuckEvents") as? JsonArray)?.mapNotNull { e ->
                val o = e as? JsonObject ?: return@mapNotNull null
                StuckEvent(
                    x = o["x"]?.jsonPrimitive?.floatOrNull ?: return@mapNotNull null,
                    y = o["y"]?.jsonPrimitive?.floatOrNull ?: return@mapNotNull null,
                    cause = o["cause"]?.jsonPrimitive?.contentOrNull
                        ?.let { c -> StuckCause.entries.firstOrNull { it.name == c } } ?: StuckCause.UNKNOWN,
                    timestampMs = o["timestamp"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 0L,
                )
            }.orEmpty()
            val selfTest = (status.attr(Capabilities.SELF_TEST, "lastResult") as? JsonObject)?.let { o ->
                val part = o["part"]?.jsonPrimitive?.contentOrNull?.let { p -> RobotPart.entries.firstOrNull { it.name == p } }
                    ?: return@let null
                SelfTestResult(
                    part = part,
                    passed = o["passed"]?.jsonPrimitive?.booleanOrNull ?: false,
                    detail = o["detail"]?.jsonPrimitive?.contentOrNull ?: "",
                    timestampMs = o["timestamp"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 0L,
                )
            }
            val online = health?.get("state")?.jsonPrimitive?.contentOrNull?.let { it == "ONLINE" } ?: true
            return RobotSnapshot(
                deviceId = device["deviceId"]?.jsonPrimitive?.contentOrNull ?: "",
                label = device["label"]?.jsonPrimitive?.contentOrNull
                    ?: device["name"]?.jsonPrimitive?.contentOrNull ?: "Robot vacuum",
                room = device["roomName"]?.jsonPrimitive?.contentOrNull ?: "",
                online = online,
                state = operating ?: movementToState(movement, error),
                error = error,
                batteryPercent = status.int(Capabilities.BATTERY, "battery", 0),
                batteryHealthPercent = status.int(Capabilities.DIAGNOSTICS, "batteryHealth", 100),
                suctionPercent = status.int(Capabilities.DIAGNOSTICS, "suctionPercent", 100),
                brushCurrentRatio = status.float(Capabilities.DIAGNOSTICS, "mainBrushCurrentRatio", 1f),
                leftWheelCurrentRatio = status.float(Capabilities.DIAGNOSTICS, "leftWheelCurrentRatio", 1f),
                rightWheelCurrentRatio = status.float(Capabilities.DIAGNOSTICS, "rightWheelCurrentRatio", 1f),
                navCameraClear = status.bool(Capabilities.DIAGNOSTICS, "navCameraClear", true),
                bumperPressed = status.bool(Capabilities.DIAGNOSTICS, "bumperPressed", false),
                cliffSensorSignalPercent = status.int(Capabilities.DIAGNOSTICS, "cliffSensorSignal", 100),
                wear = wear,
                firmwareVersion = status.string(Capabilities.SOFTWARE_UPDATE, "currentVersion") ?: "",
                firmwareUpdateAvailable = status.bool(Capabilities.SOFTWARE_UPDATE, "newVersionAvailable", false),
                selfTest = selfTest,
                path = path,
                stuckEvents = stuck,
                timestampMs = now,
            )
        }
    }
}
