package com.spatialremoteassist.core.session

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Something that happened during a session, recorded for the resolution note. */
data class SessionEvent(val atMs: Long, val text: String)

/**
 * Writes the resolution note from what happened in the session, so the technician only
 * has to check it and press save.
 */
object ReportWriter {
    fun draft(
        id: String,
        startedAtMs: Long,
        endedAtMs: Long,
        robot: String,
        location: String,
        issue: String,
        cause: String,
        events: List<SessionEvent>,
        resolved: Boolean,
        expert: String?,
    ): ServiceReport {
        val minutes = ((endedAtMs - startedAtMs) / 60_000.0)
        val outcome = if (resolved) "Resolved in ${fmtMinutes(minutes)}. Robot restarted and is operating normally."
        else "Not resolved in this session (${fmtMinutes(minutes)}). Follow-up needed."
        return ServiceReport(
            id = id,
            startedAtMs = startedAtMs,
            endedAtMs = endedAtMs,
            robot = robot,
            location = location,
            issue = issue,
            cause = cause,
            actions = events.sortedBy { it.atMs }.map { "${time(it.atMs)}  ${it.text}" },
            outcome = outcome,
            expert = expert,
            note = "",
            resolved = resolved,
        )
    }

    /** Plain text for sharing (email, chat, ticket systems). */
    fun toText(r: ServiceReport): String = buildString {
        appendLine("Service report · ${r.robot} · ${r.location}")
        appendLine("${date(r.startedAtMs)}, ${time(r.startedAtMs)}–${time(r.endedAtMs)}")
        r.expert?.let { appendLine("Remote expert: $it") }
        appendLine()
        appendLine("Issue: ${r.issue}")
        appendLine("Cause: ${r.cause}")
        appendLine()
        appendLine("What was done:")
        r.actions.forEach { appendLine("• $it") }
        appendLine()
        appendLine("Outcome: ${r.outcome}")
        if (r.note.isNotBlank()) {
            appendLine()
            appendLine("Technician's note: ${r.note}")
        }
    }.trimEnd()

    private fun fmtMinutes(m: Double) = if (m < 1) "under a minute" else "${Math.round(m)} min"
    private val zone: ZoneId get() = ZoneId.systemDefault()
    private fun time(ms: Long) = DateTimeFormatter.ofPattern("HH:mm", Locale.US).format(Instant.ofEpochMilli(ms).atZone(zone))
    private fun date(ms: Long) = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.US).format(Instant.ofEpochMilli(ms).atZone(zone))
}
