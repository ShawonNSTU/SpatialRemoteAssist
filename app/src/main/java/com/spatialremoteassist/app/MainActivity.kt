package com.spatialremoteassist.app

import android.os.Bundle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.spatialremoteassist.app.ui.ArDiagnosisScreen
import com.spatialremoteassist.app.ui.AppBackground
import com.spatialremoteassist.app.ui.AssistTheme
import com.spatialremoteassist.app.ui.AssistViewModel
import com.spatialremoteassist.app.ui.HomeScreen
import com.spatialremoteassist.app.ui.Palette
import com.spatialremoteassist.app.ui.ReplayScreen
import com.spatialremoteassist.app.ui.SessionDashboardScreen
import com.spatialremoteassist.app.ui.ReportsScreen
import com.spatialremoteassist.app.ui.ReceivedReportDialog
import androidx.compose.runtime.collectAsState

enum class Screen { HOME, AR, REPLAY, DASHBOARD, REPORTS }

class MainActivity : ComponentActivity() {
    private val vm: AssistViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashLog.install(applicationContext)
        val lastCrash = CrashLog.pending()
        enableEdgeToEdge()
        // Coming back after the screen was off: rejoin the session and bring the live video back.
        lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
            private var stopped = false
            override fun onStop(owner: androidx.lifecycle.LifecycleOwner) { stopped = true }
            override fun onStart(owner: androidx.lifecycle.LifecycleOwner) {
                if (stopped) { stopped = false; vm.onAppResumed() }
            }
        })
        // Keep the screen on while in a session, so the call isn't dropped mid-repair.
        lifecycleScope.launch {
            vm.session.collect { s ->
                if (s != null) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                else window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
        setContent {
            AssistTheme {
                var screen by rememberSaveable { mutableStateOf(Screen.HOME) }
                BackHandler(enabled = screen != Screen.HOME) { screen = Screen.HOME }
                AppBackground(Modifier.safeDrawingPadding()) {
                    when (screen) {
                        Screen.HOME -> HomeScreen(vm, navigate = { screen = it })
                        Screen.AR -> ArDiagnosisScreen(vm, onBack = { screen = Screen.HOME })
                        Screen.REPLAY -> ReplayScreen(vm, onBack = { screen = Screen.HOME })
                        Screen.DASHBOARD -> SessionDashboardScreen(vm, onBack = { vm.leaveSession(); screen = Screen.HOME })
                        Screen.REPORTS -> ReportsScreen(vm, onBack = { screen = Screen.HOME })
                    }
                    // The app closed unexpectedly last time: offer to share what happened.
                    var crash by rememberSaveable { mutableStateOf(lastCrash) }
                    crash?.let { text ->
                        androidx.compose.material3.AlertDialog(
                            onDismissRequest = { crash = null; CrashLog.clear() },
                            title = { androidx.compose.material3.Text("The app closed unexpectedly") },
                            text = { androidx.compose.material3.Text("Sorry about that. Share the error report so it can be fixed.\n\n" + text.lineSequence().drop(2).take(3).joinToString("\n")) },
                            confirmButton = {
                                androidx.compose.material3.TextButton(onClick = {
                                    val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                                        type = "text/plain"
                                        putExtra(android.content.Intent.EXTRA_SUBJECT, "BSG XR error report")
                                        putExtra(android.content.Intent.EXTRA_TEXT, CrashLog.report())
                                    }
                                    startActivity(android.content.Intent.createChooser(send, "Share error report"))
                                    crash = null; CrashLog.clear()
                                }) { androidx.compose.material3.Text("Share report") }
                            },
                            dismissButton = {
                                androidx.compose.material3.TextButton(onClick = { crash = null; CrashLog.clear() }) { androidx.compose.material3.Text("Dismiss") }
                            },
                        )
                    }
                    // Expert: the technician closed the session and shared the resolution note.
                    val received by vm.receivedReport.collectAsState()
                    received?.let { r ->
                        ReceivedReportDialog(r) {
                            vm.dismissReceivedReport()
                            vm.leaveSession()
                            screen = Screen.HOME
                        }
                    }
                }
            }
        }
    }
}
