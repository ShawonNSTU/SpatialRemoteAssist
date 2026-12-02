package com.spatialremoteassist.core.session

import com.spatialremoteassist.core.diagnosis.Diagnosis
import com.spatialremoteassist.core.guide.FixStatus
import com.spatialremoteassist.core.guide.RobotOrientation
import com.spatialremoteassist.core.model.RobotPart
import com.spatialremoteassist.core.model.RobotSnapshot
import com.spatialremoteassist.core.model.Vec3
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Who is in a remote-assist session. The owner's phone is the AR camera, the owner's
 * tablet is the large guide screen, and the expert helps from their own tablet.
 */
enum class Role(val displayName: String) {
    OWNER_PHONE("Technician · phone"),
    OWNER_TABLET("Technician · tablet"),
    EXPERT("Remote expert"),
}

@Serializable
data class Participant(val id: String, val role: Role, val name: String)

/**
 * A mark placed on the robot. The point is in the robot's own frame, so the mark
 * lands on the same spot of the physical (or virtual) robot on every device, no
 * matter where each device's camera is.
 */
@Serializable
data class Annotation(
    val id: String,
    val authorId: String,
    val point: Vec3,
    val part: RobotPart?,
    val label: String,
    val colorArgb: Long = 0xFFFFC46BL,
)

enum class ExpertAction { RUN_SELF_TEST, CLEAR_ERROR, INSTALL_FIRMWARE, OFFER_REPLACEMENT_PART }

enum class SketchKind { CIRCLE, ARROW, FREEHAND }

@Serializable
data class ScreenPt(val u: Float, val v: Float)

/**
 * A drawing pinned in the room. Points are in the local frame of the drawing's own ARCore
 * anchor on the real surface it was drawn on (metres, +Y = surface normal), so it stays on the
 * floor, wall or object however the phone moves. For an arrow, the points are its tail and tip.
 */
@Serializable
data class Sketch(
    val id: String,
    val authorId: String,
    val kind: SketchKind,
    val points: List<Vec3>,
    val colorArgb: Long,
    /** What it was drawn on, e.g. "the floor", "a wall", "an object". */
    val surface: String = "",
)

/** End-of-session record the technician saves and shares (step 8 of the demo). */
@Serializable
data class ServiceReport(
    val id: String,
    val startedAtMs: Long,
    val endedAtMs: Long,
    val robot: String,
    val location: String,
    val issue: String,
    val cause: String,
    val actions: List<String>,
    val outcome: String,
    val expert: String?,
    val note: String,
    val resolved: Boolean,
)

@Serializable
sealed interface SessionMessage {
    @Serializable @SerialName("join")
    data class Join(val participant: Participant) : SessionMessage

    @Serializable @SerialName("leave")
    data class Leave(val participantId: String) : SessionMessage

    /** Sent by the relay to a participant who just joined. */
    @Serializable @SerialName("sync")
    data class Sync(val state: SessionState) : SessionMessage

    @Serializable @SerialName("annotate")
    data class Annotate(val annotation: Annotation) : SessionMessage

    @Serializable @SerialName("removeAnnotation")
    data class RemoveAnnotation(val id: String) : SessionMessage

    @Serializable @SerialName("clearAnnotations")
    data object ClearAnnotations : SessionMessage

    @Serializable @SerialName("robotPlaced")
    data class RobotPlaced(val orientation: RobotOrientation) : SessionMessage

    @Serializable @SerialName("step")
    data class StepSync(val procedureId: String, val stepIndex: Int, val status: FixStatus) : SessionMessage

    @Serializable @SerialName("diagnosis")
    data class DiagnosisShared(val diagnosis: Diagnosis) : SessionMessage

    @Serializable @SerialName("telemetry")
    data class Telemetry(val snapshot: RobotSnapshot) : SessionMessage

    /** Expert asks the owner's app to run something on the robot (the robot belongs to the owner). */
    @Serializable @SerialName("expertRequest")
    data class ExpertRequest(val action: ExpertAction, val part: RobotPart? = null) : SessionMessage

    @Serializable @SerialName("actionResult")
    data class ActionResult(val action: ExpertAction, val ok: Boolean, val text: String) : SessionMessage

    @Serializable @SerialName("chat")
    data class Chat(val text: String) : SessionMessage

    /** Expert drew on the live video; the owner's phone pins it in the room and shares a [SketchPlaced]. */
    @Serializable @SerialName("sketchRequest")
    data class SketchRequest(
        val id: String,
        val kind: SketchKind,
        val points: List<ScreenPt>,
        /** The video frame the expert was looking at, so the phone uses that moment's camera pose. */
        val frameId: Long,
        val colorArgb: Long,
    ) : SessionMessage

    @Serializable @SerialName("sketch")
    data class SketchPlaced(val sketch: Sketch) : SessionMessage

    @Serializable @SerialName("removeSketch")
    data class RemoveSketch(val id: String) : SessionMessage

    @Serializable @SerialName("report")
    data class ReportShared(val report: ServiceReport) : SessionMessage

    /**
     * Expert tapped the live video at (u, v), 0..1 from the top-left. The owner's phone
     * turns that into a spot on the robot and shares it as an [Annotate].
     */
    @Serializable @SerialName("markRequest")
    data class MarkRequest(val u: Float, val v: Float, val label: String) : SessionMessage

    /**
     * Expert asks the technician's AR to guide a repair step by step, e.g. for a part they just
     * marked on the video.
     */
    @Serializable @SerialName("guideRequest")
    data class GuideRequest(val procedureId: String, val part: RobotPart? = null) : SessionMessage

    /** Expert-led guidance (see [GuidanceState]); applied by every device in the host's order. */
    @Serializable @SerialName("guide")
    data class Guide(val command: GuideCommand) : SessionMessage

    /** Expert asks the technician's phone to restart the video call (e.g. back from screen-off). */
    @Serializable @SerialName("callRequest")
    data object CallRequest : SessionMessage

    /** WebRTC call setup, delivered only to [to]. */
    @Serializable @SerialName("rtc")
    data class RtcSignal(
        val to: String,
        val kind: RtcKind,
        val sdp: String,
        val sdpMid: String? = null,
        val sdpMLineIndex: Int = 0,
    ) : SessionMessage
}

enum class RtcKind { OFFER, ANSWER, ICE, HANGUP }

@Serializable
data class Envelope(val from: String, val sentAtMs: Long, val message: SessionMessage)

@Serializable
data class ChatLine(val from: String, val text: String, val atMs: Long)

@Serializable
data class StepInfo(val procedureId: String, val stepIndex: Int, val status: FixStatus)

/** Shared session state every device converges on by applying the same envelopes in order. */
@Serializable
data class SessionState(
    val participants: List<Participant> = emptyList(),
    val annotations: List<Annotation> = emptyList(),
    val robotOrientation: RobotOrientation? = null,
    val step: StepInfo? = null,
    val diagnosis: Diagnosis? = null,
    val telemetry: RobotSnapshot? = null,
    val chat: List<ChatLine> = emptyList(),
    val lastResult: SessionMessage.ActionResult? = null,
    val sketches: List<Sketch> = emptyList(),
    val report: ServiceReport? = null,
    val guidance: GuidanceState = GuidanceState(),
) {
    fun apply(e: Envelope): SessionState = when (val m = e.message) {
        is SessionMessage.Join -> copy(participants = participants.filterNot { it.id == m.participant.id } + m.participant)
        is SessionMessage.Leave -> copy(participants = participants.filterNot { it.id == m.participantId })
        is SessionMessage.Sync -> m.state
        is SessionMessage.Annotate -> copy(annotations = annotations.filterNot { it.id == m.annotation.id } + m.annotation)
        is SessionMessage.RemoveAnnotation -> copy(annotations = annotations.filterNot { it.id == m.id })
        SessionMessage.ClearAnnotations -> copy(annotations = emptyList(), sketches = emptyList())
        is SessionMessage.SketchPlaced -> copy(sketches = (sketches.filterNot { it.id == m.sketch.id } + m.sketch).takeLast(40))
        is SessionMessage.RemoveSketch -> copy(sketches = sketches.filterNot { it.id == m.id })
        is SessionMessage.ReportShared -> copy(report = m.report)
        is SessionMessage.SketchRequest -> this
        is SessionMessage.RobotPlaced -> copy(robotOrientation = m.orientation)
        is SessionMessage.StepSync -> copy(step = StepInfo(m.procedureId, m.stepIndex, m.status))
        is SessionMessage.DiagnosisShared -> copy(diagnosis = m.diagnosis)
        is SessionMessage.Telemetry -> copy(telemetry = m.snapshot)
        is SessionMessage.ExpertRequest -> this
        is SessionMessage.ActionResult -> copy(lastResult = m)
        is SessionMessage.Chat -> copy(chat = (chat + ChatLine(e.from, m.text, e.sentAtMs)).takeLast(50))
        is SessionMessage.MarkRequest, is SessionMessage.RtcSignal, is SessionMessage.GuideRequest, SessionMessage.CallRequest -> this
        is SessionMessage.Guide -> {
            val next = guidance.apply(m.command, participant(e.from)?.role, e.sentAtMs)
            // The repair is finished and checked: the problem marks are no longer needed, on any screen.
            if (next.resolvedBy(guidance) && (annotations.isNotEmpty() || sketches.isNotEmpty()))
                copy(
                    guidance = next.copy(log = next.log + GuideEvent(e.sentAtMs, null, "Fix verified: problem marks cleared")),
                    annotations = emptyList(), sketches = emptyList(),
                )
            else copy(guidance = next)
        }
    }

    fun participant(id: String) = participants.firstOrNull { it.id == id }
}

object SessionCodec {
    val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; classDiscriminator = "type" }
    fun encode(e: Envelope): String = json.encodeToString(Envelope.serializer(), e)
    fun decode(text: String): Envelope = json.decodeFromString(Envelope.serializer(), text)
}

/** One AR label as the owner's phone shows it, in 0..1 screen coordinates, mirrored on the expert's video. */
@Serializable
data class OverlayLabel(
    val x: Float,
    val y: Float,
    val text: String,
    val colorArgb: Long,
    val strong: Boolean,
    /** Lower shows first when space is short. */
    val priority: Int = 5,
    val key: String = text,
)

/** What the owner's AR view shows on top of the camera, sent to the expert alongside the video. */
@Serializable
data class OverlayPacket(
    val status: String? = null,
    val labels: List<OverlayLabel> = emptyList(),
    /** Id of the newest video frame when this was sent; drawings refer back to it. */
    val frameId: Long = 0,
) {
    fun encode(): String = SessionCodec.json.encodeToString(serializer(), this)

    companion object {
        fun decode(text: String): OverlayPacket? = runCatching { SessionCodec.json.decodeFromString(serializer(), text) }.getOrNull()
    }
}
