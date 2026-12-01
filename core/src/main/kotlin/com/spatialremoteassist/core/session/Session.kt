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
    OWNER_PHONE("Owner · phone"),
    OWNER_TABLET("Owner · tablet"),
    EXPERT("Samsung expert"),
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

    /**
     * Expert tapped the live video at (u, v), 0..1 from the top-left. The owner's phone
     * turns that into a spot on the robot and shares it as an [Annotate].
     */
    @Serializable @SerialName("markRequest")
    data class MarkRequest(val u: Float, val v: Float, val label: String) : SessionMessage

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
) {
    fun apply(e: Envelope): SessionState = when (val m = e.message) {
        is SessionMessage.Join -> copy(participants = participants.filterNot { it.id == m.participant.id } + m.participant)
        is SessionMessage.Leave -> copy(participants = participants.filterNot { it.id == m.participantId })
        is SessionMessage.Sync -> m.state
        is SessionMessage.Annotate -> copy(annotations = annotations.filterNot { it.id == m.annotation.id } + m.annotation)
        is SessionMessage.RemoveAnnotation -> copy(annotations = annotations.filterNot { it.id == m.id })
        SessionMessage.ClearAnnotations -> copy(annotations = emptyList())
        is SessionMessage.RobotPlaced -> copy(robotOrientation = m.orientation)
        is SessionMessage.StepSync -> copy(step = StepInfo(m.procedureId, m.stepIndex, m.status))
        is SessionMessage.DiagnosisShared -> copy(diagnosis = m.diagnosis)
        is SessionMessage.Telemetry -> copy(telemetry = m.snapshot)
        is SessionMessage.ExpertRequest -> this
        is SessionMessage.ActionResult -> copy(lastResult = m)
        is SessionMessage.Chat -> copy(chat = (chat + ChatLine(e.from, m.text, e.sentAtMs)).takeLast(50))
        is SessionMessage.MarkRequest, is SessionMessage.RtcSignal -> this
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
data class OverlayLabel(val x: Float, val y: Float, val text: String, val colorArgb: Long, val strong: Boolean)

/** What the owner's AR view shows on top of the camera, sent to the expert alongside the video. */
@Serializable
data class OverlayPacket(val status: String? = null, val labels: List<OverlayLabel> = emptyList()) {
    fun encode(): String = SessionCodec.json.encodeToString(serializer(), this)

    companion object {
        fun decode(text: String): OverlayPacket? = runCatching { SessionCodec.json.decodeFromString(serializer(), text) }.getOrNull()
    }
}
