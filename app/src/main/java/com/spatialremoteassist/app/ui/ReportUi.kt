package com.spatialremoteassist.app.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.spatialremoteassist.core.session.ReportWriter
import com.spatialremoteassist.core.session.ServiceReport

/** Step 8: review the auto-written resolution note, add a line, save (and share). */
@Composable
fun ReportDialog(vm: AssistViewModel, draft: ServiceReport) {
    val context = LocalContext.current
    var note by remember(draft.id) { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = vm::cancelReport,
        containerColor = Palette.Surface,
        title = { Text("Resolution note", color = Palette.Text) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Snapshot(vm, draft.id)
                ReportBody(draft)
                OutlinedTextField(
                    note, { note = it.take(500) }, Modifier.fillMaxWidth(),
                    label = { Text("Your note (optional)") },
                    placeholder = { Text("e.g. Cable tucked behind the sofa") },
                )
            }
        },
        confirmButton = {
            Row {
                TextButton(onClick = {
                    val final = draft.copy(note = note.trim())
                    context.startActivity(vm.shareIntent(final))
                    vm.saveReport(note)
                }) { Text("Save & share") }
                TextButton(onClick = { vm.saveReport(note) }) { Text("Save") }
            }
        },
        dismissButton = { TextButton(onClick = vm::cancelReport) { Text("Back") } },
    )
}

/** Expert: the technician's saved note arrives at the end of the session. */
@Composable
fun ReceivedReportDialog(report: ServiceReport, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Palette.Surface,
        title = { Text("Session closed by the technician", color = Palette.Text) },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) { ReportBody(report) } },
        confirmButton = { TextButton(onClick = onDismiss) { Text("OK") } },
    )
}

@Composable
private fun ReportBody(r: ServiceReport) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Pill(if (r.resolved) "Resolved" else "Follow-up needed", if (r.resolved) Palette.Accent else Palette.Warn, Palette.Card)
        Text("${r.robot} · ${r.location}", color = Palette.Text, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
        Text("Issue: ${r.issue}", color = Palette.Muted, fontSize = 13.sp)
        Text("Cause: ${r.cause}", color = Palette.Muted, fontSize = 13.sp)
        Text("What was done", color = Palette.Text, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
        r.actions.forEach { Text("• $it", color = Palette.Text, fontSize = 13.sp) }
        Text(r.outcome, color = if (r.resolved) Palette.Accent else Palette.Warn, fontSize = 13.sp)
        if (r.note.isNotBlank()) Text("Note: ${r.note}", color = Palette.Text, fontSize = 13.sp)
    }
}

@Composable
private fun Snapshot(vm: AssistViewModel, id: String) {
    val file = vm.snapshotFileFor(id)
    val bitmap = remember(id, file.exists()) { if (file.exists()) BitmapFactory.decodeFile(file.path) else null }
    if (bitmap != null) {
        Image(
            bitmap.asImageBitmap(), contentDescription = "AR snapshot from the session",
            modifier = Modifier.fillMaxWidth().heightIn(max = 220.dp).clip(RoundedCornerShape(14.dp)),
            contentScale = ContentScale.Crop,
        )
    }
}

/** Saved service reports on this device. */
@Composable
fun ReportsScreen(vm: AssistViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val reports by vm.savedReports.collectAsState()
    LaunchedEffect(Unit) { vm.refreshReports() }
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Palette.Text) }
            Text("Service reports", color = Palette.Text, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        }
        if (reports.isEmpty()) Text("No reports yet. They're saved when you end an expert session.", color = Palette.Muted)
        LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(reports, key = { it.id }) { r ->
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Palette.Surface).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Snapshot(vm, r.id)
                    Text(ReportWriter.toText(r).lines().take(2).joinToString("\n"), color = Palette.Muted, fontSize = 12.sp)
                    ReportBody(r)
                    TextButton(onClick = { context.startActivity(vm.shareIntent(r)) }) { Text("Share") }
                }
            }
        }
    }
}
