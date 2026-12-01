package com.spatialremoteassist.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.graphics.Color
import com.spatialremoteassist.core.session.ScreenPt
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.spatialremoteassist.app.call.CallState
import com.spatialremoteassist.app.call.LiveCall
import com.spatialremoteassist.app.call.Rtc
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer

enum class DrawTool(val label: String) { TAG("Tag"), CIRCLE("Circle"), ARROW("Arrow"), PEN("Pen") }

private data class Stroke(val tool: DrawTool, val points: List<androidx.compose.ui.geometry.Offset>, val color: Color, val bornMs: Long)

/**
 * The technician's AR view as the expert sees it: live video with the same AR labels on top.
 * The expert draws on it: a circle (drag from the centre out), an arrow (drag from tail to tip),
 * a freehand pen line, or taps a tag. The technician's phone pins each drawing in the room.
 */
@Composable
fun LiveVideoPanel(
    call: LiveCall,
    tool: DrawTool,
    color: Color,
    onTag: (u: Float, v: Float) -> Unit,
    onSketch: (DrawTool, List<ScreenPt>) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val track by call.remoteVideo.collectAsState()
    val overlay by call.overlay.collectAsState()
    val state by call.state.collectAsState()
    var frameSize by remember { mutableStateOf(IntSize.Zero) }
    var viewSize by remember { mutableStateOf(IntSize.Zero) }
    var drawing by remember { mutableStateOf<Stroke?>(null) }
    val ghosts = remember { mutableStateListOf<Stroke>() }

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
    // Sent drawings stay as a faint guide until the pinned 3D version shows up in the video.
    LaunchedEffect(ghosts.size) {
        while (ghosts.isNotEmpty()) {
            kotlinx.coroutines.delay(200)
            val now = System.currentTimeMillis()
            ghosts.removeAll { now - it.bornMs > 1800 }
        }
    }

    val fit = videoRect(frameSize, viewSize)
    fun toVideo(o: androidx.compose.ui.geometry.Offset): ScreenPt? {
        val (left, top, w, h) = fit ?: return null
        return ScreenPt(((o.x - left) / w).coerceIn(0f, 1f), ((o.y - top) / h).coerceIn(0f, 1f))
    }

    Box(modifier.onSizeChanged { viewSize = it }) {
        // The video view is sized to the exact frame shape: nothing is cropped or zoomed, so the
        // expert sees the technician's whole screen and taps land where they look.
        val d = androidx.compose.ui.platform.LocalDensity.current
        val videoModifier = fit?.let { (left, top, w, h) ->
            with(d) {
                Modifier.offset { androidx.compose.ui.unit.IntOffset(left.toInt(), top.toInt()) }
                    .size(w.toDp(), h.toDp())
            }
        } ?: Modifier.fillMaxSize()
        AndroidView(factory = { renderer }, modifier = videoModifier)
        Box(
            Modifier.fillMaxSize().pointerInput(fit, tool, color) {
                if (tool == DrawTool.TAG) {
                    detectTapGestures { o -> toVideo(o)?.let { onTag(it.u, it.v) } }
                } else {
                    detectDragGestures(
                        onDragStart = { o -> drawing = Stroke(tool, listOf(o), color, 0) },
                        onDrag = { change, _ -> drawing = drawing?.let { it.copy(points = it.points + change.position) } },
                        onDragEnd = {
                            val stroke = drawing
                            drawing = null
                            if (stroke != null && stroke.points.size >= 2) {
                                val pts = when (tool) {
                                    DrawTool.CIRCLE, DrawTool.ARROW -> listOf(stroke.points.first(), stroke.points.last())
                                    else -> stroke.points
                                }.mapNotNull { toVideo(it) }
                                if (pts.size >= 2) {
                                    onSketch(tool, pts)
                                    ghosts += stroke.copy(bornMs = System.currentTimeMillis())
                                }
                            }
                        },
                        onDragCancel = { drawing = null },
                    )
                }
            },
        ) {
            Canvas(Modifier.fillMaxSize()) {
                ghosts.forEach { drawStroke(it, alpha = 0.45f) }
                drawing?.let { drawStroke(it, alpha = 1f) }
            }
            val status = when {
                state == CallState.CONNECTING || track == null -> "Connecting to the technician's camera…"
                state == CallState.ENDED -> "Video ended"
                else -> overlay?.status
            }
            Pill(status ?: "Live · draw on the video to guide the technician", if (status == null) Palette.Fault else Palette.Warn,
                modifier = Modifier.align(Alignment.TopStart).padding(12.dp))
            MuteButton(call, Modifier.align(Alignment.BottomEnd).padding(12.dp))
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawStroke(s: Stroke, alpha: Float) {
    val c = s.color.copy(alpha = alpha)
    val style = androidx.compose.ui.graphics.drawscope.Stroke(width = 7f, cap = androidx.compose.ui.graphics.StrokeCap.Round)
    val a = s.points.first()
    val b = s.points.last()
    when (s.tool) {
        DrawTool.CIRCLE -> drawCircle(c, radius = (b - a).getDistance(), center = a, style = style)
        DrawTool.ARROW -> {
            drawLine(c, a, b, strokeWidth = 7f, cap = androidx.compose.ui.graphics.StrokeCap.Round)
            val d = b - a
            val len = d.getDistance().coerceAtLeast(1f)
            val u = androidx.compose.ui.geometry.Offset(d.x / len, d.y / len)
            val n = androidx.compose.ui.geometry.Offset(-u.y, u.x)
            drawLine(c, b, b - u * 28f + n * 16f, strokeWidth = 7f, cap = androidx.compose.ui.graphics.StrokeCap.Round)
            drawLine(c, b, b - u * 28f - n * 16f, strokeWidth = 7f, cap = androidx.compose.ui.graphics.StrokeCap.Round)
        }
        else -> {
            val path = androidx.compose.ui.graphics.Path().apply {
                moveTo(a.x, a.y)
                s.points.drop(1).forEach { lineTo(it.x, it.y) }
            }
            drawPath(path, c, style = style)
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
