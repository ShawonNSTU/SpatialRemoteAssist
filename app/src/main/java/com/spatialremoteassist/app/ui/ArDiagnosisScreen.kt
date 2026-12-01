package com.spatialremoteassist.app.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.spatialremoteassist.app.DeviceMode
import com.spatialremoteassist.app.ar.ArAvailability
import com.spatialremoteassist.app.ar.ArRenderer
import com.spatialremoteassist.app.ar.ArSurface
import com.spatialremoteassist.app.ar.OverlayFrame
import com.spatialremoteassist.app.ar.TrackingUi
import com.spatialremoteassist.app.ar.displayRotation
import com.spatialremoteassist.app.ar.rememberArSession
import com.spatialremoteassist.core.diagnosis.Diagnosis
import com.spatialremoteassist.core.diagnosis.PartStatus
import com.spatialremoteassist.core.guide.ArCue
import com.spatialremoteassist.core.guide.FixStatus
import com.spatialremoteassist.core.guide.GuidedFixState
import com.spatialremoteassist.core.guide.RobotOrientation
import com.spatialremoteassist.core.guide.Verification
import com.spatialremoteassist.core.model.RobotError
import com.spatialremoteassist.core.model.RobotPart
import com.spatialremoteassist.core.session.Annotation
import com.spatialremoteassist.core.session.OverlayLabel
import com.spatialremoteassist.core.session.OverlayPacket
import kotlin.math.roundToInt

@Composable
fun ArDiagnosisScreen(vm: AssistViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val snapshot by vm.snapshot.collectAsState()
    val diagnosis by vm.diagnosis.collectAsState()
    val fix by vm.fix.collectAsState()
    val orientation by vm.orientation.collectAsState()
    val session by vm.session.collectAsState()
    val lastResult by vm.lastResult.collectAsState()

    var cameraGranted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { cameraGranted = it }
    LaunchedEffect(Unit) { if (!cameraGranted) launcher.launch(Manifest.permission.CAMERA) }

    val ar = rememberArSession(cameraGranted)
    val renderer = remember(ar) {
        (ar as? ArAvailability.Ready)?.let { ArRenderer(it.session, vm.deviceMode == DeviceMode.VIRTUAL) { displayRotation(context) } }
    }

    val parts = diagnosis?.parts.orEmpty()
    val annotations = session?.state?.annotations.orEmpty()
    LaunchedEffect(renderer, orientation, parts, annotations, fix?.step) {
        renderer ?: return@LaunchedEffect
        renderer.targetOrientation = orientation
        val focus = fix?.step?.part
        renderer.faultParts = if (focus != null) setOf(focus) else parts.filter { it.level == PartStatus.Level.FAULT }.map { it.part }.toSet()
        renderer.warnParts = if (focus != null) emptySet() else parts.filter { it.level == PartStatus.Level.WARN }.map { it.part }.toSet()
        renderer.marks = annotations.associate { it.id to it.point }
    }
    val sketches = session?.state?.sketches.orEmpty()
    val driveReset by vm.driveReset.collectAsState()
    LaunchedEffect(renderer, sketches, snapshot?.state, snapshot?.error) {
        renderer ?: return@LaunchedEffect
        renderer.sketches = sketches
        val s = snapshot
        renderer.pathBlocked = s?.error == RobotError.ROBOT_STUCK
        renderer.driving = s?.state == com.spatialremoteassist.core.model.OperatingState.CLEANING
        renderer.showPath = s != null && (s.error == RobotError.ROBOT_STUCK || renderer.driving)
    }
    LaunchedEffect(renderer, driveReset) { renderer?.resetDrive() }
    val reportDraft by vm.reportDraft.collectAsState()
    var endingSession by remember { mutableStateOf(false) }
    fun endSession() {
        if (endingSession) return
        endingSession = true
        val id = java.util.UUID.randomUUID().toString()
        val r = renderer
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        val finished = java.util.concurrent.atomic.AtomicBoolean(false)
        val finish = Runnable { if (finished.compareAndSet(false, true)) { vm.endSession(id); endingSession = false } }
        if (r == null) finish.run()
        else {
            r.requestSnapshot(vm.snapshotFileFor(id)) { main.post(finish) }
            main.postDelayed(finish, 2_500) // no frame coming (camera paused): end without a snapshot
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Palette.Text) }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("AR Diagnosis", color = Palette.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text(listOfNotNull(snapshot?.label, snapshot?.room).joinToString(" · "), color = Palette.Muted, fontSize = 12.sp)
            }
            val err = snapshot?.error
            when {
                session != null -> TextButton(onClick = { endSession() }, enabled = !endingSession) { Text("End session", color = Palette.FaultSoft) }
                err != null && err != RobotError.NONE -> Pill("Error ${err.code}", Palette.Fault, Palette.FaultBg)
                else -> Box(Modifier.width(48.dp))
            }
        }

        Box(
            Modifier.fillMaxWidth().weight(1f).padding(horizontal = 12.dp).clip(RoundedCornerShape(24.dp)).background(Color(0xFF1C232A)),
        ) {
            when {
                !cameraGranted -> CenterNote("Camera access is needed to show the robot in AR.") {
                    TextButton(onClick = { launcher.launch(Manifest.permission.CAMERA) }) { Text("Allow camera") }
                }
                ar is ArAvailability.Checking -> CenterNote("Starting AR…")
                ar is ArAvailability.Unavailable -> Column(Modifier.fillMaxSize()) {
                    Pill(ar.reason + " · showing the live robot view", Palette.Warn, modifier = Modifier.padding(12.dp))
                    RobotSchematic(orientation, parts, annotations, Modifier.fillMaxSize().padding(16.dp))
                }
                renderer != null && ar is ArAvailability.Ready -> {
                    ArSurface(ar.session, renderer, Modifier.fillMaxSize())
                    val overlay by renderer.overlay.collectAsState()
                    var overlaySize by remember { mutableStateOf(IntSize.Zero) }
                    val hud = snapshot?.let { s ->
                        val stuck = s.error != RobotError.NONE
                        val text = listOfNotNull(s.label, stateText(s.state), s.error.code.takeIf { it.isNotBlank() }, "${s.batteryPercent}%").joinToString(" · ")
                        text to (if (stuck) Palette.Fault else Palette.Accent)
                    }
                    val packet = overlayLabels(overlay, parts, annotations, fix, vm.deviceMode == DeviceMode.VIRTUAL, overlaySize.width, overlaySize.height, hud)
                    ArOverlay(packet, onTap = renderer::onTap, onSize = { overlaySize = it })
                    LiveCallBridge(vm, renderer, packet)
                    if (renderer.depthActive) {
                        Pill("Depth on: real objects hide virtual ones", Palette.Accent,
                            modifier = Modifier.align(Alignment.TopEnd).padding(top = 60.dp, end = 12.dp))
                    }
                    if (overlay.tracking == TrackingUi.PLACED) {
                        IconButton(
                            onClick = renderer::reset,
                            modifier = Modifier.align(Alignment.TopEnd).padding(8.dp).clip(CircleShape).background(Palette.Scrim),
                        ) { Icon(Icons.Filled.Refresh, contentDescription = "Place the robot again", tint = Palette.Text) }
                    }
                }
            }
            session?.let { s ->
                val expertIn = s.state.participants.any { it.role == com.spatialremoteassist.core.session.Role.EXPERT }
                val where = listOfNotNull("Code ${s.code}", s.address).joinToString(" · ")
                vm.call.collectAsState().value?.let { c -> MuteButton(c, Modifier.align(Alignment.BottomEnd).padding(8.dp)) }
                Pill(
                    if (expertIn) "$where · expert connected" else "$where · waiting for expert",
                    if (s.connection == com.spatialremoteassist.app.net.Connection.CONNECTED) Palette.Accent else Palette.Warn,
                    modifier = Modifier.align(Alignment.BottomStart).padding(12.dp),
                )
            }
        }

        Column(
            Modifier.fillMaxWidth().padding(top = 12.dp).clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                .background(Palette.Surface).verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            lastResult?.let { msg ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(msg, color = Palette.Warn, fontSize = 13.sp, modifier = Modifier.weight(1f))
                    TextButton(onClick = vm::clearLastResult) { Text("OK") }
                }
            }
            val f = fix
            if (f == null) DiagnosisSheet(vm, diagnosis, sessionActive = session != null)
            else FixSheet(vm, f)
        }
    }
    reportDraft?.let { ReportDialog(vm, it) }
}

@Composable
private fun CenterNote(text: String, action: @Composable () -> Unit = {}) {
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text, color = Palette.Text, fontSize = 15.sp)
        action()
    }
}

/**
 * The AR labels for the current frame, in 0..1 screen coordinates. The owner's overlay draws
 * them and the same list goes to the expert alongside the video.
 */
fun overlayLabels(
    frame: OverlayFrame,
    parts: List<PartStatus>,
    annotations: List<Annotation>,
    fix: GuidedFixState?,
    isVirtual: Boolean,
    width: Int,
    height: Int,
    hud: Pair<String, Color>? = null,
): OverlayPacket {
    val status = when (frame.tracking) {
        TrackingUi.INITIALIZING -> frame.hint ?: "Move your phone slowly to start tracking"
        TrackingUi.FIND_FLOOR -> "Point at the floor and move slowly to find it"
        TrackingUi.READY_TO_PLACE -> if (isVirtual) "Tap the floor where your robot is" else "Tap the centre of your robot, bumper facing you"
        TrackingUi.LOST -> frame.hint ?: "Tracking lost. Move back to where you were."
        TrackingUi.PLACED -> if (frame.flipping) "Turning the robot over…" else null
    }
    if (width <= 0 || height <= 0) return OverlayPacket(status)
    val byPart = parts.associateBy { it.part }
    val focus = fix?.step?.part
    val labels = mutableListOf<OverlayLabel>()
    frame.parts.forEach { (part, p) ->
        if (!p.visible) return@forEach
        val s = byPart[part] ?: return@forEach
        val isFocus = part == focus
        if (fix != null && !isFocus) return@forEach
        val underneath = part in frame.hidden
        // Show problems even when they are underneath; show healthy parts only on the visible face.
        if (fix == null && s.level == PartStatus.Level.OK &&
            (underneath || part !in setOf(RobotPart.NAV_CAMERA, RobotPart.DUSTBIN, RobotPart.MAIN_BRUSH, RobotPart.LEFT_WHEEL, RobotPart.RIGHT_WHEEL))
        ) return@forEach
        val color = if (isFocus) Palette.Fault else Palette.level(s.level)
        val where = if (underneath) " (underneath)" else ""
        val text = if (isFocus) cueText(fix!!.step.cue, part) + where else "${part.displayName}$where · ${s.label}"
        labels += OverlayLabel(p.x / width, p.y / height, text, color.toArgb().toLong() and 0xFFFFFFFFL, isFocus || s.level == PartStatus.Level.FAULT)
    }
    // Live status tag floating above the robot.
    val h = frame.hud
    if (hud != null && h != null && h.visible && !frame.flipping) {
        labels += OverlayLabel(h.x / width, h.y / height, hud.first, hud.second.toArgb().toLong() and 0xFFFFFFFFL, hud.second == Palette.Fault)
    }
    annotations.forEach { a ->
        val p = frame.marks[a.id] ?: return@forEach
        if (!p.visible) return@forEach
        labels += OverlayLabel(p.x / width, p.y / height, a.label, Palette.Warn.toArgb().toLong() and 0xFFFFFFFFL, true)
    }
    return OverlayPacket(status, labels)
}

@Composable
private fun ArOverlay(packet: OverlayPacket, onTap: (Float, Float) -> Unit, onSize: (IntSize) -> Unit) {
    var size by remember { mutableStateOf(IntSize.Zero) }
    Box(
        Modifier.fillMaxSize().onSizeChanged { size = it; onSize(it) }
            .pointerInput(Unit) { detectTapGestures { o -> onTap(o.x, o.y) } },
    ) {
        Pill(
            packet.status ?: "Robot recognized · tracking",
            if (packet.status == null) Palette.Accent else Palette.Warn,
            modifier = Modifier.padding(12.dp),
        )
        LabelLayer(packet.labels, size.width.toFloat(), size.height.toFloat(), 0f, 0f, size)
    }
}

/** Draws overlay labels inside a rect (left, top, w, h) of a view of [bounds] size. Shared with the expert's video. */
@Composable
fun LabelLayer(labels: List<OverlayLabel>, w: Float, h: Float, left: Float, top: Float, bounds: IntSize) {
    labels.forEach { l ->
        PartLabel(l.text, Color(l.colorArgb), l.strong, x = left + l.x * w, y = top + l.y * h, bounds = bounds)
    }
}

@Composable
fun PartLabel(text: String, color: Color, strong: Boolean, x: Float, y: Float, bounds: IntSize) {
    val density = LocalDensity.current
    val dotPx = with(density) { 14.dp.toPx() }
    Box(
        Modifier.offset { IntOffset((x - dotPx / 2).roundToInt(), (y - dotPx / 2).roundToInt()) }
            .size(14.dp).clip(CircleShape).background(color).border(2.dp, Color.White, CircleShape),
    )
    val maxX = (bounds.width - with(density) { 220.dp.toPx() }).coerceAtLeast(0f)
    Text(
        text,
        color = if (strong) Color(0xFF1A0B0A) else Palette.Text,
        fontSize = 13.sp,
        fontWeight = if (strong) FontWeight.Bold else FontWeight.Medium,
        modifier = Modifier
            .offset { IntOffset((x - 40f).coerceIn(0f, maxX).roundToInt(), (y + dotPx).roundToInt()) }
            .clip(RoundedCornerShape(12.dp))
            .background(if (strong) color else Palette.Scrim)
            .padding(horizontal = 10.dp, vertical = 6.dp),
    )
}

private fun cueText(cue: ArCue, part: RobotPart) = when (cue) {
    ArCue.NONE -> part.displayName
    ArCue.FLIP_ROBOT -> "Turn the robot over here"
    ArCue.PRESS_LATCH -> "Press latch here"
    ArCue.PULL_OUT -> "Pull ${part.displayName.lowercase()} out"
    ArCue.CUT_HAIR -> "Remove hair from ${part.displayName.lowercase()}"
    ArCue.WIPE -> "Wipe ${part.displayName.lowercase()}"
    ArCue.PUSH_IN -> "Push back in until it clicks"
    ArCue.INSPECT_AREA -> "Inspect the area in front of the robot"
    ArCue.REMOVE_OBJECT -> "Remove the object the expert marked"
    ArCue.RESTART -> "Restarting: watch the robot move"
}

@Composable
private fun DiagnosisSheet(vm: AssistViewModel, d: Diagnosis?, sessionActive: Boolean) {
    val sound by vm.sound.collectAsState()
    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) vm.runSoundCheck() }
    val callMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val context = LocalContext.current
    if (d == null) {
        Text("Reading the robot…", color = Palette.Muted)
        LinearProgressIndicator(Modifier.fillMaxWidth(), color = Palette.Accent)
        return
    }
    val primary = d.primary
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(
            Modifier.size(44.dp).clip(RoundedCornerShape(14.dp)).background(if (primary != null) Palette.FaultBg else Palette.Card),
            contentAlignment = Alignment.Center,
        ) { Text(if (primary != null) "!" else "✓", color = if (primary != null) Palette.FaultSoft else Palette.Accent, fontWeight = FontWeight.Bold, fontSize = 20.sp) }
        Column {
            Text(d.headline, color = Palette.Text, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            Text(d.detail, color = Palette.Muted, fontSize = 13.sp)
        }
    }
    if (primary != null) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatTile("Fix time", "~${primary.cause.fixMinutes} min", Modifier.weight(1f))
            StatTile("Tools", "None", Modifier.weight(1f))
            StatTile("Confidence", d.confidence.name.lowercase().replaceFirstChar { it.uppercase() }, Modifier.weight(1f))
        }
        if (primary.cause.procedureId != null) PrimaryButton("Start guided fix", vm::startGuidedFix, Modifier.fillMaxWidth())
    }
    val soundText = when (val s = sound) {
        SoundCheckUi.Idle -> "Sound check"
        SoundCheckUi.Recording -> "Listening… hold the phone near the robot"
        is SoundCheckUi.Done -> "Sound: ${s.result.verdict.description}"
        is SoundCheckUi.Failed -> "Sound check failed: ${s.message}"
    }
    SecondaryButton(soundText, {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (vm.soundNeedsMic && !granted) micLauncher.launch(Manifest.permission.RECORD_AUDIO) else vm.runSoundCheck()
    }, Modifier.fillMaxWidth(), enabled = sound != SoundCheckUi.Recording)
    if (!sessionActive) {
        TextButton(onClick = {
            callMic.launch(Manifest.permission.RECORD_AUDIO)
            vm.startOwnerSession(asTablet = false, code = null)
        }, modifier = Modifier.fillMaxWidth()) {
            Text("Request Expert Assistance", color = Palette.Accent, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun FixSheet(vm: AssistViewModel, f: GuidedFixState) {
    Text(
        if (f.status == FixStatus.DONE) f.procedure.title else "${f.procedure.title} · Step ${f.stepNumber} of ${f.stepCount}",
        color = Palette.Muted, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        repeat(f.stepCount) { i ->
            val done = f.status == FixStatus.DONE || i <= f.stepIndex
            Box(Modifier.weight(1f).height(4.dp).clip(RoundedCornerShape(2.dp)).background(if (done) Palette.Accent else Color(0xFF2A333C)))
        }
    }
    if (f.status == FixStatus.DONE) {
        Text("Fixed", color = Palette.Text, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Text(f.message ?: "", color = Palette.Muted, fontSize = 14.sp)
        PrimaryButton("Done", vm::closeFix, Modifier.fillMaxWidth())
        return
    }
    Text(f.step.title, color = Palette.Text, fontSize = 20.sp, fontWeight = FontWeight.Bold)
    Text(f.step.instruction, color = Palette.Muted, fontSize = 14.sp, lineHeight = 21.sp)
    f.message?.let {
        Text(it, color = if (f.status == FixStatus.VERIFYING) Palette.Accent else Palette.FaultSoft, fontSize = 14.sp)
    }
    if (f.status == FixStatus.VERIFYING) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Palette.Accent)
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        SecondaryButton(if (f.stepIndex == 0) "Cancel" else "Back", { if (f.stepIndex == 0) vm.closeFix() else vm.previousStep() }, Modifier.weight(1f))
        val label = when {
            f.status == FixStatus.NEEDS_HELP -> "Try again"
            f.step.verification == Verification.DEVICE_SELF_TEST -> if (f.status == FixStatus.RETRY) "Test again" else "Run test"
            else -> "Next step"
        }
        PrimaryButton(label, vm::completeStep, Modifier.weight(2f), enabled = f.status != FixStatus.VERIFYING)
    }
    if (f.status == FixStatus.NEEDS_HELP) {
        SecondaryButton("Request Expert Assistance", { vm.startOwnerSession(asTablet = false, code = null) }, Modifier.fillMaxWidth())
    }
    if (f.step.orientation == RobotOrientation.FLIPPED && f.step.cue != ArCue.FLIP_ROBOT) {
        Text("Tip: keep the robot on a towel so the top doesn't scratch.", color = Palette.Muted, fontSize = 12.sp)
    }
}

/**
 * Hooks the AR view to the live call: streams the rendered view, sends the labels about
 * 15 times a second, and turns the expert's taps on the video into marks on the robot.
 */
@Composable
private fun LiveCallBridge(vm: AssistViewModel, renderer: ArRenderer, packet: OverlayPacket) {
    val call by vm.call.collectAsState()
    val latest = androidx.compose.runtime.rememberUpdatedState(packet)
    DisposableEffect(renderer, call) {
        renderer.frameSink = call?.frameSink
        renderer.onMark = { point, label -> vm.markOnRobot(point, label) }
        renderer.onSketch = { sketch -> vm.placeSketch(sketch) }
        renderer.onSketchMissed = { android.os.Handler(android.os.Looper.getMainLooper()).post { vm.sketchMissed() } }
        onDispose { renderer.frameSink = null }
    }
    LaunchedEffect(call) {
        val c = call ?: return@LaunchedEffect
        while (true) {
            c.sendOverlay(latest.value.copy(frameId = renderer.latestFrameId))
            kotlinx.coroutines.delay(66)
        }
    }
    LaunchedEffect(renderer) {
        vm.markRequests.collect { m -> renderer.requestMark(m.u, m.v, m.label) }
    }
    LaunchedEffect(renderer) {
        vm.sketchRequests.collect { r -> renderer.requestSketch(r) }
    }
}
