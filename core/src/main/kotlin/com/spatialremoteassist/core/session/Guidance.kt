package com.spatialremoteassist.core.session

import com.spatialremoteassist.core.guide.RepairProcedures
import com.spatialremoteassist.core.guide.Verification
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Expert-led repair guidance, shared by every device in the session.
 *
 * The expert pushes one step at a time; the technician accepts it, does it with the AR showing
 * how, and reports Done or Need help; the expert (or, for steps the robot can check, the robot's
 * own self-test) confirms it; then the expert pushes the next step.
 *
 * Robustness:
 *  - one ordered stream: commands go to the session host and are applied by every device in the
 *    host's order (the host echoes them to the sender too), so all devices hold the same state;
 *  - [GuidanceState.version] goes up with every accepted change;
 *  - every command has an id and is applied at most once (retries are safe);
 *  - every technician command names the push it answers ([GuideCommand.pushId]); an answer to an
 *    older push is ignored, so late or out-of-order messages can't undo anything;
 *  - authority: only the expert pushes, confirms or stops; only a technician device accepts,
 *    declines, reports Done / Need help, or reports the robot's check.
 */
enum class GuideStatus { PUSHED, IN_PROGRESS, DECLINED, DONE, NEEDS_HELP, CHECKING, CHECK_FAILED, CONFIRMED, STOPPED }

@Serializable
data class GuideEvent(val atMs: Long, val by: Role? = null, val text: String)

@Serializable
sealed interface GuideCommand {
    val id: String

    @Serializable @SerialName("push")
    data class Push(override val id: String, val procedureId: String, val stepIndex: Int) : GuideCommand

    @Serializable @SerialName("accept")
    data class Accept(override val id: String, val pushId: String) : GuideCommand

    @Serializable @SerialName("decline")
    data class Decline(override val id: String, val pushId: String) : GuideCommand

    @Serializable @SerialName("done")
    data class Done(override val id: String, val pushId: String) : GuideCommand

    @Serializable @SerialName("needHelp")
    data class NeedHelp(override val id: String, val pushId: String) : GuideCommand

    /** The robot's own self-test result for a step it can check (sent by the technician's device). */
    @Serializable @SerialName("robotCheck")
    data class RobotCheck(override val id: String, val pushId: String, val passed: Boolean, val detail: String = "") : GuideCommand

    @Serializable @SerialName("confirm")
    data class Confirm(override val id: String, val pushId: String) : GuideCommand

    @Serializable @SerialName("stop")
    data class Stop(override val id: String) : GuideCommand
}

@Serializable
data class GuidanceState(
    val version: Int = 0,
    val procedureId: String? = null,
    val stepIndex: Int = 0,
    /** The push the current step came from; technician answers must name it. */
    val pushId: String? = null,
    val status: GuideStatus? = null,
    val statusAtMs: Long = 0,
    val detail: String? = null,
    val confirmedSteps: List<Int> = emptyList(),
    /** Audit trail for the resolution report. */
    val log: List<GuideEvent> = emptyList(),
    /** Ids of commands already handled (applied or refused), so retries are harmless. */
    val handled: List<String> = emptyList(),
) {
    val active: Boolean get() = procedureId != null && status != null && status != GuideStatus.STOPPED

    fun stepTitle(index: Int = stepIndex): String? =
        procedureId?.let { RepairProcedures.byId(it) }?.steps?.getOrNull(index)?.title

    /** Applies [cmd] sent by a participant with [role] at [atMs]; anything not allowed is refused. */
    /**
     * True when this change finished the repair: the procedure's last step was just confirmed
     * after it went well (the robot's re-test passed, or the technician did it and the expert
     * agreed). "Confirm anyway" after a failed check or a request for help doesn't count.
     */
    fun resolvedBy(before: GuidanceState): Boolean {
        val procedure = procedureId?.let { RepairProcedures.byId(it) } ?: return false
        if (status != GuideStatus.CONFIRMED || stepIndex != procedure.steps.lastIndex) return false
        if (before.status == GuideStatus.CONFIRMED && before.pushId == pushId) return false
        return before.pushId == pushId && (before.status == GuideStatus.CHECKING || before.status == GuideStatus.DONE)
    }

    fun apply(cmd: GuideCommand, role: Role?, atMs: Long): GuidanceState {
        if (cmd.id in handled) return this
        val expert = role == Role.EXPERT
        val technician = role == Role.OWNER_PHONE || role == Role.OWNER_TABLET
        val current = cmd.answersPush != null && cmd.answersPush == pushId
        val step = procedureId?.let { RepairProcedures.byId(it) }?.steps?.getOrNull(stepIndex)
        fun next(status: GuideStatus, text: String, detail: String? = null, confirmed: List<Int> = confirmedSteps) = copy(
            version = version + 1, status = status, statusAtMs = atMs, detail = detail, confirmedSteps = confirmed,
            log = (log + GuideEvent(atMs, role, text)).takeLast(80),
            handled = (handled + cmd.id).takeLast(200),
        )
        val refused = copy(handled = (handled + cmd.id).takeLast(200))
        return when (cmd) {
            is GuideCommand.Push -> {
                val title = RepairProcedures.byId(cmd.procedureId)?.steps?.getOrNull(cmd.stepIndex)?.title
                if (!expert || title == null) refused
                else copy(
                    version = version + 1, procedureId = cmd.procedureId, stepIndex = cmd.stepIndex, pushId = cmd.id,
                    status = GuideStatus.PUSHED, statusAtMs = atMs, detail = null,
                    confirmedSteps = if (cmd.procedureId != procedureId) emptyList() else confirmedSteps - cmd.stepIndex,
                    log = (log + GuideEvent(atMs, role, "Expert sent step ${cmd.stepIndex + 1}: $title")).takeLast(80),
                    handled = (handled + cmd.id).takeLast(200),
                )
            }
            is GuideCommand.Accept ->
                if (technician && current && status == GuideStatus.PUSHED) next(GuideStatus.IN_PROGRESS, "Technician accepted step ${stepIndex + 1}") else refused
            is GuideCommand.Decline ->
                if (technician && current && status == GuideStatus.PUSHED) next(GuideStatus.DECLINED, "Technician declined step ${stepIndex + 1}") else refused
            is GuideCommand.Done ->
                if (technician && current && status in setOf(GuideStatus.IN_PROGRESS, GuideStatus.NEEDS_HELP, GuideStatus.CHECK_FAILED)) {
                    val robotChecks = step?.verification != null && step.verification != Verification.USER_CONFIRM
                    if (robotChecks) next(GuideStatus.CHECKING, "Technician finished step ${stepIndex + 1}; the robot is checking")
                    else next(GuideStatus.DONE, "Technician finished step ${stepIndex + 1}")
                } else refused
            is GuideCommand.NeedHelp ->
                if (technician && current && status in setOf(GuideStatus.IN_PROGRESS, GuideStatus.CHECK_FAILED)) next(GuideStatus.NEEDS_HELP, "Technician asked for help on step ${stepIndex + 1}") else refused
            is GuideCommand.RobotCheck ->
                if (technician && current && status == GuideStatus.CHECKING) {
                    if (cmd.passed) next(GuideStatus.CONFIRMED, "Robot check passed for step ${stepIndex + 1}", cmd.detail.ifBlank { null }, (confirmedSteps + stepIndex).distinct())
                    else next(GuideStatus.CHECK_FAILED, "Robot check failed for step ${stepIndex + 1}${cmd.detail.takeIf { it.isNotBlank() }?.let { ": $it" } ?: ""}", cmd.detail.ifBlank { null })
                } else refused
            is GuideCommand.Confirm ->
                if (expert && current && status in setOf(GuideStatus.DONE, GuideStatus.NEEDS_HELP, GuideStatus.CHECK_FAILED)) {
                    next(GuideStatus.CONFIRMED, "Expert confirmed step ${stepIndex + 1}", confirmed = (confirmedSteps + stepIndex).distinct())
                } else refused
            is GuideCommand.Stop ->
                if (expert && active) next(GuideStatus.STOPPED, "Expert stopped the guidance") else refused
        }
    }

}

private val GuideCommand.answersPush: String?
    get() = when (this) {
        is GuideCommand.Accept -> pushId
        is GuideCommand.Decline -> pushId
        is GuideCommand.Done -> pushId
        is GuideCommand.NeedHelp -> pushId
        is GuideCommand.RobotCheck -> pushId
        is GuideCommand.Confirm -> pushId
        else -> null
    }
