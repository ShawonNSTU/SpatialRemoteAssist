package com.spatialremoteassist.app.ar

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Handler
import android.os.HandlerThread
import android.view.PixelCopy
import android.view.SurfaceView
import kotlinx.coroutines.suspendCancellableCoroutine
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.coroutines.resume

/**
 * Copies the AR camera view (camera image plus the 3D drawing) straight from its surface, scaled to
 * [targetWidth], and lets [decorate] paint the AR labels on top. A window copy can't be used: the
 * camera view is a separate surface and would come out black.
 *
 * All pixel work happens on the capture thread, never on the UI thread.
 */
class ScreenCapture(private val targetWidth: Int = 640) {
    private val thread = HandlerThread("ar-capture").apply { start() }
    private val handler = Handler(thread.looper)
    private var bitmap: Bitmap? = null
    private var buffer: ByteBuffer? = null

    /** A top-down RGBA buffer of the view and its size, or null if the view isn't showing. */
    suspend fun capture(view: SurfaceView, width: Int = targetWidth, decorate: ((Canvas, Float) -> Unit)? = null): Triple<ByteBuffer, Int, Int>? {
        if (!view.isAttachedToWindow || view.width <= 1 || view.height <= 1) return null
        if (view.holder.surface?.isValid != true) return null
        // Multiples of 16 keep video encoders happy.
        val w = (width / 16) * 16
        val h = (((view.height.toFloat() / view.width) * w).toInt() / 16) * 16
        if (w < 16 || h < 16) return null
        val bmp = bitmap?.takeIf { it.width == w && it.height == h } ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { bitmap = it }
        val buf = buffer?.takeIf { it.capacity() == w * h * 4 }
            ?: ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder()).also { buffer = it }
        val scale = w.toFloat() / view.width
        val ok = suspendCancellableCoroutine { cont ->
            try {
                PixelCopy.request(view, bmp, { result ->
                    val good = result == PixelCopy.SUCCESS && runCatching {
                        decorate?.invoke(Canvas(bmp), scale)
                        buf.clear(); bmp.copyPixelsToBuffer(buf); buf.position(0)
                    }.isSuccess
                    if (cont.isActive) cont.resume(good)
                }, handler)
            } catch (t: Throwable) {
                if (cont.isActive) cont.resume(false)
            }
        }
        return if (ok) Triple(buf, w, h) else null
    }

    /** One full-size still (for the resolution note). */
    suspend fun still(view: SurfaceView, width: Int = 1080, decorate: ((Canvas, Float) -> Unit)? = null): Bitmap? {
        val (buf, w, h) = capture(view, width, decorate) ?: return null
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { it.copyPixelsFromBuffer(buf) }
    }

    fun release() { thread.quitSafely() }
}
