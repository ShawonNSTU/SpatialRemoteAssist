package com.spatialremoteassist.app.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import com.spatialremoteassist.app.SpatialRemoteAssistApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/**
 * Renders the main screens to PNGs on the JVM (no device), to review the design:
 * ./gradlew :app:testOwnerDebugUnitTest :app:testExpertDebugUnitTest --tests '*ScreenshotTest*' -Proborazzi.record=true
 * Output: app/build/screens. ARCore and the camera don't exist here, so the AR screen shows its
 * built-in fallback (the live robot view) where the camera would be.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w400dp-h880dp-xxhdpi", application = SpatialRemoteAssistApp::class)
class ScreenshotTest {
    /** The Compose test activity is only in debug builds, so skip release runs before it starts. */
    @get:Rule(order = 0) val debugOnly = org.junit.rules.TestRule { base, _ ->
        object : org.junit.runners.model.Statement() {
            override fun evaluate() {
                assumeTrue(com.spatialremoteassist.app.BuildConfig.DEBUG)
                base.evaluate()
            }
        }
    }

    @get:Rule(order = 1) val compose = createComposeRule()

    private fun vm(): AssistViewModel {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        org.robolectric.Shadows.shadowOf(app).grantPermissions(android.Manifest.permission.CAMERA)
        return AssistViewModel(app)
    }

    private fun pump(ms: Int) {
        var t = 0
        while (t < ms) {
            ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)
            compose.mainClock.advanceTimeBy(100)
            Thread.sleep(5)
            t += 100
        }
    }

    private fun waitFor(maxMs: Int = 15_000, cond: () -> Boolean) {
        var t = 0
        while (!cond() && t < maxMs) { pump(100); Thread.sleep(20); t += 120 }
    }

    private fun shoot(name: String, content: @androidx.compose.runtime.Composable () -> Unit) {
        compose.setContent { AssistTheme { AppBackground(Modifier.fillMaxSize()) { content() } } }
        pump(2_500)
        compose.onRoot().captureRoboImage("build/screens/$name.png")
    }

    @Test
    fun home() {
        val vm = vm()
        assumeFalse(vm.isExpertApp)
        waitFor { vm.snapshot.value != null }
        shoot("1-home") { HomeScreen(vm) {} }
    }

    @Test
    fun arWithSession() {
        val vm = vm()
        assumeFalse(vm.isExpertApp)
        waitFor { vm.snapshot.value != null }
        vm.startOwnerSession(asTablet = false, code = null)
        waitFor { vm.session.value?.connection == com.spatialremoteassist.app.net.Connection.CONNECTED }
        shoot("2-ar-session") { ArDiagnosisScreen(vm) {} }
        vm.leaveSession()
    }

    @Test
    fun guidedFix() {
        val vm = vm()
        assumeFalse(vm.isExpertApp)
        waitFor { vm.diagnosis.value?.primary != null }
        vm.startGuidedFix()
        shoot("3-guided-fix") { ArDiagnosisScreen(vm) {} }
    }

    @Test
    fun replay() {
        val vm = vm()
        assumeFalse(vm.isExpertApp)
        waitFor { vm.snapshot.value != null }
        shoot("4-replay") { ReplayScreen(vm) {} }
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-mdpi")
    fun tabletGuideScreen() {
        val host = vm()
        assumeFalse(host.isExpertApp)
        waitFor { host.snapshot.value != null }
        host.startOwnerSession(asTablet = false, code = null)
        waitFor { host.session.value?.connection == com.spatialremoteassist.app.net.Connection.CONNECTED }
        val code = host.session.value!!.code
        val port = host.session.value!!.port
        val tablet = vm()
        tablet.startOwnerSession(asTablet = true, code = code, manualAddress = "127.0.0.1:$port")
        waitFor { tablet.session.value?.state?.telemetry != null && tablet.session.value?.state?.diagnosis != null }
        shoot("5-tablet-guide-screen") { SessionDashboardScreen(tablet) {} }
        tablet.leaveSession(); host.leaveSession()
    }

    /**
     * The core of remote assistance, end to end over a real local session: the expert marks a
     * part on the live video, the technician is offered its steps, the expert sends the guide,
     * the technician's AR runs the manual's procedure and the expert follows each step.
     */
    @Test
    @Config(qualifiers = "w1280dp-h800dp-mdpi")
    fun expertMarkSendsStepByStepGuidance() {
        val tech = vm()
        assumeFalse(tech.isExpertApp)
        waitFor { tech.snapshot.value != null }
        tech.startOwnerSession(asTablet = false, code = null)
        waitFor { tech.session.value?.connection == com.spatialremoteassist.app.net.Connection.CONNECTED }
        val code = tech.session.value!!.code
        val port = tech.session.value!!.port
        val expert = vm()
        expert.joinAsExpert(code, "Expert", manualAddress = "127.0.0.1:$port")
        waitFor { expert.session.value?.state?.participants?.size == 2 }

        // The expert's tap lands on the dust bin (the AR turns the tap into this point on the robot).
        tech.markOnRobot(com.spatialremoteassist.core.model.RobotPart.DUSTBIN.local, "Check the bin")
        assertEquals(com.spatialremoteassist.core.model.RobotPart.DUSTBIN, tech.guideOffer.value)
        waitFor { expert.session.value?.state?.annotations?.any { it.part == com.spatialremoteassist.core.model.RobotPart.DUSTBIN } == true }

        expert.sendGuide("clean-filter", com.spatialremoteassist.core.model.RobotPart.DUSTBIN)
        waitFor { tech.fix.value?.procedure?.id == "clean-filter" }
        val first = tech.fix.value!!.step
        assertEquals("Turn off the emergency switch", first.title)
        assertTrue(first.motions.isNotEmpty())
        assertEquals(null, tech.guideOffer.value)
        waitFor { expert.session.value?.state?.step?.procedureId == "clean-filter" }

        tech.completeStep()
        waitFor { expert.session.value?.state?.step?.stepIndex == 1 && tech.fix.value?.stepIndex == 1 }
        assertEquals("Take out the dustbin", tech.fix.value!!.step.title)
        shoot("7-expert-guiding") { SessionDashboardScreen(expert) {} }
        expert.leaveSession(); tech.leaveSession()
    }

    @Test
    fun expertHome() {
        val vm = vm()
        assumeTrue(vm.isExpertApp)
        shoot("6-expert-home") { HomeScreen(vm) {} }
    }
}
