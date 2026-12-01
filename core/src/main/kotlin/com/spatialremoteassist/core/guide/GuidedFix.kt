package com.spatialremoteassist.core.guide

import com.spatialremoteassist.core.model.RobotPart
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

@Serializable
data class RepairStep(
    val title: String,
    val instruction: String,
    val part: RobotPart,
    val orientation: RobotOrientation,
    val cue: ArCue,
    val verification: Verification = Verification.USER_CONFIRM,
    val ownerAction: OwnerAction = OwnerAction.NONE,
)

@Serializable
data class RepairProcedure(val id: String, val title: String, val steps: List<RepairStep>)

object RepairProcedures {
    private val flip = RepairStep(
        "Turn off and flip the robot",
        "Hold the power button for 3 seconds, then turn the robot over onto a soft surface.",
        RobotPart.MAIN_BRUSH, RobotOrientation.FLIPPED, ArCue.FLIP_ROBOT,
    )
    private fun flipBack(part: RobotPart) = RepairStep(
        "Turn the robot back over",
        "Set the robot upright on the floor and turn it on.",
        part, RobotOrientation.UPRIGHT, ArCue.FLIP_ROBOT,
    )
    private fun test(part: RobotPart) = RepairStep(
        "Run a quick test",
        "The robot will spin the ${part.displayName.lowercase()} for a few seconds to check it.",
        part, RobotOrientation.UPRIGHT, ArCue.NONE, Verification.DEVICE_SELF_TEST,
    )

    val all: List<RepairProcedure> = listOf(
        RepairProcedure(
            "clear-obstruction", "Clear the obstruction",
            listOf(
                RepairStep(
                    "Inspect the marked area",
                    "Point the camera at the area in front of the robot. The expert will circle anything in its path.",
                    RobotPart.BUMPER, RobotOrientation.UPRIGHT, ArCue.INSPECT_AREA,
                ),
                RepairStep(
                    "Remove the obstruction",
                    "When it's safe, pick up the object the expert marked (a cable, sock or bag strap) and check the bumper moves freely.",
                    RobotPart.BUMPER, RobotOrientation.UPRIGHT, ArCue.REMOVE_OBJECT,
                    ownerAction = OwnerAction.SERVICE_PART,
                ),
                RepairStep(
                    "Restart the robot",
                    "Approved restart: the robot clears the error and carries on along its path. Keep the camera on it.",
                    RobotPart.BUMPER, RobotOrientation.UPRIGHT, ArCue.RESTART, Verification.DEVICE_RESTART,
                ),
            ),
        ),
        RepairProcedure(
            "clean-main-brush", "Clean the main brush",
            listOf(
                flip,
                RepairStep(
                    "Release the brush cover",
                    "Press the latch on the right side of the highlighted cover and lift it up.",
                    RobotPart.MAIN_BRUSH, RobotOrientation.FLIPPED, ArCue.PRESS_LATCH,
                ),
                RepairStep(
                    "Remove the hair",
                    "Pull the brush out from the right end. Cut the hair along the groove and pull it off both ends.",
                    RobotPart.MAIN_BRUSH, RobotOrientation.FLIPPED, ArCue.CUT_HAIR,
                    ownerAction = OwnerAction.SERVICE_PART,
                ),
                RepairStep(
                    "Refit the brush",
                    "Push the left end in first, press the cover down until it clicks.",
                    RobotPart.MAIN_BRUSH, RobotOrientation.FLIPPED, ArCue.PUSH_IN,
                ),
                flipBack(RobotPart.MAIN_BRUSH),
                test(RobotPart.MAIN_BRUSH),
            ),
        ),
        RepairProcedure(
            "clean-caster-wheel", "Clean the caster wheel",
            listOf(
                flip.copy(part = RobotPart.CASTER_WHEEL),
                RepairStep(
                    "Pull out the caster wheel",
                    "Grip the front wheel and pull it straight out. Remove hair from the axle.",
                    RobotPart.CASTER_WHEEL, RobotOrientation.FLIPPED, ArCue.PULL_OUT,
                    ownerAction = OwnerAction.SERVICE_PART,
                ),
                RepairStep(
                    "Push the wheel back in", "Press it in until it clicks.",
                    RobotPart.CASTER_WHEEL, RobotOrientation.FLIPPED, ArCue.PUSH_IN,
                ),
                flipBack(RobotPart.CASTER_WHEEL),
            ),
        ),
        RepairProcedure(
            "clean-drive-wheels", "Clean the drive wheels",
            listOf(
                flip.copy(part = RobotPart.LEFT_WHEEL),
                RepairStep(
                    "Remove hair from the wheels",
                    "Turn each highlighted wheel by hand and pull off any wound hair or thread.",
                    RobotPart.LEFT_WHEEL, RobotOrientation.FLIPPED, ArCue.CUT_HAIR,
                    ownerAction = OwnerAction.SERVICE_PART,
                ),
                flipBack(RobotPart.LEFT_WHEEL),
                test(RobotPart.LEFT_WHEEL),
            ),
        ),
        RepairProcedure(
            "clear-camera", "Clean the navigation camera",
            listOf(
                RepairStep(
                    "Check around the sensor",
                    "Remove anything resting on the round sensor on top, then wipe its window with a dry cloth.",
                    RobotPart.NAV_CAMERA, RobotOrientation.UPRIGHT, ArCue.WIPE,
                    ownerAction = OwnerAction.SERVICE_PART,
                ),
                test(RobotPart.NAV_CAMERA),
            ),
        ),
        RepairProcedure(
            "clean-filter", "Clean the filter",
            listOf(
                RepairStep(
                    "Take out the dust bin",
                    "Press the button on the dust bin and lift it out.",
                    RobotPart.DUSTBIN, RobotOrientation.UPRIGHT, ArCue.PULL_OUT,
                ),
                RepairStep(
                    "Tap out the filter",
                    "Remove the filter and tap it over a bin until no dust falls. Do not wash it.",
                    RobotPart.FILTER, RobotOrientation.UPRIGHT, ArCue.PULL_OUT,
                    ownerAction = OwnerAction.SERVICE_PART,
                ),
                RepairStep(
                    "Refit the dust bin", "Put the filter back and push the bin in until it clicks.",
                    RobotPart.DUSTBIN, RobotOrientation.UPRIGHT, ArCue.PUSH_IN,
                ),
                test(RobotPart.FILTER),
            ),
        ),
        RepairProcedure(
            "wipe-cliff-sensors", "Wipe the cliff sensors",
            listOf(
                flip.copy(part = RobotPart.CLIFF_SENSORS),
                RepairStep(
                    "Wipe the sensors",
                    "Wipe each highlighted sensor window with a dry, soft cloth.",
                    RobotPart.CLIFF_SENSORS, RobotOrientation.FLIPPED, ArCue.WIPE,
                    ownerAction = OwnerAction.SERVICE_PART,
                ),
                flipBack(RobotPart.CLIFF_SENSORS),
                test(RobotPart.CLIFF_SENSORS),
            ),
        ),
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
