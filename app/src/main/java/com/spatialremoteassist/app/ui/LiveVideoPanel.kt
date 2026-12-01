package com.spatialremoteassist.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.spatialremoteassist.app.call.CallState
import com.spatialremoteassist.app.call.LiveCall
import com.spatialremoteassist.app.call.Rtc
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer

/**
 * The owner's AR view as the expert sees it: live video with the owner's AR labels drawn
 * on top. Tapping the robot in the video places a mark that appears on the owner's phone.
 */
@Composable
fun LiveVideoPanel(call: LiveCall, onTap: (u: Float, v: Float) -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val track by call.remoteVideo.collectAsState()
    val overlay by call.overlay.collectAsState()
    val state by call.state.collectAsState()
    var frameSize by remember { mutableStateOf(IntSize.Zero) }
    var viewSize by remember { mutableStateOf(IntSize.Zero) }

    val renderer = remember {
        SurfaceViewRenderer(context).apply {
            init(Rtc.eglBase.eglBaseContext, object : RendererCommon.RendererEvents {
                override fun onFirstFrameRendered() = Unit
                override fun onFrameResolutionChanged(w: Int, h: Int, rotation: Int) {
                    val size = if (rotation % 180 == 0) IntSize(w, h) else IntSize(h, w)
                    post { frameSize = size }
                }
            })
            setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT)
            setEnableHardwareScaler(true)
        }
    }
    DisposableEffect(renderer) { onDispose { renderer.release() } }
    DisposableEffect(track) {
        val t = track
        t?.addSink(renderer)
        onDispose { runCatching { t?.removeSink(renderer) } }
    }

    // Where the video actually sits inside the view (letterboxed to keep its shape).
    val fit = videoRect(frameSize, viewSize)

    Box(modifier.onSizeChanged { viewSize = it }) {
        AndroidView(factory = { renderer }, modifier = Modifier.fillMaxSize())
        Box(
            Modifier.fillMaxSize().pointerInput(fit) {
                detectTapGestures { o ->
                    val (left, top, w, h) = fit ?: return@detectTapGestures
                    val u = (o.x - left) / w
                    val v = (o.y - top) / h
                    if (u in 0f..1f && v in 0f..1f) onTap(u, v)
                }
            },
        ) {
            fit?.let { (left, top, w, h) ->
                LabelLayer(overlay?.labels.orEmpty(), w, h, left, top, viewSize)
            }
            val status = when {
                state == CallState.CONNECTING || track == null -> "Connecting to the owner's camera…"
                state == CallState.ENDED -> "Video ended"
                else -> overlay?.status
            }
            Pill(status ?: "Live · tap the robot to mark a spot", if (status == null) Palette.Fault else Palette.Warn,
                modifier = Modifier.align(Alignment.TopStart).padding(12.dp))
            MuteButton(call, Modifier.align(Alignment.BottomEnd).padding(12.dp))
        }
    }
}

private data class Rect4(val left: Float, val top: Float, val w: Float, val h: Float)

private fun videoRect(frame: IntSize, view: IntSize): Rect4? {
    if (frame.width <= 0 || frame.height <= 0 || view.width <= 0 || view.height <= 0) return null
    val scale = minOf(view.width.toFloat() / frame.width, view.height.toFloat() / frame.height)
    val w = frame.width * scale
    val h = frame.height * scale
    return Rect4((view.width - w) / 2, (view.height - h) / 2, w, h)
}

/** Mic on/off for the call voice. */
@Composable
fun MuteButton(call: LiveCall, modifier: Modifier = Modifier) {
    if (!call.hasAudio) return
    val muted by call.muted.collectAsState()
    androidx.compose.material3.TextButton(
        onClick = { call.setMuted(!muted) },
        modifier = modifier.pillBackground(),
    ) { androidx.compose.material3.Text(if (muted) "Mic off · tap to talk" else "Mic on · tap to mute", color = Palette.Text) }
}

private fun Modifier.pillBackground(): Modifier = this
    .then(Modifier.clip(androidx.compose.foundation.shape.RoundedCornerShape(20.dp)))
    .then(Modifier.background(Palette.Scrim))
