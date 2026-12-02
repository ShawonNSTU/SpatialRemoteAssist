package com.spatialremoteassist.app.ar

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.google.ar.core.AugmentedImageDatabase
import com.google.ar.core.Session
import java.io.File

/** Name of the learned robot lid in the AR image database. */
const val LEARNED_NAME = "robot-top"

/**
 * The robot's lid as the app learned it: one photo taken from above when the technician first
 * fitted the robot, plus how the robot's front relates to that photo. ARCore then recognises the
 * lid by image matching from any angle, with no marker on the robot.
 */
class RobotTopStore(context: Context) {
    private val appContext = context.applicationContext
    private val dir = File(appContext.filesDir, "robot").apply { mkdirs() }
    private val image = File(dir, "top.png")
    private val meta = File(dir, "top.txt")

    val hasImage: Boolean get() = image.exists()

    /** Robot front's turn from the photo's "up" (radians), once measured; null until then. */
    val yawOffset: Float? get() = runCatching { meta.readText().trim().toFloat() }.getOrNull()

    /** Physical width the photo covers (the robot's diameter). */
    var widthM: Float = 0.36f

    fun save(bitmap: Bitmap) {
        image.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        meta.delete()
    }

    fun saveYawOffset(offset: Float) = meta.writeText(offset.toString())

    fun clear() { image.delete(); meta.delete() }

    /** The printed marker plus the learned lid (if any), for ARCore's image tracking. */
    fun buildDatabase(session: Session): AugmentedImageDatabase? = runCatching {
        val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
        val db = AugmentedImageDatabase(session)
        runCatching {
            appContext.assets.open("robot_marker.png").use { BitmapFactory.decodeStream(it, null, opts) }
                ?.let { db.addImage(MARKER_NAME, it, 0.08f) }
        }.onFailure { android.util.Log.w("RobotTopStore", "Marker not loaded", it) }
        if (image.exists()) runCatching {
            BitmapFactory.decodeFile(image.path, opts)?.let { db.addImage(LEARNED_NAME, it, widthM) }
        }.onFailure {
            // ARCore rejects images with too little detail: forget it so the app asks again.
            android.util.Log.w("RobotTopStore", "Learned lid rejected", it)
            clear()
        }
        db
    }.onFailure { android.util.Log.w("RobotTopStore", "Image database failed", it) }.getOrNull()
}
