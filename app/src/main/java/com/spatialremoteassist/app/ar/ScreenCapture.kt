package com.spatialremoteassist.app.ar

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.HandlerThread
import android.view.PixelCopy
import android.view.View
import kotlinx.coroutines.suspendCancellableCoroutine
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.coroutines.resume

/**
 * Copies exactly what the technician sees in the AR view: the camera, the 3D drawing and the
 * on-screen labels and panels on top of it, scaled to [targetWidth]. Streaming this (instead of the
 * 3D layer alone with labels sent separately) keeps the expert's view identical to the phone's.
 */
class ScreenCapture(private val targetWidth: Int = 540) {
    private val thread = HandlerThread("ar-capture").apply { start() }
    private val handler = Handler(thread.looper)
    private var bitmap: Bitmap? = null
    private var buffer: ByteBuffer? = null

    /** Captures [view]'s area of its window. Returns a top-down RGBA buffer and its size, or null. */
    suspend fun capture(view: View, width: Int = targetWidth): Triple<ByteBuffer, Int, Int>? {
        val activity = view.context.findActivity() ?: return null
        if (!view.isAttachedToWindow || view.width <= 1 || view.height <= 1) return null
        val loc = IntArray(2).also { view.getLocationInWindow(it) }
        val src = Rect(loc[0], loc[1], loc[0] + view.width, loc[1] + view.height)
        // Even sizes, multiples of 16 high, keep video encoders happy.
        val w = (width / 16) * 16
        val h = (((view.height.toFloat() / view.width) * w).toInt() / 16) * 16
        val bmp = bitmap?.takeIf { it.width == w && it.height == h } ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { bitmap = it }
        val buf = buffer?.takeIf { it.capacity() == w * h * 4 }
            ?: ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder()).also { buffer = it }
        // The pixel copy back into memory happens on the capture thread, never on the UI thread.
        val ok = suspendCancellableCoroutine { cont ->
            runCatching {
                PixelCopy.request(activity.window, src, bmp, { result ->
                    val good = result == PixelCopy.SUCCESS && runCatching {
                        buf.clear(); bmp.copyPixelsToBuffer(buf); buf.position(0)
                    }.isSuccess
                    cont.resume(good)
                }, handler)
            }.onFailure { cont.resume(false) }
        }
        if (!ok) return null
        return Triple(buf, w, h)
    }

    /** One full-size still (for the resolution note). */
    suspend fun still(view: View, width: Int = 1080): Bitmap? {
        val (buf, w, h) = capture(view, width) ?: return null
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { it.copyPixelsFromBuffer(buf) }
    }

    fun release() { thread.quitSafely() }
}

private fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}
