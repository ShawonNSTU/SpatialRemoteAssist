package com.spatialremoteassist.app.ui

import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.gestures.detectTransformGestures
import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.filled.Share
import kotlinx.coroutines.launch
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Edit
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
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
    val virtualModel by vm.virtualModel.collectAsState()
    val showAllLabels by vm.showAllLabels.collectAsState()
    val renderer = remember(ar) {
        (ar as? ArAvailability.Ready)?.let {
            ArRenderer(it.session, virtualModel) { displayRotation(context) }.apply { store = com.spatialremoteassist.app.ar.RobotTopStore(context) }
        }
    }
    LaunchedEffect(renderer, virtualModel) { renderer?.drawVirtualRobot = virtualModel }
    var glView by remember { mutableStateOf<android.view.SurfaceView?>(null) }
    val screenDensity = androidx.compose.ui.platform.LocalDensity.current.density
    val streamLabels = remember { StreamLabels(screenDensity) }
    var sheetPx by remember { mutableStateOf(0) }

    val parts = diagnosis?.parts.orEmpty()
    val annotations = session?.state?.annotations.orEmpty()
    LaunchedEffect(renderer, orientation, parts, annotations, fix?.step) {
        renderer ?: return@LaunchedEffect
        renderer.targetOrientation = orientation
        val focus = fix?.step?.part
        renderer.faultParts = if (focus != null) setOf(focus) else parts.filter { it.level == PartStatus.Level.FAULT }.map { it.part }.toSet()
        renderer.warnParts = if (focus != null) emptySet() else parts.filter { it.level == PartStatus.Level.WARN }.map { it.part }.toSet()
        renderer.marks = annotations.associate { it.id to it.point }
        renderer.demoCue = fix?.step?.cue
        renderer.demoPart = focus
        val activeFix = fix?.takeIf { it.status != FixStatus.DONE }
        renderer.guideStep = activeFix?.step
        renderer.guideStepNumber = activeFix?.stepNumber ?: 0
        renderer.guideStepCount = activeFix?.stepCount ?: 0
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
    val snapshotScope = androidx.compose.runtime.rememberCoroutineScope()
    fun endSession() {
        if (endingSession) return
        endingSession = true
        val id = java.util.UUID.randomUUID().toString()
        val v = glView
        // The snapshot is the screen exactly as the technician sees it, labels included.
        snapshotScope.launch {
            if (v != null) {
                val bmp = kotlinx.coroutines.withTimeoutOrNull(2_500) { com.spatialremoteassist.app.ar.ScreenCapture().let { c -> c.still(v, decorate = streamLabels::paint, overlay = renderer?.guidance?.view).also { c.release() } } }
                if (bmp != null) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    runCatching { vm.snapshotFileFor(id).outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) } }
                }
            }
            vm.endSession(id)
            endingSession = false
        }
    }

    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
        // Smaller panel during a live session so the camera view (and the expert's view) stays big.
        val sheetMax = maxHeight * (if (session != null) 0.30f else 0.42f)
        // Full-screen camera with the AR scene.
        Box(Modifier.fillMaxSize().background(Color(0xFF0B1015))) {
            when {
                !cameraGranted -> CenterNote("Camera access is needed to show the robot in AR.") {
                    TextButton(onClick = { launcher.launch(Manifest.permission.CAMERA) }) { Text("Allow camera", color = Palette.Accent) }
                }
                ar is ArAvailability.Checking -> CenterNote("Starting AR…")
                ar is ArAvailability.Unavailable -> Column(Modifier.fillMaxSize().padding(top = 96.dp, bottom = sheetMax)) {
                    Pill(ar.reason + " · showing the live robot view", Palette.Warn, modifier = Modifier.padding(16.dp))
                    RobotSchematic(orientation, parts, annotations, Modifier.fillMaxSize().padding(16.dp))
                }
                renderer != null && ar is ArAvailability.Ready -> {
                    ArSurface(ar.session, renderer, Modifier.fillMaxSize()) { glView = it }
                    // Product 3D guidance (Filament): animated hand and parts on the robot and the
                    // model beside it; falls back to the AR view's own guides if it can't start.
                    val guidance = remember(renderer) { com.spatialremoteassist.app.ar.GuidanceLayer(context) }
                    DisposableEffect(guidance) {
                        if (guidance.start()) renderer.guidance = guidance
                        onDispose { renderer.guidance = null; guidance.release() }
                    }
                    androidx.compose.ui.viewinterop.AndroidView(factory = { guidance.view }, modifier = Modifier.fillMaxSize())
                    val playing = fix?.takeIf { it.status != FixStatus.DONE }
                    SideEffect { guidance.play(playing?.procedure?.id, playing?.stepIndex ?: 0) }
                    val overlay by renderer.overlay.collectAsState()
                    var overlaySize by remember { mutableStateOf(IntSize.Zero) }
                    val hud = snapshot?.let { s ->
                        val stuck = s.error != RobotError.NONE
                        val text = listOfNotNull(s.label, stateText(s.state), s.error.code.takeIf { it.isNotBlank() }, "${s.batteryPercent}%").joinToString(" · ")
                        text to (if (stuck) Palette.Fault else Palette.Accent)
                    }
                    val aligning = renderer.aligning && overlay.tracking == TrackingUi.PLACED
                    val packet = overlayLabels(
                        overlay, parts, annotations, fix, virtualModel, overlaySize.width, overlaySize.height, hud,
                        aligning = aligning, showAll = showAllLabels,
                    )
                    val density = androidx.compose.ui.platform.LocalDensity.current
                    ArOverlay(
                        packet,
                        avoidTopPx = with(density) { 132.dp.toPx() },
                        avoidBottomPx = sheetPx.toFloat(),
                        maxLabels = if (showAllLabels) 7 else 3,
                        onTap = renderer::onTap,
                        onTransform = renderer::adjust,
                        onSize = { overlaySize = it },
                        stream = streamLabels,
                    )
                    overlay.guide?.let { g -> if (!g.inHand && renderer.guidance?.ready != true) GuideHand(g) }
                    if (overlay.tracking == TrackingUi.SEARCHING) {
                        ScanReticle(found = overlay.hint?.contains("found") == true)
                        ScanSteps(overlay.scanStep, overlay.floorProgress, overlay.robotProgress, Modifier.align(Alignment.TopCenter).padding(top = 130.dp))
                        overlay.debug?.let { d ->
                            Text(
                                d, color = Color.White.copy(alpha = 0.75f), fontSize = 11.sp,
                                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = with(androidx.compose.ui.platform.LocalDensity.current) { sheetPx.toDp() } + 10.dp, start = 24.dp, end = 24.dp)
                                    .clip(RoundedCornerShape(8.dp)).background(Color(0x99000000)).padding(horizontal = 8.dp, vertical = 3.dp),
                            )
                        }
                        val ctx = androidx.compose.ui.platform.LocalContext.current
                        Column(
                            Modifier.align(Alignment.TopEnd).padding(top = 132.dp, end = 14.dp),
                            horizontalAlignment = Alignment.End,
                        ) {
                            GlassIconButton(Icons.Filled.Share, "Print the robot marker", { shareMarker(ctx) })
                        }
                    }
                    LiveCallBridge(vm, renderer, packet, glView, streamLabels)
                    RecordForSupport(renderer, Modifier.align(Alignment.TopStart).padding(top = 132.dp, start = 14.dp))
                    Column(
                        Modifier.align(Alignment.TopEnd).padding(top = 132.dp, end = 14.dp),
                        horizontalAlignment = Alignment.End,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (overlay.tracking == TrackingUi.PLACED) {
                            GlassIconButton(Icons.Filled.Refresh, "Place again", renderer::reset)
                            if (!virtualModel && !aligning) GlassIconButton(Icons.Filled.Edit, "Adjust the fit to the robot", renderer::startAligning)
                            if (!aligning) GlassIconButton(Icons.AutoMirrored.Filled.List, if (showAllLabels) "Fewer labels" else "All labels", vm::toggleAllLabels,
                                tint = if (showAllLabels) Palette.Accent else Palette.Text)
                        }
                    }
                    if (aligning) {
                        PrimaryButton(
                            "Lock to robot", renderer::lockAlignment,
                            Modifier.align(Alignment.BottomCenter).padding(bottom = with(density) { sheetPx.toDp() } + 16.dp),
                            icon = Icons.Filled.Lock,
                        )
                    }
                }
            }
        }

        // Floating glass top bar.
        Row(
            Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)
                .clip(RoundedCornerShape(24.dp)).background(Palette.Scrim)
                .border(1.dp, Palette.Line, RoundedCornerShape(24.dp)).padding(horizontal = 6.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Palette.Text) }
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("AR Diagnosis", color = Palette.Text, fontSize = 16.sp, fontWeight = FontWeight.ExtraBold)
                    if (session != null) LiveBadge()
                }
                Text(listOfNotNull(snapshot?.label, snapshot?.room).joinToString(" · "), color = Palette.Muted, fontSize = 12.sp, maxLines = 1)
            }
            val err = snapshot?.error
            when {
                session != null -> Box(
                    Modifier.clip(RoundedCornerShape(50)).background(Palette.FaultGradient)
                        .clickable(enabled = !endingSession) { endSession() }.padding(horizontal = 14.dp, vertical = 9.dp),
                ) { Text("End", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 13.sp) }
                err != null && err != RobotError.NONE -> Pill("Error ${err.code}", Palette.Fault, Palette.FaultBg, live = true)
                else -> Box(Modifier.width(48.dp))
            }
        }

        // Glass bottom sheet with the diagnosis or the current repair step.
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().onSizeChanged { sheetPx = it.height }) {
            session?.let { s ->
                val expertIn = s.state.participants.any { it.role == com.spatialremoteassist.core.session.Role.EXPERT }
                val where = listOfNotNull("Code ${s.code}", s.address).joinToString(" · ")
                Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Pill(
                        if (expertIn) "$where · expert connected" else "$where · waiting for expert",
                        if (s.connection == com.spatialremoteassist.app.net.Connection.CONNECTED) Palette.Accent else Palette.Warn,
                        live = true,
                    )
                    Box(Modifier.weight(1f))
                    vm.call.collectAsState().value?.let { c -> MuteButton(c) }
                }
            }
            Column(
                Modifier.fillMaxWidth().heightIn(max = sheetMax)
                    .clip(RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp))
                    .background(Color(0xEB0D141B))
                    .border(1.dp, Palette.Line, RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp))
                    .verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(Modifier.align(Alignment.CenterHorizontally).width(40.dp).height(4.dp).clip(RoundedCornerShape(2.dp)).background(Palette.Line))
                lastResult?.let { msg ->
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Color(0x1FFFC46B)).padding(start = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(msg, color = Palette.Warn, fontSize = 13.sp, modifier = Modifier.weight(1f))
                        TextButton(onClick = vm::clearLastResult) { Text("OK", color = Palette.Warn) }
                    }
                }
                val guideNotice by vm.guideNotice.collectAsState()
                guideNotice?.let { n ->
                    Text(
                        n, color = Palette.Accent, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Color(0x1F5EE0D3)).padding(12.dp),
                    )
                }
                val offer by vm.guideOffer.collectAsState()
                val f = fix
                val offered = offer
                if (f == null && offered != null) {
                    // The expert marked a part: offer its steps, shown in AR.
                    val procedure = com.spatialremoteassist.core.guide.RepairProcedures.forPart(offered)
                    Column(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Color(0x26FF5A52)).padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text("Expert marked the ${offered.displayName.lowercase()}", color = Palette.Text, fontSize = 16.sp, fontWeight = FontWeight.ExtraBold)
                        procedure?.let { Text("${it.title} · ${it.steps.size} steps, shown on the robot in AR", color = Palette.Muted, fontSize = 13.sp) }
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            SecondaryButton("Not now", vm::dismissGuideOffer, Modifier.weight(1f))
                            PrimaryButton("Show me how", vm::acceptGuideOffer, Modifier.weight(2f), icon = Icons.Filled.PlayArrow)
                        }
                    }
                }
                val shared by vm.guidance.collectAsState()
                val expertOnline by vm.expertOnline.collectAsState()
                val g = shared
                if (session != null && g != null && g.procedureId != null && g.status != null && g.status != com.spatialremoteassist.core.session.GuideStatus.STOPPED) {
                    // The expert leads: their pushed step, confirmed here.
                    ExpertGuideSheet(vm, g, expertOnline)
                } else if (f == null) DiagnosisSheet(vm, diagnosis, sessionActive = session != null, expertLeads = session != null && expertOnline)
                else FixSheet(vm, f)
            }
        }
    }
    reportDraft?.let { ReportDialog(vm, it) }
}

@Composable
private fun CenterNote(text: String, action: @Composable () -> Unit = {}) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.size(72.dp).clip(CircleShape).background(Color(0x1F5EE0D3)).border(1.dp, Color(0x405EE0D3), CircleShape),
            contentAlignment = Alignment.Center,
        ) { Icon(AppIcons.ViewInAr, null, tint = Palette.Accent, modifier = Modifier.size(34.dp)) }
        Box(Modifier.size(16.dp))
        Text(text, color = Palette.Text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        action()
    }
}

/**
 * The AR labels for the current frame, in 0..1 screen coordinates, with priorities so the screen
 * shows the few that matter most. The expert sees them too, as part of the streamed screen.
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
    aligning: Boolean = false,
    showAll: Boolean = false,
): OverlayPacket {
    val status = when (frame.tracking) {
        TrackingUi.INITIALIZING -> frame.hint ?: "Move the phone slowly to start tracking"
        TrackingUi.FIND_FLOOR -> "Point at the floor around the robot and move slowly"
        TrackingUi.READY_TO_PLACE -> if (isVirtual) "Tap the floor where the robot should be" else "Tap the middle of the robot's top"
        TrackingUi.SEARCHING -> frame.hint ?: "Point at the robot · it locks on to the marker on its lid"
        TrackingUi.LOST -> frame.hint ?: "Tracking lost. Point back at the robot."
        TrackingUi.PLACED -> when {
            frame.flipping -> "Turning the robot over…"
            aligning -> frame.hint ?: "Drag to move · twist with two fingers to turn · fit the ring to the robot"
            frame.hint != null -> frame.hint
            else -> null
        }
    }
    if (width <= 0 || height <= 0 || aligning) return OverlayPacket(status)
    val byPart = parts.associateBy { it.part }
    val focus = fix?.step?.part
    val labels = mutableListOf<OverlayLabel>()
    fun argb(c: Color) = c.toArgb().toLong() and 0xFFFFFFFFL
    frame.parts.forEach { (part, p) ->
        if (!p.visible) return@forEach
        val s = byPart[part] ?: return@forEach
        val isFocus = part == focus
        if (fix != null && !isFocus) return@forEach
        // While a movement is being shown, its own label (below) names what to do.
        if (isFocus && frame.guide != null) return@forEach
        val underneath = part in frame.hidden
        val priority = when {
            isFocus -> 0
            s.level == PartStatus.Level.FAULT -> 2
            s.level == PartStatus.Level.WARN -> 4
            else -> 6
        }
        if (priority == 6 && (!showAll || underneath)) return@forEach
        if (priority == 4 && !showAll && underneath) return@forEach
        val color = if (isFocus) Palette.Fault else Palette.level(s.level)
        val where = if (underneath) " (below)" else ""
        val detail = s.label.substringBefore(" (").let { if (it.length > 26) it.take(25) + "…" else it }
        val text = if (isFocus) cueText(fix!!.step.cue, part) else "${part.displayName}$where · $detail"
        labels += OverlayLabel(p.x / width, p.y / height, text, argb(color), isFocus || s.level == PartStatus.Level.FAULT, priority, part.name)
    }
    // Live status tag floating above the robot.
    val h = frame.hud
    if (hud != null && h != null && h.visible && !frame.flipping) {
        labels += OverlayLabel(h.x / width, h.y / height, hud.first, argb(hud.second), false, 3, "hud")
    }
    // The movement being shown, pinned to its exact point (or to the model, for in-hand steps).
    val g = frame.guide
    if (fix != null && g != null) {
        val where = if (g.inHand) frame.demo else g.at
        if (where != null && where.visible) {
            val count = if (g.count > 1) "${g.index + 1}/${g.count} · " else ""
            labels += OverlayLabel(where.x / width, where.y / height, count + g.label, argb(Palette.Fault), true, 0, "guide")
        }
    }
    // The 3D demonstrator beside the robot, acting out the current step.
    val d = frame.demo
    if (fix != null && d != null && d.visible) {
        labels += OverlayLabel(d.x / width, d.y / height, "Watch: ${fix.step.title}".let { if (it.length > 34) it.take(33) + "…" else it }, argb(Palette.Accent), false, 2, "demo")
    }
    annotations.forEach { a ->
        val p = frame.marks[a.id] ?: return@forEach
        if (!p.visible) return@forEach
        labels += OverlayLabel(p.x / width, p.y / height, a.label, argb(Palette.Warn), true, 1, "mark-${a.id}")
    }
    return OverlayPacket(status, labels)
}

/**
 * Draws the AR labels without overlaps (most important first), smoothed against tracking jitter,
 * each tied to its point by a short leader line. Drag / twist gestures adjust the robot alignment.
 */
@Composable
private fun ArOverlay(
    packet: OverlayPacket,
    avoidTopPx: Float,
    avoidBottomPx: Float,
    maxLabels: Int,
    onTap: (Float, Float) -> Unit,
    onTransform: (Float, Float, Float) -> Unit,
    onSize: (IntSize) -> Unit,
    stream: StreamLabels? = null,
) {
    var size by remember { mutableStateOf(IntSize.Zero) }
    val density = LocalDensity.current
    val slots = remember { HashMap<String, Int>() }
    Box(
        Modifier.fillMaxSize().onSizeChanged { size = it; onSize(it) }
            .pointerInput(Unit) { detectTapGestures { o -> onTap(o.x, o.y) } }
            .pointerInput(Unit) {
                detectTransformGestures { _, pan, _, rotation -> onTransform(pan.x, pan.y, rotation) }
            },
    ) {
        Pill(
            packet.status ?: "Locked to the robot · tracking",
            if (packet.status == null) Palette.Accent else Palette.Warn,
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 88.dp, start = 16.dp, end = 16.dp),
            live = packet.status == null,
        )
        if (size.width > 0) {
            val charPx = with(density) { 7.6.dp.toPx() }
            val padPx = with(density) { 40.dp.toPx() }
            val hPx = with(density) { 34.dp.toPx() }
            val w = size.width.toFloat(); val hgt = size.height.toFloat()
            val items = packet.labels.map { l ->
                // Labels are pinned exactly to their point on the robot: no smoothing, so they never trail.
                val sx = l.x * w; val sy = l.y * hgt
                com.spatialremoteassist.core.ar.LabelLayout.Item(
                    l.key, sx, sy,
                    com.spatialremoteassist.core.ar.LabelLayout.estimateWidth(l.text, charPx, padPx).coerceAtMost(w * 0.8f), hPx, l.priority,
                )
            }
            val avoid = listOf(
                com.spatialremoteassist.core.ar.LabelLayout.Rect(0f, 0f, w, avoidTopPx),
                com.spatialremoteassist.core.ar.LabelLayout.Rect(0f, hgt - avoidBottomPx, w, hgt),
            )
            val placed = com.spatialremoteassist.core.ar.LabelLayout.place(items, w, hgt, avoid, maxLabels, preferred = slots)
            slots.clear(); placed.forEach { slots[it.key] = it.slot }
            val byKey = packet.labels.associateBy { it.key }
            val widths = items.associate { it.key to it.width }
            stream?.labels = placed.mapNotNull { pl ->
                byKey[pl.key]?.let { l -> PaintLabel(l.text, l.colorArgb.toInt(), l.strong, pl.x, pl.y, widths[pl.key] ?: 0f, hPx, pl.anchorX, pl.anchorY) }
            }
            Canvas(Modifier.fillMaxSize()) {
                placed.forEach { pl ->
                    val l = byKey[pl.key] ?: return@forEach
                    val c = Color(l.colorArgb)
                    val boxCx = pl.x + (widths[pl.key] ?: 0f) / 2
                    val boxCy = pl.y + hPx / 2
                    drawLine(c.copy(alpha = 0.8f), androidx.compose.ui.geometry.Offset(pl.anchorX, pl.anchorY), androidx.compose.ui.geometry.Offset(boxCx, boxCy), strokeWidth = 2.5f)
                }
            }
            placed.forEach { pl ->
                val l = byKey[pl.key] ?: return@forEach
                LabelChip(l, pl.x, pl.y, pl.anchorX, pl.anchorY, widths[pl.key] ?: 0f)
            }
        }
    }
}

@Composable
private fun LabelChip(l: OverlayLabel, x: Float, y: Float, ax: Float, ay: Float, widthPx: Float) {
    val density = LocalDensity.current
    val color = Color(l.colorArgb)
    Box(
        Modifier.offset { IntOffset((ax - with(density) { 16.dp.toPx() }).roundToInt(), (ay - with(density) { 16.dp.toPx() }).roundToInt()) }.size(32.dp),
        contentAlignment = Alignment.Center,
    ) {
        PulseDot(color, live = l.strong, size = 12.dp)
        Box(Modifier.size(12.dp).border(2.dp, Color.White, CircleShape))
    }
    Row(
        Modifier
            .offset { IntOffset(x.roundToInt(), y.roundToInt()) }
            .width(with(density) { widthPx.toDp() })
            .clip(RoundedCornerShape(14.dp))
            .background(if (l.strong) Brush.linearGradient(listOf(color, color.copy(alpha = 0.8f))) else Brush.linearGradient(listOf(Palette.Scrim, Palette.Scrim)))
            .border(1.dp, if (l.strong) Color(0x40FFFFFF) else color.copy(alpha = 0.5f), RoundedCornerShape(14.dp))
            .padding(horizontal = 11.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (!l.strong) Box(Modifier.size(6.dp).clip(CircleShape).background(color))
        Text(
            l.text, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            color = if (l.strong) Color(0xFF14080A) else Palette.Text, fontSize = 13.sp,
            fontWeight = if (l.strong) FontWeight.ExtraBold else FontWeight.SemiBold,
        )
    }
}

/** Draws overlay labels inside a rect (left, top, w, h) of a view of [bounds] size. Shared with the expert's video. */
@Composable
fun LabelLayer(labels: List<OverlayLabel>, w: Float, h: Float, left: Float, top: Float, bounds: IntSize) {
    labels.forEach { l ->
        PartLabel(l.text, Color(l.colorArgb), l.strong, x = left + l.x * w, y = top + l.y * h, bounds = bounds)
    }
}

/** An AR label pinned to a point: a glowing dot with a glass tag beside it. */
@Composable
fun PartLabel(text: String, color: Color, strong: Boolean, x: Float, y: Float, bounds: IntSize) {
    val density = LocalDensity.current
    val dotPx = with(density) { 16.dp.toPx() }
    Box(
        Modifier.offset { IntOffset((x - dotPx).roundToInt(), (y - dotPx).roundToInt()) }.size(32.dp),
        contentAlignment = Alignment.Center,
    ) {
        PulseDot(color, live = strong, size = 12.dp)
        Box(Modifier.size(12.dp).border(2.dp, Color.White, CircleShape))
    }
    val maxX = (bounds.width - with(density) { 240.dp.toPx() }).coerceAtLeast(0f)
    Row(
        Modifier
            .offset { IntOffset((x - 30f).coerceIn(0f, maxX).roundToInt(), (y + dotPx * 0.9f).roundToInt()) }
            .clip(RoundedCornerShape(14.dp))
            .background(if (strong) Brush.linearGradient(listOf(color, color.copy(alpha = 0.78f))) else Brush.linearGradient(listOf(Palette.Scrim, Palette.Scrim)))
            .border(1.dp, if (strong) Color(0x40FFFFFF) else color.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
            .padding(horizontal = 11.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (!strong) Box(Modifier.size(6.dp).clip(CircleShape).background(color))
        Text(
            text,
            color = if (strong) Color(0xFF14080A) else Palette.Text,
            fontSize = 13.sp,
            fontWeight = if (strong) FontWeight.ExtraBold else FontWeight.SemiBold,
        )
    }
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
private fun DiagnosisSheet(vm: AssistViewModel, d: Diagnosis?, sessionActive: Boolean, expertLeads: Boolean = false) {
    val sound by vm.sound.collectAsState()
    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) vm.runSoundCheck() }
    val callMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val context = LocalContext.current
    if (d == null) {
        Text("Reading the robot…", color = Palette.Muted)
        LinearProgressIndicator(Modifier.fillMaxWidth(), color = Palette.Accent, trackColor = Color(0x1AFFFFFF))
        return
    }
    val primary = d.primary
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Box(
            Modifier.size(48.dp).clip(RoundedCornerShape(16.dp))
                .background(if (primary != null) Palette.FaultGradient else Palette.AccentGradient),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                if (primary != null) Icons.Filled.Warning else Icons.Filled.CheckCircle, null,
                tint = if (primary != null) Color.White else Palette.OnAccent, modifier = Modifier.size(24.dp),
            )
        }
        Column(Modifier.weight(1f)) {
            Text(d.headline, color = Palette.Text, fontSize = 18.sp, fontWeight = FontWeight.ExtraBold, lineHeight = 22.sp)
            Text(d.detail, color = Palette.Muted, fontSize = 13.sp)
        }
    }
    if (primary != null) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatTile("Fix time", "~${primary.cause.fixMinutes} min", Modifier.weight(1f), icon = Icons.Filled.DateRange)
            StatTile("Tools", "None", Modifier.weight(1f), icon = Icons.Filled.Build)
            StatTile("AI", "${primary.percent}%", Modifier.weight(1f), valueColor = Palette.Accent, icon = Icons.Filled.Star)
        }
        if (expertLeads) Text("The expert will send you the repair steps one by one.", color = Palette.Accent, fontSize = 13.sp)
        else if (primary.cause.procedureId != null) PrimaryButton("Start guided fix", vm::startGuidedFix, Modifier.fillMaxWidth(), icon = Icons.Filled.PlayArrow)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        val soundText = when (val s = sound) {
            SoundCheckUi.Idle -> "Sound check"
            SoundCheckUi.Recording -> "Listening…"
            is SoundCheckUi.Done -> s.result.verdict.name.lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() }
            is SoundCheckUi.Failed -> "Try again"
        }
        SecondaryButton(soundText, {
            val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            if (vm.soundNeedsMic && !granted) micLauncher.launch(Manifest.permission.RECORD_AUDIO) else vm.runSoundCheck()
        }, Modifier.weight(1f), enabled = sound != SoundCheckUi.Recording, icon = AppIcons.Mic)
        if (!sessionActive) {
            SecondaryButton("Expert", {
                callMic.launch(Manifest.permission.RECORD_AUDIO)
                vm.startOwnerSession(asTablet = false, code = null)
            }, Modifier.weight(1f), icon = Icons.Filled.Call)
        }
    }
    (sound as? SoundCheckUi.Done)?.let { Text(it.result.verdict.description, color = Palette.Muted, fontSize = 12.sp) }
}

@Composable
private fun FixSheet(vm: AssistViewModel, f: GuidedFixState) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(f.procedure.title.uppercase(), color = Palette.Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp, modifier = Modifier.weight(1f))
        if (f.status != FixStatus.DONE) Text("Step ${f.stepNumber} of ${f.stepCount}", color = Palette.Accent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        repeat(f.stepCount) { i ->
            val done = f.status == FixStatus.DONE || i < f.stepIndex
            val current = f.status != FixStatus.DONE && i == f.stepIndex
            Box(
                Modifier.weight(1f).height(6.dp).clip(RoundedCornerShape(3.dp)).background(
                    when {
                        done -> Palette.AccentGradient
                        current -> Brush.horizontalGradient(listOf(Palette.Accent, Color(0x335EE0D3)))
                        else -> Brush.horizontalGradient(listOf(Color(0x1AFFFFFF), Color(0x1AFFFFFF)))
                    },
                ),
            )
        }
    }
    if (f.status == FixStatus.DONE) {
        val scale by androidx.compose.animation.core.animateFloatAsState(1f, androidx.compose.animation.core.spring(dampingRatio = 0.45f), label = "done")
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(
                Modifier.size(56.dp).scale(scale).clip(CircleShape).background(Palette.AccentGradient),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Filled.Check, null, tint = Palette.OnAccent, modifier = Modifier.size(30.dp)) }
            Column {
                Text("Fixed", color = Palette.Text, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold)
                Text(f.message ?: "", color = Palette.Muted, fontSize = 14.sp)
            }
        }
        PrimaryButton("Done", vm::closeFix, Modifier.fillMaxWidth())
        return
    }
    Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Box(
            Modifier.size(40.dp).clip(CircleShape).background(Palette.AccentGradient),
            contentAlignment = Alignment.Center,
        ) { Text("${f.stepNumber}", color = Palette.OnAccent, fontWeight = FontWeight.ExtraBold, fontSize = 18.sp) }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(f.step.title, color = Palette.Text, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold)
            Text(f.step.instruction, color = Palette.Muted, fontSize = 14.sp, lineHeight = 21.sp)
        }
    }
    // The movements the AR is acting out, in order.
    if (f.step.motions.isNotEmpty()) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            f.step.motions.forEachIndexed { i, m ->
                if (i > 0) Text("→", color = Palette.Faint, fontSize = 13.sp)
                Text(
                    m.label, color = Palette.Accent, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.clip(RoundedCornerShape(50)).background(Color(0x1F5EE0D3)).padding(horizontal = 10.dp, vertical = 5.dp),
                )
            }
        }
    }
    if (f.step.inHand) Text("Off the robot: follow the 3D model beside it.", color = Palette.Muted, fontSize = 12.sp)
    f.step.caution?.let { Text("⚠ $it", color = Palette.Warn, fontSize = 12.sp, lineHeight = 17.sp) }
    if (f.step.source.isNotBlank()) Text("Source: ${f.step.source}", color = Palette.Faint, fontSize = 11.sp, lineHeight = 15.sp)
    f.message?.let {
        val ok = f.status == FixStatus.VERIFYING
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(if (ok) Color(0x1F5EE0D3) else Palette.FaultBg).padding(12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(if (ok) Icons.Filled.Refresh else Icons.Filled.Warning, null, tint = if (ok) Palette.Accent else Palette.FaultSoft, modifier = Modifier.size(18.dp))
            Text(it, color = if (ok) Palette.Accent else Palette.FaultSoft, fontSize = 13.sp)
        }
    }
    if (f.status == FixStatus.VERIFYING) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Palette.Accent, trackColor = Color(0x1AFFFFFF))
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        SecondaryButton(if (f.stepIndex == 0) "Cancel" else "Back", { if (f.stepIndex == 0) vm.closeFix() else vm.previousStep() }, Modifier.weight(1f))
        val label = when {
            f.status == FixStatus.NEEDS_HELP -> "Try again"
            f.step.verification == Verification.DEVICE_SELF_TEST -> if (f.status == FixStatus.RETRY) "Test again" else "Run test"
            f.step.verification == Verification.DEVICE_RESTART -> if (f.status == FixStatus.RETRY) "Restart again" else "Restart robot"
            else -> "Next step"
        }
        PrimaryButton(label, vm::completeStep, Modifier.weight(2f), enabled = f.status != FixStatus.VERIFYING)
    }
    if (f.status == FixStatus.NEEDS_HELP) {
        SecondaryButton("Request Expert Assistance", { vm.startOwnerSession(asTablet = false, code = null) }, Modifier.fillMaxWidth(), icon = Icons.Filled.Call)
    }
    if (f.step.orientation == RobotOrientation.FLIPPED && f.step.cue != ArCue.FLIP_ROBOT) {
        Text("Tip: keep the robot on a towel so the top doesn't scratch.", color = Palette.Faint, fontSize = 12.sp)
    }
}

/**
 * Hooks the AR view to the live call: streams the screen exactly as the technician sees it
 * (camera, 3D drawing, labels and panels) at about 720p and up to 24 frames a second, records the camera pose for
 * each streamed frame, and turns the expert's taps and drawings into marks in the room.
 */
@Composable
private fun LiveCallBridge(vm: AssistViewModel, renderer: ArRenderer, packet: OverlayPacket, view: android.view.SurfaceView?, labels: StreamLabels) {
    val call by vm.call.collectAsState()
    val latest = androidx.compose.runtime.rememberUpdatedState(packet)
    DisposableEffect(renderer, call) {
        renderer.frameSink = null
        renderer.onMark = { point, label -> vm.markOnRobot(point, label) }
        renderer.onSketch = { sketch -> vm.placeSketch(sketch) }
        renderer.onSketchMissed = { android.os.Handler(android.os.Looper.getMainLooper()).post { vm.sketchMissed() } }
        onDispose { }
    }
    LaunchedEffect(call, view) {
        val c = call ?: return@LaunchedEffect
        val v = view ?: return@LaunchedEffect
        // About 720p at up to 24 frames a second, so the expert can read small parts and labels.
        val capture = com.spatialremoteassist.app.ar.ScreenCapture(
            targetWidth = com.spatialremoteassist.app.call.VideoQuality.streamWidth(v.width, v.height),
        )
        try {
            while (true) {
                val started = System.nanoTime()
                capture.capture(v, width = com.spatialremoteassist.app.call.VideoQuality.streamWidth(v.width, v.height), decorate = labels::paint, overlay = renderer.guidance?.view)?.let { (buf, w, h) ->
                    val id = renderer.markVideoFrame()
                    val status = latest.value.status
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                        c.frameSink.onFrame(buf, w, h, System.nanoTime())
                        c.sendOverlay(OverlayPacket(status, emptyList(), frameId = id))
                    }
                }
                val spent = (System.nanoTime() - started) / 1_000_000
                kotlinx.coroutines.delay((1000L / com.spatialremoteassist.app.call.VideoQuality.FPS - spent).coerceAtLeast(8))
            }
        } finally {
            capture.release()
        }
    }
    LaunchedEffect(renderer) {
        vm.markRequests.collect { m -> renderer.requestMark(m.u, m.v, m.label) }
    }
    LaunchedEffect(renderer) {
        vm.sketchRequests.collect { r -> renderer.requestSketch(r) }
    }
}

/** Viewfinder while the app looks for the robot: corner brackets and a sweeping scan line. */
@Composable
private fun ScanReticle(found: Boolean) {
    val t = androidx.compose.animation.core.rememberInfiniteTransition(label = "scan")
    val sweep by t.animateFloat(
        0f, 1f,
        androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(1600), androidx.compose.animation.core.RepeatMode.Reverse),
        label = "sweep",
    )
    val color = if (found) Palette.Accent else Color.White
    Canvas(Modifier.fillMaxSize()) {
        val side = minOf(size.width, size.height) * 0.62f
        val left = (size.width - side) / 2; val top = (size.height - side) / 2 - size.height * 0.04f
        val arm = side * 0.16f
        val w = 5f
        val cap = androidx.compose.ui.graphics.StrokeCap.Round
        val c = color.copy(alpha = 0.9f)
        fun o(x: Float, y: Float) = androidx.compose.ui.geometry.Offset(x, y)
        listOf(o(left, top) to (1f to 1f), o(left + side, top) to (-1f to 1f), o(left, top + side) to (1f to -1f), o(left + side, top + side) to (-1f to -1f))
            .forEach { (p, d) ->
                drawLine(c, p, o(p.x + arm * d.first, p.y), w, cap)
                drawLine(c, p, o(p.x, p.y + arm * d.second), w, cap)
            }
        if (!found) {
            val y = top + side * sweep
            drawLine(
                androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(Color.Transparent, Palette.Accent.copy(alpha = 0.7f), Color.Transparent), left, left + side),
                o(left + 8f, y), o(left + side - 8f, y), 3f,
            )
        }
    }
}

/** The two scanning steps, with progress: 1 floor, 2 robot. */
@Composable
private fun ScanSteps(step: Int, floor: Float, robot: Float, modifier: Modifier = Modifier) {
    Row(
        modifier.clip(RoundedCornerShape(18.dp)).background(Palette.Scrim).padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ScanStep(1, "Scan floor", done = step >= 2, active = step <= 1, progress = floor)
        Box(Modifier.width(22.dp).height(2.dp).background(if (step >= 2) Palette.Accent else Palette.Line))
        ScanStep(2, "Scan robot", done = false, active = step == 2, progress = robot)
    }
}

@Composable
private fun ScanStep(n: Int, label: String, done: Boolean, active: Boolean, progress: Float) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(
            Modifier.size(24.dp).clip(CircleShape)
                .background(if (done) Palette.Accent else if (active) Palette.Accent.copy(alpha = 0.25f) else Palette.Card),
            contentAlignment = Alignment.Center,
        ) {
            Text(if (done) "✓" else "$n", color = if (done) Palette.OnAccent else Palette.Text, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold)
        }
        Column {
            Text(label, color = if (active || done) Palette.Text else Palette.Muted, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            if (active) {
                val p by androidx.compose.animation.core.animateFloatAsState(progress.coerceIn(0f, 1f), label = "scan")
                Box(Modifier.padding(top = 4.dp).width(84.dp).height(3.dp).clip(RoundedCornerShape(2.dp)).background(Palette.Line)) {
                    Box(Modifier.fillMaxWidth(p.coerceAtLeast(0.06f)).height(3.dp).background(Palette.Accent))
                }
            }
        }
    }
}

/**
 * "Record for support": 20 seconds of what the AR sees (camera, depth, tracking) saved to one file
 * and shared, so a problem in the field can be replayed and fixed without the device.
 */
@Composable
private fun RecordForSupport(renderer: ArRenderer, modifier: Modifier = Modifier) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val left by renderer.recordingLeft.collectAsState()
    var saving by remember { mutableStateOf(false) }
    val recording = left > 0 || saving
    Row(
        modifier.clip(RoundedCornerShape(50)).background(Palette.Scrim)
            .clickable(enabled = !recording) {
                saving = true
                val dir = java.io.File(context.filesDir, "reports").apply { mkdirs() }
                val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date())
                renderer.startRecording(java.io.File(dir, "BSG-XR-support-$stamp.zip")) { file ->
                    saving = false
                    if (file == null) return@startRecording
                    runCatching {
                        val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.reports", file)
                        val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                            type = "application/zip"
                            putExtra(android.content.Intent.EXTRA_STREAM, uri)
                            putExtra(android.content.Intent.EXTRA_SUBJECT, "BSG XR AR recording for support")
                            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        context.startActivity(android.content.Intent.createChooser(send, "Share the AR recording"))
                    }
                }
            }
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(Modifier.size(9.dp).clip(CircleShape).background(Palette.Fault))
        Text(
            when { left > 0 -> "Recording · ${left}s"; saving -> "Saving…"; else -> "Record for support" },
            color = Palette.Text, fontSize = 12.sp, fontWeight = FontWeight.Bold,
        )
    }
}

/**
 * An animated hand at the exact point of the current movement: it comes down and presses
 * (buttons, the emergency switch), lifts the part along its way out, or pushes it in until it
 * clicks. Drawn over the AR view; the 3D ghost part and arrow show the same movement in the room.
 */
@Composable
private fun GuideHand(g: com.spatialremoteassist.app.ar.GuideCue) {
    if (!g.at.visible) return
    val density = androidx.compose.ui.platform.LocalDensity.current
    val kind = g.kind
    val press = kind == com.spatialremoteassist.core.guide.MotionKind.PRESS || kind == com.spatialremoteassist.core.guide.MotionKind.SWITCH
    val moves = kind in setOf(
        com.spatialremoteassist.core.guide.MotionKind.LIFT_OUT, com.spatialremoteassist.core.guide.MotionKind.DETACH,
        com.spatialremoteassist.core.guide.MotionKind.OPEN_LID, com.spatialremoteassist.core.guide.MotionKind.PICK_UP,
        com.spatialremoteassist.core.guide.MotionKind.CLICK_IN, com.spatialremoteassist.core.guide.MotionKind.PUSH_IN,
    )
    if (!press && !moves && kind != com.spatialremoteassist.core.guide.MotionKind.WIPE) return
    val p = g.progress
    val lift = with(density) { 46.dp.toPx() }
    val (x, y) = when {
        // Down onto the point, press at ~60%, hold.
        press -> g.at.x to g.at.y - lift * (1f - (p / 0.6f).coerceIn(0f, 1f))
        moves -> {
            val inward = kind == com.spatialremoteassist.core.guide.MotionKind.CLICK_IN || kind == com.spatialremoteassist.core.guide.MotionKind.PUSH_IN
            // The hand carries the part: from its place out along the way (or in, to its place).
            val k = if (inward) p else p
            val fx = if (inward) g.to.x + (g.at.x - g.to.x) * k else g.at.x + (g.to.x - g.at.x) * k
            val fy = if (inward) g.to.y + (g.at.y - g.to.y) * k else g.at.y + (g.to.y - g.at.y) * k
            fx to fy
        }
        else -> g.at.x + kotlin.math.sin(System.nanoTime() / 1e9f * 6f) * with(density) { 18.dp.toPx() } to g.at.y
    }
    val pressed = press && p >= 0.6f
    val emoji = if (press) "👇" else "✋"
    val size = 40.sp
    Box(Modifier.fillMaxSize()) {
        Text(
            emoji, fontSize = size,
            modifier = Modifier
                .offset { androidx.compose.ui.unit.IntOffset((x - with(density) { 20.dp.toPx() }).toInt(), (y - with(density) { 44.dp.toPx() }).toInt()) }
                .scale(if (pressed) 0.88f else 1f),
        )
    }
}

/**
 * The technician's side of expert-led guidance: the step the expert pushed (accept or not), then
 * the step itself with Done / Need help, then waiting for the expert's (or the robot's) confirmation.
 * If the expert drops out, everything waits until they are back.
 */
@Composable
private fun ExpertGuideSheet(vm: AssistViewModel, g: com.spatialremoteassist.core.session.GuidanceState, expertOnline: Boolean) {
    val procedure = g.procedureId?.let { com.spatialremoteassist.core.guide.RepairProcedures.byId(it) } ?: return
    val step = procedure.steps.getOrNull(g.stepIndex) ?: return
    val sending by vm.guideSending.collectAsState()
    val noResponse by vm.guideNoResponse.collectAsState()
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(procedure.title.uppercase(), color = Palette.Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp, modifier = Modifier.weight(1f))
        Text("Step ${g.stepIndex + 1} of ${procedure.steps.size}", color = Palette.Accent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        procedure.steps.indices.forEach { i ->
            val color = when {
                i in g.confirmedSteps -> Palette.Accent
                i == g.stepIndex -> Palette.Warn
                else -> Color(0x1AFFFFFF)
            }
            Box(Modifier.weight(1f).height(6.dp).clip(RoundedCornerShape(3.dp)).background(color))
        }
    }
    if (!expertOnline) {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Palette.FaultBg).padding(12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            CircularProgressIndicator(Modifier.size(16.dp), color = Palette.FaultSoft, strokeWidth = 2.dp)
            Text("Waiting for the expert to reconnect… The steps continue when they're back.", color = Palette.FaultSoft, fontSize = 13.sp)
        }
    }
    val canAct = expertOnline && !sending
    when (g.status) {
        com.spatialremoteassist.core.session.GuideStatus.PUSHED -> {
            Text("Expert asks you to:", color = Palette.Muted, fontSize = 13.sp)
            Text(step.title, color = Palette.Text, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold)
            Text(step.instruction, color = Palette.Muted, fontSize = 14.sp, lineHeight = 21.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SecondaryButton("Not now", vm::declineStep, Modifier.weight(1f), enabled = canAct)
                PrimaryButton("Accept", vm::acceptStep, Modifier.weight(2f), enabled = canAct, icon = Icons.Filled.PlayArrow)
            }
        }
        com.spatialremoteassist.core.session.GuideStatus.DECLINED -> Text("You declined this step. The expert can send it again.", color = Palette.Muted, fontSize = 14.sp)
        com.spatialremoteassist.core.session.GuideStatus.IN_PROGRESS, com.spatialremoteassist.core.session.GuideStatus.NEEDS_HELP, com.spatialremoteassist.core.session.GuideStatus.CHECK_FAILED -> {
            Text(step.title, color = Palette.Text, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold)
            Text(step.instruction, color = Palette.Muted, fontSize = 14.sp, lineHeight = 21.sp)
            if (step.motions.isNotEmpty()) Text("AR shows: " + step.motions.joinToString(" → ") { it.label }, color = Palette.Accent, fontSize = 12.sp)
            step.caution?.let { Text("⚠ $it", color = Palette.Warn, fontSize = 12.sp) }
            if (g.status == com.spatialremoteassist.core.session.GuideStatus.NEEDS_HELP) Text("You asked the expert for help. They'll guide you on the call.", color = Palette.Warn, fontSize = 13.sp)
            if (g.status == com.spatialremoteassist.core.session.GuideStatus.CHECK_FAILED) Text("The robot's check failed${g.detail?.let { ": $it" } ?: ""}. Try the step again, then tap Done.", color = Palette.FaultSoft, fontSize = 13.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SecondaryButton("Need help", vm::stepNeedHelp, Modifier.weight(1f), enabled = canAct && g.status != com.spatialremoteassist.core.session.GuideStatus.NEEDS_HELP)
                PrimaryButton("Done", vm::stepDone, Modifier.weight(2f), enabled = canAct, icon = Icons.Filled.Check)
            }
            if (step.source.isNotBlank()) Text("Source: ${step.source}", color = Palette.Faint, fontSize = 11.sp)
        }
        com.spatialremoteassist.core.session.GuideStatus.DONE -> WaitingRow("Waiting for the expert to confirm “${step.title}”…")
        com.spatialremoteassist.core.session.GuideStatus.CHECKING -> WaitingRow("The robot is checking the fix…")
        com.spatialremoteassist.core.session.GuideStatus.CONFIRMED -> Text("✓ Confirmed: ${step.title}. Waiting for the expert's next step.", color = Palette.Accent, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        else -> Unit
    }
    if (sending) Text("Sending…", color = Palette.Faint, fontSize = 12.sp)
    if (noResponse) Text("No answer from the session yet. Check the connection, then try again.", color = Palette.FaultSoft, fontSize = 12.sp)
}

@Composable
private fun WaitingRow(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        CircularProgressIndicator(Modifier.size(18.dp), color = Palette.Accent, strokeWidth = 2.dp)
        Text(text, color = Palette.Text, fontSize = 14.sp)
    }
}
