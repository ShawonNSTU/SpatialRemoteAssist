package com.spatialremoteassist.app

import android.content.Context
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Keeps a record of crashes (and errors the app recovered from) on the device, so a problem seen
 * in the field can be shared from the app itself: no computer or cable needed.
 */
object CrashLog {
    private var dir: File? = null
    private const val CRASH = "last-crash.txt"
    private const val NOTES = "recovered-errors.txt"

    fun install(context: Context) {
        dir = context.filesDir
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, t ->
            runCatching { write(CRASH, header() + "Thread: ${thread.name}\n" + stack(t), append = false) }
            previous?.uncaughtException(thread, t)
        }
    }

    /** An error the app survived; kept (the last few) to send along with a report. */
    fun note(where: String, t: Throwable) {
        val d = dir ?: return
        runCatching {
            val f = File(d, NOTES)
            if (f.length() > 64_000) f.writeText(f.readText().takeLast(32_000))
            f.appendText(header() + "Where: $where\n" + stack(t) + "\n")
        }
    }

    /** The crash from the last run, if the app closed unexpectedly. */
    fun pending(): String? = dir?.let { File(it, CRASH) }?.takeIf { it.exists() }?.readText()

    fun report(): String = buildString {
        append("BSG XR ${BuildConfig.FLAVOR} ${BuildConfig.VERSION_NAME} · ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} · Android ${android.os.Build.VERSION.RELEASE}\n\n")
        pending()?.let { append("== Crash ==\n").append(it).append("\n") }
        dir?.let { File(it, NOTES) }?.takeIf { it.exists() }?.let { append("== Recovered errors ==\n").append(it.readText().takeLast(12_000)) }
    }

    fun clear() { dir?.let { File(it, CRASH).delete(); File(it, NOTES).delete() } }

    private fun header() = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()) + "\n"
    private fun stack(t: Throwable) = StringWriter().also { t.printStackTrace(PrintWriter(it)) }.toString()
    private fun write(name: String, text: String, append: Boolean) {
        val f = File(dir ?: return, name)
        if (append) f.appendText(text) else f.writeText(text)
    }
}
