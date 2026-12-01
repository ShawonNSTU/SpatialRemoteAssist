package com.spatialremoteassist.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.spatialremoteassist.app.net.Connection
import com.spatialremoteassist.core.guide.FixStatus
import com.spatialremoteassist.core.guide.RepairProcedures
import com.spatialremoteassist.core.guide.RobotOrientation
import com.spatialremoteassist.core.model.RobotPart
import com.spatialremoteassist.core.session.ExpertAction
import com.spatialremoteassist.core.session.Role

/**
 * Large-screen view of a live session. The expert uses it to see the robot's data,
 * mark spots on the robot and run checks; the owner's tablet uses it as the guide screen
 * next to the phone that holds the AR camera.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun SessionDashboardScreen(vm: AssistViewModel, onBack: () -> Unit) {
    val session by vm.session.collectAsState()
    val role by vm.role.collectAsState()
    val snapshot by vm.snapshot.collectAsState()
    val diagnosis by vm.diagnosis.collectAsState()
    val lastResult by vm.lastResult.collectAsState()
    val error by vm.error.collectAsState()
    val wide = LocalConfiguration.current.screenWidthDp >= 840
    var markLabel by remember { mutableStateOf("Check here") }
    var showRobotView by remember { mutableStateOf(false) }
    val call by vm.call.collectAsState()

    val s = session
    val state = s?.state
    val orientation = state?.robotOrientation ?: RobotOrientation.UPRIGHT
    val isExpert = role == Role.EXPERT

    val left: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Leave session", tint = Palette.Text) }
                val connected = s?.connection == Connection.CONNECTED
                Pill(if (connected) "Live · ${s?.code}" else "Connecting · ${s?.code ?: "…"}", if (connected) Palette.Fault else Palette.Warn, Palette.FaultBg)
                Text(
                    if (isExpert) "Remote session with the owner" else "Guide screen",
                    color = Palette.Text, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f),
                )
            }
            error?.let { Text(it, color = Palette.FaultSoft, fontSize = 13.sp) }
            val liveCall = call
            Box(Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(24.dp)).background(Color(0xFF2B3138))) {
                if (liveCall != null && !showRobotView) {
                    LiveVideoPanel(liveCall, onTap = { u, v -> vm.requestMark(u, v, markLabel) }, modifier = Modifier.fillMaxSize())
                } else RobotSchematic(
                    orientation = orientation,
                    parts = diagnosis?.parts.orEmpty(),
                    annotations = state?.annotations.orEmpty(),
                    modifier = Modifier.fillMaxSize().padding(24.dp),
                    onTap = { point, part -> vm.annotate(point, part, markLabel) },
                )
                if (liveCall != null) {
                    TextButton(
                        onClick = { showRobotView = !showRobotView },
                        modifier = Modifier.align(Alignment.TopEnd).padding(8.dp),
                    ) { Text(if (showRobotView) "Show live video" else "Show robot view") }
                }
                if (liveCall == null || showRobotView) Column(Modifier.align(Alignment.TopStart).padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Pill(
                        if (orientation == RobotOrientation.UPRIGHT) "Robot upright · top view" else "Robot turned over · underside view",
                        Palette.Accent,
                    )
                    Text("Tap the robot to mark a spot on the owner's AR view", color = Palette.Muted, fontSize = 12.sp)
                }
                Row(
                    Modifier.align(Alignment.BottomStart).padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    listOf("Check here", "Hair here", "Press here").forEach { label ->
                        FilterChip(selected = markLabel == label, onClick = { markLabel = label }, label = { Text(label) })
                    }
                    TextButton(onClick = vm::clearAnnotations) { Text("Clear marks") }
                }
            }
        }
    }

    val right: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            lastResult?.let {
                Row(Modifier.clip(RoundedCornerShape(14.dp)).background(Palette.Card).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(it, color = Palette.Warn, fontSize = 13.sp, modifier = Modifier.weight(1f))
                    TextButton(onClick = vm::clearLastResult) { Text("OK") }
                }
            }
            SectionCard("Live device data") {
                val t = snapshot
                if (t == null) Text("Waiting for the owner's robot…", color = Palette.Muted, fontSize = 14.sp)
                else {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StatTile("Error", t.error.code.ifBlank { "None" },
                            Modifier.weight(1f), if (t.error.code.isBlank()) Palette.Text else Palette.FaultSoft)
                        StatTile("Brush current", "%.1f× norm".format(t.brushCurrentRatio), Modifier.weight(1f))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StatTile("Suction", "${t.suctionPercent}%", Modifier.weight(1f))
                        StatTile("Battery health", "${t.batteryHealthPercent}%", Modifier.weight(1f))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StatTile("Firmware", if (t.firmwareUpdateAvailable) "Update ready" else t.firmwareVersion, Modifier.weight(1f),
                            if (t.firmwareUpdateAvailable) Palette.Warn else Palette.Text)
                        StatTile("State", stateText(t.state), Modifier.weight(1f))
                    }
                }
            }
            SectionCard("AI likely causes") {
                val causes = diagnosis?.causes.orEmpty().take(3)
                if (causes.isEmpty()) Text("No likely faults", color = Palette.Muted, fontSize = 14.sp)
                causes.forEachIndexed { i, c ->
                    val color = when { i == 0 && c.probability >= 0.5f -> Palette.Fault; c.probability >= 0.3f -> Palette.Warn; else -> Palette.Muted }
                    MeterRow(c.cause.title, "${c.percent}%", c.probability, color)
                }
            }
            state?.step?.let { step ->
                val procedure = RepairProcedures.byId(step.procedureId)
                SectionCard("Owner's progress") {
                    if (procedure != null) {
                        val current = procedure.steps.getOrNull(step.stepIndex)
                        Text("${procedure.title} · step ${step.stepIndex + 1} of ${procedure.steps.size}", color = Palette.Muted, fontSize = 13.sp)
                        Text(if (step.status == FixStatus.DONE) "Fixed" else current?.title.orEmpty(), color = Palette.Text, fontSize = if (isExpert) 16.sp else 22.sp, fontWeight = FontWeight.Bold)
                        if (!isExpert && current != null && step.status != FixStatus.DONE) Text(current.instruction, color = Palette.Muted, fontSize = 16.sp, lineHeight = 24.sp)
                        if (step.status == FixStatus.NEEDS_HELP || step.status == FixStatus.RETRY) Text("The robot's check failed", color = Palette.FaultSoft, fontSize = 13.sp)
                    }
                }
            }
            if (isExpert) SectionCard("Expert actions") {
                val part = diagnosis?.primary?.cause?.part ?: RobotPart.MAIN_BRUSH
                PrimaryButton("Run ${part.displayName.lowercase()} self-test", { vm.expertRequest(ExpertAction.RUN_SELF_TEST, part) }, Modifier.fillMaxWidth())
                SecondaryButton("Push firmware update", { vm.expertRequest(ExpertAction.INSTALL_FIRMWARE) }, Modifier.fillMaxWidth(),
                    enabled = snapshot?.firmwareUpdateAvailable == true)
                SecondaryButton("Clear error on robot", { vm.expertRequest(ExpertAction.CLEAR_ERROR) }, Modifier.fillMaxWidth())
                SecondaryButton("Send replacement part offer", { vm.expertRequest(ExpertAction.OFFER_REPLACEMENT_PART, part) }, Modifier.fillMaxWidth())
            }
            SectionCard("Participants & chat") {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    state?.participants.orEmpty().forEach { p -> Pill(p.role.displayName, Palette.Accent, Palette.Card) }
                }
                state?.chat.orEmpty().takeLast(5).forEach { line ->
                    val who = state?.participant(line.from)?.role?.displayName ?: "Someone"
                    Text("$who: ${line.text}", color = Palette.Text, fontSize = 14.sp)
                }
                var text by remember { mutableStateOf("") }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(text, { text = it.take(200) }, Modifier.weight(1f), placeholder = { Text("Message") }, singleLine = true)
                    TextButton(onClick = { vm.chat(text); text = "" }, enabled = text.isNotBlank()) { Text("Send") }
                }
            }
        }
    }

    if (wide) {
        Row(Modifier.fillMaxSize().padding(20.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            left(Modifier.weight(1f).fillMaxHeight())
            right(Modifier.width(360.dp).fillMaxHeight())
        }
    } else {
        Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            left(Modifier.fillMaxWidth().height(460.dp))
            right(Modifier.fillMaxWidth().weight(1f))
        }
    }
}
