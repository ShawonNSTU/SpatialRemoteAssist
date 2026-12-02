package com.spatialremoteassist.app.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.spatialremoteassist.app.Screen
import com.spatialremoteassist.core.model.OperatingState
import com.spatialremoteassist.core.model.RobotError
import com.spatialremoteassist.core.model.RobotPart
import com.spatialremoteassist.core.model.RobotSnapshot
import com.spatialremoteassist.core.virtual.VirtualFault

@Composable
fun HomeScreen(vm: AssistViewModel, navigate: (Screen) -> Unit) {
    if (vm.isExpertApp) ExpertHome(vm, navigate) else OwnerHome(vm, navigate)
}

@Composable
private fun OwnerHome(vm: AssistViewModel, navigate: (Screen) -> Unit) {
    val snapshot by vm.snapshot.collectAsState()
    val diagnosis by vm.diagnosis.collectAsState()
    val error by vm.error.collectAsState()
    var joinGuide by remember { mutableStateOf(false) }
    val mic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }

    HomeColumn {
        Header(
            eyebrow = snapshot?.room?.takeIf { it.isNotBlank() } ?: "Robot care",
            title = "BSG XR Assist",
            subtitle = "Spatial AR diagnosis and remote expert help",
            initial = "T",
        )

        RobotHero(snapshot, diagnosis?.headline, diagnosis?.primary?.percent)

        error?.let { ErrorLine(it, vm::dismissError) }

        PrimaryButton("Diagnose in AR", { navigate(Screen.AR) }, Modifier.fillMaxWidth(), icon = AppIcons.ViewInAr)

        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ActionTile(
                "Expert assistance", "Live AR video and voice with a remote expert", Icons.Filled.Call,
                onClick = {
                    mic.launch(Manifest.permission.RECORD_AUDIO)
                    vm.startOwnerSession(asTablet = false, code = null)
                    navigate(Screen.AR)
                },
                modifier = Modifier.weight(1f), accent = Palette.Accent,
            )
            ActionTile(
                "Replay & health", "Where it got stuck, part wear, sound check", Icons.Filled.DateRange,
                onClick = { navigate(Screen.REPLAY) }, modifier = Modifier.weight(1f), accent = Palette.Blue,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ActionTile(
                "Service reports", "Saved resolution notes", Icons.Filled.List,
                onClick = { navigate(Screen.REPORTS) }, modifier = Modifier.weight(1f), accent = Palette.Warn,
            )
            ActionTile(
                "Guide screen", "Use this tablet as a second screen", Icons.Filled.Share,
                onClick = { joinGuide = true }, modifier = Modifier.weight(1f), accent = Color(0xFFB794F6),
            )
        }

        ArModePicker(vm)
        if (vm.canPickScenario) ScenarioPicker(vm)
        Spacer(Modifier.height(8.dp))
    }

    if (joinGuide) {
        JoinDialog(
            title = "Join as guide screen",
            onDismiss = { joinGuide = false },
            onJoin = { code, address ->
                joinGuide = false
                vm.startOwnerSession(asTablet = true, code = code, manualAddress = address)
                navigate(Screen.DASHBOARD)
            },
        )
    }
}

@Composable
private fun Header(eyebrow: String, title: String, subtitle: String, initial: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Icon(Icons.Filled.LocationOn, null, tint = Palette.Muted, modifier = Modifier.size(14.dp))
                Text(eyebrow, color = Palette.Muted, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            }
            GradientTitle(title, 30)
            Text(subtitle, color = Palette.Muted, fontSize = 14.sp)
        }
        Box(
            Modifier.size(44.dp).clip(CircleShape).background(Palette.AccentGradient),
            contentAlignment = Alignment.Center,
        ) { Text(initial, color = Palette.OnAccent, fontWeight = FontWeight.ExtraBold, fontSize = 18.sp) }
    }
}

@Composable
private fun RobotHero(s: RobotSnapshot?, headline: String?, confidence: Int?) {
    val fault = s != null && s.error != RobotError.NONE
    GlassCard(Modifier.fillMaxWidth(), shape = RoundedCornerShape(28.dp), padding = 20.dp) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            RobotBadge(fault = fault, size = 96.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(s?.label ?: "Robot vacuum", color = Palette.Text, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold)
                when {
                    s == null -> Pill("Connecting…", Palette.Muted, Palette.Card, live = true)
                    fault -> Pill("${stateText(s.state)} · Error ${s.error.code}", Palette.Fault, Palette.FaultBg, live = true)
                    else -> Pill(stateText(s.state), Palette.Accent, Color(0x1F5EE0D3), live = s.state == OperatingState.CLEANING)
                }
                if (s != null) {
                    Text(
                        "Firmware ${s.firmwareVersion}${if (s.firmwareUpdateAvailable) " · update ready" else ""}",
                        color = Palette.Faint, fontSize = 12.sp,
                    )
                }
            }
        }
        AnimatedVisibility(fault && headline != null, enter = fadeIn() + slideInVertically { it / 2 }) {
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
                    .background(Brush.horizontalGradient(listOf(Color(0x33FF6B5E), Color(0x14FF3D7F))))
                    .border(1.dp, Color(0x40FF6B5E), RoundedCornerShape(18.dp))
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(Icons.Filled.Warning, null, tint = Palette.FaultSoft, modifier = Modifier.size(22.dp))
                Column(Modifier.weight(1f)) {
                    Text(headline.orEmpty(), color = Palette.Text, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    Text(
                        listOfNotNull(s?.error?.title, confidence?.let { "AI confidence $it%" }).joinToString(" · "),
                        color = Palette.FaultSoft, fontSize = 12.sp,
                    )
                }
            }
        }
        if (s != null) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                RingGauge(s.batteryPercent / 100f, "${s.batteryPercent}%", "Battery", Palette.Accent)
                RingGauge(s.suctionPercent / 100f, "${s.suctionPercent}%", "Suction", Palette.Blue)
                val brush = s.wearOf(RobotPart.MAIN_BRUSH) ?: 100
                RingGauge(brush / 100f, "$brush%", "Brush life", if (brush < 15) Palette.Fault else Palette.Warn)
            }
        }
    }
}

private val scenarios = listOf(
    VirtualFault.OBSTACLE to "Object in its path",
    VirtualFault.BRUSH_TANGLE to "Brush jammed",
    VirtualFault.WHEEL_HAIR to "Hair on a wheel",
    VirtualFault.CAMERA_BLOCKED to "Camera blocked",
    VirtualFault.FILTER_CLOGGED to "Filter clogged",
    VirtualFault.NONE to "No fault",
)

/** Step 1 of the demo: choose what goes wrong with the (virtual) robot. */
@Composable
private fun ScenarioPicker(vm: AssistViewModel) {
    val current by vm.scenario.collectAsState()
    GlassCard(Modifier.fillMaxWidth(), padding = 16.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "DEMO SCENARIO", color = Palette.Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                letterSpacing = 1.4.sp, modifier = Modifier.weight(1f),
            )
            Text("Robot's simulated issue", color = Palette.Faint, fontSize = 12.sp)
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            scenarios.forEach { (fault, label) -> Chip(label, current == fault) { vm.selectScenario(fault) } }
        }
    }
}

@Composable
private fun Chip(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.clip(RoundedCornerShape(50))
            .then(if (selected) Modifier.background(Palette.AccentGradient) else Modifier.background(Palette.Card))
            .border(1.dp, if (selected) Color.Transparent else Palette.Line, RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 9.dp),
    ) {
        Text(
            label, color = if (selected) Palette.OnAccent else Palette.Text, fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.Medium,
        )
    }
}

/** Real robot in front of you (AR outlines fitted to it) or a full 3D model (no robot needed). */
@Composable
private fun ArModePicker(vm: AssistViewModel) {
    val model by vm.virtualModel.collectAsState()
    GlassCard(Modifier.fillMaxWidth(), padding = 16.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "AR MODE", color = Palette.Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                letterSpacing = 1.4.sp, modifier = Modifier.weight(1f),
            )
            Text(if (model) "No robot needed" else "Locks on to the marker on the robot", color = Palette.Faint, fontSize = 12.sp)
        }
        val context = androidx.compose.ui.platform.LocalContext.current
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Chip("Real robot", !model) { vm.setVirtualModel(false) }
            Chip("3D model", model) { vm.setVirtualModel(true) }
            Spacer(Modifier.weight(1f))
            if (!model) Chip("Print marker", false) { shareMarker(context) }
        }
        if (!model) {
            val store = remember { com.spatialremoteassist.app.ar.RobotTopStore(context) }
            var learned by remember { mutableStateOf(store.hasImage && store.yawOffset != null) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (learned) "This robot is learned: it's recognised by its lid, no marker needed."
                    else "First time: look down at the robot, tap its middle, fit and Lock. The app learns its lid.",
                    color = Palette.Muted, fontSize = 12.sp, modifier = Modifier.weight(1f),
                )
                if (learned) Chip("Re-learn", false) { store.clear(); learned = false }
            }
        }
    }
}

@Composable
private fun ExpertHome(vm: AssistViewModel, navigate: (Screen) -> Unit) {
    val joining by vm.joining.collectAsState()
    val session by vm.session.collectAsState()
    val error by vm.error.collectAsState()
    var code by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    var showAddress by remember { mutableStateOf(false) }
    val mic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }

    LaunchedEffect(session != null) { if (session != null) navigate(Screen.DASHBOARD) }

    HomeColumn {
        Header("Remote support desk", "BSG XR Expert", "Guide technicians through their camera, in AR", "E")
        GlassCard(Modifier.fillMaxWidth(), shape = RoundedCornerShape(28.dp), padding = 22.dp) {
            Text("Join a session", color = Palette.Text, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold)
            Text("Enter the 6-digit code shown on the technician's phone.", color = Palette.Muted, fontSize = 14.sp)
            CodeBoxes(code) { code = it }
            OutlinedTextField(
                name, { name = it.take(40) }, Modifier.fillMaxWidth(), label = { Text("Your name") }, singleLine = true,
                leadingIcon = { Icon(Icons.Filled.Person, null, tint = Palette.Muted) },
            )
            if (showAddress) {
                OutlinedTextField(
                    address, { address = it.take(60) }, Modifier.fillMaxWidth(),
                    label = { Text("Phone's address, e.g. 192.168.1.23") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                )
            } else {
                TextButton(onClick = { showAddress = true }) { Text("Can't find the session? Enter its address", color = Palette.Accent) }
            }
            if (joining) {
                Text("Looking for the session on this Wi-Fi…", color = Palette.Muted, fontSize = 13.sp)
                LinearProgressIndicator(Modifier.fillMaxWidth(), color = Palette.Accent, trackColor = Color(0x1AFFFFFF))
            }
            PrimaryButton("Join session", {
                mic.launch(Manifest.permission.RECORD_AUDIO)
                vm.joinAsExpert(code, name, address)
            }, Modifier.fillMaxWidth(), enabled = code.length == 6 && !joining, icon = Icons.Filled.Call)
        }
        error?.let { ErrorLine(it, vm::dismissError) }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            FeatureNote("Live AR video", "See exactly what the technician sees, with the robot's labels.", Modifier.weight(1f))
            FeatureNote("Spatial drawing", "Circles and arrows stick to the real floor and walls.", Modifier.weight(1f))
        }
    }
}

@Composable
private fun FeatureNote(title: String, body: String, modifier: Modifier) {
    GlassCard(modifier, padding = 14.dp) {
        Text(title, color = Palette.Text, fontWeight = FontWeight.Bold, fontSize = 14.sp)
        Text(body, color = Palette.Muted, fontSize = 12.sp, lineHeight = 16.sp)
    }
}

/** Six large digit boxes over a single hidden text field. */
@Composable
private fun CodeBoxes(code: String, onChange: (String) -> Unit) {
    BasicTextField(
        value = code,
        onValueChange = { v -> onChange(v.filter { it.isDigit() }.take(6)) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
        modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Session code" },
        textStyle = TextStyle(color = Color.Transparent),
        decorationBox = { inner ->
            Box {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    repeat(6) { i ->
                        val ch = code.getOrNull(i)?.toString() ?: ""
                        val active = i == code.length
                        Box(
                            Modifier.weight(1f).height(58.dp).clip(RoundedCornerShape(14.dp)).background(Palette.Card)
                                .border(if (active) 2.dp else 1.dp, if (active) Palette.Accent else Palette.Line, RoundedCornerShape(14.dp)),
                            contentAlignment = Alignment.Center,
                        ) { Text(ch, color = Palette.Text, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold, textAlign = TextAlign.Center) }
                    }
                }
                Box(Modifier.size(1.dp)) { inner() }
            }
        },
    )
}

@Composable
private fun HomeColumn(content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(Modifier.widthIn(max = 600.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) { content() }
    }
}

@Composable
private fun ErrorLine(text: String, onDismiss: () -> Unit) {
    GlassCard(Modifier.fillMaxWidth(), padding = 12.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Warning, null, tint = Palette.FaultSoft, modifier = Modifier.size(18.dp))
            Text(text, color = Palette.FaultSoft, fontSize = 13.sp, modifier = Modifier.weight(1f).padding(start = 10.dp))
            TextButton(onClick = onDismiss) { Text("OK") }
        }
    }
}

@Composable
private fun JoinDialog(title: String, onDismiss: () -> Unit, onJoin: (String, String) -> Unit) {
    var code by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Palette.Surface,
        shape = RoundedCornerShape(28.dp),
        title = { Text(title, color = Palette.Text, fontWeight = FontWeight.ExtraBold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                CodeBoxes(code) { code = it }
                OutlinedTextField(
                    address, { address = it.take(60) },
                    label = { Text("Phone's address (only if not found)") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                )
            }
        },
        confirmButton = { TextButton(onClick = { onJoin(code, address) }, enabled = code.length == 6) { Text("Join") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

fun stateText(s: OperatingState) = when (s) {
    OperatingState.IDLE -> "Idle"
    OperatingState.CLEANING -> "Cleaning"
    OperatingState.RETURNING -> "Returning to dock"
    OperatingState.CHARGING -> "Charging"
    OperatingState.PAUSED -> "Paused"
    OperatingState.ERROR -> "Stopped"
    OperatingState.SELF_TEST -> "Running a self-test"
    OperatingState.UPDATING -> "Updating firmware"
}
