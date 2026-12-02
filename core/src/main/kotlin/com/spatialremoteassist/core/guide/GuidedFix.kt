package com.spatialremoteassist.core.guide

import com.spatialremoteassist.core.model.RobotPart
import com.spatialremoteassist.core.model.Vec3
import com.spatialremoteassist.core.smartthings.RobotCommand
import com.spatialremoteassist.core.smartthings.RobotGateway
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable

enum class RobotOrientation { UPRIGHT, FLIPPED }

/** Animation the AR view plays on the highlighted part. */
enum class ArCue { NONE, FLIP_ROBOT, PRESS_LATCH, PULL_OUT, CUT_HAIR, WIPE, PUSH_IN, INSPECT_AREA, REMOVE_OBJECT, RESTART }

/** How a step is confirmed: by the owner, by a self-test on the robot, or by the robot cleaning again. */
enum class Verification { USER_CONFIRM, DEVICE_SELF_TEST, DEVICE_RESTART }

/** What the owner physically does in a step. */
enum class OwnerAction { NONE, SERVICE_PART, REPLACE_PART }

/** A hand movement the AR acts out at an exact point on the robot. */
enum class MotionKind { PRESS, LIFT_OUT, OPEN_LID, EMPTY, DETACH, PUSH_IN, CLICK_IN, FLIP_OVER, FLIP_BACK, SWITCH, WIPE, CLEAN, INSPECT, PICK_UP, RESTART }

/**
 * One movement of a step, in the robot's frame (metres; origin = centre of the round back on the
 * floor, +Z = front, +Y = up). [dir] is the way the hand or part moves; [travelM] how far.
 */
@Serializable
data class ArMotion(
    val kind: MotionKind,
    val at: Vec3,
    val label: String,
    val dir: Vec3 = Vec3(0f, 1f, 0f),
    val travelM: Float = 0.06f,
)

@Serializable
data class RepairStep(
    val title: String,
    val instruction: String,
    val part: RobotPart,
    val orientation: RobotOrientation,
    val cue: ArCue,
    val verification: Verification = Verification.USER_CONFIRM,
    val ownerAction: OwnerAction = OwnerAction.NONE,
    /** The movements, in order, that the AR acts out on the robot. */
    val motions: List<ArMotion> = emptyList(),
    /** Done with the part in the hands (off the robot): acted out on the 3D model beside it. */
    val inHand: Boolean = false,
    /** Where the step comes from, so it can be checked. */
    val source: String = "",
    val caution: String? = null,
)

@Serializable
data class RepairProcedure(val id: String, val title: String, val steps: List<RepairStep>)

/**
 * Repair procedures for the Samsung POWERbot VR7000, step for step from Samsung's user manual
 * (SR1AM70/SR2AM70 series, "Cleaning and maintaining", and the troubleshooting notes). Each
 * step says where it comes from. Points on the robot are in the robot's frame.
 */
object RepairProcedures {
    private const val MANUAL = "Samsung POWERbot VR7000 user manual"

    /** Where things are on the VR7000 (robot frame). */
    object Points {
        val DUSTBIN_BUTTON = Vec3(0f, 0.101f, 0.062f)
        val DUSTBIN = Vec3(0f, 0.1f, -0.02f)
        val FILTER = Vec3(0f, 0.1f, -0.085f)
        val EMERGENCY_SWITCH = Vec3(0.09f, 0f, -0.05f)
        val BRUSH_COVER = Vec3(0f, 0f, 0.135f)
        val BRUSH = Vec3(0f, 0.004f, 0.135f)
        val LEFT_WHEEL = Vec3(-0.125f, 0f, -0.01f)
        val RIGHT_WHEEL = Vec3(0.125f, 0f, -0.01f)
        val CASTER = Vec3(0f, 0f, -0.13f)
        val CAMERA = Vec3(0.098f, 0.099f, 0.055f)
        val CLIFF = Vec3(0f, 0f, 0.165f)
        val FRONT_PATH = Vec3(0f, 0f, 0.36f)
        val CENTRE = Vec3(0f, 0.05f, 0f)
        val UP = Vec3(0f, 1f, 0f)
        val DOWN = Vec3(0f, -1f, 0f)
    }

    private fun switchOff(part: RobotPart) = RepairStep(
        "Turn off the emergency switch",
        "Tilt the robot up and press the emergency switch on its bottom to turn it off. Always turn it off before cleaning.",
        part, RobotOrientation.UPRIGHT, ArCue.NONE,
        motions = listOf(ArMotion(MotionKind.SWITCH, Points.EMERGENCY_SWITCH, "Emergency switch (underneath) · OFF", Points.UP, 0.02f)),
        source = "$MANUAL: \"You must turn off the emergency switch before cleaning POWERbot\"",
    )

    private fun switchOn(part: RobotPart) = RepairStep(
        "Turn the emergency switch back on",
        "Press the emergency switch on the bottom again to turn the robot back on.",
        part, RobotOrientation.UPRIGHT, ArCue.NONE,
        motions = listOf(ArMotion(MotionKind.SWITCH, Points.EMERGENCY_SWITCH, "Emergency switch (underneath) · ON", Points.UP, 0.02f)),
        source = "$MANUAL: the emergency switch on the bottom must be on to use POWERbot",
    )

    private fun flip(part: RobotPart) = RepairStep(
        "Turn the robot upside down",
        "Put a soft cloth on the floor and place the robot upside down on it.",
        part, RobotOrientation.FLIPPED, ArCue.FLIP_ROBOT,
        motions = listOf(ArMotion(MotionKind.FLIP_OVER, Points.CENTRE, "Turn over onto a soft cloth")),
        source = "$MANUAL, Cleaning the Driving wheel, step 2",
    )

    private fun flipBack(part: RobotPart) = RepairStep(
        "Turn the robot back over",
        "Set the robot upright on the floor.",
        part, RobotOrientation.UPRIGHT, ArCue.FLIP_ROBOT,
        motions = listOf(ArMotion(MotionKind.FLIP_BACK, Points.CENTRE, "Turn upright")),
    )

    private fun test(part: RobotPart) = RepairStep(
        "Run a quick test",
        "The robot runs a short self-test of the ${part.displayName.lowercase()} to confirm the fix.",
        part, RobotOrientation.UPRIGHT, ArCue.NONE, Verification.DEVICE_SELF_TEST,
    )

    private val removeDustbin = RepairStep(
        "Take out the dustbin",
        "Press the dustbin button, then lift the dustbin out of the robot.",
        RobotPart.DUSTBIN, RobotOrientation.UPRIGHT, ArCue.PULL_OUT,
        motions = listOf(
            ArMotion(MotionKind.PRESS, Points.DUSTBIN_BUTTON, "Press the dustbin button"),
            ArMotion(MotionKind.LIFT_OUT, Points.DUSTBIN, "Lift the dustbin out", Points.UP, 0.09f),
        ),
        source = "$MANUAL, Cleaning the dustbin, step 1: \"Press the button to remove the dustbin\"",
    )

    private val refitDustbin = RepairStep(
        "Put the dustbin back",
        "Reinsert the dustbin into the robot and press it down until it clicks.",
        RobotPart.DUSTBIN, RobotOrientation.UPRIGHT, ArCue.PUSH_IN,
        motions = listOf(ArMotion(MotionKind.CLICK_IN, Points.DUSTBIN, "Push in until it clicks", Points.DOWN, 0.09f)),
        source = "$MANUAL, Cleaning the dustbin, step 6: \"Reinsert the dustbin into the main body until it clicks\"",
    )

    val all: List<RepairProcedure> = listOf(
        RepairProcedure(
            "clear-obstruction", "Clear the obstruction",
            listOf(
                RepairStep(
                    "Inspect the marked area",
                    "Point the camera at the area in front of the robot. The expert will circle anything in its path.",
                    RobotPart.BUMPER, RobotOrientation.UPRIGHT, ArCue.INSPECT_AREA,
                    motions = listOf(ArMotion(MotionKind.INSPECT, Points.FRONT_PATH, "Check the robot's path")),
                ),
                RepairStep(
                    "Remove the obstruction",
                    "Pick up the object the expert marked (a cable, sock or bag strap) and check the bumper moves freely.",
                    RobotPart.BUMPER, RobotOrientation.UPRIGHT, ArCue.REMOVE_OBJECT,
                    ownerAction = OwnerAction.SERVICE_PART,
                    motions = listOf(ArMotion(MotionKind.PICK_UP, Points.FRONT_PATH, "Pick this up", Points.UP, 0.15f)),
                    source = "$MANUAL, Troubleshooting: when POWERbot is immobilized by an obstacle such as a cord, move it away from the obstacle",
                ),
                RepairStep(
                    "Restart the robot",
                    "Approved restart: the robot clears the error and carries on along its path. Keep the camera on it.",
                    RobotPart.BUMPER, RobotOrientation.UPRIGHT, ArCue.RESTART, Verification.DEVICE_RESTART,
                    motions = listOf(ArMotion(MotionKind.RESTART, Points.CENTRE, "Restarting")),
                ),
            ),
        ),
        RepairProcedure(
            "clean-filter", "Clean the dustbin and filter",
            listOf(
                switchOff(RobotPart.DUSTBIN),
                removeDustbin,
                RepairStep(
                    "Remove the dustbin cover",
                    "With the dustbin in your hands, take off its cover.",
                    RobotPart.DUSTBIN, RobotOrientation.UPRIGHT, ArCue.PULL_OUT, inHand = true,
                    motions = listOf(ArMotion(MotionKind.OPEN_LID, Points.DUSTBIN, "Take off the cover", Points.UP, 0.05f)),
                    source = "$MANUAL, Cleaning the dustbin, step 2",
                ),
                RepairStep(
                    "Empty the dustbin",
                    "Remove the dust from the dustbin and the cyclone unit, over a rubbish bin.",
                    RobotPart.DUSTBIN, RobotOrientation.UPRIGHT, ArCue.NONE, inHand = true,
                    motions = listOf(ArMotion(MotionKind.EMPTY, Points.DUSTBIN, "Empty the dust", Points.DOWN, 0.08f)),
                    source = "$MANUAL, Cleaning the dustbin, step 3",
                ),
                RepairStep(
                    "Wash the dustbin and filter",
                    "Detach the cyclone unit from the dustbin cover, then wash the dustbin and the filter. Let them dry completely before refitting.",
                    RobotPart.FILTER, RobotOrientation.UPRIGHT, ArCue.PULL_OUT, inHand = true,
                    ownerAction = OwnerAction.SERVICE_PART,
                    motions = listOf(ArMotion(MotionKind.DETACH, Points.FILTER, "Detach the cyclone unit", Points.UP, 0.06f)),
                    source = "$MANUAL, Cleaning the dustbin, step 4",
                ),
                RepairStep(
                    "Reassemble the dustbin",
                    "Fit the cyclone unit and the filter back into the cover, then put the cover on the dustbin.",
                    RobotPart.FILTER, RobotOrientation.UPRIGHT, ArCue.PUSH_IN, inHand = true,
                    motions = listOf(ArMotion(MotionKind.PUSH_IN, Points.FILTER, "Fit back together", Points.DOWN, 0.06f)),
                    source = "$MANUAL, Cleaning the dustbin, step 5",
                ),
                refitDustbin,
                switchOn(RobotPart.DUSTBIN),
                test(RobotPart.FILTER),
            ),
        ),
        RepairProcedure(
            "clean-main-brush", "Clean the brush",
            listOf(
                switchOff(RobotPart.MAIN_BRUSH),
                flip(RobotPart.MAIN_BRUSH),
                RepairStep(
                    "Remove the brush cover",
                    "Release the brush cover and lift it off.",
                    RobotPart.MAIN_BRUSH, RobotOrientation.FLIPPED, ArCue.PRESS_LATCH,
                    motions = listOf(
                        ArMotion(MotionKind.PRESS, Points.BRUSH_COVER, "Release the cover"),
                        ArMotion(MotionKind.LIFT_OUT, Points.BRUSH_COVER, "Lift the cover off", Points.DOWN, 0.06f),
                    ),
                    source = "$MANUAL, Cleaning the brush, step 1",
                ),
                RepairStep(
                    "Remove the brush",
                    "Lift the brush out of its slot, one end first.",
                    RobotPart.MAIN_BRUSH, RobotOrientation.FLIPPED, ArCue.PULL_OUT,
                    motions = listOf(ArMotion(MotionKind.LIFT_OUT, Points.BRUSH, "Lift the brush out", Points.DOWN, 0.07f)),
                    source = "$MANUAL, Cleaning the brush, step 2",
                ),
                RepairStep(
                    "Clean the brush",
                    "Remove hair and threads from the brush with a blunt rod or tweezers, then clean the auto shutter tool.",
                    RobotPart.MAIN_BRUSH, RobotOrientation.FLIPPED, ArCue.CUT_HAIR, inHand = true,
                    ownerAction = OwnerAction.SERVICE_PART,
                    motions = listOf(ArMotion(MotionKind.CLEAN, Points.BRUSH, "Remove hair and threads")),
                    source = "$MANUAL, Cleaning the brush, steps 3-4",
                ),
                RepairStep(
                    "Refit the brush",
                    "Put the brush back into its slot.",
                    RobotPart.MAIN_BRUSH, RobotOrientation.FLIPPED, ArCue.PUSH_IN,
                    motions = listOf(ArMotion(MotionKind.PUSH_IN, Points.BRUSH, "Put the brush back", Points.UP, 0.07f)),
                    source = "$MANUAL, Cleaning the brush, step 5",
                ),
                RepairStep(
                    "Refit the brush cover",
                    "Put the brush cover back and press it until it clicks.",
                    RobotPart.MAIN_BRUSH, RobotOrientation.FLIPPED, ArCue.PUSH_IN,
                    motions = listOf(ArMotion(MotionKind.CLICK_IN, Points.BRUSH_COVER, "Press until it clicks", Points.UP, 0.06f)),
                    source = "$MANUAL, Cleaning the brush, step 6",
                    caution = "If the brush or its cover isn't fitted correctly, the floor can be scratched or the robot can malfunction.",
                ),
                flipBack(RobotPart.MAIN_BRUSH),
                switchOn(RobotPart.MAIN_BRUSH),
                test(RobotPart.MAIN_BRUSH),
            ),
        ),
        RepairProcedure(
            "clean-drive-wheels", "Clean the drive wheels",
            listOf(
                removeDustbin.copy(part = RobotPart.DUSTBIN, source = "$MANUAL, Cleaning the Driving wheel, step 1"),
                flip(RobotPart.LEFT_WHEEL),
                switchOff(RobotPart.LEFT_WHEEL).copy(
                    orientation = RobotOrientation.FLIPPED,
                    instruction = "With the robot upside down, press the emergency switch on its bottom to turn it off.",
                    source = "$MANUAL, Cleaning the Driving wheel, step 3",
                ),
                RepairStep(
                    "Clear the wheels",
                    "Turn each wheel by hand and remove anything caught in it with a blunt rod or tweezers.",
                    RobotPart.LEFT_WHEEL, RobotOrientation.FLIPPED, ArCue.CUT_HAIR,
                    ownerAction = OwnerAction.SERVICE_PART,
                    motions = listOf(
                        ArMotion(MotionKind.CLEAN, Points.LEFT_WHEEL, "Left wheel · remove threads"),
                        ArMotion(MotionKind.CLEAN, Points.RIGHT_WHEEL, "Right wheel · remove threads"),
                    ),
                    source = "$MANUAL, Cleaning the Driving wheel, step 4",
                ),
                flipBack(RobotPart.LEFT_WHEEL),
                refitDustbin,
                switchOn(RobotPart.LEFT_WHEEL),
                test(RobotPart.LEFT_WHEEL),
            ),
        ),
        RepairProcedure(
            "clean-caster-wheel", "Clear the front wheel",
            listOf(
                switchOff(RobotPart.CASTER_WHEEL),
                flip(RobotPart.CASTER_WHEEL),
                RepairStep(
                    "Clear the small wheel",
                    "Turn the small wheel by hand and remove hair or threads around it with a blunt rod or tweezers.",
                    RobotPart.CASTER_WHEEL, RobotOrientation.FLIPPED, ArCue.CUT_HAIR,
                    ownerAction = OwnerAction.SERVICE_PART,
                    motions = listOf(ArMotion(MotionKind.CLEAN, Points.CASTER, "Remove hair and threads")),
                    source = "$MANUAL, Troubleshooting: remove foreign matter caught in the wheels with the emergency switch off",
                ),
                flipBack(RobotPart.CASTER_WHEEL),
                switchOn(RobotPart.CASTER_WHEEL),
            ),
        ),
        RepairProcedure(
            "clear-camera", "Clean the camera",
            listOf(
                RepairStep(
                    "Wipe the camera",
                    "Wipe the camera window gently with a soft, dry cloth. Do not use water or cleaning solutions.",
                    RobotPart.NAV_CAMERA, RobotOrientation.UPRIGHT, ArCue.WIPE,
                    ownerAction = OwnerAction.SERVICE_PART,
                    motions = listOf(ArMotion(MotionKind.WIPE, Points.CAMERA, "Wipe gently, dry cloth")),
                    source = "$MANUAL, Cleaning the sensors and the camera",
                ),
                test(RobotPart.NAV_CAMERA),
            ),
        ),
        RepairProcedure(
            "wipe-cliff-sensors", "Wipe the cliff sensors",
            listOf(
                switchOff(RobotPart.CLIFF_SENSORS),
                flip(RobotPart.CLIFF_SENSORS),
                RepairStep(
                    "Wipe the sensors",
                    "Wipe each cliff sensor window gently with a soft, dry cloth. Do not use water or cleaning solutions.",
                    RobotPart.CLIFF_SENSORS, RobotOrientation.FLIPPED, ArCue.WIPE,
                    ownerAction = OwnerAction.SERVICE_PART,
                    motions = listOf(ArMotion(MotionKind.WIPE, Points.CLIFF, "Wipe gently, dry cloth")),
                    source = "$MANUAL, Cleaning the sensors and the camera",
                ),
                flipBack(RobotPart.CLIFF_SENSORS),
                switchOn(RobotPart.CLIFF_SENSORS),
                test(RobotPart.CLIFF_SENSORS),
            ),
        ),
    )

    /** The procedure for a part an expert marked. */
    fun forPart(part: RobotPart): RepairProcedure? = byId(
        when (part) {
            RobotPart.DUSTBIN, RobotPart.FILTER -> "clean-filter"
            RobotPart.MAIN_BRUSH -> "clean-main-brush"
            RobotPart.LEFT_WHEEL, RobotPart.RIGHT_WHEEL -> "clean-drive-wheels"
            RobotPart.CASTER_WHEEL -> "clean-caster-wheel"
            RobotPart.NAV_CAMERA -> "clear-camera"
            RobotPart.CLIFF_SENSORS -> "wipe-cliff-sensors"
            RobotPart.BUMPER -> "clear-obstruction"
            RobotPart.BATTERY -> ""
        },
    )

    fun byId(id: String): RepairProcedure? = all.firstOrNull { it.id == id }
}

/**
 * The physical world the owner acts in. With a real robot the owner's hands do the
 * work, so [RealWorld] does nothing; the virtual robot needs to be told.
 */
interface PhysicalWorld {
    fun ownerServiced(part: RobotPart)
    fun ownerReplaced(part: RobotPart)
}

object RealWorld : PhysicalWorld {
    override fun ownerServiced(part: RobotPart) = Unit
    override fun ownerReplaced(part: RobotPart) = Unit
}

enum class FixStatus { IN_PROGRESS, VERIFYING, RETRY, NEEDS_HELP, DONE }

data class GuidedFixState(
    val procedure: RepairProcedure,
    val stepIndex: Int,
    val status: FixStatus,
    val message: String? = null,
    val failedChecks: Int = 0,
) {
    val step: RepairStep get() = procedure.steps[stepIndex]
    val stepNumber: Int get() = stepIndex + 1
    val stepCount: Int get() = procedure.steps.size
}

/** Walks the owner through a [RepairProcedure], verifying steps with the robot where possible. */
class GuidedFixSession(
    procedure: RepairProcedure,
    private val gateway: RobotGateway,
    private val world: PhysicalWorld,
    private val clock: () -> Long = System::currentTimeMillis,
    private val pollMs: Long = 700,
    private val timeoutMs: Long = 20_000,
) {
    private val _state = MutableStateFlow(GuidedFixState(procedure, 0, FixStatus.IN_PROGRESS))
    val state: StateFlow<GuidedFixState> = _state.asStateFlow()

    fun back() = _state.update {
        if (it.stepIndex == 0) it else it.copy(stepIndex = it.stepIndex - 1, status = FixStatus.IN_PROGRESS, message = null)
    }

    /** Jump to a step, e.g. when an expert moves the session along. */
    fun goTo(index: Int) = _state.update {
        it.copy(stepIndex = index.coerceIn(0, it.stepCount - 1), status = FixStatus.IN_PROGRESS, message = null)
    }

    /** Confirms the current step and moves on, running a device check when the step needs one. */
    suspend fun completeCurrentStep() {
        val current = _state.value
        if (current.status == FixStatus.DONE || current.status == FixStatus.VERIFYING) return
        val step = current.step
        when (step.ownerAction) {
            OwnerAction.SERVICE_PART -> world.ownerServiced(step.part)
            OwnerAction.REPLACE_PART -> world.ownerReplaced(step.part)
            OwnerAction.NONE -> Unit
        }
        when (step.verification) {
            Verification.USER_CONFIRM -> advance()
            Verification.DEVICE_SELF_TEST -> verifyWithDevice(step)
            Verification.DEVICE_RESTART -> verifyRestart()
        }
    }

    private fun advance() = _state.update {
        if (it.stepIndex >= it.stepCount - 1) it.copy(status = FixStatus.DONE, message = "Fixed. Your robot is ready to clean.")
        else it.copy(stepIndex = it.stepIndex + 1, status = FixStatus.IN_PROGRESS, message = null)
    }

    private suspend fun verifyWithDevice(step: RepairStep) {
        _state.update { it.copy(status = FixStatus.VERIFYING, message = "Testing the ${step.part.displayName.lowercase()}…") }
        val started = clock()
        val sent = runCatching { gateway.send(RobotCommand.RunSelfTest(step.part)) }.getOrNull()
        if (sent?.accepted != true) {
            fail("The robot didn't accept the test. Make sure it is on and upright.")
            return
        }
        while (clock() - started < timeoutMs) {
            delay(pollMs)
            val result = runCatching { gateway.fetchSnapshot() }.getOrNull()?.selfTest ?: continue
            if (result.timestampMs < started || result.part != step.part) continue
            if (result.passed) {
                runCatching { gateway.send(RobotCommand.ClearError) }
                advance()
            } else {
                fail("Test failed: ${result.detail}")
            }
            return
        }
        fail("The robot didn't report a result in time.")
    }

    /** Starts the robot and waits until it reports it is cleaning again. */
    private suspend fun verifyRestart() {
        _state.update { it.copy(status = FixStatus.VERIFYING, message = "Restarting the robot…") }
        val started = clock()
        val sent = runCatching { gateway.send(RobotCommand.StartCleaning) }.getOrNull()
        if (sent?.accepted != true) {
            fail("The robot didn't restart. Something may still be blocking it.")
            return
        }
        while (clock() - started < timeoutMs) {
            delay(pollMs)
            val s = runCatching { gateway.fetchSnapshot() }.getOrNull() ?: continue
            if (s.state == com.spatialremoteassist.core.model.OperatingState.CLEANING && s.error == com.spatialremoteassist.core.model.RobotError.NONE) {
                _state.update { it.copy(status = FixStatus.DONE, message = "The robot is cleaning again.") }
                return
            }
        }
        fail("The robot didn't report cleaning in time.")
    }

    private fun fail(message: String) = _state.update {
        val failed = it.failedChecks + 1
        it.copy(
            status = if (failed >= 2) FixStatus.NEEDS_HELP else FixStatus.RETRY,
            message = if (failed >= 2) "$message An expert can take a look with you." else message,
            failedChecks = failed,
        )
    }
}
