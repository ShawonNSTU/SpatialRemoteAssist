package com.spatialremoteassist.core.diagnosis

import com.spatialremoteassist.core.model.PartSide
import com.spatialremoteassist.core.model.RobotError
import com.spatialremoteassist.core.model.RobotPart
import com.spatialremoteassist.core.model.RobotSnapshot
import com.spatialremoteassist.core.sound.SoundCheckResult
import com.spatialremoteassist.core.sound.SoundVerdict
import kotlinx.serialization.Serializable
import kotlin.math.exp
import kotlin.math.roundToInt

/** Root causes the engine can identify, each with the part to highlight and the repair procedure. */
enum class FaultCause(val title: String, val part: RobotPart, val procedureId: String?, val fixMinutes: Int) {
    OBSTACLE_IN_PATH("Object blocking the robot's path", RobotPart.BUMPER, "clear-obstruction", 2),
    BRUSH_TANGLE("Hair tangle on main brush", RobotPart.MAIN_BRUSH, "clean-main-brush", 4),
    CASTER_BLOCKED("Caster wheel blocked", RobotPart.CASTER_WHEEL, "clean-caster-wheel", 3),
    BRUSH_MOTOR_WEAR("Brush motor wear", RobotPart.MAIN_BRUSH, null, 0),
    WHEEL_HAIR("Hair wound around a drive wheel", RobotPart.LEFT_WHEEL, "clean-drive-wheels", 5),
    CAMERA_OBSTRUCTED("Navigation camera obstructed", RobotPart.NAV_CAMERA, "clear-camera", 2),
    FILTER_CLOGGED("Filter clogged", RobotPart.FILTER, "clean-filter", 4),
    CLIFF_SENSOR_DIRTY("Cliff sensors dirty", RobotPart.CLIFF_SENSORS, "wipe-cliff-sensors", 2),
    BATTERY_AGING("Battery ageing", RobotPart.BATTERY, null, 0),
}

@Serializable
data class RankedCause(val cause: FaultCause, val probability: Float, val evidence: List<String>) {
    val percent: Int get() = (probability * 100).roundToInt()
}

enum class Confidence { HIGH, MEDIUM, LOW }

@Serializable
data class PartStatus(val part: RobotPart, val level: Level, val label: String) {
    enum class Level { OK, WARN, FAULT }
}

@Serializable
data class Diagnosis(
    val causes: List<RankedCause>,
    val headline: String,
    val detail: String,
    val confidence: Confidence,
    val parts: List<PartStatus>,
) {
    val primary: RankedCause? get() = causes.firstOrNull()?.takeIf { it.probability >= 0.5f }
    val needsTools: Boolean get() = false
    /** True when the owner must turn the robot over for the primary fix. */
    val needsFlip: Boolean get() = primary?.cause?.part?.side == PartSide.BOTTOM
}

/**
 * Ranks likely causes from the robot's error code, live telemetry and an optional
 * sound check. Each cause gets an evidence score that a logistic curve turns into
 * a probability, so several causes can be likely at once (hair on the brush often
 * means hair on the caster too).
 */
class DiagnosisEngine {

    fun diagnose(s: RobotSnapshot, sound: SoundCheckResult? = null): Diagnosis {
        val causes = FaultCause.entries.map { score(it, s, sound) }
            .filter { it.probability >= 0.05f }
            .sortedByDescending { it.probability }
        val primary = causes.firstOrNull()?.takeIf { it.probability >= 0.5f }
        val headline = when {
            primary != null -> when (primary.cause) {
                FaultCause.OBSTACLE_IN_PATH -> "Robot stopped: something is in its path"
                FaultCause.BRUSH_TANGLE -> "Main brush is jammed"
                FaultCause.CASTER_BLOCKED -> "Caster wheel is blocked"
                FaultCause.BRUSH_MOTOR_WEAR -> "Brush motor is wearing out"
                FaultCause.WHEEL_HAIR -> "A drive wheel is dragging"
                FaultCause.CAMERA_OBSTRUCTED -> "Navigation camera is blocked"
                FaultCause.FILTER_CLOGGED -> "Filter is clogged"
                FaultCause.CLIFF_SENSOR_DIRTY -> "Cliff sensors need wiping"
                FaultCause.BATTERY_AGING -> "Battery is ageing"
            }
            s.error != RobotError.NONE -> s.error.title
            else -> "No problems found"
        }
        val detail = primary?.evidence?.firstOrNull() ?: "All readings are within normal range"
        val confidence = when {
            primary == null -> if (s.error == RobotError.NONE) Confidence.HIGH else Confidence.LOW
            primary.probability >= 0.85f -> Confidence.HIGH
            primary.probability >= 0.65f -> Confidence.MEDIUM
            else -> Confidence.LOW
        }
        return Diagnosis(causes, headline, detail, confidence, partStatuses(s, causes))
    }

    private fun score(cause: FaultCause, s: RobotSnapshot, sound: SoundCheckResult?): RankedCause {
        val evidence = mutableListOf<String>()
        var score: Float
        val brush = s.brushCurrentRatio
        val wheel = maxOf(s.leftWheelCurrentRatio, s.rightWheelCurrentRatio)
        when (cause) {
            FaultCause.OBSTACLE_IN_PATH -> {
                score = -3f
                if (s.error == RobotError.ROBOT_STUCK) { score += 2.5f; evidence += "Error ${s.error.code}: ${s.error.title}" }
                if (s.bumperPressed) { score += 2.5f; evidence.add(0, "Front bumper is pressed against something") }
                if (wheel > 1.4f && s.bumperPressed) { score += 0.5f; evidence += "Both wheels straining (${fmt(wheel)}× normal)" }
            }
            FaultCause.BRUSH_TANGLE -> {
                score = -2.5f
                if (s.error == RobotError.BRUSH_JAMMED) { score += 2.0f; evidence += "Error ${s.error.code}: ${s.error.title}" }
                if (brush > 1.2f) { score += 2.2f * (brush - 1f); evidence.add(0, "Brush motor current ${fmt(brush)}× normal") }
                if (sound?.verdict == SoundVerdict.GRINDING) { score += 1.2f; evidence += "Sound check: grinding pattern" }
                if ((s.wearOf(RobotPart.MAIN_BRUSH) ?: 100) < 15) { score += 0.3f; evidence += "Main brush near end of life" }
            }
            FaultCause.CASTER_BLOCKED -> {
                score = -1.8f
                if (s.error == RobotError.BRUSH_JAMMED) { score += 1.4f; evidence += "Hair that jams the brush often wraps the caster" }
                if (s.error == RobotError.WHEEL_STUCK) { score += 1.0f; evidence += "Error ${s.error.code}" }
            }
            FaultCause.BRUSH_MOTOR_WEAR -> {
                score = -3.5f
                if (brush > 1.3f) { score += 0.8f; evidence += "High brush current" }
                if (sound?.verdict == SoundVerdict.HIGH_PITCH_WHINE) { score += 2.8f; evidence += "Sound check: bearing whine" }
                if (sound?.verdict == SoundVerdict.GRINDING) score -= 1f
            }
            FaultCause.WHEEL_HAIR -> {
                score = -3f
                if (s.error == RobotError.WHEEL_STUCK) { score += 2.5f; evidence += "Error ${s.error.code}: ${s.error.title}" }
                // Both wheels straining against a pressed bumper is an obstacle, not hair on one wheel.
                if (wheel > 1.3f && !s.bumperPressed) { score += 2f * (wheel - 1f); evidence.add(0, "Wheel motor current ${fmt(wheel)}× normal") }
            }
            FaultCause.CAMERA_OBSTRUCTED -> {
                score = -3f
                if (s.error == RobotError.CAMERA_BLOCKED) { score += 2.5f; evidence += "Error ${s.error.code}: ${s.error.title}" }
                if (!s.navCameraClear) { score += 3f; evidence.add(0, "Navigation camera view is blocked") }
            }
            FaultCause.FILTER_CLOGGED -> {
                score = -3f
                if (s.error == RobotError.SUCTION_LOW) { score += 2.5f; evidence += "Error ${s.error.code}: ${s.error.title}" }
                if (s.suctionPercent < 70) { score += (70 - s.suctionPercent) / 8f; evidence.add(0, "Suction at ${s.suctionPercent}% of rated") }
                if ((s.wearOf(RobotPart.FILTER) ?: 100) < 20) { score += 0.8f; evidence += "Filter at ${s.wearOf(RobotPart.FILTER)}% life" }
            }
            FaultCause.CLIFF_SENSOR_DIRTY -> {
                score = -3f
                if (s.error == RobotError.CLIFF_SENSOR_DIRTY) { score += 2.5f; evidence += "Error ${s.error.code}: ${s.error.title}" }
                if (s.cliffSensorSignalPercent < 60) { score += 2.5f; evidence.add(0, "Cliff sensor signal ${s.cliffSensorSignalPercent}%") }
            }
            FaultCause.BATTERY_AGING -> {
                score = -3f
                if (s.batteryHealthPercent < 80) { score += 2.5f; evidence += "Battery health ${s.batteryHealthPercent}%" }
                if (s.batteryHealthPercent < 70) score += 1f
            }
        }
        val p = (1.0 / (1.0 + exp(-score.toDouble()))).toFloat()
        return RankedCause(cause, p, evidence)
    }

    private fun partStatuses(s: RobotSnapshot, causes: List<RankedCause>): List<PartStatus> {
        val faulty = causes.filter { it.probability >= 0.5f }.map { it.cause.part }.toSet()
        val suspect = causes.filter { it.probability in 0.3f..0.5f }.map { it.cause.part }.toSet()
        return RobotPart.entries.map { part ->
            val wear = s.wearOf(part)
            val cause = causes.firstOrNull { it.cause.part == part }
            when {
                part in faulty -> PartStatus(part, PartStatus.Level.FAULT, "${cause!!.cause.title} (${cause.percent}%)")
                part in suspect -> PartStatus(part, PartStatus.Level.WARN, "Check: ${cause!!.cause.title.lowercase()}")
                wear != null && wear < 25 -> PartStatus(part, PartStatus.Level.WARN, "$wear% life")
                part == RobotPart.NAV_CAMERA -> PartStatus(part, PartStatus.Level.OK, if (s.navCameraClear) "clear" else "blocked")
                else -> PartStatus(part, PartStatus.Level.OK, "OK")
            }
        }
    }

    private fun fmt(v: Float) = String.format(java.util.Locale.US, "%.1f", v)
}
