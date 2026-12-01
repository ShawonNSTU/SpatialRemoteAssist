package com.spatialremoteassist.app.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.spatialremoteassist.app.R
import com.spatialremoteassist.core.diagnosis.PartStatus

object Palette {
    val Ground = Color(0xFF070B10)
    val Surface = Color(0xFF111821)
    val Card = Color(0x14FFFFFF)
    val CardStrong = Color(0x1FFFFFFF)
    val Line = Color(0x29FFFFFF)
    val Text = Color(0xFFF4F7FA)
    val Muted = Color(0xFF9AA6B2)
    val Faint = Color(0xFF6B7785)
    val Accent = Color(0xFF5EE0D3)
    val Blue = Color(0xFF4D8DFF)
    val OnAccent = Color(0xFF04211E)
    val Fault = Color(0xFFFF6B5E)
    val FaultSoft = Color(0xFFFF8A80)
    val FaultBg = Color(0x33FF6B5E)
    val Warn = Color(0xFFFFC46B)
    val Scrim = Color(0xC70A0F15)

    val AccentGradient = Brush.linearGradient(listOf(Accent, Blue))
    val FaultGradient = Brush.linearGradient(listOf(Color(0xFFFF7A59), Color(0xFFFF3D7F)))

    fun level(level: PartStatus.Level) = when (level) {
        PartStatus.Level.OK -> Accent
        PartStatus.Level.WARN -> Warn
        PartStatus.Level.FAULT -> Fault
    }
}

@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
private fun manrope(weight: Int) = Font(
    R.font.manrope, FontWeight(weight),
    variationSettings = FontVariation.Settings(FontVariation.weight(weight)),
)

/** Manrope (SIL Open Font License, see licenses/Manrope-OFL.txt). */
val Manrope = FontFamily(manrope(400), manrope(500), manrope(600), manrope(700), manrope(800))

private val AppTypography = Typography().let { t ->
    fun TextStyle.m() = copy(fontFamily = Manrope)
    Typography(
        displayLarge = t.displayLarge.m(), displayMedium = t.displayMedium.m(), displaySmall = t.displaySmall.m(),
        headlineLarge = t.headlineLarge.m(), headlineMedium = t.headlineMedium.m(), headlineSmall = t.headlineSmall.m(),
        titleLarge = t.titleLarge.m(), titleMedium = t.titleMedium.m(), titleSmall = t.titleSmall.m(),
        bodyLarge = t.bodyLarge.m(), bodyMedium = t.bodyMedium.m(), bodySmall = t.bodySmall.m(),
        labelLarge = t.labelLarge.m(), labelMedium = t.labelMedium.m(), labelSmall = t.labelSmall.m(),
    )
}

@Composable
fun AssistTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Palette.Accent,
            onPrimary = Palette.OnAccent,
            secondary = Palette.Blue,
            background = Palette.Ground,
            surface = Palette.Surface,
            surfaceContainerHigh = Palette.Surface,
            onSurface = Palette.Text,
            onSurfaceVariant = Palette.Muted,
            onBackground = Palette.Text,
            outline = Palette.Line,
            error = Palette.Fault,
            secondaryContainer = Color(0x335EE0D3),
            onSecondaryContainer = Palette.Text,
        ),
        typography = AppTypography,
        content = content,
    )
}

/** App background: near-black with soft teal and blue glows. */
@Composable
fun AppBackground(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    Box(
        modifier
            .fillMaxSize()
            .background(Palette.Ground)
            .drawBehind {
                drawCircle(
                    Brush.radialGradient(listOf(Color(0x3324D6C6), Color.Transparent), center = Offset(size.width * 0.1f, 0f), radius = size.width * 0.9f),
                    radius = size.width * 0.9f, center = Offset(size.width * 0.1f, 0f),
                )
                drawCircle(
                    Brush.radialGradient(listOf(Color(0x264D8DFF), Color.Transparent), center = Offset(size.width, size.height * 0.15f), radius = size.width * 0.8f),
                    radius = size.width * 0.8f, center = Offset(size.width, size.height * 0.15f),
                )
            },
        content = content,
    )
}

/** Frosted glass panel with a fine light edge. */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(24.dp),
    padding: Dp = 18.dp,
    strong: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier
            .clip(shape)
            .background(if (strong) Color(0xE6121A24) else Palette.Card)
            .border(1.dp, Brush.verticalGradient(listOf(Color(0x33FFFFFF), Color(0x0AFFFFFF))), shape)
            .padding(padding),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        content = content,
    )
}


@Composable
private fun pressedScale(interaction: MutableInteractionSource): Float {
    val pressed by interaction.collectIsPressedAsState()
    val s by animateFloatAsState(if (pressed) 0.96f else 1f, tween(120), label = "press")
    return s
}

/** Main call to action: gradient pill that shrinks a little when pressed. */
@Composable
fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    danger: Boolean = false,
) {
    val interaction = remember { MutableInteractionSource() }
    val scale = pressedScale(interaction)
    Row(
        modifier
            .scale(scale)
            .height(56.dp)
            .clip(RoundedCornerShape(28.dp))
            .background(if (!enabled) Brush.linearGradient(listOf(Color(0x33FFFFFF), Color(0x33FFFFFF))) else if (danger) Palette.FaultGradient else Palette.AccentGradient)
            .clickable(interaction, null, enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 22.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val fg = if (danger) Color.White else Palette.OnAccent
        icon?.let { Icon(it, contentDescription = null, tint = if (enabled) fg else Palette.Muted, modifier = Modifier.size(20.dp)) }
        if (icon != null) Box(Modifier.size(8.dp))
        Text(text, color = if (enabled) fg else Palette.Muted, fontWeight = FontWeight.ExtraBold, fontSize = 15.sp)
    }
}

/** Secondary action: glass pill. */
@Composable
fun SecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    val scale = pressedScale(interaction)
    Row(
        modifier
            .scale(scale)
            .height(50.dp)
            .clip(RoundedCornerShape(25.dp))
            .background(Palette.Card)
            .border(1.dp, Palette.Line, RoundedCornerShape(25.dp))
            .clickable(interaction, null, enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 18.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        icon?.let { Icon(it, contentDescription = null, tint = Palette.Accent, modifier = Modifier.size(18.dp)) }
        if (icon != null) Box(Modifier.size(8.dp))
        Text(text, color = if (enabled) Palette.Text else Palette.Faint, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
    }
}

/** Small status chip with a coloured dot; the dot pulses when [live]. */
@Composable
fun Pill(text: String, color: Color, background: Color = Palette.Scrim, modifier: Modifier = Modifier, live: Boolean = false) {
    Row(
        modifier
            .clip(RoundedCornerShape(50))
            .background(background)
            .border(1.dp, color.copy(alpha = 0.25f), RoundedCornerShape(50))
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        PulseDot(color, live)
        Text(text, color = Palette.Text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun PulseDot(color: Color, live: Boolean = true, size: Dp = 8.dp) {
    val t = rememberInfiniteTransition(label = "pulse")
    val halo by t.animateFloat(0f, 1f, infiniteRepeatable(tween(1400, easing = FastOutSlowInEasing), RepeatMode.Restart), label = "halo")
    Box(Modifier.size(size * 2), contentAlignment = Alignment.Center) {
        if (live) Canvas(Modifier.fillMaxSize()) {
            drawCircle(color.copy(alpha = (1f - halo) * 0.5f), radius = this.size.minDimension / 2 * (0.5f + halo * 0.5f))
        }
        Box(Modifier.size(size).clip(CircleShape).background(color))
    }
}

/** "LIVE" badge for calls. */
@Composable
fun LiveBadge(text: String = "LIVE", modifier: Modifier = Modifier) {
    Row(
        modifier.clip(RoundedCornerShape(50)).background(Palette.FaultGradient).padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        PulseDot(Color.White, size = 6.dp)
        Text(text, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.sp)
    }
}

@Composable
fun StatTile(label: String, value: String, modifier: Modifier = Modifier, valueColor: Color = Palette.Text, icon: ImageVector? = null) {
    Column(
        modifier.clip(RoundedCornerShape(18.dp)).background(Palette.Card).border(1.dp, Color(0x14FFFFFF), RoundedCornerShape(18.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            icon?.let { Icon(it, null, tint = Palette.Muted, modifier = Modifier.size(14.dp)) }
            Text(label, color = Palette.Muted, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        }
        Text(value, color = valueColor, fontSize = 17.sp, fontWeight = FontWeight.ExtraBold)
    }
}

@Composable
fun SectionCard(title: String, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    GlassCard(modifier) {
        Text(title.uppercase(), color = Palette.Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.4.sp)
        content()
    }
}

/** Labelled bar that fills smoothly. */
@Composable
fun MeterRow(label: String, value: String, fraction: Float, color: Color) {
    val f by animateFloatAsState(fraction.coerceIn(0f, 1f), tween(900, easing = FastOutSlowInEasing), label = "meter")
    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, color = Palette.Text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(value, color = color, fontSize = 14.sp, fontWeight = FontWeight.ExtraBold)
        }
        Box(Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)).background(Color(0x1AFFFFFF))) {
            Box(
                Modifier.fillMaxWidth(f).height(8.dp).clip(RoundedCornerShape(4.dp))
                    .background(Brush.horizontalGradient(listOf(color.copy(alpha = 0.55f), color))),
            )
        }
    }
}

/** Circular gauge that sweeps to [fraction] with a value in the middle. */
@Composable
fun RingGauge(fraction: Float, value: String, label: String, color: Color, modifier: Modifier = Modifier, size: Dp = 76.dp) {
    val f by animateFloatAsState(fraction.coerceIn(0f, 1f), tween(1100, easing = FastOutSlowInEasing), label = "ring")
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(size), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                val w = 7.dp.toPx()
                val inset = w / 2
                val arcSize = androidx.compose.ui.geometry.Size(this.size.width - w, this.size.height - w)
                drawArc(Color(0x1AFFFFFF), 135f, 270f, false, Offset(inset, inset), arcSize, style = Stroke(w, cap = StrokeCap.Round))
                drawArc(
                    Brush.sweepGradient(listOf(color.copy(alpha = 0.5f), color, color.copy(alpha = 0.5f))),
                    135f, 270f * f, false, Offset(inset, inset), arcSize, style = Stroke(w, cap = StrokeCap.Round),
                )
            }
            Text(value, color = Palette.Text, fontSize = 16.sp, fontWeight = FontWeight.ExtraBold)
        }
        Text(label, color = Palette.Muted, fontSize = 12.sp, fontWeight = FontWeight.Medium)
    }
}

/** Big tappable tile with an icon, used for quick actions. */
@Composable
fun ActionTile(title: String, subtitle: String, icon: ImageVector, onClick: () -> Unit, modifier: Modifier = Modifier, accent: Color = Palette.Accent) {
    val interaction = remember { MutableInteractionSource() }
    val scale = pressedScale(interaction)
    Column(
        modifier
            .scale(scale)
            .clip(RoundedCornerShape(22.dp))
            .background(Palette.Card)
            .border(1.dp, Brush.verticalGradient(listOf(Color(0x33FFFFFF), Color(0x0AFFFFFF))), RoundedCornerShape(22.dp))
            .clickable(interaction, null, role = Role.Button, onClick = onClick)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            Modifier.size(40.dp).clip(RoundedCornerShape(13.dp)).background(accent.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, null, tint = accent, modifier = Modifier.size(22.dp)) }
        Text(title, color = Palette.Text, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        Text(subtitle, color = Palette.Muted, fontSize = 12.sp, lineHeight = 16.sp)
    }
}

/** Round glass icon button, for use over the camera. */
@Composable
fun GlassIconButton(icon: ImageVector, description: String, onClick: () -> Unit, modifier: Modifier = Modifier, tint: Color = Palette.Text) {
    Box(
        modifier
            .size(44.dp)
            .clip(CircleShape)
            .background(Palette.Scrim)
            .border(1.dp, Palette.Line, CircleShape)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, contentDescription = description, tint = tint, modifier = Modifier.size(20.dp)) }
}

/** Gradient headline text. */
@Composable
fun GradientTitle(text: String, size: Int = 28) {
    Text(
        text,
        style = TextStyle(brush = Palette.AccentGradient, fontSize = size.sp, fontWeight = FontWeight.ExtraBold, fontFamily = Manrope, letterSpacing = (-0.5).sp),
    )
}
