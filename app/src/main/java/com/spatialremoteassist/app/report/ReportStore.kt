package com.spatialremoteassist.app.report

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.spatialremoteassist.core.session.ReportWriter
import com.spatialremoteassist.core.session.ServiceReport
import com.spatialremoteassist.core.session.SessionCodec
import java.io.File

/** Saved service reports: one JSON file each, plus an optional AR snapshot next to it. */
class ReportStore(private val context: Context) {
    private val dir: File get() = File(context.filesDir, "reports").apply { mkdirs() }

    fun snapshotFile(id: String) = File(dir, "$id.png")

    fun save(report: ServiceReport) {
        File(dir, "${report.id}.json").writeText(SessionCodec.json.encodeToString(ServiceReport.serializer(), report))
    }

    fun list(): List<ServiceReport> = dir.listFiles { f -> f.extension == "json" }.orEmpty()
        .mapNotNull { f -> runCatching { SessionCodec.json.decodeFromString(ServiceReport.serializer(), f.readText()) }.getOrNull() }
        .sortedByDescending { it.endedAtMs }

    /** Opens the system share sheet with the report text and, if there is one, the AR snapshot. */
    fun shareIntent(report: ServiceReport): Intent {
        val snapshot = snapshotFile(report.id).takeIf { it.exists() }
        return Intent(Intent.ACTION_SEND).apply {
            putExtra(Intent.EXTRA_SUBJECT, "Service report · ${report.robot} · ${report.location}")
            putExtra(Intent.EXTRA_TEXT, ReportWriter.toText(report))
            if (snapshot != null) {
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.reports", snapshot)
                putExtra(Intent.EXTRA_STREAM, uri)
                type = "image/png"
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } else {
                type = "text/plain"
            }
        }.let { Intent.createChooser(it, "Share service report") }
    }
}
