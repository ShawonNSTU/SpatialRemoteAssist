package com.spatialremoteassist.app.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** A small POWERbot seen from above, with a rotating status ring (red and fast when stopped). */
@Composable
fun RobotBadge(fault: Boolean, modifier: Modifier = Modifier, size: Dp = 92.dp) {
    val t = rememberInfiniteTransition(label = "badge")
    val spin by t.animateFloat(0f, 360f, infiniteRepeatable(tween(if (fault) 2200 else 6000, easing = LinearEasing)), label = "spin")
    val glow by t.animateFloat(0.35f, 0.8f, infiniteRepeatable(tween(1100), RepeatMode.Reverse), label = "glow")
    val ring = if (fault) Palette.Fault else Palette.Accent
    Canvas(modifier.size(size)) {
        val c = center
        val r = this.size.minDimension / 2
        drawCircle(Brush.radialGradient(listOf(ring.copy(alpha = 0.25f * glow), Color.Transparent), c, r), r, c)
        rotate(spin, c) {
            drawArc(
                Brush.sweepGradient(listOf(Color.Transparent, ring, Color.Transparent), c),
                0f, 300f, false, Offset(c.x - r * 0.92f, c.y - r * 0.92f), Size(r * 1.84f, r * 1.84f),
                style = Stroke(3.dp.toPx(), cap = StrokeCap.Round),
            )
        }
        val body = r * 0.7f
        drawCircle(Brush.linearGradient(listOf(Color(0xFFD5DADF), Color(0xFF8E959C)), Offset(c.x - body, c.y - body), Offset(c.x + body, c.y + body)), body, c)
        drawCircle(Color(0xFF0E1013), body * 0.72f, c)
        // Dust bin at the back, raised plate, buttons.
        drawRoundRect(Color(0xFF050607), Offset(c.x - body * 0.45f, c.y - body * 0.98f), Size(body * 0.9f, body * 0.5f), CornerRadius(6f))
        drawRoundRect(Color(0xFF8D9399), Offset(c.x - body * 0.47f, c.y - body * 0.52f), Size(body * 0.94f, body * 0.07f), CornerRadius(3f))
        drawRoundRect(Color(0xFF1C2024), Offset(c.x - body * 0.45f, c.y - body * 0.38f), Size(body * 0.9f, body * 0.55f), CornerRadius(8f))
        listOf(-0.22f, 0f, 0.22f).forEach { x ->
            drawCircle(Color(0xFFDDE1E5), body * 0.06f, Offset(c.x + body * x, c.y + body * 0.45f), style = Stroke(1.5f))
        }
        if (fault) drawCircle(Palette.Fault.copy(alpha = glow), body * 0.08f, Offset(c.x, c.y + body * 0.9f))
    }
}

/** Hand-drawn icons that the core icon set lacks. */
object AppIcons {
    private fun icon(name: String, block: androidx.compose.ui.graphics.vector.PathBuilder.() -> Unit) =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            path(fill = null, stroke = SolidColor(Color.White), strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round, pathBuilder = block)
        }.build()

    /** "View in AR": a cube in corner brackets. */
    val ViewInAr: ImageVector = icon("ViewInAr") {
        moveTo(12f, 7f); lineTo(16.5f, 9.5f); lineTo(16.5f, 14.5f); lineTo(12f, 17f); lineTo(7.5f, 14.5f); lineTo(7.5f, 9.5f); close()
        moveTo(7.5f, 9.5f); lineTo(12f, 12f); lineTo(16.5f, 9.5f); moveTo(12f, 12f); lineTo(12f, 17f)
        moveTo(3f, 7f); lineTo(3f, 3f); lineTo(7f, 3f); moveTo(17f, 3f); lineTo(21f, 3f); lineTo(21f, 7f)
        moveTo(21f, 17f); lineTo(21f, 21f); lineTo(17f, 21f); moveTo(7f, 21f); lineTo(3f, 21f); lineTo(3f, 17f)
    }

    val Mic: ImageVector = icon("Mic") {
        moveTo(12f, 3f); curveTo(10.3f, 3f, 9f, 4.3f, 9f, 6f); lineTo(9f, 11f); curveTo(9f, 12.7f, 10.3f, 14f, 12f, 14f)
        curveTo(13.7f, 14f, 15f, 12.7f, 15f, 11f); lineTo(15f, 6f); curveTo(15f, 4.3f, 13.7f, 3f, 12f, 3f); close()
        moveTo(5.5f, 11f); curveTo(5.5f, 14.6f, 8.4f, 17.5f, 12f, 17.5f); curveTo(15.6f, 17.5f, 18.5f, 14.6f, 18.5f, 11f)
        moveTo(12f, 17.5f); lineTo(12f, 21f)
    }

    val MicOff: ImageVector = icon("MicOff") {
        moveTo(15f, 9f); lineTo(15f, 6f); curveTo(15f, 4.3f, 13.7f, 3f, 12f, 3f); curveTo(10.3f, 3f, 9f, 4.3f, 9f, 6f); lineTo(9f, 11f)
        moveTo(5.5f, 11f); curveTo(5.5f, 14.6f, 8.4f, 17.5f, 12f, 17.5f); curveTo(13.4f, 17.5f, 14.7f, 17f, 15.8f, 16.2f)
        moveTo(12f, 17.5f); lineTo(12f, 21f); moveTo(3f, 3f); lineTo(21f, 21f)
    }

    val Circle: ImageVector = icon("Circle") { moveTo(12f, 4f); arcTo(8f, 8f, 0f, true, true, 11.99f, 4f) }

    val Pen: ImageVector = icon("Pen") {
        moveTo(4f, 20f); lineTo(8f, 19f); lineTo(19f, 8f); lineTo(16f, 5f); lineTo(5f, 16f); close(); moveTo(14f, 7f); lineTo(17f, 10f)
    }
}
