package com.spatialremoteassist.app.ui

import androidx.compose.foundation.background
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Place
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.graphics.toArgb
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.size
import com.spatialremoteassist.core.session.SketchKind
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
    var tool by remember { mutableStateOf(DrawTool.CIRCLE) }
    var penColor by remember { mutableStateOf(PenColors.first()) }
    val call by vm.call.collectAsState()
    val sessionStart = remember(session?.code) { System.currentTimeMillis() }
    var tick by remember { mutableStateOf(0) }
    LaunchedEffect(session?.code) { while (true) { kotlinx.coroutines.delay(1000); tick++ } }
    @Suppress("UNUSED_EXPRESSION") tick

    val s = session
    val state = s?.state
    val orientation = state?.robotOrientation ?: RobotOrientation.UPRIGHT
    val isExpert = role == Role.EXPERT

    val left: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                GlassIconButton(Icons.AutoMirrored.Filled.ArrowBack, "Leave session", onBack)
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            if (isExpert) "Remote session" else "Guide screen",
                            color = Palette.Text, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold,
                        )
                        val connected = s?.connection == Connection.CONNECTED
                        if (connected) LiveBadge("LIVE · ${elapsed(sessionStart)}") else Pill("Connecting", Palette.Warn)
                    }
                    val tech = state?.participants?.firstOrNull { it.role == Role.OWNER_PHONE }
                    Text(
                        listOfNotNull("Code ${s?.code ?: "…"}", tech?.let { "with the technician" }, snapshot?.room).joinToString(" · "),
                        color = Palette.Muted, fontSize = 13.sp,
                    )
                }
            }
            error?.let { Text(it, color = Palette.FaultSoft, fontSize = 13.sp) }
            val liveCall = call
            Box(
                Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(28.dp)).background(Color(0xFF0B1015))
                    .border(1.dp, Palette.Line, RoundedCornerShape(28.dp)),
            ) {
                val videoGeneration by vm.videoGeneration.collectAsState()
                if (liveCall != null && !showRobotView) androidx.compose.runtime.key(liveCall, videoGeneration) {
                    LiveVideoPanel(
                        liveCall, tool, penColor,
                        onTag = { u, v -> vm.requestMark(u, v, markLabel) },
                        onSketch = { t, pts ->
                            val kind = when (t) {
                                DrawTool.CIRCLE -> SketchKind.CIRCLE
                                DrawTool.ARROW -> SketchKind.ARROW
                                else -> SketchKind.FREEHAND
                            }
                            vm.requestSketch(kind, pts, penColor.toArgb().toLong() and 0xFFFFFFFFL)
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                } else RobotSchematic(
                    orientation = orientation,
                    parts = diagnosis?.parts.orEmpty(),
                    annotations = state?.annotations.orEmpty(),
                    modifier = Modifier.fillMaxSize().padding(24.dp),
                    onTap = { point, part -> vm.annotate(point, part, markLabel) },
                )
                if (liveCall != null) {
                    Box(
                        Modifier.align(Alignment.TopEnd).padding(10.dp).clip(RoundedCornerShape(50)).background(Palette.Scrim)
                            .border(1.dp, Palette.Line, RoundedCornerShape(50))
                            .clickable { showRobotView = !showRobotView }.padding(horizontal = 14.dp, vertical = 8.dp),
                    ) { Text(if (showRobotView) "Live video" else "Robot view", color = Palette.Text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
                    if (!showRobotView) DrawToolbar(
                        tool = tool, onTool = { tool = it },
                        color = penColor, onColor = { penColor = it },
                        markLabel = markLabel, onMarkLabel = { markLabel = it },
                        onUndo = vm::undoSketch, onClear = vm::clearAnnotations,
                        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 14.dp),
                    )
                }
                if (liveCall == null || showRobotView) Column(Modifier.align(Alignment.TopStart).padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Pill(
                        if (orientation == RobotOrientation.UPRIGHT) "Robot upright · top view" else "Robot turned over · underside view",
                        Palette.Accent,
                    )
                    Text("Tap the robot to mark a spot on the technician's AR view", color = Palette.Muted, fontSize = 12.sp)
                }
                if (liveCall == null || showRobotView) Row(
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
                if (t == null) Text("Waiting for the technician's robot…", color = Palette.Muted, fontSize = 14.sp)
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
            state?.step?.takeIf { state.guidance.procedureId == null }?.let { step ->
                val procedure = RepairProcedures.byId(step.procedureId)
                SectionCard("Technician's progress") {
                    if (procedure != null) {
                        val current = procedure.steps.getOrNull(step.stepIndex)
                        Text("${procedure.title} · step ${step.stepIndex + 1} of ${procedure.steps.size}", color = Palette.Muted, fontSize = 13.sp)
                        Text(if (step.status == FixStatus.DONE) "Fixed" else current?.title.orEmpty(), color = Palette.Text, fontSize = if (isExpert) 16.sp else 22.sp, fontWeight = FontWeight.Bold)
                        if (!isExpert && current != null && step.status != FixStatus.DONE) Text(current.instruction, color = Palette.Muted, fontSize = 16.sp, lineHeight = 24.sp)
                        if (isExpert && current != null && step.status != FixStatus.DONE && current.motions.isNotEmpty()) {
                            Text("AR shows: " + current.motions.joinToString(" → ") { it.label }, color = Palette.Accent, fontSize = 13.sp)
                        }
                        if (step.status == FixStatus.NEEDS_HELP || step.status == FixStatus.RETRY) Text("The robot's check failed", color = Palette.FaultSoft, fontSize = 13.sp)
                    }
                }
            }
            if (isExpert) SectionCard("Guide the technician") { ExpertGuidePanel(vm, state, diagnosis) }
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

val PenColors = listOf(Color(0xFFFF4D4D), Color(0xFFFFC46B), Color(0xFF5EE0D3))

/** Floating glass toolbar over the live video: drawing tools, colours, undo and clear. */
@Composable
private fun DrawToolbar(
    tool: DrawTool, onTool: (DrawTool) -> Unit,
    color: Color, onColor: (Color) -> Unit,
    markLabel: String, onMarkLabel: (String) -> Unit,
    onUndo: () -> Unit, onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (tool == DrawTool.TAG) Row(
            Modifier.clip(RoundedCornerShape(50)).background(Palette.Scrim).border(1.dp, Palette.Line, RoundedCornerShape(50)).padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            listOf("Check here", "Hair here", "Remove this").forEach { label ->
                val sel = markLabel == label
                Box(
                    Modifier.clip(RoundedCornerShape(50)).background(if (sel) Palette.AccentGradient else Brush.linearGradient(listOf(Color.Transparent, Color.Transparent)))
                        .clickable { onMarkLabel(label) }.padding(horizontal = 12.dp, vertical = 7.dp),
                ) { Text(label, color = if (sel) Palette.OnAccent else Palette.Text, fontSize = 12.sp, fontWeight = FontWeight.Bold) }
            }
        }
        Row(
            Modifier.clip(RoundedCornerShape(50)).background(Color(0xE60A0F15)).border(1.dp, Palette.Line, RoundedCornerShape(50))
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            DrawTool.entries.forEach { t ->
                val sel = tool == t
                val icon = when (t) {
                    DrawTool.TAG -> Icons.Filled.Place
                    DrawTool.CIRCLE -> AppIcons.Circle
                    DrawTool.ARROW -> Icons.AutoMirrored.Filled.ArrowForward
                    DrawTool.PEN -> AppIcons.Pen
                }
                Box(
                    Modifier.size(44.dp).clip(CircleShape)
                        .background(if (sel) Palette.AccentGradient else Brush.linearGradient(listOf(Color.Transparent, Color.Transparent)))
                        .clickable { onTool(t) },
                    contentAlignment = Alignment.Center,
                ) { Icon(icon, contentDescription = t.label, tint = if (sel) Palette.OnAccent else Palette.Text, modifier = Modifier.size(22.dp)) }
            }
            Box(Modifier.size(1.dp, 28.dp).background(Palette.Line))
            PenColors.forEach { c ->
                Box(
                    Modifier.size(36.dp).clip(CircleShape).clickable { onColor(c) },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier.size(if (c == color) 24.dp else 18.dp).clip(CircleShape).background(c)
                            .then(if (c == color) Modifier.border(2.dp, Color.White, CircleShape) else Modifier),
                    )
                }
            }
            Box(Modifier.size(1.dp, 28.dp).background(Palette.Line))
            Box(Modifier.size(44.dp).clip(CircleShape).clickable(onClick = onUndo), contentAlignment = Alignment.Center) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Undo", tint = Palette.Text, modifier = Modifier.size(20.dp))
            }
            Box(Modifier.size(44.dp).clip(CircleShape).clickable(onClick = onClear), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Delete, contentDescription = "Clear", tint = Palette.FaultSoft, modifier = Modifier.size(20.dp))
            }
        }
    }
}

private fun elapsed(start: Long): String {
    val s = ((System.currentTimeMillis() - start) / 1000).coerceAtLeast(0)
    return "%d:%02d".format(s / 60, s % 60)
}

/**
 * The expert leads the repair: picks the procedure, sends one step at a time, sees the technician
 * accept and finish it (with the AR showing them how), confirms it, and sends the next.
 */
@Composable
private fun ExpertGuidePanel(vm: AssistViewModel, state: com.spatialremoteassist.core.session.SessionState?, diagnosis: com.spatialremoteassist.core.diagnosis.Diagnosis?) {
    val g = state?.guidance ?: com.spatialremoteassist.core.session.GuidanceState()
    val sending by vm.guideSending.collectAsState()
    val noResponse by vm.guideNoResponse.collectAsState()
    val techOnline = state?.participants?.any { it.role == Role.OWNER_PHONE } == true
    if (!techOnline) Text("Technician offline: waiting for them to reconnect.", color = Palette.FaultSoft, fontSize = 13.sp)
    val procedure = g.procedureId?.let { RepairProcedures.byId(it) }
    if (procedure == null || !g.active) {
        // Choose what to guide: the diagnosis's repair, and one per part marked on the video.
        val options = buildList {
            diagnosis?.primary?.cause?.procedureId?.let { add(it to null) }
            state?.annotations.orEmpty().mapNotNull { a -> a.part?.let { p -> RepairProcedures.forPart(p)?.let { it.id to p } } }.forEach { add(it) }
        }.distinctBy { it.first }
        if (g.status == com.spatialremoteassist.core.session.GuideStatus.STOPPED) Text("Guidance stopped.", color = Palette.Muted, fontSize = 13.sp)
        if (options.isEmpty()) Text("Tap a part on the video to mark it, then send the steps.", color = Palette.Muted, fontSize = 13.sp)
        options.forEach { (id, part) ->
            val p = RepairProcedures.byId(id) ?: return@forEach
            PrimaryButton("Start: ${p.title}" + (part?.let { " (${it.displayName})" } ?: "") + " · ${p.steps.size} steps",
                { vm.pushStep(id, 0) }, Modifier.fillMaxWidth(), enabled = techOnline && !sending)
        }
    } else {
        val step = procedure.steps.getOrNull(g.stepIndex)
        Text("${procedure.title} · step ${g.stepIndex + 1} of ${procedure.steps.size}", color = Palette.Muted, fontSize = 13.sp)
        procedure.steps.forEachIndexed { i, st ->
            val (glyph, color) = when {
                i == g.stepIndex -> "●" to Palette.Warn
                i in g.confirmedSteps -> "✓" to Palette.Accent
                else -> "○" to Palette.Faint
            }
            Text("$glyph  ${i + 1}. ${st.title}", color = if (i == g.stepIndex) Palette.Text else color, fontSize = 13.sp,
                fontWeight = if (i == g.stepIndex) FontWeight.Bold else FontWeight.Normal)
        }
        val S = g.status
        val statusText = when (S) {
            com.spatialremoteassist.core.session.GuideStatus.PUSHED -> "Sent. Waiting for the technician to accept…"
            com.spatialremoteassist.core.session.GuideStatus.DECLINED -> "The technician declined this step."
            com.spatialremoteassist.core.session.GuideStatus.IN_PROGRESS -> "The technician is doing it" + (step?.motions?.takeIf { it.isNotEmpty() }?.let { " · AR shows: " + it.joinToString(" → ") { m -> m.label } } ?: "")
            com.spatialremoteassist.core.session.GuideStatus.DONE -> "The technician says it's done. Check the video and confirm."
            com.spatialremoteassist.core.session.GuideStatus.NEEDS_HELP -> "The technician needs help with this step."
            com.spatialremoteassist.core.session.GuideStatus.CHECKING -> "The robot is checking the fix…"
            com.spatialremoteassist.core.session.GuideStatus.CHECK_FAILED -> "The robot's check failed" + (g.detail?.let { ": $it" } ?: "")
            com.spatialremoteassist.core.session.GuideStatus.CONFIRMED -> "Step confirmed ✓"
            else -> ""
        }
        Text(statusText, color = when (S) {
            com.spatialremoteassist.core.session.GuideStatus.NEEDS_HELP, com.spatialremoteassist.core.session.GuideStatus.CHECK_FAILED,
            com.spatialremoteassist.core.session.GuideStatus.DECLINED -> Palette.FaultSoft
            com.spatialremoteassist.core.session.GuideStatus.CONFIRMED -> Palette.Accent
            else -> Palette.Text
        }, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        val enabled = techOnline && !sending
        when (S) {
            com.spatialremoteassist.core.session.GuideStatus.DONE ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    SecondaryButton("Repeat step", vm::repeatStep, Modifier.weight(1f), enabled = enabled)
                    PrimaryButton("Confirm step", vm::confirmStep, Modifier.weight(1.4f), enabled = enabled)
                }
            com.spatialremoteassist.core.session.GuideStatus.NEEDS_HELP, com.spatialremoteassist.core.session.GuideStatus.CHECK_FAILED ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    SecondaryButton("Repeat step", vm::repeatStep, Modifier.weight(1f), enabled = enabled)
                    SecondaryButton("Confirm anyway", vm::confirmStep, Modifier.weight(1f), enabled = enabled)
                }
            com.spatialremoteassist.core.session.GuideStatus.DECLINED ->
                PrimaryButton("Send again", vm::repeatStep, Modifier.fillMaxWidth(), enabled = enabled)
            com.spatialremoteassist.core.session.GuideStatus.CONFIRMED -> {
                val next = procedure.steps.getOrNull(g.stepIndex + 1)
                if (next != null) PrimaryButton("Send next step: ${next.title}", vm::pushNextStep, Modifier.fillMaxWidth(), enabled = enabled)
                else {
                    Text("All steps done ✓", color = Palette.Accent, fontSize = 15.sp, fontWeight = FontWeight.ExtraBold)
                    PrimaryButton("Finish", vm::stopGuidance, Modifier.fillMaxWidth(), enabled = enabled)
                }
            }
            else -> Unit
        }
        if (S != com.spatialremoteassist.core.session.GuideStatus.CONFIRMED || procedure.steps.getOrNull(g.stepIndex + 1) != null)
            SecondaryButton("Stop guidance", vm::stopGuidance, Modifier.fillMaxWidth(), enabled = !sending)
    }
    if (sending) Text("Sending…", color = Palette.Faint, fontSize = 12.sp)
    if (noResponse) Text("No answer from the technician's phone yet. Check the connection, then try again.", color = Palette.FaultSoft, fontSize = 12.sp)
}
