package com.spatialremoteassist.app.ui

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File

/** Shares the printable robot marker (an A4 PDF, marker 8 cm wide) to print, email or save. */
fun shareMarker(context: Context) {
    runCatching {
        val dir = File(context.filesDir, "reports").apply { mkdirs() }
        val pdf = File(dir, "BSG-XR-robot-marker.pdf")
        if (!pdf.exists()) context.assets.open("BSG-XR-robot-marker.pdf").use { input -> pdf.outputStream().use { input.copyTo(it) } }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.reports", pdf)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "BSG XR robot marker (print at 100%)")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, "Print or share the robot marker").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.onFailure { android.util.Log.w("Marker", "Couldn't share the marker", it) }
}
