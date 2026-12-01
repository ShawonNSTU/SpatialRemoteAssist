package com.spatialremoteassist.app.ui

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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.spatialremoteassist.app.Screen
import com.spatialremoteassist.core.model.OperatingState
import com.spatialremoteassist.core.model.RobotError

private enum class JoinMode { EXPERT, OWNER_TABLET }

@Composable
fun HomeScreen(vm: AssistViewModel, navigate: (Screen) -> Unit) {
    val snapshot by vm.snapshot.collectAsState()
    val error by vm.error.collectAsState()
    val session by vm.session.collectAsState()
    val isTablet = LocalConfiguration.current.smallestScreenWidthDp >= 600
    var joinMode by remember { mutableStateOf<JoinMode?>(null) }
    var waitingForSession by remember { mutableStateOf(false) }

    LaunchedEffect(session?.code, waitingForSession) {
        if (waitingForSession && session != null) {
            waitingForSession = false
            navigate(if (isTablet) Screen.DASHBOARD else Screen.AR)
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(Modifier.widthIn(max = 560.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("AR Care", color = Palette.Text, fontSize = 26.sp, fontWeight = FontWeight.Bold)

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

            error?.let { Text(it, color = Palette.FaultSoft, fontSize = 14.sp) }

            PrimaryButton("Diagnose in AR", { navigate(Screen.AR) }, Modifier.fillMaxWidth())
            SecondaryButton("Stuck-spot replay & part health", { navigate(Screen.REPLAY) }, Modifier.fillMaxWidth())
            SecondaryButton("Get live help from an expert", {
                waitingForSession = true
                vm.startOwnerSession(asTablet = isTablet, code = null)
            }, Modifier.fillMaxWidth())

            Spacer(Modifier.height(8.dp))
            Text("Joining a session", color = Palette.Muted, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            SecondaryButton("Use this device as the guide screen", { joinMode = JoinMode.OWNER_TABLET }, Modifier.fillMaxWidth())
            SecondaryButton("Join as Samsung expert", { joinMode = JoinMode.EXPERT }, Modifier.fillMaxWidth())
        }
    }

    joinMode?.let { mode ->
        JoinDialog(
            expert = mode == JoinMode.EXPERT,
            onDismiss = { joinMode = null },
            onJoin = { code, name ->
                joinMode = null
                if (mode == JoinMode.EXPERT) vm.joinAsExpert(code, name) else vm.startOwnerSession(asTablet = true, code = code)
                navigate(Screen.DASHBOARD)
            },
        )
    }
}

@Composable
private fun JoinDialog(expert: Boolean, onDismiss: () -> Unit, onJoin: (String, String) -> Unit) {
    var code by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Palette.Surface,
        title = { Text(if (expert) "Join as expert" else "Join as guide screen", color = Palette.Text) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = code,
                    onValueChange = { v -> code = v.filter { it.isDigit() }.take(6) },
                    label = { Text("6-digit session code") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    singleLine = true,
                )
                if (expert) OutlinedTextField(value = name, onValueChange = { name = it.take(40) }, label = { Text("Your name") }, singleLine = true)
            }
        },
        confirmButton = { TextButton(onClick = { onJoin(code, name) }, enabled = code.length == 6) { Text("Join") } },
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
