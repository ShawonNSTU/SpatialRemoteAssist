package com.spatialremoteassist.core.model

import kotlinx.serialization.Serializable
import kotlin.math.sqrt

/** A point or direction in metres. */
@Serializable
data class Vec3(val x: Float, val y: Float, val z: Float) {
    operator fun plus(o: Vec3) = Vec3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: Vec3) = Vec3(x - o.x, y - o.y, z - o.z)
    operator fun times(s: Float) = Vec3(x * s, y * s, z * s)
    fun length(): Float = sqrt(x * x + y * y + z * z)

    companion object {
        val ZERO = Vec3(0f, 0f, 0f)
    }
}

/** Which face of the robot a part is reached from. */
enum class PartSide { TOP, BOTTOM, FRONT }

/**
 * Serviceable parts of the robot, with their position in the robot's own frame.
 *
 * Robot frame: origin at the centre of the robot's footprint on the floor,
 * +Y up, +Z towards the front bumper, +X to the robot's right. Units are metres.
 * Dimensions follow a Samsung POWERbot: a 0.36 m wide round body about 0.09 m tall,
 * with the cyclone dust bin standing up at the back to 0.165 m.
 */
enum class RobotPart(val displayName: String, val local: Vec3, val side: PartSide) {
    // Samsung POWERbot VR7000 (D-shaped: round back, straight front; 34 x 35 x 9.7 cm).
    // Origin: centre of the round back on the floor; +Z = front, +Y = up.
    NAV_CAMERA("Navigation camera", Vec3(0.098f, 0.099f, 0.055f), PartSide.TOP),
    DUSTBIN("Dust bin", Vec3(0f, 0.1f, -0.02f), PartSide.TOP),
    FILTER("Filter", Vec3(0f, 0.1f, -0.085f), PartSide.TOP),
    BUMPER("Front bumper", Vec3(0f, 0.05f, 0.182f), PartSide.FRONT),
    MAIN_BRUSH("Main brush", Vec3(0f, 0f, 0.135f), PartSide.BOTTOM),
    LEFT_WHEEL("Left wheel", Vec3(-0.125f, 0f, -0.01f), PartSide.BOTTOM),
    RIGHT_WHEEL("Right wheel", Vec3(0.125f, 0f, -0.01f), PartSide.BOTTOM),
    CASTER_WHEEL("Caster wheel", Vec3(0f, 0f, -0.13f), PartSide.BOTTOM),
    CLIFF_SENSORS("Cliff sensors", Vec3(0f, 0f, 0.165f), PartSide.BOTTOM),
    BATTERY("Battery", Vec3(0f, 0.03f, -0.06f), PartSide.BOTTOM);
}

enum class OperatingState { IDLE, CLEANING, RETURNING, CHARGING, PAUSED, ERROR, SELF_TEST, UPDATING }

/** Error codes the robot reports. Codes follow the robot's own display codes. */
enum class RobotError(val code: String, val title: String, val part: RobotPart?) {
    NONE("", "No error", null),
    BRUSH_JAMMED("C12", "Main brush is jammed", RobotPart.MAIN_BRUSH),
    WHEEL_STUCK("C21", "Wheel is stuck", RobotPart.LEFT_WHEEL),
    CAMERA_BLOCKED("C31", "Navigation camera is blocked", RobotPart.NAV_CAMERA),
    SUCTION_LOW("C41", "Suction is low", RobotPart.FILTER),
    CLIFF_SENSOR_DIRTY("C51", "Cliff sensors are dirty", RobotPart.CLIFF_SENSORS),
    ROBOT_STUCK("C61", "Robot is stuck", RobotPart.BUMPER);

    companion object {
        fun fromCode(code: String?): RobotError =
            if (code.isNullOrBlank()) NONE else entries.firstOrNull { it.code == code } ?: NONE
    }
}

/** Remaining life of a wearable part, 0..100 %. */
@Serializable
data class PartWear(val part: RobotPart, val remainingPercent: Int)

/** One place on the floor map where the robot got stuck. Map coordinates in metres. */
@Serializable
data class StuckEvent(val x: Float, val y: Float, val cause: StuckCause, val timestampMs: Long)

enum class StuckCause { CABLE, LOW_FURNITURE, RUG_FRINGE, THRESHOLD, UNKNOWN }

@Serializable
data class MapPoint(val x: Float, val y: Float)

/**
 * Everything the app knows about the robot at one moment, already parsed from
 * the SmartThings device status.
 */
@Serializable
data class RobotSnapshot(
    val deviceId: String,
    val label: String,
    val room: String,
    val online: Boolean,
    val state: OperatingState,
    val error: RobotError,
    val batteryPercent: Int,
    val batteryHealthPercent: Int,
    val suctionPercent: Int,
    /** Main brush motor current divided by the normal current for this floor type. */
    val brushCurrentRatio: Float,
    val leftWheelCurrentRatio: Float,
    val rightWheelCurrentRatio: Float,
    val navCameraClear: Boolean,
    val bumperPressed: Boolean = false,
    val cliffSensorSignalPercent: Int,
    val wear: List<PartWear>,
    val firmwareVersion: String,
    val firmwareUpdateAvailable: Boolean,
    val selfTest: SelfTestResult? = null,
    val path: List<MapPoint> = emptyList(),
    val stuckEvents: List<StuckEvent> = emptyList(),
    val timestampMs: Long,
) {
    fun wearOf(part: RobotPart): Int? = wear.firstOrNull { it.part == part }?.remainingPercent
}

@Serializable
data class SelfTestResult(val part: RobotPart, val passed: Boolean, val detail: String, val timestampMs: Long)
