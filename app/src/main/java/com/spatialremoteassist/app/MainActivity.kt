package com.spatialremoteassist.app

import android.os.Bundle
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
        enableEdgeToEdge()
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
