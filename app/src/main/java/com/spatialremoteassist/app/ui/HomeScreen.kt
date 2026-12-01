package com.spatialremoteassist.app.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.spatialremoteassist.app.Screen
import com.spatialremoteassist.core.model.OperatingState
import com.spatialremoteassist.core.model.RobotError
import com.spatialremoteassist.core.virtual.VirtualFault

@Composable
fun HomeScreen(vm: AssistViewModel, navigate: (Screen) -> Unit) {
    if (vm.isExpertApp) ExpertHome(vm, navigate) else OwnerHome(vm, navigate)
}

@Composable
private fun OwnerHome(vm: AssistViewModel, navigate: (Screen) -> Unit) {
    val snapshot by vm.snapshot.collectAsState()
    val error by vm.error.collectAsState()
    var joinGuide by remember { mutableStateOf(false) }
    // Microphone for voice on the call; the session starts either way.
    val mic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }

    HomeColumn {
        Text("BSG XR Assist", color = Palette.Text, fontSize = 26.sp, fontWeight = FontWeight.Bold)
        if (vm.canPickScenario) ScenarioPicker(vm)

        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(Palette.Surface).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val s = snapshot
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(s?.label ?: "Robot vacuum", color = Palette.Text, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    Text(
                        if (s == null) "Connecting…" else listOf(s.room, stateText(s.state)).filter { it.isNotBlank() }.joinToString(" · "),
                        color = Palette.Muted, fontSize = 14.sp,
                    )
                }
                if (s != null && s.error != RobotError.NONE) Pill("Error ${s.error.code}", Palette.Fault, Palette.FaultBg)
                else if (s != null) Pill(if (s.online) "Online" else "Offline", if (s.online) Palette.Accent else Palette.Muted, Palette.Card)
            }
            if (s != null) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatTile("Battery", "${s.batteryPercent}%", Modifier.weight(1f))
                StatTile("Suction", "${s.suctionPercent}%", Modifier.weight(1f))
                StatTile("Firmware", if (s.firmwareUpdateAvailable) "Update" else "Latest", Modifier.weight(1f),
                    if (s.firmwareUpdateAvailable) Palette.Warn else Palette.Text)
            }
            if (s != null && s.error != RobotError.NONE) {
                Text(s.error.title, color = Palette.FaultSoft, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            }
        }

        error?.let { ErrorLine(it, vm::dismissError) }

        PrimaryButton("Diagnose in AR", { navigate(Screen.AR) }, Modifier.fillMaxWidth())
        SecondaryButton("Stuck-spot replay & part health", { navigate(Screen.REPLAY) }, Modifier.fillMaxWidth())
        SecondaryButton("Request Expert Assistance", {
            mic.launch(Manifest.permission.RECORD_AUDIO)
            vm.startOwnerSession(asTablet = false, code = null)
            navigate(Screen.AR)
        }, Modifier.fillMaxWidth())
        SecondaryButton("Service reports", { navigate(Screen.REPORTS) }, Modifier.fillMaxWidth())

        Spacer(Modifier.height(8.dp))
        Text("Second screen", color = Palette.Muted, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        SecondaryButton("Use this tablet as the guide screen", { joinGuide = true }, Modifier.fillMaxWidth())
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
        Text("BSG XR Expert", color = Palette.Text, fontSize = 26.sp, fontWeight = FontWeight.Bold)
        Text("Join a technician's session with the 6-digit code shown on their phone.", color = Palette.Muted, fontSize = 15.sp)
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(Palette.Surface).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedTextField(
                value = code,
                onValueChange = { v -> code = v.filter { it.isDigit() }.take(6) },
                label = { Text("Session code") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(name, { name = it.take(40) }, Modifier.fillMaxWidth(), label = { Text("Your name") }, singleLine = true)
            if (showAddress) {
                OutlinedTextField(
                    address, { address = it.take(60) }, Modifier.fillMaxWidth(),
                    label = { Text("Phone's address, e.g. 192.168.1.23") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                )
            } else {
                TextButton(onClick = { showAddress = true }) { Text("Can't find the session? Enter its address") }
            }
            if (joining) {
                Text("Looking for the session on this Wi-Fi…", color = Palette.Muted, fontSize = 13.sp)
                LinearProgressIndicator(Modifier.fillMaxWidth(), color = Palette.Accent)
            }
            PrimaryButton("Join session", {
                mic.launch(Manifest.permission.RECORD_AUDIO)
                vm.joinAsExpert(code, name, address)
            }, Modifier.fillMaxWidth(), enabled = code.length == 6 && !joining)
        }
        error?.let { ErrorLine(it, vm::dismissError) }
    }
}

@Composable
private fun HomeColumn(content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(Modifier.widthIn(max = 560.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) { content() }
    }
}

@Composable
private fun ErrorLine(text: String, onDismiss: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(text, color = Palette.FaultSoft, fontSize = 14.sp, modifier = Modifier.weight(1f))
        TextButton(onClick = onDismiss) { Text("OK") }
    }
}

@Composable
private fun JoinDialog(title: String, onDismiss: () -> Unit, onJoin: (String, String) -> Unit) {
    var code by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Palette.Surface,
        title = { Text(title, color = Palette.Text) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = code,
                    onValueChange = { v -> code = v.filter { it.isDigit() }.take(6) },
                    label = { Text("6-digit session code") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    singleLine = true,
                )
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

private val scenarios = listOf(
    VirtualFault.OBSTACLE to "Stopped: object in its path",
    VirtualFault.BRUSH_TANGLE to "Main brush jammed",
    VirtualFault.WHEEL_HAIR to "Hair on a wheel",
    VirtualFault.CAMERA_BLOCKED to "Navigation camera blocked",
    VirtualFault.FILTER_CLOGGED to "Filter clogged",
    VirtualFault.NONE to "No fault",
)

/** Step 1 of the demo: choose what goes wrong with the (virtual) robot. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun ScenarioPicker(vm: AssistViewModel) {
    val current by vm.scenario.collectAsState()
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Palette.Card).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("Robot's simulated issue", color = Palette.Muted, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        androidx.compose.foundation.layout.FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            scenarios.forEach { (fault, label) ->
                androidx.compose.material3.FilterChip(
                    selected = current == fault,
                    onClick = { vm.selectScenario(fault) },
                    label = { Text(label) },
                )
            }
        }
    }
}
