package com.spatialremoteassist.core.virtual

import com.spatialremoteassist.core.model.OperatingState
import com.spatialremoteassist.core.model.RobotPart
import com.spatialremoteassist.core.smartthings.Capabilities
import com.spatialremoteassist.core.smartthings.HttpRequest
import com.spatialremoteassist.core.smartthings.HttpResponse
import com.spatialremoteassist.core.smartthings.HttpTransport
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.time.Instant
import java.util.UUID

/**
 * Serves the SmartThings REST endpoints the app uses, backed by a [VirtualRobotVacuum].
 * Responses use the same JSON shapes as `api.smartthings.com`, so the app's
 * [com.spatialremoteassist.core.smartthings.SmartThingsRobotGateway] cannot tell the
 * difference. A small network latency is added to keep timing realistic.
 */
class VirtualSmartThingsBackend(
    private val robot: VirtualRobotVacuum,
    val deviceId: String = "5f1c2a9e-7d3b-4e61-9a0c-1b2d3e4f5a6b",
    private val label: String = "POWERbot",
    private val roomName: String = "Living room",
    private val latencyMs: LongRange = 80L..220L,
    private val clock: () -> Long = System::currentTimeMillis,
) : HttpTransport {

    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun execute(request: HttpRequest): HttpResponse {
        if (latencyMs.last > 0) delay(latencyMs.random())
        val base = "/v1/devices/$deviceId"
        return when {
            request.method == "GET" && request.path == base -> ok(deviceJson())
            request.method == "GET" && request.path == "$base/status" -> ok(statusJson())
            request.method == "GET" && request.path == "$base/health" -> ok(buildJsonObject {
                put("deviceId", deviceId)
                put("state", "ONLINE")
                put("lastUpdatedDate", iso(clock()))
            })
            request.method == "POST" && request.path == "$base/commands" -> handleCommands(request.body)
            request.path.startsWith("/v1/devices/") -> HttpResponse(404, """{"error":{"code":"NotFoundError","message":"Device not found"}}""")
            else -> HttpResponse(404, """{"error":{"code":"NotFoundError"}}""")
        }
    }

    private fun ok(body: JsonObject) = HttpResponse(200, body.toString())

    private fun deviceJson() = buildJsonObject {
        put("deviceId", deviceId)
        put("name", "[robot vacuum] POWERbot")
        put("label", label)
        put("manufacturerName", "Samsung Electronics")
        put("deviceTypeName", "Samsung OCF Robot Vacuum")
        put("roomName", roomName)
        put("type", "OCF")
    }

    private fun statusJson(): JsonObject {
        val s = robot.snapshot()
        val now = iso(clock())
        val movement = when (s.state) {
            OperatingState.CLEANING -> "cleaning"
            OperatingState.RETURNING -> "homing"
            OperatingState.CHARGING -> "charging"
            OperatingState.PAUSED -> "pause"
            OperatingState.ERROR -> "alarm"
            else -> "idle"
        }
        fun JsonObjectBuilder.attr(name: String, value: JsonElement) = putJsonObject(name) {
            put("value", value)
            put("timestamp", now)
        }
        return buildJsonObject {
            putJsonObject("components") {
                putJsonObject(Capabilities.MAIN) {
                    putJsonObject(Capabilities.BATTERY) { attr("battery", JsonPrimitive(s.battery.toInt())) }
                    putJsonObject(Capabilities.MOVEMENT) { attr("robotCleanerMovement", JsonPrimitive(movement)) }
                    putJsonObject(Capabilities.SOFTWARE_UPDATE) {
                        attr("currentVersion", JsonPrimitive(s.firmwareVersion))
                        attr("newVersionAvailable", JsonPrimitive(s.firmwareUpdateAvailable))
                    }
                    putJsonObject(Capabilities.DIAGNOSTICS) {
                        attr("operatingState", JsonPrimitive(s.state.name))
                        attr("errorCode", JsonPrimitive(s.error.code))
                        attr("batteryHealth", JsonPrimitive(s.batteryHealth))
                        attr("suctionPercent", JsonPrimitive(s.suction))
                        attr("mainBrushCurrentRatio", JsonPrimitive(round2(s.brushCurrent)))
                        attr("leftWheelCurrentRatio", JsonPrimitive(round2(s.leftWheelCurrent)))
                        attr("rightWheelCurrentRatio", JsonPrimitive(round2(s.rightWheelCurrent)))
                        attr("navCameraClear", JsonPrimitive(s.navCameraClear))
                        attr("bumperPressed", JsonPrimitive(s.bumperPressed))
                        attr("cliffSensorSignal", JsonPrimitive(s.cliffSignal))
                    }
                    putJsonObject(Capabilities.CONSUMABLES) {
                        attr("remaining", buildJsonObject { s.wear.forEach { (p, v) -> put(p.name, v.toInt()) } })
                    }
                    putJsonObject(Capabilities.HISTORY) {
                        attr("path", buildJsonArray {
                            s.path.forEach { p -> add(buildJsonArray { add(JsonPrimitive(p.x)); add(JsonPrimitive(p.y)) }) }
                        })
                        attr("stuckEvents", buildJsonArray {
                            s.stuckEvents.forEach { e ->
                                add(buildJsonObject {
                                    put("x", e.x); put("y", e.y); put("cause", e.cause.name)
                                    put("timestamp", e.timestampMs.toString())
                                })
                            }
                        })
                    }
                    putJsonObject(Capabilities.SELF_TEST) {
                        val t = s.selfTest
                        attr("lastResult", if (t == null) kotlinx.serialization.json.JsonNull else buildJsonObject {
                            put("part", t.part.name); put("passed", t.passed); put("detail", t.detail)
                            put("timestamp", t.timestampMs.toString())
                        })
                    }
                }
            }
        }
    }

    private fun handleCommands(body: String?): HttpResponse {
        val commands = runCatching {
            json.parseToJsonElement(body ?: "").jsonObject["commands"]!!.jsonArray
        }.getOrNull() ?: return HttpResponse(422, """{"error":{"code":"ConstraintViolationError","message":"commands required"}}""")

        val results = buildJsonArray {
            commands.forEach { element ->
                val c = element.jsonObject
                val capability = c["capability"]?.jsonPrimitive?.contentOrNull
                val command = c["command"]?.jsonPrimitive?.contentOrNull
                val args = c["arguments"]?.jsonArray.orEmpty()
                val accepted = when (capability to command) {
                    Capabilities.MOVEMENT to "setRobotCleanerMovement" -> when (args.firstOrNull()?.jsonPrimitive?.contentOrNull) {
                        "cleaning" -> robot.startCleaning()
                        "pause" -> robot.pause()
                        "homing" -> robot.returnToDock()
                        else -> false
                    }
                    Capabilities.SELF_TEST to "runSelfTest" -> {
                        val part = args.firstOrNull()?.jsonPrimitive?.contentOrNull
                            ?.let { n -> RobotPart.entries.firstOrNull { it.name == n } }
                        part != null && robot.runSelfTest(part)
                    }
                    Capabilities.DIAGNOSTICS to "clearError" -> robot.clearError()
                    Capabilities.SOFTWARE_UPDATE to "update" -> robot.installFirmware()
                    Capabilities.HISTORY to "addNoGoZone" -> {
                        val v = args.mapNotNull { it.jsonPrimitive.floatOrNull }
                        v.size == 3 && robot.addNoGoZone(v[0], v[1], v[2])
                    }
                    else -> false
                }
                add(buildJsonObject {
                    put("id", UUID.randomUUID().toString())
                    put("status", if (accepted) "ACCEPTED" else "FAILED")
                })
            }
        }
        return ok(buildJsonObject { put("results", results) })
    }

    private fun round2(v: Float) = Math.round(v * 100f) / 100f
    private fun iso(ms: Long) = Instant.ofEpochMilli(ms).toString()
}
