package com.spatialremoteassist.app.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.spatialremoteassist.core.model.MapPoint
import com.spatialremoteassist.core.model.RobotPart
import com.spatialremoteassist.core.replay.SpotAdvice
import com.spatialremoteassist.core.replay.StuckSpot
import com.spatialremoteassist.core.smartthings.RobotCommand
import kotlin.math.max
import kotlin.math.min

@Composable
fun ReplayScreen(vm: AssistViewModel, onBack: () -> Unit) {
    val snapshot by vm.snapshot.collectAsState()
    val spots by vm.stuckSpots.collectAsState()
    val sound by vm.sound.collectAsState()
    val lastResult by vm.lastResult.collectAsState()
    val wide = LocalConfiguration.current.screenWidthDp >= 840
    val context = LocalContext.current
    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) vm.runSoundCheck() }

    val map: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Palette.Text) }
                Column {
                    Text("Stuck-spot replay", color = Palette.Text, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Text("Recent runs · where the robot got stuck and why", color = Palette.Muted, fontSize = 13.sp)
                }
            }
            Box(Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(24.dp)).background(Color(0xFF6A5644))) {
                FloorMap(snapshot?.path.orEmpty(), spots, Modifier.fillMaxSize().padding(16.dp))
            }
        }
    }

    val side: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            lastResult?.let {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(it, color = Palette.Warn, fontSize = 13.sp, modifier = Modifier.weight(1f))
                    TextButton(onClick = vm::clearLastResult) { Text("OK") }
                }
            }
            SectionCard("Part health") {
                val s = snapshot
                listOf(RobotPart.MAIN_BRUSH, RobotPart.FILTER, RobotPart.CLIFF_SENSORS).forEach { part ->
                    val pct = s?.wearOf(part) ?: return@forEach
                    val color = when { pct < 15 -> Palette.Fault; pct < 30 -> Palette.Warn; else -> Palette.Accent }
                    MeterRow(part.displayName, if (pct < 15) "Replace · $pct%" else "$pct%", pct / 100f, color)
                }
                s?.let { MeterRow("Battery health", "${it.batteryHealthPercent}%", it.batteryHealthPercent / 100f, if (it.batteryHealthPercent < 80) Palette.Warn else Palette.Accent) }
            }
            SectionCard("Sound check") {
                when (val st = sound) {
                    is SoundCheckUi.Done -> {
                        Envelope(st.result.envelope, st.result.verdict.name == "GRINDING")
                        Text(st.result.verdict.description, color = Palette.Muted, fontSize = 13.sp)
                    }
                    SoundCheckUi.Recording -> Text("Listening to the robot…", color = Palette.Muted, fontSize = 13.sp)
                    is SoundCheckUi.Failed -> Text(st.message, color = Palette.FaultSoft, fontSize = 13.sp)
                    SoundCheckUi.Idle -> Text("Hold the phone near the robot while it spins its brush.", color = Palette.Muted, fontSize = 13.sp)
                }
                SecondaryButton("Run sound check", {
                    val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                    if (vm.soundNeedsMic && !granted) micLauncher.launch(Manifest.permission.RECORD_AUDIO) else vm.runSoundCheck()
                }, Modifier.fillMaxWidth(), enabled = sound != SoundCheckUi.Recording)
            }
            SectionCard("Fixes") {
                spots.take(3).forEach { spot ->
                    Text("${spot.count}× · ${spot.advice.text}", color = if (spot.severe) Palette.FaultSoft else Palette.Text, fontSize = 14.sp)
                }
                val zoneSpots = spots.filter { it.advice == SpotAdvice.NO_GO_ZONE || it.advice == SpotAdvice.TIDY_CABLE }
                if (zoneSpots.isNotEmpty()) PrimaryButton("Add ${zoneSpots.size} no-go zone${if (zoneSpots.size > 1) "s" else ""}", {
                    zoneSpots.forEach { vm.command(RobotCommand.AddNoGoZone(it.x, it.y, 0.4f), "No-go zones added to the robot's map") }
                }, Modifier.fillMaxWidth())
                if ((snapshot?.wearOf(RobotPart.MAIN_BRUSH) ?: 100) < 15) {
                    SecondaryButton("Order main brush", {
                        vm.showMessage("Parts ordering isn't connected in this POC")
                    }, Modifier.fillMaxWidth())
                }
            }
        }
    }

    if (wide) {
        Row(Modifier.fillMaxSize().padding(20.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            map(Modifier.weight(1f).fillMaxHeight())
            side(Modifier.width(360.dp).fillMaxHeight())
        }
    } else {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            map(Modifier.fillMaxWidth().height(420.dp))
            side(Modifier.fillMaxWidth().height(900.dp))
        }
    }
}

@Composable
private fun Envelope(values: List<Float>, grinding: Boolean) {
    Canvas(Modifier.fillMaxWidth().height(48.dp)) {
        val gap = 6f
        val w = (size.width - gap * (values.size - 1)) / values.size
        values.forEachIndexed { i, v ->
            val h = max(4f, v * size.height)
            val loud = grinding && v > 0.7f
            drawRect(if (loud) Palette.Fault else Palette.Accent, Offset(i * (w + gap), size.height - h), androidx.compose.ui.geometry.Size(w, h))
        }
    }
}

@Composable
private fun FloorMap(path: List<MapPoint>, spots: List<StuckSpot>, modifier: Modifier) {
    val measurer = rememberTextMeasurer()
    Canvas(modifier.semantics { contentDescription = "Floor map with ${spots.size} stuck spots" }) {
        val xs = path.map { it.x } + spots.map { it.x }
        val ys = path.map { it.y } + spots.map { it.y }
        if (xs.isEmpty()) return@Canvas
        val minX = xs.min() - 0.4f; val maxX = xs.max() + 0.4f
        val minY = ys.min() - 0.4f; val maxY = ys.max() + 0.4f
        val scale = min(size.width / (maxX - minX), size.height / (maxY - minY))
        fun at(x: Float, y: Float) = Offset((x - minX) * scale, (y - minY) * scale)

        drawRect(Color(0x33FFFFFF), at(minX + 0.2f, minY + 0.2f), androidx.compose.ui.geometry.Size((maxX - minX - 0.4f) * scale, (maxY - minY - 0.4f) * scale), style = Stroke(3f))
        if (path.size > 1) {
            val p = Path().apply {
                moveTo(at(path[0].x, path[0].y).x, at(path[0].x, path[0].y).y)
                path.drop(1).forEach { val o = at(it.x, it.y); lineTo(o.x, o.y) }
            }
            drawPath(p, Palette.Accent, style = Stroke(width = 4f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 14f))))
        }
        spots.forEach { s ->
            val c = at(s.x, s.y)
            val color = if (s.severe) Palette.Fault else Palette.Warn
            drawCircle(color.copy(alpha = 0.3f), radius = 26f + 4f * s.count, center = c)
            drawCircle(color, radius = 26f + 4f * s.count, center = c, style = Stroke(5f))
            val title = measurer.measure("${s.cause.name.lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() }} · ${s.count}×",
                TextStyle(color = color, fontSize = 13.sp, fontWeight = FontWeight.Bold))
            val body = measurer.measure(s.advice.text, TextStyle(color = Palette.Text, fontSize = 12.sp))
            val boxW = max(title.size.width, body.size.width) + 24f
            val boxH = title.size.height + body.size.height + 20f
            val tl = Offset((c.x + 36f).coerceAtMost(size.width - boxW), (c.y - boxH / 2).coerceIn(0f, size.height - boxH))
            drawRoundRect(Palette.Scrim, tl, androidx.compose.ui.geometry.Size(boxW, boxH), androidx.compose.ui.geometry.CornerRadius(18f))
            drawText(title, topLeft = tl + Offset(12f, 10f))
            drawText(body, topLeft = tl + Offset(12f, 10f + title.size.height))
        }
    }
}
