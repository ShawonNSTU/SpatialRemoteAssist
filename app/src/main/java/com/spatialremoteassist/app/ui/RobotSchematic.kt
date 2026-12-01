package com.spatialremoteassist.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.sp
import com.spatialremoteassist.core.diagnosis.PartStatus
import com.spatialremoteassist.core.guide.RobotOrientation
import com.spatialremoteassist.core.model.PartSide
import com.spatialremoteassist.core.model.RobotPart
import com.spatialremoteassist.core.model.Vec3
import com.spatialremoteassist.core.session.Annotation
import kotlin.math.hypot
import kotlin.math.min

/**
 * Converts between the robot's frame and a top-down drawing of whichever face is up.
 * The front bumper points down the screen, as the robot faces the owner in AR.
 */
class SchematicMapping(val centre: Offset, val scale: Float, val orientation: RobotOrientation) {
    private val mirror = if (orientation == RobotOrientation.UPRIGHT) -1f else 1f

    fun toScreen(p: Vec3) = Offset(centre.x + mirror * p.x * scale, centre.y + p.z * scale)

    fun toRobot(o: Offset): Vec3 = Vec3(
        (o.x - centre.x) / scale * mirror,
        if (orientation == RobotOrientation.UPRIGHT) 0.10f else 0f,
        (o.y - centre.y) / scale,
    )

    fun visible(part: RobotPart) = when (part.side) {
        PartSide.TOP -> orientation == RobotOrientation.UPRIGHT
        PartSide.BOTTOM -> orientation == RobotOrientation.FLIPPED
        PartSide.FRONT -> true
    }

    /** Nearest visible part within 4 cm of a robot-frame point. */
    fun partNear(p: Vec3): RobotPart? = RobotPart.entries.filter { visible(it) }
        .minByOrNull { hypot(it.local.x - p.x, it.local.z - p.z) }
        ?.takeIf { hypot(it.local.x - p.x, it.local.z - p.z) < 0.04f }

    companion object {
        const val RADIUS_M = 0.18f
        fun fit(size: Size, orientation: RobotOrientation) =
            SchematicMapping(Offset(size.width / 2, size.height / 2), min(size.width, size.height) / 2 * 0.82f / RADIUS_M, orientation)
    }
}

/**
 * Live drawing of the robot's visible face with part status and shared marks.
 * Tapping places a mark at that spot of the robot.
 */
@Composable
fun RobotSchematic(
    orientation: RobotOrientation,
    parts: List<PartStatus>,
    annotations: List<Annotation>,
    modifier: Modifier = Modifier,
    onTap: ((Vec3, RobotPart?) -> Unit)? = null,
) {
    val measurer = rememberTextMeasurer()
    Box(modifier) {
        Canvas(
            Modifier
                .fillMaxSize()
                .semantics { contentDescription = "Robot ${if (orientation == RobotOrientation.UPRIGHT) "top" else "underside"} view" }
                .pointerInput(orientation, onTap) {
                    if (onTap != null) detectTapGestures { o ->
                        val m = SchematicMapping.fit(Size(size.width.toFloat(), size.height.toFloat()), orientation)
                        val p = m.toRobot(o)
                        if (hypot(p.x, p.z) <= SchematicMapping.RADIUS_M) onTap(p, m.partNear(p))
                    }
                },
        ) {
            val m = SchematicMapping.fit(size, orientation)
            drawBody(m)
            val status = parts.associateBy { it.part }
            for (part in RobotPart.entries.filter { m.visible(it) }) {
                val s = status[part] ?: continue
                val c = m.toScreen(part.local)
                val color = Palette.level(s.level)
                drawPart(part, m)
                if (s.level != PartStatus.Level.OK) {
                    drawCircle(color, radius = 0.035f * m.scale, center = c, style = Stroke(width = 5f))
                }
                val text = measurer.measure(part.displayName, TextStyle(color = color, fontSize = 12.sp, fontWeight = FontWeight.Bold, fontFamily = Manrope))
                drawText(text, topLeft = Offset(c.x - text.size.width / 2, c.y + 0.04f * m.scale))
            }
            for (a in annotations) {
                val c = m.toScreen(a.point)
                drawCircle(Color(a.colorArgb), radius = 14f, center = c)
                drawCircle(Color.White, radius = 14f, center = c, style = Stroke(width = 3f))
                val text = measurer.measure(a.label, TextStyle(color = Color(0xFF2A1B00), fontSize = 13.sp, fontWeight = FontWeight.Bold, fontFamily = Manrope))
                val tl = Offset(c.x + 20f, c.y - text.size.height - 8f)
                drawRoundRect(Color(a.colorArgb), tl - Offset(10f, 6f), Size(text.size.width + 20f, text.size.height + 12f), CornerRadius(14f))
                drawText(text, topLeft = tl)
            }
        }
    }
}

private fun DrawScope.drawBody(m: SchematicMapping) {
    val r = SchematicMapping.RADIUS_M * m.scale
    val upright = m.orientation == RobotOrientation.UPRIGHT
    if (upright) {
        // POWERbot from above: brushed silver rim, glossy black top, raised plate and dust bin.
        drawCircle(Color(0xFFAEB3B8), radius = r, center = m.centre)
        drawCircle(Color(0xFF15171A), radius = r * 0.66f, center = m.centre)
        val plateTl = m.toScreen(com.spatialremoteassist.core.model.Vec3(0.085f, 0f, -0.07f))
        val plateBr = m.toScreen(com.spatialremoteassist.core.model.Vec3(-0.085f, 0f, 0.04f))
        drawRoundRect(Color(0xFF22262A), plateTl, Size(plateBr.x - plateTl.x, plateBr.y - plateTl.y), CornerRadius(12f))
        listOf(-0.04f, 0f, 0.04f).forEach { x ->
            drawCircle(Color(0xFFDDE1E5), radius = 0.011f * m.scale, center = m.toScreen(com.spatialremoteassist.core.model.Vec3(x, 0f, 0.085f)), style = Stroke(2f))
        }
    } else {
        drawCircle(Color(0xFF23282D), radius = r, center = m.centre)
    }
    drawCircle(Palette.Accent, radius = r + 10f, center = m.centre, style = Stroke(width = 3f))
}

private fun DrawScope.drawPart(part: RobotPart, m: SchematicMapping) {
    val c = m.toScreen(part.local)
    val s = m.scale
    val dark = Color(0xFF111417)
    when (part) {
        RobotPart.DUSTBIN -> drawRoundRect(Color(0xFF0C0D0F), Offset(c.x - 0.075f * s, c.y - 0.045f * s), Size(0.15f * s, 0.09f * s), CornerRadius(10f))
        RobotPart.NAV_CAMERA -> drawCircle(Color(0xFF3A4651), radius = 0.012f * s, center = c)
        RobotPart.MAIN_BRUSH -> drawRoundRect(Color(0xFF8A8F94), Offset(c.x - 0.12f * s, c.y - 0.025f * s), Size(0.24f * s, 0.05f * s), CornerRadius(8f))
        RobotPart.LEFT_WHEEL, RobotPart.RIGHT_WHEEL -> drawRoundRect(dark, Offset(c.x - 0.016f * s, c.y - 0.045f * s), Size(0.032f * s, 0.09f * s), CornerRadius(6f))
        RobotPart.CASTER_WHEEL -> drawCircle(dark, radius = 0.016f * s, center = c)
        RobotPart.CLIFF_SENSORS -> drawRoundRect(Color(0xFF3A4651), Offset(c.x - 0.03f * s, c.y - 0.008f * s), Size(0.06f * s, 0.016f * s), CornerRadius(4f))
        else -> Unit
    }
}
